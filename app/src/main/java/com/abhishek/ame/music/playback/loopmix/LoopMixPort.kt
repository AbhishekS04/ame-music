package com.abhishek.ame.music.playback.loopmix

import androidx.media3.common.C
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * One player's side of the loop mix, inside its audio sink
 * ([com.abhishek.ame.music.playback.audio.PrecisionAudioSink]).
 *
 * **Outgoing** ([armOutgoing]): at the decoded frame where the song reaches its
 * loop start, the sink crosses from the song's own audio to the [LoopMixRenderer]
 * over 25 ms — sample-exact, because both are counted in the same frames — and
 * from then on writes the renderer's mix and stops consuming the song's input.
 * The player keeps playing (its sink always has data), but its song is
 * finished: the mix plays on its AudioTrack until the incoming player takes
 * over and the controller retires this one.
 *
 * **Incoming** ([armIncoming]): the song is silent up to [InArm.handoverUs] and
 * fades in over 25 ms there, while the renderer's incoming deck fades out at
 * the same track position. Before that, frames may be dropped or silence
 * inserted ([requestShift]) to put this player exactly in step with the deck;
 * the sink keeps its own clock continuous through that and reports the true
 * track position back.
 *
 * Written by the controller's thread ([armOutgoing], [armIncoming],
 * [requestShift], [disarm]) and the playback thread (everything else).
 */
class LoopMixPort {

    class OutArm(
        val renderer: LoopMixRenderer,
        /** Track microseconds of the loop start: mix frame 0. */
        val takeoverUs: Long,
        val sampleRate: Int,
        /** The first mix frame the renderer needs to see (its decks' pre-roll). */
        val firstFrame: Long,
    )

    class InArm(
        /** Track microseconds at which this player becomes audible. */
        val handoverUs: Long,
    )

    private val armLock = Any()

    @Volatile var outArm: OutArm? = null
        private set

    @Volatile var inArm: InArm? = null
        private set

    /** Bumped for every arm and disarm, so the sink drops state that belonged to an older one. */
    private val generationCounter = AtomicInteger(0)

    val generation: Int
        get() = generationCounter.get()

    fun armOutgoing(arm: OutArm) {
        synchronized(armLock) {
            inArm = null
            outArm = arm
            resetTransientState()
            generationCounter.incrementAndGet()
        }
    }

    fun armIncoming(arm: InArm) {
        synchronized(armLock) {
            outArm = null
            inArm = arm
            resetTransientState()
            generationCounter.incrementAndGet()
        }
    }

    fun disarm() {
        synchronized(armLock) {
            outArm = null
            inArm = null
            resetTransientState()
            generationCounter.incrementAndGet()
        }
    }

    /**
     * Clears per-mix runtime state when arming or disarming so stale flags or
     * clock readings from a previous mix can never leak into the next mix before
     * the audio thread observes the new [generation].
     *
     * Intentionally leaves [streamOffsetUs], [sampleRate], [channelCount], and
     * [precision] untouched because those describe the sink's ongoing Media3 stream.
     */
    private fun resetTransientState() {
        pendingShift.set(0L)
        tookOver = false
        interrupted = false
        processedUs = C.TIME_UNSET
        spliceCaptured = false
        clearPosition()
    }

    // ---- What the sink publishes ---------------------------------------------------------

    /** The sink's format, as last configured: a loop mix needs linear PCM, stereo. */
    @Volatile var sampleRate: Int = 0
    @Volatile var channelCount: Int = 0
    @Volatile var precision: Boolean = false

    val supportsLoopMix: Boolean get() = precision && channelCount == 2 && sampleRate > 0

    /** The renderer timebase's offset: track µs = presentation µs - this. */
    @Volatile var streamOffsetUs: Long = 0L

    /** True from the block where the outgoing sink switched to the renderer. */
    @Volatile var tookOver: Boolean = false

    /** Set by a flush or a reset: whatever was armed is gone (a seek, a stop). */
    @Volatile var interrupted: Boolean = false

    /**
     * Lock-free seqlock pairing [positionUs] and [positionNanos] with zero
     * audio-thread allocation: odd while the sink is updating the pair, even
     * once both fields match.
     */
    private val positionSeq = AtomicInteger(0)

    /**
     * The last position reading, in track µs, and when it was taken
     * ([System.nanoTime]); the player's own clock, at sub-millisecond
     * resolution, read on every renderer tick.
     */
    @Volatile var positionUs: Long = C.TIME_UNSET
        set(value) {
            positionSeq.set((positionSeq.get() + 1) or 1)
            field = value
        }

