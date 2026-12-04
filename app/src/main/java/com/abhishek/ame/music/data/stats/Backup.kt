package com.abhishek.ame.music.data.stats

import android.content.Context
import android.net.Uri
import android.os.Build
import com.abhishek.ame.music.BuildConfig
import com.abhishek.ame.music.data.OfflinePlaylist
import com.abhishek.ame.music.data.OfflinePlaylists
import com.abhishek.ame.music.data.model.Song
import com.abhishek.ame.music.data.settings.AppSettings
import com.abhishek.ame.music.data.settings.SearchHistory
import com.abhishek.ame.music.data.spotify.LocalPlaylist
import com.abhishek.ame.music.data.spotify.LocalPlaylistStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * The whole of what this app knows about you, as one JSON file you own.
 *
 * Includes preferences (excluding credentials), listening statistics & Replay
 * age state, locally created playlists, and offline playlists. Audio caches,
 * downloaded media files, and artwork are intentionally excluded.
 */
object Backup {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    fun currentDeviceName(): String {
        val manufacturer = Build.MANUFACTURER.orEmpty().trim()
        val model = Build.MODEL.orEmpty().trim()
        return when {
            model.isEmpty() -> "Android Device"
            manufacturer.isEmpty() -> model
            model.startsWith(manufacturer, ignoreCase = true) -> model
            else -> "$manufacturer $model"
        }
    }

