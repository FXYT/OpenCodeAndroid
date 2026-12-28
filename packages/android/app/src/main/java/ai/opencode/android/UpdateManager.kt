package ai.opencode.android

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import org.json.JSONArray
import org.json.JSONObject

/**
 * The GitHub-based in-app update backend of the Android shell: it checks the
 * latest published release of `FXYT/OpenCodeAndroid`, and when a newer version
 * exists downloads its release APK, verifies it against the SHA-256 digest the
 * release publishes, and commits it through Android's `PackageInstaller`, which
 * replaces the running build in place while preserving app data (same signing
 * key, same user id).
 *
 * Every outcome reaches the page in the official updater statuses
 * (packages/plugin/src/gui/updater.ts): a check ends in `checking` â†’
 * `up-to-date`, `download-required {version}` or `error`; an install goes
 * `downloading {version}` â†’ `installing {version}` (the system installer's own
 * dialog is up) or `error`. Success swaps the process out from under the page.
 */
class UpdateManager(private val context: Context, private val emit: (JSONObject) -> Unit) {
    private val handler = Handler(Looper.getMainLooper())
    private val running = AtomicBoolean(false)
    /** Set by cancel(); worker threads poll it and abort instead of finishing. */
    private val cancelled = AtomicBoolean(false)
    /** Bumped on every start/cancel so a stale worker cannot emit over a newer state. */
    private val generation = AtomicInteger(0)
    /** Connection the current worker is blocked in, disconnected by cancel(). */
    @Volatile
    private var activeConnection: HttpURLConnection? = null
    private var requiredVersion: String? = null
    private var requiredUrl: String? = null
    // Never leaves this class: installs only ever start for an APK whose hash
    // matches what the checked release published.
    private var requiredDigest: String? = null
    private var pendingName: String = ""
    private var pendingNotes: String = ""
    // Lazy: MainActivity constructs this manager as a property initializer,
    // before the Activity context is attached. Eager SharedPreferences
    // access here crashes activity instantiation (verified on device).
    private val prefs by lazy { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }

    @Volatile private var pendingLoaded = false

    /**
     * Restores a pending update across process death on first use (never
     * from init: see [prefs]): opening the app again must offer the update
     * the user missed, not forget it.
     */
    private fun loadPending() {
        if (pendingLoaded) return
        pendingLoaded = true
        requiredVersion = prefs.getString(KEY_PENDING_VERSION, null)
        requiredUrl = prefs.getString(KEY_PENDING_URL, null)
        requiredDigest = prefs.getString(KEY_PENDING_DIGEST, null)?.ifBlank { null }
        pendingName = prefs.getString(KEY_PENDING_NAME, "") ?: ""
        pendingNotes = prefs.getString(KEY_PENDING_NOTES, "") ?: ""
    }
    // The latest status sent to the page in this process. The page starts with
    // no updater state, so the shell replays this on every load; otherwise the
    // settings button stays disabled until a check happens to emit one.
    @Volatile
    private var last: JSONObject = JSONObject().put("status", "idle")

    /**
     * Starts a release check. Returns true when a check is in flight after
     * the call (started now, or already running from a foreground/alarm
     * trigger): the page waits for the terminal state either way, so a
     * second caller must not synthesize a spurious error.
     */
    fun check(): Boolean {
        loadPending()
        if (!running.compareAndSet(false, true)) return true
        cancelled.set(false)
        val gen = generation.incrementAndGet()
        prefs.edit().putLong(KEY_LAST_CHECK_AT, System.currentTimeMillis()).apply()
        cleanupCachedApks()
        emitState(state("checking"))
        thread(name = "opencode-update-check") {
            val release = fetchLatestRelease()
            if (cancelled.get() || gen != generation.get()) return@thread
            val next = evaluate(release)
            if (next.optString("status") == "download-required") {
                requiredVersion = next.optString("version")
                requiredUrl = next.optString("url")
                requiredDigest = next.optString("digest").ifBlank { null }
                pendingName = next.optString("name")
                pendingNotes = next.optString("notes")
                persistPending()
                maybeNotifyUpdate(
                    version = next.optString("version"),
                    name = pendingName,
                    notes = pendingNotes,
                )
            } else if (next.optString("status") == "up-to-date") {
                clearPending()
            }
            // The page decodes official state shapes only; url and digest stay here.
            // A failed re-check must not erase a persisted pending offer: if
            // GitHub is unreachable, the missed update stays on offer (the
            // download itself will surface any real network error later).
            val official = when (next.optString("status")) {
                "download-required" ->
                    JSONObject().put("status", "download-required").put("version", next.optString("version"))
                "error" -> {
                    val pending = requiredVersion
                    if (pending != null && !requiredUrl.isNullOrBlank() && !pendingIsStale()) {
                        JSONObject().put("status", "download-required").put("version", pending)
                    } else {
                        JSONObject().put("status", "error").put("message", next.optString("message"))
                    }
                }
                else -> JSONObject().put("status", "up-to-date")
            }
            handler.post {
                if (gen != generation.get()) return@post
                running.set(false)
                emitState(official)
            }
        }
        return true
    }

