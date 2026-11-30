package com.uttarun.reelqueue

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

class IGException(message: String) : Exception(message)

/** Instagram API with Instagram Login (official): log in, keep the token fresh, publish Reels. */
object InstagramApi {
    const val REDIRECT = "https://localhost/reelqueue/"
    private const val GRAPH = "https://graph.instagram.com"

    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(2, TimeUnit.MINUTES)
        .build()

    fun authorizeUrl(appId: String): String =
        "https://www.instagram.com/oauth/authorize?enable_fb_login=0&force_authentication=1" +
            "&client_id=${appId.trim()}" +
            "&redirect_uri=${URLEncoder.encode(REDIRECT, "UTF-8")}" +
            "&response_type=code" +
            "&scope=instagram_business_basic%2Cinstagram_business_content_publish"

    private fun exec(req: Request): JSONObject {
        client.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            val json = try {
                JSONObject(body)
            } catch (e: Exception) {
                throw IGException("HTTP ${resp.code}: ${body.take(200)}")
            }
            json.optJSONObject("error")?.let { err ->
                throw IGException(err.optString("error_user_msg").ifBlank { err.optString("message", "Unknown error") })
            }
            if (json.has("error_message")) throw IGException(json.optString("error_message"))
            if (!resp.isSuccessful) throw IGException("HTTP ${resp.code}")
            return json
        }
    }

    private fun get(url: String, params: Map<String, String>): JSONObject {
        val u = url.toHttpUrl().newBuilder().apply { params.forEach { (k, v) -> addQueryParameter(k, v) } }.build()
        return exec(Request.Builder().url(u).get().build())
    }

    private fun post(url: String, params: Map<String, String>): JSONObject {
        val form = FormBody.Builder().apply { params.forEach { (k, v) -> add(k, v) } }.build()
        return exec(Request.Builder().url(url).post(form).build())
    }

    /** Turns the code from the login page into a long-lived token + the account's id and username. */
    suspend fun login(s: Settings, code: String): Settings = withContext(Dispatchers.IO) {
        val short = post(
            "https://api.instagram.com/oauth/access_token",
            mapOf(
                "client_id" to s.appId.trim(),
                "client_secret" to s.appSecret.trim(),
                "grant_type" to "authorization_code",
                "redirect_uri" to REDIRECT,
                "code" to code,
            ),
        )
        val shortToken = short.optJSONArray("data")?.optJSONObject(0)?.optString("access_token")?.ifBlank { null }
            ?: short.getString("access_token")
        val long = get(
            "$GRAPH/access_token",
            mapOf("grant_type" to "ig_exchange_token", "client_secret" to s.appSecret.trim(), "access_token" to shortToken),
        ).getString("access_token")
        val me = get("$GRAPH/${s.apiVersion}/me", mapOf("fields" to "user_id,username", "access_token" to long))
        s.copy(
            accessToken = long,
            tokenTime = System.currentTimeMillis(),
            igUserId = me.optString("user_id").ifBlank { me.getString("id") },
            igUsername = me.optString("username"),
        )
    }

    /** Long-lived tokens last 60 days; refreshing every few days keeps you logged in for good. */
    suspend fun refreshIfNeeded(s: Settings): Settings = withContext(Dispatchers.IO) {
        if (System.currentTimeMillis() - s.tokenTime < 3L * 24 * 3600 * 1000) return@withContext s
        val j = get("$GRAPH/refresh_access_token", mapOf("grant_type" to "ig_refresh_token", "access_token" to s.accessToken))
        s.copy(accessToken = j.getString("access_token"), tokenTime = System.currentTimeMillis())
    }

    /** Publish a Reel. Instagram fetches the video itself from [videoUrl]. Returns the new media id. */
    suspend fun publishReel(s: Settings, videoUrl: String, caption: String, collaborators: List<String>?): String =
        withContext(Dispatchers.IO) {
            val base = "$GRAPH/${s.apiVersion}/${s.igUserId}"
            val params = mutableMapOf(
                "media_type" to "REELS",
                "video_url" to videoUrl,
                "caption" to caption,
                "share_to_feed" to s.shareToFeed.toString(),
                "access_token" to s.accessToken,
            )
            if (!collaborators.isNullOrEmpty()) params["collaborators"] = JSONArray(collaborators).toString()
            val containerId = post("$base/media", params).getString("id")

            val deadline = System.currentTimeMillis() + 8 * 60_000
            while (true) {
                val st = get("$GRAPH/${s.apiVersion}/$containerId",
                    mapOf("fields" to "status_code,status", "access_token" to s.accessToken))
                val code = st.optString("status_code")
                if (code == "FINISHED") break
                if (code == "ERROR" || code == "EXPIRED") {
                    throw IGException("Instagram couldn't process the video: ${st.optString("status")}")
                }
                if (System.currentTimeMillis() > deadline) throw IGException("Timed out waiting for Instagram to process the video")
                delay(8_000)
            }
            post("$base/media_publish", mapOf("creation_id" to containerId, "access_token" to s.accessToken)).getString("id")
        }
}
