package com.abhishek.ame.music.data.lyrics

import com.abhishek.ame.music.data.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request

/** Plain-text keyless lyrics fallback from Lyrics.ovh. */
object LyricsOvhLyrics {

    private const val BASE = "https://api.lyrics.ovh/v1"
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun lyrics(title: String, artist: String): List<LyricLine>? = withContext(Dispatchers.IO) {
        val cleanArtist = artist.substringBefore(',').substringBefore('&').trim()
        val cleanTitle = title.trim()
        if (cleanArtist.isEmpty() || cleanTitle.isEmpty()) return@withContext null

        val url = BASE.toHttpUrl().newBuilder()
            .addPathSegment(cleanArtist)
            .addPathSegment(cleanTitle)
            .build()
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "Ame (https://github.com/ame)")
            .build()
        val body = runCatching {
            Http.client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) null else resp.body?.string()
            }
        }.getOrNull() ?: return@withContext null

        val raw = (json.parseToJsonElement(body) as? JsonObject)
            ?.get("lyrics")?.jsonPrimitive?.contentOrNull
            ?.takeIf { it.isNotBlank() }
            ?: return@withContext null

        raw.lineSequence()
            .map(String::trim)
            .filter(String::isNotEmpty)
            .map { LyricLine(0L, it) }
            .toList()
            .takeIf { it.isNotEmpty() }
    }
}
