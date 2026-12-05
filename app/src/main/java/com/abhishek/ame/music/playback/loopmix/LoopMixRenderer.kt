package com.abhishek.ame.music.playback.loopmix

import android.util.Log
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * The native loop-mix renderer (native/loopmix/): two Signalsmith Stretch
 * decks, each a decoded region of one song, looped on whole bars and following
 * the mix's tempo ramp beat by beat, mixed to one stereo stream.
 *
 * Built and filled on a worker thread; after [prepare] only [render] (the
 * playback thread, inside the outgoing sink) and the small setters touch it.
 *
 * Lifecycle safety:
 * - Native destruction is guarded by a lock-free atomic reference count so
 *   [close] can be called from any thread at any time (pause, seek, skip,
 *   release) without ever blocking the main thread, double-freeing the C++
 *   handle, or freeing it while the audio thread is inside [nativeRender].
 * - If [render] runs after [close] has been requested, the destination slice
 *   is explicitly zero-filled so the sink never replays stale scratch audio.
 */
class LoopMixRenderer(val sampleRate: Int) : AutoCloseable {

    private val nativeHandle = AtomicLong(
        if (available && sampleRate in MIN_SAMPLE_RATE..MAX_SAMPLE_RATE) {
            nativeCreate(sampleRate)
        } else {
            0L
        },
    )

    /**
     * Packed lock-free lifecycle state:
     * - Bit 31 ([CLOSED_FLAG]): set once [close] is invoked; blocks new JNI calls.
     * - Bits 0..30 ([REF_MASK]): count of in-flight JNI calls borrowing [nativeHandle].
     * Whichever thread transitions this to exactly [CLOSED_FLAG] destroys the native instance.
     */
    private val state = AtomicInteger(0)

    val isValid: Boolean
        get() = nativeHandle.get() != 0L && (state.get() and CLOSED_FLAG) == 0

    /** One deck: the region (planar, at [sampleRate]), its loop, and its beat knots. */
    class DeckSetup(
        val left: FloatArray,
        val right: FloatArray,
        /** Track seconds of sample 0. */
        val regionStart: Double,
        /** Loop bounds in region samples. */
        val loopStart: Long,
        val loopEnd: Long,
        /** Unwrapped region-sample position at which the loop lets go; huge for never. */
        val releaseAt: Double,
        /** Mix frames (0 = t0) and the unwrapped region-sample position heard at each. */
        val knotFrames: DoubleArray,
        val knotPositions: DoubleArray,
        /** After the last knot: carry on at rate 1 (true) or stop. */
        val runOn: Boolean,
        /** Mix seconds after which the deck renders nothing. */
        val stopAt: Double,
        val preroll: Double,
        val level: Float,
    )

    fun setDeck(index: Int, deck: DeckSetup) {
        if (index != OUT && index != IN) return
        if (deck.left.isEmpty() || deck.right.isEmpty()) return
        withHandle(Unit) { handle ->
            nativeSetDeck(
                handle, index, deck.left, deck.right, deck.regionStart, deck.loopStart, deck.loopEnd, deck.releaseAt,
                deck.knotFrames, deck.knotPositions, deck.runOn, deck.stopAt, deck.preroll, deck.level,
            )
        }
    }

    /** Automation over mix seconds: [KIND_GAIN] (linear), [KIND_LOW_DB] (250 Hz shelf), [KIND_HIGH_PASS_HZ]. */
    fun setEnvelope(index: Int, kind: Int, times: DoubleArray, values: FloatArray, exponential: Boolean = false) {
        if (index != OUT && index != IN) return
        if (kind !in KIND_GAIN..KIND_HIGH_PASS_HZ) return
        withHandle(Unit) { handle ->
            nativeSetEnvelope(handle, index, kind, times, values, exponential)
        }
    }

    fun prepare() {
        withHandle(Unit) { handle -> nativePrepare(handle) }
    }

    /** The earliest mix frame anything renders at; negative, before t0. */
    fun firstFrame(): Long = withHandle(0L) { handle -> nativeFirstFrame(handle) }

