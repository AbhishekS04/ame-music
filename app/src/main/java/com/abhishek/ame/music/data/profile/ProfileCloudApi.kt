package com.abhishek.ame.music.data.profile

import android.content.Context
import android.util.Log
import com.abhishek.ame.music.data.Http
import com.abhishek.ame.music.data.stats.ProfileListeningSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

data class HandleCheckResult(
    val available: Boolean,
    val normalized: String,
    val reason: String? = null,
)

data class CloudMediaUploadResult(
    val url: String,
    val sizeBytes: Int,
    val downgradedAnimatedToStill: Boolean,
)

data class CloudSocialBundle(
    val friends: List<FriendProfile>,
    val incoming: List<ProfileFriendRequest>,
    val outgoing: List<ProfileFriendRequest>,
)

data class FriendRequestActionResult(
    val status: String,
    val requestId: String? = null,
)

sealed interface GoogleProfileAuthResult {
    data class Restored(val profile: FriendProfile) : GoogleProfileAuthResult
    data object NeedsHandle : GoogleProfileAuthResult
}

/**
 * Edge client for Ame's Cloudflare Workers + D1 social profile backend
 * (`https://ame-profiles.abhishek23main.workers.dev`).
 *
 * Designed for low latency (~25-50ms APAC/global edge), minimal DB writes
 * (passive stats sync throttled to 20 min), and immutable edge-cached media.
 */
object ProfileCloudApi {

    private const val TAG = "ProfileCloudApi"
    const val BASE_URL = "https://ame-profiles.abhishek23main.workers.dev"
    private const val PASSIVE_SYNC_INTERVAL_MS = 20L * 60_000L
    private const val STATS_CHANGE_SYNC_INTERVAL_MS = 60_000L
    private const val SEARCH_CACHE_TTL_MS = 30_000L
    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

    private val json = Json { ignoreUnknownKeys = true }
    private val syncMutex = Mutex()

    @Volatile private var cachedQuery: String? = null
    @Volatile private var cachedResults: List<FriendProfile> = emptyList()
    @Volatile private var cachedSearchAtMs: Long = 0L

    fun cachedSearchResults(query: String): List<FriendProfile>? {
        val norm = query.trim().lowercase()
        return if (cachedQuery == norm) cachedResults else null
    }

    fun hasFreshSearchCache(query: String): Boolean {
        val norm = query.trim().lowercase()
        return cachedQuery == norm && System.currentTimeMillis() - cachedSearchAtMs < SEARCH_CACHE_TTL_MS
    }

    fun updateCachedSearchProfile(updated: FriendProfile) {
        if (cachedResults.isNotEmpty()) {
            cachedResults = cachedResults.map { if (it.id == updated.id) updated else it }
        }
    }

    private fun statsDigest(stats: ProfileListeningSnapshot): String =
        "${stats.totalPlays}:${stats.level}:${stats.activeDays}:${stats.currentStreakDays}:${stats.totalMinutes}"

    private val client by lazy {
        Http.client.newBuilder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(45, TimeUnit.SECONDS)
            .build()
    }

    private fun authToken(): String? =
        ProfileStore.self.value.cloudToken.takeIf { it.isNotBlank() }

    private fun Request.Builder.withOptionalAuth(token: String? = authToken()): Request.Builder {
        if (!token.isNullOrBlank()) {
            header("Authorization", "Bearer $token")
        }
        return this
    }

    suspend fun checkHandle(handle: String): Result<HandleCheckResult> = withContext(Dispatchers.IO) {
        runCatching {
            val encoded = URLEncoder.encode(handle.trim().removePrefix("@"), "UTF-8")
            val req = Request.Builder()
                .url("$BASE_URL/v1/handles/check?handle=$encoded")
                .withOptionalAuth()
                .get()
                .build()
            val obj = executeJson(req)
            HandleCheckResult(
                available = obj.bool("available") ?: false,
                normalized = obj.str("normalized").orEmpty(),
                reason = obj.str("reason"),
            )
        }
    }

