package com.abhishek.ame.music.data.profile

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.Log
import com.abhishek.ame.music.data.stats.ProfileDayActivity
import com.abhishek.ame.music.data.stats.ProfileListeningSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.SecureRandom
import java.time.LocalDate
import java.util.Base64
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Local-only profile & friend persistence (`filesDir/profile/profile_state.json`),
 * native Skia downscaled image storage, and database-free friend invite link/QR
 * serialization (`ame://friend?d=...`).
 */
@Serializable
data class SelfProfile(
    val id: String = "",
    val customName: String = "",
    val handle: String = "",
    val bio: String = "",
    val customAvatarPath: String? = null,
    val customBannerPath: String? = null,
    val accentColorHex: Long = DEFAULT_ACCENT_HEX,
    val cloudUserId: String = "",
    val cloudToken: String = "",
    val cloudAvatarUrl: String? = null,
    val cloudBannerUrl: String? = null,
    val cloudBannerPosterUrl: String? = null,
    val isPublic: Boolean = true,
    val googleLinked: Boolean = false,
    val lastCloudSyncAtMs: Long = 0L,
    val lastSyncedStatsDigest: String = "",
) {
    val isCloudLinked: Boolean
        get() = cloudUserId.isNotBlank() && cloudToken.isNotBlank() && handle.isNotBlank()

    /**
     * Resolves the user's own avatar in strict priority order:
     * 1. Local custom avatar file ([customAvatarPath], if present on disk)
     * 2. Restored/synced Cloudflare avatar URL ([cloudAvatarUrl])
     * 3. Default YouTube Music avatar ([fallbackYoutubeUrl]), only when no Ame avatar is set.
     */
    fun effectiveAvatarModel(fallbackYoutubeUrl: String? = null): Any? =
        customAvatarPath?.takeIf { File(it).isFile }?.let { File(it) }
            ?: cloudAvatarUrl?.takeIf { it.isNotBlank() }
            ?: fallbackYoutubeUrl?.takeIf { it.isNotBlank() }

    val hasCustomAvatar: Boolean
        get() = customAvatarPath?.let { File(it).isFile } == true || !cloudAvatarUrl.isNullOrBlank()

    val hasCustomBanner: Boolean
        get() = customBannerPath?.let { File(it).isFile } == true || !cloudBannerUrl.isNullOrBlank()

    /**
     * Best static image path or URL to drive adaptive scrim/chrome palette extraction
     * for the user's own profile (prefers local banner/avatar, then cloud poster/banner/avatar,
     * falling back to YouTube thumbnail only when no Ame media exists).
     */
    fun effectivePaletteSource(fallbackYoutubeUrl: String? = null): String? {
        val localMedia = customBannerPath?.takeIf { File(it).isFile }
            ?: customAvatarPath?.takeIf { File(it).isFile }
        if (localMedia != null) {
            val file = File(localMedia)
            return if (file.extension.lowercase() in ProfileStore.VIDEO_EXTENSIONS) {
                ProfileStore.posterForVideo(file)?.takeIf { it.isFile }?.absolutePath
            } else {
                file.absolutePath
            }
        }
        val cloudBanner = cloudBannerPosterUrl?.takeIf { it.isNotBlank() }
            ?: cloudBannerUrl?.takeIf {
                it.isNotBlank() && it.substringBefore('?').substringAfterLast('.', "").lowercase() !in ProfileStore.VIDEO_EXTENSIONS
            }
        return cloudBanner
            ?: cloudAvatarUrl?.takeIf { it.isNotBlank() }
            ?: fallbackYoutubeUrl?.takeIf { it.isNotBlank() }
    }

    companion object {
        const val DEFAULT_ACCENT_HEX: Long = 0xFF9BE81EL
    }
}

@Serializable
data class FriendProfile(
    val id: String,
    val displayName: String,
    val handle: String,
    val bio: String = "",
    val avatarUrl: String? = null,
    val bannerUrl: String? = null,
    val bannerPosterUrl: String? = null,
    val accentColorHex: Long = SelfProfile.DEFAULT_ACCENT_HEX,
    val totalPlays: Int = 0,
    val level: Int = 1,
    val activeDays: Int = 0,
    val streakDays: Int = 0,
    val friendCount: Int = 0,
    val totalMinutes: Long = 0L,
    val weekActivityBits: Int = 0,
    val heatmapCompact: String = "",
    val topArtist: String? = null,
    val isPublic: Boolean = true,
    val relation: String = RELATION_FRIEND,
    val requestId: String? = null,
    val addedAtMs: Long = System.currentTimeMillis(),
) {
    fun weekDays(today: LocalDate = LocalDate.now()): List<ProfileDayActivity> {
        val monday = today.minusDays((today.dayOfWeek.value - 1).toLong())
        return (0..6).map { idx ->
            val date = monday.plusDays(idx.toLong())
            val active = (weekActivityBits and (1 shl idx)) != 0
            ProfileDayActivity(
                date = date,
                dayOfMonth = date.dayOfMonth,
                seconds = if (active) 900 else 0,
                isToday = date == today,
            )
        }
    }

    /** Reconstructs the Sunday-to-Saturday scrollable listening heatmap from [heatmapCompact]. */
    fun heatmapDays(today: LocalDate = LocalDate.now()): List<ProfileDayActivity> {
        if (heatmapCompact.isBlank()) return emptyList()
        val weeks = (heatmapCompact.length / 7).coerceAtLeast(1)
        val totalCells = weeks * 7
        val daysFromSunday = today.dayOfWeek.value % 7
        val thisSunday = today.minusDays(daysFromSunday.toLong())
        val startSunday = thisSunday.minusWeeks((weeks - 1).toLong())
        return (0 until totalCells).map { idx ->
            val date = startSunday.plusDays(idx.toLong())
            val tierChar = heatmapCompact.getOrNull(idx) ?: '0'
            val seconds = when (tierChar) {
                '1' -> 600 // 10 min
                '2' -> 1_800 // 30 min
                '3' -> 3_600 // 60 min
                '4' -> 6_000 // 100 min
                else -> 0
            }
            ProfileDayActivity(
                date = date,
                dayOfMonth = date.dayOfMonth,
                seconds = if (date.isAfter(today)) 0 else seconds,
                isToday = date == today,
            )
        }
    }

    companion object {
        const val RELATION_SELF = "self"
        const val RELATION_FRIEND = "friend"
        const val RELATION_OUTGOING = "outgoing"
        const val RELATION_INCOMING = "incoming"
        const val RELATION_NONE = "none"
    }
}