    /**
     * Renders [frames] stereo frames from mix frame [frame] into [interleaved] at frame [offset].
     * Zero-fills the target slice if the renderer has been closed or is invalid so callers never
     * mix stale scratch samples during an abort race.
     */
    fun render(frame: Long, interleaved: FloatArray, offset: Int, frames: Int) {
        if (frames <= 0 || offset < 0) return
        val startIdx = offset.toLong() * 2L
        val endIdx = startIdx + frames.toLong() * 2L
        if (endIdx > interleaved.size.toLong()) return

        val rendered = withHandle(false) { handle ->
            nativeRender(handle, frame, interleaved, offset, frames)
            true
        }
        if (!rendered) {
            interleaved.fill(0f, startIdx.toInt(), endIdx.toInt())
        }
    }

    /** Fade [index] out over 25 ms once it plays track second [trackSeconds] after its release. */
    fun setFadeOut(index: Int, trackSeconds: Double) {
        if (index != OUT && index != IN) return
        withHandle(Unit) { handle -> nativeSetFadeOut(handle, index, trackSeconds) }
    }

    /** Track seconds [index] played at the end of the last rendered block. */
    fun heard(index: Int): Double {
        if (index != OUT && index != IN) return 0.0
        return withHandle(0.0) { handle -> nativeHeard(handle, index) }
    }

    override fun close() {
        while (true) {
            val cur = state.get()
            if ((cur and CLOSED_FLAG) != 0) return
            if (state.compareAndSet(cur, cur or CLOSED_FLAG)) {
                if ((cur and REF_MASK) == 0) {
                    destroyOnce()
                }
                return
            }
        }
    }

    private inline fun <T> withHandle(fallback: T, block: (Long) -> T): T {
        while (true) {
            val cur = state.get()
            if ((cur and CLOSED_FLAG) != 0) return fallback
            if ((cur and REF_MASK) == REF_MASK) return fallback
            if (state.compareAndSet(cur, cur + 1)) break
        }
        return try {
            val h = nativeHandle.get()
            if (h == 0L) fallback else block(h)
        } finally {
            if (state.decrementAndGet() == CLOSED_FLAG) {
                destroyOnce()
            }
        }
    }

    private fun destroyOnce() {
        val h = nativeHandle.getAndSet(0L)
        if (h != 0L) {
            nativeDestroy(h)
        }
    }

    companion object {
        const val OUT = 0
        const val IN = 1
        const val KIND_GAIN = 0
        const val KIND_LOW_DB = 1
        const val KIND_HIGH_PASS_HZ = 2

        private const val CLOSED_FLAG = Int.MIN_VALUE
        private const val REF_MASK = Int.MAX_VALUE
        private const val MIN_SAMPLE_RATE = 8_000
        private const val MAX_SAMPLE_RATE = 384_000

        val available: Boolean = runCatching { System.loadLibrary("ame_loopmix") }
            .onFailure { Log.w("AmeLoopMix", "Loop mix renderer unavailable", it) }
            .isSuccess

        @JvmStatic private external fun nativeCreate(sampleRate: Int): Long
        @JvmStatic private external fun nativeDestroy(handle: Long)
        @JvmStatic private external fun nativeSetDeck(
            handle: Long, index: Int, left: FloatArray, right: FloatArray, regionStart: Double,
            loopStart: Long, loopEnd: Long, releaseAt: Double, knotFrames: DoubleArray, knotPositions: DoubleArray,
            runOn: Boolean, stopAt: Double, preroll: Double, level: Float,
        )
        @JvmStatic private external fun nativeSetEnvelope(
            handle: Long, index: Int, kind: Int, times: DoubleArray, values: FloatArray, exponential: Boolean,
        )
        @JvmStatic private external fun nativePrepare(handle: Long)
        @JvmStatic private external fun nativeFirstFrame(handle: Long): Long
        @JvmStatic private external fun nativeRender(handle: Long, frame: Long, interleaved: FloatArray, offset: Int, frames: Int)
        @JvmStatic private external fun nativeSetFadeOut(handle: Long, index: Int, trackSeconds: Double)
        @JvmStatic private external fun nativeHeard(handle: Long, index: Int): Double
    }
}
