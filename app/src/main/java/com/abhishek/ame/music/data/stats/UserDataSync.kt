package com.abhishek.ame.music.data.stats

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import androidx.core.content.ContextCompat
import com.abhishek.ame.music.data.TrackLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Keeps user data (settings, listening history, search history, local playlists)
 * in a shared folder on the device filesystem (`Documents/Ame/ame-user-data.json`
 * or a user-chosen SAF folder) so switching between `stable`, `beta`, and `dev`
 * builds preserves user data without copying songs or caches.
 */
object UserDataSync {
    private const val TAG = "UserDataSync"
    private const val PREFS_NAME = "ame_user_data_sync"
    private const val KEY_AUTO_SYNC_ENABLED = "auto_sync_enabled"
    private const val KEY_LAST_SYNC_AT = "last_sync_at"
    private const val KEY_SAF_TREE_URI = "saf_tree_uri"

    const val FOLDER_NAME = "Ame"
    const val FILE_NAME = "ame-user-data.json"
    private const val TEMP_FILE_NAME = "ame-user-data.json.tmp"
    private const val EXPORT_DEBOUNCE_MS = 2_500L

    data class SyncStatus(
        val enabled: Boolean = true,
        val hasAccess: Boolean = false,
        val usingDirectFolder: Boolean = false,
        val folderLabel: String = "Documents/$FOLDER_NAME",
        val lastSyncedAt: Long = 0L,
        val lastRestoredFrom: String? = null,
        val error: String? = null,
    )

    private lateinit var appContext: Context
    private lateinit var prefs: SharedPreferences

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val syncMutex = Mutex()
    private val isApplyingRemote = AtomicBoolean(false)

    @Volatile
    private var dirty = false
    private var debounceJob: Job? = null

    private val _status = MutableStateFlow(SyncStatus())
    val status: StateFlow<SyncStatus> = _status.asStateFlow()

    fun init(context: Context) {
        if (this::prefs.isInitialized) return
        appContext = context.applicationContext
        prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        refreshStatus()
        if (isEnabled() && hasAccess(appContext)) {
            ioScope.launch {
                syncMutex.withLock {
                    syncLocked(allowExport = true)
                }
            }
        }
    }

    fun isEnabled(): Boolean =
        if (this::prefs.isInitialized) prefs.getBoolean(KEY_AUTO_SYNC_ENABLED, true) else true

    fun setEnabled(enabled: Boolean) {
        if (!this::prefs.isInitialized) return
        prefs.edit().putBoolean(KEY_AUTO_SYNC_ENABLED, enabled).apply()
        refreshStatus()
        if (enabled && hasAccess(appContext)) {
            ioScope.launch {
                syncMutex.withLock {
                    syncLocked(allowExport = true)
                }
            }
        }
    }