@Serializable
data class ProfileFriendRequest(
    val requestId: String,
    val createdAtMs: Long = 0L,
    val profile: FriendProfile,
)

@Serializable
private data class StoredProfileState(
    val self: SelfProfile = SelfProfile(),
    val friends: List<FriendProfile> = emptyList(),
    val incomingRequests: List<ProfileFriendRequest> = emptyList(),
    val outgoingRequests: List<ProfileFriendRequest> = emptyList(),
)

/** Accent swatches users can pick for their profile ring, stats & cards. */
val PROFILE_ACCENT_PALETTE: List<Long> = listOf(
    0xFF9BE81EL, // Electric Lime (reference match)
    0xFF4ADE80L, // Mint Emerald
    0xFF38BDF8L, // Sky Cyan
    0xFFA78BFAL, // Soft Violet
    0xFFFB7185L, // Rose Coral
    0xFFFBBF24L, // Warm Amber
)

object ProfileStore {

    private const val TAG = "ProfileStore"
    private const val DIR_NAME = "profile"
    private const val STATE_FILE = "profile_state.json"
    private const val AVATAR_PREFIX = "avatar_"
    private const val BANNER_PREFIX = "banner_"

    private const val AVATAR_MAX_DIM = 640
    private const val BANNER_MAX_WIDTH = 1440
    private const val BANNER_MAX_HEIGHT = 1080
    private const val MAX_GIF_BYTES = 16L * 1024L * 1024L
    private const val MAX_VIDEO_BYTES = 24L * 1024L * 1024L
    private const val MIN_GIF_FRAME_DELAY_CS = 5 // >= 50ms/frame (~20fps max) for smooth looping
    private const val DEFAULT_GIF_FRAME_DELAY_CS = 6 // 60ms (~16.6fps) when file had 0/10ms frames

    val VIDEO_EXTENSIONS: Set<String> = setOf("mp4", "webm", "mov", "m4v", "mkv")

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val lock = Any()
    private lateinit var dir: File
    private var authStore: com.abhishek.ame.music.auth.AuthStore? = null

    private val _self = MutableStateFlow(SelfProfile())
    val self: StateFlow<SelfProfile> = _self.asStateFlow()

    private val _friends = MutableStateFlow<List<FriendProfile>>(emptyList())
    val friends: StateFlow<List<FriendProfile>> = _friends.asStateFlow()

    private val _incomingRequests = MutableStateFlow<List<ProfileFriendRequest>>(emptyList())
    val incomingRequests: StateFlow<List<ProfileFriendRequest>> = _incomingRequests.asStateFlow()

    private val _outgoingRequests = MutableStateFlow<List<ProfileFriendRequest>>(emptyList())
    val outgoingRequests: StateFlow<List<ProfileFriendRequest>> = _outgoingRequests.asStateFlow()

    private val ready: Boolean get() = this::dir.isInitialized

    private fun currentStoredState(): StoredProfileState = StoredProfileState(
        self = _self.value,
        friends = _friends.value,
        incomingRequests = _incomingRequests.value,
        outgoingRequests = _outgoingRequests.value,
    )

    fun init(context: Context) {
        synchronized(lock) {
            if (ready) return
            val appCtx = context.applicationContext
            dir = File(appCtx.filesDir, DIR_NAME)
            dir.mkdirs()
            val store = runCatching { com.abhishek.ame.music.auth.AuthStore(appCtx) }.getOrNull()
            authStore = store
            val loaded = readFromDisk() ?: StoredProfileState()
            val normalizedSelf = if (loaded.self.id.isBlank()) {
                loaded.self.copy(id = generateFriendId())
            } else {
                loaded.self
            }
            // Migrate any legacy plaintext cloudToken from profile_state.json into EncryptedPrefs.
            val legacyPlainToken = normalizedSelf.cloudToken
            val encryptedToken = store?.profileCloudToken.orEmpty()
            val resolvedToken = encryptedToken.ifBlank { legacyPlainToken }
            if (legacyPlainToken.isNotBlank() && encryptedToken.isBlank()) {
                store?.profileCloudToken = legacyPlainToken
            }
            val prunedSelf = normalizedSelf.copy(
                cloudToken = resolvedToken,
                customAvatarPath = normalizedSelf.customAvatarPath?.takeIf { File(it).isFile },
                customBannerPath = normalizedSelf.customBannerPath?.takeIf { File(it).isFile },
            )
            // Normalize fast frame delays on any previously saved GIF so it loops smoothly.
            listOfNotNull(prunedSelf.customAvatarPath, prunedSelf.customBannerPath)
                .map { File(it) }
                .filter { it.extension.equals("gif", ignoreCase = true) }
                .forEach { gif -> normalizeGifFileInPlace(gif) }
            _self.value = prunedSelf
            _friends.value = loaded.friends
            _incomingRequests.value = loaded.incomingRequests
            _outgoingRequests.value = loaded.outgoingRequests
            if (prunedSelf != loaded.self || legacyPlainToken.isNotBlank()) {
                writeToDisk(currentStoredState())
            }
        }
    }

    fun updateIdentity(
        customName: String? = null,
        handle: String? = null,
        bio: String? = null,
        accentColorHex: Long? = null,
        isPublic: Boolean? = null,
    ) {
        synchronized(lock) {
            val current = _self.value
            val updated = current.copy(
                customName = customName?.trim() ?: current.customName,
                handle = handle?.trim()?.removePrefix("@")?.replace(" ", "")?.lowercase() ?: current.handle,
                bio = bio?.trim() ?: current.bio,
                accentColorHex = accentColorHex ?: current.accentColorHex,
                isPublic = isPublic ?: current.isPublic,
            )
            _self.value = updated
            authStore?.profileCloudToken = updated.cloudToken.ifBlank { null }
            if (ready) writeToDisk(currentStoredState())
        }
    }

