package com.abhishek.ame.music.data.drive

import android.accounts.Account as AndroidAccount
import android.app.Activity
import android.app.Application
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.abhishek.ame.music.BuildConfig
import com.abhishek.ame.music.data.DebugLog
import com.abhishek.ame.music.data.Http
import com.abhishek.ame.music.data.profile.GoogleProfileAuthResult
import com.abhishek.ame.music.data.profile.ProfileCloudApi
import com.abhishek.ame.music.data.profile.ProfileGoogleAuth
import com.abhishek.ame.music.data.profile.ProfileStore
import com.abhishek.ame.music.data.settings.AppSettings
import com.abhishek.ame.music.data.settings.DriveAutoSyncFrequency
import com.abhishek.ame.music.data.stats.Backup
import com.abhishek.ame.music.data.stats.ListeningStats
import com.google.android.gms.auth.GoogleAuthUtil
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.auth.api.signin.GoogleSignInAccount
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Task
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLEncoder
import java.time.Instant
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class DriveAccountProfile(
    val email: String?,
    val name: String?,
    val photoUrl: String?,
)

data class DriveDeviceBackup(
    val fileId: String,
    val fileName: String,
    val deviceId: String,
    val deviceName: String,
    val modifiedTimeMs: Long,
    val sizeBytes: Long,
    val versionName: String,
    val monthsCount: Int,
    val playlistsCount: Int,
    val listeningMinutes: Long,
    val isCurrentDevice: Boolean,
)

data class DriveSignInSummary(
    val profile: DriveAccountProfile,
    val backups: List<DriveDeviceBackup>,
    val listError: String? = null,
    val restoredHandle: String? = null,
)

sealed interface DriveActionResult<out T> {
    data class Success<T>(val data: T) : DriveActionResult<T>
    data class NeedsConsent(val pendingIntent: PendingIntent) : DriveActionResult<Nothing>
    data class Failure(val message: String, val isTransient: Boolean = false) : DriveActionResult<Nothing>
}

sealed interface DriveAuthOutcome {
    data class Authorized(
        val accessToken: String,
        val profile: DriveAccountProfile?,
    ) : DriveAuthOutcome

    data class NeedsConsent(val pendingIntent: PendingIntent) : DriveAuthOutcome
    data class Error(val message: String) : DriveAuthOutcome
}

object GoogleDriveBackupManager {

    private const val TAG = "AmeDrive"
    private const val DRIVE_APPDATA_SCOPE = "https://www.googleapis.com/auth/drive.appdata"
    private const val SCOPE_OPENID = "openid"
    private const val SCOPE_EMAIL = "email"
    private const val SCOPE_PROFILE = "profile"
    private const val BACKUP_PREFIX = "ame-backup-"
    private const val DRIVE_FILES_URL = "https://www.googleapis.com/drive/v3/files"
    private const val DRIVE_UPLOAD_URL = "https://www.googleapis.com/upload/drive/v3/files"
    private const val USERINFO_URL = "https://www.googleapis.com/oauth2/v3/userinfo"
    private const val REVOKE_URL = "https://oauth2.googleapis.com/revoke"
    private const val TOKEN_CACHE_TTL_MS = 45L * 60_000L

    private val json = Json { ignoreUnknownKeys = true }
    private val syncMutex = Mutex()
    private val authMutex = Mutex()
    private val tokenLock = Any()

    @Volatile
    private var cachedToken: String? = null

    @Volatile
    private var cachedTokenEmail: String? = null

    @Volatile
    private var cachedTokenExpiresAtMs: Long = 0L

    private val _isSyncing = MutableStateFlow(false)
    val isSyncing: StateFlow<Boolean> = _isSyncing.asStateFlow()

    private val _isRestoring = MutableStateFlow(false)
    val isRestoring: StateFlow<Boolean> = _isRestoring.asStateFlow()

    private val _checkingBackups = MutableStateFlow(false)
    val checkingBackups: StateFlow<Boolean> = _checkingBackups.asStateFlow()

    private val _availableBackups = MutableStateFlow<List<DriveDeviceBackup>?>(null)
    val availableBackups: StateFlow<List<DriveDeviceBackup>?> = _availableBackups.asStateFlow()

    private val _backupsError = MutableStateFlow<String?>(null)
    val backupsError: StateFlow<String?> = _backupsError.asStateFlow()

