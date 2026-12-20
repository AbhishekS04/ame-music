package com.abhishek.ame.music.playback.smart

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

/**
 * Analysis results kept on disk, so a track is measured once and stays measured.
 *
 * ## Why this exists
 *
 * Analysis was in memory only, which meant every app start threw away
 * everything and every track had to earn its result again — from audio that may
 * no longer be on disk to earn it from. Two things conspire against re-earning
 * it:
 *
 *  - The analyzer needs a track's opening, contiguously, and the cache evicts
 *    openings first because they are read once and never touched again. See
 *    [com.abhishek.ame.music.playback.DynamicLruCacheEvictor], which now holds them
 *    back — but only within a budget, and only for tracks played recently.
 *  - Even with the bytes present, analysis costs a decode plus two model
 *    inferences, several seconds, and it has to finish *before* the transition
 *    that wants it. Losing that work to a restart means the next few
 *    transitions after every launch are plain crossfades.
 *
 * Neither applies to a result already computed. The audio is a means to the
 * numbers, and the numbers are small.
 *
 * ## Shape
 *
 * One file per track, named by a SHA-256 digest of [trackId] and verified
 * against the persisted `trackId` field on read so a hash collision can never
 * hand back another song's beat grid. Writes go to a unique temporary file and
 * atomically replace the target; pruning is rate-limited, ignores active `.tmp`
 * files, and evicts least-recently-used entries.
 *
 * Only fields the planner reads are stored, and the curves are rounded to
 * milliseconds: they are the bulk of the payload and nothing downstream can
 * tell the difference.
 */
