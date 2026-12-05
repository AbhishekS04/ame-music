package com.abhishek.ame.music.playback

import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import com.abhishek.ame.music.playback.audio.AudioBlock
import com.abhishek.ame.music.playback.audio.PcmBoundary
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.min
import kotlin.math.tan

/**
 * The filter a track rides through a Automix transition: a low-pass that can
 * close over the outgoing track, and a high-pass that can lift the low end out
 * of one side of a blend.
 *
 * ## The filter
 *
 * A topology-preserving (trapezoidal-integrator) state-variable filter, two
 * second-order sections cascaded to a 24 dB/octave Butterworth response.
 */
@UnstableApi
class TransitionFilterProcessor : BaseAudioProcessor() {

    @Volatile
    private var targetLowPassHz: Float = OPEN_HZ

    @Volatile
    private var targetHighPassHz: Float = OFF_HZ

    private var channelCount = 0
    private var sampleRate = 0

    @Volatile
    private var currentLowPassHz = OPEN_HZ

    @Volatile
    private var currentHighPassHz = OFF_HZ

    /** Two integrator states per second-order section, per channel. */
    private var lowState = FloatArray(0)
    private var highState = FloatArray(0)

    private val lowA1 = FloatArray(STAGES)
    private val lowA2 = FloatArray(STAGES)
    private val lowA3 = FloatArray(STAGES)
    private val highA1 = FloatArray(STAGES)
    private val highA2 = FloatArray(STAGES)
    private val highA3 = FloatArray(STAGES)
    private val highK = FloatArray(STAGES)

    /** Whether each filter's integrators hold state since they were last cleared. */
    private var lowStateDirty = false
    private var highStateDirty = false

    /**
     * How far ahead of the speaker this filter is running, in media
     * microseconds; written by the sink, 0 when it has nothing to say.
     *
     * The filter runs where audio is *written*, not where it is heard, and on a
     * float route the output buffer behind it holds about four seconds — Media3
     * sizes it for 8x playback once the AudioTrack is doing the speed. A cutoff
     * set now is therefore heard seconds from now, while a fader set now is
     * heard at once. [CrossfadeController] reads this to aim each filter at the
     * point in the blend its audio will actually be played.
     */
    @Volatile
    var leadUs: Long = 0L

    /**
     * This sink's side of the Automix loop mix. Carried here, on the processor
     * that already trades roles with its player at every handoff, so the
     * controller reaches the right sink by the same route as the filters.
     */
    val loop = com.abhishek.ame.music.playback.loopmix.LoopMixPort()

    // ---- Echo out ------------------------------------------------------------
    //
    // A feedback delay after the filters, for Advanced Automix's echo out: the
    // outgoing track's last beat keeps repeating, darker and thinner each
    // time, after its dry signal is gone. Everything here is idle — not one
    // sample touched — until [setEcho] engages it, and the ring is only ever
    // allocated at the size a transition actually asks for.

    /** Written by the controller; read once per block on the audio thread. */
    @Volatile private var echoEngaged = false
    @Volatile private var echoTargetSend = 0f
    @Volatile private var echoTargetDry = 1f
    @Volatile private var echoSeconds = 0f

    /** Bumped for every new echo; the audio thread clears its ring when it sees a new one. */
    private val echoGeneration = AtomicInteger(0)

    /** A ring allocated off the audio thread, waiting to be adopted by it. */
    @Volatile private var pendingEchoRing: FloatArray? = null

    /** The format as last configured, readable from the controller's thread for sizing the ring. */
    @Volatile private var echoFormatRate = 0
    @Volatile private var echoFormatChannels = 0

    @Volatile private var echoRing = FloatArray(0)
    private var echoSeenGeneration = 0
    private var echoDelayFrames = 0
    private var echoPosition = 0
    private var echoSend = 0f
    private var echoDry = 1f
    private var echoLow = FloatArray(0)
    private var echoHigh = FloatArray(0)
    private var echoLowCoefficient = 0f
    private var echoHighCoefficient = 0f