    /**
     * Signs into an existing cloud profile linked to this Google account (reclaiming
     * `@username`, avatar, banner, bio, and friends after reinstall or on a new phone).
     */
    suspend fun signInWithGoogle(
        context: Context,
        googleAccessToken: String,
    ): Result<GoogleProfileAuthResult> = syncMutex.withLock {
        withContext(Dispatchers.IO) {
            runCatching {
                ProfileStore.init(context)
                val payload = buildJsonObject {
                    put("googleAccessToken", googleAccessToken)
                }
                val req = Request.Builder()
                    .url("$BASE_URL/v1/auth/google")
                    .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                    .build()
                val obj = executeJson(req)
                val found = obj.bool("found") ?: false
                if (!found) {
                    return@runCatching GoogleProfileAuthResult.NeedsHandle
                }
                val userId = obj.str("userId") ?: error("Missing userId from server")
                val token = obj.str("token") ?: error("Missing token from server")
                val profileObj = obj["profile"]?.jsonObject ?: error("Missing profile from server")
                val parsed = parseProfile(profileObj)

                ProfileStore.updateIdentity(
                    customName = parsed.displayName,
                    handle = parsed.handle,
                    bio = parsed.bio,
                    accentColorHex = parsed.accentColorHex,
                    isPublic = parsed.isPublic,
                )
                ProfileStore.updateCloudSession(
                    cloudUserId = userId,
                    cloudToken = token,
                    handle = parsed.handle,
                    cloudAvatarUrl = parsed.avatarUrl,
                    cloudBannerUrl = parsed.bannerUrl,
                    cloudBannerPosterUrl = parsed.bannerPosterUrl,
                    isPublic = parsed.isPublic,
                    googleLinked = true,
                )
                runCatching { refreshFriendsAndRequests() }
                GoogleProfileAuthResult.Restored(parsed)
            }
        }
    }

    /**
     * Links the user's Google account to their currently signed-in cloud profile so they
     * can always reclaim their `@username` after uninstalling or switching devices.
     */
    suspend fun linkGoogleAccount(
        context: Context,
        googleAccessToken: String,
    ): Result<Unit> = syncMutex.withLock {
        withContext(Dispatchers.IO) {
            runCatching {
                ProfileStore.init(context)
                val token = authToken() ?: error("Claim a @username first.")
                val payload = buildJsonObject {
                    put("googleAccessToken", googleAccessToken)
                }
                val req = Request.Builder()
                    .url("$BASE_URL/v1/me/link-google")
                    .withOptionalAuth(token)
                    .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                    .build()
                executeJson(req)
                ProfileStore.setGoogleLinked(true)
            }
        }
    }

    suspend fun registerProfile(
        context: Context,
        handle: String,
        displayName: String,
        bio: String,
        accentColorHex: Long,
        avatarExternalUrl: String?,
        isPublic: Boolean,
        stats: ProfileListeningSnapshot,
        googleAccessToken: String? = null,
    ): Result<FriendProfile> = syncMutex.withLock {
        withContext(Dispatchers.IO) {
            runCatching {
                ProfileStore.init(context)
                val payload = buildJsonObject {
                    put("handle", handle)
                    put("displayName", displayName)
                    put("bio", bio)
                    put("accentColorHex", accentColorHex)
                    if (!avatarExternalUrl.isNullOrBlank() && avatarExternalUrl.startsWith("https://")) {
                        put("avatarExternalUrl", avatarExternalUrl)
                    }
                    if (!googleAccessToken.isNullOrBlank()) {
                        put("googleAccessToken", googleAccessToken)
                    }
                    put("isPublic", isPublic)
                    put("totalPlays", stats.totalPlays)
                    put("level", stats.level)
                    put("activeDays", stats.activeDays)
                    put("streakDays", stats.currentStreakDays)
                    put("totalMinutes", stats.totalMinutes)
                    put("weekActivityBits", stats.weekActivityBits)
                    put("heatmapCompact", ProfileStore.encodeHeatmapCompact(stats.heatmapDays))
                    stats.topArtist?.let { put("topArtist", it) }
                }
                val req = Request.Builder()
                    .url("$BASE_URL/v1/auth/register")
                    .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                    .build()
                val obj = executeJson(req)
                val userId = obj.str("userId") ?: error("Missing userId from server")
                val token = obj.str("token") ?: error("Missing token from server")
                val profileObj = obj["profile"]?.jsonObject ?: error("Missing profile from server")
                val parsed = parseProfile(profileObj)
                val linked = profileObj.bool("googleLinked") ?: !googleAccessToken.isNullOrBlank()

                ProfileStore.updateIdentity(
                    customName = parsed.displayName.ifBlank { displayName },
                    handle = parsed.handle,
                    bio = parsed.bio.ifBlank { bio },
                    accentColorHex = parsed.accentColorHex,
                    isPublic = parsed.isPublic,
                )
                ProfileStore.updateCloudSession(
                    cloudUserId = userId,
                    cloudToken = token,
                    handle = parsed.handle,
                    cloudAvatarUrl = parsed.avatarUrl,
                    cloudBannerUrl = parsed.bannerUrl,
                    cloudBannerPosterUrl = parsed.bannerPosterUrl,
                    isPublic = parsed.isPublic,
                    googleLinked = linked,
                    statsDigest = statsDigest(stats),
                )

                // Upload any existing local custom avatar/banner right away (only for brand-new profiles,
                // never clobbering a restored account's existing cloud media).
                val wasRestored = obj.bool("restored") == true
                if (!wasRestored) {
                    val self = ProfileStore.self.value
                    self.customAvatarPath?.let { File(it) }?.takeIf { it.isFile }?.let { file ->
                        uploadMediaUnlocked(file, isAvatar = true, token = token)
                    }
                    self.customBannerPath?.let { File(it) }?.takeIf { it.isFile }?.let { file ->
                        uploadMediaUnlocked(file, isAvatar = false, token = token)
                    }
                } else {
                    runCatching { refreshFriendsAndRequests() }
                }

                parsed
            }
        }
    }

