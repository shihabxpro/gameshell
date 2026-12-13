package com.shihab.gameshell

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/**
 * A browser shell built around one game.
 *
 * There is no address bar and no tab strip: the page always owns the whole
 * screen, the system bars stay hidden, and rotating the phone never recreates
 * the activity, so a running game is never reloaded or reset.
 */
class MainActivity : AppCompatActivity() {

    private companion object {
        const val DEFAULT_URL = "https://baperrasta.com/"
        const val PREFS = "gameshell"
        const val KEY_URL = "last_url"
        const val KEY_HOME_SEEN = "home_seen"
        const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

        // A regular Chrome mobile user agent, without the "; wv" marker that
        // makes Google refuse sign-in inside a WebView.
        const val CHROME_UA =
            "Mozilla/5.0 (Linux; Android 14; Pixel 7) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
    }

    private lateinit var root: FrameLayout
    private lateinit var web: WebView
    private lateinit var fullscreenHost: FrameLayout
    private lateinit var bar: LinearLayout
    private lateinit var home: ScrollView
    private lateinit var urlField: EditText
    private lateinit var progress: ProgressBar
    private lateinit var panel: GamePanel
    private lateinit var panelToggle: TextView

    private var customViewCallback: WebChromeClient.CustomViewCallback? = null
    private var barVisible = false

    private val main = Handler(Looper.getMainLooper())
    private val autoHideBar = Runnable { showBar(false) }
    private val rehideBars = Runnable { hideSystemBars() }