    /**
     * Foreground-return check (activity resume): runs at most once per
     * [AUTO_CHECK_INTERVAL_MS], and never while an update is already known
     * pending (the replayed state offers it in-app instead). This is what
     * surfaces a missed background check the next time the app opens.
     */
    fun autoCheck(): Boolean {
        loadPending()
        if (running.get()) return false
        if (requiredVersion != null && !pendingIsStale()) return false
        val lastCheck = prefs.getLong(KEY_LAST_CHECK_AT, 0L)
        if (System.currentTimeMillis() - lastCheck < AUTO_CHECK_INTERVAL_MS) return false
        return check()
    }

    /**
     * Blocking check for the daily alarm receiver: same fetch/evaluate/
     * persist/notify path as [check], on the caller's background thread and
     * without page emissions. Errors are silent here (no page is listening);
     * the next foreground open retries via [autoCheck].
     */
    fun checkBlocking() {
        loadPending()
        prefs.edit().putLong(KEY_LAST_CHECK_AT, System.currentTimeMillis()).apply()
        cleanupCachedApks()
        val next = evaluate(fetchLatestRelease())
        if (next.optString("status") == "download-required") {
            requiredVersion = next.optString("version")
            requiredUrl = next.optString("url")
            requiredDigest = next.optString("digest").ifBlank { null }
            pendingName = next.optString("name")
            pendingNotes = next.optString("notes")
            persistPending()
            maybeNotifyUpdate(
                version = next.optString("version"),
                name = pendingName,
                notes = pendingNotes,
            )
        } else if (next.optString("status") == "up-to-date") {
            clearPending()
        }
    }

    /**
     * Aborts an in-flight check or download. The updater contract has no
     * "cancelled" status, so this emits the terminal `error` state (which the
     * page's pending check/install promise resolves with) and disconnects the
     * blocked connection so the worker thread actually stops.
     */
    fun cancel(): Boolean {
        if (!running.compareAndSet(true, false)) return false
        cancelled.set(true)
        generation.incrementAndGet()
        activeConnection?.disconnect()
        activeConnection = null
        emitState(JSONObject().put("status", "error").put("message", "Update cancelled."))
        return true
    }

