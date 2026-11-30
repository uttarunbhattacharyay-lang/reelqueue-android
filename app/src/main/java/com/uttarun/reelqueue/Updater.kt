package com.uttarun.reelqueue

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/** Checks GitHub Releases for a newer build and installs it (you tap Install). */
object Updater {
    private const val LATEST =
        "https://api.github.com/repos/uttarunbhattacharyay-lang/reelqueue-android/releases/latest"

    data class Update(val build: Int, val url: String, val sizeMb: Int)

    var available by mutableStateOf<Update?>(null)
        private set
    var progress by mutableStateOf<Int?>(null)
        private set

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(2, TimeUnit.MINUTES)
        .build()

    val currentBuild: Int get() = BuildConfig.BUILD_NUMBER

    /** Returns the update if there's a newer build, otherwise null. */
    suspend fun check(): Update? = withContext(Dispatchers.IO) {
        val req = Request.Builder().url(LATEST).header("Accept", "application/vnd.github+json").build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@withContext null
            val j = JSONObject(resp.body?.string().orEmpty())
            val build = j.optString("tag_name").removePrefix("build-").toIntOrNull() ?: return@withContext null
            if (build <= currentBuild) {
                available = null
                return@withContext null
            }
            val wanted = if (Build.SUPPORTED_ABIS.firstOrNull() == "arm64-v8a") "ReelQueue.apk" else "ReelQueue-universal.apk"
            val assets = j.optJSONArray("assets") ?: return@withContext null
            val asset = (0 until assets.length()).map { assets.getJSONObject(it) }
                .firstOrNull { it.optString("name") == wanted } ?: return@withContext null
            val u = Update(build, asset.getString("browser_download_url"), (asset.optLong("size") / 1_048_576).toInt())
            available = u
            u
        }
    }

    /** Downloads the new APK and opens Android's installer. */
    suspend fun install(ctx: Context, u: Update): String {
        if (!ctx.packageManager.canRequestPackageInstalls()) {
            ctx.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            return "Turn on “Allow from this source”, come back, and tap Update again."
        }
        val file = withContext(Dispatchers.IO) {
            val dir = File(ctx.cacheDir, "updates").apply { mkdirs() }
            val f = File(dir, "ReelQueue.apk")
            progress = 0
            try {
                client.newCall(Request.Builder().url(u.url).build()).execute().use { resp ->
                    if (!resp.isSuccessful) throw Exception("Download failed (HTTP ${resp.code})")
                    val body = resp.body ?: throw Exception("Download failed")
                    val total = body.contentLength().takeIf { it > 0 } ?: 1L
                    body.byteStream().use { input ->
                        f.outputStream().use { out ->
                            val buf = ByteArray(64 * 1024)
                            var done = 0L
                            while (true) {
                                val n = input.read(buf)
                                if (n < 0) break
                                out.write(buf, 0, n)
                                done += n
                                progress = ((done * 100) / total).toInt().coerceAtMost(100)
                            }
                        }
                    }
                }
            } finally {
                progress = null
            }
            f
        }
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", file)
        ctx.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        return "Tap Install to finish updating."
    }
}