    /**
     * Aims the filter. [lowPassHz] at or above [OPEN_HZ] and [highPassHz] at or
     * below [OFF_HZ] mean "not filtering", which is the state this returns to
     * between transitions. Non-finite inputs safely park the corresponding band.
     */
    fun setCutoffs(lowPassHz: Float, highPassHz: Float) {
        targetLowPassHz = if (lowPassHz.isFinite()) lowPassHz.coerceIn(MIN_HZ, OPEN_HZ) else OPEN_HZ
        targetHighPassHz = if (highPassHz.isFinite()) highPassHz.coerceIn(OFF_HZ, MAX_HIGH_PASS_HZ) else OFF_HZ
    }

    /** Parks both filters. Glided, not snapped. */
    fun open() = setCutoffs(OPEN_HZ, OFF_HZ)

    val isFiltering: Boolean
        get() = targetLowPassHz < OPEN_HZ || targetHighPassHz > OFF_HZ ||
            currentLowPassHz < OPEN_HZ - SETTLED_HZ || currentHighPassHz > OFF_HZ + SETTLED_HZ

    /**
     * Engages the echo out, or moves it: [delaySeconds] between repeats, [send]
     * how much of the signal is fed into the delay, [dry] how much of it is
     * passed through. Both glide across the next block rather than stepping.
     *
     * A new [delaySeconds] starts a new echo. The ring for it is allocated
     * here, on the caller's thread, and only when the one already held is too
     * small — so the audio thread never allocates, and a phone that never
     * hears an echo out never holds one.
     */
    fun setEcho(delaySeconds: Float, send: Float, dry: Float) {
        val safeDelay = if (delaySeconds.isFinite()) delaySeconds.coerceIn(0f, MAX_ECHO_SECONDS) else 0f
        val safeSend = if (send.isFinite()) send.coerceIn(0f, 1f) else 0f
        val safeDry = if (dry.isFinite()) dry.coerceIn(0f, 1f) else 1f
        if (safeDelay != echoSeconds || !echoEngaged) {
            val rate = echoFormatRate
            val channels = echoFormatChannels
            if (rate > 0 && channels > 0) {
                val frames = (safeDelay * rate).toInt().coerceAtLeast(0)
                val neededLong = frames.toLong() * channels.toLong()
                if (neededLong > 0L && neededLong <= Int.MAX_VALUE) {
                    val needed = neededLong.toInt()
                    val existingCapacity = maxOf(echoRing.size, pendingEchoRing?.size ?: 0)
                    if (needed > existingCapacity) {
                        pendingEchoRing = FloatArray(needed)
                    }
                }
            }
            echoSeconds = safeDelay
            echoGeneration.incrementAndGet()
        }
        echoTargetSend = safeSend
        echoTargetDry = safeDry
        echoEngaged = true
    }

    /**
     * Drops the echo and puts the dry signal back. For the end of a
     * transition, when the track it belonged to is gone or going: a tail
     * still ringing is cut, not faded.
     */
    fun parkEcho() {
        echoEngaged = false
        echoTargetSend = 0f
        echoTargetDry = 1f
    }

    /**
     * Configures the Float32 DSP engine for [sampleRate] and [channelCount].
     */
    fun configure(sampleRate: Int, channelCount: Int) {
        if (sampleRate <= 0 || channelCount < 1) {
            this.sampleRate = 0
            this.channelCount = 0
            echoFormatRate = 0
            echoFormatChannels = 0
            return
        }
        val formatChanged = this.sampleRate != sampleRate || this.channelCount != channelCount
        this.sampleRate = sampleRate
        this.channelCount = channelCount
        val requiredSize = channelCount * STAGES * 2
        if (lowState.size != requiredSize) {
            lowState = FloatArray(requiredSize)
            highState = FloatArray(requiredSize)
        } else if (formatChanged) {
            lowState.fill(0f)
            highState.fill(0f)
        }
        lowStateDirty = false
        highStateDirty = false
        currentLowPassHz = targetLowPassHz
        currentHighPassHz = targetHighPassHz
        if (echoLow.size != channelCount) {
            echoLow = FloatArray(channelCount)
            echoHigh = FloatArray(channelCount)
        } else if (formatChanged) {
            echoLow.fill(0f)
            echoHigh.fill(0f)
        }
        echoLowCoefficient = onePole(ECHO_LOW_PASS_HZ, sampleRate)
        echoHighCoefficient = onePole(ECHO_HIGH_PASS_HZ, sampleRate)
        // A new format invalidates the ring's length in frames.
        echoFormatRate = sampleRate
        echoFormatChannels = channelCount
        echoSeenGeneration = echoGeneration.get() - 1
    }