    fun updateCloudSession(
        cloudUserId: String,
        cloudToken: String,
        handle: String,
        cloudAvatarUrl: String? = null,
        cloudBannerUrl: String? = null,
        cloudBannerPosterUrl: String? = null,
        isPublic: Boolean? = null,
        googleLinked: Boolean? = null,
        syncedAtMs: Long = System.currentTimeMillis(),
        statsDigest: String? = null,
    ) {
        synchronized(lock) {
            val current = _self.value
            val updated = current.copy(
                id = cloudUserId.ifBlank { current.id },
                cloudUserId = cloudUserId,
                cloudToken = cloudToken,
                handle = handle.ifBlank { current.handle },
                cloudAvatarUrl = cloudAvatarUrl ?: current.cloudAvatarUrl,
                cloudBannerUrl = cloudBannerUrl ?: current.cloudBannerUrl,
                cloudBannerPosterUrl = cloudBannerPosterUrl ?: current.cloudBannerPosterUrl,
                isPublic = isPublic ?: current.isPublic,
                googleLinked = googleLinked ?: current.googleLinked,
                lastCloudSyncAtMs = syncedAtMs,
                lastSyncedStatsDigest = statsDigest ?: current.lastSyncedStatsDigest,
            )
            _self.value = updated
            authStore?.profileCloudToken = updated.cloudToken.ifBlank { null }
            if (ready) writeToDisk(currentStoredState())
        }
    }

    fun setGoogleLinked(linked: Boolean) {
        synchronized(lock) {
            val updated = _self.value.copy(googleLinked = linked)
            _self.value = updated
            if (ready) writeToDisk(currentStoredState())
        }
    }

    fun updateCloudMediaUrl(isAvatar: Boolean, url: String?) {
        synchronized(lock) {
            val current = _self.value
            val updated = if (isAvatar) {
                current.copy(cloudAvatarUrl = url, lastCloudSyncAtMs = System.currentTimeMillis())
            } else {
                current.copy(
                    cloudBannerUrl = url,
                    cloudBannerPosterUrl = if (url == null) null else current.cloudBannerPosterUrl,
                    lastCloudSyncAtMs = System.currentTimeMillis(),
                )
            }
            _self.value = updated
            authStore?.profileCloudToken = updated.cloudToken.ifBlank { null }
            if (ready) writeToDisk(currentStoredState())
        }
    }

    fun updateCloudBannerPosterUrl(url: String?) {
        synchronized(lock) {
            val updated = _self.value.copy(
                cloudBannerPosterUrl = url,
                lastCloudSyncAtMs = System.currentTimeMillis(),
            )
            _self.value = updated
            authStore?.profileCloudToken = updated.cloudToken.ifBlank { null }
            if (ready) writeToDisk(currentStoredState())
        }
    }

    fun markCloudSynced(
        handle: String? = null,
        cloudAvatarUrl: String? = null,
        cloudBannerUrl: String? = null,
        isPublic: Boolean? = null,
        googleLinked: Boolean? = null,
        syncedAtMs: Long = System.currentTimeMillis(),
        statsDigest: String? = null,
    ) {
        synchronized(lock) {
            val current = _self.value
            val updated = current.copy(
                handle = handle?.takeIf { it.isNotBlank() } ?: current.handle,
                cloudAvatarUrl = cloudAvatarUrl ?: current.cloudAvatarUrl,
                cloudBannerUrl = cloudBannerUrl ?: current.cloudBannerUrl,
                isPublic = isPublic ?: current.isPublic,
                googleLinked = googleLinked ?: current.googleLinked,
                lastCloudSyncAtMs = syncedAtMs,
                lastSyncedStatsDigest = statsDigest ?: current.lastSyncedStatsDigest,
            )
            _self.value = updated
            authStore?.profileCloudToken = updated.cloudToken.ifBlank { null }
            if (ready) writeToDisk(currentStoredState())
        }
    }

    fun replaceCloudSocialState(
        friends: List<FriendProfile>,
        incoming: List<ProfileFriendRequest>,
        outgoing: List<ProfileFriendRequest>,
    ) {
        synchronized(lock) {
            _friends.value = friends
            _incomingRequests.value = incoming
            _outgoingRequests.value = outgoing
            if (ready) writeToDisk(currentStoredState())
        }
    }

    /** Encodes up to 52 weeks (364 days) of listening heatmap into a compact tier string ('0'..'4'). */
    fun encodeHeatmapCompact(days: List<ProfileDayActivity>): String {
        if (days.isEmpty()) return ""
        val capped = if (days.size > 364) days.takeLast(364) else days
        return buildString(capped.size) {
            for (day in capped) {
                val tier = when {
                    day.seconds <= 0L -> '0'
                    day.seconds < 15 * 60L -> '1'
                    day.seconds < 45 * 60L -> '2'
                    day.seconds < 90 * 60L -> '3'
                    else -> '4'
                }
                append(tier)
            }
        }
    }

    data class CompressedCloudMedia(
        val bytes: ByteArray,
        val contentType: String,
        val downgradedAnimatedToStill: Boolean = false,
    )

