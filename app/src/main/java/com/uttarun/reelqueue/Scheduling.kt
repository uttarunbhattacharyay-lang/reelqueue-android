package com.uttarun.reelqueue

import android.app.Application
import android.content.Context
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Store.init(this)
        // Unpacking yt-dlp takes a few seconds on first launch — do it in the background.
        thread { runCatching { Downloader.ensureInit(this) } }
    }
}

/** Runs the daily post in the background, even when the app is closed. */
class PostWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        Store.init(applicationContext)
        try {
            if (Store.data.settings.autopost) Engine.postNext(applicationContext)
        } catch (e: Exception) {
            // already logged
        } finally {
            PostScheduler.schedule(applicationContext, ExistingWorkPolicy.APPEND_OR_REPLACE)
        }
        return Result.success()
    }
}

object PostScheduler {
    private const val WORK = "daily_post"

    private fun nextRun(s: Settings): Calendar {
        val now = Calendar.getInstance()
        return (now.clone() as Calendar).apply {
            set(Calendar.HOUR_OF_DAY, s.postHour)
            set(Calendar.MINUTE, s.postMinute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            if (!after(now)) add(Calendar.DAY_OF_YEAR, 1)
        }
    }

    fun schedule(ctx: Context, policy: ExistingWorkPolicy = ExistingWorkPolicy.REPLACE) {
        val s = Store.data.settings
        val wm = WorkManager.getInstance(ctx)
        if (!s.autopost) {
            wm.cancelUniqueWork(WORK)
            return
        }
        val delay = nextRun(s).timeInMillis - System.currentTimeMillis()
        val req = OneTimeWorkRequestBuilder<PostWorker>()
            .setInitialDelay(delay, TimeUnit.MILLISECONDS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        wm.enqueueUniqueWork(WORK, policy, req)
    }

    fun nextRunText(s: Settings): String? =
        if (!s.autopost) null
        else SimpleDateFormat("EEE d MMM, h:mm a", Locale.getDefault()).format(nextRun(s).time)

    fun timeText(s: Settings): String {
        val c = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, s.postHour); set(Calendar.MINUTE, s.postMinute)
        }
        return SimpleDateFormat("h:mm a", Locale.getDefault()).format(c.time)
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
