package ai.opencode.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.system.ErrnoException
import android.system.Os
import android.util.Log
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.thread
import kotlin.concurrent.withLock
import org.json.JSONObject

/**
 * Runs the bundled OpenCode engine (`libopencode.so`, a bionic ELF produced by
 * `bun build --compile` for the matching `bun-linux-*-android` runtime) as a
 * child of this app process, hosting the original web UI on a loopback port.
 *
 * Android 10+ only ever executes executables shipped inside the app's
 * `nativeLibraryDir`, which is why the engine ships under a JNI library name:
 * the file is a normal ELF; the installer merely extracts it into a directory
 * the kernel will execute from.
 */
class EngineService : Service() {
    /** Engine state shared with MainActivity and the JS bridge in the same process. */
    object State {
        /** URL the engine printed, and the token the process was spawned with. */
        @Volatile var baseurl: String? = null
        @Volatile var password: String? = null
        /** Fired from the supervisor thread when the engine exits unprompted. */
        @Volatile var onEngineDead: (() -> Unit)? = null
        /** True while MainActivity is in front of the user (onStart..onStop). */
        @Volatile var activityVisible = false
        /** True once the supervisor exhausted its restart budget or failed to spawn. */
        @Volatile var engineFailed = false
        /** Fired (on the activity thread) whenever visibility flips. */
        @Volatile var onVisibilityChanged: (() -> Unit)? = null
        val lock = ReentrantLock()
        val passwordReady = lock.newCondition()
        fun set(url: String?, token: String?) {
            lock.withLock {
                baseurl = url
                password = token
                passwordReady.signalAll()
            }
        }
    }

    private lateinit var workspace: File
    private lateinit var data: File
    private lateinit var cache: File
    private lateinit var config: File
    private lateinit var gitbin: File
    private lateinit var gitconfig: File
    private lateinit var cacert: File
    private lateinit var templates: File
    private lateinit var handlerThread: HandlerThread
    private lateinit var handler: Handler
    private lateinit var broker: PtyBroker
    private val stopped = AtomicBoolean(false)
    /** Guards one-shot teardown so onTaskRemoved and onDestroy never run it twice. */
    private val teardownStarted = AtomicBoolean(false)
    /** Guards engine spawning: one engine at a time, ever. */
    private val spawnLock = ReentrantLock()
    private val engine = AtomicReference<Process?>(null)
    // Written by onStartCommand (main thread) and the watch thread: volatile
    // so the user-driven retry reset is visible across both.
    @Volatile
    private var restarts = 0
    /** Consecutive exits before the engine ever published its listening URL. */
    @Volatile
    private var startupFailures = 0
    /** Notification status word: starting | running | restarting | stopping. */
    @Volatile
    private var enginePhase = PHASE_STARTING
    /** User-held partial wake lock from the notification toggle; null when off. */
    @Volatile private var wakeLock: PowerManager.WakeLock? = null
    /** Whether this service instance currently holds foreground status. */
    @Volatile private var foregroundActive = false
    private val foregroundLock = Any()
    /** True while the engine reports an active (busy) agent session. */
    @Volatile private var sessionsActive = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        setPhase(PHASE_STARTING)
        // A started background service is stopped when Android considers the
        // app idle, which killed live terminals as soon as the user opened
        // system settings. The engine is the app's active work, so it runs in
        // the foreground for as long as the task lives.
        startAsForeground()
        val storage = getExternalFilesDir(null) ?: getFilesDir()
        data = File(storage, "data").apply { mkdirs() }
        workspace = File(storage, "workspace").apply { mkdirs() }
        cache = File(cacheDir, "opencode").apply { mkdirs() }
        config = File(getFilesDir(), "config").apply { mkdirs() }
        stageGitSupport()
        // Interactive shells source this after the login profile, so the short
        // prompt survives /system/bin/sh -l and stays consistent across tools.
        // mksh does not expand bash-style \w, so the prompt calls a small
        // function that prints HOME as ~ on every prompt.
        File(getFilesDir(), "terminal.sh").writeText(
            """__oc_prompt() {
  case "${'$'}PWD" in
    "${'$'}HOME") printf '~' ;;
    "${'$'}HOME"/*) printf '~/%s' "${'$'}{PWD#"${'$'}HOME"/}" ;;
    *) printf '%s' "${'$'}PWD" ;;
  esac
}
PS1='${'$'}(__oc_prompt) ${'$'} '
export PS1
""",
        )

