package ai.opencode.android

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams
import android.view.animation.AccelerateDecelerateInterpolator
import android.webkit.CookieManager
import android.webkit.DownloadListener
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import ai.opencode.android.EngineService.Companion.LOOPBACK_HOST
import org.json.JSONObject

/**
 * Shell activity hosting the engine's own web UI inside in-app Chromium the way
 * Electron's renderer sits above its main process. Every UI behaviour stays the
 * official one; this file only wires Android platform pieces (bridge, engine
 * credentials, permissions, downloads).
 */
class MainActivity : Activity() {
    private lateinit var container: FrameLayout
    private lateinit var splashLogo: ImageView
    private lateinit var splashError: TextView
    private var splashPulse: android.animation.ValueAnimator? = null
    private lateinit var webview: WebView
    private var bridge: Bridge? = null

    /** The shell's GitHub-based in-app update backend; the page drives it over the JS bridge. */
    val updateManager = UpdateManager(this, ::dispatchUpdate)

    /** Delivers one official updater status to the page. A load without a page drops it. */
    private fun dispatchUpdate(payload: JSONObject) {
        handler.post {
            if (!::webview.isInitialized) return@post
            val encoded = JSONObject.quote(payload.toString())
            webview.evaluateJavascript(
                "window.dispatchEvent(new CustomEvent('opencode-android-update', { detail: JSON.parse($encoded) }))",
                null,
            )
        }
    }

    /** Delivers one terminal workspace selection result to the settings page. */
    private fun dispatchWorkspace(payload: JSONObject) {
        handler.post {
            if (!::webview.isInitialized) return@post
            val encoded = JSONObject.quote(payload.toString())
            webview.evaluateJavascript(
                "window.dispatchEvent(new CustomEvent('opencode-android-workspace', { detail: JSON.parse($encoded) }))",
                null,
            )
        }
    }

    /** Delivers one Open Project picker result to the page. */
    private fun dispatchProject(payload: JSONObject) {
        handler.post {
            if (!::webview.isInitialized) return@post
            val encoded = JSONObject.quote(payload.toString())
            webview.evaluateJavascript(
                "window.dispatchEvent(new CustomEvent('opencode-android-project', { detail: JSON.parse($encoded) }))",
                null,
            )
        }
    }

