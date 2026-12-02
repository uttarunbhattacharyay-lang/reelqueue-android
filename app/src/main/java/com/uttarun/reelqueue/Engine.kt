package com.uttarun.reelqueue

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri

/** Mark → download → suggest caption → you post. */
object Engine {

    /** Finds an Instagram reel/post link inside shared text. */
    fun extractInstagram(text: String): String? =
        Regex("https?://(?:www\\.)?instagram\\.com/\\S+").find(text)?.value?.substringBefore("?")?.trimEnd('.', ',', ')')

    /** Finds any link inside shared text (Instagram links are cleaned up). */
    fun extractLink(text: String): String? =
        extractInstagram(text) ?: Regex("https?://[^\\s<>\"]+").find(text)?.value?.trimEnd('.', ',', ')')

    fun isInstagram(url: String) = shortcode(url) != null

    /** Same reel = same key, so nothing is added twice. */
    fun key(url: String): String = shortcode(url)?.let { "ig:$it" } ?: url.substringBefore("#").trimEnd('/')

    fun shortcode(url: String): String? =
        Regex("instagram\\.com/(?:[A-Za-z0-9._]+/)?(?:p|reel|reels|tv)/([A-Za-z0-9_-]+)").find(url)?.groupValues?.get(1)

    /** Adds a reel and starts downloading it. Returns a short message for the user. */
    fun mark(ctx: Context, link: String): String {
        if (!link.startsWith("http")) throw IllegalArgumentException("That isn't a link.")
        if (link.contains("instagram.com") && shortcode(link) == null) throw IllegalArgumentException("That isn't a link to a reel.")
        val k = key(link)
        val existing = Store.data.reels.firstOrNull { key(it.permalink) == k }
        if (existing != null) {
            return when (existing.status) {
                "failed" -> { retry(ctx, existing.id); "Trying that reel again…" }
                "posted" -> "You've already posted this reel."
                else -> "Already in your list."
            }
        }
        val r = Reel(id = Store.newId(), permalink = link, addedAt = System.currentTimeMillis())
        Store.update { it.copy(reels = it.reels + r) }
        Work.download(ctx, r.id)
        return "Marked ✓ Downloading…"
    }

    fun setReel(id: Long, change: (Reel) -> Reel) = Store.update { d ->
        d.copy(reels = d.reels.map { if (it.id == id) change(it) else it })
    }

    fun retry(ctx: Context, id: Long) {
        setReel(id) { it.copy(status = "downloading", error = null) }
        Work.download(ctx, id)
    }

    fun delete(ctx: Context, id: Long) {
        val r = Store.data.reels.firstOrNull { it.id == id } ?: return
        SealEngine.deleteFromGallery(ctx, r.videoUri)
        Store.update { d -> d.copy(reels = d.reels.filter { it.id != id }) }
    }

    /** You picked a video link in the "Find video" browser. */
    fun downloadFound(ctx: Context, id: Long, mediaUrl: String, referer: String) {
        setReel(id) { it.copy(status = "downloading", error = null) }
        Work.download(ctx, id, mediaUrl, referer)
    }

    /**
     * 1. Seal engine on the link. 2. If that fails (not Instagram): look inside the page's frames
     * for the video link, like Chrome DevTools, and try each one. 3. Still nothing: ask to use "Find video".
     */
    private suspend fun fetchVideo(ctx: Context, r: Reel, mediaUrl: String?, referer: String?): Downloaded {
        if (mediaUrl != null) return SealEngine.download(ctx, mediaUrl, r.id, referer)
        val first = try {
            return SealEngine.download(ctx, r.permalink, r.id)
        } catch (e: Exception) {
            e
        }
        if (isInstagram(r.permalink)) throw first
        setReel(r.id) { it.copy(error = "Searching the page's frames for the video…") }
        for (c in Finder.find(r.permalink).take(8)) {
            try {
                return SealEngine.download(ctx, c.url, r.id, c.referer)
            } catch (e: Exception) {
                // try the next link
            }
        }
        throw NeedsBrowser()
    }

    class NeedsBrowser : Exception("Couldn't find the video automatically. Tap “Find video” to pick it from the page.")

    /** Runs in the background: download with Seal engine, then write the caption + hashtags. */
    suspend fun downloadNow(ctx: Context, id: Long, mediaUrl: String? = null, referer: String? = null) {
        val r = Store.data.reels.firstOrNull { it.id == id } ?: return
        try {
            val dl = fetchVideo(ctx, r, mediaUrl, referer)
            val (caption, tags) = Suggest.forReel(Store.data, dl.creator, dl.caption)
            Store.update { d ->
                d.copy(
                    settings = d.settings.copy(captionIndex = d.settings.captionIndex + 1),
                    reels = d.reels.map {
                        if (it.id == id) it.copy(
                            status = "ready", creator = dl.creator, originalCaption = dl.caption,
                            videoUri = dl.videoUri.toString(), caption = caption, hashtags = tags, error = null,
                        ) else it
                    },
                )
            }
        } catch (e: Exception) {
            val status = if (e is NeedsBrowser) "needs_browser" else "failed"
            setReel(id) { it.copy(status = status, error = (e.message ?: e.toString()).take(300)) }
        }
    }

    fun openFinder(ctx: Context, r: Reel) {
        ctx.startActivity(
            Intent(ctx, SnifferActivity::class.java)
                .putExtra("reel", r.id).putExtra("url", r.permalink)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    fun fullText(r: Reel): String = listOf(r.caption.trim(), r.hashtags.trim()).filter { it.isNotEmpty() }.joinToString("\n\n")

    fun copy(ctx: Context, r: Reel) {
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("Caption", fullText(r)))
    }

    /** Copies the caption and opens Instagram with the video, ready to post. */
    fun openInInstagram(ctx: Context, r: Reel): String {
        val uri = r.videoUri ?: return "This reel isn't downloaded yet."
        copy(ctx, r)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "video/mp4"
            putExtra(Intent.EXTRA_STREAM, Uri.parse(uri))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val ig = Intent(send).setPackage("com.instagram.android").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            ctx.startActivity(ig)
            "Caption copied — paste it in Instagram"
        } catch (e: Exception) {
            ctx.startActivity(Intent.createChooser(send, "Post with").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            "Caption copied — paste it when posting"
        }
    }

    fun markPosted(id: Long) = setReel(id) { it.copy(status = "posted", postedAt = System.currentTimeMillis()) }
}
