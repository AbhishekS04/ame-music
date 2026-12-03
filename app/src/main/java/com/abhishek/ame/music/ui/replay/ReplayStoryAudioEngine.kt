package com.abhishek.ame.music.ui.replay

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer
import androidx.media3.decoder.ffmpeg.FfmpegLibrary
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import com.abhishek.ame.music.data.Http
import com.abhishek.ame.music.data.TrackLog
import com.abhishek.ame.music.data.innertube.StreamResolver
import com.abhishek.ame.music.data.model.Song
import com.abhishek.ame.music.data.model.durationMillis
import com.abhishek.ame.music.download.Downloads
import com.abhishek.ame.music.playback.AudioCache
import com.abhishek.ame.music.playback.ChunkedDataSource
import com.abhishek.ame.music.playback.resolvePlaybackUri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private const val PREVIEW_CHUNK_BYTES = 256L * 1024L
private const val PREVIEW_BUFFER_BYTES = 1_500_000
private const val PREVIEW_RESOLVE_TIMEOUT_MS = 6_000L
private const val PREVIEW_PREPARE_TIMEOUT_MS = 5_000L
private const val PREVIEW_CROSSFADE_MS = 700L
private const val PREVIEW_FADE_IN_MS = 320L
private const val PREVIEW_SKIP_DEBOUNCE_MS = 140L
private const val MAX_CHORUS_LOOPS_PER_CHAPTER = 3
private const val TAG = "ReplayAudio"

/**
 * Isolated dual-deck audio-only preview player for Replay Stories.
 *
 * Strictly decoupled from [com.abhishek.ame.music.playback.PlaybackService]: never writes
 * to the main player queue, mini-player, notification, scrobbling, Discord RPC, NerdStats,
 * SourceResolver, or any addon source pipeline. Supports read-only [AudioCache] hits,
 * early header-parse hook seeking, Replay overview pre-buffering, and standby next-chapter
 * pre-buffering for near-instant transitions.
 */
