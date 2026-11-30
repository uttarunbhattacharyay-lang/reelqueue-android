package com.uttarun.reelqueue

/**
 * Suggests a caption and up to 5 hashtags for a reel.
 * Instagram caps posts at 5 hashtags and rewards searchable keywords in the caption,
 * so: your page's tags first, then the creator's own specific tags, then keywords from their caption.
 */
object Suggest {
    const val MAX_TAGS = 5

    private val STOP = setOf(
        "this", "that", "with", "your", "from", "have", "just", "what", "when", "where", "more", "about", "they",
        "them", "their", "will", "here", "there", "into", "only", "like", "love", "really", "make", "made", "been",
        "were", "also", "some", "than", "then", "very", "much", "most", "over", "after", "before", "because", "every",
        "which", "while", "would", "could", "should", "being", "these", "those", "today", "always", "never", "still",
        "follow", "following", "comment", "comments", "share", "subscribe", "video", "videos", "reel", "reels",
        "link", "bio", "credit", "credits", "check", "page", "post", "posts", "insta", "instagram", "dm", "tag",
        "tags", "dont", "can't", "cant", "it's", "its", "i'm", "you're", "youre", "thank", "thanks", "please",
        "guys", "everyone", "friends", "time", "life", "day", "days", "good", "best", "new", "want", "need",
    )

    // Very broad tags: they add little reach on their own, so they're used last.
    private val GENERIC = setOf(
        "fyp", "foryou", "foryoupage", "viral", "viralreels", "explore", "explorepage", "trending", "trend",
        "reels", "reelsinstagram", "reelitfeelit", "instagram", "instagood", "instadaily", "love", "like4like",
        "likeforlikes", "followforfollowback", "follow4follow", "photooftheday", "reelkarofeelkaro",
    )

    fun hashtagsIn(text: String): List<String> =
        Regex("#([\\p{L}\\p{N}_]+)").findAll(text).map { it.groupValues[1].lowercase() }.distinct().toList()

    fun keywords(text: String?, max: Int = 3): List<String> {
        if (text.isNullOrBlank()) return emptyList()
        val cleaned = text.replace(Regex("#[\\p{L}\\p{N}_]+|@[A-Za-z0-9._]+|https?://\\S+"), " ")
        val words = Regex("\\p{L}{4,}").findAll(cleaned).map { it.value.lowercase() }.filter { it !in STOP }.toList()
        return words.groupingBy { it }.eachCount().entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { words.indexOf(it.key) })
            .take(max).map { it.key }
    }

    private fun hook(text: String?): String {
        if (text.isNullOrBlank()) return ""
        val line = text.replace(Regex("#[\\p{L}\\p{N}_]+|@[A-Za-z0-9._]+|https?://\\S+"), "")
            .lines().map { it.trim() }.firstOrNull { it.length >= 3 } ?: return ""
        val sentence = line.split(Regex("(?<=[.!?])\\s")).first()
        return if (sentence.length <= 100) sentence else sentence.take(97).trimEnd() + "…"
    }

    fun hashtags(brandTags: String, original: String?): String {
        val tags = LinkedHashSet<String>()
        hashtagsIn(brandTags).take(2).forEach { tags += it }
        val creatorTags = hashtagsIn(original.orEmpty())
        creatorTags.filter { it !in GENERIC }.forEach { if (tags.size < MAX_TAGS) tags += it }
        keywords(original, 4).forEach { if (tags.size < MAX_TAGS) tags += it }
        listOf("sareelove", "sareefashion", "indianwear", "ethnicwear", "reels").forEach { if (tags.size < MAX_TAGS) tags += it }
        return tags.take(MAX_TAGS).joinToString(" ") { "#$it" }
    }

    fun caption(template: String, creator: String?, original: String?): String {
        val handle = creator?.let { "@$it" } ?: "the creator"
        var text = template
            .replace("{handle}", handle)
            .replace("{topic}", keywords(original).joinToString(" "))
            .replace("{hook}", hook(original).ifBlank { "Saree elegance at its finest ✨" })
        text = text.lines().joinToString("\n") { it.replace(Regex(" {2,}"), " ").trim() }.trim()
        if (creator != null && !text.lowercase().contains(handle.lowercase())) text += "\n\n🎥 $handle"
        return text
    }

    /** Full suggestion using the next caption style in rotation. */
    fun forReel(d: Data, creator: String?, original: String?, styleOffset: Int = 0): Pair<String, String> {
        val caps = d.captions.filter { it.active }.map { it.text }.ifEmpty { listOf("{hook}\n\n🎥 Credit: {handle}") }
        val tpl = caps[Math.floorMod(d.settings.captionIndex + styleOffset, caps.size)]
        return caption(tpl, creator, original) to hashtags(d.settings.brandTags, original)
    }

    fun countTags(text: String) = hashtagsIn(text).size
}
