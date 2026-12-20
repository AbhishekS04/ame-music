package com.abhishek.ame.music.data.innertube

import com.abhishek.ame.music.data.model.ArtistNameIndex
import com.abhishek.ame.music.data.model.ArtistRef
import com.abhishek.ame.music.data.model.HomeFeed
import com.abhishek.ame.music.data.model.HomeShelf
import com.abhishek.ame.music.data.model.ShelfItem
import com.abhishek.ame.music.data.model.ShelfLayout
import com.abhishek.ame.music.data.model.Song
import com.abhishek.ame.music.data.model.completeArtistCredits
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * JNI bridge matching `libame_innertube.so` exported symbols:
 * `Java_com_abhishek_ame_music_data_innertube_AndroidNativeParser_*`.
 */
internal object AndroidNativeParser {
    val isLoaded: Boolean = try {
        System.loadLibrary("ame_innertube")
        true
    } catch (_: UnsatisfiedLinkError) {
        false
    } catch (_: SecurityException) {
        false
    }

    @JvmStatic
    external fun parseHomeBytes(rawJson: ByteArray): ByteArray?

    @JvmStatic
    external fun parseHomeContinuationBytes(rawJson: ByteArray): ByteArray?

    @JvmStatic
    external fun collectSongsDeepBytes(rawJson: ByteArray, show: String?): ByteArray?

    @JvmStatic
    external fun extractVisitorData(rawJson: ByteArray): String?
}

actual object PlatformInnertubeParser {

    actual fun warm() {
        AndroidNativeParser.isLoaded
    }

    actual fun parseHome(rawJson: ByteArray): HomeFeed {
        if (AndroidNativeParser.isLoaded) {
            val encoded = AndroidNativeParser.parseHomeBytes(rawJson)
            if (encoded != null) {
                return runCatching { WireDecoder.decodeHomeFeed(encoded) }
                    .getOrElse { KotlinInnertubeFallback.parseHome(rawJson) }
            }
        }
        return KotlinInnertubeFallback.parseHome(rawJson)
    }

    actual fun parseHomeContinuation(rawJson: ByteArray): HomeFeed {
        if (AndroidNativeParser.isLoaded) {
            val encoded = AndroidNativeParser.parseHomeContinuationBytes(rawJson)
            if (encoded != null) {
                return runCatching { WireDecoder.decodeHomeFeed(encoded) }
                    .getOrElse { KotlinInnertubeFallback.parseHomeContinuation(rawJson) }
            }
        }
        return KotlinInnertubeFallback.parseHomeContinuation(rawJson)
    }

    actual fun collectSongsDeep(rawJson: ByteArray, show: String?): List<Song> {
        if (AndroidNativeParser.isLoaded) {
            val encoded = AndroidNativeParser.collectSongsDeepBytes(rawJson, show)
            if (encoded != null) {
                return runCatching { WireDecoder.decodeSongs(encoded) }
                    .getOrElse { KotlinInnertubeFallback.collectSongsDeep(rawJson, show) }
            }
        }
        return KotlinInnertubeFallback.collectSongsDeep(rawJson, show)
    }

    actual fun extractVisitorData(rawJson: ByteArray): String? {
        if (AndroidNativeParser.isLoaded) {
            return AndroidNativeParser.extractVisitorData(rawJson)
        }
        return KotlinInnertubeFallback.extractVisitorData(rawJson)
    }
}

/**
 * Zero-intermediate-array little-endian decoder reading directly from the backing `ByteArray`
 * returned across JNI by `libame_innertube.so`.
 */
private object WireDecoder {
    private const val FLAG_IS_VIDEO = 1 shl 0
    private const val FLAG_IS_EXPLICIT = 1 shl 1
    private const val FLAG_IS_PRIVATE_UPLOAD = 1 shl 2

