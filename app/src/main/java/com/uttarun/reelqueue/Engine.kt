package com.uttarun.reelqueue

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri

/** Mark → download → suggest caption → you post. */
object Engine {

    /** Finds an Instagram reel/post link inside shared text. */
    fun extractLink(text: String): String? =
        Regex("https?://(?:www\\.)?instagram\\.com/\\S+").find(text)?.value?.substringBefore("?")?.trimEnd('.', ',', ')')

    fun shortcode(url: String): String? =
        Regex("instagram\\.com/(?:[A-Za-z0-9._]+/)?(?:p|reel|reels|tv)/([A-Za-z0-9_-]+)").find(url)?.groupValues?.get(1)

    /** Adds a reel and starts downloading it. Returns a short message for the user. */
    fun mark(ctx: Context, link: String): String {
        val code = shortcode(link) ?: throw IllegalArgumentException("That isn't a link to a reel.")
        val existing = Store.data.reels.firstOrNull { shortcode(it.permalink) == code }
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

    /** Runs in the background: download with Seal engine, then write the caption + hashtags. */
    suspend fun downloadNow(ctx: Context, id: Long) {
        val r = Store.data.reels.firstOrNull { it.id == id } ?: return
        try {
            val dl = SealEngine.download(ctx, r.permalink, id)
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
            setReel(id) { it.copy(status = "failed", error = (e.message ?: e.toString()).take(300)) }
        }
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