class AnalysisStore(
    /**
     * Where analyses are kept, resolved lazily.
     *
     * A directory rather than a platform handle: on Android this used to be a
     * [android.content.Context], resolved late because the playback service
     * builds its analyzer before it has a base context. The desktop has no such
     * problem and no such type, so both now pass a directory and the laziness
     * stays where it was.
     */
    private val directoryOf: () -> java.io.File,
) {

    /**
     * Resolved on first use, not at construction. [TrackAnalyzer] is a field
     * initializer on the playback service, which runs before the service has a
     * base context attached — asking for [Context.getFilesDir] there returns
     * null and takes the whole process down before it can start.
     */
    private val directory by lazy { File(directoryOf(), DIRECTORY) }

    /**
     * Track ids known to have no file, so a track analysed in neither this
     * session nor a previous one does not hit the filesystem on every tick.
     * Bounded to [MAX_KNOWN_ENTRIES], and updated on every write.
     */
    private val known = ConcurrentHashMap<String, Boolean>()

    /** Rate-limits directory walks in [prune] so every save does not scan 2,000 files. */
    private val savesSincePrune = AtomicInteger(PRUNE_INTERVAL)
    private val tempWriteSeq = AtomicLong(0L)
    private val pruneLock = Any()

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    /** Reads [trackId]'s stored analysis, or null when there isn't one. */
    fun load(trackId: String): TrackAnalysis? {
        if (trackId.isBlank()) return null
        if (known[trackId] == false) return null
        val file = File(directory, fileNameFor(trackId))
        if (!file.isFile) {
            markKnown(trackId, false)
            return null
        }
        val length = file.length()
        if (length <= 0L || length > MAX_FILE_BYTES) {
            AnalysisLog.warn("Discarding oversized or empty analysis for $trackId ($length bytes)")
            file.delete()
            markKnown(trackId, false)
            return null
        }
        return runCatching {
            val stored = json.decodeFromString(Stored.serializer(), file.readText())
            // An entry from an older build may hold numbers computed a different
            // way, and a wrong beat grid is worse than none — so it is dropped
            // and re-earned rather than migrated.
            require(stored.version == SCHEMA_VERSION) { "schema ${stored.version}" }
            require(stored.trackId == trackId) { "trackId mismatch" }
            require(stored.bpm.isFinite() && stored.bpm > 0.0) { "invalid bpm ${stored.bpm}" }
            require(stored.duration.isFinite() && stored.duration >= 0.0) { "invalid duration ${stored.duration}" }
            val now = System.currentTimeMillis()
            if (now - file.lastModified() > LRU_TOUCH_INTERVAL_MS) {
                runCatching { file.setLastModified(now) }
            }
            markKnown(trackId, true)
            stored.toAnalysis(trackId)
        }
            .onFailure {
                // A half-written, mismatched, or outdated file is worth nothing and
                // costs a re-analysis to replace, so it goes rather than being
                // returned as a partly-filled result.
                AnalysisLog.warn("Discarding unreadable analysis for $trackId", it)
                file.delete()
                markKnown(trackId, false)
            }
            .getOrNull()
    }

    /**
     * Stores [analysis]. Silently does nothing for a result with no usable
     * tempo: a failure is cheap to rediscover and worth rediscovering, since
     * the reason for it is usually missing bytes rather than the track itself.
     */
    fun save(trackId: String, analysis: TrackAnalysis) {
        if (trackId.isBlank() || !analysis.isUsable) return
        val saved = runCatching {
            directory.mkdirs()
            val file = File(directory, fileNameFor(trackId))
            // Unique temp filename per write prevents concurrent writers from
            // clobbering each other's staging file, and an atomic move leaves
            // the previous entry intact if the process is killed mid-write.
            val temporary = File(
                directory,
                "${file.name}.${tempWriteSeq.incrementAndGet()}.${System.nanoTime()}.tmp",
            )
            try {
                val payload = json.encodeToString(Stored.serializer(), Stored.of(trackId, analysis))
                temporary.writeText(payload)
                moveInto(temporary, file)
            } finally {
                // A no-op once the move has taken it.
                temporary.delete()
            }
            markKnown(trackId, true)
            true
        }.onFailure { AnalysisLog.warn("Could not store analysis for $trackId", it) }
            .getOrDefault(false)

        if (saved && savesSincePrune.incrementAndGet() >= PRUNE_INTERVAL) {
            prune()
        }
    }

    private fun markKnown(trackId: String, exists: Boolean) {
        if (known.size >= MAX_KNOWN_ENTRIES) {
            known.clear()
        }
        known[trackId] = exists
    }

    /**
     * Atomic where the filesystem allows it, replacing where it does not.
     *
     * Not `File.renameTo`: on Windows that fails outright when the destination exists, so
     * re-analysing a track would quietly leave the old entry in place.
     */
    private fun moveInto(temporary: File, file: File) {
        try {
            Files.move(
                temporary.toPath(),
                file.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    /**
     * Keeps the directory under [MAX_ENTRIES] (least-recently-used first) and
     * cleans up orphaned `.tmp` files from earlier process kills.
     *
     * Rate-limited by [savesSincePrune] so individual saves never walk the
     * directory, and never deletes active `.tmp` staging files.
     */
    private fun prune() {
        synchronized(pruneLock) {
            if (savesSincePrune.get() < PRUNE_INTERVAL) return
            savesSincePrune.set(0)
            val allFiles = directory.listFiles() ?: return
            val now = System.currentTimeMillis()
            val entries = ArrayList<File>(allFiles.size)
            for (file in allFiles) {
                val name = file.name
                if (name.endsWith(".tmp")) {
                    if (now - file.lastModified() > STALE_TMP_AGE_MS) {
                        file.delete()
                    }
                } else if (name.endsWith(".json") && file.isFile) {
                    entries.add(file)
                }
            }
            if (entries.size <= MAX_ENTRIES) return
            var deleted = 0
            entries.sortBy { it.lastModified() }
            val excess = entries.size - MAX_ENTRIES
            for (i in 0 until excess) {
                if (entries[i].delete()) deleted++
            }
            if (deleted > 0) {
                known.clear()
            }
        }
    }

    /**
     * Collision-resistant SHA-256 prefix filename (128 bits = 32 hex chars).
     * Never uses raw [trackId] because ids may contain path separators or
     * characters illegal on Android/Windows filesystems.
     */
    private fun fileNameFor(trackId: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(trackId.toByteArray(Charsets.UTF_8))
        val chars = CharArray(HASH_HEX_CHARS)
        for (i in 0 until HASH_HEX_CHARS / 2) {
            val b = digest[i].toInt() and 0xFF
            chars[2 * i] = HEX_DIGITS[b ushr 4]
            chars[2 * i + 1] = HEX_DIGITS[b and 0x0F]
        }
        return "${String(chars)}.json"
    }

    /**
     * The persisted subset, kept separate from [TrackAnalysis] so that adding a
     * field to the in-memory type is not silently a schema change.
     *
     * [version] is checked on read through [ignoreUnknownKeys] plus an explicit
     * comparison: an entry written by an older build may hold numbers computed a
     * different way, and a wrong beat grid is worse than no beat grid.
     */
    @Serializable
    private data class Stored(
        val version: Int = SCHEMA_VERSION,
        val trackId: String = "",
        val duration: Double = 0.0,
        val bpm: Double = 0.0,
        val beatInterval: Double = 0.0,
        val beatConfidence: Double = 0.0,
        val firstBeat: Double = 0.0,
        val downbeats: List<Double> = emptyList(),
        val phraseBoundaries: List<Double> = emptyList(),
        val key: String = "",
        val keyConfidence: Double = 0.0,
        val audibleStartTime: Double? = null,
        val pickupTime: Double? = null,
        val introEndTime: Double = 0.0,
        val outroStartTime: Double = 0.0,
        val contentEndTime: Double = 0.0,
        val mixInTime: Double = 0.0,
        val mixOutTime: Double = 0.0,
        val mixInCandidates: List<StoredCue> = emptyList(),
        val mixOutCandidates: List<StoredCue> = emptyList(),
        val energyCurve: List<StoredEnergy> = emptyList(),
        val lowEnergyCurve: List<StoredEnergy> = emptyList(),
        val vocalActivityMask: List<Double> = emptyList(),
        val vocalProbability: Double = 0.0,
        val headBeats: StoredBeats? = null,
        val tailBeats: StoredBeats? = null,
        val vocalWindows: List<StoredCurve> = emptyList(),
        val levelWindows: List<StoredCurve> = emptyList(),
        val protectedTailEndTime: Double = 0.0,
        val tailSalience: Double = 0.0,
        val endingProfile: String = "",
    ) {
        fun toAnalysis(trackId: String) = TrackAnalysis(
            status = TrackAnalysis.STATUS_READY,
            trackId = trackId,
            duration = finiteOrZero(duration),
            bpm = finiteOrZero(bpm),
            beatInterval = finiteOrZero(beatInterval),
            beatConfidence = finiteOrZero(beatConfidence).coerceIn(0.0, 1.0),
            firstBeat = finiteOrZero(firstBeat),
            downbeats = downbeats.filter { it.isFinite() },
            phraseBoundaries = phraseBoundaries.filter { it.isFinite() },
            key = key,
            keyConfidence = finiteOrZero(keyConfidence).coerceIn(0.0, 1.0),
            audibleStartTime = audibleStartTime?.takeIf { it.isFinite() && it >= 0.0 },
            pickupTime = pickupTime?.takeIf { it.isFinite() && it >= 0.0 },
            introEndTime = finiteOrZero(introEndTime),
            outroStartTime = finiteOrZero(outroStartTime),
            contentEndTime = finiteOrZero(contentEndTime),
            mixInTime = finiteOrZero(mixInTime),
            mixOutTime = finiteOrZero(mixOutTime),
            mixInCandidates = mixInCandidates.mapNotNull { it.toCue() },
            mixOutCandidates = mixOutCandidates.mapNotNull { it.toCue() },
            energyCurve = energyCurve.mapNotNull { it.toSample() },
            lowEnergyCurve = lowEnergyCurve.mapNotNull { it.toSample() },
            vocalActivityMask = vocalActivityMask.map { finiteOrZero(it).coerceIn(0.0, 1.0) },
            vocalProbability = finiteOrZero(vocalProbability).coerceIn(0.0, 1.0),
            headBeats = headBeats?.toSide(),
            tailBeats = tailBeats?.toSide(),
            vocalWindows = vocalWindows.mapNotNull { it.toWindow() },
            levelWindows = levelWindows.mapNotNull { it.toWindow() },
            protectedTailEndTime = finiteOrZero(protectedTailEndTime),
            tailSalience = finiteOrZero(tailSalience).coerceIn(0.0, 1.0),
            endingProfile = endingProfile,
        )

        companion object {
            fun of(trackId: String, analysis: TrackAnalysis) = Stored(
                trackId = trackId,
                duration = round(analysis.duration),
                bpm = finiteOrZero(analysis.bpm),
                beatInterval = finiteOrZero(analysis.beatInterval),
                beatConfidence = round(analysis.beatConfidence.coerceIn(0.0, 1.0)),
                firstBeat = round(analysis.firstBeat),
                downbeats = analysis.downbeats.filter { it.isFinite() }.map(::round),
                phraseBoundaries = analysis.phraseBoundaries.filter { it.isFinite() }.map(::round),
                key = analysis.key,
                keyConfidence = round(analysis.keyConfidence.coerceIn(0.0, 1.0)),
                audibleStartTime = analysis.audibleStartTime?.takeIf { it.isFinite() && it >= 0.0 }?.let(::round),
                pickupTime = analysis.pickupTime?.takeIf { it.isFinite() && it >= 0.0 }?.let(::round),
                introEndTime = round(analysis.introEndTime),
                outroStartTime = round(analysis.outroStartTime),
                contentEndTime = round(analysis.contentEndTime),
                mixInTime = round(analysis.mixInTime),
                mixOutTime = round(analysis.mixOutTime),
                mixInCandidates = analysis.mixInCandidates.map(StoredCue::of),
                mixOutCandidates = analysis.mixOutCandidates.map(StoredCue::of),
                energyCurve = analysis.energyCurve.map(StoredEnergy::of),
                lowEnergyCurve = analysis.lowEnergyCurve.map(StoredEnergy::of),
                vocalActivityMask = analysis.vocalActivityMask.map(::round),
                vocalProbability = round(analysis.vocalProbability.coerceIn(0.0, 1.0)),
                headBeats = analysis.headBeats?.let(StoredBeats::of),
                tailBeats = analysis.tailBeats?.let(StoredBeats::of),
                vocalWindows = analysis.vocalWindows.mapNotNull(StoredCurve::of),
                levelWindows = analysis.levelWindows.mapNotNull(StoredCurve::of),
                protectedTailEndTime = round(analysis.protectedTailEndTime),
                tailSalience = round(analysis.tailSalience.coerceIn(0.0, 1.0)),
                endingProfile = analysis.endingProfile,
            )
        }
    }

    @Serializable
    private data class StoredCue(val time: Double, val score: Double, val type: String) {
        fun toCue(): MixCandidate? {
            if (!time.isFinite() || time < 0.0) return null
            return MixCandidate(time = time, score = finiteOrZero(score), type = type)
        }

        companion object {
            fun of(cue: MixCandidate) = StoredCue(round(cue.time), round(cue.score), cue.type)
        }
    }

    @Serializable
    private data class StoredBeats(
        val beats: List<Double>,
        val downbeats: List<Double>,
        val bpm: Double,
        val confidence: Double,
    ) {
        fun toSide(): BeatSide? {
            if (!bpm.isFinite() || bpm <= 0.0) return null
            val validBeats = beats.filter { it.isFinite() }
            if (validBeats.isEmpty()) return null
            return BeatSide(
                beats = validBeats,
                downbeats = downbeats.filter { it.isFinite() },
                bpm = bpm,
                confidence = finiteOrZero(confidence).coerceIn(0.0, 1.0),
            )
        }

        companion object {
            fun of(side: BeatSide) = StoredBeats(
                side.beats.filter { it.isFinite() }.map(::round),
                side.downbeats.filter { it.isFinite() }.map(::round),
                finiteOrZero(side.bpm),
                round(side.confidence.coerceIn(0.0, 1.0)),
            )
        }
    }

    /**
     * Values in hundredths, clamped to 0..1: the mask is a soft estimate and the
     * level is only ever compared with itself, and this keeps a window to a few
     * kilobytes.
     */
    @Serializable
    private data class StoredCurve(val startTime: Double, val frameRate: Double, val values: List<Int>) {
        fun toWindow(): CurveWindow? {
            if (!startTime.isFinite() || !frameRate.isFinite() || frameRate <= 0.0 || values.isEmpty()) {
                return null
            }
            return CurveWindow(
                startTime = startTime,
                frameRate = frameRate,
                values = FloatArray(values.size) { (values[it].coerceIn(0, 100)) / 100f },
            )
        }

        companion object {
            fun of(window: CurveWindow): StoredCurve? {
                if (!window.startTime.isFinite() || !window.frameRate.isFinite() || window.frameRate <= 0.0) {
                    return null
                }
                return StoredCurve(
                    round(window.startTime),
                    window.frameRate,
                    window.values.map { v ->
                        if (v.isFinite()) (v.coerceIn(0f, 1f) * 100f).roundToInt() else 0
                    },
                )
            }
        }
    }

    @Serializable
    private data class StoredEnergy(val time: Double, val energy: Double) {
        fun toSample(): EnergySample? {
            if (!time.isFinite() || !energy.isFinite()) return null
            return EnergySample(time = time, energy = energy)
        }

        companion object {
            fun of(sample: EnergySample) = StoredEnergy(round(sample.time), round(sample.energy))
        }
    }

    private companion object {
        const val DIRECTORY = "smart_analysis"

        /**
         * Bump whenever a stored number starts being computed differently.
         * v6: meter-regularized downbeats, independent per-side beat confidence,
         * seam-deduplicated beats, and refined head/tail coverage.
         */
        const val SCHEMA_VERSION = 6

        /** A few thousand tracks' worth, at tens of kilobytes each. */
        const val MAX_ENTRIES = 2_000

        /** Directory pruning cadence in number of successful saves. */
        const val PRUNE_INTERVAL = 32

        /** Maximum entries cached in [known] before resetting. */
        const val MAX_KNOWN_ENTRIES = 4_096

        /** Safety cap on a single persisted JSON entry so corrupt files cannot OOM. */
        const val MAX_FILE_BYTES = 2L * 1024L * 1024L

        /** Minimum age before touching `lastModified` on read to keep LRU eviction accurate. */
        const val LRU_TOUCH_INTERVAL_MS = 24L * 60L * 60L * 1000L

        /** Orphaned staging `.tmp` files older than this are swept during [prune]. */
        const val STALE_TMP_AGE_MS = 5L * 60L * 1000L

        const val HASH_HEX_CHARS = 32
        val HEX_DIGITS = "0123456789abcdef".toCharArray()

        fun finiteOrZero(value: Double): Double = if (value.isFinite()) value else 0.0

        /** Milliseconds is finer than anything downstream distinguishes. */
        fun round(value: Double): Double =
            if (value.isFinite()) Math.round(value * 1000.0) / 1000.0 else 0.0
    }
}