@OptIn(UnstableApi::class)
internal class ReplayStoryAudioEngine(
    context: Context,
    initialOnNoisyOrFocusLoss: () -> Unit = {},
) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @Volatile
    private var onNoisyOrFocusLoss: () -> Unit = initialOnNoisyOrFocusLoss

    private val headersByUri = ConcurrentHashMap<String, Map<String, String>>()
    private val cacheKeysByUri = ConcurrentHashMap<String, String>()

    private val trackSelectorA = buildAudioOnlyTrackSelector(appContext)
    private val trackSelectorB = buildAudioOnlyTrackSelector(appContext)
    private val deckA: ExoPlayer = buildPreviewPlayer(appContext, trackSelectorA)
    private val deckB: ExoPlayer = buildPreviewPlayer(appContext, trackSelectorB)

    private val deckVideoIds = HashMap<ExoPlayer, String>(2)
    private val deckHookMs = HashMap<ExoPlayer, Long>(2)

    private var activeDeck: ExoPlayer = deckA
    private var activeVideoId: String? = null
    private var pendingVideoId: String? = null
    private var activeHookMs: Long = 0L
    private var activeLoopCount: Int = 0
    private var hasPlayedOpeningSlide = false

    private var requestGen: Int = 0
    private var switchJob: Job? = null
    private var standbyPreloadJob: Job? = null
    private var prewarmJob: Job? = null
    private var storyActive: Boolean = false
    private var desiredShouldPlay: Boolean = false
    private var isBackgroundPaused: Boolean = false
    private var hasAudioFocus: Boolean = false
    private var isDucked: Boolean = false
    private var released: Boolean = false

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        if (released) return@OnAudioFocusChangeListener
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS -> {
                hasAudioFocus = false
                isDucked = false
                onNoisyOrFocusLoss()
                pauseAllImmediate(abandonFocus = true)
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                hasAudioFocus = false
                isDucked = false
                pauseAllImmediate(abandonFocus = false)
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                isDucked = true
                if (activeDeck.isPlaying) {
                    activeDeck.volume = 0.25f
                }
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                hasAudioFocus = true
                isDucked = false
                if (desiredShouldPlay && activeVideoId != null && activeDeck.mediaItemCount > 0) {
                    activeDeck.volume = 1f
                    activeDeck.play()
                }
            }
        }
    }

    private val focusRequest: AudioFocusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(
            android.media.AudioAttributes.Builder()
                .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC)
                .build(),
        )
        .setOnAudioFocusChangeListener(focusListener, mainHandler)
        .build()

    private var noisyReceiverRegistered = false
    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY && !released) {
                onNoisyOrFocusLoss()
                pauseAllImmediate(abandonFocus = true)
            }
        }
    }

    init {
        attachLoopAndErrorListener(deckA)
        attachLoopAndErrorListener(deckB)
        registerNoisyReceiver()
    }

    fun setOnNoisyOrFocusLoss(callback: () -> Unit) {
        onNoisyOrFocusLoss = callback
    }

    /**
     * Silently pre-resolves chapter URLs and pre-buffers the first two chapters onto
     * [deckA] and [deckB] while on Replay overview (`playWhenReady = false`, `volume = 0f`,
     * no audio focus request), so opening Replay Stories starts audio immediately.
     */
    fun prewarmForScreen(chapters: List<Song>) {
        if (released || storyActive || chapters.isEmpty()) return
        prewarmJob?.cancel()
        val gen = requestGen
        prewarmJob = scope.launch {
            val netChapters = chapters.filter { song ->
                song.localUri.isNullOrBlank() &&
                    Downloads.saved.value[song.videoId]?.takeUnless(Downloads::isMissingLocalFile) == null &&
                    AudioCache.completeYouTubeLength(song.videoId) == null
            }
            if (netChapters.isNotEmpty()) {
                withContext(Dispatchers.IO) {
                    coroutineScope {
                        netChapters.forEach { song ->
                            launch { runCatching { StreamResolver.resolveFastYouTubePreview(song.videoId) } }
                        }
                    }
                }
            }
            if (released || storyActive || gen != requestGen) return@launch

            val first = chapters.firstOrNull() ?: return@launch
            if (!isDeckReadyFor(deckA, first.videoId)) {
                prepareSongSilently(deckA, first) { !released && !storyActive && gen == requestGen }
            }
            if (released || storyActive || gen != requestGen) return@launch

            val second = chapters.getOrNull(1)?.takeIf { it.videoId != first.videoId } ?: return@launch
            if (!isDeckReadyFor(deckB, second.videoId)) {
                prepareSongSilently(deckB, second) { !released && !storyActive && gen == requestGen }
            }
        }
    }

    /**
     * Synchronizes Replay preview playback with the current chapter song, next-chapter
     * standby preload, and playback gates.
     */
    fun sync(
        song: Song?,
        nextChapterSong: Song?,
        shouldPlay: Boolean,
        keepFocusWhileHeld: Boolean,
        releaseInactiveOnBackground: Boolean,
    ) {
        if (released) return
        storyActive = true
        prewarmJob?.cancel()
        desiredShouldPlay = shouldPlay
        isBackgroundPaused = releaseInactiveOnBackground

        if (!shouldPlay) {
            val samePendingSong = song != null && song.videoId == pendingVideoId
            val keepLoadingWhileHeld = !releaseInactiveOnBackground && samePendingSong && switchJob?.isActive == true
            if (!keepLoadingWhileHeld) {
                switchJob?.cancel()
                pendingVideoId = null
                requestGen++
            }
            standbyPreloadJob?.cancel()
            val keepFocus = keepFocusWhileHeld && !releaseInactiveOnBackground
            pauseAllImmediate(abandonFocus = !keepFocus)
            if (releaseInactiveOnBackground) {
                val standby = standbyOf(activeDeck)
                clearDeckState(standby)
            }
            return
        }

        if (song == null) {
            stopPlayback()
            return
        }

        if (!ensureAudioFocus()) {
            TrackLog.w(TAG, "audio focus not granted for ${song.videoId}")
            pauseAllImmediate(abandonFocus = false)
            return
        }

        // Same chapter song already loaded on activeDeck: resume seamlessly without seeking.
        if (song.videoId == activeVideoId && activeDeck.mediaItemCount > 0 && activeDeck.playbackState != Player.STATE_IDLE) {
            activeDeck.volume = currentTargetVolume()
            if (!activeDeck.isPlaying) {
                activeDeck.play()
            }
            scheduleStandbyPreload(nextChapterSong)
            return
        }

        // Already preparing the exact same chapter song (e.g. brief tap released): keep job alive.
        if (song.videoId == pendingVideoId && switchJob?.isActive == true) {
            return
        }

        val gen = ++requestGen
        pendingVideoId = song.videoId
        val isOpeningSlide = !hasPlayedOpeningSlide
        hasPlayedOpeningSlide = true
        activeLoopCount = 0

        // Cancel any standby preload unless it already matches what the listener just jumped to.
        val readyDeck = findReadyDeckFor(song.videoId)
        if (readyDeck == null) {
            standbyPreloadJob?.cancel()
        }

        switchJob?.cancel()
        switchJob = scope.launch {
            if (!isOpeningSlide && readyDeck == null) {
                delay(PREVIEW_SKIP_DEBOUNCE_MS)
            }
            if (released || gen != requestGen || isBackgroundPaused) return@launch

            val prevDeck = activeDeck
            val prevVideoId = activeVideoId
            val preloadedDeck = findReadyDeckFor(song.videoId)
            val shouldCrossfade = prevVideoId != null &&
                prevVideoId != song.videoId &&
                prevDeck.mediaItemCount > 0 &&
                (prevDeck.isPlaying || prevDeck.playbackState == Player.STATE_READY)

            val targetDeck: ExoPlayer = when {
                preloadedDeck != null && (!shouldCrossfade || preloadedDeck !== prevDeck) -> preloadedDeck
                shouldCrossfade -> standbyOf(prevDeck)
                else -> prevDeck
            }

            if (!shouldCrossfade) {
                val unused = standbyOf(targetDeck)
                if (unused !== targetDeck && nextChapterSong?.videoId != deckVideoIds[unused]) {
                    clearDeckState(unused)
                }
            }

            var adopted = !shouldCrossfade
            try {
                val finalHookMs = if (isDeckReadyFor(targetDeck, song.videoId)) {
                    TrackLog.d(TAG, "instant hit ${song.videoId} on ${if (targetDeck === deckA) "deckA" else "deckB"}")
                    deckHookMs[targetDeck] ?: 0L
                } else {
                    standbyPreloadJob?.cancel()
                    prepareSongSilently(targetDeck, song) { !released && gen == requestGen && !isBackgroundPaused }
                        ?: return@launch
                }

                activeHookMs = finalHookMs

                // If listener is momentarily holding their finger, wait silently until release.
                while (isActive && !released && gen == requestGen && !isBackgroundPaused && !desiredShouldPlay) {
                    delay(16)
                }
                if (!isActive || released || gen != requestGen || !desiredShouldPlay || isBackgroundPaused) {
                    return@launch
                }

                if (!ensureAudioFocus() || released || gen != requestGen || !desiredShouldPlay) {
                    return@launch
                }

                TrackLog.d(TAG, "starting preview ${song.videoId} at hook=${finalHookMs}ms crossfade=$shouldCrossfade")
                if (shouldCrossfade && prevDeck.isPlaying && targetDeck !== prevDeck) {
                    targetDeck.play()
                    val startedAt = System.currentTimeMillis()
                    while (isActive && !targetDeck.isPlaying && System.currentTimeMillis() - startedAt < 500L) {
                        delay(10)
                    }
                    if (!isActive || released || gen != requestGen || !desiredShouldPlay) {
                        return@launch
                    }

                    val fadeStart = System.currentTimeMillis()
                    val targetGain = currentTargetVolume()
                    val prevStartVol = prevDeck.volume.coerceIn(0f, 1f)
                    while (isActive) {
                        if (released || gen != requestGen || !desiredShouldPlay) {
                            return@launch
                        }
                        val progress = ((System.currentTimeMillis() - fadeStart).toFloat() / PREVIEW_CROSSFADE_MS)
                            .coerceIn(0f, 1f)
                        val inGain = sin(progress * (PI / 2.0)).toFloat() * targetGain
                        val outGain = cos(progress * (PI / 2.0)).toFloat() * prevStartVol
                        targetDeck.volume = inGain
                        prevDeck.volume = outGain
                        if (progress >= 1f) break
                        delay(16)
                    }

                    activeDeck = targetDeck
                    activeVideoId = song.videoId
                    if (gen == requestGen) pendingVideoId = null
                    adopted = true
                    targetDeck.volume = currentTargetVolume()
                    clearDeckState(prevDeck)
                } else {
                    activeDeck = targetDeck
                    activeVideoId = song.videoId
                    if (gen == requestGen) pendingVideoId = null
                    adopted = true
                    targetDeck.play()
                    val fadeStart = System.currentTimeMillis()
                    val targetGain = currentTargetVolume()
                    while (isActive) {
                        if (released || gen != requestGen || !desiredShouldPlay) {
                            return@launch
                        }
                        val t = ((System.currentTimeMillis() - fadeStart).toFloat() / PREVIEW_FADE_IN_MS)
                            .coerceIn(0f, 1f)
                        targetDeck.volume = (t * t) * targetGain
                        if (t >= 1f) break
                        delay(16)
                    }
                    targetDeck.volume = currentTargetVolume()
                }

                scheduleStandbyPreload(nextChapterSong)
            } finally {
                if (gen == requestGen && pendingVideoId == song.videoId) {
                    pendingVideoId = null
                }
                if (shouldCrossfade && !adopted && targetDeck !== prevDeck) {
                    clearDeckState(targetDeck)
                    if (!released) {
                        prevDeck.volume = currentTargetVolume()
                    }
                }
            }
        }
    }

    /** Stops audible story playback immediately on Replay Stories close without releasing players. */
    fun stopPlayback() {
        storyActive = false
        desiredShouldPlay = false
        hasPlayedOpeningSlide = false
        requestGen++
        switchJob?.cancel()
        standbyPreloadJob?.cancel()
        prewarmJob?.cancel()
        activeVideoId = null
        pendingVideoId = null
        clearDeckState(deckA)
        clearDeckState(deckB)
        abandonFocus()
    }

    /** Immediately silences and tears down both preview decks and audio focus on exit. */
    fun release() {
        if (released) return
        released = true
        stopPlayback()
        scope.cancel()
        unregisterNoisyReceiver()
        headersByUri.clear()
        cacheKeysByUri.clear()

        mainHandler.post {
            runCatching { deckA.release() }
            runCatching { deckB.release() }
        }
    }

    private fun scheduleStandbyPreload(nextChapterSong: Song?) {
        if (released || !storyActive || !desiredShouldPlay || isBackgroundPaused) return
        nextChapterSong ?: return
        if (nextChapterSong.videoId == activeVideoId) return
        val standby = standbyOf(activeDeck)
        if (isDeckReadyFor(standby, nextChapterSong.videoId)) return
        val gen = requestGen
        standbyPreloadJob?.cancel()
        standbyPreloadJob = scope.launch {
            delay(350)
            if (released || !storyActive || gen != requestGen || isBackgroundPaused || standby !== standbyOf(activeDeck)) {
                return@launch
            }
            prepareSongSilently(standby, nextChapterSong) {
                !released && storyActive && gen == requestGen && !isBackgroundPaused && standby === standbyOf(activeDeck)
            }
        }
    }

    private suspend fun prepareSongSilently(
        deck: ExoPlayer,
        song: Song,
        keepAlive: () -> Boolean,
    ): Long? {
        val tStart = System.currentTimeMillis()
        var candidate = resolveMediaForPreview(song, verifyProbe = false) ?: return null
        if (!keepAlive()) return null
        TrackLog.d(TAG, "resolved ${song.videoId} in ${System.currentTimeMillis() - tStart}ms (local=${candidate.isLocal}, cache=${candidate.isCacheHit})")

        var hookMs = prepareAndSeekHook(deck, song, candidate, keepAlive)
        if (hookMs == null && !candidate.isLocal && keepAlive()) {
            TrackLog.w(TAG, "deck open failed for ${song.videoId}; retrying with probed stream")
            if (candidate.isCacheOnlyUri) {
                cacheKeysByUri.remove(candidate.rawUrl)
            } else {
                StreamResolver.invalidateFastPreviewUrl(song.videoId, candidate.rawUrl)
            }
            candidate = resolveMediaForPreview(song, verifyProbe = true, bypassAudioCache = candidate.isCacheOnlyUri)
                ?: return null
            if (!keepAlive()) return null
            hookMs = prepareAndSeekHook(deck, song, candidate, keepAlive)
        }
        val finalHook = hookMs ?: return null
        deckVideoIds[deck] = song.videoId
        deckHookMs[deck] = finalHook
        TrackLog.d(TAG, "prepared ${song.videoId} in ${System.currentTimeMillis() - tStart}ms at hook=${finalHook}ms")
        return finalHook
    }

    /**
     * Prepares [deck] cleanly at the chorus hook without double-buffering `0:00`:
     * when duration isn't in track metadata, listens during `STATE_BUFFERING` for
     * container timeline duration (~150-300ms on header parse) and seeks immediately
     * before `STATE_READY` completes.
     */
    private suspend fun prepareAndSeekHook(
        deck: ExoPlayer,
        song: Song,
        candidate: PreparedPreview,
        keepAlive: () -> Boolean,
    ): Long? {
        val knownDurationMs = song.durationMillis()
        val initialHookMs = if (knownDurationMs > 0L) replayHighlightStartMs(song) else 0L

        clearDeckState(deck)
        deck.volume = 0f
        deck.playWhenReady = false
        deck.setMediaItem(candidate.item, initialHookMs)
        deck.prepare()

        var soughtFromHeader = knownDurationMs > 0L
        var computedHookMs = initialHookMs
        val deadline = System.currentTimeMillis() + PREVIEW_PREPARE_TIMEOUT_MS
        while (System.currentTimeMillis() < deadline) {
            if (!keepAlive()) return null
            if (!soughtFromHeader) {
                val dur = deck.duration
                if (dur > 0L && dur != C.TIME_UNSET) {
                    soughtFromHeader = true
                    computedHookMs = computeHookMsFromDuration(dur)
                    if (computedHookMs > 0L) {
                        deck.seekTo(computedHookMs)
                    }
                }
            }
            when (deck.playbackState) {
                Player.STATE_READY -> return computedHookMs
                Player.STATE_ENDED -> return null
                Player.STATE_IDLE -> if (deck.playerError != null) return null
            }
            delay(16)
        }
        return if (deck.playbackState == Player.STATE_READY) computedHookMs else null
    }

    private fun clearDeckState(deck: ExoPlayer) {
        deckVideoIds.remove(deck)
        deckHookMs.remove(deck)
        runCatching {
            deck.volume = 0f
            deck.pause()
            deck.stop()
            deck.clearMediaItems()
        }
    }

    private fun isDeckReadyFor(deck: ExoPlayer, videoId: String): Boolean =
        deckVideoIds[deck] == videoId &&
            deck.mediaItemCount > 0 &&
            deck.playbackState == Player.STATE_READY

    private fun findReadyDeckFor(videoId: String): ExoPlayer? = when {
        isDeckReadyFor(activeDeck, videoId) -> activeDeck
        isDeckReadyFor(standbyOf(activeDeck), videoId) -> standbyOf(activeDeck)
        else -> null
    }

    private class PreparedPreview(
        val item: MediaItem,
        val rawUrl: String,
        val isLocal: Boolean,
        val isCacheHit: Boolean,
        val isCacheOnlyUri: Boolean,
    )

    private suspend fun resolveMediaForPreview(
        song: Song,
        verifyProbe: Boolean,
        bypassAudioCache: Boolean = false,
    ): PreparedPreview? {
        val local = song.localUri ?: Downloads.saved.value[song.videoId]?.takeUnless(Downloads::isMissingLocalFile)
        if (!local.isNullOrBlank()) {
            val resolvedLocal = withContext(Dispatchers.IO) {
                resolvePlaybackUri(local, song.localPath)
            }
            val item = MediaItem.Builder()
                .setMediaId(song.videoId)
                .setUri(resolvedLocal)
                .build()
            return PreparedPreview(
                item = item,
                rawUrl = resolvedLocal.toString(),
                isLocal = true,
                isCacheHit = true,
                isCacheOnlyUri = false,
            )
        }

        // Complete YouTube entry already cached in AudioCache -> 2ms local SSD read, 0 network!
        if (!bypassAudioCache && AudioCache.completeYouTubeLength(song.videoId) != null) {
            val cacheUriStr = "ame://replay-cache?v=${song.videoId}"
            val parsedCacheUri = Uri.parse(cacheUriStr)
            cacheKeysByUri[cacheUriStr] = song.videoId
            cacheKeysByUri[parsedCacheUri.toString()] = song.videoId
            val item = MediaItem.Builder()
                .setMediaId(song.videoId)
                .setUri(parsedCacheUri)
                .build()
            return PreparedPreview(
                item = item,
                rawUrl = cacheUriStr,
                isLocal = false,
                isCacheHit = true,
                isCacheOnlyUri = true,
            )
        }

        val resolvedUrl = withContext(Dispatchers.IO) {
            withTimeoutOrNull(PREVIEW_RESOLVE_TIMEOUT_MS) {
                StreamResolver.resolveFastYouTubePreview(song.videoId, verifyProbe = verifyProbe)
            }
        } ?: return null

        val headers = StreamResolver.mediaHeadersFor(resolvedUrl)
        val parsedUri = Uri.parse(resolvedUrl)
        headersByUri[resolvedUrl] = headers
        headersByUri[parsedUri.toString()] = headers

        val clen = resolvedUrl.toHttpUrlOrNull()?.queryParameter("clen")?.toLongOrNull()
        val hasPrefix = !bypassAudioCache && AudioCache.hasMatchingYouTubePrefix(song.videoId, clen)
        if (hasPrefix) {
            cacheKeysByUri[resolvedUrl] = song.videoId
            cacheKeysByUri[parsedUri.toString()] = song.videoId
        }

        val item = MediaItem.Builder()
            .setMediaId(song.videoId)
            .setUri(parsedUri)
            .build()
        return PreparedPreview(
            item = item,
            rawUrl = resolvedUrl,
            isLocal = false,
            isCacheHit = hasPrefix,
            isCacheOnlyUri = false,
        )
    }

    private fun pauseAllImmediate(abandonFocus: Boolean) {
        deckA.pause()
        deckB.pause()
        if (abandonFocus) {
            abandonFocus()
        }
    }

    private fun ensureAudioFocus(): Boolean {
        if (hasAudioFocus) return true
        val am = audioManager ?: return true
        val granted = am.requestAudioFocus(focusRequest) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        hasAudioFocus = granted
        return granted
    }

    private fun abandonFocus() {
        if (hasAudioFocus) {
            runCatching { audioManager?.abandonAudioFocusRequest(focusRequest) }
        }
        hasAudioFocus = false
        isDucked = false
    }

    private fun registerNoisyReceiver() {
        if (noisyReceiverRegistered) return
        runCatching {
            ContextCompat.registerReceiver(
                appContext,
                noisyReceiver,
                IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            noisyReceiverRegistered = true
        }
    }

    private fun unregisterNoisyReceiver() {
        if (!noisyReceiverRegistered) return
        noisyReceiverRegistered = false
        runCatching { appContext.unregisterReceiver(noisyReceiver) }
    }

    private fun attachLoopAndErrorListener(deck: ExoPlayer) {
        deck.addListener(
            object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (released || !storyActive || deck !== activeDeck || !desiredShouldPlay) return
                    if (playbackState == Player.STATE_ENDED) {
                        val dur = deck.duration
                        if (dur >= 15_000L && dur != C.TIME_UNSET && activeLoopCount < MAX_CHORUS_LOOPS_PER_CHAPTER) {
                            activeLoopCount++
                            val loopPos = activeHookMs.coerceIn(0L, (dur - 10_000L).coerceAtLeast(0L))
                            deck.seekTo(loopPos)
                            deck.volume = currentTargetVolume()
                            deck.play()
                        }
                    }
                }

                override fun onPlayerError(error: PlaybackException) {
                    TrackLog.w(TAG, "deck error: ${error.errorCodeName}: ${error.message}")
                    if (released) return
                    clearDeckState(deck)
                    if (deck === activeDeck) {
                        activeVideoId = null
                    }
                }
            },
        )
    }

    private fun currentTargetVolume(): Float = if (isDucked) 0.25f else 1f

    private fun standbyOf(deck: ExoPlayer): ExoPlayer = if (deck === deckA) deckB else deckA

    private fun buildPreviewPlayer(
        context: Context,
        trackSelector: DefaultTrackSelector,
    ): ExoPlayer {
        val httpFactory = OkHttpDataSource.Factory(Http.client)
        val chunkedFactory = ChunkedDataSource.Factory(
            upstream = httpFactory,
            chunkBytes = PREVIEW_CHUNK_BYTES,
            reportRefusal = false,
        )
        val resolvingFactory = ResolvingDataSource.Factory(chunkedFactory) { spec ->
            val key = spec.uri.toString()
            val headers = headersByUri[key] ?: StreamResolver.mediaHeadersFor(key)
            if (headers.isEmpty()) spec else spec.buildUpon().setHttpRequestHeaders(headers).build()
        }
        val readOnlyCacheFactory = AudioCache.readOnlyPreviewCacheFactory(resolvingFactory) { spec ->
            val key = spec.uri.toString()
            cacheKeysByUri[key] ?: "replay_uncached_${key.hashCode()}"
        }
        val dataSourceFactory = DefaultDataSource.Factory(context, readOnlyCacheFactory)

        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(2_500, 12_000, 150, 400)
            .setTargetBufferBytes(PREVIEW_BUFFER_BYTES)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()

        val audioAttrs = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()

        return ExoPlayer.Builder(context, ReplayAudioRenderersFactory(context))
            .setTrackSelector(trackSelector)
            .setLoadControl(loadControl)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
            .setAudioAttributes(audioAttrs, false) // Engine owns single AudioFocusRequest
            .build()
    }
}