        handlerThread = HandlerThread("opencode-engine-supervisor").apply { start() }
        handler = Handler(handlerThread.looper)
        State.onVisibilityChanged = { handler.post { syncForegroundState() } }
        handler.postDelayed(busyPoll, ACTIVE_POLL_MS)
        // New instance per service start: stop() below is also per lifetime.
        broker = PtyBroker()
        broker.onSessionsChanged = { refreshNotification() }
        // Spawning a 200 MB executable can take seconds on slow or cold
        // devices. Keep it off the service main thread so Android never sees a
        // blocked service while the engine process is being created.
        handler.post { spawnEngine() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Notification actions arrive as start commands with an action string.
        when (intent?.action) {
            ACTION_EXIT -> {
                shutdownFromNotification()
                return START_NOT_STICKY
            }
            ACTION_TOGGLE_WAKELOCK -> {
                toggleWakeLock()
                return START_NOT_STICKY
            }
        }
        // Extra launches never duplicate while the engine is up. When it is
        // down, a foreground return is a user-driven retry: the supervisor's
        // crash budget must not leave the app permanently engine-less until
        // the service itself is recreated.
        val needsSpawn = !stopped.get() && engine.get() == null
        if (needsSpawn) {
            restarts = 0
            startupFailures = 0
            setPhase(PHASE_STARTING)
        }
        // EngineService.start() uses startForegroundService(), so every
        // non-action command must call startForeground() within five seconds
        // or Android kills the app with ForegroundServiceDidNotStartInTime.
        // Promote now, then let the foreground policy demote again if the
        // engine is already running in front with no active work.
        promoteToForeground()
        syncForegroundState()
        if (needsSpawn) handler.post { spawnEngine() }
        // NOT_STICKY: a restarted dead engine with no attached UI is a worse
        // outcome than losing the process; a fresh app launch respawns it.
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Swipe-away closes OpenCode the way a terminal exiting the CLI does:
        // tear the engine down cleanly instead of leaving an orphaned child
        // behind a dead task. killEngine waits for the child, so it must never
        // run on the main thread (ANR risk); the service stops itself only
        // after teardown completes.
        Log.i(TAG, "task removed; stopping engine")
        stopped.set(true)
        State.set(null, null)
        handler.removeCallbacksAndMessages(null)
        super.onTaskRemoved(rootIntent)
        teardownAsync(stopService = true)
    }

    override fun onDestroy() {
        stopped.set(true)
        State.onVisibilityChanged = null
        State.set(null, null)
        handler.removeCallbacksAndMessages(null)
        if (::handlerThread.isInitialized) handlerThread.quitSafely()
        stopForeground(STOP_FOREGROUND_REMOVE)
        synchronized(foregroundLock) { foregroundActive = false }
        teardownAsync(stopService = false)
        releaseWakeLock()
        super.onDestroy()
    }

    /**
     * Runs the blocking part of shutdown (broker stop, engine SIGTERM/wait,
     * wake-lock release) off the main thread exactly once. When triggered by
     * onTaskRemoved the service stays alive until the work finishes, then
     * stopSelf() brings the normal onDestroy path through here as a no-op.
     */
    private fun teardownAsync(stopService: Boolean) {
        if (!teardownStarted.compareAndSet(false, true)) {
            if (stopService) stopSelf()
            return
        }
        val worker = Thread({
            if (::broker.isInitialized) runCatching { broker.stop() }
            killEngine()
            releaseWakeLock()
            if (stopService) stopSelf()
        }, "opencode-engine-teardown")
        worker.isDaemon = true
        worker.start()
    }

