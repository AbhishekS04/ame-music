package com.abhishek.ame.music.data.innertube

import com.abhishek.ame.music.data.model.HomeFeed
import com.abhishek.ame.music.data.model.Song

actual object PlatformInnertubeParser {
    actual fun warm() {}

    actual fun parseHome(rawJson: ByteArray): HomeFeed =
        KotlinInnertubeFallback.parseHome(rawJson)

    actual fun parseHomeContinuation(rawJson: ByteArray): HomeFeed =
        KotlinInnertubeFallback.parseHomeContinuation(rawJson)

    actual fun collectSongsDeep(rawJson: ByteArray, show: String?): List<Song> =
        KotlinInnertubeFallback.collectSongsDeep(rawJson, show)

    actual fun extractVisitorData(rawJson: ByteArray): String? =
        KotlinInnertubeFallback.extractVisitorData(rawJson)
}