    fun decodeHomeFeed(bytes: ByteArray): HomeFeed {
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val continuation = readNullableString(buf, bytes)
        val shelfCount = buf.int
        require(shelfCount >= 0) { "Negative shelfCount: $shelfCount" }

        val shelves = ArrayList<HomeShelf>(shelfCount)
        repeat(shelfCount) {
            val title = readString(buf, bytes)
            val subtitle = readString(buf, bytes)
            val moreBrowseId = readNullableString(buf, bytes)
            val moreParams = readNullableString(buf, bytes)
            val layout = when (buf.get().toInt() and 0xFF) {
                1 -> ShelfLayout.LIST
                2 -> ShelfLayout.VIDEO
                else -> ShelfLayout.CARDS
            }
            val itemCount = buf.int
            require(itemCount >= 0) { "Negative itemCount: $itemCount" }

            val items = ArrayList<ShelfItem>(itemCount)
            repeat(itemCount) {
                val itemTitle = readString(buf, bytes)
                val itemSubtitle = readString(buf, bytes)
                val thumbnailUrl = readNullableString(buf, bytes)
                val videoId = readNullableString(buf, bytes)
                val browseId = readNullableString(buf, bytes)
                val isVideo = buf.get().toInt() != 0
                items.add(
                    ShelfItem(
                        title = itemTitle,
                        subtitle = itemSubtitle,
                        thumbnailUrl = thumbnailUrl,
                        videoId = videoId,
                        browseId = browseId,
                        isVideo = isVideo,
                    ),
                )
            }

            shelves.add(
                HomeShelf(
                    title = title,
                    items = items,
                    subtitle = subtitle,
                    moreBrowseId = moreBrowseId,
                    moreParams = moreParams,
                    layout = layout,
                ),
            )
        }

        return HomeFeed(shelves = shelves, continuation = continuation)
    }

    fun decodeSongs(bytes: ByteArray): List<Song> {
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val songCount = buf.int
        require(songCount >= 0) { "Negative songCount: $songCount" }

        val songs = ArrayList<Song>(songCount)
        repeat(songCount) {
            val videoId = readString(buf, bytes)
            val title = readString(buf, bytes)
            val artist = readString(buf, bytes)
            val thumbnailUrl = readNullableString(buf, bytes)
            val durationText = readNullableString(buf, bytes)
            val artistId = readNullableString(buf, bytes)
            val albumId = readNullableString(buf, bytes)
            val albumName = readNullableString(buf, bytes)
            val setVideoId = readNullableString(buf, bytes)
            val feedbackToken = readNullableString(buf, bytes)
            val rawArtistSegment = readString(buf, bytes)

            val flags = buf.get().toInt() and 0xFF
            val isVideo = (flags and FLAG_IS_VIDEO) != 0
            val isExplicit: Boolean? = if ((flags and FLAG_IS_EXPLICIT) != 0) true else null
            val isPrivateUpload = (flags and FLAG_IS_PRIVATE_UPLOAD) != 0

            val artistRefCount = buf.int
            require(artistRefCount >= 0) { "Negative artistRefCount: $artistRefCount" }
            val linkedArtists = if (artistRefCount == 0) {
                emptyList()
            } else {
                ArrayList<ArtistRef>(artistRefCount).apply {
                    repeat(artistRefCount) {
                        val refName = readString(buf, bytes)
                        val refBrowseId = readNullableString(buf, bytes)
                        add(ArtistRef(name = refName, browseId = refBrowseId))
                    }
                }
            }

            if (isPrivateUpload) UploadedTracks.mark(videoId)
            if (linkedArtists.isNotEmpty()) ArtistNameIndex.record(linkedArtists)

            songs.add(
                Song(
                    videoId = videoId,
                    title = title,
                    artist = artist,
                    thumbnailUrl = thumbnailUrl,
                    durationText = durationText,
                    artistId = artistId,
                    artists = completeArtistCredits(rawArtistSegment, linkedArtists),
                    albumId = albumId,
                    albumName = albumName,
                    setVideoId = setVideoId,
                    isVideo = isVideo,
                    isExplicit = isExplicit,
                    feedbackToken = feedbackToken,
                ),
            )
        }

        return songs
    }

    private fun readString(buf: ByteBuffer, backing: ByteArray): String {
        val len = buf.int
        if (len == 0) return ""
        require(len > 0 && len <= buf.remaining()) { "Invalid string length: $len" }
        val pos = buf.position()
        buf.position(pos + len)
        return String(backing, pos, len, Charsets.UTF_8)
    }

    private fun readNullableString(buf: ByteBuffer, backing: ByteArray): String? {
        val len = buf.int
        if (len < 0) return null
        if (len == 0) return ""
        require(len <= buf.remaining()) { "Invalid nullable string length: $len" }
        val pos = buf.position()
        buf.position(pos + len)
        return String(backing, pos, len, Charsets.UTF_8)
    }
}