    private fun authRequest(accountEmail: String? = AppSettings.driveAccountEmail.value): AuthorizationRequest =
        AuthorizationRequest.builder()
            .setRequestedScopes(
                listOf(
                    Scope(DRIVE_APPDATA_SCOPE),
                    Scope(SCOPE_OPENID),
                    Scope(SCOPE_EMAIL),
                    Scope(SCOPE_PROFILE),
                ),
            )
            .apply {
                // Binding the already-signed-in Gmail lets Play Services refresh tokens
                // silently on later Sync / Restore / WorkManager runs without re-prompting.
                accountEmail?.takeIf { '@' in it }?.let {
                    setAccount(AndroidAccount(it, "com.google"))
                }
            }
            .build()

    fun isPlayServicesAvailable(context: Context): Boolean =
        GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context) == ConnectionResult.SUCCESS

    private fun validCachedToken(email: String? = AppSettings.driveAccountEmail.value): String? {
        synchronized(tokenLock) {
            val token = cachedToken ?: return null
            if (System.currentTimeMillis() >= cachedTokenExpiresAtMs) {
                cachedToken = null
                return null
            }
            if (email != null && cachedTokenEmail != null && !email.equals(cachedTokenEmail, ignoreCase = true)) {
                return null
            }
            return token
        }
    }

    private fun cacheToken(token: String, email: String?) {
        synchronized(tokenLock) {
            cachedToken = token
            cachedTokenEmail = email
            cachedTokenExpiresAtMs = System.currentTimeMillis() + TOKEN_CACHE_TTL_MS
        }
    }

    private fun invalidateCachedToken() {
        synchronized(tokenLock) {
            cachedToken = null
            cachedTokenEmail = null
            cachedTokenExpiresAtMs = 0L
        }
    }

    private fun clearDeviceToken(context: Context, token: String?) {
        invalidateCachedToken()
        if (token.isNullOrBlank()) return
        runCatching { GoogleAuthUtil.clearToken(context, token) }
    }

    private fun revokeRemoteToken(token: String) {
        runCatching {
            val body = ("token=" + URLEncoder.encode(token, Charsets.UTF_8.name()))
                .toRequestBody("application/x-www-form-urlencoded".toMediaType())
            val request = Request.Builder().url(REVOKE_URL).post(body).build()
            Http.client.newBuilder()
                .callTimeout(5, TimeUnit.SECONDS)
                .build()
                .newCall(request)
                .execute()
                .close()
        }
    }

    suspend fun authorize(
        context: Context,
        forceRefresh: Boolean = false,
        interactivePicker: Boolean = false,
    ): DriveAuthOutcome = authMutex.withLock {
        withContext(Dispatchers.IO) {
            authorizeUnlocked(
                context = context,
                forceRefresh = forceRefresh,
                interactivePicker = interactivePicker,
            )
        }
    }

    private suspend fun authorizeUnlocked(
        context: Context,
        forceRefresh: Boolean,
        interactivePicker: Boolean,
    ): DriveAuthOutcome {
        if (!isPlayServicesAvailable(context)) {
            return DriveAuthOutcome.Error(
                "Google Play Services is required to sign in to Google Drive.",
            )
        }
        val savedEmail = if (interactivePicker) null else AppSettings.driveAccountEmail.value
        if (!forceRefresh && !interactivePicker) {
            validCachedToken(savedEmail)?.let { existing ->
                return DriveAuthOutcome.Authorized(
                    accessToken = existing,
                    profile = savedEmail?.let {
                        DriveAccountProfile(
                            email = it,
                            name = AppSettings.driveAccountName.value,
                            photoUrl = AppSettings.driveAccountPhotoUrl.value,
                        )
                    },
                )
            }
        }
        if (forceRefresh) {
            invalidateCachedToken()
        }
        return runCatching {
            // Try up to twice: if Play Services returns a locally cached token that was revoked
            // (e.g. after signOut), clear it from Play Services and re-authorize so GMS hits
            // Google's backend and triggers account picker / consent cleanly.
            var result: AuthorizationResult? = null
            var token: String? = null
            var userInfo: UserInfoFetchResult? = null
            for (attempt in 0..1) {
                val res = Identity.getAuthorizationClient(context)
                    .authorize(authRequest(savedEmail))
                    .awaitResult()
                if (res.hasResolution()) {
                    val pendingIntent = res.pendingIntent
                        ?: return DriveAuthOutcome.Error("Google sign-in prompt could not be opened.")
                    return DriveAuthOutcome.NeedsConsent(pendingIntent)
                }
                val candidate = res.accessToken
                    ?: return DriveAuthOutcome.Error("Google did not return a Drive access token.")
                val status = fetchUserProfileStatus(candidate)
                if (status is UserInfoFetchResult.Unauthorized) {
                    clearDeviceToken(context, candidate)
                    if (attempt == 1) {
                        return DriveAuthOutcome.Error(
                            "Google Drive authorization expired or was revoked. Please sign in again.",
                        )
                    }
                    continue
                }
                result = res
                token = candidate
                userInfo = status
                break
            }

            val activeResult = result
                ?: return DriveAuthOutcome.Error("Google did not return a Drive access token.")
            val activeToken = token
                ?: return DriveAuthOutcome.Error("Google did not return a Drive access token.")
            val googleAccount = activeResult.toGoogleSignInAccount()
            val profile = when (userInfo) {
                is UserInfoFetchResult.Success -> userInfo.profile
                else -> null
            } ?: googleAccount?.let { acc ->
                DriveAccountProfile(
                    email = acc.email,
                    name = acc.displayName,
                    photoUrl = acc.photoUrl?.toString(),
                )
            }

            val resolvedEmail = profile?.email?.takeIf { it.isNotBlank() }
                ?: savedEmail?.takeIf { it.isNotBlank() }
            val fallbackName = profile?.name?.takeIf { it.isNotBlank() }

            if (resolvedEmail == null && fallbackName == null) {
                val errMsg = (userInfo as? UserInfoFetchResult.Error)?.message
                    ?: "Could not verify your Google account. Check your connection and try again."
                return DriveAuthOutcome.Error(errMsg)
            }

            val accountToPersist = resolvedEmail ?: fallbackName!!
            cacheToken(activeToken, resolvedEmail)
            AppSettings.setDriveAccount(accountToPersist, profile?.name, profile?.photoUrl)
            syncCloudProfileBestEffort(context, resolvedEmail, activeToken)
            DriveAuthOutcome.Authorized(activeToken, profile)
        }.getOrElse { error ->
            DriveAuthOutcome.Error(friendlyAuthError(error))
        }
    }

    suspend fun completeSignInFromIntent(
        context: Context,
        resultCode: Int,
        data: Intent?,
    ): Result<DriveSignInSummary> = authMutex.withLock {
        withContext(Dispatchers.IO) {
            runCatching {
                if (resultCode != Activity.RESULT_OK || data == null) {
                    error("Google sign-in was cancelled")
                }
                val authResult: AuthorizationResult = Identity.getAuthorizationClient(context)
                    .getAuthorizationResultFromIntent(data)
                val token = authResult.accessToken ?: error("Google did not return a Drive access token")
                val googleAccount = authResult.toGoogleSignInAccount()
                val fetched = when (val status = fetchUserProfileStatus(token)) {
                    is UserInfoFetchResult.Success -> status.profile
                    is UserInfoFetchResult.Unauthorized -> {
                        clearDeviceToken(context, token)
                        error("Google authorization token was revoked or expired. Please try again.")
                    }
                    is UserInfoFetchResult.Error -> null
                }
                val profile = DriveAccountProfile(
                    email = fetched?.email ?: googleAccount?.email,
                    name = fetched?.name ?: googleAccount?.displayName,
                    photoUrl = fetched?.photoUrl ?: googleAccount?.photoUrl?.toString(),
                )
                val emailToSave = profile.email ?: AppSettings.driveAccountEmail.value ?: "Google Account"
                cacheToken(token, profile.email)
                AppSettings.setDriveAccount(emailToSave, profile.name, profile.photoUrl)
                GoogleDriveSyncManager.reschedule(context)
                val restoredHandle = syncCloudProfileBestEffort(context, profile.email, token)

                // Immediately inspect Drive using the same token so restored/fresh devices
                // see whether a backup already exists without asking for permissions again.
                _checkingBackups.value = true
                _backupsError.value = null
                val backupsResult = runCatching { queryDeviceBackups(token) }
                _checkingBackups.value = false
                val backups = backupsResult.getOrNull() ?: emptyList()
                val listErr = backupsResult.exceptionOrNull()?.message
                if (backupsResult.isSuccess) {
                    _availableBackups.value = backups
                    _backupsError.value = null
                } else {
                    _backupsError.value = listErr
                }

                if (AppSettings.driveLastSyncAtMs.value == 0L) {
                    val statusMsg = if (backups.isNotEmpty()) {
                        "${backups.size} backup(s) found in Drive"
                    } else {
                        "Connected · No backup created yet"
                    }
                    AppSettings.setDriveLastSyncStatus(0L, statusMsg)
                }

                DriveSignInSummary(
                    profile = profile.copy(email = emailToSave),
                    backups = backups,
                    listError = listErr,
                    restoredHandle = restoredHandle,
                )
            }
        }
    }

    /**
     * Adopts a Google OAuth authorization granted via Edit Profile so Settings → Google Drive
     * Backup is immediately linked to the same Gmail without asking the user to sign in twice.
     */
    suspend fun adoptUnifiedAuthorization(
        context: Context,
        accessToken: String,
        googleAccount: GoogleSignInAccount? = null,
    ): String? = authMutex.withLock {
        withContext(Dispatchers.IO) {
            runCatching {
                val fetched = when (val status = fetchUserProfileStatus(accessToken)) {
                    is UserInfoFetchResult.Success -> status.profile
                    else -> null
                }
                val profile = DriveAccountProfile(
                    email = fetched?.email ?: googleAccount?.email,
                    name = fetched?.name ?: googleAccount?.displayName,
                    photoUrl = fetched?.photoUrl ?: googleAccount?.photoUrl?.toString(),
                )
                val resolvedEmail = profile.email?.takeIf { it.isNotBlank() }
                    ?: AppSettings.driveAccountEmail.value?.takeIf { it.isNotBlank() }
                val accountToPersist = resolvedEmail ?: profile.name?.takeIf { it.isNotBlank() } ?: return@runCatching null
                cacheToken(accessToken, resolvedEmail)
                AppSettings.setDriveAccount(accountToPersist, profile.name, profile.photoUrl)
                GoogleDriveSyncManager.reschedule(context)
                // Quietly discover any existing Drive backups so Settings → Google Drive Backup is up to date.
                runCatching { queryDeviceBackups(accessToken) }.onSuccess { backups ->
                    _availableBackups.value = backups
                    _backupsError.value = null
                    if (AppSettings.driveLastSyncAtMs.value == 0L) {
                        val statusMsg = if (backups.isNotEmpty()) {
                            "${backups.size} backup(s) found in Drive"
                        } else {
                            "Connected · No backup created yet"
                        }
                        AppSettings.setDriveLastSyncStatus(0L, statusMsg)
                    }
                }
                resolvedEmail
            }.getOrNull()
        }
    }

    /**
     * Best-effort two-way link: whenever Google Drive signs in or restores on this device,
     * automatically reclaim any Cloudflare `@username` linked to that same Google account
     * (or link the user's already-claimed handle to Google for future recovery).
     *
     * Prefers a silent identity-only token (`openid email profile`) so Drive scope stays local.
     */
    suspend fun syncCloudProfileBestEffort(
        context: Context,
        accountEmail: String? = AppSettings.driveAccountEmail.value,
        fallbackAccessToken: String? = null,
        pushStatsAfterRestore: Boolean = false,
    ): String? = withContext(Dispatchers.IO) {
        runCatching {
            ProfileStore.init(context)
            val self = ProfileStore.self.value
            if (self.isCloudLinked && self.googleLinked) return@runCatching null
            val token = ProfileGoogleAuth.authorizeIdentitySilent(context, accountEmail)
                ?: fallbackAccessToken?.takeIf { it.isNotBlank() }
                ?: return@runCatching null
            if (!self.isCloudLinked) {
                val res = ProfileCloudApi.signInWithGoogle(context, token).getOrNull()
                if (res is GoogleProfileAuthResult.Restored) {
                    if (pushStatsAfterRestore) {
                        val updatedSelf = ProfileStore.self.value
                        val stats = ListeningStats.profileSnapshot()
                        ProfileCloudApi.syncSelfProfile(
                            context = context,
                            displayName = updatedSelf.customName.ifBlank { updatedSelf.handle },
                            bio = updatedSelf.bio,
                            accentColorHex = updatedSelf.accentColorHex,
                            avatarExternalUrl = updatedSelf.cloudAvatarUrl,
                            isPublic = updatedSelf.isPublic,
                            stats = stats,
                            force = true,
                        )
                    }
                    return@runCatching res.profile.handle
                }
            } else if (!self.googleLinked) {
                ProfileCloudApi.linkGoogleAccount(context, token)
            }
            null
        }.getOrNull()
    }

    suspend fun signOut(context: Context) = authMutex.withLock {
        withContext(NonCancellable + Dispatchers.IO) {
            val tokenToRevoke = validCachedToken()
            invalidateCachedToken()
            runCatching {
                val token = tokenToRevoke
                    ?: Identity.getAuthorizationClient(context).authorize(authRequest()).awaitResult().accessToken
                if (!token.isNullOrBlank()) {
                    // Clear Play Services' local token cache before remote revoke so re-login
                    // cannot receive the dead cached token offline or before revocation settles.
                    clearDeviceToken(context, token)
                    revokeRemoteToken(token)
                }
            }
            _availableBackups.value = null
            _backupsError.value = null
            _checkingBackups.value = false
            AppSettings.clearDriveAccount()
            GoogleDriveSyncManager.cancel(context)
        }
    }

    suspend fun refreshAvailableBackups(context: Context): DriveActionResult<List<DriveDeviceBackup>> =
        withContext(Dispatchers.IO) {
            _checkingBackups.value = true
            _backupsError.value = null
            try {
                when (val result = runWithDriveToken(context) { token -> queryDeviceBackups(token) }) {
                    is DriveActionResult.Success -> {
                        _availableBackups.value = result.data
                        _backupsError.value = null
                        result
                    }
                    is DriveActionResult.NeedsConsent -> {
                        _backupsError.value = "Google Drive permission needed"
                        result
                    }
                    is DriveActionResult.Failure -> {
                        _backupsError.value = result.message
                        result
                    }
                }
            } finally {
                _checkingBackups.value = false
            }
        }

    suspend fun syncNow(context: Context): DriveActionResult<Backup.ExportPayload> = syncMutex.withLock {
        withContext(Dispatchers.IO) {
            _isSyncing.value = true
            try {
                val payload = Backup.exportPayload(context).getOrElse { error ->
                    return@withContext DriveActionResult.Failure(error.message ?: "Could not prepare backup")
                }
                val action = runWithDriveToken(context) { token ->
                    val existing = findDeviceBackupFileId(token, payload.deviceId)
                    uploadDeviceBackup(token, existing, payload)
                    runCatching { queryDeviceBackups(token) }.onSuccess { list ->
                        _availableBackups.value = list
                        _backupsError.value = null
                    }
                    payload
                }
                when (action) {
                    is DriveActionResult.Success -> {
                        val summaryStatus = buildString {
                            append("Synced ${payload.months} mo listening")
                            if (payload.playlists > 0) append(" · ${payload.playlists} playlists")
                        }
                        AppSettings.setDriveLastSyncStatus(System.currentTimeMillis(), summaryStatus)
                    }
                    is DriveActionResult.NeedsConsent -> {
                        AppSettings.setDriveLastSyncStatus(
                            AppSettings.driveLastSyncAtMs.value,
                            "Google Drive permission required",
                        )
                    }
                    is DriveActionResult.Failure -> {
                        AppSettings.setDriveLastSyncStatus(
                            AppSettings.driveLastSyncAtMs.value,
                            "Sync failed: ${action.message}",
                        )
                    }
                }
                action
            } finally {
                _isSyncing.value = false
            }
        }
    }

    suspend fun restoreFromBackup(
        context: Context,
        backup: DriveDeviceBackup,
    ): DriveActionResult<Backup.Summary> = syncMutex.withLock {
        withContext(Dispatchers.IO) {
            _isRestoring.value = true
            try {
                val action = runWithDriveToken(context) { token ->
                    val request = Request.Builder()
                        .url("$DRIVE_FILES_URL/${backup.fileId}?alt=media")
                        .header("Authorization", "Bearer $token")
                        .get()
                        .build()
                    val bodyText = Http.client.newCall(request).execute().use { response ->
                        if (response.code == 401) throw UnauthorizedDriveTokenException()
                        if (!response.isSuccessful) {
                            error("Drive download failed (HTTP ${response.code})")
                        }
                        response.body?.string() ?: error("Backup file was empty")
                    }
                    Backup.importJson(bodyText, context).getOrThrow()
                }
                if (action is DriveActionResult.Success) {
                    val summary = action.data
                    val sourceDevice = summary.deviceName.ifBlank { backup.deviceName }
                    AppSettings.setDriveRestoredFromDevice(sourceDevice)
                    AppSettings.setDriveLastSyncStatus(
                        System.currentTimeMillis(),
                        "Restored from $sourceDevice",
                    )
                    GoogleDriveSyncManager.reschedule(context)
                    // Also auto-restore the user's Cloudflare @username + avatar + banner + bio if linked to this Gmail!
                    syncCloudProfileBestEffort(
                        context = context,
                        accountEmail = AppSettings.driveAccountEmail.value,
                        fallbackAccessToken = validCachedToken(),
                        pushStatsAfterRestore = true,
                    )
                }
                action
            } catch (e: Exception) {
                DebugLog.w(TAG, "Drive restore failed: ${e.message}")
                DriveActionResult.Failure(e.message ?: "Restore failed")
            } finally {
                _isRestoring.value = false
            }
        }
    }

    private suspend fun <T> runWithDriveToken(
        context: Context,
        block: suspend (token: String) -> T,
    ): DriveActionResult<T> {
        val firstAuth = authorize(context, forceRefresh = false)
        val firstToken = when (firstAuth) {
            is DriveAuthOutcome.Authorized -> firstAuth.accessToken
            is DriveAuthOutcome.NeedsConsent -> return DriveActionResult.NeedsConsent(firstAuth.pendingIntent)
            is DriveAuthOutcome.Error -> return DriveActionResult.Failure(firstAuth.message)
        }
        return try {
            DriveActionResult.Success(block(firstToken))
        } catch (_: UnauthorizedDriveTokenException) {
            clearDeviceToken(context, firstToken)
            when (val retryAuth = authorize(context, forceRefresh = true)) {
                is DriveAuthOutcome.Authorized -> {
                    runCatching { block(retryAuth.accessToken) }.fold(
                        onSuccess = { DriveActionResult.Success(it) },
                        onFailure = { DriveActionResult.Failure(it.message ?: "Google Drive request failed") },
                    )
                }
                is DriveAuthOutcome.NeedsConsent -> DriveActionResult.NeedsConsent(retryAuth.pendingIntent)
                is DriveAuthOutcome.Error -> DriveActionResult.Failure(retryAuth.message)
            }
        } catch (e: Exception) {
            DebugLog.w(TAG, "Drive operation failed: ${e.message}")
            val isNetwork = e is java.io.IOException
            DriveActionResult.Failure(e.message ?: "Google Drive request failed", isTransient = isNetwork)
        }
    }

    private class UnauthorizedDriveTokenException : Exception("Google Drive token expired (401)")

    private sealed interface UserInfoFetchResult {
        data class Success(val profile: DriveAccountProfile) : UserInfoFetchResult
        data object Unauthorized : UserInfoFetchResult
        data class Error(val message: String) : UserInfoFetchResult
    }

    private fun fetchUserProfileStatus(accessToken: String): UserInfoFetchResult = runCatching {
        val request = Request.Builder()
            .url(USERINFO_URL)
            .header("Authorization", "Bearer $accessToken")
            .get()
            .build()
        Http.client.newCall(request).execute().use { response ->
            if (response.code == 401) return@runCatching UserInfoFetchResult.Unauthorized
            if (!response.isSuccessful) {
                return@runCatching UserInfoFetchResult.Error(
                    "Could not load Google account info (HTTP ${response.code})",
                )
            }
            val raw = response.body?.string()
                ?: return@runCatching UserInfoFetchResult.Error("Empty Google profile response")
            val obj = json.parseToJsonElement(raw).jsonObject
            UserInfoFetchResult.Success(
                DriveAccountProfile(
                    email = obj["email"]?.jsonPrimitive?.contentOrNull,
                    name = obj["name"]?.jsonPrimitive?.contentOrNull,
                    photoUrl = obj["picture"]?.jsonPrimitive?.contentOrNull,
                ),
            )
        }
    }.getOrElse { error ->
        UserInfoFetchResult.Error(error.message ?: "Could not load Google account info")
    }

    private fun queryDeviceBackups(accessToken: String): List<DriveDeviceBackup> {
        val currentDeviceId = AppSettings.getOrCreateDriveDeviceId()
        val url = buildString {
            append(DRIVE_FILES_URL)
            append("?spaces=appDataFolder")
            append("&q=").append(URLEncoder.encode("trashed = false", Charsets.UTF_8.name()))
            append("&fields=").append(
                URLEncoder.encode("files(id,name,modifiedTime,size,appProperties)", Charsets.UTF_8.name()),
            )
            append("&orderBy=").append(URLEncoder.encode("modifiedTime desc", Charsets.UTF_8.name()))
            append("&pageSize=50")
        }
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $accessToken")
            .get()
            .build()

        val responseText = Http.client.newCall(request).execute().use { response ->
            if (response.code == 401) throw UnauthorizedDriveTokenException()
            if (!response.isSuccessful) {
                val detail = response.body?.string().orEmpty().take(180)
                error("Drive list failed (HTTP ${response.code})${if (detail.isNotBlank()) ": $detail" else ""}")
            }
            response.body?.string() ?: "{}"
        }
        val root = json.parseToJsonElement(responseText).jsonObject
        val files = root["files"]?.jsonArray.orEmpty()
        return files.mapNotNull { element ->
            val obj = element.jsonObject
            val id = obj["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val name = obj["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val props = obj["appProperties"] as? JsonObject
            val isBackupFile = props?.get("ameBackup")?.jsonPrimitive?.contentOrNull == "1" ||
                name.startsWith(BACKUP_PREFIX)
            if (!isBackupFile) return@mapNotNull null

            val deviceId = props?.get("deviceId")?.jsonPrimitive?.contentOrNull
                ?: name.removePrefix(BACKUP_PREFIX).removeSuffix(".json")
            val deviceName = props?.get("deviceName")?.jsonPrimitive?.contentOrNull
                ?.takeIf { it.isNotBlank() } ?: "Android Device"
            val modifiedMs = obj["modifiedTime"]?.jsonPrimitive?.contentOrNull
                ?.let { raw -> runCatching { Instant.parse(raw).toEpochMilli() }.getOrNull() }
                ?: 0L
            val sizeBytes = obj["size"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 0L

            DriveDeviceBackup(
                fileId = id,
                fileName = name,
                deviceId = deviceId,
                deviceName = deviceName,
                modifiedTimeMs = modifiedMs,
                sizeBytes = sizeBytes,
                versionName = props?.get("versionName")?.jsonPrimitive?.contentOrNull.orEmpty(),
                monthsCount = props?.get("monthsCount")?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 0,
                playlistsCount = props?.get("playlistsCount")?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 0,
                listeningMinutes = props?.get("listeningMinutes")?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 0L,
                isCurrentDevice = deviceId == currentDeviceId,
            )
        }
    }

    private fun findDeviceBackupFileId(accessToken: String, deviceId: String): String? =
        queryDeviceBackups(accessToken)
            .firstOrNull { it.deviceId == deviceId || it.fileName == "$BACKUP_PREFIX$deviceId.json" }
            ?.fileId

    private fun uploadDeviceBackup(
        accessToken: String,
        existingFileId: String?,
        payload: Backup.ExportPayload,
    ) {
        val fileName = "$BACKUP_PREFIX${payload.deviceId}.json"
        val metadata = buildJsonObject {
            put("name", fileName)
            put("mimeType", "application/json")
            if (existingFileId == null) {
                putJsonArray("parents") { add(JsonPrimitive("appDataFolder")) }
            }
            put(
                "appProperties",
                buildJsonObject {
                    put("ameBackup", "1")
                    put("deviceId", truncateUtf8(payload.deviceId, 90))
                    put("deviceName", truncateUtf8(payload.deviceName, 90))
                    put("versionName", truncateUtf8(BuildConfig.VERSION_NAME, 48))
                    put("monthsCount", payload.months.toString())
                    put("playlistsCount", payload.playlists.toString())
                    put("listeningMinutes", payload.listeningMinutes.toString())
                },
            )
        }.toString()

        val boundary = "ame_drive_${UUID.randomUUID().toString().replace("-", "")}"
        val bodyString = buildString {
            append("--").append(boundary).append("\r\n")
            append("Content-Type: application/json; charset=UTF-8\r\n\r\n")
            append(metadata).append("\r\n")
            append("--").append(boundary).append("\r\n")
            append("Content-Type: application/json; charset=UTF-8\r\n\r\n")
            append(payload.jsonText).append("\r\n")
            append("--").append(boundary).append("--\r\n")
        }

        val requestBody = bodyString.toByteArray(Charsets.UTF_8)
            .toRequestBody("multipart/related; boundary=$boundary".toMediaType())

        val targetUrl = if (existingFileId == null) {
            "$DRIVE_UPLOAD_URL?uploadType=multipart&fields=id,modifiedTime,size"
        } else {
            "$DRIVE_UPLOAD_URL/$existingFileId?uploadType=multipart&fields=id,modifiedTime,size"
        }
        val builder = Request.Builder()
            .url(targetUrl)
            .header("Authorization", "Bearer $accessToken")
        val request = if (existingFileId == null) {
            builder.post(requestBody).build()
        } else {
            builder.patch(requestBody).build()
        }

        Http.client.newCall(request).execute().use { response ->
            if (response.code == 401) throw UnauthorizedDriveTokenException()
            if (!response.isSuccessful) {
                val detail = response.body?.string().orEmpty().take(200)
                error("Drive upload failed (HTTP ${response.code})${if (detail.isNotBlank()) ": $detail" else ""}")
            }
        }
    }

    private fun truncateUtf8(value: String, maxBytes: Int): String {
        val bytes = value.toByteArray(Charsets.UTF_8)
        if (bytes.size <= maxBytes) return value
        val sb = StringBuilder()
        var used = 0
        for (ch in value) {
            val chBytes = ch.toString().toByteArray(Charsets.UTF_8).size
            if (used + chBytes > maxBytes) break
            sb.append(ch)
            used += chBytes
        }
        return sb.toString()
    }

    private fun friendlyAuthError(error: Throwable): String {
        val apiEx = error as? ApiException
        return when (apiEx?.statusCode) {
            CommonStatusCodes.CANCELED -> "Google sign-in was cancelled."
            CommonStatusCodes.DEVELOPER_ERROR ->
                "Google OAuth client is not configured for this app signature in Google Cloud Console (DEVELOPER_ERROR)."
            CommonStatusCodes.NETWORK_ERROR -> "Network error while contacting Google Play Services."
            else -> error.message ?: "Google Drive authorization failed."
        }
    }

    private suspend fun <T> Task<T>.awaitResult(): T = suspendCancellableCoroutine { cont ->
        addOnSuccessListener { result ->
            if (cont.isActive) cont.resume(result)
        }
        addOnFailureListener { exc ->
            if (cont.isActive) cont.resumeWithException(exc)
        }
        addOnCanceledListener {
            if (cont.isActive) cont.cancel()
        }
    }
}

object GoogleDriveSyncManager {

    private const val UNIQUE_WORK = "ame_drive_auto_sync"

    fun init(app: Application) {
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            var initialized = false
            combine(
                AppSettings.driveAccountEmail,
                AppSettings.driveAutoSyncFrequency,
                AppSettings.driveSyncOverMobileData,
            ) { email, freq, mobileData ->
                Triple(email != null, freq, mobileData)
            }.distinctUntilChanged().collect { (signedIn, freq, mobileData) ->
                if (!signedIn || freq == DriveAutoSyncFrequency.OFF) {
                    if (initialized) cancel(app)
                } else {
                    schedule(app, freq, mobileData, replace = initialized)
                }
                initialized = true
            }
        }
    }

    fun reschedule(context: Context) {
        val signedIn = AppSettings.driveAccountEmail.value != null
        val freq = AppSettings.driveAutoSyncFrequency.value
        val mobileData = AppSettings.driveSyncOverMobileData.value
        if (!signedIn || freq == DriveAutoSyncFrequency.OFF) {
            cancel(context)
        } else {
            schedule(context, freq, mobileData, replace = true)
        }
    }

    fun cancel(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(UNIQUE_WORK)
    }

    private fun schedule(
        context: Context,
        frequency: DriveAutoSyncFrequency,
        syncOverMobileData: Boolean,
        replace: Boolean,
    ) {
        val flexHours = when (frequency) {
            DriveAutoSyncFrequency.DAILY -> 4L
            DriveAutoSyncFrequency.WEEKLY -> 12L
            DriveAutoSyncFrequency.MONTHLY -> 24L
            DriveAutoSyncFrequency.OFF -> return
        }
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(if (syncOverMobileData) NetworkType.CONNECTED else NetworkType.UNMETERED)
            .setRequiresBatteryNotLow(true)
            .build()

        val request = PeriodicWorkRequestBuilder<GoogleDriveSyncWorker>(
            frequency.intervalDays,
            TimeUnit.DAYS,
            flexHours,
            TimeUnit.HOURS,
        ).setConstraints(constraints).build()

        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            UNIQUE_WORK,
            if (replace) ExistingPeriodicWorkPolicy.UPDATE else ExistingPeriodicWorkPolicy.KEEP,
            request,
        )
    }
}

class GoogleDriveSyncWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        if (AppSettings.driveAccountEmail.value == null ||
            AppSettings.driveAutoSyncFrequency.value == DriveAutoSyncFrequency.OFF
        ) {
            return Result.success()
        }
        return when (val result = GoogleDriveBackupManager.syncNow(applicationContext)) {
            is DriveActionResult.Success -> Result.success()
            is DriveActionResult.NeedsConsent -> Result.failure()
            is DriveActionResult.Failure -> if (result.isTransient) Result.retry() else Result.failure()
        }
    }
}