    /**
     * Creates the channel and promotes immediately: Android requires the
     * promotion within five seconds of `startForegroundService()`. Whether
     * the service STAYS foreground is the policy in [syncForegroundState];
     * on Android 13+ a denied notification permission hides the panel from
     * the drawer but does not prevent the foreground service.
     */
    private fun startAsForeground() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(
            NotificationChannel(
                FGS_CHANNEL,
                getString(R.string.engine_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = getString(R.string.engine_channel_description)
                setShowBadge(false)
            },
        )
        promoteToForeground()
    }

    /** Calls startForeground() with the current panel; safe to repeat. */
    private fun promoteToForeground() {
        if (stopped.get()) return
        synchronized(foregroundLock) {
            runCatching {
                startForeground(FGS_NOTIFICATION_ID, buildNotification())
                foregroundActive = true
            }.onFailure { error ->
                Log.w(TAG, "could not promote to foreground", error)
            }
        }
    }

    /**
     * Foreground policy: the panel (and foreground status) exists only while
     * foreground execution is genuinely required — a terminal is open, an
     * agent session is busy, the engine is starting/restarting, the user
     * holds the wake lock, or the app is backgrounded (where demotion would
     * let Android kill the engine and live sessions). While the user is in
     * the app with nothing running in the background, the service demotes
     * (`STOP_FOREGROUND_REMOVE`): no persistent notification, and the engine
     * keeps running under the visible activity's importance. Promotion is
     * re-attempted on every state change, so opening a terminal or an agent
     * turn bringing work back re-posts the panel with the live count.
     */
    private fun syncForegroundState() {
        if (stopped.get()) return
        val terminals = if (::broker.isInitialized) broker.sessionCount() else 0
        // A genuinely failed engine has no work to keep alive: while the app
        // is in front (and nothing is running) it must not hold a foreground
        // notification. The failed surface in MainActivity offers Retry.
        val required = terminals > 0 ||
            sessionsActive ||
            wakeLock?.isHeld == true ||
            (enginePhase != PHASE_FAILED && (!State.activityVisible || enginePhase != PHASE_RUNNING))
        synchronized(foregroundLock) {
            if (required) {
                if (foregroundActive) {
                    runCatching {
                        getSystemService(NotificationManager::class.java)?.notify(FGS_NOTIFICATION_ID, buildNotification())
                    }
                } else {
                    runCatching {
                        startForeground(FGS_NOTIFICATION_ID, buildNotification())
                        foregroundActive = true
                        Log.i(TAG, "engine notification promoted (terminals=$terminals busy=$sessionsActive)")
                    }.onFailure { error ->
                        Log.w(TAG, "could not promote to foreground", error)
                    }
                }
            } else if (foregroundActive) {
                runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
                foregroundActive = false
                Log.i(TAG, "engine notification demoted (no terminal or background work)")
            }
        }
    }

    /**
     * Periodic busy check behind the foreground policy: `GET
     * /api/session/active` reports sessions with work in flight. Runs every
     * [ACTIVE_POLL_MS] on the supervisor thread; the HTTP call itself is
     * handed to a short-lived thread so a slow loopback never stalls
     * supervision. Failures keep the previous value (no flapping).
     */
    private val busyPoll: Runnable = object : Runnable {
        override fun run() {
            if (stopped.get()) return
            val url = State.baseurl
            val password = State.password
            if (enginePhase == PHASE_RUNNING && url != null && password != null) {
                thread(name = "opencode-session-active") {
                    val active = queryActiveSessions(url, password)
                    if (active != null && active != sessionsActive) {
                        sessionsActive = active
                        handler.post { syncForegroundState() }
                    }
                }
            }
            handler.postDelayed(this, ACTIVE_POLL_MS)
        }
    }

    /** Busy-session probe; null when the engine did not answer this round. */
    private fun queryActiveSessions(url: String, password: String): Boolean? {
        var connection: HttpURLConnection? = null
        return try {
            val credentials = android.util.Base64.encodeToString(
                "opencode:$password".toByteArray(Charsets.UTF_8),
                android.util.Base64.NO_WRAP,
            )
            connection = URL(url.trimEnd('/') + "/api/session/active").openConnection() as HttpURLConnection
            connection.connectTimeout = 1500
            connection.readTimeout = 2500
            connection.useCaches = false
            connection.setRequestProperty("Authorization", "Basic $credentials")
            connection.setRequestProperty("Accept", "application/json")
            if (connection.responseCode != 200) {
                null
            } else {
                val body = connection.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
                JSONObject(body).optJSONObject("data")?.length()?.let { it > 0 }
            }
        } catch (_: Exception) {
            null
        } finally {
            connection?.disconnect()
        }
    }

