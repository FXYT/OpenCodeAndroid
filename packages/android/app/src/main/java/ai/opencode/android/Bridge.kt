package ai.opencode.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.MimeTypeMap
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import android.widget.Toast

/**
 * The JS bridge the original UI's Android platform layer binds to as
 * `window.OpenCodeAndroid` (packages/app/src/runtime/platform/android.ts).
 * Everything it exposes is optional from the page's perspective: absent
 * methods fall back to the plain web behaviour.
 */
class Bridge(private val activity: MainActivity) {
    /** Main-thread marshal used by clipboard calls the bridge threads cannot make directly. */
    private val mainHandler = Handler(Looper.getMainLooper())

    /**
     * The About panel's technical details: the installed app identity plus the
     * device and WebView facts a phone can report without any extra permission.
     * Returned as JSON so the page keeps one feature-detected bridge member.
     */
    @JavascriptInterface
    @Suppress("DEPRECATION")
    fun deviceInfo(): String {
        val packageInfo = activity.packageManager.getPackageInfo(activity.packageName, 0)
        val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            packageInfo.longVersionCode
        } else {
            packageInfo.versionCode.toLong()
        }
        val webView = android.webkit.WebView.getCurrentWebViewPackage()
        return org.json.JSONObject().apply {
            put("appVersion", packageInfo.versionName ?: "")
            put("appVersionCode", versionCode)
            put("manufacturer", Build.MANUFACTURER)
            put("model", Build.MODEL)
            put("androidRelease", Build.VERSION.RELEASE)
            put("sdkInt", Build.VERSION.SDK_INT)
            put("abi", Build.SUPPORTED_ABIS.firstOrNull() ?: "")
            if (webView != null) put("webView", webView.versionName)
        }.toString()
    }

    @JavascriptInterface
    fun openExternal(url: String) = openUrl(url)

    @JavascriptInterface
    fun openBrowser(url: String) {
        // Live preview: loopback dev servers open in the native preview
        // surface (no shell bridge inside it); everything else goes out.
        val uri = android.net.Uri.parse(url)
        if ((uri.scheme == "http" || uri.scheme == "https") && PreviewActivity.isLoopback(uri)) {
            activity.startActivity(
                android.content.Intent(activity, PreviewActivity::class.java)
                    .putExtra(PreviewActivity.EXTRA_URL, url),
            )
        } else {
            openUrl(url)
        }
    }

    /** The terminal workspace screen's current folder and whether the shell can use it. */
    @JavascriptInterface
    fun terminalWorkspace(): String = TerminalWorkspace.info(activity).toString()

    /** Opens Android's folder picker; the result arrives as an `opencode-android-workspace` event. */
    @JavascriptInterface
    fun chooseTerminalWorkspace(): Boolean = activity.startTerminalWorkspacePicker()

    /** Opens Android's folder picker for Open Project; result arrives as an `opencode-android-project` event. */
    @JavascriptInterface
    fun chooseProjectDirectory(): Boolean = activity.startProjectPicker()

    /** Returns to the built-in app workspace and returns the resulting state. */
    @JavascriptInterface
    fun resetTerminalWorkspace(): String = TerminalWorkspace.reset(activity).toString()

    /** Opens the Android grant shared folders need; the page refreshes on return. */
    @JavascriptInterface
    fun openTerminalWorkspaceSettings(): Boolean = activity.openTerminalWorkspaceSettings()

    /**
     * Returns the system clipboard's primary text clip from the page. Read access
     * is Android-restricted (`navigator.clipboard.readText` is denied in the
     * WebView), so the terminal's Paste action falls back to this bridge.
     */
    @JavascriptInterface
    fun readClipboard(): String? = onMainSync {
        val manager = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        manager.primaryClip?.getItemAt(0)?.coerceToText(activity)?.toString()
    }

    /** Writes text to the system clipboard from the page; true once stored. */
    @JavascriptInterface
    fun writeClipboard(text: String): Boolean = onMainSync {
        if (text.isEmpty()) {
            false
        } else {
            val manager = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            manager.setPrimaryClip(ClipData.newPlainText("opencode", text))
            true
        }
    }

    /**
     * Reports how many stale PWA service worker entries the page's retire
     * script just removed, so the shell can reload onto the engine's current
     * UI. The count travels through this bridge because WebView's
     * evaluateJavascript serializes an async script's Promise instead of
     * awaiting it, so its completion callback never sees the value.
     */
    @JavascriptInterface
    fun serviceWorkerRetired(count: Int) {
        mainHandler.post { activity.onServiceWorkerRetired(count) }
    }

    /**
     * Saves a download the page fetched itself into the system Downloads
     * directory. The page calls this for blob: and data: URLs, which Android's
     * DownloadManager refuses to handle (its Request constructor throws);
     * http(s) downloads never take this path.
     */
    @JavascriptInterface
    fun saveDownload(name: String, mime: String, base64: String) {
        try {
            val bytes = Base64.decode(base64, Base64.NO_WRAP)
            val saved = saveBytes(displayName = downloadName(name, mime), mimetype = mime.ifBlank { "application/octet-stream" }, bytes = bytes)
            mainHandler.post {
                Toast.makeText(activity, activity.getString(R.string.download_saved, saved), Toast.LENGTH_SHORT).show()
            }
        } catch (caught: Exception) {
            android.util.Log.w("OpenCodeBridge", "saving download failed", caught)
            mainHandler.post {
                Toast.makeText(activity, activity.getString(R.string.download_failed), Toast.LENGTH_SHORT).show()
            }
        }
    }

    /**
     * Writes bytes to Downloads: through MediaStore on the scoped-storage
     * releases (API 29+, no permission needed), into the app's external
     * files directory otherwise (a WRITE_EXTERNAL_STORAGE prompt for two
     * legacy releases is worse UX than a visible folder).
     */
    private fun saveBytes(displayName: String, mimetype: String, bytes: ByteArray): String {
        val fallback = File(activity.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: activity.filesDir, "")
        if (Build.VERSION.SDK_INT < 29) {
            val name = unique(displayName) { candidate -> !File(fallback, candidate).exists() }
            val file = File(fallback, name)
            file.parentFile?.mkdirs()
            file.writeBytes(bytes)
            return name
        }
        val resolver = activity.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, mimetype)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: throw IllegalStateException("MediaStore insert failed")
        try {
            resolver.openOutputStream(uri)?.use { stream -> stream.write(bytes) } ?: throw IllegalStateException("no output stream")
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            // The store may have renamed the row when the name collided.
            return queryDisplayName(uri) ?: displayName
        } catch (caught: Exception) {
            try { resolver.delete(uri, null, null) } catch (_: Exception) {}
            throw caught
        }
    }

    /** The stored row's final display name, which the store may have suffixed. */
    private fun queryDisplayName(uri: Uri): String? =
        activity.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (!cursor.moveToFirst()) null else cursor.getString(0)
        }

    /** First name that does not exist yet, `name (2)`, `name (3)`, .... */
    private fun unique(name: String, taken: (String) -> Boolean): String {
        if (!taken(name)) return name
        val dot = name.lastIndexOf('.')
        val stem = if (dot == -1) name else name.substring(0, dot)
        val suffix = if (dot == -1) "" else name.substring(dot)
        for (n in 2..999) {
            val candidate = "$stem ($n)$suffix"
            if (!taken(candidate)) return candidate
        }
        return name
    }

    /** A non-empty file name with an extension for the chosen mimetype. */
    private fun downloadName(name: String, mimetype: String): String {
        val safe = name.takeUnless { it.isBlank() }
            ?.replace(Regex("[\\p{Cntrl}/\\\\:*?\"<>|]+"), "_")
            ?: "opencode-download"
        if (safe.contains('.')) return safe
        val extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(mimetype) ?: "bin"
        return "$safe.$extension"
    }

    /** Runs `block` on the main thread and waits for its result. */
    private fun <T> onMainSync(block: () -> T): T {
        var result: T? = null
        var failure: Throwable? = null
        val latch = CountDownLatch(1)
        mainHandler.post {
            try {
                result = block()
            } catch (caught: Throwable) {
                failure = caught
            } finally {
                latch.countDown()
            }
        }
        if (!latch.await(2, TimeUnit.SECONDS)) throw IllegalStateException("main thread busy")
        failure?.let { throw it }
        // `result` is only null when the block never ran (the timeout above threw first).
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    /**
     * Starts a GitHub release check of the custom build; false while one is in flight.
     * The result arrives as an `opencode-android-update` event the page listens to.
     */
    @JavascriptInterface
    fun startUpdateCheck(): Boolean = activity.updateManager.check()

    /** Stops a GitHub release check that is in flight. */
    @JavascriptInterface
    fun cancelUpdateCheck(): Boolean = activity.updateManager.cancel()

    /**
     * Starts the download of the required release APK and its install through
     * Android's package installer; false when no newer release is required.
     * The result arrives as `opencode-android-update` events the page listens to.
     */
    @JavascriptInterface
    fun installUpdate(): Boolean = activity.updateManager.install()

    /** Whether background "update available" notifications are enabled. */
    @JavascriptInterface
    fun updateNotificationsEnabled(): Boolean = activity.updateManager.areNotificationsEnabled()

    /** Sets the update-notification preference; false only when rejected. */
    @JavascriptInterface
    fun setUpdateNotificationsEnabled(enabled: Boolean): Boolean {
        activity.updateManager.setNotificationsEnabled(enabled)
        return true
    }

    @JavascriptInterface
    fun notify(title: String, description: String?) {
        val manager = activity.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            val permission = activity.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
            if (permission != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                // Denied: nothing to post. The page re-runs notify() after the
                // user grants, so no re-queue is needed here.
                return
            }
        }
        manager.notify(NOTIFY_ID.incrementAndGet(), build(title, description ?: ""))
    }

    private fun build(title: String, description: String): Notification {
        val manager = activity.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL,
            activity.getString(R.string.notification_channel_name),
            NotificationManager.IMPORTANCE_DEFAULT,
        )
        manager.createNotificationChannel(channel)
        val back = PendingIntent.getActivity(
            activity,
            0,
            Intent(activity, MainActivity::class.java)
                .setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(MainActivity.EXTRA_NOTIFICATION_TITLE, title),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(activity, CHANNEL)
            .setContentTitle(title)
            .setContentText(description)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setAutoCancel(true)
            .setContentIntent(back)
            .build()
    }

    private fun openUrl(url: String) {
        val uri = android.net.Uri.parse(url)
        // Page content can suggest arbitrary links. Only hand ordinary web,
        // mail and phone destinations to the system; never intent:, file: or
        // javascript: URIs that could launch another app's private surface.
        if (uri.scheme?.lowercase() !in setOf("http", "https", "mailto", "tel")) return
        val intent = Intent(Intent.ACTION_VIEW, uri)
            .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            activity.startActivity(intent)
        } catch (_: Exception) {}
    }

    companion object {
        const val CHANNEL = "opencode-js-notify"
        private val NOTIFY_ID = java.util.concurrent.atomic.AtomicInteger(1000)
    }
}
