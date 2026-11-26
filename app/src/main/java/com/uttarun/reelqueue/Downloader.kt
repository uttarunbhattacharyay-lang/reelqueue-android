package com.uttarun.reelqueue

import android.content.Context
import android.webkit.CookieManager
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Downloads a single Reel with yt-dlp (same engine as Seal). */
object Downloader {
    @Volatile private var ready = false
    private val initLock = Any()

    fun ensureInit(ctx: Context) {
        if (ready) return
        synchronized(initLock) {
            if (ready) return
            YoutubeDL.getInstance().init(ctx.applicationContext)
            FFmpeg.getInstance().init(ctx.applicationContext)
            ready = true
        }
    }

    suspend fun updateEngine(ctx: Context): String = withContext(Dispatchers.IO) {
        ensureInit(ctx)
        val status = YoutubeDL.getInstance().updateYoutubeDL(ctx.applicationContext, YoutubeDL.UpdateChannel.STABLE)
        "Download engine: ${status?.name?.lowercase()?.replace('_', ' ') ?: "checked"}"
    }

    suspend fun download(ctx: Context, url: String): File = withContext(Dispatchers.IO) {
        ensureInit(ctx)
        val dir = File(ctx.cacheDir, "downloads").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }

        val req = YoutubeDLRequest(url)
        req.addOption("-o", dir.absolutePath + "/%(id)s.%(ext)s")
        req.addOption("-f", "best[ext=mp4][vcodec!=none][acodec!=none]/bv*[ext=mp4]+ba[ext=m4a]/bv*+ba/best")
        req.addOption("--merge-output-format", "mp4")
        req.addOption("--no-playlist")
        val cookies = Cookies.file(ctx)
        if (cookies.exists()) req.addOption("--cookies", cookies.absolutePath)

        YoutubeDL.getInstance().execute(req)

        dir.listFiles()
            ?.filter { it.extension.equals("mp4", ignoreCase = true) }
            ?.maxByOrNull { it.length() }
            ?: throw Exception("Download finished but no video file was produced")
    }
}

/** Turns the in-app Instagram login (spare account) into a cookies.txt for yt-dlp. */
object Cookies {
    fun file(ctx: Context) = File(ctx.filesDir, "cookies.txt")

    fun loggedIn(ctx: Context): Boolean =
        file(ctx).let { it.exists() && it.readText().contains("\tsessionid\t") }

    fun save(ctx: Context): String {
        val cm = CookieManager.getInstance()
        cm.flush()
        val raw = cm.getCookie("https://www.instagram.com")
            ?: return "No Instagram login found — log in first."
        if (!raw.contains("sessionid=")) return "Not logged in yet — finish logging in, then tap Done."
        val expiry = System.currentTimeMillis() / 1000 + 365L * 24 * 3600
        val sb = StringBuilder("# Netscape HTTP Cookie File\n")
        raw.split(";").map { it.trim() }.filter { "=" in it }.forEach {
            sb.append(".instagram.com\tTRUE\t/\tTRUE\t$expiry\t${it.substringBefore("=")}\t${it.substringAfter("=")}\n")
        }
        file(ctx).writeText(sb.toString())
        return "Download account connected ✓"
    }

    fun clear(ctx: Context) {
        file(ctx).delete()
        CookieManager.getInstance().removeAllCookies(null)
    }
}
