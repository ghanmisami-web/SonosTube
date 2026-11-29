package com.ghanmi.sonostube.youtube

import android.text.Html
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

enum class ResultKind { SONG, PLAYLIST, ARTIST }

data class YtItem(
    val kind: ResultKind,
    val id: String,          // videoId, playlistId or channelId
    val title: String,
    val subtitle: String,    // artist / channel
    val thumbnail: String?,
)

class YouTubeException(message: String) : Exception(message)

/**
 * Official YouTube Data API v3 (https://developers.google.com/youtube/v3).
 * Used for catalog search/metadata only; audio is streamed by the Sonos speaker
 * through the user's linked YouTube Music account.
 */
class YouTubeApi(private val keyProvider: () -> String?) {

    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    private val base = "https://www.googleapis.com/youtube/v3/"

    private suspend fun get(path: String, params: Map<String, String>): JSONObject = withContext(Dispatchers.IO) {
        val key = keyProvider()?.takeIf { it.isNotBlank() }
            ?: throw YouTubeException("Add your YouTube Data API key in Library → Settings to search.")
        val url = (base + path).toHttpUrl().newBuilder().apply {
            params.forEach { (k, v) -> addQueryParameter(k, v) }
            addQueryParameter("key", key)
        }.build()
        try {
            http.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val msg = runCatching {
                        JSONObject(body).getJSONObject("error").getString("message")
                    }.getOrDefault("HTTP ${resp.code}")
                    throw YouTubeException("YouTube API: $msg")
                }
                JSONObject(body)
            }
        } catch (e: IOException) {
            throw YouTubeException("Network error: ${e.message}")
        }
    }

    suspend fun search(query: String, kind: ResultKind, max: Int = 25): List<YtItem> {
        val params = mutableMapOf(
            "part" to "snippet",
            "q" to query,
            "maxResults" to max.toString(),
            "safeSearch" to "none",
        )
        when (kind) {
            ResultKind.SONG -> { params["type"] = "video"; params["videoCategoryId"] = "10" }
            ResultKind.PLAYLIST -> params["type"] = "playlist"
            ResultKind.ARTIST -> params["type"] = "channel"
        }
        val items = get("search", params).optJSONArray("items") ?: return emptyList()
        val out = ArrayList<YtItem>()
        for (i in 0 until items.length()) {
            val it = items.getJSONObject(i)
            val idObj = it.optJSONObject("id") ?: continue
            val sn = it.optJSONObject("snippet") ?: continue
            val id = when (kind) {
                ResultKind.SONG -> idObj.optString("videoId")
                ResultKind.PLAYLIST -> idObj.optString("playlistId")
                ResultKind.ARTIST -> idObj.optString("channelId")
            }
            if (id.isBlank()) continue
            out += toItem(kind, id, sn)
        }
        return out
    }

    /** Popular music right now (YouTube "Music" category chart). */
    suspend fun trendingMusic(region: String, max: Int = 25): List<YtItem> {
        val json = get("videos", mapOf(
            "part" to "snippet",
            "chart" to "mostPopular",
            "videoCategoryId" to "10",
            "regionCode" to region,
            "maxResults" to max.toString(),
        ))
        val items = json.optJSONArray("items") ?: return emptyList()
        return (0 until items.length()).mapNotNull { i ->
            val it = items.getJSONObject(i)
            val sn = it.optJSONObject("snippet") ?: return@mapNotNull null
            toItem(ResultKind.SONG, it.optString("id"), sn)
        }
    }

    suspend fun playlistTracks(playlistId: String, max: Int = 50): List<YtItem> {
        val json = get("playlistItems", mapOf(
            "part" to "snippet",
            "playlistId" to playlistId,
            "maxResults" to max.coerceAtMost(50).toString(),
        ))
        val items = json.optJSONArray("items") ?: return emptyList()
        return (0 until items.length()).mapNotNull { i ->
            val sn = items.getJSONObject(i).optJSONObject("snippet") ?: return@mapNotNull null
            val vid = sn.optJSONObject("resourceId")?.optString("videoId").orEmpty()
            val title = sn.optString("title")
            if (vid.isBlank() || title == "Private video" || title == "Deleted video") return@mapNotNull null
            val owner = sn.optString("videoOwnerChannelTitle", sn.optString("channelTitle"))
            val (artist, song) = splitArtist(decode(title), cleanChannel(owner))
            YtItem(ResultKind.SONG, vid, song, artist, thumb(sn))
        }
    }

    /** Most popular music videos of an artist channel. */
    suspend fun artistTracks(channelId: String, max: Int = 30): List<YtItem> {
        val items = get("search", mapOf(
            "part" to "snippet",
            "channelId" to channelId,
            "type" to "video",
            "order" to "viewCount",
            "maxResults" to max.toString(),
        )).optJSONArray("items") ?: return emptyList()
        return (0 until items.length()).mapNotNull { i ->
            val it = items.getJSONObject(i)
            val vid = it.optJSONObject("id")?.optString("videoId").orEmpty()
            val sn = it.optJSONObject("snippet") ?: return@mapNotNull null
            if (vid.isBlank()) null else toItem(ResultKind.SONG, vid, sn)
        }
    }

    private fun toItem(kind: ResultKind, id: String, sn: JSONObject): YtItem {
        val channel = cleanChannel(sn.optString("channelTitle"))
        val rawTitle = decode(sn.optString("title"))
        return if (kind == ResultKind.SONG) {
            val (artist, song) = splitArtist(rawTitle, channel)
            YtItem(kind, id, song, artist, thumb(sn))
        } else {
            YtItem(kind, id, rawTitle, if (kind == ResultKind.ARTIST) "Artist" else channel, thumb(sn))
        }
    }

    private fun thumb(sn: JSONObject): String? {
        val t = sn.optJSONObject("thumbnails") ?: return null
        for (k in listOf("high", "medium", "standard", "default")) {
            t.optJSONObject(k)?.optString("url")?.takeIf { it.isNotBlank() }?.let { return it }
        }
        return null
    }

    companion object {
        fun decode(s: String): String = Html.fromHtml(s, Html.FROM_HTML_MODE_LEGACY).toString()

        fun cleanChannel(c: String): String =
            c.removeSuffix(" - Topic").removeSuffix("VEVO").removeSuffix("Vevo").trim()

        /** "Artist - Song (Official Video)" -> ("Artist", "Song") */
        fun splitArtist(title: String, channel: String): Pair<String, String> {
            val cleaned = title
                .replace(Regex("\\s*[(\\[](official|lyric|lyrics|audio|video|visualizer|hd|4k|mv)[^)\\]]*[)\\]]", RegexOption.IGNORE_CASE), "")
                .trim()
            val idx = cleaned.indexOf(" - ")
            return if (idx > 0) cleaned.substring(0, idx).trim() to cleaned.substring(idx + 3).trim()
            else channel to cleaned
        }
    }
}
