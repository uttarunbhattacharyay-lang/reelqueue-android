package com.uttarun.reelqueue

import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.decode.VideoFrameDecoder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlin.concurrent.thread

class App : Application(), ImageLoaderFactory {
    override fun onCreate() {
        super.onCreate()
        Store.init(this)
        // Unpacking the Seal engine takes a few seconds on first launch — do it in the background.
        thread { runCatching { SealEngine.ensureInit(this) } }
    }

    // Lets the app show a frame of each downloaded video as its thumbnail
    override fun newImageLoader(): ImageLoader =
        ImageLoader.Builder(this).components { add(VideoFrameDecoder.Factory()) }.build()
}

/** Receives "Share → ReelQueue" from the Instagram app, marks the reel, and closes so you stay in Instagram. */
class ShareActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.init(this)
        val link = Engine.extractLink(intent?.getStringExtra(Intent.EXTRA_TEXT).orEmpty())
        val msg = if (link == null) {
            "ReelQueue: no link found"
        } else {
            try { Engine.mark(applicationContext, link) } catch (e: Exception) { "ReelQueue: ${e.message}" }
        }
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        finish()
    }
}

class DownloadWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        Store.init(applicationContext)
        Engine.downloadNow(
            applicationContext,
            inputData.getLong("reel", 0),
            inputData.getString("media"),
            inputData.getString("referer"),
        )
        return Result.success()
    }
}

object Work {
    fun download(ctx: Context, reelId: Long, media: String? = null, referer: String? = null) {
        val req = OneTimeWorkRequestBuilder<DownloadWorker>()
            .setInputData(workDataOf("reel" to reelId, "media" to media, "referer" to referer))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        // One download at a time, in the order you marked them
        WorkManager.getInstance(ctx).enqueueUniqueWork("downloads", ExistingWorkPolicy.APPEND_OR_REPLACE, req)
    }
}

/** App-wide background jobs that survive switching screens. */
object Jobs {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    var busy by mutableStateOf<String?>(null)
        private set

    fun run(label: String, toast: (String) -> Unit, block: suspend () -> String?) {
        if (busy != null) {
            toast("Please wait — $busy…")
            return
        }
        busy = label
        scope.launch {
            try {
                block()?.let(toast)
            } catch (e: Exception) {
                toast(e.message ?: e.toString())
            } finally {
                busy = null
            }
        }
    }
}