    /**
     * Processes interleaved Float32 audio samples in [block] in-place.
     * Preserves dynamic headroom without clamping to [-1.0f, +1.0f].
     */
    fun process(block: AudioBlock) {
        val frameCount = block.frameCount
        if (frameCount == 0 || channelCount < 1 || sampleRate <= 0) return
        if (block.channelCount != channelCount) return
        filter(block, frameCount)
        if (echoEngaged) echo(block, frameCount)
    }

    private fun filter(block: AudioBlock, frameCount: Int) {
        val targetLow = targetLowPassHz
        val targetHigh = targetHighPassHz
        var curLow = currentLowPassHz
        var curHigh = currentHighPassHz
        val parked = targetLow >= OPEN_HZ && targetHigh <= OFF_HZ &&
            curLow >= OPEN_HZ - SETTLED_HZ && curHigh <= OFF_HZ + SETTLED_HZ
        if (parked) {
            clearLowStateIfNeeded()
            clearHighStateIfNeeded()
            return
        }

        val samples = block.samples
        val channels = channelCount
        var remaining = frameCount
        var frameOffset = 0
        while (remaining > 0) {
            val subBlock = min(remaining, GLIDE_FRAMES)
            curLow = glide(curLow, targetLow, subBlock)
            curHigh = glide(curHigh, targetHigh, subBlock)
            val lowOn = curLow < OPEN_HZ - SETTLED_HZ
            val highOn = curHigh > OFF_HZ + SETTLED_HZ
            if (lowOn) {
                lowStateDirty = true
                updateLowCoefficients(curLow)
            } else {
                clearLowStateIfNeeded()
            }
            if (highOn) {
                highStateDirty = true
                updateHighCoefficients(curHigh)
            } else {
                clearHighStateIfNeeded()
            }

            if (lowOn || highOn) {
                for (f in 0 until subBlock) {
                    val baseIdx = (frameOffset + f) * channels
                    for (channel in 0 until channels) {
                        var sample = samples[baseIdx + channel]
                        if (lowOn) sample = lowPass(channel, sample)
                        if (highOn) sample = highPass(channel, sample)
                        // Headroom preserved: no clamping to [-1.0f, +1.0f]
                        samples[baseIdx + channel] = sample
                    }
                }
            }
            frameOffset += subBlock
            remaining -= subBlock
        }
        currentLowPassHz = curLow
        currentHighPassHz = curHigh
    }

