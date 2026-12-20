package com.abhishek.ame.music.data.innertube

import com.abhishek.ame.music.data.model.HomeFeed
import com.abhishek.ame.music.data.model.Song
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Platform-accelerated Innertube JSON parser for cold-start hot paths.
 *
 * On Android, delegates to the native Rust library (`libame_innertube.so`) to avoid JVM heap
 * churn from large `JsonObject`/`JsonArray` DOM trees. On Desktop/JVM (or if native loading
 * fails), transparently falls back to [InnertubeParser].
 */
expect object PlatformInnertubeParser {
    fun warm()
    fun parseHome(rawJson: ByteArray): HomeFeed
    fun parseHomeContinuation(rawJson: ByteArray): HomeFeed
    fun collectSongsDeep(rawJson: ByteArray, show: String? = null): List<Song>
    fun extractVisitorData(rawJson: ByteArray): String?
}

internal object KotlinInnertubeFallback {
    private val json = Json { ignoreUnknownKeys = true }

    fun parseHome(rawJson: ByteArray): HomeFeed {
        val root = json.parseToJsonElement(rawJson.decodeToString()).jsonObject
        return HomeFeed(
            shelves = InnertubeParser.parseHome(root),
            continuation = InnertubeParser.continuationToken(root),
        )
    }

    fun parseHomeContinuation(rawJson: ByteArray): HomeFeed {
        val root = json.parseToJsonElement(rawJson.decodeToString()).jsonObject
        return HomeFeed(
            shelves = InnertubeParser.parseHomeContinuation(root),
            continuation = InnertubeParser.continuationToken(root),
        )
    }

    fun collectSongsDeep(rawJson: ByteArray, show: String? = null): List<Song> {
        val root = json.parseToJsonElement(rawJson.decodeToString()).jsonObject
        return InnertubeParser.collectSongsDeep(root, show)
    }

    fun extractVisitorData(rawJson: ByteArray): String? = runCatching {
        val root = json.parseToJsonElement(rawJson.decodeToString()).jsonObject
        root["responseContext"]?.jsonObject
            ?.get("visitorData")?.jsonPrimitive?.contentOrNull
            ?.takeIf { it.isNotEmpty() }
    }.getOrNull()
}
