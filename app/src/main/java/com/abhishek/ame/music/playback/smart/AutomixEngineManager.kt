package com.abhishek.ame.music.playback.smart

import android.content.Context
import android.util.Log
import com.abhishek.ame.music.BuildConfig
import com.abhishek.ame.music.data.settings.AppSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

@Serializable
data class AutomixModelSpec(
    val id: String,
    val fileName: String,
    val sizeBytes: Long,
    val sha256: String,
    val url: String = "",
)

@Serializable
data class AutomixEngineManifest(
    val version: String = "2.0",
    val releaseTag: String = "automix-engine-v2",
    val totalBytes: Long = AutomixEngineManager.DEFAULT_PACK_BYTES,
    val models: List<AutomixModelSpec> = emptyList(),
)

sealed interface AutomixEngineStatus {
    data class NotInstalled(val downloadSizeBytes: Long) : AutomixEngineStatus
    data class Installing(
        val downloadedBytes: Long,
        val totalBytes: Long,
        val verifying: Boolean = false,
        val fromBundle: Boolean = false,
    ) : AutomixEngineStatus {
        val progress: Float
            get() = if (totalBytes > 0L) (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
    }

    data class Ready(
        val installedBytes: Long,
        val version: String,
        val bundled: Boolean,
    ) : AutomixEngineStatus

    data class Error(val message: String) : AutomixEngineStatus
}

/**
 * Manages the on-demand AutoMix AI Engine (~32 MB neural beat & vocal models +
 * ending-salience pipeline).
 *
 * - **Dev / Benchmark builds (`BuildConfig.AUTOMIX_ENGINE_BUNDLED = true`):**
 *   Models are pre-bundled in `assets/automix_engine/` and unpacked on first
 *   launch into `filesDir/automix_engine/` so testers get the full engine
 *   immediately, while still exposing Remove / Re-install controls in Settings.
 * - **Production builds (`BuildConfig.AUTOMIX_ENGINE_BUNDLED = false`):**
 *   Models are omitted from the APK (saving ~32 MB) and downloaded once over
 *   HTTPS from GitHub Releases on user tap, verified with SHA-256, and stored
 *   persistently in `filesDir/automix_engine/` across app updates.
 * - **Strictly toggle-gated:** [modelPathOrNull] only exposes weights while
 *   [AppSettings.smartFadeEnabled] is true, so turning AutoMix off keeps the
 *   engine completely idle.
 */
object AutomixEngineManager {

    private const val TAG = "AutomixEngine"
    private const val ENGINE_DIR = "automix_engine"
    private const val ASSET_DIR = "automix_engine"
    private const val MANIFEST_FILE = "manifest.json"
    private const val PREFS_NAME = "ame_automix_engine"
    private const val KEY_USER_REMOVED = "user_removed"

    const val DEFAULT_PACK_BYTES = 32_193_022L
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 30_000
    private const val BUFFER_BYTES = 64 * 1024

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val installLock = Any()

    @Volatile private var appContext: Context? = null
    @Volatile private var engineDir: File? = null
    @Volatile private var activeJob: Job? = null

    private val _status = MutableStateFlow<AutomixEngineStatus>(
        AutomixEngineStatus.NotInstalled(DEFAULT_PACK_BYTES),
    )
    val status: StateFlow<AutomixEngineStatus> = _status.asStateFlow()

    private val _revision = MutableStateFlow(0L)
    /** Increments whenever engine availability changes (install completed or removed). */
    val revision: StateFlow<Long> = _revision.asStateFlow()

    val isInstalled: Boolean
        get() = _status.value is AutomixEngineStatus.Ready

    fun init(context: Context) {
        val app = context.applicationContext
        val dir = File(app.filesDir, ENGINE_DIR)
        appContext = app
        engineDir = dir

        // Clean up legacy root filesDir copies left by earlier builds so users
        // never pay double (~64 MB) on disk.
        scope.launch {
            listOf(
                BeatTracker.MODEL_ASSET,
                BeatTracker.RETIRED_MODEL_ASSET,
                VocalTracker.MODEL_ASSET,
            ).forEach { legacy ->
                runCatching { File(app.filesDir, legacy).takeIf { it.isFile }?.delete() }
            }
        }

        val installed = checkInstalled(dir)
        if (installed != null) {
            _status.value = installed
            return
        }

        val userRemoved = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_USER_REMOVED, false)
        if (BuildConfig.AUTOMIX_ENGINE_BUNDLED && !userRemoved && hasBundledAssets(app)) {
            installOrDownload(app)
        } else {
            _status.value = AutomixEngineStatus.NotInstalled(DEFAULT_PACK_BYTES)
        }
    }

    /**
     * Returns the absolute path to [fileName] inside the installed engine
     * directory, or null if AutoMix is off or the engine is not installed.
     */
    fun modelPathOrNull(fileName: String): String? {
        if (!AppSettings.smartFadeEnabled.value) return null
        if (_status.value !is AutomixEngineStatus.Ready) return null
        val dir = engineDir ?: return null
        val file = File(dir, fileName)
        return file.takeIf { it.isFile && it.length() > 0L }?.absolutePath
    }

