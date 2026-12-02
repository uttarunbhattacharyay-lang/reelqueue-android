package com.uttarun.reelqueue

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.webkit.CookieManager
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

data class Downloaded(val videoUri: Uri, val creator: String?, val caption: String?)

/**
 * Seal's download engine (youtubedl-android by Seal's developer, running yt-dlp + ffmpeg).
 * Downloads a reel and saves it to the phone's gallery in Movies/ReelQueue.
 */
object SealEngine {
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

    suspend fun update(ctx: Context): String = withContext(Dispatchers.IO) {
        ensureInit(ctx)
        val status = YoutubeDL.getInstance().updateYoutubeDL(ctx.applicationContext, YoutubeDL.UpdateChannel.STABLE)
        "Seal engine: ${status?.name?.lowercase()?.replace('_', ' ') ?: "checked"}"
    }

    suspend fun download(ctx: Context, url: String, id: Long, referer: String? = null): Downloaded = withContext(Dispatchers.IO) {
        ensureInit(ctx)
        val dir = File(ctx.cacheDir, "dl/$id").apply { deleteRecursively(); mkdirs() }

        val req = YoutubeDLRequest(url)
        req.addOption("-o", dir.absolutePath + "/%(id)s.%(ext)s")
        req.addOption("-f", "bv*[ext=mp4]+ba[ext=m4a]/b[ext=mp4]/bv*+ba/b")
        req.addOption("--merge-output-format", "mp4")
        req.addOption("--no-playlist")
        req.addOption("--no-warnings")
        req.addOption("--no-simulate")
        req.addOption("--dump-json")
        if (referer != null) {
            req.addOption("--add-header", "Referer:$referer")
            req.addOption("--add-header", "User-Agent:${Finder.UA}")
        }
        val cookies = Cookies.file(ctx)
        if (cookies.exists()) req.addOption("--cookies", cookies.absolutePath)

        val out = YoutubeDL.getInstance().execute(req).out
        val info = out.indexOf('{').takeIf { it >= 0 }?.let { runCatching { JSONObject(out.substring(it).trim().lines().first()) }.getOrNull() }

        val video = dir.listFiles()
            ?.filter { it.extension.equals("mp4", ignoreCase = true) }
            ?.maxByOrNull { it.length() }
            ?: throw Exception("Download finished but no video was saved (is it a photo post?)")

        val creator = info?.let { j ->
            listOf(j.optString("channel"), j.optString("uploader_id"))
                .firstOrNull { it.isNotBlank() && !it.all(Char::isDigit) }?.lowercase()
        }
        val uri = saveToGallery(ctx, video, "reel_${creator ?: "creator"}_$id.mp4")
        dir.deleteRecursively()
        Downloaded(uri, creator, info?.optString("description")?.ifBlank { null })
    }

    private fun saveToGallery(ctx: Context, file: File, name: String): Uri {
        val resolver = ctx.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/ReelQueue")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw Exception("Couldn't save the video to your gallery")
        resolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } }
            ?: throw Exception("Couldn't write the video to your gallery")
        values.clear()
        values.put(MediaStore.Video.Media.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
        return uri
    }

    fun deleteFromGallery(ctx: Context, uri: String?) {
        if (uri == null) return
        runCatching { ctx.contentResolver.delete(Uri.parse(uri), null, null) }
    }
}

/** Saves the in-app Instagram login so the Seal engine can download (yt-dlp cookies.txt format). */
object Cookies {
    fun file(ctx: Context) = File(ctx.filesDir, "cookies.txt")

    fun loggedIn(ctx: Context): Boolean =
        file(ctx).let { it.exists() && it.readText().contains("\tsessionid\t") }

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

    /** Backup login: paste the "sessionid" cookie copied from a computer's browser. */
    fun saveSessionId(ctx: Context, raw: String): Boolean {
        val id = raw.trim().removePrefix("sessionid=").trim().trim('"', ';')
        if (id.length < 20) return false
        val expiry = System.currentTimeMillis() / 1000 + 365L * 24 * 3600
        file(ctx).writeText("# Netscape HTTP Cookie File\n.instagram.com\tTRUE\t/\tTRUE\t$expiry\tsessionid\t$id\n")
        return true
    }

    fun clear(ctx: Context) {
        file(ctx).delete()
        CookieManager.getInstance().removeAllCookies(null)
    }
}
