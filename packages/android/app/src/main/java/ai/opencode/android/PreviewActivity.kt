package ai.opencode.android

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView

/**
 * Live preview for loopback development servers (the upstream desktop
 * browser pane is Electron-only; on Android the closest genuine surface is
 * a native WebView over the same loopback interface the engine uses).
 *
 * Only http(s) URLs on 127.0.0.1/localhost/[::1] are accepted — anything
 * else never reaches this activity (Bridge.openBrowser routes outward).
 * The preview WebView deliberately gets NO JavaScript bridge: previewed
 * pages are untrusted local content and must not reach the shell.
 */
class PreviewActivity : Activity() {
    private lateinit var webview: WebView
    private lateinit var progress: ProgressBar
    private lateinit var errorView: TextView
    private lateinit var titleView: TextView
    private var url: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val target = intent.getStringExtra(EXTRA_URL)
        val uri = target?.let(Uri::parse)
        if (uri == null || !isLoopback(uri)) {
            finish()
            return
        }
        url = target

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val toolbar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#FF1A1A1A"))
            val pad = (8 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, pad / 2)
        }
        val close = android.widget.Button(this).apply {
            text = "✕"
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.TRANSPARENT)
            contentDescription = getString(R.string.preview_close)
            setOnClickListener { finish() }
        }
        titleView = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 13f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
            val weight = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            layoutParams = weight
        }
        val reload = android.widget.Button(this).apply {
            text = "↻"
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.TRANSPARENT)
            contentDescription = getString(R.string.preview_reload)
            setOnClickListener { webview.reload() }
        }
        toolbar.addView(close)
        toolbar.addView(titleView)
        toolbar.addView(reload)
        root.addView(toolbar)

        val body = FrameLayout(this)
        progress = ProgressBar(this).apply { visibility = android.view.View.GONE }
        body.addView(
            progress,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER),
        )
        errorView = TextView(this).apply {
            text = getString(R.string.preview_unavailable)
            textSize = 14f
            gravity = Gravity.CENTER
            visibility = android.view.View.GONE
        }
        body.addView(errorView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        root.addView(body, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)

        webview = WebView(this)
        configurePreview(webview, body)
        titleView.text = target
        webview.loadUrl(target)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configurePreview(view: WebView, body: FrameLayout) {
        view.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = false
            allowContentAccess = false
            allowFileAccessFromFileURLs = false
            allowUniversalAccessFromFileURLs = false
            javaScriptCanOpenWindowsAutomatically = false
            setGeolocationEnabled(false)
            mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
        }
        view.webChromeClient = object : WebChromeClient() {
            override fun onReceivedTitle(v: WebView, title: String?) {
                if (!title.isNullOrBlank()) titleView.text = title
            }

            override fun onProgressChanged(v: WebView, newProgress: Int) {
                progress.visibility = if (newProgress in 1..99) android.view.View.VISIBLE else android.view.View.GONE
            }
        }
        view.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(v: WebView, request: WebResourceRequest): Boolean {
                val dest = request.url
                // Stay in-app only on loopback; outward http(s) goes to the
                // system browser so previews cannot become a phishing surface.
                if (isLoopback(dest)) return false
                if (dest.scheme == "http" || dest.scheme == "https") {
                    startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, dest))
                    return true
                }
                return true
            }

            override fun onPageFinished(v: WebView, finished: String) {
                progress.visibility = android.view.View.GONE
                errorView.visibility = android.view.View.GONE
            }

            override fun onReceivedError(v: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) {
                    progress.visibility = android.view.View.GONE
                    errorView.visibility = android.view.View.VISIBLE
                }
            }
        }
        body.addView(view, 0, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    override fun onDestroy() {
        if (::webview.isInitialized) {
            webview.stopLoading()
            webview.destroy()
        }
        super.onDestroy()
    }

    companion object {
        const val EXTRA_URL = "ai.opencode.android.preview.URL"

        fun isLoopback(uri: Uri): Boolean {
            val host = uri.host?.lowercase() ?: return false
            return host == "127.0.0.1" || host == "localhost" || host == "::1"
        }
    }
}
