package com.abhishek.ame.music.playback.loopmix

import android.util.Log
import com.abhishek.ame.music.playback.smart.LoopMix
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

/** A stretch of a song decoded for a deck: planar, at the renderer's rate, from track second [start]. */
class LoopRegion(val left: FloatArray, val right: FloatArray, val start: Double)

/**
 * One loop mix, from planning to the incoming player's takeover: the plan and
 * its clock, the renderer with both decks loaded, and the two sinks' ports.
 *
 * Every time here is mix seconds — 0 being the moment the outgoing song reaches
 * its loop start — unless it says track seconds.
 */
class LoopMixSession private constructor(
    val plan: LoopMix.Plan,
    val clock: LoopMix.Clock,
    val outId: String,
    val inId: String,
    val renderer: LoopMixRenderer,
    val sampleRate: Int,
) {
    /** Track microseconds of the outgoing loop start: where the sink splices. */
    val takeoverUs: Long = (plan.out.loopStart * 1_000_000).roundToLong()

    /** Track second the incoming player becomes audible at. */
    val handoverTrack: Double = clock.elementTrackTime

    /** Where the incoming player starts (silent), and the mix second it starts at. */
    var inStartTrack: Double = 0.0
        private set
    var inStartAt: Double = 0.0
        private set

    lateinit var outPort: LoopMixPort
        private set
    lateinit var inPort: LoopMixPort
        private set

    /** The residual offset after alignment, ms (player minus deck); NaN until measured. */
    @Volatile
    var alignedErrorMs: Double = Double.NaN
        private set

    val isAttached: Boolean
        get() = ::outPort.isInitialized && ::inPort.isInitialized

    fun attach(out: LoopMixPort, inn: LoopMixPort) {
        outPort = out
        inPort = inn
        val firstFrame = renderer.firstFrame()
        out.armOutgoing(LoopMixPort.OutArm(renderer, takeoverUs, sampleRate, firstFrame))
    }

    /**
     * Mix seconds now, read off the outgoing sink's own clock (what the
     * listener is hearing); null before it has a reading or before [attach].
     */
    fun mixSeconds(nowNanos: Long, playing: Boolean): Double? {
        if (!::outPort.isInitialized) return null
        return outPort.presentedSeconds(nowNanos, playing)?.let { it - plan.out.loopStart }
    }

    /**
     * Where the incoming player has to start: at least [STARTUP_LEAD] into the
     * mix, silent, at the track position that puts it on the deck's own
     * timeline.
     *
     * When the incoming loop sits early in the track (`handoverTrack < elementAt - STARTUP_LEAD`),
     * starting the incoming player later (up to just before [LoopMix.Clock.handoffAt]
     * while preserving [MIN_ALIGN_WINDOW_SECONDS] before handover) avoids forcing
     * the incoming sink to synthesize many seconds of alignment silence while
     * guaranteeing the incoming player is already running before session handoff.
     */
    fun planIncomingStart() {
        val idealStartAt = clock.elementAt - handoverTrack
        val latestBeforeHandoff = clock.handoffAt - HANDOFF_START_MARGIN_SECONDS
        val latestForAlign = clock.elementAt - MIN_ALIGN_WINDOW_SECONDS
        val maxStartAt = max(STARTUP_LEAD, min(latestBeforeHandoff, latestForAlign))
        inStartAt = idealStartAt.coerceIn(STARTUP_LEAD, maxStartAt)
        inStartTrack = max(0.0, handoverTrack - (clock.elementAt - inStartAt))
    }

    /**
     * How far the incoming player's audio is ahead of where the deck will be,
     * in seconds, measured now on both sinks' clocks; null without readings.
     * After the release the deck plays its song at rate 1 from its loop end, so
     * at mix second m it is at handoverTrack - (elementAt - m) — before the
     * release too, as far as the player's timeline is concerned.
     */
    fun offsetNow(nowNanos: Long): Double? {
        if (!isAttached) return null
        val m = mixSeconds(nowNanos, playing = true) ?: return null
        val player = inPort.presentedSeconds(nowNanos, playing = true) ?: return null
        val deck = handoverTrack - (clock.elementAt - m)
        val diff = player - deck
        return if (diff.isFinite()) diff else null
    }

    /** Asks the incoming sink to cancel [offsetSeconds] (player ahead: silence inserted; behind: frames dropped). */
    fun correct(offsetSeconds: Double) {
        if (!::inPort.isInitialized || !offsetSeconds.isFinite()) return
        val sr = inPort.sampleRate
        if (sr <= 0) return
        val clamped = offsetSeconds.coerceIn(-MAX_CORRECTION_SECONDS, MAX_CORRECTION_SECONDS)
        val frames = (clamped * sr).roundToLong()
        if (frames != 0L) inPort.requestShift(-frames)
    }

    fun recordAligned(errorSeconds: Double) {
        if (errorSeconds.isFinite()) {
            alignedErrorMs = errorSeconds * 1000.0
        }
    }

    /**
     * Safely disarms any attached ports and releases the native renderer.
     * Safe to call before [attach] (e.g., if a build completes after the
     * controller already bailed) and idempotent on repeated calls.
     */
    fun close() {
        try {
            if (::outPort.isInitialized) outPort.disarm()
        } finally {
            try {
                if (::inPort.isInitialized) inPort.disarm()
            } finally {
                renderer.close()
            }
        }
    }

    companion object {
        private const val TAG = "AmeLoopMix"

        /** Mix seconds into the mix at which the incoming player may first start, silent. */
        const val STARTUP_LEAD = 0.5

        /** Minimum margin before session handoff so incoming is playing before [CrossfadeController] swaps roles. */
        private const val HANDOFF_START_MARGIN_SECONDS = 0.5

        /** Minimum time before handover reserved for clock settle and alignment rounds. */
        private const val MIN_ALIGN_WINDOW_SECONDS = 4.0

        /** Hard bound on a single alignment shift request so a clock glitch cannot queue unbounded silence. */
        private const val MAX_CORRECTION_SECONDS = 20.0

        /** Seconds of each song decoded either side of what the decks play. */
        private const val PREROLL_SECONDS = 1.0
        private const val TAIL_SECONDS = 3.0

        /**
         * Builds the renderer for [plan] at [sampleRate], decoding the two
         * regions through [decode] (track seconds from..to, resampled to
         * [sampleRate]); null when either won't decode or does not cover its
         * required loop/handover span. Blocking: call off the main thread.
         * [inLevel] scales the incoming deck (loudness matching).
         */
        fun build(
            plan: LoopMix.Plan,
            outId: String,
            inId: String,
            sampleRate: Int,
            inLevel: Float,
            decode: (side: LoopMix.Side, from: Double, to: Double) -> LoopRegion?,
        ): LoopMixSession? {
            if (!LoopMixRenderer.available || sampleRate <= 0) return null
            val clock = LoopMix.Clock(plan)
            if (clock.beats < 2 || clock.elementAt <= clock.releaseAt) return null

            val outRegion = decode(
                LoopMix.Side.OUT,
                max(0.0, plan.out.loopStart - PREROLL_SECONDS),
                plan.out.loopEnd + 0.5,
            ) ?: return null
            val inRegion = decode(
                LoopMix.Side.IN,
                max(0.0, plan.inn.loopStart - PREROLL_SECONDS),
                clock.elementTrackTime + TAIL_SECONDS,
            ) ?: return null

            val sr = sampleRate.toDouble()
            val outFrames = min(outRegion.left.size, outRegion.right.size)
            val inFrames = min(inRegion.left.size, inRegion.right.size)
            if (outFrames <= 0 || inFrames <= 0) {
                Log.w(TAG, "empty decoded region: out=$outFrames in=$inFrames")
                return null
            }

            val outRegionEnd = outRegion.start + outFrames / sr
            val inRegionEnd = inRegion.start + inFrames / sr
            if (outRegion.start > plan.out.loopStart - LoopMix.HANDOVER_SEC ||
                inRegion.start > plan.inn.loopStart
            ) {
                Log.w(TAG, "a region starts after its loop: out=${outRegion.start} (need <= ${plan.out.loopStart - LoopMix.HANDOVER_SEC}), in=${inRegion.start} (need <= ${plan.inn.loopStart})")
                return null
            }
            if (outRegionEnd < plan.out.loopEnd - 0.01) {
                Log.w(TAG, "outgoing region ends before loopEnd: got=$outRegionEnd need=${plan.out.loopEnd}")
                return null
            }
            val requiredInEnd = clock.elementTrackTime + LoopMix.HANDOVER_SEC + 0.1
            if (inRegionEnd < requiredInEnd) {
                Log.w(TAG, "incoming region ends before handover: got=$inRegionEnd need=$requiredInEnd")
                return null
            }

            fun samplesOf(region: LoopRegion, trackSeconds: Double) = (trackSeconds - region.start) * sr

            val outLoopStart = samplesOf(outRegion, plan.out.loopStart).roundToLong()
            val outLoopEnd = samplesOf(outRegion, plan.out.loopEnd).roundToLong()
            val inLoopStart = samplesOf(inRegion, plan.inn.loopStart).roundToLong()
            val inLoopEnd = samplesOf(inRegion, plan.inn.loopEnd).roundToLong()
            if (outLoopStart < 0L || outLoopEnd <= outLoopStart || outLoopEnd > outFrames.toLong() ||
                inLoopStart < 0L || inLoopEnd <= inLoopStart || inLoopEnd > inFrames.toLong()
            ) {
                Log.w(TAG, "invalid loop sample bounds: out=[$outLoopStart..$outLoopEnd]/$outFrames in=[$inLoopStart..$inLoopEnd]/$inFrames")
                return null
            }

            val safeInLevel = if (inLevel.isFinite() && inLevel > 0f) inLevel.coerceIn(0.1f, 4.0f) else 1f
            val renderer = LoopMixRenderer(sampleRate)
            if (!renderer.isValid) return null

            return try {
                val beats = clock.beats

                // Outgoing: its loop, knot by knot, looping forever (it stops at the release).
                val outKnotFrames = DoubleArray(beats + 1) { clock.beatTimes[it] * sr }
                val outKnotPositions = DoubleArray(beats + 1) { samplesOf(outRegion, clock.outPositionAt(it)) }
                renderer.setDeck(
                    LoopMixRenderer.OUT,
                    LoopMixRenderer.DeckSetup(
                        left = outRegion.left,
                        right = outRegion.right,
                        regionStart = outRegion.start,
                        loopStart = outLoopStart,
                        loopEnd = outLoopEnd,
                        releaseAt = 1e18,
                        knotFrames = outKnotFrames,
                        knotPositions = outKnotPositions,
                        runOn = false,
                        stopAt = clock.releaseAt + 0.05,
                        preroll = 0.4,
                        level = 1f,
                    ),
                )
                // Incoming: its loop until the release, then on from the loop end at rate 1.
                val inKnotFrames = DoubleArray(beats + 1) { clock.beatTimes[it] * sr }
                val inKnotPositions = DoubleArray(beats + 1) { samplesOf(inRegion, clock.inPositionAt(it)) }
                renderer.setDeck(
                    LoopMixRenderer.IN,
                    LoopMixRenderer.DeckSetup(
                        left = inRegion.left,
                        right = inRegion.right,
                        regionStart = inRegion.start,
                        loopStart = inLoopStart,
                        loopEnd = inLoopEnd,
                        releaseAt = samplesOf(inRegion, clock.inReleasePosition),
                        knotFrames = inKnotFrames,
                        knotPositions = inKnotPositions,
                        runOn = true,
                        stopAt = clock.elementAt + 2.0,
                        preroll = 0.4,
                        level = safeInLevel,
                    ),
                )

                // Constant-power-balanced gains: out² + in² stays near 1.0 across
                // the ramp so there is no mid-mix +3 dB loudness bloom or limiter pump.
                val h = LoopMix.HANDOVER_SEC
                renderer.setEnvelope(
                    LoopMixRenderer.OUT, LoopMixRenderer.KIND_GAIN,
                    doubleArrayOf(-h, 0.0, clock.enterEnd, clock.rampEnd, clock.releaseAt),
                    floatArrayOf(0f, 1f, 0.88f, 0.42f, 0f),
                )
                renderer.setEnvelope(
                    LoopMixRenderer.IN, LoopMixRenderer.KIND_GAIN,
                    doubleArrayOf(0.0, clock.enterEnd, clock.rampEnd, clock.releaseAt),
                    floatArrayOf(0f, 0.48f, 0.90f, 1f),
                )
                // Bass: the incoming loop comes in without it; they swap over one bar mid-ramp.
                val swapFrom = max(0.0, clock.handoffAt - clock.swapBar / 2)
                val swapTo = min(clock.releaseAt, max(swapFrom + 0.05, clock.handoffAt + clock.swapBar / 2))
                val cut = LoopMix.BASS_CUT_DB.toFloat()
                renderer.setEnvelope(
                    LoopMixRenderer.OUT, LoopMixRenderer.KIND_LOW_DB,
                    doubleArrayOf(swapFrom, swapTo), floatArrayOf(0f, cut),
                )
                renderer.setEnvelope(
                    LoopMixRenderer.IN, LoopMixRenderer.KIND_LOW_DB,
                    doubleArrayOf(swapFrom, swapTo), floatArrayOf(cut, 0f),
                )
                // The outgoing loop drains away through a rising high-pass once the tempo has arrived.
                if (clock.releaseAt > clock.rampEnd + 0.01) {
                    renderer.setEnvelope(
                        LoopMixRenderer.OUT, LoopMixRenderer.KIND_HIGH_PASS_HZ,
                        doubleArrayOf(clock.rampEnd, clock.releaseAt),
                        floatArrayOf(LoopMix.HIGH_PASS_FROM_HZ.toFloat(), LoopMix.HIGH_PASS_TO_HZ.toFloat()),
                        exponential = true,
                    )
                }
                renderer.prepare()
                // The incoming deck hands over to its own player at the same track position.
                renderer.setFadeOut(LoopMixRenderer.IN, clock.elementTrackTime)
                LoopMixSession(plan, clock, outId, inId, renderer, sampleRate).also { it.planIncomingStart() }
            } catch (t: Throwable) {
                renderer.close()
                throw t
            }
        }

        /** Within this, a handover is heard as one sound; past it, the correction runs again. */
        const val ALIGNED_SECONDS = 0.0015

        fun aligned(errorSeconds: Double) = errorSeconds.isFinite() && abs(errorSeconds) <= ALIGNED_SECONDS
    }
}