    /**
     * Compresses a local avatar or banner file for fast, low-bandwidth Cloudflare
     * edge delivery:
     * - Static images -> compact WebP (`256px` avatar ~20 KB, `960px` banner ~60 KB).
     * - Animated GIFs / short MP4s under the cloud ceiling -> uploaded directly with
     *   smoothed frame delays so friends see live animations with zero lag.
     * - Oversized GIFs / videos -> gracefully downscaled to a crisp static WebP frame
     *   so uploads never fail with 413 Payload Too Large.
     */
    suspend fun prepareCloudMedia(
        localFile: File,
        isAvatar: Boolean,
    ): CompressedCloudMedia? = withContext(Dispatchers.IO) {
        if (!localFile.isFile) return@withContext null
        val ext = localFile.extension.lowercase()
        val maxBytes = if (isAvatar) CLOUD_AVATAR_MAX_BYTES else CLOUD_BANNER_MAX_BYTES

        if (ext == "gif") {
            val raw = runCatching { localFile.readBytes() }.getOrNull() ?: return@withContext null
            if (raw.size in 1..maxBytes) {
                return@withContext CompressedCloudMedia(raw, "image/gif")
            }
            // Oversized GIF: extract crisp compressed first frame as WebP fallback.
            return@withContext compressBitmapToWebp(
                bitmap = BitmapFactory.decodeByteArray(raw, 0, raw.size) ?: return@withContext null,
                maxWidth = if (isAvatar) CLOUD_AVATAR_DIM else CLOUD_BANNER_WIDTH,
                maxHeight = if (isAvatar) CLOUD_AVATAR_DIM else CLOUD_BANNER_HEIGHT,
                targetBytes = if (isAvatar) 120_000 else 240_000,
            )?.copy(downgradedAnimatedToStill = true)
        }

        if (ext in VIDEO_EXTENSIONS) {
            if (localFile.length() in 1L..maxBytes.toLong() && (ext == "mp4" || ext == "webm")) {
                val raw = runCatching { localFile.readBytes() }.getOrNull() ?: return@withContext null
                val mime = if (ext == "webm") "video/webm" else "video/mp4"
                return@withContext CompressedCloudMedia(raw, mime)
            }
            val retriever = MediaMetadataRetriever()
            val frame = try {
                retriever.setDataSource(localFile.absolutePath)
                retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            } catch (_: Throwable) {
                null
            } finally {
                runCatching { retriever.release() }
            } ?: return@withContext null
            return@withContext compressBitmapToWebp(
                bitmap = frame,
                maxWidth = if (isAvatar) CLOUD_AVATAR_DIM else CLOUD_BANNER_WIDTH,
                maxHeight = if (isAvatar) CLOUD_AVATAR_DIM else CLOUD_BANNER_HEIGHT,
                targetBytes = if (isAvatar) 120_000 else 240_000,
            )?.copy(downgradedAnimatedToStill = true)
        }

        val maxW = if (isAvatar) CLOUD_AVATAR_DIM else CLOUD_BANNER_WIDTH
        val maxH = if (isAvatar) CLOUD_AVATAR_DIM else CLOUD_BANNER_HEIGHT
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(localFile.absolutePath, bounds)
        var sample = 1
        while (bounds.outWidth / sample > maxW * 2 || bounds.outHeight / sample > maxH * 2) {
            sample *= 2
        }
        val decoded = BitmapFactory.decodeFile(
            localFile.absolutePath,
            BitmapFactory.Options().apply { inSampleSize = max(1, sample) },
        ) ?: return@withContext null
        compressBitmapToWebp(
            bitmap = decoded,
            maxWidth = maxW,
            maxHeight = maxH,
            targetBytes = if (isAvatar) 90_000 else 200_000,
        )
    }

