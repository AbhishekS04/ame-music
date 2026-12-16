package com.abhishek.ame.music.data.drive

import android.app.Application
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.abhishek.ame.music.data.stats.Backup
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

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

/**
 * No-op Google Drive backup manager for F-Droid (FOSS) builds without Google Play Services.
 */
@Suppress("UNUSED_PARAMETER")
object GoogleDriveBackupManager {
    private const val UNAVAILABLE_MESSAGE =
        "Google Drive Backup requires Google Play Services (not included in the F-Droid build)."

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

    fun isPlayServicesAvailable(context: Context): Boolean = false

    suspend fun authorize(
        context: Context,
        forceRefresh: Boolean = false,
        interactivePicker: Boolean = false,
    ): DriveAuthOutcome = DriveAuthOutcome.Error(UNAVAILABLE_MESSAGE)

    suspend fun completeSignInFromIntent(
        context: Context,
        resultCode: Int,
        data: Intent?,
    ): Result<DriveSignInSummary> = Result.failure(IllegalStateException(UNAVAILABLE_MESSAGE))

    suspend fun signOut(context: Context) = Unit

    suspend fun refreshAvailableBackups(context: Context): DriveActionResult<List<DriveDeviceBackup>> =
        DriveActionResult.Failure(UNAVAILABLE_MESSAGE)

    suspend fun syncNow(context: Context): DriveActionResult<Backup.ExportPayload> =
        DriveActionResult.Failure(UNAVAILABLE_MESSAGE)

    suspend fun restoreFromBackup(
        context: Context,
        backup: DriveDeviceBackup,
    ): DriveActionResult<Backup.Summary> = DriveActionResult.Failure(UNAVAILABLE_MESSAGE)
}

@Suppress("UNUSED_PARAMETER")
object GoogleDriveSyncManager {
    fun init(app: Application) = Unit
    fun reschedule(context: Context) = Unit
    fun cancel(context: Context) = Unit
}
