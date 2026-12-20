package com.abhishek.ame.music.data.lyrics

import com.abhishek.ame.music.data.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import kotlin.math.abs

/**
 * Lyrics from JioSaavn's public catalogue API.
 *
 * Especially strong for Indian languages (Hindi, Punjabi, Tamil, Telugu,
 * Malayalam, Kannada, Marathi, Bengali, Gujarati, Bhojpuri, Haryanvi).
 */
object JioSaavnLyrics {

    private const val API = "https://www.jiosaavn.com/api.php"
    private const val AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun lyrics(title: String, artist: String, durationMs: Long): List<LyricLine>? =
        withContext(Dispatchers.IO) {
            val songId = findSongIdWithLyrics(title, artist, (durationMs / 1000L).toInt())
                ?: return@withContext null
            val rawLyrics = fetchLyricsById(songId) ?: return@withContext null
            val cleaned = rawLyrics
                .replace("<br\\s*/?>".toRegex(RegexOption.IGNORE_CASE), "\n")
                .replace("&amp;", "&")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
            cleaned.lineSequence()
                .map(String::trim)
                .filter(String::isNotEmpty)
                .map { LyricLine(0L, it) }
                .toList()
                .takeIf { it.isNotEmpty() }
        }

    private fun findSongIdWithLyrics(title: String, artist: String, targetSec: Int): String? {
        val query = listOf(title.trim(), artist.trim()).filter { it.isNotEmpty() }.joinToString(" ")
        if (query.isBlank()) return null
        val url = API.toHttpUrl().newBuilder()
            .addQueryParameter("__call", "search.getResults")
            .addQueryParameter("_format", "json")
            .addQueryParameter("_marker", "0")
            .addQueryParameter("api_version", "4")
            .addQueryParameter("ctx", "web6dot0")
            .addQueryParameter("n", "8")
            .addQueryParameter("p", "1")
            .addQueryParameter("q", query)
            .build()
        val body = get(url.toString()) ?: return null
        val root = json.parseToJsonElement(body) as? JsonObject ?: return null
        val results = root["results"] as? JsonArray ?: return null
        val targetTitle = title.trim().lowercase()
        val targetArtist = artist.trim().lowercase()

        var bestId: String? = null
        var bestScore = Int.MIN_VALUE
        for (item in results) {
            val obj = item as? JsonObject ?: continue
            val moreInfo = obj["more_info"] as? JsonObject ?: continue
            val hasLyrics = moreInfo["has_lyrics"]?.jsonPrimitive?.contentOrNull
                ?.equals("true", ignoreCase = true) == true
            if (!hasLyrics) continue
            val id = obj["id"]?.jsonPrimitive?.contentOrNull ?: continue
            val songTitle = (obj["title"] ?: obj["song"])?.jsonPrimitive?.contentOrNull.orEmpty().lowercase()
            val primaryArtists = moreInfo["artistMap"]?.let { it as? JsonObject }
                ?.get("primary_artists")?.let { it as? JsonArray }
                ?.joinToString(" ") { artistElem ->
                    (artistElem as? JsonObject)?.get("name")?.jsonPrimitive?.contentOrNull.orEmpty()
                }.orEmpty().lowercase()
            val singers = (obj["subtitle"]?.jsonPrimitive?.contentOrNull.orEmpty() + " " + primaryArtists).lowercase()
            val duration = moreInfo["duration"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 0

            var score = 0
            if (songTitle == targetTitle) score += 60
            else if (songTitle.contains(targetTitle) || targetTitle.contains(songTitle)) score += 30
            if (targetArtist.isNotEmpty() && singers.contains(targetArtist.substringBefore(',').trim())) score += 35
            if (targetSec > 0 && duration > 0) {
                val diff = abs(duration - targetSec)
                score += when {
                    diff <= 3 -> 25
                    diff <= 8 -> 10
                    else -> -15
                }
            }
            if (score > bestScore) {
                bestScore = score
                bestId = id
            }
        }
        return bestId
    }

    private fun fetchLyricsById(songId: String): String? {
        val url = API.toHttpUrl().newBuilder()
            .addQueryParameter("__call", "lyrics.getLyrics")
            .addQueryParameter("_format", "json")
            .addQueryParameter("_marker", "0")
            .addQueryParameter("api_version", "4")
            .addQueryParameter("ctx", "web6dot0")
            .addQueryParameter("lyrics_id", songId)
            .build()
        val body = get(url.toString()) ?: return null
        val root = json.parseToJsonElement(body) as? JsonObject ?: return null
        return root["lyrics"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
    }

    private fun get(url: String): String? {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", AGENT)
            .header("Referer", "https://www.jiosaavn.com/")
            .build()
        return runCatching {
            Http.client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) null else resp.body?.string()
            }
        }.getOrNull()
    }
}
