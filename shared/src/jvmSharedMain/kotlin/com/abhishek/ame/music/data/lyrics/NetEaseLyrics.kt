package com.abhishek.ame.music.data.lyrics

import com.abhishek.ame.music.data.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import kotlin.math.abs

/** Line-synced & plain lyrics from NetEase Cloud Music's public catalogue. */
object NetEaseLyrics {

    private const val SEARCH = "https://music.163.com/api/search/get"
    private const val LYRIC = "https://music.163.com/api/song/lyric"
    private const val AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun lyrics(title: String, artist: String, durationMs: Long): List<LyricLine>? =
        withContext(Dispatchers.IO) {
            val query = listOf(title.trim(), artist.trim()).filter { it.isNotEmpty() }.joinToString(" ")
            if (query.isBlank()) return@withContext null

            val searchUrl = SEARCH.toHttpUrl().newBuilder()
                .addQueryParameter("s", query)
                .addQueryParameter("type", "1")
                .addQueryParameter("limit", "6")
                .build()
            val searchBody = get(searchUrl.toString()) ?: return@withContext null
            val songs = (json.parseToJsonElement(searchBody) as? JsonObject)
                ?.get("result")?.let { it as? JsonObject }
                ?.get("songs")?.let { it as? JsonArray }
                ?: return@withContext null

            val targetTitle = title.trim().lowercase()
            val songId = songs.mapNotNull { it as? JsonObject }
                .maxByOrNull { song ->
                    var score = 0
                    val name = song["name"]?.jsonPrimitive?.contentOrNull.orEmpty().lowercase()
                    if (name == targetTitle) score += 60
                    else if (name.contains(targetTitle) || targetTitle.contains(name)) score += 30
                    val durMs = song["duration"]?.jsonPrimitive?.intOrNull?.toLong() ?: 0L
                    if (durationMs > 0L && durMs > 0L) {
                        val diffSec = abs(durMs - durationMs) / 1000L
                        score += if (diffSec <= 4) 25 else if (diffSec <= 10) 10 else -20
                    }
                    score
                }
                ?.get("id")?.jsonPrimitive?.contentOrNull ?: return@withContext null

            val lyricUrl = LYRIC.toHttpUrl().newBuilder()
                .addQueryParameter("id", songId)
                .addQueryParameter("lv", "1")
                .addQueryParameter("tv", "-1")
                .build()
            val lyricBody = get(lyricUrl.toString()) ?: return@withContext null
            val lrc = (json.parseToJsonElement(lyricBody) as? JsonObject)
                ?.get("lrc")?.let { it as? JsonObject }
                ?.get("lyric")?.jsonPrimitive?.contentOrNull
                ?.takeIf { it.isNotBlank() }
                ?: return@withContext null

            val synced = LrcLib.parseLrc(lrc)
            if (synced.isNotEmpty()) return@withContext synced

            lrc.lineSequence()
                .map { it.replace(TIMESTAMP_TAG, "").trim() }
                .filter { it.isNotEmpty() }
                .map { LyricLine(0L, it) }
                .toList()
                .takeIf { it.isNotEmpty() }
        }

    private val TIMESTAMP_TAG = Regex("""\[[^\]]*]""")

    private fun get(url: String): String? {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", AGENT)
            .header("Referer", "https://music.163.com/")
            .build()
        return runCatching {
            Http.client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) null else resp.body?.string()
            }
        }.getOrNull()
    }
}
