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
    val loginSeen: Boolean = false,      // first-run login screen shown
    val brandTags: String = "#sareelove #sareefashion",          // your page's own hashtags, always included (max 2 used)
    val captionIndex: Int = 0,           // rotates through caption styles
    val quickNotification: Boolean = false, // "Add copied reel" notification
)

data class Reel(
    val id: Long = 0,
    val permalink: String = "",
    val status: String = "downloading",  // downloading | ready | failed | posted
    val creator: String? = null,
    val originalCaption: String? = null,
    val videoUri: String? = null,        // saved in the phone's gallery (Movies/ReelQueue)
    val caption: String = "",            // editable
    val hashtags: String = "",           // editable, max 5 recommended
    val error: String? = null,
    val addedAt: Long = 0,
    val postedAt: Long? = null,
)

data class Caption(val id: Long = 0, val text: String = "", val active: Boolean = true)

val DEFAULT_CAPTIONS = listOf(
    Caption(1, "{hook}\n\n🎥 Credit: {handle}"),
    Caption(2, "Saree elegance at its finest ✨ {topic}\n\n🎥 by {handle} — go follow her!"),
    Caption(3, "This drape is everything 😍 {topic}\n\nAll credit to the beautiful {handle}"),
    Caption(4, "Grace in six yards 🌸 {topic}\n\n🎥 {handle}"),
)

data class Data(
    val settings: Settings = Settings(),
    val reels: List<Reel> = emptyList(),
    val captions: List<Caption> = DEFAULT_CAPTIONS,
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
            val f = File(ctx.filesDir, "reels.json")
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
            val tmp = File(f.parentFile, "reels.json.tmp")
            tmp.writeText(gson.toJson(data))
            tmp.renameTo(f)
        }
    }

    fun settings(change: (Settings) -> Settings) = update { it.copy(settings = change(it.settings)) }
}
