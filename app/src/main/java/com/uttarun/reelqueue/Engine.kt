package com.uttarun.reelqueue

import android.content.Context
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

/** Core logic: profiles, ranking, queue, captions, posting. */
object Engine {
    private val postMutex = Mutex()

    fun normalizeUsername(raw: String): String {
        var r = raw.trim()
        Regex("instagram\\.com/([A-Za-z0-9._]+)").find(r)?.let { r = it.groupValues[1] }
        return r.trimStart('@').trim('/').lowercase()
    }

    fun score(r: Reel) = r.likeCount + 2 * r.commentsCount

    private fun requireCreds(s: Settings) {
        if (s.accessToken.isBlank() || s.igUserId.isBlank()) {
            throw IllegalStateException("Add your access token and Instagram user id in Settings first.")
        }
    }

    // ---------- profiles ----------

    fun addProfile(username: String, note: String): Long {
        Store.data.profiles.firstOrNull { it.username == username }?.let { return it.id }
        val id = Store.newId()
        Store.update {
            it.copy(profiles = it.profiles + Profile(id, username, permissionNote = note, addedAt = System.currentTimeMillis()))
        }
        return id
    }

    fun updateProfile(id: Long, change: (Profile) -> Profile) = Store.update { d ->
        d.copy(profiles = d.profiles.map { if (it.id == id) change(it) else it })
    }

    fun removeProfile(id: Long) = Store.update { d ->
        d.copy(profiles = d.profiles.filter { it.id != id }, reels = d.reels.filter { it.profileId != id })
    }

    suspend fun refreshProfile(id: Long) {
        val s = Store.data.settings
        requireCreds(s)
        val p = Store.data.profiles.first { it.id == id }
        val found = InstagramApi.businessDiscovery(s, p.username)
        val videos = found.media.filter {
            it.optString("media_product_type") == "REELS" || it.optString("media_type") == "VIDEO"
        }
        Store.update { d ->
            val reels = d.reels.toMutableList()
            for (m in videos) {
                val link = m.optString("permalink")
                if (link.isBlank()) continue
                val thumb = m.optString("thumbnail_url").ifBlank { null }
                val i = reels.indexOfFirst { it.permalink == link }
                if (i >= 0) {
                    reels[i] = reels[i].copy(
                        likeCount = m.optInt("like_count"),
                        commentsCount = m.optInt("comments_count"),
                        thumbnailUrl = thumb ?: reels[i].thumbnailUrl,
                    )
                } else {
                    reels += Reel(
                        id = Store.newId(),
                        profileId = id,
                        mediaId = m.optString("id"),
                        permalink = link,
                        likeCount = m.optInt("like_count"),
                        commentsCount = m.optInt("comments_count"),
                        postedOn = m.optString("timestamp").ifBlank { null },
                        originalCaption = m.optString("caption").ifBlank { null },
                        thumbnailUrl = thumb,
                    )
                }
            }
            d.copy(
                reels = reels,
                profiles = d.profiles.map {
                    if (it.id == id) it.copy(
                        displayName = found.name,
                        followers = found.followers,
                        lastRefreshed = System.currentTimeMillis(),
                    ) else it
                },
            )
        }
        Store.log("info", "Refreshed @${p.username}: ${found.media.size} posts checked")
    }

    fun addReelUrl(profileId: Long, url: String) {
        val u = url.trim().substringBefore("?")
        require("instagram.com" in u) { "That doesn't look like an Instagram link." }
        Store.update { d ->
            if (d.reels.any { it.permalink == u }) d
            else d.copy(reels = d.reels + Reel(id = Store.newId(), profileId = profileId, permalink = u))
        }
    }

    // ---------- queue ----------

    fun setReel(id: Long, change: (Reel) -> Reel) = Store.update { d ->
        d.copy(reels = d.reels.map { if (it.id == id) change(it) else it })
    }

    fun queueList(d: Data): List<Reel> =
        d.reels.filter { it.status == "queued" }.sortedWith(compareBy({ it.queuePos ?: Int.MAX_VALUE }, { it.id }))

