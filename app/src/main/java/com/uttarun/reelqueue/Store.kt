package com.uttarun.reelqueue

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.google.gson.Gson
import java.io.File
import java.util.concurrent.atomic.AtomicLong

// Every field has a default so Gson can build objects safely.

data class Settings(
    val accessToken: String = "",
    val igUserId: String = "",
    val apiVersion: String = "v23.0",
    val postHour: Int = 19,
    val postMinute: Int = 0,
    val autopost: Boolean = false,
    val autoPick: Boolean = true,
    val autoPickPosts: Boolean = false, // let auto-pick choose photo/carousel posts too
    val captionMode: String = "rotate", // rotate | random
    val captionIndex: Int = 0,
    val addCollaborator: Boolean = false,
    val shareToFeed: Boolean = true,
    val hashtags: String = "",
)

data class Profile(
    val id: Long = 0,
    val username: String = "",
    val displayName: String? = null,
    val permissionNote: String = "",
    val followers: Int? = null,
    val addedAt: Long = 0,
    val lastRefreshed: Long? = null,
    val active: Boolean = true,
    val itemsOnly: Boolean = false, // creator approved specific reels/posts, not their whole profile
)

data class Reel(
    val id: Long = 0,
    val profileId: Long = 0,
    val mediaId: String? = null,
    val permalink: String = "",
    val likeCount: Int = 0,
    val commentsCount: Int = 0,
    val postedOn: String? = null,
    val originalCaption: String? = null,
    val thumbnailUrl: String? = null,
    val status: String = "found", // found | queued | posted | failed | skipped
    val queuePos: Int? = null,
    val captionOverride: String? = null,
    val postedMediaId: String? = null,
    val postedAt: Long? = null,
    val error: String? = null,
    val kind: String = "reel", // reel | image | carousel | post (post = not identified yet)
)

data class Caption(val id: Long = 0, val text: String = "", val active: Boolean = true)

data class LogEntry(val at: Long = 0, val level: String = "info", val message: String = "")

val DEFAULT_CAPTIONS = listOf(
    Caption(1, "This one deserves way more eyes 🔥\n\n🎥 Created by {handle} — go show some love!"),
    Caption(2, "Today's feature: {handle} ✨\n\nFollow them for more like this."),
    Caption(3, "Can't stop watching this 👀\n\nAll credit to the amazing {handle}"),
)

data class Data(
    val settings: Settings = Settings(),
    val profiles: List<Profile> = emptyList(),
    val reels: List<Reel> = emptyList(),
    val captions: List<Caption> = DEFAULT_CAPTIONS,
    val log: List<LogEntry> = emptyList(),
)

/** Tiny JSON-file store. `data` is Compose state, so the UI updates whenever it changes. */
object Store {
    private val gson = Gson()
    private val lock = Any()
    private var file: File? = null
    private val ids = AtomicLong(System.currentTimeMillis())

    var data by mutableStateOf(Data())
        private set

    fun init(ctx: Context) {
        synchronized(lock) {
            if (file != null) return
            val f = File(ctx.filesDir, "store.json")
            if (f.exists()) {
                runCatching { gson.fromJson(f.readText(), Data::class.java) }
                    .getOrNull()?.let { data = it }
            }
            file = f
        }
    }

    fun newId(): Long = ids.incrementAndGet()

    fun update(change: (Data) -> Data) {
        synchronized(lock) {
            data = change(data)
            val f = file ?: return
            val tmp = File(f.parentFile, "store.json.tmp")
            tmp.writeText(gson.toJson(data))
            tmp.renameTo(f)
        }
    }

    fun log(level: String, message: String) = update {
        it.copy(log = (listOf(LogEntry(System.currentTimeMillis(), level, message)) + it.log).take(60))
    }
}