    /** Starts the download of the required release APK and its install; false when nothing is required. */
    fun install(): Boolean {
        loadPending()
        val version = requiredVersion ?: return false
        val url = requiredUrl
        if (url.isNullOrBlank()) return false
        if (!running.compareAndSet(false, true)) return false
        cancelled.set(false)
        val gen = generation.incrementAndGet()
        emitState(state("downloading", version))
        thread(name = "opencode-update-download") {
            val file = File(context.cacheDir, "opencode-$version.apk")
            cleanupCachedApks(keep = file.name)
            runCatching { file.delete() }
            var error: String? = null
            if (!downloadFile(url, file) { percent -> postDownloadProgress(version, percent) }) {
                error = "Could not download the update APK from GitHub."
            }
            cancelDownloadNotification()
            if (cancelled.get() || gen != generation.get()) {
                file.delete()
                return@thread
            }
            if (error == null) {
                val expected = requiredDigest?.removePrefix("sha256:")?.lowercase()
                if (expected.isNullOrBlank()) {
                    error = "The release does not publish a SHA-256 digest; refusing to install it."
                } else if (sha256Hex(file) != expected) {
                    error = "The downloaded APK failed its SHA-256 verification."
                    file.delete()
                }
            }
            if (error == null) error = verifyArchive(file)
            if (error == null) error = commit(file)
            // commit() has copied the APK into the installer session (or
            // failed/abandoned it); the cache copy is never needed afterwards.
            // Leaving it behind wasted tens of MB per update.
            runCatching { file.delete() }
            val message = error
            val staged = version
            handler.post {
                if (gen != generation.get()) return@post
                running.set(false)
                if (message != null) {
                    emitState(JSONObject().put("status", "error").put("message", message))
                    return@post
                }
                emitState(state("installing", staged))
            }
        }
        return true
    }

