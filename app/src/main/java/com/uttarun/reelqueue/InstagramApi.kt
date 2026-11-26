package com.uttarun.reelqueue

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

class IGException(message: String) : Exception(message)

/** Instagram Graph API (official): discovery + Reels publishing via Facebook Login tokens. */
object InstagramApi {
    private const val GRAPH = "https://graph.facebook.com"
    private const val RUPLOAD = "https://rupload.facebook.com/ig-api-upload"

    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.MINUTES)
        .writeTimeout(10, TimeUnit.MINUTES)
        .build()

    private fun exec(req: Request): JSONObject {
        client.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            val json = try {
                JSONObject(body)
            } catch (e: Exception) {
                throw IGException("HTTP ${resp.code}: ${body.take(200)}")
            }
            json.optJSONObject("error")?.let { err ->
                val msg = err.optString("error_user_msg").ifBlank { err.optString("message", "Unknown error") }
                throw IGException(msg)
            }
            if (!resp.isSuccessful) throw IGException("HTTP ${resp.code}")
            return json
        }
    }

    private fun get(path: String, params: Map<String, String>): JSONObject {
        val url = "$GRAPH/$path".toHttpUrl().newBuilder().apply {
            params.forEach { (k, v) -> addQueryParameter(k, v) }
        }.build()
        return exec(Request.Builder().url(url).get().build())
    }

    private fun post(path: String, params: Map<String, String>): JSONObject {
        val form = FormBody.Builder().apply { params.forEach { (k, v) -> add(k, v) } }.build()
        return exec(Request.Builder().url("$GRAPH/$path").post(form).build())
    }

    data class LinkedAccount(val pageName: String, val igId: String?, val igUsername: String?)

    suspend fun findAccounts(s: Settings): List<LinkedAccount> = withContext(Dispatchers.IO) {
        val arr = get(
            "${s.apiVersion}/me/accounts",
            mapOf("fields" to "name,instagram_business_account{id,username}", "access_token" to s.accessToken)
        ).optJSONArray("data") ?: JSONArray()
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            val ig = o.optJSONObject("instagram_business_account")
            LinkedAccount(o.optString("name"), ig?.optString("id"), ig?.optString("username"))
        }
    }

    suspend fun whoami(s: Settings): String = withContext(Dispatchers.IO) {
        get("${s.apiVersion}/${s.igUserId}", mapOf("fields" to "username", "access_token" to s.accessToken))
            .optString("username")
    }

    data class Discovered(val name: String?, val followers: Int?, val media: List<JSONObject>)

    /** Another Business/Creator account's public info + recent media. No view counts are exposed. */
    suspend fun businessDiscovery(s: Settings, username: String, limit: Int = 50): Discovered = withContext(Dispatchers.IO) {
        val fields = "business_discovery.username($username)" +
            "{username,name,followers_count,media.limit($limit)" +
            "{id,media_type,media_product_type,permalink,like_count,comments_count,timestamp,caption," +
            "thumbnail_url,media_url,children{media_type,media_url}}}"
        val bd = get("${s.apiVersion}/${s.igUserId}", mapOf("fields" to fields, "access_token" to s.accessToken))
            .getJSONObject("business_discovery")
        val arr = bd.optJSONObject("media")?.optJSONArray("data") ?: JSONArray()
        Discovered(
            name = bd.optString("name").ifBlank { null },
            followers = if (bd.has("followers_count")) bd.optInt("followers_count") else null,
            media = (0 until arr.length()).map { arr.getJSONObject(it) },
        )
    }

    /** Upload a local video as a Reel and publish it. Returns the new media id. */
    suspend fun publishReel(s: Settings, video: File, caption: String, collaborators: List<String>?): String =
        withContext(Dispatchers.IO) {
            val params = mutableMapOf(
                "media_type" to "REELS",
                "upload_type" to "resumable",
                "caption" to caption,
                "share_to_feed" to s.shareToFeed.toString(),
                "access_token" to s.accessToken,
            )
            if (!collaborators.isNullOrEmpty()) params["collaborators"] = JSONArray(collaborators).toString()
            val containerId = post("${s.apiVersion}/${s.igUserId}/media", params).getString("id")

            val upload = Request.Builder()
                .url("$RUPLOAD/${s.apiVersion}/$containerId")
                .header("Authorization", "OAuth ${s.accessToken}")
                .header("offset", "0")
                .header("file_size", video.length().toString())
                .post(video.asRequestBody("application/octet-stream".toMediaType()))
                .build()
            exec(upload)

            waitFinished(s, containerId)
            publish(s, containerId)
        }

    private suspend fun waitFinished(s: Settings, containerId: String) {
        val deadline = System.currentTimeMillis() + 6 * 60_000
        while (true) {
            val st = get(
                "${s.apiVersion}/$containerId",
                mapOf("fields" to "status_code,status", "access_token" to s.accessToken)
            )
            val code = st.optString("status_code")
            if (code == "FINISHED" || code.isBlank()) return
            if (code == "ERROR" || code == "EXPIRED") {
                throw IGException("Instagram couldn't process the media: ${st.optString("status")}")
            }
            if (System.currentTimeMillis() > deadline) {
                throw IGException("Timed out waiting for Instagram to process the media")
            }
            delay(5_000)
        }
    }

    private fun publish(s: Settings, containerId: String): String =
        post(
            "${s.apiVersion}/${s.igUserId}/media_publish",
            mapOf("creation_id" to containerId, "access_token" to s.accessToken)
        ).getString("id")

    private fun baseParams(s: Settings, caption: String?, collaborators: List<String>?) =
        mutableMapOf("access_token" to s.accessToken).apply {
            caption?.let { put("caption", it) }
            if (!collaborators.isNullOrEmpty()) put("collaborators", JSONArray(collaborators).toString())
        }

    /** Publish a single photo. Instagram fetches the image from [imageUrl] itself. */
    suspend fun publishImage(s: Settings, imageUrl: String, caption: String, collaborators: List<String>?): String =
        withContext(Dispatchers.IO) {
            val params = baseParams(s, caption, collaborators).apply { put("image_url", imageUrl) }
            val id = post("${s.apiVersion}/${s.igUserId}/media", params).getString("id")
            waitFinished(s, id)
            publish(s, id)
        }

    /** Publish a carousel. [items] = (media_type, url) pairs, max 10. */
    suspend fun publishCarousel(
        s: Settings, items: List<Pair<String, String>>, caption: String, collaborators: List<String>?,
    ): String = withContext(Dispatchers.IO) {
        val childIds = items.take(10).map { (type, url) ->
            val params = baseParams(s, null, null).apply {
                put("is_carousel_item", "true")
                if (type == "VIDEO") {
                    put("media_type", "VIDEO"); put("video_url", url)
                } else {
                    put("image_url", url)
                }
            }
            post("${s.apiVersion}/${s.igUserId}/media", params).getString("id")
        }
        childIds.forEach { waitFinished(s, it) }
        val parent = baseParams(s, caption, collaborators).apply {
            put("media_type", "CAROUSEL"); put("children", childIds.joinToString(","))
        }
        val id = post("${s.apiVersion}/${s.igUserId}/media", parent).getString("id")
        waitFinished(s, id)
        publish(s, id)
    }
}
