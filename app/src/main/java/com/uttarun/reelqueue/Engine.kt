package com.uttarun.reelqueue

import android.content.Context
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Marked reels → captions → posting. */
object Engine {
    private val postMutex = Mutex()

    fun loggedIn(s: Settings = Store.data.settings) = s.accessToken.isNotBlank() && s.igUserId.isNotBlank()

    /** Finds an Instagram reel/post link inside shared text. */
    fun extractLink(text: String): String? =
        Regex("https?://(?:www\\.)?instagram\\.com/\\S+").find(text)?.value?.substringBefore("?")?.trimEnd('.', ',', ')')

    fun shortcode(url: String): String? =
        Regex("instagram\\.com/(?:[A-Za-z0-9._]+/)?(?:p|reel|reels|tv)/([A-Za-z0-9_-]+)").find(url)?.groupValues?.get(1)

    fun queueList(d: Data = Store.data): List<Reel> =
        d.reels.filter { it.status == "queued" }.sortedWith(compareBy({ it.queuePos }, { it.id }))

    /** Adds a reel to the end of the queue (or re-queues it). Returns the reel. */
    fun mark(link: String): Reel {
        val code = shortcode(link) ?: throw IllegalArgumentException("That isn't a link to a reel.")
        val pos = (queueList().maxOfOrNull { it.queuePos } ?: 0) + 1
        val existing = Store.data.reels.firstOrNull { shortcode(it.permalink) == code }
        if (existing != null) {
            if (existing.status == "queued") return existing
            if (existing.status == "posted") throw IllegalStateException("You've already posted this reel.")
            setReel(existing.id) { it.copy(status = "queued", queuePos = pos, error = null) }
            return Store.data.reels.first { it.id == existing.id }
        }
        val r = Reel(id = Store.newId(), permalink = link, queuePos = pos, addedAt = System.currentTimeMillis())
        Store.update { it.copy(reels = it.reels + r) }
        return r
    }

    fun setReel(id: Long, change: (Reel) -> Reel) = Store.update { d ->
        d.copy(reels = d.reels.map { if (it.id == id) change(it) else it })
    }

    fun remove(id: Long) = Store.update { d -> d.copy(reels = d.reels.filter { it.id != id }) }

    fun requeue(id: Long) {
        val pos = (queueList().maxOfOrNull { it.queuePos } ?: 0) + 1
        setReel(id) { it.copy(status = "queued", queuePos = pos, error = null) }
    }

    fun move(id: Long, up: Boolean) = Store.update { d ->
        val ids = queueList(d).map { it.id }.toMutableList()
        val i = ids.indexOf(id)
        val j = if (up) i - 1 else i + 1
        if (i < 0 || j !in ids.indices) return@update d
        java.util.Collections.swap(ids, i, j)
        d.copy(reels = d.reels.map { r ->
            val k = ids.indexOf(r.id)
            if (k >= 0) r.copy(queuePos = k + 1) else r
        })
    }

    /** Looks up the creator and thumbnail so the queue can show them. */
    suspend fun fetchInfo(ctx: Context, id: Long) {
        val r = Store.data.reels.firstOrNull { it.id == id } ?: return
        val info = SealEngine.inspect(ctx, r.permalink)
        setReel(id) {
            it.copy(
                creator = info.creator ?: it.creator,
                thumbnailUrl = info.thumbnail ?: it.thumbnailUrl,
                originalCaption = info.caption ?: it.originalCaption,
            )
        }
    }

    // ---------- captions ----------

    fun buildCaption(d: Data, r: Reel): String {
        val s = d.settings
        val handle = r.creator?.let { "@$it" }
        val override = r.captionOverride
        val template = if (!override.isNullOrBlank()) {
            override
        } else {
            val caps = d.captions.filter { it.active }.map { it.text }.ifEmpty { listOf("🎥 {handle}") }
            if (s.captionMode == "random") caps.random() else caps[Math.floorMod(s.captionIndex, caps.size)]
        }
        var text = template
            .replace("{handle}", handle ?: "the creator")
            .replace("{username}", r.creator ?: "creator")
            .replace("{link}", r.permalink)
        if (handle != null && !text.lowercase().contains(handle.lowercase())) text += "\n\n🎥 $handle" // always credit
        if (s.hashtags.isNotBlank()) text += "\n\n" + s.hashtags.trim()
        return text.take(2200)
    }

    // ---------- posting ----------

    /** Posts [reelId], or the first reel in the queue. Returns the new media id, or null if nothing to post. */
    suspend fun postNext(ctx: Context, reelId: Long? = null): String? = postMutex.withLock {
        var s = Store.data.settings
        if (!loggedIn(s)) throw IllegalStateException("Log in with Instagram first.")
        val reel = (if (reelId != null) Store.data.reels.firstOrNull { it.id == reelId && it.status == "queued" } else null)
            ?: queueList().firstOrNull()
        if (reel == null) return@withLock null

        try {
            Store.log("info", "Fetching reel with Seal engine…")
            val info = SealEngine.inspect(ctx, reel.permalink)
            val creator = info.creator ?: reel.creator
                ?: throw IllegalStateException("Couldn't find who made this reel, so it can't be credited.")
            setReel(reel.id) {
                it.copy(
                    creator = creator,
                    thumbnailUrl = info.thumbnail ?: it.thumbnailUrl,
                    originalCaption = info.caption ?: it.originalCaption,
                )
            }

            s = InstagramApi.refreshIfNeeded(s)
            val fresh = s
            Store.settings { it.copy(accessToken = fresh.accessToken, tokenTime = fresh.tokenTime) }

            val d = Store.data
            val caption = buildCaption(d, d.reels.first { it.id == reel.id })
            Store.log("info", "Posting reel by @$creator…")
            val mediaId = InstagramApi.publishReel(s, info.videoUrl, caption, if (s.addCollaborator) listOf(creator) else null)

            Store.update { x ->
                x.copy(
                    settings = if (reel.captionOverride.isNullOrBlank())
                        x.settings.copy(captionIndex = x.settings.captionIndex + 1) else x.settings,
                    reels = x.reels.map {
                        if (it.id == reel.id) it.copy(
                            status = "posted", postedMediaId = mediaId,
                            postedAt = System.currentTimeMillis(), error = null,
                        ) else it
                    },
                )
            }
            Store.log("success", "Posted reel by @$creator ✓")
            mediaId
        } catch (e: Exception) {
            val msg = e.message ?: e.toString()
            setReel(reel.id) { it.copy(status = "failed", error = msg.take(500)) }
            Store.log("error", "Couldn't post: $msg")
            throw e
        }
    }
}