    /**
     * 16-bit PCM only.
     */
    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT || inputAudioFormat.channelCount < 1) {
            Log.w(
                TAG,
                "Transition filtering inactive: encoding=${inputAudioFormat.encoding} " +
                    "channels=${inputAudioFormat.channelCount} is not 16-bit PCM",
            )
            return AudioProcessor.AudioFormat.NOT_SET
        }
        configure(inputAudioFormat.sampleRate, inputAudioFormat.channelCount)
        return inputAudioFormat
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onFlush() {
        lowState.fill(0f)
        highState.fill(0f)
        lowStateDirty = false
        highStateDirty = false
        currentLowPassHz = targetLowPassHz
        currentHighPassHz = targetHighPassHz
        // Whatever the ring holds is from before the seek; start it clean.
        echoSeenGeneration = echoGeneration.get() - 1
    }

    override fun onReset() {
        parkEcho()
        echoSeenGeneration = echoGeneration.get() - 1
        targetLowPassHz = OPEN_HZ
        targetHighPassHz = OFF_HZ
        currentLowPassHz = OPEN_HZ
        currentHighPassHz = OFF_HZ
        lowStateDirty = false
        highStateDirty = false
        lowState = FloatArray(0)
        highState = FloatArray(0)
        echoRing = FloatArray(0)
        pendingEchoRing = null
        echoLow = FloatArray(0)
        echoHigh = FloatArray(0)
        echoDelayFrames = 0
        echoPosition = 0
        echoFormatRate = 0
        echoFormatChannels = 0
        leadUs = 0L
        channelCount = 0
        sampleRate = 0
    }

    override fun queueInput(inputBuffer: java.nio.ByteBuffer) {
        val bytesPerFrame = BYTES_PER_SAMPLE * channelCount
        if (bytesPerFrame <= 0 || sampleRate <= 0) return
        val frameCount = inputBuffer.remaining() / bytesPerFrame
        if (frameCount == 0) return
        val bytesToProcess = frameCount * bytesPerFrame
        val outputBuffer = replaceOutputBuffer(bytesToProcess)

        val targetLow = targetLowPassHz
        val targetHigh = targetHighPassHz
        var curLow = currentLowPassHz
        var curHigh = currentHighPassHz
        val parked = targetLow >= OPEN_HZ && targetHigh <= OFF_HZ &&
            curLow >= OPEN_HZ - SETTLED_HZ && curHigh <= OFF_HZ + SETTLED_HZ
        if (parked) {
            clearLowStateIfNeeded()
            clearHighStateIfNeeded()
            val savedLimit = inputBuffer.limit()
            inputBuffer.limit(inputBuffer.position() + bytesToProcess)
            outputBuffer.put(inputBuffer)
            inputBuffer.limit(savedLimit)
            outputBuffer.flip()
            return
        }

        inputBuffer.order(ByteOrder.nativeOrder())
        outputBuffer.order(ByteOrder.nativeOrder())

        val invScale = 1.0f / 32768.0f
        var remaining = frameCount
        while (remaining > 0) {
            val subBlock = min(remaining, GLIDE_FRAMES)
            curLow = glide(curLow, targetLow, subBlock)
            curHigh = glide(curHigh, targetHigh, subBlock)
            val lowOn = curLow < OPEN_HZ - SETTLED_HZ
            val highOn = curHigh > OFF_HZ + SETTLED_HZ
            if (lowOn) {
                lowStateDirty = true
                updateLowCoefficients(curLow)
            } else {
                clearLowStateIfNeeded()
            }
            if (highOn) {
                highStateDirty = true
                updateHighCoefficients(curHigh)
            } else {
                clearHighStateIfNeeded()
            }

            repeat(subBlock) {
                for (channel in 0 until channelCount) {
                    var sample = inputBuffer.short.toFloat() * invScale
                    if (lowOn) sample = lowPass(channel, sample)
                    if (highOn) sample = highPass(channel, sample)
                    outputBuffer.putShort(PcmBoundary.clamp16FromFloat(sample))
                }
            }
            remaining -= subBlock
        }
        currentLowPassHz = curLow
        currentHighPassHz = curHigh
        outputBuffer.flip()
    }

    /**
     * Forgets the integrators once a band parks, so stale filter energy from an
     * earlier transition cannot produce a click when the band re-engages.
     */
    private fun clearLowStateIfNeeded() {
        if (!lowStateDirty) return
        lowState.fill(0f)
        lowStateDirty = false
    }

    private fun clearHighStateIfNeeded() {
        if (!highStateDirty) return
        highState.fill(0f)
        highStateDirty = false
    }

    // ---- Echo ----------------------------------------------------------------

    /**
     * Runs the echo over [block] in place: the input goes out at [echoDry] and
     * into the ring at [echoSend], and what comes back round is added at
     * [ECHO_WET] and fed in again at [ECHO_FEEDBACK] through a one-pole
     * low-pass and high-pass. Those two are what make each repeat darker and
     * thinner than the last — a tape echo, not a copy machine — and keep the
     * low end from piling up in the loop.
     *
     * One read, one write and two one-pole filters per sample, with the send
     * and dry gains ramped linearly across the block so a 30ms control tick is
     * never heard as a step.
     */
    private fun echo(block: AudioBlock, frameCount: Int) {
        val gen = echoGeneration.get()
        if (echoSeenGeneration != gen) startEcho(gen)
        val channels = channelCount
        val delay = echoDelayFrames
        val ring = echoRing
        val samples = block.samples
        val targetSend = echoTargetSend
        val targetDry = echoTargetDry
        val sendStep = (targetSend - echoSend) / frameCount
        val dryStep = (targetDry - echoDry) / frameCount
        var send = echoSend
        var dry = echoDry
        if (delay <= 0 || ring.size < delay * channels) {
            // No ring to run: honour the dry gain alone, so the track still leaves.
            for (f in 0 until frameCount) {
                dry += dryStep
                val base = f * channels
                for (c in 0 until channels) samples[base + c] *= dry
            }
            echoSend = targetSend
            echoDry = targetDry
            return
        }
        val lowCoefficient = echoLowCoefficient
        val highCoefficient = echoHighCoefficient
        val low = echoLow
        val high = echoHigh
        var position = echoPosition
        if (position < 0 || position >= delay) position = 0
        for (f in 0 until frameCount) {
            send += sendStep
            dry += dryStep
            val base = f * channels
            val ringBase = position * channels
            for (c in 0 until channels) {
                val input = samples[base + c].let { if (it.isFinite()) it else 0f }
                val delayed = ring[ringBase + c]
                val darker = low[c] + lowCoefficient * (delayed - low[c])
                val safeDarker = if (darker.isFinite()) darker else 0f
                low[c] = safeDarker
                val rumble = high[c] + highCoefficient * (safeDarker - high[c])
                val safeRumble = if (rumble.isFinite()) rumble else 0f
                high[c] = safeRumble
                val feedback = input * send + (safeDarker - safeRumble) * ECHO_FEEDBACK
                ring[ringBase + c] = if (feedback.isFinite()) feedback else 0f
                samples[base + c] = input * dry + delayed * ECHO_WET
            }
            if (++position == delay) position = 0
        }
        echoPosition = position
        echoSend = targetSend
        echoDry = targetDry
    }

    /** A new echo, on the audio thread: adopt any ring waiting for it and clear what it will use. */
    private fun startEcho(generation: Int) {
        echoSeenGeneration = generation
        pendingEchoRing?.let { candidate ->
            if (candidate.size > echoRing.size) {
                echoRing = candidate
            }
            pendingEchoRing = null
        }
        val channels = channelCount.coerceAtLeast(1)
        val requestedFrames = (echoSeconds * sampleRate).toInt().coerceAtLeast(0)
        echoDelayFrames = requestedFrames.coerceIn(0, echoRing.size / channels)
        if (echoDelayFrames > 0) {
            echoRing.fill(0f, 0, echoDelayFrames * channels)
        }
        echoLow.fill(0f)
        echoHigh.fill(0f)
        echoPosition = 0
        echoSend = 0f
        echoDry = 1f
    }

    // ---- Filter ------------------------------------------------------------

    /**
     * Sample-rate- and sub-block-size-invariant geometric glide toward [target]
     * with time constant [GLIDE_TAU_SECONDS]. Snaps to [target] once within
     * [SETTLED_HZ] so a parked filter terminates cleanly at every sample rate.
     */
    private fun glide(current: Float, target: Float, frames: Int): Float {
        if (abs(current - target) <= SETTLED_HZ * 0.5f) return target
        val sr = sampleRate
        if (sr <= 0 || frames <= 0) return target
        val alpha = (1.0 - exp(-frames.toDouble() / (GLIDE_TAU_SECONDS * sr))).toFloat()
            .coerceIn(0f, 1f)
        val from = ln(current.coerceAtLeast(MIN_HZ))
        val to = ln(target.coerceAtLeast(MIN_HZ))
        val next = exp(from + (to - from) * alpha)
        return if (next.isFinite()) next else target
    }

    private fun usableCutoff(hz: Float): Float =
        hz.coerceIn(MIN_HZ, (sampleRate * MAX_CUTOFF_FRACTION).coerceAtLeast(MIN_HZ))

    private fun updateLowCoefficients(cutoffHz: Float) {
        if (sampleRate <= 0) return
        val g = tan(Math.PI * usableCutoff(cutoffHz) / sampleRate).toFloat()
        for (stage in 0 until STAGES) {
            val k = 1f / BUTTERWORTH_Q[stage]
            val a1 = 1f / (1f + g * (g + k))
            lowA1[stage] = a1
            lowA2[stage] = g * a1
            lowA3[stage] = g * (g * a1)
        }
    }

    private fun updateHighCoefficients(cutoffHz: Float) {
        if (sampleRate <= 0) return
        val g = tan(Math.PI * usableCutoff(cutoffHz) / sampleRate).toFloat()
        for (stage in 0 until STAGES) {
            val k = 1f / BUTTERWORTH_Q[stage]
            val a1 = 1f / (1f + g * (g + k))
            highA1[stage] = a1
            highA2[stage] = g * a1
            highA3[stage] = g * (g * a1)
            highK[stage] = k
        }
    }

    private fun lowPass(channel: Int, input: Float): Float {
        var value = if (input.isFinite()) input else 0f
        for (stage in 0 until STAGES) {
            val i = (channel * STAGES + stage) * 2
            val ic1 = lowState[i]
            val ic2 = lowState[i + 1]
            val v3 = value - ic2
            val v1 = lowA1[stage] * ic1 + lowA2[stage] * v3
            val v2 = ic2 + lowA2[stage] * ic1 + lowA3[stage] * v3
            val nextIc1 = 2f * v1 - ic1
            val nextIc2 = 2f * v2 - ic2
            if (nextIc1.isFinite() && nextIc2.isFinite() && v2.isFinite()) {
                lowState[i] = nextIc1
                lowState[i + 1] = nextIc2
                value = v2
            } else {
                lowState[i] = 0f
                lowState[i + 1] = 0f
            }
        }
        return value
    }

    private fun highPass(channel: Int, input: Float): Float {
        var value = if (input.isFinite()) input else 0f
        for (stage in 0 until STAGES) {
            val i = (channel * STAGES + stage) * 2
            val ic1 = highState[i]
            val ic2 = highState[i + 1]
            val v3 = value - ic2
            val v1 = highA1[stage] * ic1 + highA2[stage] * v3
            val v2 = ic2 + highA2[stage] * ic1 + highA3[stage] * v3
            val nextIc1 = 2f * v1 - ic1
            val nextIc2 = 2f * v2 - ic2
            val hp = value - (highK[stage] * v1 + v2)
            if (nextIc1.isFinite() && nextIc2.isFinite() && hp.isFinite()) {
                highState[i] = nextIc1
                highState[i + 1] = nextIc2
                value = hp
            } else {
                highState[i] = 0f
                highState[i + 1] = 0f
            }
        }
        return value
    }

    companion object {
        private const val TAG = "AmeTransitionFilter"

        /** A low-pass at or above this is doing nothing audible, so it counts as off. */
        const val OPEN_HZ = 20_000f

        /** A high-pass at or below this is doing nothing audible, so it counts as off. */
        const val OFF_HZ = 20f

        /** Nothing musical wants the low end lifted above this, and a typo shouldn't be able to. */
        const val MAX_HIGH_PASS_HZ = 2_000f

        private const val MIN_HZ = 10f
        private const val BYTES_PER_SAMPLE = 2

        /** Two cascaded second-order sections: 24 dB/octave, the usual DJ-filter slope. */
        private const val STAGES = 2

        /** Section Qs for a maximally flat (Butterworth) fourth-order response. */
        private val BUTTERWORTH_Q = floatArrayOf(0.54120f, 1.30656f)

        /** Frames between coefficient updates. ~1.5 ms at 44.1 kHz. */
        private const val GLIDE_FRAMES = 64

        /** Sample-rate-invariant glide time constant (~28 ms, matching 0.05/64-frames at 44.1 kHz). */
        private const val GLIDE_TAU_SECONDS = 0.028

        /** How close to a parked value counts as parked, so a glide terminates. */
        private const val SETTLED_HZ = 1f

        /** Keeps `tan` away from its pole at Nyquist. */
        private const val MAX_CUTOFF_FRACTION = 0.45f

        /**
         * Echo feedback: each repeat at 40% of the one before, so
         * [com.abhishek.ame.music.playback.smart.ECHO_REPEATS] of them take it to
         * about -40 dB — the tail the planner reserves room for. Kept short on
         * purpose: a long run of repeats over the incoming song was heard as
         * the outgoing one glitching.
         */
        private const val ECHO_FEEDBACK = 0.4f

        /** How loud the repeats come back against the dry signal they echo. */
        private const val ECHO_WET = 0.5f

        /** Corners of the loop's one-pole filters: each repeat loses air above and rumble below. */
        private const val ECHO_LOW_PASS_HZ = 3_500f
        private const val ECHO_HIGH_PASS_HZ = 250f

        /** Mirrors [com.abhishek.ame.music.playback.smart.MAX_ECHO_SECONDS]; bounds the ring. */
        private const val MAX_ECHO_SECONDS = 1f

        /** The coefficient of a one-pole smoother with its corner at [hz]. */
        private fun onePole(hz: Float, sampleRate: Int): Float =
            if (sampleRate <= 0) 0f else (1.0 - exp(-2.0 * Math.PI * hz / sampleRate)).toFloat()
    }
}