    /**
     * Extracts a tiny (~15-25 KB) Frame-0 WebP poster from an animated GIF or
     * video banner so friends see the exact banner + adaptive page colors in
     * ~40ms while the full looping animation caches in the background.
     */
    suspend fun prepareBannerPoster(localFile: File): CompressedCloudMedia? = withContext(Dispatchers.IO) {
        if (!localFile.isFile) return@withContext null
        val ext = localFile.extension.lowercase()
        val frame: Bitmap? = when {
            ext == "gif" -> runCatching { BitmapFactory.decodeFile(localFile.absolutePath) }.getOrNull()
            ext in VIDEO_EXTENSIONS -> {
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(localFile.absolutePath)
                    retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                } catch (_: Throwable) {
                    null
                } finally {
                    runCatching { retriever.release() }
                }
            }
            else -> null
        }
        if (frame == null) return@withContext null
        compressBitmapToWebp(
            bitmap = frame,
            maxWidth = 720,
            maxHeight = 480,
            targetBytes = 32_000,
        )
    }

    private fun compressBitmapToWebp(
        bitmap: Bitmap,
        maxWidth: Int,
        maxHeight: Int,
        targetBytes: Int,
    ): CompressedCloudMedia? {
        val scale = minOf(maxWidth.toFloat() / bitmap.width, maxHeight.toFloat() / bitmap.height, 1f)
        val sized = if (scale < 1f) {
            Bitmap.createScaledBitmap(
                bitmap,
                (bitmap.width * scale).roundToInt().coerceAtLeast(1),
                (bitmap.height * scale).roundToInt().coerceAtLeast(1),
                true,
            ).also { if (it !== bitmap) bitmap.recycle() }
        } else {
            bitmap
        }
        return try {
            val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Bitmap.CompressFormat.WEBP_LOSSY
            } else {
                Bitmap.CompressFormat.JPEG
            }
            val mime = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) "image/webp" else "image/jpeg"
            var quality = 80
            var resultBytes = ByteArray(0)
            while (quality >= 48) {
                val out = java.io.ByteArrayOutputStream()
                sized.compress(format, quality, out)
                resultBytes = out.toByteArray()
                if (resultBytes.size <= targetBytes) break
                quality -= 12
            }
            if (resultBytes.isEmpty()) null else CompressedCloudMedia(resultBytes, mime)
        } finally {
            sized.recycle()
        }
    }

    private const val CLOUD_AVATAR_DIM = 256
    private const val CLOUD_BANNER_WIDTH = 960
    private const val CLOUD_BANNER_HEIGHT = 480
    private const val CLOUD_AVATAR_MAX_BYTES = 5_000_000
    private const val CLOUD_BANNER_MAX_BYTES = 10_000_000

    /**
     * Saves user-picked profile avatar (photo, animated GIF, or muted looping video)
     * off the main thread. For video avatars, also extracts a small poster thumbnail
     * for top-bar/settings chrome icons.
     */
    suspend fun saveCustomAvatar(context: Context, sourceUri: Uri): String? = withContext(Dispatchers.IO) {
        init(context)
        val saved = saveProfileMedia(
            context = context,
            sourceUri = sourceUri,
            prefix = AVATAR_PREFIX,
            maxWidth = AVATAR_MAX_DIM,
            maxHeight = AVATAR_MAX_DIM,
            quality = 88,
            extractPosterForVideo = true,
        ) ?: return@withContext null
        synchronized(lock) {
            val keepPoster = posterForVideo(saved)?.absolutePath
            deleteMatching(AVATAR_PREFIX, keepPaths = setOfNotNull(saved.absolutePath, keepPoster))
            val updated = _self.value.copy(customAvatarPath = saved.absolutePath)
            _self.value = updated
            writeToDisk(currentStoredState())
        }
        saved.absolutePath
    }

    /** Returns true when [sourceUri] points to an animated GIF or video (bypassing static crop). */
    suspend fun isAnimatedMedia(context: Context, sourceUri: Uri): Boolean = withContext(Dispatchers.IO) {
        val mime = context.contentResolver.getType(sourceUri).orEmpty().lowercase()
        mime.startsWith("video/") || mime == "image/gif" || startsWithGifMagic(context, sourceUri)
    }

    /** Saves a user-cropped avatar [Bitmap] as crisp WebP/JPEG on [Dispatchers.IO]. */
    suspend fun saveCroppedAvatar(context: Context, bitmap: Bitmap): String? = withContext(Dispatchers.IO) {
        init(context)
        val saved = writeCroppedBitmap(bitmap, AVATAR_PREFIX, quality = 90) ?: return@withContext null
        synchronized(lock) {
            deleteMatching(AVATAR_PREFIX, keepPaths = setOf(saved.absolutePath))
            val updated = _self.value.copy(customAvatarPath = saved.absolutePath)
            _self.value = updated
            writeToDisk(currentStoredState())
        }
        saved.absolutePath
    }

    /** Saves a user-cropped banner [Bitmap] as crisp WebP/JPEG on [Dispatchers.IO]. */
    suspend fun saveCroppedBanner(context: Context, bitmap: Bitmap): String? = withContext(Dispatchers.IO) {
        init(context)
        val saved = writeCroppedBitmap(bitmap, BANNER_PREFIX, quality = 90) ?: return@withContext null
        synchronized(lock) {
            deleteMatching(BANNER_PREFIX, keepPaths = setOf(saved.absolutePath))
            val updated = _self.value.copy(customBannerPath = saved.absolutePath)
            _self.value = updated
            writeToDisk(currentStoredState())
        }
        saved.absolutePath
    }

    private fun writeCroppedBitmap(bitmap: Bitmap, prefix: String, quality: Int): File? = runCatching {
        if (!ready) return@runCatching null
        val useWebp = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
        val ext = if (useWebp) "webp" else "jpg"
        val dest = File(dir, "$prefix${System.currentTimeMillis()}.$ext")
        val format = if (useWebp) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.JPEG
        dest.outputStream().use { out -> bitmap.compress(format, quality, out) }
        dest.takeIf { it.isFile && it.length() > 0L }
    }.getOrNull()

    fun clearCustomAvatar() {
        synchronized(lock) {
            deleteMatching(AVATAR_PREFIX, keepPaths = emptySet())
            val updated = _self.value.copy(customAvatarPath = null, cloudAvatarUrl = null)
            _self.value = updated
            authStore?.profileCloudToken = updated.cloudToken.ifBlank { null }
            if (ready) writeToDisk(currentStoredState())
        }
    }

    /**
     * Stores user-picked background media (photo, animated GIF with smoothed frame
     * cadence, or short looping video) on [Dispatchers.IO].
     */
    suspend fun saveCustomBanner(context: Context, sourceUri: Uri): String? = withContext(Dispatchers.IO) {
        init(context)
        val saved = saveProfileMedia(
            context = context,
            sourceUri = sourceUri,
            prefix = BANNER_PREFIX,
            maxWidth = BANNER_MAX_WIDTH,
            maxHeight = BANNER_MAX_HEIGHT,
            quality = 90,
            extractPosterForVideo = true,
        ) ?: return@withContext null
        synchronized(lock) {
            val keepPoster = posterForVideo(saved)?.absolutePath
            deleteMatching(BANNER_PREFIX, keepPaths = setOfNotNull(saved.absolutePath, keepPoster))
            val updated = _self.value.copy(customBannerPath = saved.absolutePath)
            _self.value = updated
            writeToDisk(currentStoredState())
        }
        saved.absolutePath
    }

    fun clearCustomBanner() {
        synchronized(lock) {
            deleteMatching(BANNER_PREFIX, keepPaths = emptySet())
            val updated = _self.value.copy(customBannerPath = null, cloudBannerUrl = null)
            _self.value = updated
            authStore?.profileCloudToken = updated.cloudToken.ifBlank { null }
            if (ready) writeToDisk(currentStoredState())
        }
    }

    fun posterForVideo(videoFile: File): File? {
        val ext = videoFile.extension.lowercase()
        if (ext !in VIDEO_EXTENSIONS) return null
        val posterExt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) "webp" else "jpg"
        return File(videoFile.parentFile, "${videoFile.nameWithoutExtension}_poster.$posterExt")
    }

    suspend fun ensureVideoPoster(videoFile: File): File? = withContext(Dispatchers.IO) {
        val dest = posterForVideo(videoFile) ?: return@withContext null
        if (!dest.isFile) {
            writeVideoPoster(videoFile, dest)
        }
        dest.takeIf { it.isFile }
    }

    private fun saveProfileMedia(
        context: Context,
        sourceUri: Uri,
        prefix: String,
        maxWidth: Int,
        maxHeight: Int,
        quality: Int,
        extractPosterForVideo: Boolean,
    ): File? {
        val mime = context.contentResolver.getType(sourceUri).orEmpty().lowercase()
        val ts = System.currentTimeMillis()
        return when {
            mime.startsWith("video/") -> {
                val vidExt = when {
                    mime.contains("webm") -> "webm"
                    mime.contains("quicktime") -> "mov"
                    else -> "mp4"
                }
                val videoFile = File(dir, "$prefix$ts.$vidExt")
                if (!copyStreamBounded(context, sourceUri, videoFile, maxBytes = MAX_VIDEO_BYTES)) {
                    videoFile.delete()
                    return null
                }
                if (extractPosterForVideo) {
                    posterForVideo(videoFile)?.let { writeVideoPoster(videoFile, it) }
                }
                videoFile
            }
            mime.contains("gif") || startsWithGifMagic(context, sourceUri) -> {
                val gifFile = File(dir, "$prefix$ts.gif")
                if (!copyStreamBounded(context, sourceUri, gifFile, maxBytes = MAX_GIF_BYTES)) {
                    gifFile.delete()
                    return null
                }
                normalizeGifFileInPlace(gifFile)
                gifFile
            }
            else -> {
                val ext = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) "webp" else "jpg"
                val staticFile = File(dir, "$prefix$ts.$ext")
                val ok = transcodeImage(context, sourceUri, staticFile, maxWidth, maxHeight, quality)
                if (!ok) {
                    staticFile.delete()
                    return null
                }
                staticFile
            }
        }
    }

    private fun writeVideoPoster(videoFile: File, posterDest: File) {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(videoFile.absolutePath)
            val raw = retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: return
            val scale = minOf(256f / raw.width, 256f / raw.height, 1f)
            val sized = if (scale < 1f) {
                Bitmap.createScaledBitmap(
                    raw,
                    (raw.width * scale).roundToInt().coerceAtLeast(1),
                    (raw.height * scale).roundToInt().coerceAtLeast(1),
                    true,
                ).also { if (it !== raw) raw.recycle() }
            } else {
                raw
            }
            try {
                val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    Bitmap.CompressFormat.WEBP_LOSSY
                } else {
                    Bitmap.CompressFormat.JPEG
                }
                posterDest.outputStream().use { sized.compress(format, 85, it) }
            } finally {
                sized.recycle()
            }
        } catch (_: Throwable) {
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun normalizeGifFileInPlace(file: File) {
        runCatching {
            if (file.length() > MAX_GIF_BYTES) return
            val bytes = file.readBytes()
            if (clampGifFrameDelays(bytes)) {
                file.writeBytes(bytes)
            }
        }
    }

    /**
     * Raises any frantic GIF89a frame delay (< 50 ms) up to a smooth cadence
     * (>= 60 ms / ~16.6 fps) directly in the binary Graphic Control Extension blocks.
     * Returns true if any frame delay was adjusted.
     */
    internal fun clampGifFrameDelays(bytes: ByteArray): Boolean {
        if (bytes.size < 14) return false
        val sig = String(bytes, 0, 6, Charsets.US_ASCII)
        if (sig != "GIF87a" && sig != "GIF89a") return false
        var modified = false
        val packed = bytes[10].toInt() and 0xFF
        var i = 13
        if ((packed and 0x80) != 0) {
            i += 3 * (1 shl ((packed and 0x07) + 1))
        }
        while (i < bytes.size) {
            when (bytes[i].toInt() and 0xFF) {
                0x3B -> break // Trailer
                0x21 -> { // Extension
                    if (i + 1 >= bytes.size) break
                    val label = bytes[i + 1].toInt() and 0xFF
                    if (label == 0xF9 && i + 7 < bytes.size && (bytes[i + 2].toInt() and 0xFF) == 4) {
                        val delayLo = bytes[i + 4].toInt() and 0xFF
                        val delayHi = bytes[i + 5].toInt() and 0xFF
                        val delayCs = (delayHi shl 8) or delayLo
                        if (delayCs < MIN_GIF_FRAME_DELAY_CS) {
                            bytes[i + 4] = (DEFAULT_GIF_FRAME_DELAY_CS and 0xFF).toByte()
                            bytes[i + 5] = ((DEFAULT_GIF_FRAME_DELAY_CS ushr 8) and 0xFF).toByte()
                            modified = true
                        }
                    }
                    var p = i + 2
                    while (p < bytes.size) {
                        val blockSize = bytes[p].toInt() and 0xFF
                        p++
                        if (blockSize == 0) break
                        p += blockSize
                    }
                    i = p
                }
                0x2C -> { // Image descriptor
                    if (i + 9 >= bytes.size) break
                    val imgPacked = bytes[i + 9].toInt() and 0xFF
                    var p = i + 10
                    if ((imgPacked and 0x80) != 0) {
                        p += 3 * (1 shl ((imgPacked and 0x07) + 1))
                    }
                    if (p >= bytes.size) break
                    p++ // LZW minimum code size
                    while (p < bytes.size) {
                        val blockSize = bytes[p].toInt() and 0xFF
                        p++
                        if (blockSize == 0) break
                        p += blockSize
                    }
                    i = p
                }
                else -> break
            }
        }
        return modified
    }

    private fun startsWithGifMagic(context: Context, uri: Uri): Boolean = runCatching {
        context.contentResolver.openInputStream(uri)?.use { input ->
            val header = ByteArray(6)
            val read = input.read(header)
            if (read >= 6) {
                val sig = String(header, 0, 6, Charsets.US_ASCII)
                sig == "GIF87a" || sig == "GIF89a"
            } else {
                false
            }
        } ?: false
    }.getOrDefault(false)

    private fun copyStreamBounded(
        context: Context,
        sourceUri: Uri,
        dest: File,
        maxBytes: Long,
    ): Boolean = runCatching {
        context.contentResolver.openInputStream(sourceUri)?.use { input ->
            dest.outputStream().use { output ->
                val buf = ByteArray(16 * 1024)
                var total = 0L
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    total += n
                    if (total > maxBytes) return@runCatching false
                    output.write(buf, 0, n)
                }
            }
        } ?: return@runCatching false
        dest.length() > 0L
    }.getOrDefault(false)

    fun saveFriend(friend: FriendProfile): FriendProfile {
        synchronized(lock) {
            val normalized = if (friend.id.isBlank()) {
                friend.copy(id = generateFriendId())
            } else {
                friend
            }
            val next = buildList {
                add(normalized.copy(addedAtMs = System.currentTimeMillis()))
                addAll(_friends.value.filterNot { it.id == normalized.id })
            }
            _friends.value = next
            if (ready) writeToDisk(currentStoredState())
            return normalized
        }
    }

    fun removeFriend(friendId: String) {
        synchronized(lock) {
            val next = _friends.value.filterNot { it.id == friendId }
            _friends.value = next
            if (ready) writeToDisk(currentStoredState())
        }
    }

    private val viewedCache = java.util.concurrent.ConcurrentHashMap<String, FriendProfile>()
    private val viewedFetchedAtMs = java.util.concurrent.ConcurrentHashMap<String, Long>()

    fun cacheViewedProfile(profile: FriendProfile, markFresh: Boolean = false) {
        val now = System.currentTimeMillis()
        if (profile.id.isNotBlank()) {
            viewedCache[profile.id] = profile
            if (markFresh) viewedFetchedAtMs[profile.id] = now
        }
        if (profile.handle.isNotBlank()) {
            val key = profile.handle.lowercase()
            viewedCache[key] = profile
            if (markFresh) viewedFetchedAtMs[key] = now
        }
    }

    fun isViewedProfileFresh(friendId: String, maxAgeMs: Long = 20_000L): Boolean {
        val ts = viewedFetchedAtMs[friendId] ?: viewedFetchedAtMs[friendId.lowercase()] ?: return false
        return System.currentTimeMillis() - ts < maxAgeMs
    }

    fun findFriend(friendId: String): FriendProfile? =
        _friends.value.firstOrNull { it.id == friendId || it.handle.equals(friendId, ignoreCase = true) }
            ?: _incomingRequests.value.firstOrNull { it.profile.id == friendId }?.profile
            ?: _outgoingRequests.value.firstOrNull { it.profile.id == friendId }?.profile
            ?: viewedCache[friendId]
            ?: viewedCache[friendId.lowercase()]

    /**
     * Native hardware-accelerated Skia/ImageDecoder resize & compression.
     * Ensures 12MP–50MP gallery images are downsampled inside the native decoder
     * rather than allocating a full-resolution ARGB bitmap in Java heap.
     */
    private fun transcodeImage(
        context: Context,
        sourceUri: Uri,
        dest: File,
        maxWidth: Int,
        maxHeight: Int,
        quality: Int,
    ): Boolean = runCatching {
        val bitmap: Bitmap = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val src = ImageDecoder.createSource(context.contentResolver, sourceUri)
            ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val w = info.size.width.coerceAtLeast(1)
                val h = info.size.height.coerceAtLeast(1)
                val scale = minOf(maxWidth.toFloat() / w, maxHeight.toFloat() / h, 1f)
                val targetW = (w * scale).roundToInt().coerceAtLeast(1)
                val targetH = (h * scale).roundToInt().coerceAtLeast(1)
                decoder.setTargetSize(targetW, targetH)
            }
        } else {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(sourceUri)?.use {
                BitmapFactory.decodeStream(it, null, bounds)
            }
            var sample = 1
            while (bounds.outWidth / sample > maxWidth * 2 || bounds.outHeight / sample > maxHeight * 2) {
                sample *= 2
            }
            val decoded = context.contentResolver.openInputStream(sourceUri)?.use {
                BitmapFactory.decodeStream(
                    it,
                    null,
                    BitmapFactory.Options().apply { inSampleSize = max(1, sample) },
                )
            } ?: return false
            val scale = minOf(maxWidth.toFloat() / decoded.width, maxHeight.toFloat() / decoded.height, 1f)
            if (scale < 1f) {
                val scaled = Bitmap.createScaledBitmap(
                    decoded,
                    (decoded.width * scale).roundToInt().coerceAtLeast(1),
                    (decoded.height * scale).roundToInt().coerceAtLeast(1),
                    true,
                )
                if (scaled !== decoded) decoded.recycle()
                scaled
            } else {
                decoded
            }
        }

        try {
            val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Bitmap.CompressFormat.WEBP_LOSSY
            } else {
                Bitmap.CompressFormat.JPEG
            }
            dest.outputStream().use { out ->
                if (!bitmap.compress(format, quality, out)) return false
            }
            dest.length() > 0L
        } finally {
            bitmap.recycle()
        }
    }.onFailure {
        Log.w(TAG, "Failed to optimize image from $sourceUri", it)
    }.getOrDefault(false)

    private fun deleteMatching(prefix: String, keepPaths: Set<String>) {
        if (!ready) return
        dir.listFiles { file ->
            file.name.startsWith(prefix) && file.absolutePath !in keepPaths
        }?.forEach { it.delete() }
    }

    private fun readFromDisk(): StoredProfileState? {
        if (!ready) return null
        val file = File(dir, STATE_FILE)
        if (!file.exists()) return null
        return runCatching {
            json.decodeFromString(StoredProfileState.serializer(), file.readText())
        }.onFailure {
            Log.w(TAG, "Could not parse $STATE_FILE", it)
        }.getOrNull()
    }

    private fun writeToDisk(state: StoredProfileState) {
        if (!ready) return
        runCatching {
            dir.mkdirs()
            val target = File(dir, STATE_FILE)
            val tmp = File(dir, "$STATE_FILE.tmp")
            // Never persist cloudToken in plaintext JSON; AuthStore (EncryptedPrefs) owns it.
            val sanitized = if (authStore != null && state.self.cloudToken.isNotEmpty()) {
                state.copy(self = state.self.copy(cloudToken = ""))
            } else {
                state
            }
            tmp.writeText(json.encodeToString(StoredProfileState.serializer(), sanitized))
            if (!tmp.renameTo(target)) {
                if (target.delete() && tmp.renameTo(target)) Unit else tmp.delete()
            }
        }.onFailure {
            Log.w(TAG, "Failed to save $STATE_FILE", it)
        }
    }

    private fun generateFriendId(): String {
        val alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        val random = SecureRandom()
        return buildString(8) {
            repeat(8) { append(alphabet[random.nextInt(alphabet.length)]) }
        }
    }
}