    /**
     * Rejects an archive that is not this package, is not newer than the
     * installed build, or is signed by a different key. PackageInstaller
     * enforces the signature as well, but checking first turns a generic
     * installer failure into a clear message and blocks a downgrade before
     * Android sees it.
     */
    private fun verifyArchive(file: File): String? {
        val flags =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                PackageManager.GET_SIGNING_CERTIFICATES
            } else {
                @Suppress("DEPRECATION")
                PackageManager.GET_SIGNATURES
            }
        val archive =
            context.packageManager.getPackageArchiveInfo(file.path, flags)
                ?: return "The downloaded file is not a valid APK."
        if (archive.packageName != context.packageName) {
            return "The downloaded APK is for ${archive.packageName}, not ${context.packageName}."
        }
        val installed = context.packageManager.getPackageInfo(context.packageName, flags)
        val expected = signerDigest(installed)
        val actual = signerDigest(archive)
        if (expected.isNullOrBlank() || actual.isNullOrBlank()) {
            return "Could not read the APK signing certificate."
        }
        if (!expected.equals(actual, ignoreCase = true)) {
            return "The downloaded APK is signed by a different key; refusing to install it."
        }
        val installedCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) installed.longVersionCode else installed.versionCode.toLong()
        val archiveCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) archive.longVersionCode else archive.versionCode.toLong()
        if (archiveCode <= installedCode) {
            return "The downloaded APK is not newer than the installed build."
        }
        return null
    }

    private fun signerDigest(info: android.content.pm.PackageInfo): String? {
        val signatures =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                info.signingInfo?.apkContentsSigners
            } else {
                @Suppress("DEPRECATION")
                info.signatures
            }
        val certificate = signatures?.firstOrNull() ?: return null
        val digest = MessageDigest.getInstance("SHA-256").digest(certificate.toByteArray())
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun commit(file: File): String? {
        var session: PackageInstaller.Session? = null
        var committed = false
        return try {
            val installer = context.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            val sessionID = installer.createSession(params)
            session = installer.openSession(sessionID)
            // The session refuses commit() while a write stream is open
            // ("Files still open"), so close the APK stream first.
            session.openWrite("opencode.apk", 0, file.length()).use { output ->
                FileInputStream(file).use { input -> input.copyTo(output) }
                output.flush()
            }
            // The result receiver is manifest-declared without an intent
            // filter, so the callback must name it explicitly; setPackage()
            // alone does not match it.
            val completion = Intent(ACTION_INSTALL_RESULT).setClass(context, UpdateResultReceiver::class.java)
            val callback = PendingIntent.getBroadcast(
                context,
                sessionID,
                completion,
                PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            session.commit(callback.intentSender)
            committed = true
            null
        } catch (caught: Exception) {
            Log.w(TAG, "APK install failed", caught)
            val text = (caught.message ?: "") + (caught.cause?.message ?: "")
            if (text.contains("REQUEST_INSTALL_PACKAGES", ignoreCase = true) || text.contains("install non-market", ignoreCase = true)) {
                "To install updates, first allow this app to install unknown apps in Android settings."
            } else {
                caught.message ?: "Android refused the package install."
            }
        } finally {
            if (!committed) runCatching { session?.abandon() }
            runCatching { session?.close() }
        }
    }

    /** The package installer's outcome, reaching the page once its own dialog closes. */
    @Suppress("DEPRECATION")
    fun onInstallResult(intent: Intent) {
        val code = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        // The installer hands back the confirmation activity it wants shown;
        // without launching it the session sits pending until it is abandoned.
        if (code == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            val confirmation = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
            if (confirmation != null) {
                confirmation.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(confirmation)
            }
            return
        }
        cleanupCachedApks()
        // Success: the system is swapping the app (and killing this process).
        if (code == PackageInstaller.STATUS_SUCCESS) return
        handler.post {
            emitState(
                JSONObject()
                    .put("status", "error")
                    .put("message", "The package installer cancelled the update (status ${code})."),
            )
        }
    }

    private fun fetchLatestRelease(): JSONObject? {
        return try {
            val connection =
                URL("https://api.github.com/repos/FXYT/OpenCodeAndroid/releases/latest").openConnection() as HttpURLConnection
            connection.requestMethod = "GET"
            connection.connectTimeout = 10_000
            connection.readTimeout = 15_000
            connection.setRequestProperty("Accept", "application/vnd.github+json")
            connection.setRequestProperty("User-Agent", "OpenCodeAndroid")
            activeConnection = connection
            val code = connection.responseCode
            if (code < 200 || code >= 300) {
                Log.w(TAG, "GitHub releases API returned HTTP ${code}")
                return null
            }
            connection.inputStream.bufferedReader(Charsets.UTF_8).use { JSONObject(it.readText()) }
        } catch (caught: Exception) {
            if (cancelled.get()) return null
            Log.w(TAG, "GitHub release check failed", caught)
            null
        }
    }

    private fun evaluate(release: JSONObject?): JSONObject {
        if (release == null) {
            return JSONObject()
                .put("status", "error")
                .put("message", "Could not read the latest OpenCode Android release from GitHub.")
        }
        val latest = release.optString("tag_name").trim().trimStart('v')
        val current = context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "0"
        if (latest.isBlank() || compareVersions(latest, current) <= 0) {
            return JSONObject().put("status", "up-to-date")
        }
        val assets: JSONArray = release.optJSONArray("assets") ?: JSONArray()
        // Releases publish per-ABI APKs next to the universal one. Prefer the
        // build matching this device's primary ABI (roughly half the download
        // and cache footprint), falling back to universal for unknown ABIs.
        val asset = pickApkAsset(assets)
            ?: return JSONObject()
                .put("status", "error")
                .put("message", "The latest release does not publish an APK asset compatible with this device.")
        val url = asset.optString("browser_download_url")
        if (url.isBlank()) return JSONObject().put("status", "up-to-date")
        return JSONObject()
            .put("status", "download-required")
            .put("version", latest)
            .put("url", url)
            .put("digest", asset.optString("digest"))
            .put("name", release.optString("name").ifBlank { latest })
            .put("html_url", release.optString("html_url"))
            .put("notes", release.optString("body").take(MAX_NOTES_CHARS))
    }

    /**
     * Picks the smallest installable APK for this device: the asset whose
     * name ends in `-<abi>.apk` for the first ABI in Build.SUPPORTED_ABIS that
     * has one (e.g. `OpenCode-2.5.0-arm64-v8a.apk`), else the universal APK
     * asset (`name` contains "universal"), else the sole APK asset.
     */
    private fun pickApkAsset(assets: JSONArray): JSONObject? {
        val apks = mutableListOf<JSONObject>()
        for (index in 0 until assets.length()) {
            val asset = assets.optJSONObject(index) ?: continue
            if (asset.optString("name").lowercase().endsWith(".apk")) apks.add(asset)
        }
        if (apks.isEmpty()) return null
        for (abi in Build.SUPPORTED_ABIS) {
            val suffix = "-${abi.lowercase()}.apk"
            apks.firstOrNull { it.optString("name").lowercase().endsWith(suffix) }?.let { return it }
        }
        return apks.firstOrNull { it.optString("name").lowercase().contains("universal") }
            ?: apks.singleOrNull()
    }

    /** Removes cached update APKs (all of them, or all except [keep]). */
    private fun cleanupCachedApks(keep: String? = null) {
        runCatching {
            context.cacheDir.listFiles()?.forEach { file ->
                if (file.isFile && file.name.startsWith("opencode-") &&
                    file.name.endsWith(".apk") && file.name != keep
                ) {
                    runCatching { file.delete() }
                }
            }
        }
    }

    private fun downloadFile(url: String, target: File, onProgress: (Int) -> Unit = {}): Boolean {
        if (!url.startsWith("https://")) return false
        return try {
            val connection = URL(url).openConnection() as HttpURLConnection
            connection.requestMethod = "GET"
            connection.connectTimeout = 15_000
            connection.readTimeout = 60_000
            connection.setRequestProperty("Accept", "application/vnd.android.package-archive")
            connection.setRequestProperty("User-Agent", "OpenCodeAndroid")
            activeConnection = connection
            val code = connection.responseCode
            if (code < 200 || code >= 300) return false
            val total = connection.contentLengthLong
            var downloaded = 0L
            var lastPercent = -1
            FileOutputStream(target).use { output ->
                connection.inputStream.use { input ->
                    val buffer = ByteArray(64 * 1024)
                    var read = input.read(buffer)
                    while (read != -1) {
                        if (cancelled.get()) return false
                        output.write(buffer, 0, read)
                        downloaded += read
                        if (total > 0) {
                            val percent = ((downloaded * 100) / total).toInt().coerceIn(0, 100)
                            if (percent != lastPercent) {
                                lastPercent = percent
                                onProgress(percent)
                            }
                        }
                        read = input.read(buffer)
                    }
                }
            }
            true
        } catch (caught: Exception) {
            if (!cancelled.get()) Log.w(TAG, "APK download failed", caught)
            false
        } finally {
            activeConnection = null
        }
    }

    private fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            var read = input.read(buffer)
            while (read != -1) {
                digest.update(buffer, 0, read)
                read = input.read(buffer)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun compareVersions(left: String, right: String): Int {
        val a = left.split('.').map { it.toIntOrNull() ?: 0 }
        val b = right.split('.').map { it.toIntOrNull() ?: 0 }
        for (index in 0 until maxOf(a.size, b.size)) {
            val difference = (a.getOrNull(index) ?: 0) - (b.getOrNull(index) ?: 0)
            if (difference != 0) return difference
        }
        return 0
    }

    private fun state(status: String, version: String? = null, message: String? = null): JSONObject {
        val payload = JSONObject().put("status", status)
        if (version != null) payload.put("version", version)
        if (message != null) payload.put("message", message)
        return payload
    }

    /** Persists the pending update so it survives process death (replay + install). */
    private fun persistPending() {
        prefs.edit()
            .putString(KEY_PENDING_VERSION, requiredVersion)
            .putString(KEY_PENDING_URL, requiredUrl)
            .putString(KEY_PENDING_DIGEST, requiredDigest)
            .putString(KEY_PENDING_NAME, pendingName)
            .putString(KEY_PENDING_NOTES, pendingNotes)
            .apply()
    }

    /** Drops the pending update and its notification (installed or superseded). */
    private fun clearPending() {
        requiredVersion = null
        requiredUrl = null
        requiredDigest = null
        pendingName = ""
        pendingNotes = ""
        prefs.edit()
            .remove(KEY_PENDING_VERSION)
            .remove(KEY_PENDING_URL)
            .remove(KEY_PENDING_DIGEST)
            .remove(KEY_PENDING_NAME)
            .remove(KEY_PENDING_NOTES)
            .apply()
        runCatching {
            context.getSystemService(NotificationManager::class.java)
                ?.cancel(UPDATE_NOTIFICATION_ID)
        }
    }

    /** A persisted pending version at/below the installed build is history, not an offer. */
    private fun pendingIsStale(): Boolean {
        val pending = requiredVersion ?: return false
        val current = context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "0"
        return compareVersions(pending, current) <= 0
    }

    /** The user-facing update-notification preference (default on). */
    fun areNotificationsEnabled(): Boolean {
        loadPending()
        return prefs.getBoolean(KEY_NOTIFICATIONS_ENABLED, true)
    }

    fun setNotificationsEnabled(enabled: Boolean) {
        loadPending()
        prefs.edit().putBoolean(KEY_NOTIFICATIONS_ENABLED, enabled).apply()
        if (!enabled) {
            runCatching {
                context.getSystemService(NotificationManager::class.java)?.cancel(UPDATE_NOTIFICATION_ID)
            }
        }
    }

    private fun canPostNotifications(): Boolean {
        if (!prefs.getBoolean(KEY_NOTIFICATIONS_ENABLED, true)) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        }
        return true
    }

    private fun ensureUpdateChannel(manager: NotificationManager) {
        manager.createNotificationChannel(
            NotificationChannel(
                UPDATE_CHANNEL,
                context.getString(R.string.update_channel_name),
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = context.getString(R.string.update_channel_description)
                setShowBadge(false)
            },
        )
    }

    /**
     * Posts the "update available" notification at most once per version per
     * [NOTIFY_THROTTLE_MS], honoring the user's Later snooze ([KEY_SNOOZE_UNTIL]
     * +24h) and the notifications-enabled setting. Tapping opens the app,
     * where the persisted pending state replays into the in-app prompt
     * (download + notes are in the big-text style here as well).
     */
    private fun maybeNotifyUpdate(version: String, name: String, notes: String) {
        if (version.isBlank() || pendingIsStale()) return
        if (!canPostNotifications()) return
        val now = System.currentTimeMillis()
        if (now < prefs.getLong(KEY_SNOOZE_UNTIL, 0L)) return
        if (prefs.getString(KEY_NOTIFIED_VERSION, null) == version &&
            now - prefs.getLong(KEY_NOTIFIED_AT, 0L) < NOTIFY_THROTTLE_MS
        ) {
            return
        }
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        ensureUpdateChannel(manager)
        val open = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java)
                .setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val snooze = PendingIntent.getBroadcast(
            context,
            1,
            Intent(context, UpdateSnoozeReceiver::class.java).setAction(ACTION_SNOOZE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val excerpt = notes.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
        val notification = Notification.Builder(context, UPDATE_CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_opencode)
            .setContentTitle(context.getString(R.string.update_notification_title, version))
            .setContentText(name.ifBlank { excerpt })
            .setStyle(Notification.BigTextStyle().bigText(notes.ifBlank { name }))
            .setContentIntent(open)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(null, context.getString(R.string.update_notification_action_open), open).build())
            .addAction(Notification.Action.Builder(null, context.getString(R.string.update_notification_action_later), snooze).build())
            .build()
        runCatching { manager.notify(UPDATE_NOTIFICATION_ID, notification) }
            .onSuccess {
                prefs.edit()
                    .putString(KEY_NOTIFIED_VERSION, version)
                    .putLong(KEY_NOTIFIED_AT, now)
                    .apply()
            }
            .onFailure { error -> Log.w(TAG, "update notification failed", error) }
    }

    /** Progress for the in-app-initiated download; silent without permission. */
    private fun postDownloadProgress(version: String, percent: Int) {
        if (!canPostNotifications()) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        ensureUpdateChannel(manager)
        val open = PendingIntent.getActivity(
            context,
            2,
            Intent(context, MainActivity::class.java)
                .setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = Notification.Builder(context, UPDATE_CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_opencode)
            .setContentTitle(context.getString(R.string.update_download_title, version))
            .setContentText("$percent%")
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, percent, percent == 0)
            .build()
        runCatching { manager.notify(DOWNLOAD_NOTIFICATION_ID, notification) }
    }

    private fun cancelDownloadNotification() {
        runCatching {
            context.getSystemService(NotificationManager::class.java)?.cancel(DOWNLOAD_NOTIFICATION_ID)
        }
    }

    /**
     * The status a freshly loaded page should start from: the latest this
     * process sent, or — after process death — the persisted pending update
     * (unless an install already moved past it), so a missed prompt is
     * offered again on the next open.
     */
    fun initialState(): JSONObject {
        loadPending()
        if (last.optString("status") != "idle") return last
        val pending = requiredVersion
        if (pending != null && !requiredUrl.isNullOrBlank()) {
            if (pendingIsStale()) {
                clearPending()
                return last
            }
            return JSONObject().put("status", "download-required").put("version", pending)
        }
        return last
    }

    private fun emitState(payload: JSONObject) {
        last = payload
        handler.post { emit(payload) }
    }

    companion object {
        private const val TAG = "OpenCodeUpdate"
        const val ACTION_INSTALL_RESULT = "ai.opencode.android.UPDATE_RESULT"
        const val ACTION_PERIODIC_CHECK = "ai.opencode.android.PERIODIC_UPDATE_CHECK"
        const val ACTION_SNOOZE = "ai.opencode.android.SNOOZE_UPDATE_NOTIFICATION"

        private const val PREFS = "opencode-updates"
        private const val KEY_PENDING_VERSION = "pending_version"
        private const val KEY_PENDING_URL = "pending_url"
        private const val KEY_PENDING_DIGEST = "pending_digest"
        private const val KEY_PENDING_NAME = "pending_name"
        private const val KEY_PENDING_NOTES = "pending_notes"
        private const val KEY_LAST_CHECK_AT = "last_check_at"
        private const val KEY_NOTIFIED_VERSION = "notified_version"
        private const val KEY_NOTIFIED_AT = "notified_at"
        private const val KEY_SNOOZE_UNTIL = "snooze_until"
        private const val KEY_NOTIFICATIONS_ENABLED = "notifications_enabled"

        private const val UPDATE_CHANNEL = "opencode-updates"
        private const val UPDATE_NOTIFICATION_ID = 42
        private const val DOWNLOAD_NOTIFICATION_ID = 43

        private const val DAY_MS = 86_400_000L
        private const val AUTO_CHECK_INTERVAL_MS = 900_000L
        private const val NOTIFY_THROTTLE_MS = 7 * 86_400_000L
        private const val MAX_NOTES_CHARS = 3000

        /**
         * (Re)schedules the daily inexact background check. Called on every
         * app create; `setInexactRepeating` replaces any existing alarm for
         * the same PendingIntent, so this stays a single daily alarm. The
         * receiver re-arms it as well (alarms do not survive a reboot).
         */
        fun schedulePeriodicCheck(context: Context) {
            val alarm = context.getSystemService(AlarmManager::class.java) ?: return
            val intent = Intent(context, UpdateAlarmReceiver::class.java)
                .setAction(ACTION_PERIODIC_CHECK)
            val pending = PendingIntent.getBroadcast(
                context,
                0,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val firstAt = SystemClock.elapsedRealtime() + DAY_MS
            runCatching {
                alarm.setInexactRepeating(AlarmManager.ELAPSED_REALTIME_WAKEUP, firstAt, DAY_MS, pending)
            }.onFailure { error ->
                Log.w(TAG, "could not schedule periodic update check", error)
            }
        }
    }
}

/**
 * Daily background update check: runs the same blocking fetch/evaluate/
 * notify path as a foreground check, off the main thread via goAsync. A
 * network failure is silent — the next foreground open retries.
 */
class UpdateAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        UpdateManager.schedulePeriodicCheck(context)
        val pending = goAsync()
        thread(name = "opencode-update-alarm") {
            try {
                UpdateManager(context.applicationContext) {}.checkBlocking()
            } catch (caught: Exception) {
                Log.w("OpenCodeUpdate", "periodic update check failed", caught)
            } finally {
                pending.finish()
            }
        }
    }
}

/** "Later" on the update notification: 24h snooze, notification dismissed. */
class UpdateSnoozeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val prefs = context.getSharedPreferences("opencode-updates", Context.MODE_PRIVATE)
        prefs.edit()
            .putLong("snooze_until", System.currentTimeMillis() + 86_400_000L)
            .apply()
        runCatching {
            context.getSystemService(NotificationManager::class.java)?.cancel(42)
        }
    }
}