    fun queue(id: Long) = Store.update { d ->
        val pos = (d.reels.filter { it.status == "queued" }.mapNotNull { it.queuePos }.maxOrNull() ?: 0) + 1
        d.copy(reels = d.reels.map { if (it.id == id) it.copy(status = "queued", queuePos = pos, error = null) else it })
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

    /** First in queue; otherwise the best unposted reel from the creator featured least recently. */
    fun pickNext(d: Data): Reel? {
        queueList(d).firstOrNull()?.let { return it }
        if (!d.settings.autoPick) return null
        val profiles = d.profiles.filter { it.active }.sortedWith(
            compareBy<Profile>({ p ->
                d.reels.filter { it.profileId == p.id && it.status == "posted" }.mapNotNull { it.postedAt }.maxOrNull() ?: 0L
            }, { it.id })
        )
        for (p in profiles) {
            d.reels.filter { it.profileId == p.id && it.status == "found" }
                .maxByOrNull { score(it) }
                ?.let { return it }
        }
        return null
    }

    // ---------- captions ----------

    private fun fill(template: String, p: Profile, r: Reel): String {
        val handle = "@${p.username}"
        var out = template
            .replace("{handle}", handle)
            .replace("{username}", p.username)
            .replace("{name}", p.displayName ?: p.username)
            .replace("{link}", r.permalink)
        if (!out.lowercase().contains(handle.lowercase())) out += "\n\n🎥 $handle" // credit is never optional
        return out
    }

    fun buildCaption(d: Data, r: Reel): String {
        val p = d.profiles.firstOrNull { it.id == r.profileId } ?: Profile(username = "unknown")
        val s = d.settings
        val override = r.captionOverride
        var text = if (!override.isNullOrBlank()) {
            fill(override, p, r)
        } else {
            val caps = d.captions.filter { it.active }.map { it.text }.ifEmpty { listOf("🎥 {handle}") }
            val tpl = if (s.captionMode == "random") caps.random() else caps[Math.floorMod(s.captionIndex, caps.size)]
            fill(tpl, p, r)
        }
        if (s.hashtags.isNotBlank()) text += "\n\n" + s.hashtags.trim()
        return text.take(2200)
    }

    // ---------- posting ----------

    suspend fun postNext(ctx: Context, reelId: Long? = null): String? = postMutex.withLock {
        val d = Store.data
        requireCreds(d.settings)
        val reel = if (reelId != null) d.reels.firstOrNull { it.id == reelId } else pickNext(d)
        if (reel == null) {
            Store.log("warn", "Nothing to post — queue is empty and no unposted reels found.")
            return@withLock null
        }
        val p = d.profiles.firstOrNull { it.id == reel.profileId } ?: Profile(username = "unknown")
        var file: File? = null
        try {
            Store.log("info", "Downloading ${reel.permalink}")
            file = Downloader.download(ctx, reel.permalink)
            val caption = buildCaption(d, reel)
            Store.log("info", "Uploading reel from @${p.username}")
            val collabs = if (d.settings.addCollaborator) listOf(p.username) else null
            val mediaId = InstagramApi.publishReel(d.settings, file, caption, collabs)
            Store.update { x ->
                x.copy(
                    settings = if (reel.captionOverride.isNullOrBlank())
                        x.settings.copy(captionIndex = x.settings.captionIndex + 1) else x.settings,
                    reels = x.reels.map {
                        if (it.id == reel.id) it.copy(
                            status = "posted", postedMediaId = mediaId, queuePos = null,
                            postedAt = System.currentTimeMillis(), error = null,
                        ) else it
                    },
                )
            }
            Store.log("success", "Posted reel from @${p.username}")
            mediaId
        } catch (e: Exception) {
            val msg = e.message ?: e.toString()
            setReel(reel.id) { it.copy(status = "failed", queuePos = null, error = msg.take(500)) }
            Store.log("error", "Failed to post @${p.username}: $msg")
            throw e
        } finally {
            file?.delete()
        }
    }
}