    private val prefs by lazy { getSharedPreferences(PREFS, MODE_PRIVATE) }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        AdBlocker.load(this)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_FULL_USER
        buildUi()
        hideSystemBars()
        loadUrl(prefs.getString(KEY_URL, DEFAULT_URL) ?: DEFAULT_URL)
    }

    // ---------------------------------------------------------------- UI

    private fun buildUi() {
        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }

        web = WebView(this)
        configureWebView()
        root.addView(web, FrameLayout.LayoutParams(MATCH, MATCH))

        fullscreenHost = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            visibility = View.GONE
        }
        root.addView(fullscreenHost, FrameLayout.LayoutParams(MATCH, MATCH))

        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progressDrawable?.setTint(accent())
            visibility = View.GONE
        }
        root.addView(
            progress,
            FrameLayout.LayoutParams(MATCH, dp(3), Gravity.TOP),
        )

        // Invisible 20dp handle along the top edge: a tap here opens the bar.
        root.addView(
            View(this).apply {
                setBackgroundColor(Color.TRANSPARENT)
                setOnClickListener { toggleBar() }
            },
            FrameLayout.LayoutParams(MATCH, dp(20), Gravity.TOP),
        )

        bar = buildBar()
        root.addView(bar, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.TOP))

        home = buildHome()
        root.addView(home, FrameLayout.LayoutParams(MATCH, MATCH))
        if (prefs.getBoolean(KEY_HOME_SEEN, false)) home.visibility = View.GONE
        else home.visibility = View.VISIBLE

        panel = GamePanel(
            this,
            root,
            object : GamePanel.Actions {
                override fun onRotate() = rotate()
                override fun onReload() = web.reload()
                override fun onHome() = openHome()
            },
        )
        panel.attach()
        panelToggle.text = panelLabel(panel.isBubbleVisible())
        updatePanelVisibility()

        setContentView(root)

        // A tap near the top edge reveals the system bars; put them back so the
        // game keeps the whole screen, unless the keyboard is open.
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val ime = insets.isVisible(WindowInsetsCompat.Type.ime())
            if (!ime && insets.isVisible(WindowInsetsCompat.Type.systemBars())) {
                main.removeCallbacks(rehideBars)
                main.postDelayed(rehideBars, 900)
            }
            insets
        }
    }

    private fun buildBar(): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setBackgroundColor(0xE612161F.toInt())
            visibility = View.GONE
        }
        row.addView(barButton("◀") { if (web.canGoBack()) web.goBack() })
        row.addView(barButton("⟳") { web.reload() })
        row.addView(barButton("⇄") { rotate() })
        row.addView(barButton("⌂") { openHome() })
        row.addView(barButton("▾") { showBar(false) })
        return row
    }

    private fun barButton(label: String, action: () -> Unit): TextView =
        TextView(this).apply {
            text = label
            textSize = 19f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            val h = dp(16)
            setPadding(h, dp(10), h, dp(10))
            setOnClickListener {
                action()
                resetBarTimer()
                hideSystemBars()
            }
        }

    private fun buildHome(): ScrollView {
        val scroll = ScrollView(this).apply {
            setBackgroundColor(0xFF0E1116.toInt())
            isFillViewport = true
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(26), dp(72), dp(26), dp(36))
        }

        box.addView(
            text(getString(R.string.home_title), 30f, accent(), bold = true),
        )
        box.addView(
            text(getString(R.string.home_sub), 14f, 0xFF9AA4B2.toInt())
                .apply { setPadding(0, dp(6), 0, dp(26)) },
        )

        urlField = EditText(this).apply {
            setText(prefs.getString(KEY_URL, DEFAULT_URL))
            hint = getString(R.string.url_hint)
            setTextColor(Color.WHITE)
            setHintTextColor(0xFF6B7686.toInt())
            textSize = 15f
            isSingleLine = true
            inputType = android.text.InputType.TYPE_TEXT_VARIATION_URI
            imeOptions = EditorInfo.IME_ACTION_GO
            background = rounded(0xFF1B212C.toInt(), 14f)
            setPadding(dp(16), dp(14), dp(16), dp(14))
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_GO) {
                    play(urlField.text.toString())
                    true
                } else false
            }
        }
        box.addView(urlField, LinearLayout.LayoutParams(MATCH, WRAP))

        box.addView(
            action(getString(R.string.play)) { play(urlField.text.toString()) },
        )
        box.addView(
            action(getString(R.string.baper_rasta), false) {
                urlField.setText("https://baperrasta.com/")
                play("https://baperrasta.com/")
            },
        )
        panelToggle = action("", false) { toggleFloatingPanel() }
        box.addView(panelToggle)
        box.addView(
            text(
                "শেলের ভেতরে গেম পুরো স্ক্রিন নেবে। স্ক্রিনের একদম উপরের ধারে ট্যাপ করলে " +
                    "কন্ট্রোল বার আসে — ⇄ দিয়ে স্ক্রিন ঘোরানো যায়, ⌂ দিয়ে আবার এই পাতা।",
                12f,
                0xFF6B7686.toInt(),
            ).apply {
                setPadding(dp(4), dp(28), dp(4), 0)
                layoutParams = LinearLayout.LayoutParams(MATCH, WRAP)
            },
        )

        scroll.addView(box, FrameLayout.LayoutParams(MATCH, WRAP))

        // Keep the URL field above the keyboard, even with edge-to-edge layout.
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { v, insets ->
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            v.setPadding(0, 0, 0, ime)
            insets
        }
        return scroll
    }

    private fun text(value: String, size: Float, color: Int, bold: Boolean = false): TextView =
        TextView(this).apply {
            text = value
            textSize = size
            setTextColor(color)
            gravity = Gravity.CENTER
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        }

    private fun action(label: String, primary: Boolean = true, onClick: () -> Unit): TextView =
        TextView(this).apply {
            text = label
            textSize = 16f
            gravity = Gravity.CENTER
            setTextColor(if (primary) 0xFF12161F.toInt() else Color.WHITE)
            background = if (primary) rounded(accent(), 14f) else rounded(0xFF1B212C.toInt(), 14f)
            setPadding(dp(20), dp(15), dp(20), dp(15))
            isClickable = true
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply {
                topMargin = dp(12)
            }
        }

    private fun rounded(color: Int, radius: Float): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radius.toInt()).toFloat()
        }

    private fun accent() = 0xFFFFC53D.toInt()

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    // ------------------------------------------------------------ WebView

    @SuppressLint("SetJavaScriptEnabled", "AddJavascriptInterface")
    private fun configureWebView() {
        web.setBackgroundColor(Color.BLACK)
        web.overScrollMode = View.OVER_SCROLL_NEVER
        web.isLongClickable = false
        web.isHapticFeedbackEnabled = false
        web.setOnLongClickListener { true }

        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            mediaPlaybackRequiresUserGesture = false
            setSupportZoom(false)
            builtInZoomControls = false
            displayZoomControls = false
            useWideViewPort = false
            loadWithOverviewMode = true
            cacheMode = WebSettings.LOAD_DEFAULT
            textZoom = 100
            setSupportMultipleWindows(false)
            javaScriptCanOpenWindowsAutomatically = false
            allowFileAccess = false
            allowContentAccess = false
            setGeolocationEnabled(false)
            userAgentString = CHROME_UA
        }

        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(web, true)
        }

        if (BuildConfig.DEBUG) WebView.setWebContentsDebuggingEnabled(true)

        web.addJavascriptInterface(
            object {
                @JavascriptInterface
                fun reload() = runOnUiThread { web.reload() }
            },
            "Shell",
        )

        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView,
                request: WebResourceRequest,
            ): WebResourceResponse? {
                val uri = request.url
                if (uri.scheme == "http" || uri.scheme == "https") {
                    return AdBlocker.response(uri)
                }
                return null
            }

            override fun shouldOverrideUrlLoading(
                view: WebView,
                request: WebResourceRequest,
            ): Boolean = openExternally(request.url)

            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                progress.visibility = View.VISIBLE
                progress.progress = 8
            }

            override fun onPageFinished(view: WebView, url: String?) {
                progress.visibility = View.GONE
                if (url != null && url.startsWith("http")) {
                    prefs.edit().putString(KEY_URL, url).apply()
                }
            }

            override fun onReceivedError(
                view: WebView,
                request: WebResourceRequest,
                error: WebResourceError,
            ) {
                if (request.isForMainFrame) {
                    progress.visibility = View.GONE
                    view.loadDataWithBaseURL(null, offlinePage(), "text/html", "utf-8", null)
                }
            }
        }

        web.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                progress.progress = newProgress
                progress.visibility = if (newProgress >= 100) View.GONE else View.VISIBLE
            }

            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                if (customViewCallback != null) {
                    callback.onCustomViewHidden()
                    return
                }
                customViewCallback = callback
                fullscreenHost.addView(view, FrameLayout.LayoutParams(MATCH, MATCH))
                fullscreenHost.visibility = View.VISIBLE
                web.visibility = View.GONE
                hideSystemBars()
            }

            override fun onHideCustomView() = exitFullscreen()

            override fun onPermissionRequest(request: PermissionRequest) {
                request.grant(request.resources)
            }
        }
    }

    private fun exitFullscreen() {
        customViewCallback?.onCustomViewHidden()
        customViewCallback = null
        fullscreenHost.removeAllViews()
        fullscreenHost.visibility = View.GONE
        web.visibility = View.VISIBLE
        hideSystemBars()
    }

    /** Non-web schemes (tel:, mailto:, upi:, intent:) go to the system. */
    private fun openExternally(uri: Uri): Boolean {
        return when (uri.scheme?.lowercase()) {
            "http", "https", "about", "blob", "data", "javascript" -> false
            else -> {
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, uri))
                } catch (_: Exception) {
                    // nothing can handle it; stay put
                }
                true
            }
        }
    }

    private fun offlinePage(): String = """
        <!doctype html><html><head><meta name="viewport" content="width=device-width,initial-scale=1">
        <style>
          html,body{height:100%;margin:0;background:#0E1116;color:#E6E9EF;
            font-family:system-ui,-apple-system,sans-serif;display:flex;
            align-items:center;justify-content:center;text-align:center}
          div{padding:24px}
          h1{font-size:20px;margin:0 0 8px}
          p{color:#9AA4B2;font-size:14px;line-height:1.6;margin:0 0 22px}
          button{background:#FFC53D;color:#12161F;border:0;border-radius:14px;
            padding:14px 26px;font-size:16px;font-weight:600}
        </style></head><body><div>
          <h1>নেট নেই</h1>
          <p>গেমটা লোড হয়নি। ইন্টারনেট দিয়ে আবার চেষ্টা করুন।</p>
          <button onclick="Shell.reload()">আবার চেষ্টা</button>
        </div></body></html>
    """.trimIndent()

    // ------------------------------------------------------------ actions

    private fun loadUrl(raw: String) {
        val url = normalize(raw)
        prefs.edit().putString(KEY_URL, url).apply()
        if (urlField.text?.toString() != url) urlField.setText(url)
        web.loadUrl(url)
    }

    private fun normalize(raw: String): String {
        val value = raw.trim()
        if (value.isEmpty()) return DEFAULT_URL
        return if (value.startsWith("http://") || value.startsWith("https://")) value
        else "https://$value"
    }

    private fun play(raw: String) {
        hideKeyboard()
        openHome(false)
        loadUrl(raw)
        prefs.edit().putBoolean(KEY_HOME_SEEN, true).apply()
        hideSystemBars()
        updatePanelVisibility()
    }

    private fun openHome(show: Boolean = true) {        home.visibility = if (show) View.VISIBLE else View.GONE
        showBar(false)
        if (show) {
            hideKeyboard()
            urlField.setText(prefs.getString(KEY_URL, DEFAULT_URL))
            urlField.clearFocus()
        }
        hideSystemBars()
        updatePanelVisibility()
    }

    private fun hideKeyboard() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(urlField.windowToken, 0)
        urlField.clearFocus()
    }

    private fun rotate() {        val landscape =
            resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        requestedOrientation = if (landscape) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        } else {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
    }

    private fun panelLabel(on: Boolean) = "ফ্লোটিং প্যানেল: ${if (on) "চালু" else "বন্ধ"}"

    private fun toggleFloatingPanel() {
        if (!::panel.isInitialized) return
        panel.toggleBubble()
        panelToggle.text = panelLabel(panel.isBubbleVisible())
        updatePanelVisibility()
    }

    private fun updatePanelVisibility() {
        if (!::panel.isInitialized) return
        panel.setBubbleVisible(panel.isBubbleVisible() && home.visibility != View.VISIBLE)
    }

    private fun toggleBar() {
        hideSystemBars()
        showBar(!barVisible)
    }

    private fun showBar(show: Boolean) {
        barVisible = show
        bar.visibility = if (show) View.VISIBLE else View.GONE
        if (show) {
            resetBarTimer()
            hideSystemBars()
        } else {
            main.removeCallbacks(autoHideBar)
        }
    }

    private fun resetBarTimer() {
        main.removeCallbacks(autoHideBar)
        main.postDelayed(autoHideBar, 5000)
    }

    // ---------------------------------------------------------- system UI

    private fun hideSystemBars() {
        val c = WindowCompat.getInsetsController(window, window.decorView)
        c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        c.hide(WindowInsetsCompat.Type.systemBars())
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::panel.isInitialized) panel.onWindowChanged()
        hideSystemBars()
    }

    override fun onResume() {        super.onResume()
        web.onResume()
        hideSystemBars()
    }

    override fun onPause() {
        web.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        main.removeCallbacks(autoHideBar)
        main.removeCallbacks(rehideBars)
        if (::panel.isInitialized) panel.detach()
        if (isFinishing) {
            web.loadUrl("about:blank")
            web.destroy()
        }
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        when {
            customViewCallback != null -> exitFullscreen()
            home.visibility == View.VISIBLE -> finish()
            web.canGoBack() -> web.goBack()
            else -> finish()
        }
    }
}
