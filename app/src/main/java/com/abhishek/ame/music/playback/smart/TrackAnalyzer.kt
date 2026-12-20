/*
 * Modeled on Orchard's own TrackAnalyzer (https://github.com/SFG5453/Orchard).
 * Phase 1 was the DSP-only pass (native/analyzer/audio_analysis.cpp); Phase 2
 * adds the Beat This! ONNX model (see [BeatTracker]) and Phase 3 the
 * open-unmix vocal mask (see [VocalTracker]), both over the head and tail of
 * the track, which is the only part a transition ever reads.
 *
 * Copyright (C) 2026 Kushagra Singh
 *
 * This program is free software: you can redistribute it and/or modify it
 * under the terms of the GNU General Public License as published by the
 * Free Software Foundation, either version 3 of the License, or (at your
 * option) any later version.
 *
 * This program is distributed in the hope that it will be useful, but
 * WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU General
 * Public License for more details.
 *
 * You should have received a copy of the GNU General Public License along
 * with this program. If not, see <https://www.gnu.org/licenses/>.
 */

package com.abhishek.ame.music.playback.smart

import android.content.Context
import android.media.MediaDataSource
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.util.UnstableApi
import com.abhishek.ame.music.data.YtMusicRepository
import com.abhishek.ame.music.data.listentogether.ListenTogether
import com.abhishek.ame.music.data.model.SearchFilter
import com.abhishek.ame.music.data.model.SearchResult
import com.abhishek.ame.music.data.settings.AppSettings
import com.abhishek.ame.music.data.settings.AutomixPerformanceMode
import com.abhishek.ame.music.data.sources.SourceResolver
import com.abhishek.ame.music.data.sources.TrackMatcher
import com.abhishek.ame.music.playback.AudioCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import java.util.Locale

/**
 * Produces [TrackAnalysis] for tracks that are about to be mixed, and hands it
 * to [TransitionPlanner].
 *
 * [analysisFor] is called from the crossfade watcher every tick, so it never
 * blocks or computes: it returns what is already known, and an unanalysed
 * track simply reads as no evidence, which the policy ladder answers with a
 * plain fade.
 */
@UnstableApi
class TrackAnalyzer(private val context: Context, private val cache: AudioCache) {

    private fun effectiveInferenceThreads(): Int {
        val mode = AppSettings.automixPerformanceMode.value
        val cores = Runtime.getRuntime().availableProcessors()
        return when (mode) {
            AutomixPerformanceMode.EFFICIENT -> 1
            AutomixPerformanceMode.BALANCED -> if (cores >= 6) 3 else 2
            AutomixPerformanceMode.PERFORMANCE -> if (cores >= 8) 4 else minOf(4, maxOf(2, cores / 2))
        }
    }

    private val tracker = BeatTracker(
        modelPath = { AutomixEngineManager.modelPathOrNull(BeatTracker.MODEL_ASSET).orEmpty() },
        inferenceThreads = ::effectiveInferenceThreads,
    )
    private val vocals = VocalTracker(
        modelPath = { AutomixEngineManager.modelPathOrNull(VocalTracker.MODEL_ASSET).orEmpty() },
        inferenceThreads = ::effectiveInferenceThreads,
    )

    init {
        // The shared trackers report model failures and their timings through
        // this; with no sink they went nowhere on the phone, which is how a
        // beat model that found nothing went unnoticed.
        AnalysisLog.install { message, error -> Log.w(TAG, message, error) }
    }

    /** Releases native ONNX sessions without shutting down the analyzer executor. */
    fun releaseModels() {
        synchronized(modelIdleLock) {
            modelIdleReleaseJob?.cancel()
            modelIdleReleaseJob = null
        }
        tracker.release()
        vocals.release()
    }

    private val modelIdleLock = Any()
    private var modelIdleReleaseJob: Job? = null

    private fun cancelScheduledModelRelease() {
        synchronized(modelIdleLock) {
            modelIdleReleaseJob?.cancel()
            modelIdleReleaseJob = null
        }
    }

    /**
     * Keeps ONNX sessions warm across consecutive tracks (saving ~1.5–2.5s of
     * graph re-compilation per song) while still freeing native RAM once
     * analysis sits idle for [MODEL_IDLE_RELEASE_MS]. Turning AutoMix off or
     * calling [release] still tears sessions down immediately.
     */
    private fun scheduleIdleModelRelease() {
        if (released || !AppSettings.smartFadeEnabled.value) {
            releaseModels()
            return
        }
        synchronized(modelIdleLock) {
            modelIdleReleaseJob?.cancel()
            modelIdleReleaseJob = sourceResolutionScope.launch {
                delay(MODEL_IDLE_RELEASE_MS)
                if (running.isEmpty() || released || !AppSettings.smartFadeEnabled.value) {
                    tracker.release()
                    vocals.release()
                }
            }
        }
    }

    /**
     * Whether analysis is switched off entirely right now.
     *
     * A party never mixes — [com.abhishek.ame.music.playback.CrossfadeController]
     * refuses to plan a transition while one is running, because every member
     * would start the next track at a moment their own copy of the audio
     * decided on. Measuring for a transition that cannot happen is then pure
     * cost, and not a small one: a whole-track decode, two ONNX passes, and for
     * an uncached track a megabyte fetched over the same connection the party's
     * own sync is sharing.
     *
     * Read fresh at every entry point and between the stages of a pass in
     * flight, rather than latched when the party starts, so joining one stops
     * the work already running instead of only the work not yet queued.
     */
    @Volatile private var released = false

    private val stopped: Boolean
        get() = released || !AppSettings.smartFadeEnabled.value || ListenTogether.state.value.inParty || Thread.currentThread().isInterrupted

    /** The last thermal status the system reported; see [overheated]. */
    @Volatile private var thermalStatus = 0
    private val thermalRegistered = AtomicBoolean(false)
    @Volatile private var thermalPowerManager: PowerManager? = null
    @Volatile private var thermalListener: Any? = null