    /**
     * The ongoing control-panel notification: app name, live engine status with
     * the active terminal count, and working Exit / wake-lock actions. Rebuilt
     * whenever phase, session count, or wake-lock state changes.
     */
    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java)
                .setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val exit = PendingIntent.getService(
            this,
            1,
            Intent(this, EngineService::class.java).setAction(ACTION_EXIT),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val wake = PendingIntent.getService(
            this,
            2,
            Intent(this, EngineService::class.java).setAction(ACTION_TOGGLE_WAKELOCK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val status = when {
            stopped.get() -> getString(R.string.engine_status_stopping)
            enginePhase == PHASE_RUNNING -> getString(R.string.engine_status_running)
            enginePhase == PHASE_RESTARTING -> getString(R.string.engine_status_restarting)
            enginePhase == PHASE_FAILED -> getString(R.string.engine_status_failed)
            else -> getString(R.string.engine_status_starting)
        }
        val sessions = if (::broker.isInitialized) broker.sessionCount() else 0
        val detail = when {
            sessions > 0 -> resources.getQuantityString(R.plurals.engine_terminals_count, sessions, sessions)
            sessionsActive -> getString(R.string.engine_agent_running)
            else -> null
        }
        val wakeLabel = if (wakeLock?.isHeld == true) {
            R.string.engine_action_wake_release
        } else {
            R.string.engine_action_wake_acquire
        }
        return Notification.Builder(this, FGS_CHANNEL)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(if (detail == null) status else "$status · $detail")
            .setSmallIcon(R.drawable.ic_stat_opencode)
            .setContentIntent(open)
            .setOngoing(true)
            .setShowWhen(false)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .addAction(Notification.Action.Builder(null, getString(wakeLabel), wake).build())
            .addAction(Notification.Action.Builder(null, getString(R.string.engine_action_exit), exit).build())
            .build()
    }

    /**
     * Re-evaluates the foreground policy and panel content. Safe to call
     * from any thread: when the supervisor handler exists the decision runs
     * there, serialized with spawns and phase changes.
     */
    private fun refreshNotification() {
        if (stopped.get()) return
        if (::handler.isInitialized) {
            handler.post { syncForegroundState() }
        } else {
            syncForegroundState()
        }
    }

    /** Acquires/releases the user-controlled partial wake lock from the notification. */
    private fun toggleWakeLock() {
        val manager = getSystemService(PowerManager::class.java) ?: return
        val lock = wakeLock ?: manager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "OpenCode:engine").apply {
            setReferenceCounted(false)
        }
        wakeLock = lock
        if (lock.isHeld) {
            lock.release()
            Log.i(TAG, "wake lock released from notification")
        } else {
            lock.acquire()
            Log.i(TAG, "wake lock acquired from notification")
        }
        refreshNotification()
    }

    private fun releaseWakeLock() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    /**
     * Notification Exit: the same graceful teardown as swipe-away (broker stop
     * kills PTY children, engine child destroyed, wake lock released, service
     * and notification removed), run on the supervisor thread because
     * killEngine() can wait seconds for the child to die.
     */
    private fun shutdownFromNotification() {
        if (stopped.get()) return
        stopped.set(true)
        teardownStarted.set(true)
        setPhase(PHASE_STOPPING)
        State.set(null, null)
        Log.i(TAG, "exit requested from notification; stopping engine")
        handler.post {
            broker.stop()
            killEngine()
            releaseWakeLock()
            stopForeground(STOP_FOREGROUND_REMOVE)
            foregroundActive = false
            stopSelf()
            // The UI shares this process: leaving it alive would strand a
            // frozen terminal over a dead engine (the activity never
            // re-runs onCreate, so nothing respawns the service). Exit the
            // process like Termux's EXIT; a fresh launch cold-starts cleanly
            // with all on-disk session data intact.
            runCatching { MainActivity.instance?.finishAffinity() }
            android.os.Process.killProcess(android.os.Process.myPid())
        }
    }

    /**
     * Prepares Git's runtime support files before the engine spawns.
     *
     * Git normally finds its configuration, certificates, and helper programs
     * under distributor-owned paths (/etc, /usr/...) that nothing installs on
     * Android, so everything here is staged into the app's own files directory
     * and fed to Git through environment variables.
     */
    private fun stageGitSupport() {
        // A default identity in the SYSTEM config scope. A fresh device has no
        // ~/.gitconfig, so `git commit` would refuse without this; using the
        // lowest-precedence scope keeps any repository-level or user-level
        // configuration in charge once it exists (`git config --global` via the
        // shell tool writes to HOME, which overrides this).
        gitconfig = File(getFilesDir(), "gitconfig-system")
        // safe.directory: repositories on shared storage are owned by
        // media_rw, never the app UID, so git's dubious-ownership check
        // (CVE-2022-24765) rejects them with exit 128 while in-app Git
        // status/diff appear to work through other paths. The engine only
        // ever serves this device owner. The core also passes
        // -c safe.directory=* for repo-scoped invocations; this covers
        // discovery rev-parse and shells the user starts by hand.
        gitconfig.writeText(
            "[user]\n    name = OpenCode\n    email = opencode@localhost\n[safe]\n    directory = *\n",
        )
        // Mozilla's CA bundle for HTTPS remotes: libcurl, built with mbedTLS,
        // has no certificate search path of its own and Git passes this file
        // through as CURLOPT_CAINFO.
        cacert = File(getFilesDir(), "cacert.pem")
        assets.open("cacert.pem").use { source -> cacert.outputStream().use { source.copyTo(it) } }
        // Git resolves POSIX-named programs (`git`, `git-remote-https`) only by
        // exact name, but Android 10+ executes files exclusively from
        // nativeLibraryDir, where package extraction forces `lib*.so` names.
        // Symlink each library into a bin directory under the name Git looks
        // up: the kernel resolves the symlink to the executable file, PATH and
        // GIT_EXEC_PATH point the engine (and every Git child) here, and the
        // four remote-scheme names share one helper binary because
        // git-remote-http dispatches on the remote URL, not on argv[0].
        gitbin = File(getFilesDir(), "bin").apply { mkdirs() }
        // Git's compiled-in template path is the CI build directory; an empty
        // staged directory silences `templates not found` on every init/clone.
        templates = File(getFilesDir(), "templates").apply { mkdirs() }
        linkGitBin("git", "libgit.so")
        // Dashed helpers Git executes for local transport and maintenance.
        for (helper in listOf("git-upload-pack", "git-receive-pack", "git-upload-archive")) {
            linkGitBin(helper, "libgit.so")
        }
        for (scheme in listOf("http", "https", "ftp", "ftps")) {
            linkGitBin("git-remote-$scheme", "libgitremote.so")
        }
    }

    /** Creates one `bin/<name>` symlink pointing into nativeLibraryDir. */
    private fun linkGitBin(name: String, library: String) {
        val link = File(gitbin, name)
        // Re-point the link whenever its target differs. An install or in-app
        // update can move the package root -- Android assigns each installation
        // a randomized /data/app directory, so the previous symlink goes
        // dangling and `sh:`-resolved exec fails with "inaccessible or not
        // found" (rc 127). A dangling link is still a real directory entry, so
        // only comparing the resolved target catches this; a NOFOLLOW existence
        // check on a stale entry would wrongly skip the refresh on every boot.
        val target = File(applicationInfo.nativeLibraryDir, library).absolutePath
        // readlink on a missing, or non-symlink, entry raises ENOENT/EINVAL.
        val current = try {
            Os.readlink(link.absolutePath)
        } catch (_: ErrnoException) {
            null
        }
        if (current == target) return
        // Clean up either a stale link or leftover residue, then re-create.
        link.delete()
        Os.symlink(target, link.absolutePath)
    }

    /** Boots and supervises the engine: on exit it backoff-respawns (budget 5). */
    private fun spawnEngine() {
        if (stopped.get()) return
        spawnLock.withLock {
            if (stopped.get() || engine.get() != null) return
            val binary = File(applicationInfo.nativeLibraryDir, ENGINE_LIBRARY_NAME)
            if (!binary.exists()) {
                Log.e(TAG, "engine binary missing at ${binary.absolutePath}")
                State.set(null, null)
                setPhase(PHASE_FAILED)
                refreshNotification()
                return
            }
            val home = data.absolutePath
            // A fresh secret per engine lifetime; clients fetch it from the
            // service through the bridge, never over the network.
            val token = newToken()
            val environment = mapOf(
                "HOME" to home,
                "XDG_DATA_HOME" to home,
                "XDG_CACHE_HOME" to cache.absolutePath,
                "XDG_CONFIG_HOME" to config.absolutePath,
                "TMPDIR" to cacheDir.absolutePath,
                "PATH" to "${gitbin.absolutePath}:/system/bin:/system/xbin",
                "LANG" to "C.UTF-8",
                "GIT_EXEC_PATH" to gitbin.absolutePath,
                "GIT_CONFIG_SYSTEM" to gitconfig.absolutePath,
                "GIT_SSL_CAINFO" to cacert.absolutePath,
                "GIT_TEMPLATE_DIR" to templates.absolutePath,
                // No `less` exists on Android; without this `git log` dies with
                // "unable to execute pager 'less'" in the terminal.
                "GIT_PAGER" to "cat",
                "PAGER" to "cat",
                "OPENCODE_ANDROID_PTY_BROKER" to broker.address(),
                "OPENCODE_ANDROID_PTY_BROKER_TOKEN" to broker.token(),
                "OPENCODE_ANDROID_TERMINAL_WORKSPACE_FILE" to File(getFilesDir(), "terminal-workspace").absolutePath,
                "OPENCODE_ANDROID_TERMINAL_ENV" to File(getFilesDir(), "terminal.sh").absolutePath,
                "OPENCODE_PASSWORD" to token,
                "OPENCODE_DISABLE_UPDATE_CHECK" to "1",
            )
            val builder = ProcessBuilder(listOf(binary.absolutePath, "serve", "--hostname", LOOPBACK_HOST))
                .directory(workspace)
                .redirectErrorStream(false)
            builder.environment().clear()
            builder.environment().putAll(environment)
            val spawnAttempt = try {
                builder.start()
            } catch (exception: Exception) {
                Log.e(TAG, "engine spawn failed", exception)
                State.set(null, null)
                setPhase(PHASE_FAILED)
                refreshNotification()
                return
            }
            engine.set(spawnAttempt)
            // The stdout drain copies the password out of State when the bind
            // line arrives; publish it before the engine can print anything.
            State.set(null, token)
            thread(name = "opencode-engine-stdout") { drainLogs(spawnAttempt.inputStream) }
            thread(name = "opencode-engine-stderr") { drainLogs(spawnAttempt.errorStream) }
            watching(spawnAttempt)
            setPhase(PHASE_RUNNING)
            refreshNotification()
            Log.i(TAG, "engine spawned")
        }
    }

    /** Publishes the URL/token into State once the engine prints its bind line. */
    private fun drainLogs(stream: InputStream) {
        try {
            val reader = stream.bufferedReader(Charsets.UTF_8)
            reader.forEachLine { line ->
                // Engine output is diagnostic only; never let a credential
                // shaped like a URL query or Basic header reach logcat.
                Log.d(TAG, "engine: " + line.replace(AUTH_TOKEN_PATTERN, "auth_token=[redacted]").replace(BASIC_PATTERN, "Basic [redacted]"))
                // Serve prints `server listening on http://127.0.0.1:PORT`; the
                // password never has to be parsed because it was set in the env.
                LISTENING_REGEX.find(line)?.let { State.set(it.groupValues[1], State.password) }
            }
        } catch (caught: Throwable) {
            Log.d(TAG, "engine stream closed", caught)
        }
    }

    private fun watching(process: Process) {
        thread(name = "opencode-engine-watch") {
            val started = SystemClock.uptimeMillis()
            val code = runCatching { process.waitFor() }.getOrDefault(-1)
            // A crash before the bind line means the engine never became
            // usable. Retrying a deterministic startup crash five times only
            // delays the genuine failure screen (e.g. unsupported runtime),
            // so cap consecutive pre-ready exits at three attempts while
            // keeping the larger budget for mid-run crashes.
            val published = State.baseurl != null
            engine.compareAndSet(process, null)
            if (stopped.get()) return@thread
            Log.w(TAG, "engine exited code=$code")
            setPhase(PHASE_RESTARTING)
            refreshNotification()
            State.set(null, null)
            // Lets a hosting Activity re-run its sync poll; the supervisor's own
            // backoff respawn already covers crashes that did not take the
            // service down with the engine.
            State.onEngineDead?.invoke()
            // A run that survived this long is not a crash loop: start the
            // budget fresh so a later unrelated crash still gets retries.
            if (SystemClock.uptimeMillis() - started > STABLE_ENGINE_MS) restarts = 0
            startupFailures = if (published) 0 else startupFailures + 1
            restarts += 1
            if (restarts > 5 || startupFailures > 2) {
                Log.e(TAG, "engine restart budget exhausted; giving up")
                setPhase(PHASE_FAILED)
                refreshNotification()
                return@thread
            }
            val delay = 1000L shl minOf(restarts - 1, 4)
            handler.postDelayed({ spawnEngine() }, delay)
        }
    }

    private fun killEngine() {
        // Waits for an in-flight spawn so a teardown racing boot cannot leave
        // an orphan engine process behind after killEngine() returns.
        spawnLock.withLock {
            val process = engine.getAndSet(null) ?: return
            try {
                process.destroy()
            } catch (_: Exception) {}
            try {
                if (!process.waitFor(1500, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                    process.destroyForcibly()
                    process.waitFor(1000, java.util.concurrent.TimeUnit.MILLISECONDS)
                }
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
            if (stopped.get()) State.set(null, null)
        }
    }

    /** Updates the notification phase and the failure flag MainActivity polls. */
    private fun setPhase(phase: String) {
        enginePhase = phase
        State.engineFailed = phase == PHASE_FAILED
    }

    private fun newToken(): String {
        val bytes = ByteArray(32)
        SecureRandom().nextBytes(bytes)
        return android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP or android.util.Base64.URL_SAFE).trimEnd('=')
    }

    companion object {
        private const val TAG = "OpenCodeEngine"
        /** A run this long clears the crash budget instead of counting toward it. */
        private const val STABLE_ENGINE_MS = 60_000L
        /** How often the supervisor re-checks for busy agent sessions. */
        private const val ACTIVE_POLL_MS = 30_000L
        /** Ongoing engine notification; separate from the page's notify channel. */
        private const val FGS_CHANNEL = "opencode-engine"
        private const val FGS_NOTIFICATION_ID = 1
        const val ACTION_EXIT = "ai.opencode.android.action.EXIT"
        const val ACTION_TOGGLE_WAKELOCK = "ai.opencode.android.action.TOGGLE_WAKELOCK"
        private const val PHASE_STARTING = "starting"
        private const val PHASE_RUNNING = "running"
        private const val PHASE_RESTARTING = "restarting"
        private const val PHASE_STOPPING = "stopping"
        private const val PHASE_FAILED = "failed"
        const val ENGINE_LIBRARY_NAME = "libopencode.so"
        const val LOOPBACK_HOST = "127.0.0.1"
        val LISTENING_REGEX = Regex("""server listening on (\S+)""")
        val AUTH_TOKEN_PATTERN = Regex("""auth_token=[^&\s]+""")
        val BASIC_PATTERN = Regex("""Basic\s+[A-Za-z0-9+/=]+""")

        fun start(context: Context) {
            // onCreate promotes the service immediately; Android requires the
            // promotion to happen within five seconds of this call. Background
            // FGS-start restrictions throw; log instead of crashing the caller
            // (the splash gate then surfaces the genuine failure + Retry).
            try {
                context.startForegroundService(Intent(context, EngineService::class.java))
            } catch (caught: Exception) {
                Log.w(TAG, "could not start engine service", caught)
            }
        }
    }
}
