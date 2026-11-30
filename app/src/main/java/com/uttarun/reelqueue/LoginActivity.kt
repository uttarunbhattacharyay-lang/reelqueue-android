package com.uttarun.reelqueue

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature

/** Instagram login in a plain full-screen browser window (no Compose), used only for downloading. */
class LoginActivity : ComponentActivity() {
    private lateinit var web: WebView
    private var done = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val dp = resources.displayMetrics.density

        val status = TextView(this).apply {
            text = "Log in to Instagram"
            setTextColor(Color.WHITE)
            textSize = 15f
        }
        val reload = Button(this).apply { text = "↻"; setOnClickListener { web.reload() } }
        val doneBtn = Button(this).apply { text = "Done"; setOnClickListener { finishLogin(manual = true) } }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#17171C"))
            setPadding((12 * dp).toInt(), (6 * dp).toInt(), (8 * dp).toInt(), (6 * dp).toInt())
            addView(status, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(reload)
            addView(doneBtn)
        }
        val progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }

        web = WebView(this).apply {
            setBackgroundColor(Color.WHITE)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.loadWithOverviewMode = true
            settings.useWideViewPort = true
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            settings.userAgentString = WebSettings.getDefaultUserAgent(this@LoginActivity)
                .replace("; wv", "")
                .replace(Regex("Version/\\d+(\\.\\d+)* "), "")
            if (WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) {
                WebSettingsCompat.setRequestedWithHeaderOriginAllowList(settings, emptySet())
            }
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView, p: Int) {
                    progress.progress = p
                    progress.visibility = if (p in 1..99) android.view.View.VISIBLE else android.view.View.GONE
                }
            }
            webViewClient = object : WebViewClient() {
                override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                    status.text = "Loading…"
                }

                override fun onPageFinished(view: WebView, url: String) {
                    status.text = view.title?.takeIf { it.isNotBlank() } ?: "Log in to Instagram"
                    finishLogin(manual = false)
                }

                override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                    if (request.isForMainFrame) status.text = "Couldn't load (${error.description}). Tap ↻"
                }
            }
        }

        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            setBackgroundColor(Color.parseColor("#0E0E11"))
            addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(progress, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (4 * dp).toInt()))
            addView(web, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        })
        web.loadUrl("https://www.instagram.com/accounts/login/")
    }

    private fun finishLogin(manual: Boolean) {
        if (done) return
        if (Cookies.save(this)) {
            done = true
            Toast.makeText(this, "Logged in ✓", Toast.LENGTH_SHORT).show()
            finish()
        } else if (manual) {
            Toast.makeText(this, "Not logged in yet. Use “Paste session ID” in Settings if this page stays blank.", Toast.LENGTH_LONG).show()
            finish()
        }
    }

    override fun onDestroy() {
        LoginState.refresh(this)
        web.destroy()
        super.onDestroy()
    }
}

/** Shared "am I logged in for downloads?" state, so every screen updates together. */
object LoginState {
    var loggedIn by mutableStateOf(false)
        private set

    fun refresh(ctx: android.content.Context) {
        loggedIn = Cookies.loggedIn(ctx)
    }
}
