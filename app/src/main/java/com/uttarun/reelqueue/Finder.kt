package com.uttarun.reelqueue

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URL
import java.util.concurrent.TimeUnit

/**
 * Does what you'd do in Chrome DevTools: opens the page, looks inside every frame (iframe),
 * and collects the links that lead to the video.
 */
object Finder {
    /** kind = "media" (a direct video file / stream) or "frame" (an embedded player page). */
    data class Candidate(val url: String, val referer: String, val kind: String)

    const val UA =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val AD_HOSTS = listOf(
        "doubleclick", "googlesyndication", "googletagmanager", "google-analytics", "adservice", "facebook.com/plugins",
        "disqus", "recaptcha", "addthis", "sharethis", "popads", "popcash", "adsterra", "exoclick", "juicyads",
        "trafficjunky", "propellerads", "onclick", "outbrain", "taboola",
    )

    private val IFRAME = Regex("""<iframe\b[^>]*?\b(?:data-src|data-lazy-src|src)\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val VIDEO_TAG = Regex("""<(?:video|source)\b[^>]*?\bsrc\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val META_A = Regex(
        """<meta\b[^>]*?(?:property|name)\s*=\s*["'](?:og:video(?::secure_url|:url)?|twitter:player:stream)["'][^>]*?content\s*=\s*["']([^"']+)["']""",
        RegexOption.IGNORE_CASE,
    )
    private val META_B = Regex(
        """<meta\b[^>]*?content\s*=\s*["']([^"']+)["'][^>]*?(?:property|name)\s*=\s*["'](?:og:video(?::secure_url|:url)?|twitter:player:stream)["']""",
        RegexOption.IGNORE_CASE,
    )
    private val MEDIA_URL = Regex("""https?:\\?/\\?/[^"'\s<>()]+?\.(?:mp4|m3u8|webm|mov|m4v)(?:\?[^"'\s<>()]*)?""", RegexOption.IGNORE_CASE)

    fun isMediaUrl(u: String): Boolean =
        Regex("""\.(mp4|m3u8|webm|mov|m4v)(\?|$)""", RegexOption.IGNORE_CASE).containsMatchIn(u) ||
            u.contains("mime=video", ignoreCase = true) || u.contains("/videoplayback", ignoreCase = true)

    private fun isAd(u: String) = AD_HOSTS.any { u.contains(it, ignoreCase = true) }

    private fun resolve(base: String, raw: String): String? {
        val s = raw.trim().replace("\\/", "/").replace("&amp;", "&")
        if (s.isEmpty() || s.startsWith("javascript:") || s.startsWith("about:") || s.startsWith("data:") || s.startsWith("blob:")) return null
        return runCatching { URL(URL(base), if (s.startsWith("//")) "https:$s" else s).toString() }.getOrNull()
    }

    private fun fetch(url: String, referer: String?): String? = runCatching {
        val req = Request.Builder().url(url).header("User-Agent", UA).apply { referer?.let { header("Referer", it) } }.build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@use null
            val type = resp.header("Content-Type").orEmpty()
            if (type.startsWith("video/")) return@use null
            resp.body?.source()?.let { src -> src.request(2_000_000); src.buffer.clone().readUtf8() }
        }
    }.getOrNull()

    /** Crawls the page and its frames (up to 3 levels deep). Direct video links come first. */
    suspend fun find(pageUrl: String): List<Candidate> = withContext(Dispatchers.IO) {
        val media = LinkedHashMap<String, Candidate>()
        val frames = LinkedHashMap<String, Candidate>()
        val seen = HashSet<String>()

        fun crawl(url: String, referer: String?, depth: Int) {
            if (depth > 3 || !seen.add(url) || seen.size > 25) return
            val html = fetch(url, referer) ?: return
            val found = (VIDEO_TAG.findAll(html) + META_A.findAll(html) + META_B.findAll(html)).map { it.groupValues[1] } +
                MEDIA_URL.findAll(html).map { it.value }
            found.mapNotNull { resolve(url, it) }.filter { !isAd(it) }.forEach { u ->
                if (u !in media) media[u] = Candidate(u, url, "media")
            }
            IFRAME.findAll(html).mapNotNull { resolve(url, it.groupValues[1]) }
                .filter { !isAd(it) && it.startsWith("http") }
                .toList()
                .forEach { f ->
                    if (isMediaUrl(f)) {
                        if (f !in media) media[f] = Candidate(f, url, "media")
                    } else {
                        if (f !in frames) frames[f] = Candidate(f, url, "frame")
                        crawl(f, url, depth + 1)
                    }
                }
        }

        crawl(pageUrl, null, 0)
        // Prefer full files over streams, and streams over everything else
        val sortedMedia = media.values.sortedBy { c ->
            when {
                c.url.contains(".mp4", true) -> 0
                c.url.contains(".m3u8", true) -> 1
                else -> 2
            }
        }
        sortedMedia + frames.values
    }
}
