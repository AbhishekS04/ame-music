package com.abhishek.ame.music.ui.screens

import android.app.PendingIntent
import android.text.format.Formatter
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.abhishek.ame.music.R
import com.abhishek.ame.music.data.drive.DriveActionResult
import com.abhishek.ame.music.data.drive.DriveAuthOutcome
import com.abhishek.ame.music.data.drive.DriveDeviceBackup
import com.abhishek.ame.music.data.drive.GoogleDriveBackupManager
import com.abhishek.ame.music.data.drive.GoogleDriveSyncManager
import com.abhishek.ame.music.data.settings.AppSettings
import com.abhishek.ame.music.data.settings.DriveAutoSyncFrequency
import com.abhishek.ame.music.data.stats.Backup
import com.abhishek.ame.music.ui.components.IosSwitch
import com.abhishek.ame.music.ui.components.thumbnailBorder
import com.abhishek.ame.music.ui.icons.SfIcons
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

private sealed interface PendingDriveAction {
    data object SignInAndDiscover : PendingDriveAction
    data object Sync : PendingDriveAction
    data object RefreshList : PendingDriveAction
    data class Restore(val backup: DriveDeviceBackup) : PendingDriveAction
}

@Composable
fun GoogleDriveBackupScreen(
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val accountEmail by AppSettings.driveAccountEmail.collectAsStateWithLifecycle()
    val accountName by AppSettings.driveAccountName.collectAsStateWithLifecycle()
    val accountPhoto by AppSettings.driveAccountPhotoUrl.collectAsStateWithLifecycle()
    val autoSyncFreq by AppSettings.driveAutoSyncFrequency.collectAsStateWithLifecycle()
    val syncOverMobileData by AppSettings.driveSyncOverMobileData.collectAsStateWithLifecycle()
    val lastSyncAtMs by AppSettings.driveLastSyncAtMs.collectAsStateWithLifecycle()
    val lastSyncStatus by AppSettings.driveLastSyncStatus.collectAsStateWithLifecycle()
    val restoredFrom by AppSettings.driveRestoredFromDevice.collectAsStateWithLifecycle()

    val isSyncing by GoogleDriveBackupManager.isSyncing.collectAsStateWithLifecycle()
    val isRestoring by GoogleDriveBackupManager.isRestoring.collectAsStateWithLifecycle()
    val checkingBackups by GoogleDriveBackupManager.checkingBackups.collectAsStateWithLifecycle()
    val availableBackups by GoogleDriveBackupManager.availableBackups.collectAsStateWithLifecycle()
    val backupsError by GoogleDriveBackupManager.backupsError.collectAsStateWithLifecycle()

    var signingIn by remember { mutableStateOf(false) }
    var signingOut by remember { mutableStateOf(false) }
    var actionMessage by remember { mutableStateOf<String?>(null) }
    var pendingAction by remember { mutableStateOf<PendingDriveAction>(PendingDriveAction.SignInAndDiscover) }

    var showDevicePicker by remember { mutableStateOf(false) }
    var pendingRestoreDevice by remember { mutableStateOf<DriveDeviceBackup?>(null) }
    var foundBackupPrompt by remember { mutableStateOf<DriveDeviceBackup?>(null) }

    lateinit var runSyncNow: () -> Unit
    lateinit var refreshBackupsList: () -> Unit
    lateinit var runRestore: (DriveDeviceBackup) -> Unit

    val authConsentLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult(),
    ) { activityResult ->
        val actionToResume = pendingAction
        pendingAction = PendingDriveAction.SignInAndDiscover
        scope.launch {
            signingIn = true
            try {
                val res = GoogleDriveBackupManager.completeSignInFromIntent(
                    context = context,
                    resultCode = activityResult.resultCode,
                    data = activityResult.data,
                )
                res.fold(
                    onSuccess = { summary ->
                        when (actionToResume) {
                            PendingDriveAction.Sync -> runSyncNow()
                            PendingDriveAction.RefreshList -> refreshBackupsList()
                            is PendingDriveAction.Restore -> runRestore(actionToResume.backup)
                            PendingDriveAction.SignInAndDiscover -> {
                                val label = summary.profile.email ?: summary.profile.name ?: "Google Account"
                                val handleSuffix = summary.restoredHandle?.let { " · Restored @$it" }.orEmpty()
                                val latest = summary.backups.firstOrNull()
                                if (latest != null && AppSettings.driveLastSyncAtMs.value == 0L && AppSettings.driveRestoredFromDevice.value == null) {
                                    actionMessage = "Connected as $label$handleSuffix · Backup found from ${latest.deviceName}"
                                    foundBackupPrompt = latest
                                } else if (summary.listError != null) {
                                    actionMessage = "Connected as $label$handleSuffix · Could not check backups: ${summary.listError}"
                                } else if (summary.backups.isEmpty()) {
                                    actionMessage = "Connected as $label$handleSuffix · No backup in Drive yet"
                                } else {
                                    actionMessage = "Connected as $label$handleSuffix · ${summary.backups.size} backup(s) available"
                                }
                            }
                        }
                    },
                    onFailure = { error ->
                        actionMessage = error.message ?: "Google sign-in was cancelled"
                    },
                )
            } finally {
                signingIn = false
            }
        }
    }

    fun launchConsent(action: PendingDriveAction, pendingIntent: PendingIntent) {
        pendingAction = action
        runCatching {
            authConsentLauncher.launch(IntentSenderRequest.Builder(pendingIntent).build())
        }.onFailure { err ->
            pendingAction = PendingDriveAction.SignInAndDiscover
            actionMessage = err.message ?: "Google sign-in prompt could not be opened."
        }
    }

    runSyncNow = {
        scope.launch {
            actionMessage = null
            when (val result = GoogleDriveBackupManager.syncNow(context)) {
                is DriveActionResult.Success -> {
                    val payload = result.data
                    actionMessage = "Backup synced (${payload.months} mo listening, ${payload.playlists} playlists)"
                    Toast.makeText(context, "Backup synced to Google Drive", Toast.LENGTH_SHORT).show()
                }
                is DriveActionResult.NeedsConsent -> launchConsent(PendingDriveAction.Sync, result.pendingIntent)
                is DriveActionResult.Failure -> {
                    actionMessage = result.message
                }
            }
        }
    }

    refreshBackupsList = {
        scope.launch {
            when (val result = GoogleDriveBackupManager.refreshAvailableBackups(context)) {
                is DriveActionResult.NeedsConsent -> launchConsent(PendingDriveAction.RefreshList, result.pendingIntent)
                else -> Unit
            }
        }
    }

    runRestore = { target ->
        scope.launch {
            actionMessage = null
            when (val result = GoogleDriveBackupManager.restoreFromBackup(context, target)) {
                is DriveActionResult.Success -> {
                    val summary = result.data
                    val msg = "Restored ${summary.months} mo listening, ${summary.playlists} playlists, ${summary.settings} settings"
                    actionMessage = msg
                    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                }
                is DriveActionResult.NeedsConsent -> launchConsent(PendingDriveAction.Restore(target), result.pendingIntent)
                is DriveActionResult.Failure -> {
                    val msg = result.message
                    actionMessage = msg
                    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    fun startSignIn() {
        if (signingIn || signingOut) return
        scope.launch {
            signingIn = true
            actionMessage = null
            pendingAction = PendingDriveAction.SignInAndDiscover
            try {
                when (val outcome = GoogleDriveBackupManager.authorize(context, interactivePicker = true)) {
                    is DriveAuthOutcome.Authorized -> {
                        val label = outcome.profile?.email
                            ?: outcome.profile?.name
                            ?: AppSettings.driveAccountEmail.value
                            ?: "Google Account"
                        actionMessage = "Connected as $label"
                        GoogleDriveSyncManager.reschedule(context)
                        when (val listRes = GoogleDriveBackupManager.refreshAvailableBackups(context)) {
                            is DriveActionResult.Success -> {
                                val latest = listRes.data.firstOrNull()
                                if (latest != null && lastSyncAtMs == 0L && restoredFrom == null) {
                                    foundBackupPrompt = latest
                                }
                            }
                            is DriveActionResult.NeedsConsent -> {
                                launchConsent(PendingDriveAction.RefreshList, listRes.pendingIntent)
                            }
                            is DriveActionResult.Failure -> {
                                actionMessage = listRes.message
                            }
                        }
                    }
                    is DriveAuthOutcome.NeedsConsent -> {
                        launchConsent(PendingDriveAction.SignInAndDiscover, outcome.pendingIntent)
                    }
                    is DriveAuthOutcome.Error -> {
                        actionMessage = outcome.message
                    }
                }
            } finally {
                signingIn = false
            }
        }
    }

    val signedIn = !accountEmail.isNullOrBlank()

    LaunchedEffect(signedIn) {
        if (signedIn && availableBackups == null && !checkingBackups) {
            refreshBackupsList()
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(contentPadding),
    ) {
        SettingsPageTitle("Google Drive Backup")

        SettingsGroup(
            topSpacing = 0.dp,
            footer = actionMessage ?: if (signedIn) {
                "Device: ${Backup.currentDeviceName()}" +
                    (restoredFrom?.let { " · Restored from $it" } ?: "")
            } else {
                "Log in once with your Google account to grant Drive access and back up listening time, playlists created in Ame, offline playlists, and preferences."
            },
        ) {
            if (!signedIn) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = ROW_INSET, vertical = 18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = SfIcons.Cloud,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = "Back up your Ame data",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onBackground,
                            )
                            Text(
                                text = "Syncs across devices via your Google Drive app folder",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Button(
                        onClick = ::startSignIn,
                        enabled = !signingIn,
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        if (signingIn) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary,
                            )
                            Spacer(Modifier.width(10.dp))
                        }
                        Text(if (signingIn) "Connecting..." else "Log in with Google")
                    }
                }
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = ROW_INSET, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (!accountPhoto.isNullOrBlank()) {
                        AsyncImage(
                            model = accountPhoto,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .size(46.dp)
                                .clip(CircleShape)
                                .thumbnailBorder(CircleShape),
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .size(46.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.surface)
                                .thumbnailBorder(CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = SfIcons.Person,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                    }
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = accountName?.takeIf { it.isNotBlank() } ?: accountEmail.orEmpty(),
                            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onBackground,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (!accountName.isNullOrBlank() && !accountEmail.isNullOrBlank()) {
                            Text(
                                text = accountEmail.orEmpty(),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        val syncLine = if (lastSyncAtMs > 0L) {
                            val time = formatTimestamp(lastSyncAtMs)
                            if (lastSyncStatus.isNullOrBlank()) "Last synced: $time" else "$lastSyncStatus · $time"
                        } else {
                            lastSyncStatus ?: "Not backed up from this device yet"
                        }
                        Text(
                            text = syncLine,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                        )
                    }
                }
                FullWidthDivider()
                SettingsRow(
                    icon = SfIcons.CloudDone,
                    title = if (isSyncing) "Syncing to Google Drive..." else "Sync Now",
                    subtitle = "Upload listening time, in-app playlists & settings now",
                    enabled = !isSyncing && !isRestoring && !signingOut,
                    trailing = if (isSyncing) {
                        {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    } else null,
                    onClick = { runSyncNow() },
                )
                FullWidthDivider()
                DestructiveRow(
                    label = if (signingOut) "Signing out..." else stringResource(R.string.sign_out),
                    enabled = !isSyncing && !isRestoring && !signingOut,
                    onClick = {
                        scope.launch {
                            signingOut = true
                            try {
                                GoogleDriveBackupManager.signOut(context)
                                actionMessage = "Signed out of Google Drive"
                            } finally {
                                signingOut = false
                            }
                        }
                    },
                )
            }
        }

        if (signedIn) {
            SettingsGroup(
                header = "Auto Sync",
                footer = "Scheduled backups upload only local app data (listening history & time, playlists created inside Ame, offline playlists, and settings). YouTube Music cloud playlists already sync from your account.",
            ) {
                SettingsRow(
                    icon = SfIcons.Clock,
                    title = "Auto Sync Frequency",
                    subtitle = when (autoSyncFreq) {
                        DriveAutoSyncFrequency.OFF -> "Manual sync only"
                        DriveAutoSyncFrequency.DAILY -> "Automatically back up once a day"
                        DriveAutoSyncFrequency.WEEKLY -> "Automatically back up once a week"
                        DriveAutoSyncFrequency.MONTHLY -> "Automatically back up once a month"
                    },
                )
                SegmentedControl(
                    options = DriveAutoSyncFrequency.entries.map { it.label },
                    selectedIndex = DriveAutoSyncFrequency.entries.indexOf(autoSyncFreq),
                    onSelect = { idx ->
                        val next = DriveAutoSyncFrequency.entries[idx]
                        AppSettings.setDriveAutoSyncFrequency(next)
                        GoogleDriveSyncManager.reschedule(context)
                    },
                    modifier = Modifier.padding(start = ROW_INSET, end = ROW_INSET, bottom = 14.dp),
                )
                RowDivider()
                SettingsRow(
                    icon = SfIcons.SignalCellularAlt,
                    title = "Sync over mobile data",
                    subtitle = if (syncOverMobileData) {
                        "Auto-sync may run on Wi-Fi or cellular data"
                    } else {
                        "Auto-sync runs on Wi-Fi / unmetered connections only"
                    },
                    trailing = {
                        IosSwitch(
                            checked = syncOverMobileData,
                            onCheckedChange = { enabled ->
                                AppSettings.setDriveSyncOverMobileData(enabled)
                                GoogleDriveSyncManager.reschedule(context)
                            },
                        )
                    },
                    onClick = {
                        val next = !syncOverMobileData
                        AppSettings.setDriveSyncOverMobileData(next)
                        GoogleDriveSyncManager.reschedule(context)
                    },
                )
            }

            val backups = availableBackups
            val latestBackup = backups?.firstOrNull()
            SettingsGroup(
                header = "Restore",
                footer = when {
                    checkingBackups -> "Checking Google Drive for existing device backups..."
                    backupsError != null -> backupsError
                    backups.isNullOrEmpty() -> "No backup created in Google Drive yet. Tap Sync Now or Back Up Now to create your first backup."
                    else -> "${backups.size} backup(s) available in Google Drive · Latest from ${latestBackup?.deviceName}"
                },
            ) {
                if (latestBackup != null) {
                    SettingsRow(
                        icon = SfIcons.FileDownload,
                        title = if (isRestoring) "Restoring backup..." else "Restore Latest Backup",
                        subtitle = buildString {
                            append(latestBackup.deviceName)
                            if (latestBackup.modifiedTimeMs > 0L) {
                                append(" · ").append(formatTimestamp(latestBackup.modifiedTimeMs))
                            }
                            if (latestBackup.listeningMinutes > 0L) {
                                append(" · ").append(latestBackup.listeningMinutes).append(" min")
                            }
                        },
                        enabled = !isRestoring && !isSyncing,
                        trailing = if (isRestoring) {
                            {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        } else null,
                        onClick = { pendingRestoreDevice = latestBackup },
                    )
                    RowDivider()
                }
                SettingsRow(
                    icon = Icons.Rounded.PhoneAndroid,
                    title = "Restore as another device",
                    subtitle = when {
                        checkingBackups -> "Checking Google Drive..."
                        backupsError != null -> "Tap to retry loading Drive backups"
                        backups.isNullOrEmpty() -> "No backup created in Drive yet · Tap to check or back up"
                        else -> "${backups.size} backup(s) found · Pick a device in your Drive"
                    },
                    enabled = !isRestoring && !isSyncing,
                    trailing = if (checkingBackups) {
                        {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    } else null,
                    onClick = {
                        showDevicePicker = true
                        refreshBackupsList()
                    },
                )
            }
        }

        Spacer(Modifier.height(32.dp))
    }

    foundBackupPrompt?.let { latest ->
        AlertDialog(
            onDismissRequest = { foundBackupPrompt = null },
            title = { Text("Backup found in Google Drive") },
            text = {
                val stats = buildList {
                    if (latest.listeningMinutes > 0L) add("${latest.listeningMinutes} min listened")
                    if (latest.monthsCount > 0) add("${latest.monthsCount} mo")
                    if (latest.playlistsCount > 0) add("${latest.playlistsCount} playlists")
                }.joinToString(" · ")
                Text(
                    buildString {
                        append("A backup from ${latest.deviceName}")
                        if (latest.modifiedTimeMs > 0L) {
                            append(" (${formatTimestamp(latest.modifiedTimeMs)})")
                        }
                        append(" is available in your Google Drive")
                        if (stats.isNotEmpty()) append(": $stats")
                        append(". Restore it onto this device now?")
                    },
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        foundBackupPrompt = null
                        runRestore(latest)
                    },
                ) {
                    Text("Restore")
                }
            },
            dismissButton = {
                Row {
                    if ((availableBackups?.size ?: 0) > 1) {
                        TextButton(
                            onClick = {
                                foundBackupPrompt = null
                                showDevicePicker = true
                            },
                        ) {
                            Text("Pick Device")
                        }
                    }
                    TextButton(onClick = { foundBackupPrompt = null }) {
                        Text("Not Now")
                    }
                }
            },
        )
    }

    if (showDevicePicker) {
        val currentBackups = availableBackups.orEmpty()
        AlertDialog(
            onDismissRequest = { if (!isRestoring) showDevicePicker = false },
            title = { Text("Restore as another device") },
            text = {
                when {
                    checkingBackups && currentBackups.isEmpty() -> {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 20.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(12.dp))
                            Text("Checking Google Drive backups...")
                        }
                    }
                    backupsError != null -> {
                        Text(
                            text = backupsError.orEmpty(),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    currentBackups.isEmpty() -> {
                        Text(
                            text = "No backup created in Google Drive yet. Tap Back Up Now to store your listening time, in-app playlists, and settings to Drive.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    else -> {
                        LazyColumn(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            items(currentBackups, key = { it.fileId }) { backup ->
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(MaterialTheme.colorScheme.surfaceVariant)
                                        .clickable {
                                            pendingRestoreDevice = backup
                                            showDevicePicker = false
                                        }
                                        .padding(12.dp),
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = backup.deviceName,
                                            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                                            color = MaterialTheme.colorScheme.onBackground,
                                            modifier = Modifier.weight(1f),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        if (backup.isCurrentDevice) {
                                            Spacer(Modifier.width(8.dp))
                                            Badge("This device")
                                        }
                                    }
                                    Spacer(Modifier.height(2.dp))
                                    val timeText = if (backup.modifiedTimeMs > 0L) formatTimestamp(backup.modifiedTimeMs) else "Unknown date"
                                    val sizeText = if (backup.sizeBytes > 0L) Formatter.formatShortFileSize(context, backup.sizeBytes) else ""
                                    Text(
                                        text = buildString {
                                            append(timeText)
                                            if (sizeText.isNotEmpty()) append(" · ").append(sizeText)
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    val statsLine = buildList {
                                        if (backup.listeningMinutes > 0L) add("${backup.listeningMinutes} min listened")
                                        if (backup.monthsCount > 0) add("${backup.monthsCount} mo")
                                        if (backup.playlistsCount > 0) add("${backup.playlistsCount} playlists")
                                    }.joinToString(" · ")
                                    if (statsLine.isNotEmpty()) {
                                        Text(
                                            text = statsLine,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                when {
                    backupsError != null -> {
                        TextButton(onClick = { refreshBackupsList() }) { Text(stringResource(R.string.retry)) }
                    }
                    !checkingBackups && currentBackups.isEmpty() -> {
                        TextButton(
                            onClick = {
                                showDevicePicker = false
                                runSyncNow()
                            },
                        ) {
                            Text("Back Up Now")
                        }
                    }
                    else -> {
                        TextButton(onClick = { refreshBackupsList() }) { Text("Refresh") }
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { showDevicePicker = false }) { Text(stringResource(R.string.close)) }
            },
        )
    }

    pendingRestoreDevice?.let { target ->
        AlertDialog(
            onDismissRequest = { if (!isRestoring) pendingRestoreDevice = null },
            title = { Text("Restore from ${target.deviceName}?") },
            text = {
                Text(
                    "This replaces your current listening history, playlists created in Ame, and app preferences with the backup from ${target.deviceName}.",
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !isRestoring,
                    onClick = {
                        pendingRestoreDevice = null
                        runRestore(target)
                    },
                ) {
                    Text("Restore")
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !isRestoring,
                    onClick = { pendingRestoreDevice = null },
                ) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
}

private fun formatTimestamp(epochMs: Long): String = runCatching {
    DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
        .withLocale(Locale.getDefault())
        .withZone(ZoneId.systemDefault())
        .format(Instant.ofEpochMilli(epochMs))
}.getOrDefault("")