    @Volatile var positionNanos: Long = 0L
        set(value) {
            field = value
            positionSeq.set((positionSeq.get() + 1) and 1.inv())
        }

    private fun clearPosition() {
        positionUs = C.TIME_UNSET
        positionNanos = 0L
    }

    /**
     * Where the presented audio is now, in track seconds, extrapolated from the
     * last consistent `(positionUs, positionNanos)` reading. Extrapolation is
     * clamped to [0, [MAX_EXTRAPOLATION_SECONDS]] so a stalled player or clock
     * jitter cannot run the mix timeline ahead of real audio.
     */
    fun presentedSeconds(nowNanos: Long, playing: Boolean): Double? {
        for (attempt in 0 until SEQLOCK_RETRIES) {
            val s1 = positionSeq.get()
            if ((s1 and 1) != 0) {
                Thread.yield()
                continue
            }
            val position = positionUs
            val nanos = positionNanos
            val s2 = positionSeq.get()
            if (s1 == s2) {
                if (position == C.TIME_UNSET) return null
                val elapsed = if (playing) {
                    ((nowNanos - nanos) / 1e9).coerceIn(0.0, MAX_EXTRAPOLATION_SECONDS)
                } else {
                    0.0
                }
                return position / 1e6 + elapsed
            }
        }
        return null
    }

    // ---- The incoming side's alignment ------------------------------------------------------

    /** Frames to drop (positive) or of silence to insert (negative), applied before the handover. */
    val pendingShift = AtomicLong()

    /** The track position the sink has processed up to, µs: a shift lands there, not where it's heard. */
    @Volatile var processedUs: Long = C.TIME_UNSET

    fun requestShift(frames: Long) {
        if (frames == 0L) return
        val maxFrames = sampleRate.takeIf { it > 0 }?.toLong()?.times(MAX_PENDING_SHIFT_SECONDS)
            ?: DEFAULT_MAX_PENDING_SHIFT_FRAMES
        while (true) {
            val cur = pendingShift.get()
            val next = (cur + frames).coerceIn(-maxFrames, maxFrames)
            if (pendingShift.compareAndSet(cur, next)) return
        }
    }

    // ---- The splice, checked ---------------------------------------------------------------

    /**
     * The song's own audio and the renderer's, mono, over the [SPLICE_CAPTURE]
     * frames before mix frame 0 — the same stretch of the same song from two
     * decoders. [spliceLag] says how far apart they really are, which is the
     * one thing that can make the takeover audible.
     */
    val spliceSong = FloatArray(SPLICE_CAPTURE)
    val spliceDeck = FloatArray(SPLICE_CAPTURE)
    @Volatile var spliceCaptured = false

    fun resetSplice() {
        spliceCaptured = false
        spliceSong.fill(0f)
        spliceDeck.fill(0f)
    }

    /**
     * The lag (frames, positive: the deck late) at which the deck's pre-roll
     * best matches the song it takes over from, and the correlation there.
     * Null before the capture, if the port was re-armed mid-read, or for silence.
     */
    fun spliceLag(maxLag: Int = 960): Pair<Int, Double>? {
        val gen = generation
        if (!spliceCaptured) return null
        val songSnap = spliceSong.copyOf()
        val deckSnap = spliceDeck.copyOf()
        if (!spliceCaptured || generation != gen) return null

        val safeMaxLag = maxLag.coerceIn(0, SPLICE_CAPTURE - 1)
        var best = 0
        var bestScore = Double.NEGATIVE_INFINITY
        var bestNorm = 0.0
        for (lag in -safeMaxLag..safeMaxLag) {
            var dot = 0.0
            var song = 0.0
            var deck = 0.0
            val from = maxOf(0, -lag)
            val to = minOf(SPLICE_CAPTURE, SPLICE_CAPTURE - lag)
            for (i in from until to) {
                val a = songSnap[i].toDouble()
                val b = deckSnap[i + lag].toDouble()
                dot += a * b
                song += a * a
                deck += b * b
            }
            val norm = kotlin.math.sqrt(song * deck)
            if (norm > 0 && dot / norm > bestScore) {
                bestScore = dot / norm
                best = lag
                bestNorm = norm
            }
        }
        return if (bestNorm > 0) best to bestScore else null
    }

    companion object {
        const val SPLICE_CAPTURE = 8192
        private const val SEQLOCK_RETRIES = 4
        private const val MAX_EXTRAPOLATION_SECONDS = 0.5
        private const val MAX_PENDING_SHIFT_SECONDS = 20L
        private const val DEFAULT_MAX_PENDING_SHIFT_FRAMES = 48_000L * MAX_PENDING_SHIFT_SECONDS
    }
}