/**
 * Encodes and decodes database-free friend profile cards into `ame://friend?d=...`
 * deep links and compact shareable text codes for QR scanning or copy/paste.
 */
object FriendProfileLink {

    private const val EXTRA_CONSUMED = "ame.friendCardConsumed"
    private const val CUSTOM_SCHEME = "ame"
    private const val CUSTOM_HOST = "friend"
    private const val PREFIX_TOKEN = "AMEF:"

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
    }

    private val _pending = MutableStateFlow<FriendProfile?>(null)
    val pending: StateFlow<FriendProfile?> = _pending.asStateFlow()

    @Serializable
    private data class WireFriendPayload(
        val id: String,
        val n: String,
        val h: String = "",
        val b: String = "",
        val a: String? = null,
        val c: Long = SelfProfile.DEFAULT_ACCENT_HEX,
        val p: Int = 0,
        val l: Int = 1,
        val d: Int = 0,
        val s: Int = 0,
        val w: Int = 0,
        val t: String? = null,
    )

    fun buildLink(
        self: SelfProfile,
        fallbackName: String,
        avatarUrl: String?,
        stats: ProfileListeningSnapshot,
    ): String {
        val name = self.customName.ifBlank { fallbackName }.ifBlank { "Ame Listener" }
        val handle = self.handle.ifBlank {
            name.lowercase().replace(Regex("[^a-z0-9._]"), "").ifBlank { "listener" }
        }
        val payload = WireFriendPayload(
            id = self.id.ifBlank { "AMEUSER1" },
            n = name.take(40),
            h = handle.take(24),
            b = self.bio.take(96),
            a = avatarUrl?.takeIf { it.startsWith("https://") },
            c = self.accentColorHex,
            p = stats.totalPlays,
            l = stats.level,
            d = stats.activeDays,
            s = stats.currentStreakDays,
            w = stats.weekActivityBits,
            t = stats.topArtist?.take(36),
        )
        val rawJson = json.encodeToString(WireFriendPayload.serializer(), payload)
        val encoded = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(rawJson.toByteArray(Charsets.UTF_8))
        return "$CUSTOM_SCHEME://$CUSTOM_HOST?d=${URLEncoder.encode(encoded, "UTF-8")}"
    }

    fun buildCloudProfileUrl(handle: String): String {
        val clean = handle.trim().removePrefix("@").lowercase()
        return "${ProfileCloudApi.BASE_URL}/u/@$clean"
    }

    fun parse(input: String?): FriendProfile? {
        val trimmed = input?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (trimmed.contains("/u/")) {
            val handle = trimmed.substringAfter("/u/").substringBefore('?').trim().removePrefix("@").lowercase()
            if (handle.matches(Regex("^[a-z0-9._]{3,24}$"))) {
                return FriendProfile(id = handle, displayName = "@$handle", handle = handle)
            }
        }
        if (trimmed.startsWith("$CUSTOM_SCHEME://$CUSTOM_HOST", ignoreCase = true)) {
            val uri = runCatching { URI(trimmed) }.getOrNull()
            val handleParam = uri?.let { extractQueryParam(it.rawQuery, "u") }
                ?.trim()?.removePrefix("@")?.lowercase()
            if (!handleParam.isNullOrBlank() && handleParam.matches(Regex("^[a-z0-9._]{3,24}$"))) {
                return FriendProfile(id = handleParam, displayName = "@$handleParam", handle = handleParam)
            }
        }
        val token: String = when {
            trimmed.startsWith("$CUSTOM_SCHEME://$CUSTOM_HOST", ignoreCase = true) -> {
                val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
                extractQueryParam(uri.rawQuery, "d") ?: return null
            }
            trimmed.startsWith(PREFIX_TOKEN, ignoreCase = true) -> {
                trimmed.substring(PREFIX_TOKEN.length).trim()
            }
            else -> trimmed
        }
        val bytes = runCatching {
            Base64.getUrlDecoder().decode(token)
        }.getOrNull() ?: return null
        val wire = runCatching {
            json.decodeFromString(WireFriendPayload.serializer(), bytes.toString(Charsets.UTF_8))
        }.getOrNull() ?: return null
        val safeId = wire.id.trim().take(32)
        if (!safeId.matches(Regex("^[A-Za-z0-9._-]{1,32}$")) || wire.n.isBlank()) return null
        return FriendProfile(
            id = safeId,
            displayName = wire.n.take(40),
            handle = wire.h.take(24),
            bio = wire.b.take(96),
            avatarUrl = wire.a?.takeIf { it.startsWith("https://") },
            accentColorHex = wire.c,
            totalPlays = wire.p.coerceAtLeast(0),
            level = wire.l.coerceAtLeast(1),
            activeDays = wire.d.coerceAtLeast(0),
            streakDays = wire.s.coerceAtLeast(0),
            weekActivityBits = wire.w,
            topArtist = wire.t?.take(36),
        )
    }

    fun consume(intent: Intent?): Boolean {
        if (
            intent == null ||
            intent.action != Intent.ACTION_VIEW ||
            intent.getBooleanExtra(EXTRA_CONSUMED, false)
        ) return false
        val parsed = parse(intent.dataString) ?: return false
        intent.putExtra(EXTRA_CONSUMED, true)
        // Preview the linked profile without silently mutating the user's saved friends list.
        ProfileStore.cacheViewedProfile(parsed, markFresh = false)
        _pending.value = parsed
        return true
    }

    fun handled() {
        _pending.value = null
    }

    private fun extractQueryParam(rawQuery: String?, key: String): String? {
        if (rawQuery.isNullOrBlank()) return null
        return rawQuery.split('&').firstNotNullOfOrNull { pair ->
            val idx = pair.indexOf('=')
            if (idx <= 0) return@firstNotNullOfOrNull null
            val k = runCatching { URLDecoder.decode(pair.substring(0, idx), "UTF-8") }.getOrNull()
            if (k == key) {
                runCatching { URLDecoder.decode(pair.substring(idx + 1), "UTF-8") }.getOrNull()
            } else {
                null
            }
        }
    }
}