    /** A suggested filename, dated so successive exports don't collide. */
    fun suggestedName(): String =
        "ame-backup-${DateTimeFormatter.ofPattern("yyyy-MM-dd").format(
            Instant.now().atZone(ZoneId.systemDefault()),
        )}.json"

    data class ExportPayload(
        val jsonText: String,
        val deviceId: String,
        val deviceName: String,
        val exportedAt: String,
        val months: Int,
        val settings: Int,
        val playlists: Int,
        val listeningMinutes: Long,
    )

    suspend fun exportPayload(): Result<ExportPayload> = withContext(Dispatchers.IO) {
        runCatching {
            val buckets = ListeningStats.exportAll()
            val localPlaylists = LocalPlaylistStore.exportAll()
            val offlinePlaylists = OfflinePlaylists.exportAll()
            val listeningAge = ListeningAgeStore.exportAll()
            val settingsMap = AppSettings.exportPrefs().mapNotNull { (key, value) ->
                PrefValue.of(value)?.let { key to it }
            }.toMap()
            val deviceId = AppSettings.getOrCreateDriveDeviceId()
            val deviceName = currentDeviceName()
            val exportedAt = Instant.now().toString()
            val totalListeningMs = buckets.sumOf { bucket -> bucket.tracks.sumOf { it.ms } }
            val file = BackupFile(
                versionName = BuildConfig.VERSION_NAME,
                exportedAt = exportedAt,
                deviceId = deviceId,
                deviceName = deviceName,
                settings = settingsMap,
                listening = buckets,
                localPlaylists = localPlaylists.map { it.toStored() },
                offlinePlaylists = offlinePlaylists.map { it.toStored() },
                listeningAge = listeningAge,
            )
            ExportPayload(
                jsonText = json.encodeToString(BackupFile.serializer(), file),
                deviceId = deviceId,
                deviceName = deviceName,
                exportedAt = exportedAt,
                months = buckets.size,
                settings = settingsMap.size,
                playlists = localPlaylists.size + offlinePlaylists.count { it.songs.isNotEmpty() || !it.isLiked },
                listeningMinutes = totalListeningMs / 60_000L,
            )
        }
    }

    /**
     * Writes a backup to [target], a document the user picked.
     */
    suspend fun exportTo(context: Context, target: Uri): Result<Int> = withContext(Dispatchers.IO) {
        exportPayload().mapCatching { payload ->
            context.contentResolver.openOutputStream(target, "wt")
                ?.use { it.write(payload.jsonText.toByteArray()) }
                ?: error("Couldn't open that file for writing")
            payload.months
        }
    }

    /**
     * Reads [source] and replaces this device's settings, listening, and playlists with it.
     */
    suspend fun importFrom(context: Context, source: Uri): Result<Summary> = withContext(Dispatchers.IO) {
        runCatching {
            context.contentResolver.openInputStream(source)
                ?.use { it.readBytes().decodeToString() }
                ?: error("Couldn't open that file")
        }.mapCatching { text ->
            importJson(text).getOrThrow()
        }
    }

    suspend fun importJson(text: String): Result<Summary> = withContext(Dispatchers.IO) {
        runCatching {
            val file = runCatching { json.decodeFromString(BackupFile.serializer(), text) }
                .getOrElse { error("That doesn't look like a Ame backup") }
            require(file.app == APP_TAG) { "That backup is from another app" }
            require(file.version <= SCHEMA_VERSION) {
                "That backup was written by a newer version of Ame"
            }

            ListeningStats.importAll(file.listening)
            file.listeningAge?.let { ListeningAgeStore.importAll(it) }
            if (file.version >= 2 || file.localPlaylists.isNotEmpty()) {
                LocalPlaylistStore.importAll(file.localPlaylists.map { it.toLocalPlaylist() })
            }
            if (file.version >= 2 || file.offlinePlaylists.isNotEmpty()) {
                OfflinePlaylists.importAll(file.offlinePlaylists.map { it.toOfflinePlaylist() })
            }
            AppSettings.importPrefs(file.settings.mapValues { it.value.decoded() })
            SearchHistory.reload()
            Summary(
                months = file.listening.size,
                settings = file.settings.size,
                playlists = file.localPlaylists.size + file.offlinePlaylists.count { it.songs.isNotEmpty() || it.id != OfflinePlaylists.LIKED_ID },
                from = file.versionName,
                at = file.exportedAt,
                deviceName = file.deviceName,
            )
        }
    }

    /** What an import turned out to contain, for the line shown afterwards. */
    data class Summary(
        val months: Int,
        val settings: Int,
        val playlists: Int = 0,
        val from: String,
        val at: String,
        val deviceName: String = "",
    )

    private const val APP_TAG = "ame"

    /**
     * Bump when the shape below stops being readable by an older build. A file
     * from a *newer* schema is refused rather than partially read; one from an
     * older schema is read as-is, since every field has a default.
     */
    private const val SCHEMA_VERSION = 2

    @Serializable
    internal data class BackupFile(
        val app: String = APP_TAG,
        val version: Int = SCHEMA_VERSION,
        /** Which build wrote it — for the reader, not for any logic here. */
        val versionName: String = "",
        val exportedAt: String = "",
        val deviceId: String = "",
        val deviceName: String = "",
        val settings: Map<String, PrefValue> = emptyMap(),
        val listening: List<StoredBucket> = emptyList(),
        val localPlaylists: List<StoredLocalPlaylist> = emptyList(),
        val offlinePlaylists: List<StoredOfflinePlaylist> = emptyList(),
        val listeningAge: ListeningAgeBackup? = null,
    )

    @Serializable
    internal data class StoredLocalPlaylist(
        val id: String,
        val title: String,
        val songs: List<StoredSong> = emptyList(),
    )

    @Serializable
    internal data class StoredOfflinePlaylist(
        val id: String,
        val title: String,
        val songs: List<StoredSong> = emptyList(),
    )

    @Serializable
    internal data class StoredSong(
        val videoId: String,
        val title: String,
        val artist: String,
        val thumbnailUrl: String? = null,
        val durationText: String? = null,
        val artistId: String? = null,
        val albumId: String? = null,
        val albumName: String? = null,
        val isVideo: Boolean = false,
        val localUri: String? = null,
        val localPath: String? = null,
        val localDateAddedSeconds: Long? = null,
        val localDateModifiedSeconds: Long? = null,
        val trackNumber: Int? = null,
    )

    private fun Song.toStored() = StoredSong(
        videoId = videoId,
        title = title,
        artist = artist,
        thumbnailUrl = thumbnailUrl,
        durationText = durationText,
        artistId = artistId,
        albumId = albumId,
        albumName = albumName,
        isVideo = isVideo,
        localUri = localUri,
        localPath = localPath,
        localDateAddedSeconds = localDateAddedSeconds,
        localDateModifiedSeconds = localDateModifiedSeconds,
        trackNumber = trackNumber,
    )

    private fun StoredSong.toSong() = Song(
        videoId = videoId,
        title = title,
        artist = artist,
        thumbnailUrl = thumbnailUrl,
        durationText = durationText,
        artistId = artistId,
        albumId = albumId,
        albumName = albumName,
        isVideo = isVideo,
        localUri = localUri,
        localPath = localPath,
        localDateAddedSeconds = localDateAddedSeconds,
        localDateModifiedSeconds = localDateModifiedSeconds,
        trackNumber = trackNumber,
    )

    private fun LocalPlaylist.toStored() = StoredLocalPlaylist(
        id = id,
        title = title,
        songs = songs.map { it.toStored() },
    )

    private fun StoredLocalPlaylist.toLocalPlaylist() = LocalPlaylist(
        id = id,
        title = title,
        songs = songs.map { it.toSong() },
    )

    private fun OfflinePlaylist.toStored() = StoredOfflinePlaylist(
        id = id,
        title = title,
        songs = songs.map { it.toStored() },
    )

    private fun StoredOfflinePlaylist.toOfflinePlaylist() = OfflinePlaylist(
        id = id,
        title = title,
        songs = songs.map { it.toSong() },
    )

    /** One preference, with the type it has to be restored as. */
    @Serializable
    data class PrefValue(
        val type: String,
        val value: String? = null,
        val values: List<String> = emptyList(),
    ) {
        fun decoded(): Any? = when (type) {
            BOOLEAN -> value?.toBooleanStrictOrNull()
            INT -> value?.toIntOrNull()
            LONG -> value?.toLongOrNull()
            FLOAT -> value?.toFloatOrNull()
            STRING -> value
            STRING_SET -> values.toSet()
            else -> null
        }

        companion object {
            /**
             * Numbers go out as strings on purpose. JSON has one number type and
             * every parser picks its own Kotlin type back off it, which is
             * exactly the ambiguity this whole class exists to remove.
             */
            fun of(value: Any?): PrefValue? = when (value) {
                is Boolean -> PrefValue(BOOLEAN, value.toString())
                is Int -> PrefValue(INT, value.toString())
                is Long -> PrefValue(LONG, value.toString())
                is Float -> PrefValue(FLOAT, value.toString())
                is String -> PrefValue(STRING, value)
                is Set<*> -> PrefValue(STRING_SET, values = value.filterIsInstance<String>())
                else -> null
            }

            private const val BOOLEAN = "bool"
            private const val INT = "int"
            private const val LONG = "long"
            private const val FLOAT = "float"
            private const val STRING = "string"
            private const val STRING_SET = "stringSet"
        }
    }
}
