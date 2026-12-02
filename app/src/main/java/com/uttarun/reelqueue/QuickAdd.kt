package com.uttarun.reelqueue

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.service.quicksettings.TileService
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat

/** Reads an Instagram link from the clipboard (Android only allows this while our window has focus). */
object ClipboardLink {
    private var lastHandled: String? = null

    private fun text(ctx: Context): String? {
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        return cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(ctx)?.toString()
    }

    /** Any copied link (used by the notification / quick tile, which you tap on purpose). */
    fun read(ctx: Context): String? = text(ctx)?.let { Engine.extractLink(it) }

    /** Only copied Instagram reels (used when you simply open the app). */
    private fun readInstagram(ctx: Context): String? =
        text(ctx)?.let { Engine.extractInstagram(it) }?.takeIf { Engine.shortcode(it) != null }

    /** Marks the copied reel if it's new. Returns a message, or null if there was nothing new. */
    fun markIfNew(ctx: Context): String? {
        val link = readInstagram(ctx) ?: return null
        if (link == lastHandled) return null
        lastHandled = link
        val k = Engine.key(link)
        if (Store.data.reels.any { Engine.key(it.permalink) == k }) return null
        return try { Engine.mark(ctx.applicationContext, link) } catch (e: Exception) { e.message }
    }
}

/** Invisible screen opened by the notification / quick-settings tile: grabs the copied link and closes. */
class ClipboardActivity : ComponentActivity() {
    private var handled = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.init(this)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus || handled) return
        handled = true
        val link = ClipboardLink.read(this)
        val msg = if (link == null) {
            "ReelQueue: copy a video link first"
        } else {
            try { Engine.mark(applicationContext, link) } catch (e: Exception) { "ReelQueue: ${e.message}" }
        }
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        finish()
    }
}

/** Quick-settings tile: "Add copied reel". */
class AddTileService : TileService() {
    override fun onClick() {
        super.onClick()
        val intent = Intent(this, ClipboardActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(
                PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            )
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }
}

/** Always-there notification with an "Add copied reel" tap target. */
object QuickNotification {
    private const val CHANNEL = "quick_add"
    private const val ID = 1

    fun show(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Add copied reel", NotificationManager.IMPORTANCE_LOW).apply {
                setShowBadge(false)
            }
        )
        val tap = PendingIntent.getActivity(
            ctx, 0,
            Intent(ctx, ClipboardActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_fg)
            .setContentTitle("ReelQueue")
            .setContentText("Copied a reel link? Tap to add it")
            .setContentIntent(tap)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
        runCatching { NotificationManagerCompat.from(ctx).notify(ID, n) }
    }

    fun hide(ctx: Context) = NotificationManagerCompat.from(ctx).cancel(ID)
}
