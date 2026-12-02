package com.uttarun.reelqueue

import android.annotation.SuppressLint
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity

/**
 * "Find video" browser: opens the page and watches every request the page and its frames make.
 * Any video file or stream it sees is listed at the bottom — tap one to download it.
 */
class SnifferActivity : ComponentActivity() {
    private lateinit var web: WebView
    private lateinit var list: LinearLayout
    private lateinit var info: TextView
    private val found = LinkedHashSet<String>()
    private var reelId = 0L
    private var pageUrl = ""

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.init(this)
        reelId = intent.getLongExtra("reel", 0)
        pageUrl = intent.getStringExtra("url").orEmpty()
        val pageHost = Uri.parse(pageUrl).host.orEmpty().removePrefix("www.")
        val dp = resources.displayMetrics.density

        val title = TextView(this).apply {
            text = "Find the video"
            setTextColor(Color.WHITE)
            textSize = 16f
        }
        val close = Button(this).apply { text = "Close"; setOnClickListener { finish() } }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#17171C"))
            setPadding((12 * dp).toInt(), (6 * dp).toInt(), (8 * dp).toInt(), (6 * dp).toInt())
            addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(close)
        }

        info = TextView(this).apply {
            text = "Looking for the video… If nothing shows up, tap Play on the video."
            setTextColor(Color.parseColor("#ECECF1"))
            setPadding((12 * dp).toInt(), (8 * dp).toInt(), (12 * dp).toInt(), (4 * dp).toInt())
        }
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply { addView(list) }
        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#17171C"))
            addView(info)
            addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (170 * dp).toInt()))
        }

        web = WebView(this).apply {
            setBackgroundColor(Color.BLACK)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            settings.setSupportMultipleWindows(false) // blocks pop-up ads
            settings.javaScriptCanOpenWindowsAutomatically = false
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            settings.userAgentString = Finder.UA
            webViewClient = object : WebViewClient() {
                // Every request from the page and all its frames passes through here
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                    val u = request.url.toString()
                    if (Finder.isMediaUrl(u) && !u.contains(".ts?") && !u.endsWith(".ts")) {
                        runOnUiThread { addFound(u) }
                    }
                    return null
                }

                // Stop ad redirects from taking over the page
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    val host = request.url.host.orEmpty().removePrefix("www.")
                    if (Finder.isMediaUrl(request.url.toString())) {
                        addFound(request.url.toString()); return true
                    }
                    return request.isForMainFrame && pageHost.isNotEmpty() && !host.endsWith(pageHost)
                }
            }
        }

        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            setBackgroundColor(Color.parseColor("#0E0E11"))
            addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(web, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            addView(bottom, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        })
        web.loadUrl(pageUrl)
    }

    private fun addFound(u: String) {
        if (!found.add(u)) return
        val dp = resources.displayMetrics.density
        info.text = "Found ${found.size} video link${if (found.size > 1) "s" else ""} — tap one to download it:"
        val kind = when {
            u.contains(".m3u8", true) -> "Stream"
            u.contains(".mp4", true) -> "MP4"
            else -> "Video"
        }
        list.addView(Button(this).apply {
            isAllCaps = false
            text = "⬇  $kind · ${Uri.parse(u).host} · …${Uri.parse(u).lastPathSegment?.takeLast(28) ?: ""}"
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            setOnClickListener {
                Engine.downloadFound(applicationContext, reelId, u, web.url ?: pageUrl)
                Toast.makeText(this@SnifferActivity, "Downloading…", Toast.LENGTH_SHORT).show()
                finish()
            }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (48 * dp).toInt()))
    }

    override fun onDestroy() {
        web.destroy()
        super.onDestroy()
    }
}