/**
 * The two filters a transition rides: one over the track arriving, one over the
 * track leaving.
 *
 * An interface rather than the processors themselves so [CrossfadeController]
 * stays testable without an audio sink, and so it never has to know that
 * "incoming" and "outgoing" are two different ExoPlayers whose roles swap at the
 * lap.
 */
interface TransitionFilters {
    /** The track fading up — the session player, once the lap has handed the queue over. */
    fun incoming(lowPassHz: Float, highPassHz: Float)

    /** The track fading out — the ghost player. */
    fun outgoing(lowPassHz: Float, highPassHz: Float)

    /**
     * How far ahead of the speaker each side's filter is running, in that
     * track's media milliseconds — see [TransitionFilterProcessor.leadUs].
     * Zero, the default, means "applied as it is heard".
     */
    fun incomingLeadMs(): Long = 0L
    fun outgoingLeadMs(): Long = 0L

    /** Echo out on each side's sink — see [TransitionFilterProcessor.setEcho]. */
    fun incomingEcho(delaySeconds: Float, send: Float, dry: Float) = Unit
    fun outgoingEcho(delaySeconds: Float, send: Float, dry: Float) = Unit

    /** Drops any echo on either sink. Called whenever a transition ends, however it ended. */
    fun parkEchoes() = Unit

    /** Parks both. Called whenever a transition ends, however it ended. */
    fun open() {
        incoming(TransitionFilterProcessor.OPEN_HZ, TransitionFilterProcessor.OFF_HZ)
        outgoing(TransitionFilterProcessor.OPEN_HZ, TransitionFilterProcessor.OFF_HZ)
    }

    /** For callers with no audio sink to filter — tests, and the default wiring. */
    object None : TransitionFilters {
        override fun incoming(lowPassHz: Float, highPassHz: Float) = Unit
        override fun outgoing(lowPassHz: Float, highPassHz: Float) = Unit
    }
}
