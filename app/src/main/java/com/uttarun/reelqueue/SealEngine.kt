package com.uttarun.reelqueue

import android.content.Context
import android.webkit.CookieManager
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

data class ReelInfo(val videoUrl: String, val creator: String?, val thumbnail: String?, val caption: String?)

/**
 * Seal's download engine (youtubedl-android by Seal's developer, running yt-dlp).
 * It fetches the reel's video file address and its creator, using your logged-in session.
 */
object SealEngine {
    @Volatile private var ready = false
    private val initLock = Any()

    fun ensureInit(ctx: Context) {
        if (ready) return
        synchronized(initLock) {
            if (ready) return
            YoutubeDL.getInstance().init(ctx.applicationContext)
            ready = true
        }
    }

    suspend fun update(ctx: Context): String = withContext(Dispatchers.IO) {
        ensureInit(ctx)
        val status = YoutubeDL.getInstance().updateYoutubeDL(ctx.applicationContext, YoutubeDL.UpdateChannel.STABLE)
        "Seal engine: ${status?.name?.lowercase()?.replace('_', ' ') ?: "checked"}"
    }

    suspend fun inspect(ctx: Context, url: String): ReelInfo = withContext(Dispatchers.IO) {
        ensureInit(ctx)
        val req = YoutubeDLRequest(url)
        req.addOption("--dump-single-json")
        req.addOption("--no-playlist")
        req.addOption("--no-warnings")
        req.addOption("-f", "best[ext=mp4][vcodec!=none][acodec!=none]/best[vcodec!=none][acodec!=none]/best")
        val cookies = Cookies.file(ctx)
        if (cookies.exists()) req.addOption("--cookies", cookies.absolutePath)

        val out = YoutubeDL.getInstance().execute(req).out
        val start = out.indexOf('{')
        if (start < 0) throw Exception("Seal engine returned nothing for this link")
        var j = JSONObject(out.substring(start))
        if (j.optString("_type") == "playlist") {
            j = j.optJSONArray("entries")?.optJSONObject(0) ?: throw Exception("This post has no video")
        }
        val video = j.optString("url").ifBlank { null }
            ?: throw Exception("This post has no single video file to share (is it a photo post?)")
        val creator = listOf(j.optString("channel"), j.optString("uploader_id"))
            .firstOrNull { it.isNotBlank() && !it.all(Char::isDigit) }
        ReelInfo(
            videoUrl = video,
            creator = creator?.lowercase(),
            thumbnail = j.optString("thumbnail").ifBlank { null },
            caption = j.optString("description").ifBlank { null },
        )
    }
}

/** Saves the Instagram login session for the Seal engine (yt-dlp cookies.txt format). */
object Cookies {
    fun file(ctx: Context) = File(ctx.filesDir, "cookies.txt")

    fun save(ctx: Context): Boolean {
        val cm = CookieManager.getInstance()
        cm.flush()
        val raw = cm.getCookie("https://www.instagram.com") ?: return false
        if (!raw.contains("sessionid=")) return false
        val expiry = System.currentTimeMillis() / 1000 + 365L * 24 * 3600
        val sb = StringBuilder("# Netscape HTTP Cookie File\n")
        raw.split(";").map { it.trim() }.filter { "=" in it }.forEach {
            sb.append(".instagram.com\tTRUE\t/\tTRUE\t$expiry\t${it.substringBefore("=")}\t${it.substringAfter("=")}\n")
        }
        file(ctx).writeText(sb.toString())
        return true
    }

    fun clear(ctx: Context) {
        file(ctx).delete()
        CookieManager.getInstance().removeAllCookies(null)
    }
}
