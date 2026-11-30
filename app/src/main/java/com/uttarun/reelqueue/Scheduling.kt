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
        // Unpacking the Seal engine takes a few seconds on first launch — do it in the background.
        thread { runCatching { SealEngine.ensureInit(this) } }
    }
}

/**
 * Receives "Share → ReelQueue" from the Instagram app. Marks the reel and closes straight away,
 * so you stay in Instagram.
 */
class ShareActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.init(this)
        val text = intent?.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
        val link = Engine.extractLink(text)
        val msg = if (link == null) {
            "ReelQueue: no Instagram link found"
        } else {
            try {
                val r = Engine.mark(link)
                Work.afterMark(this, r.id)
                val s = Store.data.settings
                when {
                    !Engine.loggedIn(s) -> "Marked ✓ — open ReelQueue and log in to post it"
                    s.mode == "instant" -> "Marked ✓ Posting now…"
                    else -> "Marked ✓ #${Engine.queueList().size} in queue · next post ${PostScheduler.timeText(s)}"
                }
            } catch (e: Exception) {
                "ReelQueue: ${e.message}"
            }
        }
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
        finish()
    }
}

class PostWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        Store.init(applicationContext)
        when (inputData.getString("job")) {
            "info" -> runCatching { Engine.fetchInfo(applicationContext, inputData.getLong("reel", 0)) }
            "instant" -> {
                // Post everything waiting, one after another
                while (Engine.loggedIn() && Engine.queueList().isNotEmpty()) {
                    val ok = runCatching { Engine.postNext(applicationContext) }.isSuccess
                    if (!ok) break
                }
            }
            else -> { // daily
                try {
                    if (Store.data.settings.mode == "daily") Engine.postNext(applicationContext)
                } catch (e: Exception) {
                    // already logged
                } finally {
                    PostScheduler.schedule(applicationContext, ExistingWorkPolicy.APPEND_OR_REPLACE)
                }
            }
        }
        return Result.success()
    }
}

object Work {
    private val net = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    fun afterMark(ctx: Context, reelId: Long) {
        val wm = WorkManager.getInstance(ctx)
        if (Store.data.settings.mode == "instant" && Engine.loggedIn()) {
            postAllNow(ctx)
        } else {
            val req = OneTimeWorkRequestBuilder<PostWorker>()
                .setInputData(workDataOf("job" to "info", "reel" to reelId))
                .setConstraints(net).build()
            wm.enqueueUniqueWork("info_$reelId", ExistingWorkPolicy.REPLACE, req)
        }
    }

    fun postAllNow(ctx: Context) {
        val req = OneTimeWorkRequestBuilder<PostWorker>()
            .setInputData(workDataOf("job" to "instant"))
            .setConstraints(net).build()
        WorkManager.getInstance(ctx).enqueueUniqueWork("instant", ExistingWorkPolicy.APPEND_OR_REPLACE, req)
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
        if (s.mode != "daily" || !Engine.loggedIn(s)) {
            wm.cancelUniqueWork(WORK)
            return
        }
        val req = OneTimeWorkRequestBuilder<PostWorker>()
            .setInputData(workDataOf("job" to "daily"))
            .setInitialDelay(nextRun(s).timeInMillis - System.currentTimeMillis(), TimeUnit.MILLISECONDS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        wm.enqueueUniqueWork(WORK, policy, req)
    }

    fun nextRunText(s: Settings): String =
        if (s.mode == "instant") "Right after you mark"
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