@OptIn(UnstableApi::class)
private fun buildAudioOnlyTrackSelector(context: Context): DefaultTrackSelector =
    DefaultTrackSelector(context).apply {
        setParameters(
            buildUponParameters()
                .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true)
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true),
        )
    }

@OptIn(UnstableApi::class)
private class ReplayAudioRenderersFactory(context: Context) : DefaultRenderersFactory(context) {
    override fun buildVideoRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        eventHandler: Handler,
        eventListener: androidx.media3.exoplayer.video.VideoRendererEventListener,
        allowedVideoJoiningTimeMs: Long,
        out: ArrayList<Renderer>,
    ) = Unit

    override fun buildAudioRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        audioSink: AudioSink,
        eventHandler: Handler,
        eventListener: AudioRendererEventListener,
        out: ArrayList<Renderer>,
    ) {
        val safeSelector = MediaCodecSelector { mimeType, requiresSecure, requiresTunneling ->
            if (mimeType == MimeTypes.AUDIO_ALAC && previewFfmpegDecodesAlac) {
                emptyList()
            } else {
                mediaCodecSelector.getDecoderInfos(mimeType, requiresSecure, requiresTunneling)
            }
        }
        super.buildAudioRenderers(
            context,
            extensionRendererMode,
            safeSelector,
            enableDecoderFallback,
            audioSink,
            eventHandler,
            eventListener,
            out,
        )
        out.add(FfmpegAudioRenderer(eventHandler, eventListener, audioSink))
    }
}

@OptIn(UnstableApi::class)
private val previewFfmpegDecodesAlac by lazy { FfmpegLibrary.supportsFormat(MimeTypes.AUDIO_ALAC) }

internal fun computeHookMsFromDuration(durationMs: Long): Long {
    if (durationMs <= 0L || durationMs == C.TIME_UNSET) return 0L
    if (durationMs < 50_000L) {
        return (durationMs * 0.28).toLong().coerceAtMost((durationMs - 12_000L).coerceAtLeast(0L))
    }
    val maxSafeStart = (durationMs - 20_000L).coerceAtLeast(28_000L)
    return (durationMs * 0.30).toLong().coerceIn(28_000L, minOf(52_000L, maxSafeStart))
}