    fun hasDirectFolderAccess(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.WRITE_EXTERNAL_STORAGE,
            ) == PackageManager.PERMISSION_GRANTED
        }

    fun hasSafFolderAccess(context: Context): Boolean {
        val uri = getSafTreeUri() ?: return false
        return context.contentResolver.persistedUriPermissions.any {
            it.uri == uri && it.isReadPermission && it.isWritePermission
        }
    }

    fun hasAccess(context: Context): Boolean =
        hasDirectFolderAccess(context) || hasSafFolderAccess(context)

    fun setSafFolder(context: Context, treeUri: Uri) {
        if (!this::prefs.isInitialized) init(context)
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        runCatching { context.contentResolver.takePersistableUriPermission(treeUri, flags) }
        prefs.edit()
            .putString(KEY_SAF_TREE_URI, treeUri.toString())
            .putBoolean(KEY_AUTO_SYNC_ENABLED, true)
            .apply()
        refreshStatus()
        ioScope.launch {
            syncMutex.withLock {
                syncLocked(allowExport = true)
            }
        }
    }

    fun onAccessGranted(context: Context) {
        if (!this::prefs.isInitialized) init(context)
        prefs.edit().putBoolean(KEY_AUTO_SYNC_ENABLED, true).apply()
        refreshStatus()
        if (hasAccess(appContext)) {
            ioScope.launch {
                syncMutex.withLock {
                    syncLocked(allowExport = true)
                }
            }
        }
    }

    fun scheduleExport() {
        if (!this::prefs.isInitialized) return
        if (isApplyingRemote.get()) return
        if (!isEnabled() || !hasAccess(appContext)) return
        dirty = true
        debounceJob?.cancel()
        debounceJob = ioScope.launch {
            delay(EXPORT_DEBOUNCE_MS)
            flushIfDirty()
        }
    }

    fun flushIfDirty() {
        if (!this::prefs.isInitialized || !dirty) return
        if (!isEnabled() || !hasAccess(appContext)) return
        debounceJob?.cancel()
        ioScope.launch {
            syncMutex.withLock {
                if (!dirty) return@withLock
                exportLocked()
            }
        }
    }

    suspend fun syncNow(): Result<String> {
        if (!this::prefs.isInitialized) return Result.failure(IllegalStateException("Not initialized"))
        if (!hasAccess(appContext)) return Result.failure(IllegalStateException("Folder access not granted"))
        return syncMutex.withLock {
            runCatching {
                syncLocked(allowExport = true)
            }.onFailure {
                if (it is CancellationException) throw it
            }
        }
    }

    private suspend fun syncLocked(allowExport: Boolean): String {
        val localLastSync = prefs.getLong(KEY_LAST_SYNC_AT, 0L)
        val remoteText = readRemoteText()
        if (remoteText != null) {
            val remote = runCatching { Backup.decodeBackup(remoteText) }.getOrNull()
            if (remote != null && shouldRestore(remote, localLastSync, appContext.packageName)) {
                isApplyingRemote.set(true)
                try {
                    Backup.applyBackupFile(remote)
                } finally {
                    isApplyingRemote.set(false)
                }
                val stamp = remote.updatedAt.takeIf { it > 0L } ?: System.currentTimeMillis()
                prefs.edit().putLong(KEY_LAST_SYNC_AT, stamp).apply()
                dirty = false
                refreshStatus(
                    lastRestoredFrom = remote.versionName.ifBlank { remote.writerPackage },
                    error = null,
                )
                TrackLog.d(TAG, "restored user data from ${remote.writerPackage} (${remote.versionName})")
                return "Restored from ${remote.versionName.ifBlank { "shared folder" }}"
            }
        }
        if (allowExport) {
            exportLocked()
            return "Synced to shared folder"
        }
        return "Up to date"
    }

    private suspend fun exportLocked() {
        runCatching {
            val now = System.currentTimeMillis()
            val file = Backup.buildBackupFile(
                writerPackage = appContext.packageName,
                updatedAt = now,
            )
            val text = Backup.encodeBackup(file)
            writeRemoteText(text)
            prefs.edit().putLong(KEY_LAST_SYNC_AT, now).apply()
            dirty = false
            refreshStatus(error = null)
        }.onFailure { err ->
            if (err is CancellationException) throw err
            TrackLog.w(TAG, "export failed: ${err.message}")
            refreshStatus(error = err.message ?: "Sync failed")
        }
    }

    internal fun shouldRestore(
        remote: Backup.BackupFile,
        localLastSyncAt: Long,
        localPackage: String,
    ): Boolean {
        if (localLastSyncAt == 0L) return true
        return remote.updatedAt > localLastSyncAt && remote.writerPackage != localPackage
    }

    fun directFolder(): File {
        val docs = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS)
        return File(docs, FOLDER_NAME)
    }

    private fun directFile(): File = File(directFolder(), FILE_NAME)

    private fun getSafTreeUri(): Uri? =
        if (this::prefs.isInitialized) {
            prefs.getString(KEY_SAF_TREE_URI, null)?.let { runCatching { Uri.parse(it) }.getOrNull() }
        } else {
            null
        }

    private fun readRemoteText(): String? {
        if (hasDirectFolderAccess(appContext)) {
            val file = directFile()
            if (file.isFile && file.canRead()) {
                return file.inputStream().use { Backup.readBoundedUtf8(it, Backup.MAX_BACKUP_BYTES) }
            }
        }
        if (hasSafFolderAccess(appContext)) {
            val treeUri = getSafTreeUri() ?: return null
            val docUri = findSafFile(treeUri) ?: return null
            return appContext.contentResolver.openInputStream(docUri)?.use {
                Backup.readBoundedUtf8(it, Backup.MAX_BACKUP_BYTES)
            }
        }
        return null
    }

    private fun writeRemoteText(text: String) {
        val bytes = text.toByteArray()
        if (hasDirectFolderAccess(appContext)) {
            val dir = directFolder()
            if (!dir.exists() && !dir.mkdirs()) {
                error("Couldn't create ${dir.absolutePath}")
            }
            val tmp = File(dir, TEMP_FILE_NAME)
            val target = File(dir, FILE_NAME)
            tmp.writeBytes(bytes)
            if (target.exists() && !target.delete()) {
                // Fall back to direct overwrite if rename target can't be unlinked.
                target.writeBytes(bytes)
                tmp.delete()
                return
            }
            if (!tmp.renameTo(target)) {
                target.writeBytes(bytes)
                tmp.delete()
            }
            return
        }
        if (hasSafFolderAccess(appContext)) {
            val treeUri = getSafTreeUri() ?: error("No sync folder selected")
            val resolver = appContext.contentResolver
            val docUri = findSafFile(treeUri) ?: run {
                val parentId = DocumentsContract.getTreeDocumentId(treeUri)
                val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentId)
                DocumentsContract.createDocument(resolver, parentUri, "application/json", FILE_NAME)
            } ?: error("Couldn't create $FILE_NAME in selected folder")
            resolver.openOutputStream(docUri, "wt")?.use { it.write(bytes) }
                ?: error("Couldn't open $FILE_NAME for writing")
            return
        }
        error("Folder access not granted")
    }

    private fun findSafFile(treeUri: Uri): Uri? {
        val resolver = appContext.contentResolver
        val treeId = DocumentsContract.getTreeDocumentId(treeUri)
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, treeId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
        )
        resolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
            val idIdx = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameIdx = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            while (cursor.moveToNext()) {
                if (cursor.getString(nameIdx) == FILE_NAME) {
                    return DocumentsContract.buildDocumentUriUsingTree(treeUri, cursor.getString(idIdx))
                }
            }
        }
        return null
    }

    fun refreshStatus(
        lastRestoredFrom: String? = _status.value.lastRestoredFrom,
        error: String? = _status.value.error,
    ) {
        if (!this::prefs.isInitialized) return
        val direct = hasDirectFolderAccess(appContext)
        val saf = hasSafFolderAccess(appContext)
        val label = when {
            direct -> "Documents/$FOLDER_NAME/$FILE_NAME"
            saf -> getSafTreeUri()?.lastPathSegment?.substringAfter(':') ?: "Selected folder"
            else -> "Documents/$FOLDER_NAME"
        }
        _status.value = SyncStatus(
            enabled = isEnabled(),
            hasAccess = direct || saf,
            usingDirectFolder = direct,
            folderLabel = label,
            lastSyncedAt = prefs.getLong(KEY_LAST_SYNC_AT, 0L),
            lastRestoredFrom = lastRestoredFrom,
            error = error,
        )
    }
}