    suspend fun syncSelfProfile(
        context: Context,
        displayName: String,
        handle: String? = null,
        bio: String,
        accentColorHex: Long,
        avatarExternalUrl: String?,
        isPublic: Boolean,
        stats: ProfileListeningSnapshot,
        force: Boolean = false,
    ): Result<FriendProfile?> = syncMutex.withLock {
        withContext(Dispatchers.IO) {
            runCatching {
                ProfileStore.init(context)
                val self = ProfileStore.self.value
                if (!self.isCloudLinked) return@runCatching null
                val now = System.currentTimeMillis()
                val digest = statsDigest(stats)
                val prevDigest = self.lastSyncedStatsDigest
                val hasRealStats = stats.totalPlays > 0 || stats.activeDays > 0
                val prevWasEmpty = prevDigest.isBlank() || prevDigest.startsWith("0:")
                if (!force) {
                    // Never clobber populated cloud stats with an unloaded empty snapshot.
                    if (!hasRealStats && !prevWasEmpty) return@runCatching null
                    val elapsed = now - self.lastCloudSyncAtMs
                    val needsImmediateHydration = hasRealStats && prevWasEmpty
                    val statsChangedEnough = digest != prevDigest && elapsed >= STATS_CHANGE_SYNC_INTERVAL_MS
                    if (!needsImmediateHydration && !statsChangedEnough && elapsed < PASSIVE_SYNC_INTERVAL_MS) {
                        return@runCatching null
                    }
                }
                val payload = buildJsonObject {
                    if (!handle.isNullOrBlank()) put("handle", handle)
                    put("displayName", displayName)
                    put("bio", bio)
                    put("accentColorHex", accentColorHex)
                    if (!avatarExternalUrl.isNullOrBlank() && avatarExternalUrl.startsWith("https://")) {
                        put("avatarExternalUrl", avatarExternalUrl)
                    }
                    put("isPublic", isPublic)
                    put("totalPlays", stats.totalPlays)
                    put("level", stats.level)
                    put("activeDays", stats.activeDays)
                    put("streakDays", stats.currentStreakDays)
                    put("totalMinutes", stats.totalMinutes)
                    put("weekActivityBits", stats.weekActivityBits)
                    put("heatmapCompact", ProfileStore.encodeHeatmapCompact(stats.heatmapDays))
                    stats.topArtist?.let { put("topArtist", it) }
                }
                val req = Request.Builder()
                    .url("$BASE_URL/v1/me")
                    .withOptionalAuth(self.cloudToken)
                    .put(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                    .build()
                val obj = executeJson(req)
                val profileObj = obj["profile"]?.jsonObject ?: error("Missing profile")
                val parsed = parseProfile(profileObj)
                ProfileStore.markCloudSynced(
                    handle = parsed.handle,
                    cloudAvatarUrl = parsed.avatarUrl,
                    cloudBannerUrl = parsed.bannerUrl,
                    isPublic = parsed.isPublic,
                    googleLinked = profileObj.bool("googleLinked"),
                    statsDigest = digest,
                )
                ProfileStore.cacheViewedProfile(parsed, markFresh = true)
                parsed
            }
        }
    }

    suspend fun uploadMedia(
        context: Context,
        localFile: File,
        isAvatar: Boolean,
    ): Result<CloudMediaUploadResult?> = syncMutex.withLock {
        withContext(Dispatchers.IO) {
            runCatching {
                ProfileStore.init(context)
                val token = authToken() ?: return@runCatching null
                uploadMediaUnlocked(localFile, isAvatar, token)
            }
        }
    }

    suspend fun uploadBannerPoster(
        context: Context,
        localFile: File,
    ): Result<String?> = syncMutex.withLock {
        withContext(Dispatchers.IO) {
            runCatching {
                ProfileStore.init(context)
                val token = authToken() ?: return@runCatching null
                uploadBannerPosterUnlocked(localFile, token)
            }
        }
    }

    private suspend fun uploadMediaUnlocked(
        localFile: File,
        isAvatar: Boolean,
        token: String,
    ): CloudMediaUploadResult? {
        val compressed = ProfileStore.prepareCloudMedia(localFile, isAvatar) ?: return null
        val kind = if (isAvatar) "avatar" else "banner"
        val req = Request.Builder()
            .url("$BASE_URL/v1/me/media/$kind")
            .withOptionalAuth(token)
            .put(compressed.bytes.toRequestBody(compressed.contentType.toMediaType()))
            .build()
        val obj = executeJson(req)
        val url = obj.str("url") ?: error("Missing uploaded media url")
        ProfileStore.updateCloudMediaUrl(isAvatar = isAvatar, url = url)
        if (!isAvatar && (compressed.contentType == "image/gif" || compressed.contentType.startsWith("video/"))) {
            runCatching { uploadBannerPosterUnlocked(localFile, token) }
        }
        return CloudMediaUploadResult(
            url = url,
            sizeBytes = compressed.bytes.size,
            downgradedAnimatedToStill = compressed.downgradedAnimatedToStill,
        )
    }

    private suspend fun uploadBannerPosterUnlocked(
        localFile: File,
        token: String,
    ): String? {
        val poster = ProfileStore.prepareBannerPoster(localFile) ?: return null
        val req = Request.Builder()
            .url("$BASE_URL/v1/me/media/banner_poster")
            .withOptionalAuth(token)
            .put(poster.bytes.toRequestBody(poster.contentType.toMediaType()))
            .build()
        val obj = executeJson(req)
        val url = obj.str("url") ?: return null
        ProfileStore.updateCloudBannerPosterUrl(url)
        return url
    }

    suspend fun deleteMedia(isAvatar: Boolean): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val token = authToken() ?: return@runCatching
            val kind = if (isAvatar) "avatar" else "banner"
            val req = Request.Builder()
                .url("$BASE_URL/v1/me/media/$kind")
                .withOptionalAuth(token)
                .delete()
                .build()
            executeJson(req)
            ProfileStore.updateCloudMediaUrl(isAvatar = isAvatar, url = null)
        }
    }

    suspend fun searchProfiles(query: String, limit: Int = 20): Result<List<FriendProfile>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val trimmed = query.trim()
                val encoded = URLEncoder.encode(trimmed, "UTF-8")
                val req = Request.Builder()
                    .url("$BASE_URL/v1/profiles/search?q=$encoded&limit=$limit")
                    .withOptionalAuth()
                    .get()
                    .build()
                val obj = executeJson(req)
                val arr = obj["results"]?.jsonArray ?: return@runCatching emptyList()
                val parsed = arr.map { parseProfile(it.jsonObject) }
                cachedQuery = trimmed.lowercase()
                cachedResults = parsed
                cachedSearchAtMs = System.currentTimeMillis()
                parsed.forEach { ProfileStore.cacheViewedProfile(it) }
                parsed
            }
        }

    suspend fun fetchProfile(userIdOrHandle: String): Result<FriendProfile> = withContext(Dispatchers.IO) {
        runCatching {
            val encoded = URLEncoder.encode(userIdOrHandle.trim(), "UTF-8")
            val req = Request.Builder()
                .url("$BASE_URL/v1/profiles/$encoded")
                .withOptionalAuth()
                .get()
                .build()
            val obj = executeJson(req)
            parseProfile(obj["profile"]?.jsonObject ?: error("Missing profile"))
        }
    }

    suspend fun refreshFriendsAndRequests(): Result<CloudSocialBundle> = withContext(Dispatchers.IO) {
        runCatching {
            val token = authToken() ?: return@runCatching CloudSocialBundle(emptyList(), emptyList(), emptyList())
            val req = Request.Builder()
                .url("$BASE_URL/v1/friends")
                .withOptionalAuth(token)
                .get()
                .build()
            val obj = executeJson(req)
            val friends = obj["friends"]?.jsonArray.orEmpty().map { parseProfile(it.jsonObject) }
            val incoming = obj["incoming"]?.jsonArray.orEmpty().map { elem ->
                val o = elem.jsonObject
                ProfileFriendRequest(
                    requestId = o.str("requestId").orEmpty(),
                    createdAtMs = o.long("createdAt") ?: 0L,
                    profile = parseProfile(o["profile"]!!.jsonObject),
                )
            }
            val outgoing = obj["outgoing"]?.jsonArray.orEmpty().map { elem ->
                val o = elem.jsonObject
                ProfileFriendRequest(
                    requestId = o.str("requestId").orEmpty(),
                    createdAtMs = o.long("createdAt") ?: 0L,
                    profile = parseProfile(o["profile"]!!.jsonObject),
                )
            }
            ProfileStore.replaceCloudSocialState(friends, incoming, outgoing)
            CloudSocialBundle(friends, incoming, outgoing)
        }
    }

    suspend fun sendFriendRequest(toUserId: String): Result<FriendRequestActionResult> =
        withContext(Dispatchers.IO) {
            runCatching {
                val token = authToken() ?: error("Claim a @username first to add friends.")
                val payload = buildJsonObject { put("toUserId", toUserId) }
                val req = Request.Builder()
                    .url("$BASE_URL/v1/friends/request")
                    .withOptionalAuth(token)
                    .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                    .build()
                val obj = executeJson(req)
                val result = FriendRequestActionResult(
                    status = obj.str("status") ?: FriendProfile.RELATION_OUTGOING,
                    requestId = obj.str("requestId"),
                )
                runCatching { refreshFriendsAndRequests() }
                result
            }
        }

    private val mediaFetchClient by lazy {
        okhttp3.OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .callTimeout(40, TimeUnit.SECONDS)
            .build()
    }

    private fun apiUrl(vararg segments: String): okhttp3.HttpUrl {
        val builder = BASE_URL.toHttpUrl().newBuilder()
        for (segment in segments) builder.addPathSegment(segment)
        return builder.build()
    }

    suspend fun respondToRequest(requestId: String, accept: Boolean): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val token = authToken() ?: error("Not signed in to Ame Profiles.")
                val payload = buildJsonObject { put("action", if (accept) "accept" else "decline") }
                val req = Request.Builder()
                    .url(apiUrl("v1", "friends", "requests", requestId, "respond"))
                    .withOptionalAuth(token)
                    .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                    .build()
                val obj = executeJson(req)
                val status = obj.str("status") ?: if (accept) "friend" else "declined"
                runCatching { refreshFriendsAndRequests() }
                status
            }
        }

    suspend fun cancelOutgoingRequest(requestId: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val token = authToken() ?: error("Not signed in to Ame Profiles.")
            val req = Request.Builder()
                .url(apiUrl("v1", "friends", "requests", requestId))
                .withOptionalAuth(token)
                .delete()
                .build()
            executeJson(req)
            runCatching { refreshFriendsAndRequests() }
            Unit
        }
    }

    suspend fun removeFriend(friendId: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val token = authToken() ?: error("Not signed in to Ame Profiles.")
            val req = Request.Builder()
                .url(apiUrl("v1", "friends", friendId))
                .withOptionalAuth(token)
                .delete()
                .build()
            executeJson(req)
            ProfileStore.removeFriend(friendId)
            runCatching { refreshFriendsAndRequests() }
            Unit
        }
    }

    private fun executeJson(request: Request): JsonObject {
        client.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            val parsed = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
            if (!response.isSuccessful) {
                val serverMsg = parsed?.str("message")
                    ?: parsed?.str("error")
                    ?: "Request failed (${response.code})"
                error(serverMsg)
            }
            return parsed ?: error("Empty server response")
        }
    }

    private fun parseProfile(obj: JsonObject): FriendProfile = FriendProfile(
        id = obj.str("userId").orEmpty(),
        displayName = obj.str("displayName").orEmpty().ifBlank { obj.str("handle").orEmpty() },
        handle = obj.str("handle").orEmpty(),
        bio = obj.str("bio").orEmpty(),
        avatarUrl = obj.str("avatarUrl"),
        bannerUrl = obj.str("bannerUrl"),
        bannerPosterUrl = obj.str("bannerPosterUrl"),
        accentColorHex = obj.long("accentColorHex") ?: SelfProfile.DEFAULT_ACCENT_HEX,
        totalPlays = obj.int("totalPlays") ?: 0,
        level = obj.int("level") ?: 1,
        activeDays = obj.int("activeDays") ?: 0,
        streakDays = obj.int("streakDays") ?: 0,
        friendCount = obj.int("friendCount") ?: 0,
        totalMinutes = obj.long("totalMinutes") ?: 0L,
        weekActivityBits = obj.int("weekActivityBits") ?: 0,
        heatmapCompact = obj.str("heatmapCompact").orEmpty(),
        topArtist = obj.str("topArtist"),
        isPublic = obj.bool("isPublic") ?: true,
        relation = obj.str("relation") ?: FriendProfile.RELATION_NONE,
        requestId = obj.str("requestId"),
        addedAtMs = obj.long("updatedAt") ?: System.currentTimeMillis(),
    )

    private fun JsonObject.str(key: String): String? =
        this[key]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() && it != "null" }

    private fun JsonObject.int(key: String): Int? = this[key]?.jsonPrimitive?.intOrNull
    private fun JsonObject.long(key: String): Long? = this[key]?.jsonPrimitive?.longOrNull
    private fun JsonObject.bool(key: String): Boolean? = this[key]?.jsonPrimitive?.booleanOrNull

    /**
     * Caches immutable remote animated GIF / MP4 banners & avatars to local cache
     * once so friends' animated profiles open in 0ms with zero re-downloads.
     */
    suspend fun resolveRemoteAnimatedFile(context: Context, url: String): File? = withContext(Dispatchers.IO) {
        if (!url.startsWith("https://")) return@withContext null
        val pathPart = url.substringBefore('?').substringAfterLast('/')
        val ext = pathPart.substringAfterLast('.', "").lowercase()
        if (ext != "gif" && ext !in ProfileStore.VIDEO_EXTENSIONS) return@withContext null
        val safeName = pathPart.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        if (safeName.isBlank()) return@withContext null

        val cacheDir = File(context.applicationContext.cacheDir, "profile_media").apply { mkdirs() }
        val target = File(cacheDir, safeName)
        if (target.isFile && target.length() > 0L) return@withContext target

        runCatching {
            val maxBytes = 12_000_000L
            val req = Request.Builder().url(url).get().build()
            mediaFetchClient.newCall(req).execute().use { response ->
                if (!response.isSuccessful) return@runCatching null
                val declared = response.body.contentLength()
                if (declared > maxBytes) return@runCatching null
                val tmp = File(cacheDir, "$safeName.tmp")
                var written = 0L
                response.body.byteStream().use { input ->
                    tmp.outputStream().use { output ->
                        val buf = ByteArray(32 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            written += n
                            if (written > maxBytes) {
                                tmp.delete()
                                return@runCatching null
                            }
                            output.write(buf, 0, n)
                        }
                    }
                }
                if (written <= 0L) {
                    tmp.delete()
                    return@runCatching null
                }
                if (!tmp.renameTo(target)) {
                    target.delete()
                    tmp.renameTo(target)
                }
                if (ext == "gif") {
                    val copy = target.readBytes()
                    if (ProfileStore.clampGifFrameDelays(copy)) target.writeBytes(copy)
                }
                pruneMediaCacheIfNeeded(cacheDir)
                target.takeIf { it.isFile && it.length() > 0L }
            }
        }.onFailure {
            Log.w(TAG, "Failed to cache remote animated media $url", it)
        }.getOrNull()
    }

    private fun pruneMediaCacheIfNeeded(cacheDir: File) {
        val files = cacheDir.listFiles()?.filter { it.isFile } ?: return
        val total = files.sumOf { it.length() }
        if (total <= 64L * 1024L * 1024L) return
        var remaining = total
        for (file in files.sortedBy { it.lastModified() }) {
            if (remaining <= 40L * 1024L * 1024L) break
            val sz = file.length()
            if (file.delete()) remaining -= sz
        }
    }
}
