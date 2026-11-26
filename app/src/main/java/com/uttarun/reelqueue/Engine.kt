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

    /** The short code in an Instagram link, e.g. instagram.com/reel/ABC123/ -> ABC123 */
    fun shortcode(url: String): String? =
        Regex("instagram\\.com/(?:[A-Za-z0-9._]+/)?(?:p|reel|reels|tv)/([A-Za-z0-9_-]+)").find(url)?.groupValues?.get(1)

    private fun kindOf(m: org.json.JSONObject): String = when {
        m.optString("media_product_type") == "REELS" || m.optString("media_type") == "VIDEO" -> "reel"
        m.optString("media_type") == "CAROUSEL_ALBUM" -> "carousel"
        else -> "image"
    }

    fun kindLabel(kind: String): String? = when (kind) {
        "image" -> "Photo"
        "carousel" -> "Carousel"
        "post" -> "Post"
        else -> null
    }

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
        val found = InstagramApi.businessDiscovery(s, p.username, if (p.itemsOnly) 100 else 50)
        Store.update { d ->
            val reels = d.reels.toMutableList()
            for (m in found.media) {
                val link = m.optString("permalink")
                if (link.isBlank()) continue
                val code = shortcode(link)
                val thumb = m.optString("thumbnail_url").ifBlank { m.optString("media_url") }.ifBlank { null }
                val i = reels.indexOfFirst {
                    it.profileId == id && (it.permalink == link || (code != null && shortcode(it.permalink) == code))
                }
                if (i >= 0) {
                    reels[i] = reels[i].copy(
                        mediaId = m.optString("id"),
                        likeCount = m.optInt("like_count"),
                        commentsCount = m.optInt("comments_count"),
                        postedOn = m.optString("timestamp").ifBlank { reels[i].postedOn },
                        originalCaption = m.optString("caption").ifBlank { reels[i].originalCaption },
                        thumbnailUrl = thumb ?: reels[i].thumbnailUrl,
                        kind = kindOf(m),
                    )
                } else if (!p.itemsOnly) {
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
                        kind = kindOf(m),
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

    /** Adds one reel/post link to a creator. Returns the item's id. */
    fun addReelUrl(profileId: Long, url: String): Long {
        val u = url.trim().substringBefore("?")
        val code = shortcode(u) ?: throw IllegalArgumentException("Paste a link to a reel or post, like instagram.com/reel/… or instagram.com/p/…")
        Store.data.reels.firstOrNull { shortcode(it.permalink) == code }?.let { return it.id }
        val kind = if (Regex("/(reel|reels|tv)/").containsMatchIn(u)) "reel" else "post"
        val id = Store.newId()
        Store.update { d -> d.copy(reels = d.reels + Reel(id = id, profileId = profileId, permalink = u, kind = kind)) }
        return id
    }

    /** Mark a single reel or post (the creator approved just this one) and queue it. */
    fun markItem(url: String, username: String, note: String): Pair<Long, Long> {
        val u = normalizeUsername(username)
        require(shortcode(url) != null) { "Paste a link to a reel or post, like instagram.com/reel/… or instagram.com/p/…" }
        require(u.isNotBlank()) { "Enter the creator's username." }
        val existing = Store.data.profiles.firstOrNull { it.username == u }
        val pid = existing?.id ?: Store.newId().also { newId ->
            Store.update {
                it.copy(profiles = it.profiles + Profile(
                    newId, u, permissionNote = note, addedAt = System.currentTimeMillis(), itemsOnly = true,
                ))
            }
        }
        val rid = addReelUrl(pid, url)
        if (note.isNotBlank() && existing != null && existing.permissionNote.isBlank()) {
            updateProfile(pid) { it.copy(permissionNote = note) }
        }
        queue(rid)
        return pid to rid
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
        val profiles = d.profiles.filter { it.active && !it.itemsOnly }.sortedWith(
            compareBy<Profile>({ p ->
                d.reels.filter { it.profileId == p.id && it.status == "posted" }.mapNotNull { it.postedAt }.maxOrNull() ?: 0L
            }, { it.id })
        )
        for (p in profiles) {
            d.reels.filter {
                it.profileId == p.id && it.status == "found" && (it.kind == "reel" || d.settings.autoPickPosts)
            }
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

    /** Fresh media info (incl. image URLs) for a post, found on the creator's account. */
    private suspend fun findOriginal(s: Settings, p: Profile, r: Reel): org.json.JSONObject? {
        val code = shortcode(r.permalink) ?: return null
        return try {
            InstagramApi.businessDiscovery(s, p.username, 100).media
                .firstOrNull { shortcode(it.optString("permalink")) == code }
        } catch (e: Exception) {
            null
        }
    }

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
            val caption = buildCaption(d, reel)
            val collabs = if (d.settings.addCollaborator) listOf(p.username) else null
            val media = if (reel.kind == "reel") null else findOriginal(d.settings, p, reel)
            val type = media?.optString("media_type")
            val mediaId = when {
                media != null && type == "IMAGE" -> {
                    Store.log("info", "Posting photo from @${p.username}")
                    InstagramApi.publishImage(d.settings, media.getString("media_url"), caption, collabs)
                }
                media != null && type == "CAROUSEL_ALBUM" -> {
                    val kids = media.optJSONObject("children")?.optJSONArray("data")
                        ?: throw IllegalStateException("Couldn't read the carousel's slides.")
                    val items = (0 until kids.length()).map { kids.getJSONObject(it) }
                        .filter { it.optString("media_url").isNotBlank() }
                        .map { it.optString("media_type") to it.optString("media_url") }
                    Store.log("info", "Posting ${items.size}-slide carousel from @${p.username}")
                    InstagramApi.publishCarousel(d.settings, items, caption, collabs)
                }
                media == null && reel.kind != "reel" && reel.kind != "post" ->
                    throw IllegalStateException(
                        "Couldn't find this post on @${p.username}'s account. Photo posts only work when the creator has a Business or Creator account."
                    )
                else -> {
                    Store.log("info", "Downloading ${reel.permalink}")
                    file = Downloader.download(ctx, reel.permalink)
                    Store.log("info", "Uploading reel from @${p.username}")
                    InstagramApi.publishReel(d.settings, file, caption, collabs)
                }
            }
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