    /**
     * Registers the system thermal listener once on first use (never at
     * construction, before the service has a base context) and retains the
     * listener reference so [release] can unregister it cleanly.
     */
    private fun ensureThermalWatch() {
        if (released || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        if (!thermalRegistered.compareAndSet(false, true)) return
        runCatching {
            context.getSystemService(PowerManager::class.java)?.let { power ->
                thermalStatus = power.currentThermalStatus
                val listener = PowerManager.OnThermalStatusChangedListener { status ->
                    thermalStatus = status
                }
                power.addThermalStatusListener(Runnable::run, listener)
                thermalPowerManager = power
                thermalListener = listener
            }
        }.onFailure {
            thermalRegistered.set(false)
        }
    }

    /**
     * Whether the phone has asked apps to shed load. No new pass is started
     * while it has: a pass is tens of seconds of decoding and inference, and
     * started on a phone already throttled to half its clocks it is the load
     * that keeps it there — measured, a session of back-to-back analyses held
     * a phone at SEVERE with every frame of the UI missing its vsync. A track
     * left unmeasured gets a plain crossfade, and is measured on a later tick
     * once the phone has cooled. A pass already running finishes.
     */
    private val overheated: Boolean
        get() {
            ensureThermalWatch()
            return thermalStatus >= PowerManager.THERMAL_STATUS_SEVERE
        }

    /**
     * Resolved on first use, not at construction, for the reason [AnalysisStore]
     * documents about its own directory: this class is a field initializer on
     * the playback service, which runs before the service has a base context
     * attached, and asking a context for anything there returns null.
     */
    private val resolver by lazy { context.contentResolver }

    private val results = ConcurrentHashMap<String, TrackAnalysis>()
    private val running = ConcurrentHashMap.newKeySet<String>()
    private val sourceAnalysisUris = ConcurrentHashMap<String, Uri>()
    private val sourceResolutions = ConcurrentHashMap.newKeySet<String>()
    private val sourceResolutionAttempted = ConcurrentHashMap.newKeySet<String>()
    private val sourceResolutionScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Tracks whose result came from [analyzeHead] and is waiting to be superseded. */
    private val provisional = ConcurrentHashMap.newKeySet<String>()

    /**
     * Cached prefix size, in bytes, at the last head attempt on each
     * *rendition*. See [headWorthTrying].
     *
     * Keyed by rendition rather than by track because the growth guard is
     * asking "have I already decoded roughly this much of this copy", and a
     * track can move between copies: a first attempt on a half-cached lossless
     * rendition recorded six megabytes, and a much lighter Opus head arriving
     * afterwards — the one that would actually have produced a result — was then
     * refused for being smaller than a number belonging to a different file.
     */
    private val headAttempts = ConcurrentHashMap<String, Long>()

    /**
     * Track-and-rendition pairs that have already reported waiting for a head,
     * so the tick doesn't spam. Not keyed by track alone: a track that gains a
     * second copy of itself is in a genuinely new situation, and the first
     * version of this hid exactly that.
     */
    private val headSkipLogged = ConcurrentHashMap.newKeySet<String>()

    /**
     * How many times each track's whole-track pass has been refused for
     * decoding short. Counted rather than flagged so a rendition still filling
     * in its holes gets a few more chances, while one that is genuinely
     * truncated stops being re-decoded on every tick.
     */
    private val shortDecodes = ConcurrentHashMap<String, Int>()

    /** Tracks already looked for on disk this session; see [restoreOnce]. */
    private val restoreAttempted = ConcurrentHashMap.newKeySet<String>()

    /**
     * Reuses a full head BeatThis grid computed during [analyzeHead] when
     * whole-track [analyze] runs on the exact same rendition moments later,
     * saving a duplicate BeatThis inference without affecting accuracy.
     */
    private class CachedHeadGrid(
        val renditionKey: String,
        val grid: BeatTracker.Grid,
        val start: Double,
        val seconds: Double,
    )

    private val cachedHeadGrids = ConcurrentHashMap<String, CachedHeadGrid>()

    init {
        // Strictly toggle-gated: releasing ONNX sessions immediately when
        // AutoMix is turned off or the engine is removed guarantees zero
        // resident model memory while idle, and re-installing invalidates
        // Basic-DSP cached entries so the next track uses the neural engine.
        sourceResolutionScope.launch {
            AppSettings.smartFadeEnabled.collect { enabled ->
                if (!enabled) releaseModels()
            }
        }
        sourceResolutionScope.launch {
            var lastRev = AutomixEngineManager.revision.value
            AutomixEngineManager.revision.collect { rev ->
                if (rev != lastRev) {
                    lastRev = rev
                    releaseModels()
                    results.clear()
                    provisional.clear()
                    restoreAttempted.clear()
                    cachedHeadGrids.clear()
                }
            }
        }
    }

    /** Results that survive the process, so a track is measured once and stays measured. */
    private val store = AnalysisStore { context.filesDir }

    /**
     * Cache keys of renditions that decoded short despite the cache calling them
     * complete. Keyed by rendition rather than by track, because the point is to
     * send the next attempt at the *same* track to a different copy of it.
     */
    private val badRenditions = ConcurrentHashMap.newKeySet<String>()

    /**
     * Cache keys already put through the whole-track pass, whatever came of it.
     *
     * What reopens a track that was written off: a copy of it nobody has read
     * yet. Without this the write-off is final for the session, and a rendition
     * that arrives seconds later — a quality upgrade, or the head fetch the
     * analyzer itself asked for — is never looked at. Measured, a track was
     * given up on at 22:09:24 and its `#hifi` copy finished downloading at
     * 22:09:41.
     */
    private val triedRenditions = ConcurrentHashMap.newKeySet<String>()

    /**
     * How many times each rendition has been thrown off disk for being
     * undecodable, so a clean slate stays a one-off.
     *
     * The refetch that follows a discard is not guaranteed to be any better —
     * a source can serve the same broken file twice — and without a bound the
     * two halves feed each other: refuse, delete, refetch, refuse, delete, on a
     * 250ms tick, spending the listener's data in a loop. One clean-slate retry
     * is enough for the case this exists for, which is an entry spliced from two
     * different encodings and unrecoverable only because nothing would ever
     * overwrite it.
     */
    private val discarded = ConcurrentHashMap<String, Int>()

    private fun discardsOf(key: String): Int = discarded[key] ?: 0

    /**
     * Strictly tracks the active (current + next) track pair so rapid queue
     * skips never build an unbounded analysis backlog that starves the
     * upcoming transition.
     */
    private val activePairLock = Any()
    @Volatile private var activeTrack0: String? = null
    @Volatile private var activeTrack1: String? = null

    private fun touchActiveTrack(trackId: String) {
        if (trackId == activeTrack0 || trackId == activeTrack1) return
        synchronized(activePairLock) {
            if (trackId == activeTrack0 || trackId == activeTrack1) return
            activeTrack1 = activeTrack0
            activeTrack0 = trackId
        }
    }

    private fun isActiveTrack(trackId: String): Boolean =
        trackId == activeTrack0 || trackId == activeTrack1

    private fun shouldAbortFor(trackId: String, deadlineMs: Long = Long.MAX_VALUE): Boolean =
        stopped || !isActiveTrack(trackId) || SystemClock.elapsedRealtime() > deadlineMs

    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "ame-smart-analysis").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY - 1
        }
    }

    private fun submitTask(task: () -> Unit): Boolean {
        if (released || executor.isShutdown) return false
        return try {
            executor.execute(task)
            true
        } catch (_: RejectedExecutionException) {
            false
        }
    }

    private fun safeQueryParam(uri: Uri, key: String): String? =
        runCatching { uri.getQueryParameter(key) }.getOrNull()

    /** Keeps in-memory analysis cache bounded across long listening sessions; disk store holds the rest. */
    private fun pruneInMemoryState() {
        if (results.size <= MAX_IN_MEMORY_RESULTS) return
        val keep0 = activeTrack0
        val keep1 = activeTrack1
        var removed = 0
        val toDrop = results.size - (MAX_IN_MEMORY_RESULTS * 3 / 4)
        for (key in results.keys) {
            if (removed >= toDrop) break
            if (key == keep0 || key == keep1 || key in running) continue
            if (results.remove(key) != null) {
                provisional.remove(key)
                restoreAttempted.remove(key)
                shortDecodes.remove(key)
                removed++
            }
        }
    }

    /**
     * What is known about [trackId] right now: never a computation, never a
     * block. Returns an empty analysis for anything not yet finished, which
     * [assessTransitionTier] reads as no evidence rather than as a failure.
     */
    fun analysisFor(trackId: String): TrackAnalysis = results[trackId] ?: TrackAnalysis(trackId = trackId)

    /**
     * Looks [trackId] up on disk, once, off the playback thread.
     *
     * Deliberately not folded into [analysisFor], which is called several times
     * per tick from the playback thread and must never touch the filesystem.
     * The result lands in [results] a tick or two later, which is immaterial
     * against the seconds a real analysis takes — and against the alternative,
     * which is not having it at all.
     */
    private fun restoreOnce(trackId: String) {
        if (results.containsKey(trackId) && trackId !in provisional) return
        // The set doubles as the once-guard: add() is true only for the first
        // caller, so a track with nothing stored is looked for once per session
        // rather than on every tick.
        if (!restoreAttempted.add(trackId)) return
        val submitted = submitTask {
            if (released) return@submitTask
            val stored = store.load(trackId) ?: return@submitTask
            Log.d(TAG, "Restored analysis for $trackId: bpm=${stored.bpm} conf=${stored.beatConfidence}")
            val existing = results[trackId]
            if (existing == null || trackId in provisional) {
                results[trackId] = stored
                provisional.remove(trackId)
                shortDecodes.remove(trackId)
                pruneInMemoryState()
            }
        }
        if (!submitted) {
            restoreAttempted.remove(trackId)
        }
    }

    /** True once [trackId] has a result, including a failure. Nothing more will arrive. */
    fun isAnalysed(trackId: String): Boolean = results.containsKey(trackId)

    /**
     * True while a decode and inference for [trackId] is actually in flight.
     *
     * Distinct from "not analysed": a track waiting on bytes and a track being
     * worked on right now are the same absence of a result, and the difference
     * is the difference between something being wrong and something simply
     * taking the several seconds it takes.
     */
    fun isAnalysing(trackId: String): Boolean = trackId in running

    /**
     * Queues [trackId] (playing at [uri]) for analysis if it is not already
     * done or in flight. Cheap to call repeatedly; callers re-request as
     * caching progresses.
     *
     * Runs in up to two passes, because waiting for a full cache is what kept
     * the *incoming* track of every transition unanalysed. A track only
     * finishes downloading once it is already playing, so the whole-track pass
     * lands in time to describe a track's own mix-out and never in time to
     * describe its entry — which is the half the listener hears at the moment
     * of the blend.
     *
     * So a track with enough of a head on disk gets [analyzeHead] first: beat
     * grid only, over the opening window, which is all the incoming side is
     * read for. That result is provisional and is replaced by the whole-track
     * [analyze] as soon as the remaining bytes arrive.
     *
     * None of that applies to a track playing off the device, which goes
     * straight to [analyze] on the first tick that reaches it — there is nothing
     * to wait for and nothing to escalate through. See [LocalAudioSource] for
     * why that needed saying at all.
     */
    fun request(trackId: String, uri: Uri, durationSeconds: Double) {
        if (trackId.isBlank()) return
        // Before anything else this would spend: [analysisUriFor] alone can put
        // a catalogue match on the network for a track the party will never
        // mix. See [stopped].
        if (stopped) return
        touchActiveTrack(trackId)
        if (trackId in running) return
        // Refuse extreme-length tracks (podcasts, DJ sets) up front so they
        // degrade cleanly to standard crossfade instead of risking OOM.
        if (durationSeconds.isFinite() && durationSeconds > MAX_ANALYSABLE_DURATION_SECONDS) {
            results.putIfAbsent(trackId, empty(trackId, durationSeconds))
            return
        }
        // A track measured in an earlier session costs nothing to restore, so
        // only the work below waits for the phone to cool.
        if (overheated) {
            restoreOnce(trackId)
            return
        }
        val analysisUri = analysisUriFor(trackId, uri) ?: return

        // Only the canonical YouTube rendition of this recording will do, not
        // the source substitute the player happens to be on: see
        // [chooseRendition]. Waiting on the live URI is what made analysis
        // arrive after the transition that needed it.
        // Queued before the cache is even consulted, so a track measured in an
        // earlier session short-circuits the whole path rather than being
        // re-earned from audio the cache may since have evicted.
        restoreOnce(trackId)

        // A track playing off the device is not a download in progress. Every
        // byte of it is already there, and none of those bytes are in the cache:
        // local URIs are routed past it rather than written into it a second
        // time. So everything below answers "nothing on disk" for a track that
        // is entirely on disk, and the head fetch that answer falls back to is a
        // no-op for anything without a YouTube id — which is why a local file
        // was never queued for analysis at all. See [LocalAudioSource].
        val local = LocalAudioSource.isLocal(analysisUri)
        val videoId = safeQueryParam(analysisUri, "v")

        // Complete *and* not already written off. A copy that decoded to
        // nothing is not a copy worth routing to: counting it as "fully cached"
        // sent this down the whole-track path on every tick with nothing left
        // for that path to read, and each of those empty passes was then
        // counted as a failed decode.
        //
        // Not asked of a local file, whose bytes the cache has never seen and
        // whose completeness is not a question: it is whole from the first tick.
        val complete = if (local) {
            emptyList()
        } else {
            cache.renditionsOf(analysisUri)
                .filter { AutomixAnalysisSource.isCanonicalYouTubeRendition(videoId, it.key) }
                .filter { it.isComplete && it.key !in badRenditions }
        }
        val usableComplete = local || complete.isNotEmpty()

        val recorded = results[trackId]
        // Two things are worth superseding, and nothing else is. A provisional
        // head result, because replacing it with the whole-track pass is the
        // entire point of it — and a recorded failure, but only once a copy of
        // the track nobody has read yet turns up. Re-deciding a failure against
        // the same renditions that produced it would just spend the decode
        // again for the same answer.
        //
        // A local file is its own single copy, keyed by URI — see [copyToRead] —
        // so a failure there is read once and stays read, which is correct: no
        // second copy of it is ever going to arrive.
        val untried = if (local) {
            analysisUri.toString() !in triedRenditions
        } else {
            complete.any { it.key !in triedRenditions }
        }
        val supersedable = when {
            recorded == null -> false
            trackId in provisional -> usableComplete
            else -> !recorded.isUsable && untried
        }
        if (recorded != null && !supersedable) {
            // One exception to returning empty-handed. A provisional result is a
            // placeholder, not an answer — it says the opening decoded, not that
            // the track is measured — and the thing that supersedes it is bytes.
            // Without this nudge the byte escalation stops at whatever the first
            // successful head happened to cost, nothing else ever asks for the
            // rest, and a queued track reaches its own transition carrying an
            // entry-only estimate: no content end, no mix-out anchor, no vocal
            // mask, which is most of what the outgoing half of a blend reads.
            if (trackId in provisional && !usableComplete) cache.requestAnalysisHead(analysisUri)
            return
        }
        // The strike count belongs to the attempt that was given up on, not to
        // the track for the rest of the session; a reopened track starts level.
        if (recorded != null && !recorded.isUsable) shortDecodes.remove(trackId)
        // One head attempt per track: a partial container that will not parse
        // now is unlikely to parse ten ticks later, and retrying a decode every
        // 250ms would cost more than the analysis it is trying to bring
        // forward. Skipped entirely for a local file, which is `usableComplete`
        // from the first tick: the head pass exists to get ahead of a download,
        // and there is no download to get ahead of.
        val headRendition = if (usableComplete) null else headWorthTrying(trackId, analysisUri, durationSeconds)
        if (!usableComplete && headRendition == null) {
            // Nothing on disk worth decoding, so ask for something. Every other
            // writer either fetches this track's opening too late to matter or
            // never fetches it at all — see [AudioCache.requestAnalysisHead],
            // which is a no-op after the first call and for anything that isn't
            // a YouTube-backed track.
            cache.requestAnalysisHead(analysisUri)
            return
        }
        if (!running.add(trackId)) return

        val submitted = submitTask {
            cancelScheduledModelRelease()
            try {
                // Always stay below UI (nice 0) and audio (nice -16/-19) so
                // ONNX/FFTs never cause frame drops or audio buffer underruns.
                Process.setThreadPriority(
                    when (AppSettings.automixPerformanceMode.value) {
                        AutomixPerformanceMode.EFFICIENT -> Process.THREAD_PRIORITY_BACKGROUND
                        AutomixPerformanceMode.BALANCED -> Process.THREAD_PRIORITY_DEFAULT + 6
                        AutomixPerformanceMode.PERFORMANCE -> Process.THREAD_PRIORITY_DEFAULT + 4
                    },
                )
                // [restoreOnce] queues onto this same single-threaded executor,
                // so a stored result for this track has landed by now if there
                // was one — but the decision to get here was taken a tick
                // earlier, when it had not. Without this check a track measured
                // in an earlier session is restored and then immediately spends
                // seven seconds recomputing the identical numbers. A provisional
                // result is exempt: superseding one is the whole point of it.
                val landed = results[trackId]
                if (landed != null && landed.isUsable && trackId !in provisional) return@submitTask
                // Drop stale tasks immediately when a party started, release()
                // ran, or the user skipped past this track before it reached
                // the head of the single-threaded queue.
                if (shouldAbortFor(trackId)) return@submitTask
                val deadlineMs = SystemClock.elapsedRealtime() + MAX_ANALYSIS_WALL_MS
                if (usableComplete) {
                    val outcome = analyze(trackId, analysisUri, durationSeconds, deadlineMs)
                    val whole = outcome.analysis
                    if (whole != null) {
                        if (whole.isUsable || results[trackId]?.isUsable != true) {
                            results[trackId] = whole
                        }
                        provisional.remove(trackId)
                        shortDecodes.remove(trackId)
                        pruneInMemoryState()
                        // Only the whole-track pass is persisted. A head result
                        // is missing everything past its window — the outro, the
                        // mix-out anchor, the energy curve — and storing one
                        // would freeze a deliberately partial answer in place of
                        // the complete one that supersedes it minutes later.
                        if (whole.isUsable) {
                            store.save(trackId, whole)
                            restoreAttempted.add(trackId)
                        }
                    } else if (outcome.decodedShort &&
                        shortDecodes.merge(trackId, 1, Int::plus)!! >= MAX_SHORT_DECODE_ATTEMPTS
                    ) {
                        // Bounded, so a container that is genuinely truncated
                        // isn't re-decoded on every tick for the rest of the
                        // session. Always clear [provisional] so a kept head
                        // result stops re-triggering whole-track retries forever.
                        Log.w(TAG, "Giving up on $trackId after $MAX_SHORT_DECODE_ATTEMPTS short decodes")
                        val hadUsableProvisional = trackId in provisional && results[trackId]?.isUsable == true
                        provisional.remove(trackId)
                        if (!hadUsableProvisional) {
                            results[trackId] = TrackAnalysis(
                                status = TrackAnalysis.STATUS_READY,
                                trackId = trackId,
                                duration = durationSeconds,
                            )
                        }
                        pruneInMemoryState()
                    }
                } else {
                    // Marked before it is published, so a reader on the playback
                    // thread can never see a provisional result that is not
                    // flagged as one.
                    analyzeHead(trackId, analysisUri, durationSeconds, headRendition!!, deadlineMs)?.let { head ->
                        if (!shouldAbortFor(trackId) && results[trackId]?.isUsable != true) {
                            provisional.add(trackId)
                            results[trackId] = head
                            pruneInMemoryState()
                        }
                    }
                }
            } catch (error: Throwable) {
                // Throwable, not Exception: decode leans on MediaCodec, and an
                // OOM or a codec-level Error uncaught on a pool thread that is
                // nobody's parent takes the whole app down for work whose
                // entire failure mode is meant to be "this track goes
                // unanalysed".
                Log.w(TAG, "Analysis of $trackId failed", error)
                // A failed head pass records nothing: the whole-track pass reads
                // a different, complete file and deserves its own attempt.
                // [headWorthTrying] has already made sure the head is not tried
                // twice, so this cannot spin.
                if (usableComplete && !shouldAbortFor(trackId)) {
                    // Keep any usable provisional head result rather than
                    // overwriting it with an empty entry, while clearing the
                    // provisional flag so it stops retrying.
                    val hadUsable = results[trackId]?.isUsable == true
                    provisional.remove(trackId)
                    if (!hadUsable) {
                        results[trackId] = TrackAnalysis(
                            status = TrackAnalysis.STATUS_READY,
                            trackId = trackId,
                            duration = durationSeconds,
                        )
                    }
                    pruneInMemoryState()
                }
            } finally {
                running.remove(trackId)
                if (released || !AppSettings.smartFadeEnabled.value) {
                    releaseModels()
                } else if (running.isEmpty()) {
                    scheduleIdleModelRelease()
                }
            }
        }
        if (!submitted) {
            running.remove(trackId)
        }
    }

    /**
     * Whether enough of [uri]'s head is on disk to be worth a decode, claiming
     * the attempt if so.
     *
     * The byte threshold is derived from the rendition's own average bitrate
     * where the duration is known, because "30 seconds of audio" is a wildly
     * different number of bytes at 96 kbps and at lossless.
     * [HEAD_BYTES_MARGIN] covers the container header and the fact that a
     * track's opening is rarely at its own average bitrate.
     *
     * Where the duration isn't known — which is the common case, since callers
     * request analysis before anything has read the container — the estimate is
     * unavailable and [MIN_HEAD_BYTES] stands in. That is about 30 s of a
     * typical stream but only a few seconds of lossless, so a single attempt
     * gated on it would be spent on too little audio for exactly the tracks
     * that carry the most bytes per second.
     *
     * Hence retrying on growth rather than attempting once: an attempt is
     * allowed again only when the cached prefix has [HEAD_RETRY_GROWTH]-fold
     * grown since the last one. A track therefore gets a handful of tries
     * spread across its download instead of either one try or one per tick.
     */
    private fun headWorthTrying(
        trackId: String,
        uri: Uri,
        durationSeconds: Double,
    ): AudioCache.Rendition? {
        // Across every rendition of the recording, not just the one the player
        // happens to be on. The same track can be part-downloaded under a
        // sibling cache key, and the live URI's own copy is frequently the one
        // holding nothing — a track that reported six megabytes cached twenty
        // minutes earlier reported zero here, because the question was being
        // asked of the wrong copy of it.
        val videoId = safeQueryParam(uri, "v")
        val candidate = cache.renditionsOf(uri)
            .filter { AutomixAnalysisSource.isCanonicalYouTubeRendition(videoId, it.key) }
            .filter { it.cachedPrefix > 0L && it.key !in badRenditions }
            // The growth guard, applied as a filter rather than to the winner.
            // Applied afterwards it did not skip a copy, it ended the search: the
            // single best candidate was chosen, refused for not having grown, and
            // the second-best — frequently the one that would have worked — was
            // never reached. A track therefore got exactly one head attempt ever,
            // against whichever copy of it happened to rank highest at the time.
            .filter { rendition ->
                val previous = headAttempts[rendition.key] ?: return@filter true
                rendition.cachedPrefix >= previous * HEAD_RETRY_GROWTH
            }
            // Most *audio*, not most bytes: renditions differ in bitrate, so the
            // largest prefix is not necessarily the longest playable head.
            .maxByOrNull { headSecondsOf(it, durationSeconds) }
            ?: return null

        val prefix = candidate.cachedPrefix
        val total = candidate.contentLength
        val needed = if (durationSeconds.isFinite() && durationSeconds > MIN_HEAD_SECONDS && total > 0) {
            val bytesPerSecond = total / durationSeconds
            // Sized to [MIN_HEAD_SECONDS] — the shortest decode [analyzeHead]
            // will accept — not to the model's full window. Gating on the full
            // window meant demanding two and a half times the input the analysis
            // would actually settle for: a lossless rendition needs nine
            // megabytes on disk for thirty seconds of audio, and a track sitting
            // at six was refused outright despite holding twice what was needed
            // to produce a result. Whatever *is* cached still gets decoded — the
            // read simply runs out — so a larger prefix is used when there is
            // one, and [HEAD_RETRY_GROWTH] comes back for a better look as the
            // rest arrives.
            (MIN_HEAD_SECONDS * bytesPerSecond * HEAD_BYTES_MARGIN).toLong()
                .coerceAtLeast(MIN_HEAD_BYTES)
                .coerceAtMost(total)
        } else {
            MIN_HEAD_BYTES
        }
        if (prefix < needed) {
            // Once per track, not per tick: a head pass that never fires is
            // invisible otherwise, which is exactly how the first version of
            // this shipped doing nothing at all.
            if (headSkipLogged.add("$trackId@${candidate.key}")) {
                Log.d(
                    TAG,
                    "Head pass for $trackId waiting: ${prefix / 1024}kB cached of " +
                        "${needed / 1024}kB needed (rendition ${candidate.key})",
                )
            }
            return null
        }

        headAttempts[candidate.key] = prefix
        return candidate
    }

    /**
     * Roughly how many seconds of audio a rendition's cached prefix holds.
     *
     * The ranking this feeds used to be `cachedPrefix / contentLength`, which
     * answers zero whenever the length is unknown — and the length is unknown
     * for precisely the entry that matters most, the head
     * [AudioCache.requestAnalysisHead] just fetched, because a bounded request
     * gets a bounded answer. A megabyte of freshly downloaded opening therefore
     * scored below a sibling holding eight unusable kilobytes, and the analyzer
     * spent its one attempt on the wrong copy.
     *
     * [ASSUMED_BYTES_PER_SECOND] stands in where the length still isn't known.
     * It only has to be the right order of magnitude: this decides which copy to
     * read first, not whether the result is trusted.
     */
    private fun headSecondsOf(rendition: AudioCache.Rendition, durationSeconds: Double): Double =
        if (rendition.contentLength > 0 && durationSeconds.isFinite() && durationSeconds > 0) {
            rendition.cachedPrefix * durationSeconds / rendition.contentLength
        } else {
            rendition.cachedPrefix / ASSUMED_BYTES_PER_SECOND
        }

    /**
     * The opening window only: a beat grid, and nothing that would need the rest
     * of the file.
     *
     * Runs [TrackFeatures] over the head, but copies across only the fields
     * that describe an *entry*: where the file starts making sound, the pickup,
     * the end of the intro, and the mix-in candidates. Those are all measured
     * within the opening seconds, so a head-only pass measures them exactly as
     * a whole-track pass would.
     *
     * Everything that describes the rest of the track is dropped on the floor —
     * content end, outro, mix-out anchors, the energy curve. Over a 30 s head
     * that pass does not fail, it answers confidently about a track that is
     * mostly missing, and the planner has no way to tell the difference. Left at
     * their defaults they read as "no evidence": [contentEndTime] falls back to
     * the real duration and the mix-out list ranks as empty.
     *
     * The energy curve is dropped for the same reason even though it is
     * genuinely measured here: the policy indexes the vocal mask against it and
     * counts audible seconds from it, and a curve that stops at 30 s would have
     * this track's *outgoing* half scored against a window it does not cover.
     * A vocal mask therefore cannot come from this pass either, and waits for
     * the whole-track one.
     */
    private fun analyzeHead(
        trackId: String,
        uri: Uri,
        durationSeconds: Double,
        rendition: AudioCache.Rendition,
        deadlineMs: Long,
    ): TrackAnalysis? {
        fun openSource(): MediaDataSource? = cache.renditionDataSource(uri, rendition)

        // Same guard the whole-track pass applies, for the same reason: a
        // sibling rendition can be a different cut, and a beat grid borrowed
        // across that would put every anchor seconds out. Skipped for the
        // player's own copy, which is the track by definition. A header that
        // will not parse yet is not held against the rendition — more bytes may
        // well fix it — but a length that genuinely disagrees is.
        val expected = durationSeconds.takeIf { it.isFinite() && it > 0 }
        if (expected != null && rendition.key != cache.cacheKeyOf(uri)) {
            val length = openSource()?.use(AudioDecoder::containerDurationSeconds)
            if (length == null || length <= 0) {
                // Logged rather than returned quietly. This is the likeliest way
                // for a head pass to do nothing — a partial container the
                // extractor will not read a duration out of — and while it was
                // silent the whole path looked like it had never run.
                Log.d(TAG, "Head rendition ${rendition.key} for $trackId has no readable duration yet")
                return null
            }
            if (abs(length - expected) > RENDITION_DURATION_TOLERANCE) {
                Log.d(
                    TAG,
                    "Head rendition ${rendition.key} rejected for $trackId: " +
                        "${"%.1f".format(Locale.ROOT, length)}s against ${"%.1f".format(Locale.ROOT, expected)}s expected",
                )
                badRenditions.add(rendition.key)
                return null
            }
        }

        if (shouldAbortFor(trackId, deadlineMs)) return null
        val window = BeatTracker.WINDOW_SECONDS
        val head = region(
            openSource = ::openSource,
            startSeconds = 0.0,
            endSeconds = window,
            features = null,
            deriveFeatures = true,
            abort = { shouldAbortFor(trackId, deadlineMs) },
        )
            ?: run {
                // An abandoned decode comes back the same way a broken one
                // does, and only one of the two is worth a warning: see
                // [stopped]. Nothing is recorded either way — the caller
                // publishes only a non-null result — so the track is simply
                // left unmeasured, which is what it is.
                if (shouldAbortFor(trackId, deadlineMs)) return null
                Log.d(TAG, "Head pass for $trackId could not decode rendition ${rendition.key}")
                return null
            }
        // What was decoded, not what was asked for: the source stops where the
        // cache does. A tempo read off a few seconds is not a weaker measurement
        // than one read off thirty, it is a different and much more credulous
        // one, and the planner cannot see the difference — so it is refused here
        // and the next attempt gets more of the file.
        if (head.seconds < MIN_HEAD_SECONDS) {
            Log.d(TAG, "Head pass for $trackId decoded only ${"%.1f".format(Locale.ROOT, head.seconds)}s; too short")
            return null
        }
        val grid = head.grid
        val entry = head.features
        if (grid == null && entry == null) {
            Log.d(TAG, "Head pass for $trackId produced nothing usable")
            return null
        }

        if (grid != null && head.seconds >= REUSABLE_HEAD_SECONDS) {
            if (cachedHeadGrids.size >= MAX_CACHED_HEAD_GRIDS) cachedHeadGrids.clear()
            cachedHeadGrids[trackId] = CachedHeadGrid(
                renditionKey = rendition.key,
                grid = grid,
                start = head.start,
                seconds = head.seconds,
            )
        }

        Log.d(
            TAG,
            "Analysed head of $trackId: bpm=${grid?.bpm ?: entry?.bpm} " +
                "conf=${grid?.beatConfidence ?: entry?.beatConfidence} " +
                "audibleStart=${entry?.audibleStartTime} pickup=${entry?.pickupTime} " +
                "introEnd=${entry?.introEndTime} mixInCandidates=${entry?.mixInCandidates?.size ?: 0} " +
                "over ${"%.1f".format(Locale.ROOT, head.seconds)}s",
        )

        return TrackAnalysis(
            status = TrackAnalysis.STATUS_READY,
            trackId = trackId,
            duration = durationSeconds,
            bpm = grid?.bpm ?: entry?.bpm ?: 0.0,
            beatInterval = grid?.beatInterval ?: entry?.beatInterval ?: 0.0,
            beatConfidence = grid?.beatConfidence ?: entry?.beatConfidence ?: 0.0,
            downbeats = grid?.downbeats ?: entry?.downbeats.orEmpty(),
            firstBeat = grid?.firstBeat ?: entry?.firstBeat ?: 0.0,
            key = entry?.key.orEmpty(),
            keyConfidence = entry?.keyConfidence ?: 0.0,
            audibleStartTime = entry?.audibleStartTime,
            pickupTime = entry?.pickupTime,
            introEndTime = entry?.introEndTime ?: 0.0,
            mixInTime = entry?.mixInTime ?: 0.0,
            mixInCandidates = entry?.mixInCandidates.orEmpty(),
            headBeats = grid?.let { BeatSide(it.beats, it.downbeats, it.bpm, it.beatConfidence) },
        )
    }

    /**
     * Picks which rendition of [uri]'s recording to analyse: the lightest one
     * that is both complete and the same cut as the track being played.
     *
     * A recording can be on disk two or three times over — the Opus stream
     * YouTube served, a substituted source's copy, a later quality upgrade — and
     * they hold the same music, so an analysis of any of them describes all of
     * them. Analysing the smallest is not merely cheaper: it is the one that
     * finished downloading first, and a lossless upgrade can take most of a
     * track's play time to arrive. Waiting for it is why analysis was landing
     * seconds *after* the transition it was meant to inform.
     *
     * The duration check is what makes the sharing safe. A `#alt` rendition
     * comes from an entirely different source and may be a different cut —
     * a radio edit, a version with a longer intro — and a beat grid borrowed
     * across that difference would put every downbeat and both mix anchors
     * seconds out. Comparing container durations catches exactly that, and
     * costs a header parse per candidate.
     */
    private fun chooseRendition(
        trackId: String,
        uri: Uri,
        durationSeconds: Double,
    ): AudioCache.Rendition? {
        val videoId = safeQueryParam(uri, "v")
        val complete = cache.renditionsOf(uri)
            .filter { AutomixAnalysisSource.isCanonicalYouTubeRendition(videoId, it.key) }
            .filter { it.isComplete && it.key !in badRenditions }
        if (complete.isEmpty()) return null

        val expected = durationSeconds.takeIf { it.isFinite() && it > 0 }
        // Without a length to check a sibling against, sharing would be a guess,
        // so only the rendition actually being played can be trusted.
        if (expected == null) {
            val own = cache.cacheKeyOf(uri)
            complete.firstOrNull { it.key == own }?.let { return it }
            // Nothing to cross-check against — but one copy is not ambiguous
            // either, and refusing it outright is a dead end rather than a
            // safeguard. [cacheKeyOf] answers with whichever rendition the key
            // factory resolves to *now*, which with substitution on is the `#alt`
            // entry; the copy actually on disk is routinely the plain one, so
            // this asked for a rendition that did not exist and returned null on
            // every tick, silently, for as long as the track stayed queued.
            //
            // The risk the duration check exists to catch is borrowing a beat
            // grid across two different cuts of a song. That needs two copies to
            // choose wrongly between. With exactly one there is no choice being
            // made, and the worst case degrades from "never analysed" to "a grid
            // measured off the only audio we have".
            return complete.singleOrNull()?.also {
                Log.d(
                    TAG,
                    "Analysing $trackId from its only cached rendition ${it.key}; " +
                        "no duration to check it against",
                )
            }
        }

        for (candidate in complete) {
            val length = cache.renditionDataSource(uri, candidate)
                .use(AudioDecoder::containerDurationSeconds)
            if (length == null || length <= 0) {
                // Every candidate here is complete, so no more bytes are coming
                // to make the header readable: remembered for the reason below.
                badRenditions.add(candidate.key)
                continue
            }
            if (abs(length - expected) > RENDITION_DURATION_TOLERANCE) {
                Log.d(
                    TAG,
                    "Rendition ${candidate.key} rejected for $trackId: " +
                        "${"%.1f".format(Locale.ROOT, length)}s against ${"%.1f".format(Locale.ROOT, expected)}s expected",
                )
                // Remembered, as the head pass remembers its own rejections. A
                // cut that is the wrong length now is the wrong length on the
                // next tick too, and while it counted as complete [request]
                // queued a pass on every one of them — reopening and parsing the
                // same file four times a second for as long as the track played.
                badRenditions.add(candidate.key)
                continue
            }
            if (candidate.key != cache.cacheKeyOf(uri)) {
                Log.d(
                    TAG,
                    "Analysing $trackId from lighter rendition ${candidate.key} " +
                        "(${candidate.contentLength / 1024}kB)",
                )
            }
            return candidate
        }
        return null
    }

    /**
     * Where a whole-track pass reads its audio from, and the identity the retry
     * bookkeeping keys off.
     *
     * Two kinds of copy exist and they are not interchangeable. A **cached
     * rendition** is one of several copies of a streamed recording: chosen
     * between by [chooseRendition], cross-checked for being the same cut, and —
     * when it turns out undecodable — thrown off disk so a clean one can replace
     * it. A **local file** is the track itself: exactly one of it, complete from
     * the moment it exists, nothing to choose between, and not ours to delete.
     *
     * [rendition] is what tells the two apart. Null means the audio is a file on
     * the device, which is why the blame-and-discard half of [structure] is
     * conditional on it rather than on a flag.
     */
    private class Copy(
        val key: String,
        val rendition: AudioCache.Rendition?,
        val open: () -> MediaDataSource?,
    )

    /**
     * Which copy of [trackId]'s audio to read, or null when there isn't a usable
     * one yet.
     *
     * A local URI short-circuits the entire rendition search: none of what that
     * search decides between applies to a file the user already has, and asking
     * the cache about one only ever produced the empty answer that kept Automix
     * from analysing local tracks at all. The URI stands in as the cache key,
     * which is what [request]'s `untried` check reads so a file that will not
     * decode is not re-decoded on every tick for the rest of the session.
     */
    private fun copyToRead(trackId: String, uri: Uri, durationSeconds: Double): Copy? {
        if (LocalAudioSource.isLocal(uri)) {
            return Copy(key = uri.toString(), rendition = null) { LocalAudioSource.open(resolver, uri) }
        }
        val rendition = chooseRendition(trackId, uri, durationSeconds) ?: return null
        return Copy(key = rendition.key, rendition = rendition) { cache.renditionDataSource(uri, rendition) }
    }

    /**
     * Source-backed playback URIs (JioSaavn, module/lossless, etc.) carry the
     * same title/artist/runtime matching hints as a YouTube item. Resolve that
     * identity once, then keep playback on its original URI while analysis
     * fills and reads the separately pinned YouTube Opus entry.
     */
    private fun analysisUriFor(trackId: String, playbackUri: Uri): Uri? {
        if (safeQueryParam(playbackUri, "v") != null || playbackUri.authority != "source") return playbackUri
        // Never for a row picked from the Addons search: that would put a
        // YouTube search and its Opus on the network under a track whose whole
        // point is not being YouTube. Left unmeasured, as a party leaves every
        // track — see [SourceResolver.MIX_PARAM].
        if (SourceResolver.isPickedAddonRow(playbackUri)) return null
        sourceAnalysisUris[trackId]?.let { return it }
        if (trackId in sourceResolutionAttempted) return null
        if (!sourceResolutions.add(trackId)) return null
        val target = SourceResolver.targetIn(playbackUri)
        sourceResolutionScope.launch {
            try {
                val match = withTimeoutOrNull(SOURCE_MATCH_TIMEOUT_MS) { findYouTubeMatch(target) }
                if (match != null) {
                    sourceAnalysisUris[trackId] = Uri.parse(AutomixAnalysisSource.opusUri(match.videoId))
                    Log.d(TAG, "Automix analysis for $trackId will use YouTube Opus ${match.videoId}")
                } else {
                    Log.d(TAG, "No YouTube match for Automix analysis of $trackId")
                }
            } catch (error: Throwable) {
                Log.d(TAG, "YouTube match failed for Automix analysis of $trackId: ${error.message}")
            } finally {
                sourceResolutionAttempted.add(trackId)
                sourceResolutions.remove(trackId)
            }
        }
        return null
    }

    private suspend fun findYouTubeMatch(target: TrackMatcher.Target): com.abhishek.ame.music.data.model.Song? {
        if (target.title.isBlank()) return null
        for (query in TrackMatcher.queries(target)) {
            val candidates = YtMusicRepository.search(query, SearchFilter.SONGS)
                .getOrNull()
                ?.filterIsInstance<SearchResult.Track>()
                ?.map { it.song }
                .orEmpty()
            TrackMatcher.best(candidates, target)?.let { return it }
        }
        return null
    }

    /**
     * What a whole-track pass came back with.
     *
     * [decodedShort] is the difference between "this copy is broken, strike it"
     * and "there was no copy to read", which the caller counts very differently:
     * three strikes writes a track off for the session. Conflating the two spent
     * all three in 922ms on a track whose only complete copy had just been
     * rejected — the following two attempts decoded nothing because there was
     * nothing left to decode, and were counted as though they had tried.
     */
    private class WholeTrack(val analysis: TrackAnalysis?, val decodedShort: Boolean = false)

    /**
     * What Pass 1 came back with.
     *
     * [decodedShort] has to survive the return rather than collapsing into a null [features]: it is
     * the same distinction [WholeTrack.decodedShort] draws, between a broken copy and no copy, and
     * only one of the two is a strike.
     */
    private class Structural(
        val features: TrackFeatures.Features?,
        val decodedShort: Boolean = false,
    )

    /**
     * Decodes the whole track and reduces it to DSP features.
     *
     * A method rather than a block in [analyze] for a reason that is about memory, not tidiness —
     * see the call site. Everything it decodes is dead by the time it returns, and returning is
     * what makes that true of the heap as well as of the program.
     */
    private class ResampledMono(val samples: FloatArray?, val decodedShort: Boolean = false)

    /**
     * Separate stack frame from [structure] so the full-rate decoded mono PCM
     * buffer (up to ~35 MB) becomes eligible for GC before [TrackFeatures.analyze]
     * allocates its FFT and onset buffers.
     */
    private fun decodeAndResampleMono(
        trackId: String,
        uri: Uri,
        copy: Copy,
        effectiveDuration: Double,
        abort: () -> Boolean,
    ): ResampledMono {
        val structRate = TrackFeatures.sampleRate
        val decoded = copy.open()?.use { AudioDecoder.decodeRegion(it, 0.0, effectiveDuration, abort) }
            ?: return ResampledMono(null)
        if (abort()) return ResampledMono(null)
        val (pcm, _) = decoded

        // A decode that stops early is indistinguishable, downstream, from a
        // track that simply goes quiet: [TrackFeatures] is handed the
        // container's full duration alongside a short buffer, reads the
        // difference as trailing silence, and puts the mix-out anchor where the
        // bytes ran out. Nothing about the result looks wrong — it is a complete
        // analysis with a plausible contentEnd — and the audible symptom is the
        // track being faded out minutes early. Refused outright rather than
        // published, because a missing analysis degrades to a plain crossfade
        // while a confidently wrong one does not degrade at all.
        val decodedSeconds = if (pcm.sampleRate > 0) pcm.samples.size / pcm.sampleRate else 0.0
        if (decodedSeconds < effectiveDuration * MIN_DECODED_FRACTION) {
            Log.w(
                TAG,
                "Analysis of $trackId refused: ${copy.key} decoded " +
                    "${"%.1f".format(Locale.ROOT, decodedSeconds)}s of a " +
                    "${"%.1f".format(Locale.ROOT, effectiveDuration)}s " +
                    // The two causes are different enough to be worth naming. A
                    // cached rendition stops at the first hole read-ahead left in
                    // it; a file on the device has no holes, so a short decode
                    // there means the container itself is truncated or damaged.
                    if (copy.rendition != null) "container — cached with holes?" else "container — truncated file?",
            )
            // Both halves of this are about *renditions*, so both are conditional
            // on there being one. A local file has no sibling copy to be routed to
            // instead and is not ours to delete either way; the three-strike count
            // in [request] is the whole bound there, and it is enough, because a
            // file on disk that decodes short will decode short again.
            copy.rendition?.let { rendition ->
                // Remembered, so the retry reaches for a *different* rendition. This
                // is the whole reason the lightest one is only a preference: a
                // rendition the cache index calls complete can still decode short if
                // it was written badly, and without this the retries would pick the
                // same broken copy three times over and give up on a track whose
                // heavier rendition would have analysed perfectly well.
                badRenditions.add(rendition.key)
                // And thrown off disk, not merely remembered. A file the cache calls
                // complete and the decoder gives up on partway is not going to
                // improve: nothing else will ever write to it, because as far as the
                // cache is concerned it is finished. Remembering it only helps for as
                // long as this process lives — a restart clears the set, the same
                // bytes are read again, and the same seconds are spent reaching the
                // same conclusion. Deleting it is what lets a clean copy be fetched.
                // Skipped for whatever the player is reading from; see
                // [AudioCache.discardBadRendition].
                if (rendition.isComplete && discardsOf(rendition.key) < MAX_RENDITION_DISCARDS &&
                    cache.discardBadRendition(uri, rendition.key)
                ) {
                    // Every memory of that copy goes with the bytes. Deleting the
                    // file and then still refusing its key is the worst of both: the
                    // clean copy [AudioCache.requestAnalysisHead] fetches in its place
                    // is filtered straight back out by [badRenditions], the track is
                    // written off for the session anyway, and the download was spent
                    // on nothing. The strike count goes too — the next attempt reads
                    // genuinely different bytes, so it starts level.
                    discarded.merge(rendition.key, 1, Int::plus)
                    badRenditions.remove(rendition.key)
                    triedRenditions.remove(rendition.key)
                    shortDecodes.remove(trackId)
                }
            }
            return ResampledMono(null, decodedShort = true)
        }

        val samples = if (abs(pcm.sampleRate - structRate) > 1.0) {
            TrackFeatures.resample(pcm.samples, pcm.sampleRate, structRate) ?: return ResampledMono(null)
        } else {
            pcm.samples
        }
        return ResampledMono(samples)
    }

    private fun structure(
        trackId: String,
        uri: Uri,
        copy: Copy,
        effectiveDuration: Double,
        abort: () -> Boolean,
    ): Structural {
        val mono = decodeAndResampleMono(trackId, uri, copy, effectiveDuration, abort)
        if (abort()) return Structural(null)
        if (mono.decodedShort) return Structural(null, decodedShort = true)
        val samples = mono.samples ?: return Structural(null)
        return Structural(TrackFeatures.analyze(samples, effectiveDuration))
    }

    /**
     * The whole-track pass. A null [WholeTrack.analysis] means "not now, try
     * again"; see the short-decode guard below, which is the one condition that
     * produces a confident-looking analysis that is wrong by minutes rather than
     * merely absent, and the only one that counts as a strike.
     */
    private fun analyze(
        trackId: String,
        uri: Uri,
        durationSeconds: Double,
        deadlineMs: Long,
    ): WholeTrack {
        val abort = { shouldAbortFor(trackId, deadlineMs) }
        val copy = copyToRead(trackId, uri, durationSeconds) ?: return WholeTrack(null)
        if (abort()) return WholeTrack(null)
        // Recorded before the outcome is known, because what this gates is
        // whether a *written-off* track is worth reopening, and the answer is
        // only ever "yes" for a copy that has not been read yet. Recording it on
        // success alone would leave a failure looking permanently reopenable and
        // re-decode the same file on every tick. Removed again if aborted mid-way.
        triedRenditions.add(copy.key)
        val openSource = copy.open

        var effectiveDuration = durationSeconds
        if (!effectiveDuration.isFinite() || effectiveDuration <= 0) {
            effectiveDuration = openSource()?.use(AudioDecoder::containerDurationSeconds) ?: 0.0
        }
        if (effectiveDuration <= 0 || effectiveDuration > MAX_ANALYSABLE_DURATION_SECONDS) {
            Log.d(TAG, "Skipping $trackId: ${copy.key} duration=${"%.1f".format(Locale.ROOT, effectiveDuration)}s out of bounds")
            return WholeTrack(empty(trackId, effectiveDuration.coerceAtLeast(0.0)))
        }

        // Pass 1 (Phase 1, DSP-only): the analyzer needs the whole track — the energy curve,
        // phrase structure and mix-out anchor all read the tail, not just a window of it — at its
        // own low sample rate, so this is a much smaller decode than a full-rate pass would be.
        val structural = structure(trackId, uri, copy, effectiveDuration, abort)
        // A party started, the user skipped away, or the budget expired while
        // Pass 1 was decoding. Dropped as "no result" rather than as a failure
        // so revisiting the track later measures it cleanly.
        if (abort()) {
            triedRenditions.remove(copy.key)
            return WholeTrack(null)
        }
        if (structural.decodedShort) return WholeTrack(null, decodedShort = true)
        val features = structural.features ?: return WholeTrack(empty(trackId, effectiveDuration))

        // Pass 2 (Phases 2 and 3, models): Beat This! grid and open-unmix vocal mask over
        // the opening and the ending only — decoded in at most 2 stereo passes (head once,
        // tail once sliced in memory into 2 overlapping windows) instead of 5 separate codec
        // opens/seeks. Reuses the head beat grid if [analyzeHead] already computed it on this
        // exact rendition.
        val vocalSpan = modelWindowSeconds()
        val headEnd = minOf(effectiveDuration, BeatTracker.WINDOW_SECONDS)
        val tailSpan = TAIL_MODEL_WINDOWS * vocalSpan - (TAIL_MODEL_WINDOWS - 1) * WINDOW_OVERLAP_SECONDS
        val tailStart = max(0.0, effectiveDuration - tailSpan)
        val cachedHead = cachedHeadGrids.remove(trackId)
            ?.takeIf { it.renditionKey == copy.key && it.seconds >= minOf(REUSABLE_HEAD_SECONDS, effectiveDuration - 1.0) }
        val regions = ArrayList<Region>(3)
        if (effectiveDuration <= tailSpan + 2.0) {
            // Short track: one single stereo decode covers the entire track for both head & tail.
            analyzeSpan(
                openSource = openSource,
                startSeconds = 0.0,
                endSeconds = effectiveDuration,
                windowSpan = vocalSpan,
                features = features,
                reusedGrid = null,
                abort = abort,
                into = regions,
            )
        } else {
            if (abort()) {
                triedRenditions.remove(copy.key)
                return WholeTrack(null)
            }
            // Head: single decode of [0, headEnd] -> 1 Open-Unmix (0..22.2s) + 1 BeatThis (0..29.7s, or reused!).
            analyzeHeadInWholeTrack(
                openSource = openSource,
                headEnd = headEnd,
                features = features,
                reusedHead = cachedHead,
                abort = abort,
            )?.let(regions::add)
            if (abort()) {
                triedRenditions.remove(copy.key)
                return WholeTrack(null)
            }
            // Tail: single decode of [tailStart, effectiveDuration] sliced in memory into 2 overlapping
            // windows so both Open-Unmix and BeatThis cover the full final ~43.5s cleanly.
            analyzeSpan(
                openSource = openSource,
                startSeconds = tailStart,
                endSeconds = effectiveDuration,
                windowSpan = vocalSpan,
                features = features,
                reusedGrid = null,
                abort = abort,
                into = regions,
            )
        }
        if (abort()) {
            triedRenditions.remove(copy.key)
            return WholeTrack(null)
        }

        val beats = seamBeats(regions)
        val headSide = beatSide(regions, beats, 0.0, headEnd)
        val tailSide = beatSide(regions, beats, tailStart, effectiveDuration)
        val headGrid = headSide?.toGrid()
        val tailGrid = tailSide?.toGrid()

        // The tail governs where the outgoing track is mixed out, so it takes precedence; the
        // head is what a track uses when it is the *incoming* side of a different transition.
        val leading = tailGrid ?: headGrid

        Log.d(
            TAG,
            "Analysed $trackId: bpm=${leading?.bpm ?: features.bpm} " +
                "conf=${leading?.beatConfidence ?: features.beatConfidence} " +
                "key=${features.key} contentEnd=${features.contentEndTime} " +
                "mixOutCandidates=${features.mixOutCandidates.size} " +
                "grid=${if (leading != null) "model" else "dsp"} " +
                "beats=${headGrid?.beats?.size ?: 0}+${tailGrid?.beats?.size ?: 0} " +
                "downbeats=${headGrid?.downbeats?.size ?: 0}+${tailGrid?.downbeats?.size ?: 0} " +
                "vocalMask=${if (regions.any { it.vocalMask != null }) "model" else "dsp"} " +
                "windows=${regions.size} vocalWindows=${regions.count { it.vocalWindow != null }}",
        )

        val resolvedContentEnd = features.contentEndTime.takeIf { it > 0 } ?: effectiveDuration
        val mergedVocalMask = mergeMasks(features.energyCurve.size, regions.mapNotNull { it.vocalMask })
            ?: features.vocalActivityMask.map(::heuristicVocalOnModelScale)
        val collectedVocalWindows = regions.mapNotNull { it.vocalWindow }
        val collectedLevelWindows = regions.mapNotNull { it.levelWindow }
        val ending = assessEndingSalience(
            duration = effectiveDuration,
            contentEnd = resolvedContentEnd,
            energyCurve = features.energyCurve,
            vocalActivityMask = mergedVocalMask,
            vocalWindows = collectedVocalWindows,
            levelWindows = collectedLevelWindows,
        )
        Log.d(
            TAG,
            "ending $trackId: profile=${ending.profile} floor=${"%.1f".format(Locale.ROOT, ending.protectedTailEndTime)}s " +
                "salience=${"%.2f".format(Locale.ROOT, ending.tailSalience)} contentEnd=${"%.1f".format(Locale.ROOT, resolvedContentEnd)}s",
        )
        return WholeTrack(
                TrackAnalysis(
                    status = TrackAnalysis.STATUS_READY,
                    trackId = trackId,
                    duration = effectiveDuration,
                    contentEndTime = resolvedContentEnd,
                    bpm = leading?.bpm ?: features.bpm,
                beatInterval = leading?.beatInterval ?: features.beatInterval,
                beatConfidence = leading?.beatConfidence ?: features.beatConfidence,
                downbeats = (headGrid?.downbeats.orEmpty() + tailGrid?.downbeats.orEmpty())
                    .ifEmpty { features.downbeats }
                    .sorted(),
                firstBeat = headGrid?.firstBeat ?: features.firstBeat,
                phraseBoundaries = features.phraseBoundaries,
                key = features.key,
                keyConfidence = features.keyConfidence,
                audibleStartTime = features.audibleStartTime,
                pickupTime = features.pickupTime,
                introEndTime = features.introEndTime,
                outroStartTime = features.outroStartTime,
                mixInTime = features.mixInTime,
                mixOutTime = features.mixOutTime,
                mixInCandidates = features.mixInCandidates,
                mixOutCandidates = features.mixOutCandidates,
                energyCurve = features.energyCurve,
                lowEnergyCurve = features.lowEnergyCurve,
                // The model's mask where it ran, the DSP heuristic's where it didn't. Falling back to
                // the heuristic rather than to nothing matters because the policy reads an
                // absent mask and a neutral one identically — as "no evidence" — so a failed model
                // pass would otherwise silently discard the estimate Phase 1 already had.
                vocalActivityMask = mergedVocalMask,
                vocalProbability = features.vocalProbability,
                headBeats = headSide,
                tailBeats = tailSide,
                vocalWindows = collectedVocalWindows,
                levelWindows = collectedLevelWindows,
                protectedTailEndTime = ending.protectedTailEndTime,
                tailSalience = ending.tailSalience,
                endingProfile = ending.profile,
            ),
        )
    }

    /**
     * Everything a decoded region contributes, once its audio has been let go
     * of. [seconds] is what was actually decoded, which for a partially cached
     * file is not what was asked for.
     */
    private class Region(
        val grid: BeatTracker.Grid?,
        val vocalMask: DoubleArray?,
        val seconds: Double,
        /** Only populated when the caller asked for it; see [region]'s `deriveFeatures`. */
        val features: TrackFeatures.Features? = null,
        /** Where the decode really began (the extractor seeks to a sync sample at or before the ask). */
        val start: Double = 0.0,
        /** The vocal model's raw output over this window, for the loop mix's vocal check. */
        val vocalWindow: CurveWindow? = null,
        /** RMS level over this window, for the loop mix's loudness check. */
        val levelWindow: CurveWindow? = null,
    )

    /**
     * Seconds of audio one model window covers: the vocal model's fixed input,
     * which is the shorter of the two models' (the beat model's 1500 frames run
     * to ~30 s). One window is then exactly one inference of each.
     */
    private fun modelWindowSeconds(): Double =
        if (VocalSpectrogram.available) {
            (VocalTracker.FIXED_FRAMES - 2) * VocalSpectrogram.hop / VocalSpectrogram.sampleRate
        } else {
            BeatTracker.WINDOW_SECONDS
        }

    /**
     * The windows the models run over: [HEAD_MODEL_WINDOWS] from the start and
     * [TAIL_MODEL_WINDOWS] up to the end, each [span] long and overlapping its
     * neighbour by [WINDOW_OVERLAP_SECONDS] so the beat at a seam is seen from
     * both sides. A short track, where the two spans meet, is covered once.
     */
    private fun modelWindows(headEnd: Double, tailStart: Double, duration: Double, span: Double): List<Pair<Double, Double>> {
        val spans = if (tailStart <= headEnd) {
            listOf(0.0 to duration)
        } else {
            listOf(0.0 to headEnd, tailStart to duration)
        }
        val windows = ArrayList<Pair<Double, Double>>()
        for ((from, to) in spans) {
            val length = to - from
            if (length < 1.0) continue
            if (length <= span) {
                windows += from to to
                continue
            }
            // As few windows as cover the span with at least the overlap between
            // neighbours, spread evenly from its start to its end.
            val count = ceil((length - WINDOW_OVERLAP_SECONDS) / (span - WINDOW_OVERLAP_SECONDS) - 1e-6).toInt()
            val stride = (length - span) / (count - 1)
            for (index in 0 until count) {
                val start = from + index * stride
                windows += start to minOf(to, start + span)
            }
        }
        return windows
    }

    /**
     * Decodes `[0, headEnd]` stereo once: runs Open-Unmix over the opening vocal
     * window and either reuses [reusedHead]'s already-computed BeatThis grid or
     * runs BeatThis once over the full `[0, headEnd]` opening.
     */
    private fun analyzeHeadInWholeTrack(
        openSource: () -> MediaDataSource?,
        headEnd: Double,
        features: TrackFeatures.Features,
        reusedHead: CachedHeadGrid?,
        abort: () -> Boolean,
    ): Region? {
        val decodeTo = if (reusedHead != null) {
            minOf(headEnd, modelWindowSeconds() + 0.25)
        } else {
            headEnd
        }
        val stage = decodeAndExtractStereo(
            openSource = openSource,
            startSeconds = 0.0,
            endSeconds = decodeTo,
            needVocalsAndLevel = true,
            deriveFeatures = false,
            needBeatInput = reusedHead == null,
            abort = abort,
        ) ?: return null
        if (abort()) return null
        val grid = reusedHead?.grid ?: stage.forModel?.let { tracker.track(it, offsetSeconds = stage.actualStart) }
        if (abort()) return null
        return Region(
            grid = grid,
            vocalMask = stage.vocalValues?.let { vocalMask(it, features, stage.actualStart) },
            seconds = max(stage.seconds, reusedHead?.seconds ?: 0.0),
            features = null,
            start = if (reusedHead != null) reusedHead.start else stage.actualStart,
            vocalWindow = stage.vocalValues?.let { CurveWindow(stage.actualStart, VocalSpectrogram.frameRate, it) },
            levelWindow = stage.levelWindow,
        )
    }

    /**
     * Decodes `[startSeconds, endSeconds]` stereo in ONE codec pass, then slices
     * it in-memory into overlapping [windowSpan]-second windows so neither
     * MediaExtractor nor MediaCodec is opened multiple times for the tail.
     */
    private fun analyzeSpan(
        openSource: () -> MediaDataSource?,
        startSeconds: Double,
        endSeconds: Double,
        windowSpan: Double,
        features: TrackFeatures.Features,
        reusedGrid: BeatTracker.Grid?,
        abort: () -> Boolean,
        into: MutableList<Region>,
    ) {
        val decoded = openSource()?.use { AudioDecoder.decodeRegionStereo(it, startSeconds, endSeconds, abort) }
            ?: run {
                if (!abort()) Log.d(TAG, "Span [$startSeconds, $endSeconds) would not open")
                return
            }
        if (abort()) return
        val (stereo, actualStart) = decoded
        val totalFrames = minOf(stereo.left.size, stereo.right.size)
        val rate = stereo.sampleRate
        if (rate <= 0.0 || totalFrames < rate) {
            Log.d(TAG, "Span [$startSeconds, $endSeconds) decoded $totalFrames frames; too few")
            return
        }
        val totalSeconds = totalFrames / rate
        val subRanges = ArrayList<Pair<Int, Int>>(2)
        if (totalSeconds <= windowSpan + 0.25) {
            subRanges += 0 to totalFrames
        } else {
            val count = ceil((totalSeconds - WINDOW_OVERLAP_SECONDS) / (windowSpan - WINDOW_OVERLAP_SECONDS) - 1e-6)
                .toInt().coerceAtLeast(2)
            val strideSec = (totalSeconds - windowSpan) / (count - 1)
            for (idx in 0 until count) {
                val sSec = idx * strideSec
                val eSec = minOf(totalSeconds, sSec + windowSpan)
                val sFrame = (sSec * rate).toInt().coerceIn(0, totalFrames - 1)
                val eFrame = (eSec * rate).toInt().coerceIn(sFrame + 1, totalFrames)
                if (eFrame - sFrame >= rate) {
                    subRanges += sFrame to eFrame
                }
            }
        }

        for ((sFrame, eFrame) in subRanges) {
            if (abort()) return
            val sliceStart = actualStart + sFrame / rate
            val sliceFrames = eFrame - sFrame
            val sliceSeconds = sliceFrames / rate
            val subStereo = if (sFrame == 0 && eFrame == totalFrames) {
                stereo
            } else {
                AudioDecoder.StereoPcm(
                    left = stereo.left.copyOfRange(sFrame, eFrame),
                    right = stereo.right.copyOfRange(sFrame, eFrame),
                    sampleRate = rate,
                )
            }
            val levelWin = levelCurve(subStereo, sliceStart, sliceFrames)
            val vocalVals = if (!abort()) vocalValues(subStereo, sliceFrames) else null
            if (abort()) return
            val forModel = if (reusedGrid == null) {
                regionInputs(subStereo, sliceFrames, sliceSeconds, deriveFeatures = false).forModel
            } else {
                null
            }
            if (abort()) return
            val grid = reusedGrid ?: forModel?.let { tracker.track(it, offsetSeconds = sliceStart) }
            if (abort()) return
            into += Region(
                grid = grid,
                vocalMask = vocalVals?.let { vocalMask(it, features, sliceStart) },
                seconds = sliceSeconds,
                features = null,
                start = sliceStart,
                vocalWindow = vocalVals?.let { CurveWindow(sliceStart, VocalSpectrogram.frameRate, it) },
                levelWindow = levelWin,
            )
        }
    }

    /** One beat list across the windows: at each overlap, the earlier window's beats before its midpoint, the later's after, deduplicated at seams. */
    private class Beats(val beats: List<Double>, val downbeats: List<Double>, val confidence: Double)

    private fun seamBeats(regions: List<Region>): Beats {
        val graded = regions.filter { it.grid != null }.sortedBy { it.start }
        if (graded.isEmpty()) return Beats(emptyList(), emptyList(), 0.0)
        val rawBeats = ArrayList<Double>()
        val rawDownbeats = ArrayList<Double>()
        var weighted = 0.0
        var count = 0
        for ((index, region) in graded.withIndex()) {
            val grid = region.grid!!
            val previous = graded.getOrNull(index - 1)
            val next = graded.getOrNull(index + 1)
            val from = previous?.let { (it.start + it.seconds + region.start) / 2 }
                ?.takeIf { it > region.start } ?: Double.NEGATIVE_INFINITY
            val until = next?.let { (region.start + region.seconds + it.start) / 2 }
                ?.takeIf { it < region.start + region.seconds } ?: Double.POSITIVE_INFINITY
            val kept = grid.beats.filter { it >= from && it < until }
            rawBeats += kept
            rawDownbeats += grid.downbeats.filter { it >= from && it < until }
            weighted += grid.beatConfidence * kept.size
            count += kept.size
        }
        val sortedBeats = rawBeats.sorted()
        val roughBpm = BeatTracker.tempoFromBeats(sortedBeats)
        val minBeatGap = if (roughBpm > 0.0) (60.0 / roughBpm) * 0.45 else 0.16
        val cleanBeats = deduplicateCloseTimes(sortedBeats, minBeatGap)
        val cleanDownbeats = deduplicateCloseTimes(rawDownbeats.sorted(), minBeatGap)
            .map { db -> cleanBeats.minByOrNull { abs(it - db) } ?: db }
            .distinct()
            .sorted()
        return Beats(cleanBeats, cleanDownbeats, if (count > 0) weighted / count else 0.0)
    }

    private fun deduplicateCloseTimes(sorted: List<Double>, minGap: Double): List<Double> {
        if (sorted.size < 2) return sorted
        val out = ArrayList<Double>(sorted.size)
        var i = 0
        while (i < sorted.size) {
            var sum = sorted[i]
            var n = 1
            while (i + 1 < sorted.size && sorted[i + 1] - sorted[i] < minGap) {
                i++
                sum += sorted[i]
                n++
            }
            out += sum / n
            i++
        }
        return out
    }

    /**
     * The model's grid over [from]..[to], or null where it found too few beats there.
     *
     * Computes confidence independently for this side from the regions covering
     * `[from, to]` and this side's own beat spacing regularity, so a tight intro
     * never inflates the confidence of a rubato/beatless outro (or vice versa).
     */
    private fun beatSide(regions: List<Region>, all: Beats, from: Double, to: Double): BeatSide? {
        val beats = all.beats.filter { it >= from && it <= to }
        val bpm = BeatTracker.tempoFromBeats(beats)
        if (bpm <= 0) return null
        val interval = 60.0 / bpm
        val gaps = beats.zipWithNext { a, b -> b - a }.filter { it.isFinite() && it > 0.0 }
        val localRegularity = if (gaps.isNotEmpty()) {
            gaps.count { abs(it - interval) <= interval * 0.12 }.toDouble() / gaps.size
        } else {
            0.0
        }
        var regionWeighted = 0.0
        var regionCount = 0
        for (region in regions) {
            val grid = region.grid ?: continue
            val regionEnd = region.start + region.seconds
            if (regionEnd < from || region.start > to) continue
            val inside = grid.beats.count { it >= from && it <= to }
            if (inside > 0) {
                regionWeighted += grid.beatConfidence * inside
                regionCount += inside
            }
        }
        val regionConf = if (regionCount > 0) regionWeighted / regionCount else all.confidence
        // Blend the model's own logit+regularity confidence with this side's
        // post-seam regularity so seam artifacts or drift can't stay hidden.
        val sideConfidence = minOf(0.95, regionConf * (0.45 + 0.55 * localRegularity)).coerceIn(0.0, 0.95)
        return BeatSide(
            beats = beats,
            downbeats = all.downbeats.filter { it >= from && it <= to },
            bpm = bpm,
            confidence = sideConfidence,
        )
    }

    private fun BeatSide.toGrid() = BeatTracker.Grid(
        beats = beats,
        downbeats = downbeats,
        bpm = bpm,
        beatInterval = 60 / bpm,
        firstBeat = beats.firstOrNull() ?: 0.0,
        beatConfidence = confidence,
    )

    private class DecodedRegionStage(
        val actualStart: Double,
        val seconds: Double,
        val forModel: FloatArray?,
        val derived: TrackFeatures.Features?,
        val vocalValues: FloatArray?,
        val levelWindow: CurveWindow?,
    )

    /**
     * Separate stack frame from [region] so the full-rate stereo PCM buffers
     * (~10 MB at 48 kHz) are released as soon as open-unmix, the level curve,
     * and the 22.05 kHz downmix finish — before Beat This! ONNX allocates its
     * inference workspace.
     */
    private fun decodeAndExtractStereo(
        openSource: () -> MediaDataSource?,
        startSeconds: Double,
        endSeconds: Double,
        needVocalsAndLevel: Boolean,
        deriveFeatures: Boolean,
        needBeatInput: Boolean = true,
        abort: () -> Boolean,
    ): DecodedRegionStage? {
        val decoded = openSource()?.use { AudioDecoder.decodeRegionStereo(it, startSeconds, endSeconds, abort) }
            ?: run {
                if (!abort()) Log.d(TAG, "Region [$startSeconds, $endSeconds) would not open")
                return null
            }
        if (abort()) return null
        val (stereo, actualStart) = decoded
        val frameCount = minOf(stereo.left.size, stereo.right.size)
        if (stereo.sampleRate <= 0.0 || frameCount < stereo.sampleRate) {
            Log.d(TAG, "Region [$startSeconds, $endSeconds) decoded $frameCount frames; too few")
            return null
        }

        val seconds = frameCount / stereo.sampleRate
        val levelWindow = if (needVocalsAndLevel) levelCurve(stereo, actualStart, frameCount) else null
        val vocalValues = if (needVocalsAndLevel && !abort()) vocalValues(stereo, frameCount) else null
        if (abort()) return null
        val inputs = if (needBeatInput || deriveFeatures) {
            regionInputs(stereo, frameCount, seconds, deriveFeatures)
        } else {
            RegionInputs(null, null)
        }
        return DecodedRegionStage(
            actualStart = actualStart,
            seconds = seconds,
            forModel = inputs.forModel,
            derived = inputs.derived,
            vocalValues = vocalValues,
            levelWindow = levelWindow,
        )
    }

    /**
     * Decodes one stereo region and runs both models over it, returning only their results.
     *
     * The point of the function boundary is the audio: the stereo buffer, its mono mix and the
     * resampled copies are all local, so they become collectible before Beat This! runs and
     * before this returns.
     *
     * Null, or a null field, means "no model evidence for this window" — a codec that will not
     * configure, a region too short, a missing model — which [analyze] already falls back on.
     *
     * The extractor seeks to a sync sample at or before what was asked for, so the region's real
     * start (not [startSeconds]) is what its beat times must be stated against.
     */
    private fun region(
        openSource: () -> MediaDataSource?,
        startSeconds: Double,
        endSeconds: Double,
        features: TrackFeatures.Features?,
        deriveFeatures: Boolean = false,
        abort: () -> Boolean = { stopped },
    ): Region? {
        val stage = decodeAndExtractStereo(
            openSource = openSource,
            startSeconds = startSeconds,
            endSeconds = endSeconds,
            needVocalsAndLevel = features != null,
            deriveFeatures = deriveFeatures,
            abort = abort,
        ) ?: return null
        if (abort()) return null
        val grid = stage.forModel?.let { tracker.track(it, offsetSeconds = stage.actualStart) }
        if (abort()) return null
        return Region(
            grid = grid,
            vocalMask = if (features != null && stage.vocalValues != null) {
                vocalMask(stage.vocalValues, features, stage.actualStart)
            } else {
                null
            },
            seconds = stage.seconds,
            features = stage.derived,
            start = stage.actualStart,
            vocalWindow = stage.vocalValues?.let { CurveWindow(stage.actualStart, VocalSpectrogram.frameRate, it) },
            levelWindow = stage.levelWindow,
        )
    }

    /**
     * RMS of the stereo mix in frames of 1 / [LEVEL_FRAME_RATE] s, on the
     * [levelFromRms] scale (stored in hundredths, so it has to fit 0..1). Every
     * fourth sample: plenty for a level, and a quarter of the reads.
     */
    private fun levelCurve(
        stereo: AudioDecoder.StereoPcm,
        actualStart: Double,
        frameCount: Int,
    ): CurveWindow? {
        val frame = (stereo.sampleRate / LEVEL_FRAME_RATE).toInt()
        if (frame <= 0) return null
        val count = frameCount / frame
        if (count <= 0) return null
        val values = FloatArray(count)
        for (index in 0 until count) {
            var sum = 0.0
            var n = 0
            var sample = index * frame
            val end = sample + frame
            while (sample < end) {
                val mixed = (stereo.left[sample] + stereo.right[sample]) * 0.5f
                sum += mixed * mixed
                n++
                sample += 4
            }
            values[index] = if (n > 0) levelFromRms(kotlin.math.sqrt(sum / n)).toFloat() else 0f
        }
        return CurveWindow(actualStart, LEVEL_FRAME_RATE, values)
    }

    /** A region's model input, and its DSP features when the caller asked for them. */
    private class RegionInputs(val forModel: FloatArray?, val derived: TrackFeatures.Features?)

    /**
     * Reduces a decoded region to the buffers the models and the DSP actually read.
     *
     * Both come off one full-rate mono downmix, which is why they are made together rather than on
     * demand: that downmix is the largest single allocation in the analysis, and returning is the
     * only way to be rid of it before the models run.
     */
    private fun regionInputs(
        stereo: AudioDecoder.StereoPcm,
        frameCount: Int,
        seconds: Double,
        deriveFeatures: Boolean,
    ): RegionInputs {
        val mono = FloatArray(frameCount) { index -> (stereo.left[index] + stereo.right[index]) * 0.5f }
        val forModel = if (abs(stereo.sampleRate - MelSpectrogram.sampleRate) > 1.0) {
            MelSpectrogram.resample(mono, stereo.sampleRate, MelSpectrogram.sampleRate)
        } else {
            mono
        }

        // Derived here rather than by the caller so the mono buffer is still
        // live: handing it back would keep several megabytes reachable for the
        // rest of the analysis, which is the one thing this function exists to
        // avoid.
        val derived = if (deriveFeatures) {
            val forFeatures = if (abs(stereo.sampleRate - TrackFeatures.sampleRate) > 1.0) {
                TrackFeatures.resample(mono, stereo.sampleRate, TrackFeatures.sampleRate)
            } else {
                mono
            }
            forFeatures?.let { TrackFeatures.analyze(it, seconds) }
        } else {
            null
        }

        return RegionInputs(forModel, derived)
    }

    /**
     * A vocal-presence value for every point on the energy curve, filled only where the model
     * actually ran.
     *
     * The policy indexes the mask against energy-curve sample times and requires the two to be the
     * same length, but the model's window is fixed at about 22 seconds, far less than a track. So
     * the mask is built at full length and filled only over this region.
     *
     * Everywhere else stays at [NEUTRAL_VOCAL]. That is not a guess dressed up as data: it sits
     * below the policy's own VOCAL_ACTIVE_THRESHOLD, so unmeasured material can never trip vocal
     * logic in either direction.
     */
    private fun vocalValues(stereo: AudioDecoder.StereoPcm, frameCount: Int): FloatArray? {
        if (!VocalSpectrogram.available) return null
        // [VocalTracker.track] refuses anything wider than its graph, so a window that came back a
        // little long is trimmed. Two frames of margin absorb the ±1 sample a rate conversion can
        // land on.
        val maxSeconds = (VocalTracker.FIXED_FRAMES - 2) * VocalSpectrogram.hop / VocalSpectrogram.sampleRate
        val maxSamples = (maxSeconds * stereo.sampleRate).toInt().coerceAtMost(frameCount)
        if (maxSamples <= 0) return null
        val left = if (maxSamples < stereo.left.size) stereo.left.copyOf(maxSamples) else stereo.left
        val right = if (maxSamples < stereo.right.size) stereo.right.copyOf(maxSamples) else stereo.right
        return vocals.track(left, right, stereo.sampleRate)
    }

    private fun vocalMask(
        values: FloatArray,
        features: TrackFeatures.Features,
        actualStart: Double,
    ): DoubleArray? {
        val curve = features.energyCurve
        if (curve.isEmpty()) return null

        val mask = DoubleArray(curve.size) { NEUTRAL_VOCAL }
        for (index in curve.indices) {
            val frame = ((curve[index].time - actualStart) * VocalSpectrogram.frameRate).toInt()
            if (frame in values.indices) mask[index] = values[frame].toDouble()
        }
        return mask
    }

    /**
     * Overlays the head and tail masks onto one full-length curve, or null when neither ran —
     * which the caller answers by keeping the DSP heuristic rather than reporting a mask of
     * nothing but [NEUTRAL_VOCAL].
     */
    private fun mergeMasks(size: Int, masks: List<DoubleArray>): List<Double>? {
        if (size <= 0 || masks.isEmpty()) return null
        val merged = DoubleArray(size) { NEUTRAL_VOCAL }
        for (source in masks) {
            for (index in merged.indices) {
                if (index < source.size && source[index] != NEUTRAL_VOCAL) {
                    merged[index] = if (merged[index] == NEUTRAL_VOCAL) {
                        source[index]
                    } else {
                        max(merged[index], source[index])
                    }
                }
            }
        }
        return merged.toList()
    }

    /** Recorded ready-but-empty so a track that cannot be decoded is not retried every tick. */
    private fun empty(trackId: String, durationSeconds: Double) = TrackAnalysis(
        status = TrackAnalysis.STATUS_READY,
        trackId = trackId,
        duration = durationSeconds,
    )

    /**
     * Stereo audio of [fromSeconds]..[toSeconds] of [trackId] at [sampleRate],
     * for a loop mix deck, read off the copy analysis measured (so the deck's
     * loop is cut from the same audio its downbeats were found in). Null for a
     * source-backed track: its analysis reads a matched YouTube recording, not
     * what the player plays, and a deck spliced in from another master would
     * land off the song it takes over from. Blocking — call it off the main
     * thread.
     */
    fun loopRegion(
        trackId: String,
        uri: Uri,
        durationSeconds: Double,
        fromSeconds: Double,
        toSeconds: Double,
        sampleRate: Int,
    ): com.abhishek.ame.music.playback.loopmix.LoopRegion? {
        if (released) return null
        if (safeQueryParam(uri, "v") == null && uri.authority == "source") return null
        val began = SystemClock.elapsedRealtime()
        val copy = runCatching { copyToRead(trackId, uri, durationSeconds) }.getOrNull() ?: return null
        val (stereo, start) = copy.open()?.use { source ->
            AudioDecoder.decodeRegionStereo(source, max(0.0, fromSeconds), toSeconds) { stopped }
        } ?: return null
        if (stereo.left.isEmpty()) return null
        val rate = sampleRate.toDouble()
        val left: FloatArray
        val right: FloatArray
        if (abs(stereo.sampleRate - rate) > 0.5) {
            left = MelSpectrogram.resample(stereo.left, stereo.sampleRate, rate) ?: return null
            right = MelSpectrogram.resample(stereo.right, stereo.sampleRate, rate) ?: return null
        } else {
            left = stereo.left
            right = stereo.right
        }
        Log.d(
            TAG,
            "Loop region $trackId from ${copy.key}: asked ${"%.2f".format(Locale.ROOT, fromSeconds)}s, " +
                "got ${"%.3f".format(Locale.ROOT, start)}s + ${"%.2f".format(Locale.ROOT, left.size / rate)}s " +
                "at ${stereo.sampleRate.toInt()}->$sampleRate Hz in ${SystemClock.elapsedRealtime() - began}ms",
        )
        return com.abhishek.ame.music.playback.loopmix.LoopRegion(left, right, start)
    }

    /**
     * A three-band waveform of [fromSeconds]..[toSeconds] of [trackId], for the
     * Automix popup, read off the same copy analysis measured; null when there
     * is no such copy to read. Blocking — call it off the main thread.
     */
    fun mixWaveform(
        trackId: String,
        uri: Uri,
        durationSeconds: Double,
        fromSeconds: Double,
        toSeconds: Double,
        bins: Int,
    ): MixWaveform.Bands? {
        // Not [analysisUriFor]: that starts a catalogue search, and this only
        // wants whatever analysis already settled on.
        if (released) return null
        val analysisUri = if (safeQueryParam(uri, "v") != null || uri.authority != "source") {
            uri
        } else {
            sourceAnalysisUris[trackId] ?: return null
        }
        val began = SystemClock.elapsedRealtime()
        val copy = runCatching { copyToRead(trackId, analysisUri, durationSeconds) }.getOrNull() ?: return null
        val chosen = SystemClock.elapsedRealtime()
        val bands = copy.open()?.use { source ->
            MixWaveform.build(source, fromSeconds, toSeconds, bins) { stopped }
        }
        Log.d(
            TAG,
            "Mix waveform $trackId: copy ${chosen - began}ms, decode ${SystemClock.elapsedRealtime() - chosen}ms, " +
                "asked ${"%.1f".format(Locale.ROOT, fromSeconds)}s, decoder started " +
                "${bands?.decodedFrom?.let { "%.1f".format(Locale.ROOT, it) } ?: "-"}s",
        )
        return bands
    }

    fun release() {
        released = true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val power = thermalPowerManager
            val listener = thermalListener as? PowerManager.OnThermalStatusChangedListener
            thermalPowerManager = null
            thermalListener = null
            if (power != null && listener != null) {
                runCatching { power.removeThermalStatusListener(listener) }
            }
        }
        executor.shutdownNow()
        runCatching { executor.awaitTermination(250L, TimeUnit.MILLISECONDS) }
        sourceResolutionScope.cancel()
        running.clear()
        sourceAnalysisUris.clear()
        sourceResolutions.clear()
        sourceResolutionAttempted.clear()
        headAttempts.clear()
        headSkipLogged.clear()
        provisional.clear()
        restoreAttempted.clear()
        shortDecodes.clear()
        badRenditions.clear()
        triedRenditions.clear()
        discarded.clear()
        activeTrack0 = null
        activeTrack1 = null
        cachedHeadGrids.clear()
        releaseModels()
    }

    private companion object {
        const val TAG = "AmeTrackAnalyzer"

        /**
         * What an unmeasured instant reads as. Below the policy's VOCAL_ACTIVE_THRESHOLD by
         * design, so absence of measurement is never mistaken for absence of a vocal, or for the
         * presence of one.
         */
        const val NEUTRAL_VOCAL = 0.2

        /** Model windows over the ending (~43.5 s); head runs in a single 29.7s Beat + 22.2s Vocal pass. */
        const val TAIL_MODEL_WINDOWS = 2

        /** Minimum head decode duration required before reusing its BeatThis grid in whole-track analysis. */
        const val REUSABLE_HEAD_SECONDS = 24.0
        const val MAX_CACHED_HEAD_GRIDS = 8

        /** Keep ONNX sessions warm across consecutive tracks, then release native RAM after idle. */
        const val MODEL_IDLE_RELEASE_MS = 45_000L

        /** Overlap between neighbouring model windows, so a beat on a seam is seen from both sides. */
        const val WINDOW_OVERLAP_SECONDS = 1.0

        /**
         * How much more than the average-bitrate estimate of the opening window
         * to insist on before decoding it. Covers the container header and the
         * fact that a track's opening is rarely at its own average bitrate.
         */
        const val HEAD_BYTES_MARGIN = 1.35

        /**
         * Floor under the computed threshold, and the whole requirement when the
         * duration is unknown. Roughly fifteen seconds at 128 kbps — a little
         * over [MIN_HEAD_SECONDS], so it guarantees a parsable container and a
         * usable decode without quietly reinstating the thirty-second demand the
         * bitrate estimate was just lowered away from.
         */
        const val MIN_HEAD_BYTES = 256L * 1024L

        /**
         * How much of the container's stated duration must actually decode
         * before the whole-track pass is trusted. Not 1.0: a decoder legitimately
         * comes up a frame or two short of the container's rounding, and
         * refusing over that would refuse everything.
         */
        const val MIN_DECODED_FRACTION = 0.95

        /** Refusals before a track is written off as truncated rather than still filling in. */
        const val MAX_SHORT_DECODE_ATTEMPTS = 3

        /**
         * Clean-slate retries per rendition. One: a discard is worth doing when
         * the bytes on disk are unrecoverable and nothing would otherwise
         * overwrite them, and worth doing exactly once, because a second identical
         * answer means the source is serving that file rather than the cache
         * having mangled it.
         */
        const val MAX_RENDITION_DISCARDS = 1

        /**
         * How far two renditions' container durations may differ and still count
         * as the same cut. Generous enough for codec padding and the player's own
         * rounding, tight enough that a different edit of the same song — where a
         * borrowed beat grid would be useless — is rejected.
         */
        const val RENDITION_DURATION_TOLERANCE = 1.0

        /**
         * Stand-in bitrate for a rendition whose real length isn't recorded yet,
         * used only to rank copies against each other in [headSecondsOf]. About
         * 160kbps, the middle of what the streams in play here run at.
         */
        const val ASSUMED_BYTES_PER_SECOND = 20_000.0

        /**
         * The least decoded audio a head-only tempo estimate is allowed to rest
         * on. Twelve seconds is around 24 beats at 120 bpm — enough for the
         * grid's own confidence measure to mean something.
         */
        const val MIN_HEAD_SECONDS = 12.0

        /**
         * How much more of the file has to be cached before the head is worth
         * decoding again. Doubling bounds the attempts to a handful over a whole
         * download while still catching up quickly on a high-bitrate rendition
         * whose first attempt covered only a few seconds.
         */
        const val HEAD_RETRY_GROWTH = 2

        /** Tracks longer than 15 minutes degrade to standard crossfade instead of risking OOM. */
        const val MAX_ANALYSABLE_DURATION_SECONDS = 900.0

        /** Hard wall-clock cap per analysis pass so a pathological file cannot monopolize the worker. */
        const val MAX_ANALYSIS_WALL_MS = 45_000L

        /** Timeout for resolving a source-backed track's canonical YouTube match. */
        const val SOURCE_MATCH_TIMEOUT_MS = 8_000L

        /** Maximum in-memory TrackAnalysis entries retained (disk AnalysisStore persists the rest). */
        const val MAX_IN_MEMORY_RESULTS = 256
    }
}