    /** Opens the Storage Access Framework picker for an Open Project folder. */
    fun startProjectPicker(): Boolean {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION,
            )
        }
        return try {
            startActivityForResult(intent, PROJECT_CODE)
            true
        } catch (_: Exception) {
            false
        }
    }

    /** Opens the Storage Access Framework picker for a terminal workspace. */
    fun startTerminalWorkspacePicker(): Boolean {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION,
            )
        }
        return try {
            startActivityForResult(intent, WORKSPACE_CODE)
            true
        } catch (_: Exception) {
            false
        }
    }

    /** Opens the Android grant shared folders need, and refreshes on return. */
    fun openTerminalWorkspaceSettings(): Boolean {
        awaitingWorkspaceAccess = true
        return TerminalWorkspace.requestAccess(this)
    }

    private val handler = Handler(Looper.getMainLooper())
    private var attempts = 0
    /** Credentials the WebView was last navigated with: edge of a resync. */
    private var lastLoaded: Pair<String, String>? = null
    /** Last committed page route; the dead renderer cannot be asked for it. */
    private var currentPageUrl: String? = null
    /** Whether the page has had its first live engine navigation yet. */
    private var loadedOnce = false
    /** True between onStart/onStop: recovery work only runs while visible. */
    private var foreground = false
    /** The current WebView's renderer is dead and the view must be rebuilt. */
    private var rendererDead = false
    /** Renderer rebuild budget, three per minute (prevents a reload loop under memory pressure). */
    private var rendererRecoveries = 0
    private var lastRendererRecovery = 0L
    /** Root-mount retry budget for a page whose module scripts reset during engine warm-up. */
    private var bootRetries = 0
    /** True while the all-files/legacy storage grant screen is in front. */
    private var awaitingWorkspaceAccess = false

    /** File chooser callback handed over by the page through the chrome client. */
    private var fileChooserCallback: ValueCallback<Array<Uri>>? = null

    /** WebView mic request parked until the Android runtime dialog resolves. */
    private var pendingMicRequest: PermissionRequest? = null

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        instance = this
        container = FrameLayout(this)
        setContentView(container)
        // Official startup experience (desktop LoadingSplash stable variant):
        // the Splash mark centered on the deep background, pulsing opacity.
        // No attribution copy here â€” the single FX line lives in About.
        val dp = resources.displayMetrics.density
        splashLogo = ImageView(this).apply { setImageResource(R.drawable.splash_logo) }
        container.addView(splashLogo, FrameLayout.LayoutParams((64 * dp).toInt(), (80 * dp).toInt(), Gravity.CENTER))
        // Tailwind animate-pulse over opacity-50: full 1.0 â†’ 0.5 â†’ 1.0 cycle.
        splashPulse = android.animation.ValueAnimator.ofFloat(1f, 0.5f).apply {
            duration = 2000
            repeatCount = android.animation.ValueAnimator.INFINITE
            repeatMode = android.animation.ValueAnimator.REVERSE
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener { animation -> splashLogo.alpha = animation.animatedValue as Float }
        }
        splashPulse?.start()
        splashError = TextView(this).apply {
            text = getString(R.string.splash_failed)
            textSize = 14f
            setTextColor(getColor(R.color.splash_text))
            gravity = Gravity.CENTER
            translationY = 96 * dp
            visibility = View.GONE
        }
        container.addView(splashError, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        // The page's notify() (original UI platform layer) posts momentary
        // notifications when sessions finish; SDK 33+ requires the runtime
        // permission. Only the permanent engine service notification is gone.
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), PERMISSION_CODE)
        }
        // Launches the engine alongside the first UI, and reconciles whenever
        // the activity returns to the foreground (see onStart).
        EngineService.State.onEngineDead = { handler.post { armSync(0) } }
        setupWebview()
        // Start the supervisor after the WebView has been constructed. On a
        // slow or cold device that construction can take long enough that a
        // service start queued before it looks like a blocked service; the
        // engine is only needed once the page begins polling anyway.
        EngineService.start(this)
        armSync(250)
    }

    override fun onStart() {
        super.onStart()
        foreground = true
        if (splashLogo.visibility == View.VISIBLE) splashPulse?.resume()
        // No-op while the supervisor is healthy. Some OEM power managers (MIUI)
        // stop plain started services when the app idles, which takes the
        // engine with it; a foreground return always re-attaches a fresh one.
        EngineService.start(this)
        if (rendererDead) {
            // A user-driven return is a fresh start: retry once even when the
            // previous visible attempt exhausted the rebuild budget.
            rendererRecoveries = 0
            scheduleRendererRecovery()
            return
        }
        armSync(400)
    }

    override fun onResume() {
        super.onResume()
        // A return to the app must reconcile the engine even when onStart did
        // not fire (for example a translucent system screen or a process
        // unfrozen from the cached-app freezer). syncPoll is a no-op while the
        // page already runs on the live engine.
        if (!rendererDead) armSync(0)
        if (!awaitingWorkspaceAccess) return
        awaitingWorkspaceAccess = false
        // The user may have toggled All files access in system settings; the
        // settings page must see the new grant without being reopened.
        dispatchWorkspace(TerminalWorkspace.info(this))
    }

    /** Keeps exactly one engine reconciliation runnable queued. */
    private fun armSync(delay: Long) {
        handler.removeCallbacks(syncPoll)
        handler.postDelayed(syncPoll, delay)
    }

    override fun onStop() {
        foreground = false
        // The poll re-arms itself every 250 ms while the engine is not up; an
        // invisible activity must not keep that timer (or this activity) alive.
        handler.removeCallbacks(syncPoll)
        // The splash pulse is an infinite animator; an invisible activity must
        // not keep drawing frames while waiting for the engine.
        if (splashLogo.visibility == View.VISIBLE) splashPulse?.pause()
        super.onStop()
    }

    override fun onDestroy() {
        if (instance === this) {
            instance = null
            // The supervisor callback captures this activity; without clearing
            // it a closed activity stays reachable from the service singleton.
            EngineService.State.onEngineDead = null
        }
        handler.removeCallbacksAndMessages(null)
        splashPulse?.cancel()
        if (::webview.isInitialized) {
            container.removeView(webview)
            webview.destroy()
        }
        super.onDestroy()
    }

    override fun onTrimMemory(level: Int) {
        // Diagnostic only: correlates renderer deaths with the platform's own
        // pressure levels during device battery runs (AUDIT Â§10 performance).
        Log.i(TAG, "memory pressure level=$level")
        super.onTrimMemory(level)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        dispatchNotificationClick(intent)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (webview.canGoBack()) {
            webview.goBack()
            return
        }
        super.onBackPressed()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == WORKSPACE_CODE) {
            val uri = if (resultCode == RESULT_OK) data?.data else null
            dispatchWorkspace(TerminalWorkspace.pick(this, uri))
            return
        }
        if (requestCode == PROJECT_CODE) {
            val uri = if (resultCode == RESULT_OK) data?.data else null
            dispatchProject(TerminalWorkspace.projectPick(this, uri))
            return
        }
        if (requestCode != CHOOSER_CODE) {
            super.onActivityResult(requestCode, resultCode, data)
            return
        }
        val callback = fileChooserCallback ?: return
        fileChooserCallback = null
        val picked = data?.data
        callback.onReceiveValue(if (resultCode == RESULT_OK && picked != null) arrayOf(picked) else null)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        if (requestCode == TerminalWorkspace.STORAGE_PERMISSION_CODE) {
            dispatchWorkspace(TerminalWorkspace.info(this))
            return
        }
        if (requestCode != MIC_PERMISSION_CODE) {
            super.onRequestPermissionsResult(requestCode, permissions, grantResults)
            return
        }
        val request = pendingMicRequest ?: return
        pendingMicRequest = null
        if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            request.grant(arrayOf(PermissionRequest.RESOURCE_AUDIO_CAPTURE))
        } else {
            request.deny()
        }
    }

    // Webview wiring -----------------------------------------------------------

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebview() {
        webview = WebView(this)
        // The engine serves its embedded UI from memory; a disk-cached page can
        // outlive an APK update, boot the previous bundle and re-register its
        // service worker. Every launch starts from the engine's current archive.
        webview.clearCache(true)
        webview.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            mediaPlaybackRequiresUserGesture = false
            userAgentString = "$userAgentString OpenCodeAndroid/1.0"
            // The UI is served over loopback and needs no local-file or
            // content-provider access. Deny both so a crafted page cannot read
            // app-private files through file:// URLs.
            allowFileAccess = false
            allowContentAccess = false
            allowFileAccessFromFileURLs = false
            allowUniversalAccessFromFileURLs = false
            javaScriptCanOpenWindowsAutomatically = false
            setGeolocationEnabled(false)
            mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
        }
        val cookies = CookieManager.getInstance()
        cookies.setAcceptCookie(true)
        cookies.setAcceptThirdPartyCookies(webview, true)
        // Devtools for cross-checking the in-app Chromium on a debug build only.
        if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            WebView.setWebContentsDebuggingEnabled(true)
        }
        webview.webViewClient = EngineWebviewClient()
        webview.webChromeClient = EngineChromeClient()
        webview.setDownloadListener(EngineDownloadListener())
        bridge = Bridge(this)
        webview.addJavascriptInterface(bridge!!, JS_BRIDGE)
        webview.visibility = View.GONE
        container.addView(webview, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    /**
     * Loads the WebView once an engine publishes its bind line, and re-navigates
     * whenever it finds a NEW engine lifetime: a new token means the previous
     * engine (and its sockets) are gone. Same credentials means the page in
     * front of the user is already served by the live engine, so the poll
     * leaves it untouched.
     */
    private val syncPoll: Runnable = object : Runnable {
        override fun run() {
            if (!foreground) return
            val url = EngineService.State.baseurl
            val password = EngineService.State.password
            if (url != null && password != null) {
                val fresh = url to password
                if (fresh != lastLoaded) {
                    lastLoaded = fresh
                    loadedOnce = true
                    bootRetries = 0
                    splashPulse?.cancel()
                    splashLogo.visibility = View.GONE
                    webview.visibility = View.VISIBLE
                    webview.loadUrl(authUrl(url, password))
                }
                return
            }
            attempts += 1
            // Only the first boot surfaces an error and stops polling; later
            // syncs keep waiting for engine changes regardless of the budget.
            if (attempts > 240 && !loadedOnce) {
                splashError.visibility = View.VISIBLE
                return
            }
            handler.postDelayed(this, 250)
        }
    }

    /**
     * ANDROID PORT: a WebView renderer killed under memory pressure takes the
     * whole app process with it unless the client claims the death
     * (`onRenderProcessGone` returning true). The engine, sessions and this
     * activity live outside the renderer, so the correct recovery is to drop
     * the dead view and build a fresh one on the same URL. The engine is
     * untouched; only the Chromium renderer is replaced.
     */
    private fun scheduleRendererRecovery() {
        val now = SystemClock.uptimeMillis()
        if (now - lastRendererRecovery > 60_000L) rendererRecoveries = 0
        lastRendererRecovery = now
        if (rendererRecoveries >= 3) {
            Log.e(TAG, "renderer died repeatedly; keeping the splash until the next foreground return")
            splashError.visibility = View.VISIBLE
            return
        }
        rendererRecoveries += 1
        handler.postDelayed({ if (foreground && rendererDead) rebuildWebview() }, 500L * rendererRecoveries)
    }

    private fun rebuildWebview() {
        if (!rendererDead || isFinishing || isDestroyed) return
        rendererDead = false
        val current = currentPageUrl
        val password = EngineService.State.password
        container.removeView(webview)
        webview.destroy()
        setupWebview()
        if (current != null && password != null && Uri.parse(current)?.host == LOOPBACK_HOST) {
            webview.visibility = View.VISIBLE
            webview.loadUrl(authUrl(current, password, cacheBust = true))
            return
        }
        lastLoaded = null
        syncPoll.run()
    }

    /**
     * Loopback URL carrying the credentials the app entry consumes through
     * `?auth_token=` (base64 of `opencode:<password>`, percent-encoded: the
     * WHATWG URLSearchParams parses a literal `+` as a space).
     */
    private fun authUrl(baseurl: String, password: String, cacheBust: Boolean = false): String {
        val credentials = "opencode:$password"
        val token = Base64.encodeToString(credentials.toByteArray(Charsets.UTF_8), Base64.DEFAULT).trim()
        val parsed = Uri.parse(baseurl)
        val builder = parsed.buildUpon()
            .encodedPath(parsed.encodedPath?.takeUnless { it.isEmpty() } ?: "/")
            .clearQuery()
        for (name in parsed.queryParameterNames) {
            if (name == "auth_token" || name == "oc_reload") continue
            for (value in parsed.getQueryParameters(name)) builder.appendQueryParameter(name, value)
        }
        builder.appendQueryParameter("auth_token", token)
        if (cacheBust) builder.appendQueryParameter("oc_reload", System.currentTimeMillis().toString())
        return builder.build().toString()
    }

    /** URL with the auth token removed so it can be written to logcat. */
    private fun redactAuthToken(url: String): String {
        val parsed = Uri.parse(url) ?: return url
        if (parsed.getQueryParameter("auth_token") == null) return url
        val builder = parsed.buildUpon().clearQuery()
        for (name in parsed.queryParameterNames) {
            if (name == "auth_token") continue
            for (value in parsed.getQueryParameters(name)) builder.appendQueryParameter(name, value)
        }
        return builder.build().toString()
    }

    /**
     * ANDROID PORT: retires a PWA service worker left behind by a previous
     * install. Such a worker keeps answering navigations with its precached
     * index.html, so an updated build boots the previous UI instead of the
     * engine's current one (blank on WebViews without the ES2023 array
     * methods, AUDIT Â§4 #17/#18). The page entry never registers the worker
     * on Android; this cleans up what older builds left. It runs after every
     * loopback load and, when nothing is registered, costs one
     * evaluateJavascript roundtrip. A non-zero count is reported through the
     * bridge (onServiceWorkerRetired) because evaluateJavascript serializes
     * the async script's Promise instead of awaiting it, so its completion
     * callback never sees the count.
     */
    private fun retireServiceWorker(view: WebView, url: String) {
        if (Uri.parse(url)?.host != LOOPBACK_HOST) return
        val script =
            """
            (async () => {
              if (!("serviceWorker" in navigator)) return
              let retired = 0
              // A stale page registers its worker on load; sweep briefly so a
              // registration that lands while cleaning up is removed too.
              await new Promise((resolve) => setTimeout(resolve, 200))
              for (let pass = 0; pass < 5; pass++) {
                const registrations = await navigator.serviceWorker.getRegistrations()
                const keys = await caches.keys()
                if (!registrations.length && !keys.length) break
                for (const registration of registrations) {
                  if (await registration.unregister()) retired += 1
                }
                for (const key of keys) {
                  if (await caches.delete(key)) retired += 1
                }
                await new Promise((resolve) => setTimeout(resolve, 100))
              }
              if (retired > 0) window.OpenCodeAndroid?.serviceWorkerRetired?.(retired)
            })()
            """.trimIndent()
        view.evaluateJavascript(script, null)
    }

    /**
     * ANDROID PORT: WebView's onDownloadStart carries no filename for a
     * `blob:` download â€” the `<a download>` attribute never reaches the
     * callback and a blob url is opaque, so it has no path segment either.
     * Record the attribute at click time in the page; fetchUnknownScheme
     * reads it back when it hands the bytes to the bridge. Reinstalled after
     * every loopback load; the guard makes repeat installs no-ops.
     */
    private fun installDownloadNameRecorder(view: WebView, url: String) {
        if (Uri.parse(url)?.host != LOOPBACK_HOST) return
        val script =
            """
            (() => {
              if (window.__ocDownloadNames) return
              window.__ocDownloadNames = Object.create(null)
              document.addEventListener("click", (event) => {
                const target = event.target
                const anchor = target && target.closest ? target.closest("a[download]") : null
                if (!anchor || !anchor.download) return
                const href = anchor.href
                if (href.startsWith("blob:") || href.startsWith("data:")) {
                  window.__ocDownloadNames[href] = anchor.download
                }
              }, { capture: true })
            })()
            """.trimIndent()
        view.evaluateJavascript(script, null)
    }

    /**
     * ANDROID PORT: called from the page's retire script through the bridge
     * once stale service worker state is gone (AUDIT Â§4 #18). Reloads onto
     * the engine's current UI; the reloaded page finds nothing to retire, so
     * the cycle cannot repeat.
     */
    fun onServiceWorkerRetired(count: Int) {
        Log.i(TAG, "retired $count stale service worker entries, reloading")
        if (!::webview.isInitialized) return
        val password = EngineService.State.password
        val current = webview.url
        if (password != null && current != null && Uri.parse(current)?.host == LOOPBACK_HOST) {
            // The SPA strips ?auth_token= after boot, so a plain reload loses
            // the engine credentials and shows the pairing screen. Re-append
            // the token to the current route and bypass any cached old page.
            webview.loadUrl(authUrl(current, password, cacheBust = true))
        } else {
            webview.reload()
        }
    }

    /**
     * ANDROID PORT: on a slow cold start the engine can publish its bind line
     * while still warming, resetting the UI's module-script requests. The HTML
     * then paints its background with an empty #root and no error surface.
     * Reload once the renderer is idle; a mounted root resets the budget, and
     * a fresh engine lifetime resets it too, so a broken install cannot loop.
     */
    private fun verifyUiMounted(view: WebView, url: String) {
        if (Uri.parse(url)?.host != LOOPBACK_HOST) return
        handler.postDelayed({
            if (!foreground || !::webview.isInitialized || view !== webview) return@postDelayed
            view.evaluateJavascript("(document.getElementById('root')?.childElementCount ?? 0).toString()") { value ->
                val mounted = value?.trim('"')?.toIntOrNull()?.let { it > 0 } ?: true
                if (mounted) {
                    bootRetries = 0
                    return@evaluateJavascript
                }
                if (bootRetries >= 2) {
                    Log.e(TAG, "UI did not mount after $bootRetries reloads")
                    return@evaluateJavascript
                }
                val password = EngineService.State.password ?: return@evaluateJavascript
                val current = currentPageUrl ?: return@evaluateJavascript
                bootRetries += 1
                Log.w(TAG, "UI not mounted; reloading (attempt $bootRetries)")
                webview.loadUrl(authUrl(current, password, cacheBust = true))
            }
        }, 2000L)
    }

    private inner class EngineWebviewClient : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val url = request.url
            // Loopback serves the engine: navigate in-app. Everything else goes
            // out to the system (browser, mail) rather than chainloading views.
            if (url.host == LOOPBACK_HOST) return false
            bridge?.openExternal(url.toString())
            return true
        }

        override fun onPageFinished(view: WebView, url: String) {
            // The first load carries ?auth_token=...; a token in logcat would be
            // readable by other adb clients, so strip it from this log only.
            Log.i(TAG, "page finished: ${redactAuthToken(url)}")
            if (Uri.parse(url)?.host == LOOPBACK_HOST) {
                currentPageUrl = url
                // The page's updater starts with no state and its settings
                // control stays disabled until one arrives; replay ours so a
                // fresh load can always check, and a running install survives
                // a reload. A later state event still wins.
                dispatchUpdate(updateManager.initialState())
            }
            retireServiceWorker(view, url)
            installDownloadNameRecorder(view, url)
            verifyUiMounted(view, url)
        }

        override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
            if (Uri.parse(url)?.host == LOOPBACK_HOST) currentPageUrl = url
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            // Returning false (the default) kills the app process. A renderer
            // killed under memory pressure must not take the engine and the
            // user's session with it; rebuild the view instead.
            Log.e(TAG, "renderer gone crashed=${detail.didCrash()} priority=${detail.rendererPriorityAtExit()}")
            if (view !== webview) return true
            rendererDead = true
            if (foreground) scheduleRendererRecovery()
            return true
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            Log.w(TAG, "resource error ${request.url}: ${error.description}")
        }
    }

    private inner class EngineChromeClient : WebChromeClient() {
        override fun onConsoleMessage(message: android.webkit.ConsoleMessage): Boolean {
            // Console output can contain provider data or credentials. Keep it
            // for debug builds only; release logcat stays clean.
            if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0) {
                Log.d(
                    TAG,
                    "console ${message.sourceId() ?: "inline"}:${message.lineNumber()} [${message.messageLevel()}] ${message.message()}",
                )
            }
            return true
        }

        override fun onShowFileChooser(
            view: WebView,
            callback: ValueCallback<Array<Uri>>,
            params: FileChooserParams,
        ): Boolean {
            if (fileChooserCallback != null) {
                callback.onReceiveValue(null)
                return true
            }
            val types = params.acceptTypes
                ?.filter { it.isNotEmpty() }
                ?.toTypedArray()
                ?.takeIf { it.isNotEmpty() }
                ?: arrayOf("*/*")
            val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = types.first()
                if (types.size > 1) putExtra(Intent.EXTRA_MIME_TYPES, types)
            }
            fileChooserCallback = callback
            return try {
                startActivityForResult(Intent.createChooser(intent, ""), CHOOSER_CODE)
                true
            } catch (caught: Exception) {
                fileChooserCallback = null
                callback.onReceiveValue(null)
                false
            }
        }

        override fun onPermissionRequest(request: PermissionRequest) {
            // The engine UI only ever asks for microphone capture (voice input).
            val wantsAudio = request.resources.any { it == PermissionRequest.RESOURCE_AUDIO_CAPTURE }
            if (!wantsAudio) {
                request.deny()
                return
            }
            runOnUiThread {
                if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                    request.grant(arrayOf(PermissionRequest.RESOURCE_AUDIO_CAPTURE))
                } else {
                    // Translate the WebView prompt into the app-level runtime
                    // dialog; only one WebView request can wait at a time.
                    val parked = pendingMicRequest
                    if (parked != null) {
                        request.deny()
                        return@runOnUiThread
                    }
                    pendingMicRequest = request
                    requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), MIC_PERMISSION_CODE)
                }
            }
        }
    }

    private inner class EngineDownloadListener : DownloadListener {
        override fun onDownloadStart(
            url: String,
            userAgent: String,
            contentDisposition: String,
            mimetype: String,
            contentLength: Long,
        ) {
            // The engine's own download requests go to the system download
            // manager; the loopback URL carries its auth token and stays local.
            if (!url.startsWith("http:") && !url.startsWith("https:")) {
                // ANDROID PORT: DownloadManager.Request's constructor throws
                // for every other scheme, and a thrown exception here kills
                // the app (verified crash: data_app_crash 2026-11-01,
                // `Can not handle uri: blob:http://127.0.0.1:<port>/...`).
                // The page fulfils such downloads itself: it can fetch the
                // blob and hand the bytes through the bridge. For blob urls
                // the callback carries no disposition filename (verified:
                // falls back to the generic name), so the recorder installed
                // at click time supplies the `<a download>` attribute.
                Log.i(TAG, "bridge download name disposition=${contentDisposition ?: "-"}")
                fetchUnknownScheme(url, mimetype, downloadName(contentDisposition, url))
                return
            }
            val manager = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            val name = Uri.parse(url)
                .lastPathSegment
                ?.takeIf { it.isNotBlank() && !it.contains("?", ignoreCase = false) }
                ?: "opencode-download.bin"
            try {
                val request = DownloadManager.Request(Uri.parse(url))
                    .setTitle(name)
                    .setDescription(getString(R.string.app_name))
                    .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                    .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name)
                if (EngineService.State.password != null && url.startsWith("http://$LOOPBACK_HOST")) {
                    request.addRequestHeader("Authorization", "Basic ${Base64.encodeToString(
                        "opencode:${EngineService.State.password}".toByteArray(Charsets.UTF_8),
                        Base64.NO_WRAP,
                    ).trim()}")
                }
                manager.enqueue(request)
            } catch (caught: Exception) {
                Log.w(TAG, "download enqueue failed", caught)
                // Construction can also fail on a valid-looking scheme the
                // installed DownloadManager rejects; the page fetch is the
                // same escape hatch.
                fetchUnknownScheme(url, mimetype, downloadName(contentDisposition, url))
            }
        }

        /**
         * Asks the page to fetch a url the DownloadManager cannot (`blob:`,
         * `data:`), encode it, and call the bridge's `saveDownload`; a toast
         * reports the result. Runs in the page's frame, so the loopback origin
         * is the caller and no credentials are involved.
         */
        private fun fetchUnknownScheme(url: String, mimetype: String?, name: String) {
            // The url and mimetype go through JSONObject.quote, so a crafted
            // value cannot break out of the string literal. A 24 MB cap keeps
            // the bridge's decode and JNI string copy from starving the
            // process; larger payloads would be a separate feature.
            val mime = mimetype.orEmpty()
            val script = "(async () => {" +
                "try {" +
                "const response = await fetch(${org.json.JSONObject.quote(url)});" +
                "if (!response.ok) throw new Error('HTTP ' + response.status);" +
                "const bytes = new Uint8Array(await response.arrayBuffer());" +
                "if (bytes.length > " + BRIDGE_DOWNLOAD_MAX + ") throw new Error('too large');" +
                "let binary = '';" +
                "for (let index = 0; index < bytes.length; index += 0x8000) {" +
                "binary += String.fromCharCode.apply(null, bytes.subarray(index, index + 0x8000));" +
                "}" +
                "const suggested = window.__ocDownloadNames?.[${org.json.JSONObject.quote(url)}] ?? ${org.json.JSONObject.quote(name)};" +
                "window.OpenCodeAndroid?.saveDownload(suggested, ${org.json.JSONObject.quote(mime)}, btoa(binary));" +
                "} catch (error) {" +
                "console.warn('[opencode-android] bridge download failed', error);" +
                "}" +
                "})()"
            handler.post {
                if (::webview.isInitialized) webview.evaluateJavascript(script, null)
            }
        }

        /**
         * The filename for a non-http download: the content disposition's
         * `filename=` when the engine sent one (the `<a download>` attribute
         * lands there), else the url's last path segment, else the fallback
         * name DownloadManager would have used.
         */
        private fun downloadName(contentDisposition: String?, url: String): String {
            val fromDisposition = contentDisposition
                ?.let { FILENAME_PATTERN.find(it)?.groupValues?.get(1) }
                ?.trim()
                ?.trim('"')
                ?.takeIf { it.isNotBlank() && !it.contains('/') && !it.contains('\\') }
            if (fromDisposition != null) return fromDisposition
            val fromUrl = Uri.parse(url).lastPathSegment
                ?.takeIf { it.isNotBlank() && !it.contains('?') }
            return fromUrl ?: "opencode-download.bin"
        }
    }

    // Notifications ---------------------------------------------------------------

    private fun dispatchNotificationClick(intent: Intent) {
        val title = intent.getStringExtra(EXTRA_NOTIFICATION_TITLE) ?: return
        if (!webview.isAttachedToWindow) return
        webview.evaluateJavascript(
            "window.dispatchEvent(new CustomEvent('opencode-android-notification-click', { detail: ${org.json.JSONObject.quote(title)} }))",
            null,
        )
    }

    companion object {
        private const val TAG = "OpenCodeActivity"
        private const val JS_BRIDGE = "OpenCodeAndroid"
        const val EXTRA_NOTIFICATION_TITLE = "opencode-notification-title"
        private const val CHOOSER_CODE = 9001
        private const val PERMISSION_CODE = 9002
        private const val MIC_PERMISSION_CODE = 9003
        private const val WORKSPACE_CODE = 9004
        private const val PROJECT_CODE = 9006

        /** The page-fetch bridge download cap, in bytes (see fetchUnknownScheme). */
        private const val BRIDGE_DOWNLOAD_MAX = 24L * 1024 * 1024

        /** `filename=` / `filename*=` from a content-disposition header. */
        private val FILENAME_PATTERN = Regex("""filename\*?=(?:UTF-8'')?["']?([^"';]+)["']?""", RegexOption.IGNORE_CASE)

        /** The live activity, for pieces that run outside it (the update result receiver). */
        var instance: MainActivity? = null
    }
}