    /** Starts a one-time install (from bundled dev assets or remote GitHub Release). */
    fun installOrDownload(context: Context) {
        val app = context.applicationContext
        appContext = app
        val dir = File(app.filesDir, ENGINE_DIR)
        engineDir = dir

        synchronized(installLock) {
            if (activeJob?.isActive == true) return
            app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_USER_REMOVED, false)
                .apply()

            val useBundle = BuildConfig.AUTOMIX_ENGINE_BUNDLED && hasBundledAssets(app)
            activeJob = scope.launch {
                try {
                    if (useBundle) {
                        installFromBundle(app, dir)
                    } else {
                        downloadFromRemote(dir)
                    }
                    _revision.value += 1L
                } catch (_: CancellationException) {
                    cleanTempFiles(dir)
                    _status.value = checkInstalled(dir)
                        ?: AutomixEngineStatus.NotInstalled(DEFAULT_PACK_BYTES)
                } catch (t: Throwable) {
                    Log.w(TAG, "AutoMix engine install failed", t)
                    cleanTempFiles(dir)
                    _status.value = AutomixEngineStatus.Error(
                        t.message?.takeIf { it.isNotBlank() } ?: "Download failed. Check your connection and try again.",
                    )
                }
            }
        }
    }

    fun cancelDownload() {
        synchronized(installLock) {
            activeJob?.cancel()
            activeJob = null
        }
    }

    fun remove(context: Context) {
        val app = context.applicationContext
        val dir = File(app.filesDir, ENGINE_DIR)
        engineDir = dir
        synchronized(installLock) {
            activeJob?.cancel()
            activeJob = null
        }
        app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_USER_REMOVED, true)
            .apply()
        runCatching { dir.deleteRecursively() }
        _status.value = AutomixEngineStatus.NotInstalled(DEFAULT_PACK_BYTES)
        _revision.value += 1L
    }

    private fun hasBundledAssets(context: Context): Boolean = runCatching {
        val list = context.assets.list(ASSET_DIR).orEmpty().toSet()
        MANIFEST_FILE in list &&
            BeatTracker.MODEL_ASSET in list &&
            VocalTracker.MODEL_ASSET in list
    }.getOrDefault(false)

    private suspend fun installFromBundle(context: Context, dir: File) {
        val manifestText = context.assets.open("$ASSET_DIR/$MANIFEST_FILE")
            .bufferedReader()
            .use { it.readText() }
        val manifest = json.decodeFromString(AutomixEngineManifest.serializer(), manifestText)
        val total = manifest.models.sumOf { it.sizeBytes }.coerceAtLeast(1L)
        dir.mkdirs()

        var copiedSoFar = 0L
        val staged = mutableListOf<Pair<File, File>>()
        _status.value = AutomixEngineStatus.Installing(0L, total, verifying = false, fromBundle = true)

        for (spec in manifest.models) {
            coroutineContext.ensureActive()
            val target = File(dir, spec.fileName)
            val tmp = File(dir, "${spec.fileName}.tmp")
            val digest = MessageDigest.getInstance("SHA-256")
            context.assets.open("$ASSET_DIR/${spec.fileName}").use { input ->
                copyWithHash(input, tmp, digest) { chunk ->
                    copiedSoFar += chunk
                    _status.value = AutomixEngineStatus.Installing(
                        downloadedBytes = copiedSoFar.coerceAtMost(total),
                        totalBytes = total,
                        verifying = false,
                        fromBundle = true,
                    )
                }
            }
            _status.value = AutomixEngineStatus.Installing(
                downloadedBytes = copiedSoFar.coerceAtMost(total),
                totalBytes = total,
                verifying = true,
                fromBundle = true,
            )
            verifyFile(tmp, spec, digest.digest().toHex())
            staged += tmp to target
        }

        staged.forEach { (tmp, target) -> moveAtomically(tmp, target) }
        val manifestTmp = File(dir, "$MANIFEST_FILE.tmp")
        manifestTmp.writeText(manifestText)
        moveAtomically(manifestTmp, File(dir, MANIFEST_FILE))

        _status.value = AutomixEngineStatus.Ready(
            installedBytes = manifest.models.sumOf { File(dir, it.fileName).length() },
            version = manifest.version,
            bundled = true,
        )
    }

    private suspend fun downloadFromRemote(dir: File) {
        val manifestUrl = BuildConfig.AUTOMIX_ENGINE_MANIFEST_URL.trim()
        require(manifestUrl.startsWith("https://")) { "AutoMix engine URL is not configured." }

        _status.value = AutomixEngineStatus.Installing(0L, DEFAULT_PACK_BYTES, verifying = false, fromBundle = false)
        val manifestText = fetchText(manifestUrl)
        val manifest = json.decodeFromString(AutomixEngineManifest.serializer(), manifestText)
        require(manifest.models.isNotEmpty()) { "AutoMix engine manifest contains no models." }

        val total = manifest.models.sumOf { it.sizeBytes }.coerceAtLeast(1L)
        dir.mkdirs()

        var downloadedSoFar = 0L
        val staged = mutableListOf<Pair<File, File>>()

        for (spec in manifest.models) {
            coroutineContext.ensureActive()
            require(spec.fileName.matches(Regex("^[A-Za-z0-9._-]+\\.onnx$"))) {
                "Invalid model filename: ${spec.fileName}"
            }
            require(spec.url.startsWith("https://")) { "Invalid model URL for ${spec.fileName}" }
            val modelHost = runCatching { URL(spec.url).host.lowercase() }.getOrDefault("")
            require(
                modelHost == "github.com" ||
                    modelHost.endsWith(".github.com") ||
                    modelHost.endsWith(".githubusercontent.com"),
            ) { "Untrusted model host: $modelHost" }
            val target = File(dir, spec.fileName)
            val tmp = File(dir, "${spec.fileName}.tmp")
            val digest = MessageDigest.getInstance("SHA-256")
            downloadStream(spec.url) { input ->
                copyWithHash(input, tmp, digest) { chunk ->
                    downloadedSoFar += chunk
                    _status.value = AutomixEngineStatus.Installing(
                        downloadedBytes = downloadedSoFar.coerceAtMost(total),
                        totalBytes = total,
                        verifying = false,
                        fromBundle = false,
                    )
                }
            }
            _status.value = AutomixEngineStatus.Installing(
                downloadedBytes = downloadedSoFar.coerceAtMost(total),
                totalBytes = total,
                verifying = true,
                fromBundle = false,
            )
            verifyFile(tmp, spec, digest.digest().toHex())
            staged += tmp to target
        }

        staged.forEach { (tmp, target) -> moveAtomically(tmp, target) }
        val manifestTmp = File(dir, "$MANIFEST_FILE.tmp")
        manifestTmp.writeText(manifestText)
        moveAtomically(manifestTmp, File(dir, MANIFEST_FILE))

        _status.value = AutomixEngineStatus.Ready(
            installedBytes = manifest.models.sumOf { File(dir, it.fileName).length() },
            version = manifest.version,
            bundled = false,
        )
    }

    private fun checkInstalled(dir: File): AutomixEngineStatus.Ready? {
        val manifestFile = File(dir, MANIFEST_FILE)
        if (!manifestFile.isFile) return null
        val manifest = runCatching {
            json.decodeFromString(AutomixEngineManifest.serializer(), manifestFile.readText())
        }.getOrNull() ?: return null
        if (manifest.models.isEmpty()) return null
        var total = 0L
        for (spec in manifest.models) {
            val f = File(dir, spec.fileName)
            if (!f.isFile || f.length() <= 0L) return null
            if (spec.sizeBytes > 0L && f.length() != spec.sizeBytes) return null
            total += f.length()
        }
        return AutomixEngineStatus.Ready(
            installedBytes = total,
            version = manifest.version,
            bundled = BuildConfig.AUTOMIX_ENGINE_BUNDLED,
        )
    }

    private suspend fun copyWithHash(
        input: InputStream,
        dest: File,
        digest: MessageDigest,
        onProgress: (Long) -> Unit,
    ) {
        val buffer = ByteArray(BUFFER_BYTES)
        dest.outputStream().use { out ->
            while (true) {
                coroutineContext.ensureActive()
                val read = input.read(buffer)
                if (read <= 0) break
                out.write(buffer, 0, read)
                digest.update(buffer, 0, read)
                onProgress(read.toLong())
            }
            out.flush()
        }
    }

    private fun verifyFile(file: File, spec: AutomixModelSpec, actualSha256: String) {
        if (spec.sizeBytes > 0L && file.length() != spec.sizeBytes) {
            file.delete()
            error("Size mismatch for ${spec.fileName} (${file.length()} vs ${spec.sizeBytes})")
        }
        if (spec.sha256.isNotBlank() && !actualSha256.equals(spec.sha256, ignoreCase = true)) {
            file.delete()
            error("Integrity check failed for ${spec.fileName}")
        }
    }

    private fun fetchText(url: String): String {
        var result = ""
        downloadStream(url) { input ->
            result = input.bufferedReader().use { it.readText() }
        }
        return result
    }

    private inline fun downloadStream(url: String, block: (InputStream) -> Unit) {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = true
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            setRequestProperty("User-Agent", "Ame/${BuildConfig.VERSION_NAME}")
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                error("Server returned HTTP $code")
            }
            conn.inputStream.use(block)
        } finally {
            conn.disconnect()
        }
    }

    private fun cleanTempFiles(dir: File) {
        runCatching {
            dir.listFiles()?.filter { it.name.endsWith(".tmp") }?.forEach { it.delete() }
        }
    }

    private fun moveAtomically(src: File, dst: File) {
        try {
            Files.move(
                src.toPath(),
                dst.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(src.toPath(), dst.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
}
