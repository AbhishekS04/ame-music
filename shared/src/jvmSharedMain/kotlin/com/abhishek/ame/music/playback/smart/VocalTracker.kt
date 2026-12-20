/*
 * Ported from Orchard (https://github.com/SFG5453/Orchard).
 *
 * Copyright (C) 2026 SFG545 (original Orchard implementation)
 * Copyright (C) 2026 Kushagra Singh (BitChord adaptation)
 *
 * Orchard's original source is licensed under the GNU Affero General Public
 * License, version 3 or later. Per AGPLv3 section 13, this file is combined
 * here into Ame -- a work licensed under the GNU General Public
 * License, version 3 or later -- and remains itself governed by the AGPLv3
 * as part of that combination.
 *
 * This program is distributed in the hope that it will be useful, but
 * WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU Affero
 * General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program. If not, see <https://www.gnu.org/licenses/>.
 */

package com.abhishek.ame.music.playback.smart

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

/** The linear-frequency STFT front end open-unmix was trained on. */
object VocalSpectrogram {
    val available: Boolean get() = MelSpectrogram.available
    val bins: Int by lazy { if (available) nativeBins() else 2049 }
    val sampleRate: Double by lazy { if (available) nativeSampleRate() else 44_100.0 }
    val hop: Int by lazy { if (available) nativeHop() else 1024 }
    val fftSize: Int by lazy { if (available) nativeFftSize() else 4096 }
    val frameRate: Double get() = sampleRate / hop

    /**
     * Computes the magnitude STFT for planar stereo at [sampleRate].
     *
     * Returns null when the library is missing, the rate is wrong, or the input is shorter than one
     * padded frame, all of which mean "no mask available" rather than an error.
     */
    fun compute(left: FloatArray, right: FloatArray, rate: Double = sampleRate): Spectrogram? {
        if (!available || left.isEmpty() || left.size != right.size || !rate.isFinite() || rate <= 0.0) {
            return null
        }
        val binCount = bins
        if (binCount <= 0) return null
        val values = nativeCompute(left, right, rate)
        val stride = CHANNELS * binCount
        if (values.isEmpty() || values.size < stride || values.size % stride != 0) return null
        return Spectrogram(values, frames = values.size / stride, bins = binCount)
    }

    /**
     * Bin-major, flattened: channel c, bin b, frame f is at `(c * bins + b) * frames + f`. That
     * ordering is not the natural one for an STFT computed a frame at a time; it is chosen to
     * match the model's `[1, 2, bins, frames]` tensor exactly, so nothing has to transpose.
     */
    data class Spectrogram(val values: FloatArray, val frames: Int, val bins: Int) {
        override fun equals(other: Any?): Boolean =
            this === other || (other is Spectrogram && frames == other.frames &&
                bins == other.bins && values.contentEquals(other.values))

        override fun hashCode(): Int = 31 * (31 * values.contentHashCode() + frames) + bins
    }

    const val CHANNELS = 2

    @JvmStatic private external fun nativeCompute(left: FloatArray, right: FloatArray, rate: Double): FloatArray
    @JvmStatic private external fun nativeBins(): Int
    @JvmStatic private external fun nativeSampleRate(): Double
    @JvmStatic private external fun nativeHop(): Int
    @JvmStatic private external fun nativeFftSize(): Int
}

/**
 * Vocal-presence tracking with open-unmix's "vocals" target (Stöter & Liutkus, Inria/SigSep).
 *
 * The transition policy uses this to avoid mixing two vocals over each other: a blend where both
 * tracks are singing is the one case that reliably sounds wrong however well the beats line up.
 *
 * Chosen because its **weights** are MIT, confirmed on the Zenodo deposit rather than inferred from
 * the code repository. Meta's htdemucs separates better but releases its pretrained weights under
 * CC-BY-NC-4.0, which a distributed application cannot ship, and its ONNX export additionally has
 * unresolved blockers around complex-valued STFT ops.
 *
 * Only the vocals target is used. open-unmix trains four independent checkpoints; Ame needs to
 * know how much vocal content is present at an instant, not to reconstruct four stems.
 */
class VocalTracker(
    /**
     * Where the model lives, resolved lazily.
     *
     * A path rather than a [Context]: this is the only thing the tracker ever
     * wanted the platform for, and each application already knows how to put
     * its own copy of the weights somewhere readable — unpacked from assets on
     * Android, from the jar's resources on the desktop.
     */
    private val modelPath: () -> String,
    /** How many threads inference may use; the vocal-activity pass is the expensive one. */
    private val inferenceThreads: () -> Int,
) {

    @Volatile private var session: OrtSession? = null
    @Volatile private var sessionThreads = 0
    private var reusableBacking: ByteBuffer? = null
    private val lock = Any()

    /**
     * Returns an open [OrtSession] configured for the current thread budget.
     * Must be called while holding [lock] so [release] or a thread-count change
     * can never close a native session while another thread is inside `run()`.
     */
    private fun sessionLocked(): OrtSession? {
        val threads = inferenceThreads().coerceIn(1, MAX_INFERENCE_THREADS)
        session?.takeIf { sessionThreads == threads }?.let { return it }
        runCatching { session?.close() }
        session = null
        sessionThreads = 0
        return runCatching {
            val file = File(modelPath())
            if (!file.exists() || file.length() <= 0L) {
                AnalysisLog.warn("Vocal model file missing or empty: ${file.absolutePath}")
                return null
            }
            OrtSession.SessionOptions().use { options ->
                options.setIntraOpNumThreads(threads)
                // Keep inter-op execution single-threaded so ORT does not spin up a
                // second thread pool that contends with real-time audio/UI threads.
                options.setInterOpNumThreads(1)
                options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                // Enable static memory pattern planning for fixed-shape [1, 2, 2049, 960]
                // tensors so ORT reuses internal activation buffers instead of calling
                // malloc/free on every layer; the CPU arena stays disabled and the session
                // itself is released on idle TTL so background RAM returns to zero.
                options.setCPUArenaAllocator(false)
                options.setMemoryPatternOptimization(true)
                OrtEnvironment.getEnvironment().createSession(file.absolutePath, options).also {
                    session = it
                    sessionThreads = threads
                }
            }
        }.onFailure { AnalysisLog.warn("Vocal model unavailable; no mask will be produced", it) }
            .getOrNull()
    }

    /**
     * Reuses a single ~15.7 MB native [ByteBuffer] across all windows of an analysis pass
     * (cleared in [release]) instead of allocating ~80 MB/track of DirectByteBuffers whose
     * native memory waits on GC finalization. Must be called under [lock].
     */
    private fun backingLocked(requiredBytes: Int): ByteBuffer {
        val current = reusableBacking
        if (current != null && current.capacity() == requiredBytes) {
            return current
        }
        return ByteBuffer.allocateDirect(requiredBytes)
            .order(ByteOrder.nativeOrder())
            .also { reusableBacking = it }
    }

    private class PreparedInput(val frames: Int, val bins: Int)

    /**
     * Separate stack frame from [track] so the resampled stereo arrays and the
     * ~15.7 MB Java `FloatArray` STFT are eligible for GC before `active.run()`
     * allocates open-unmix's inference workspace. Must be called under [lock].
     */
    private fun prepareIntoBackingLocked(
        left: FloatArray,
        right: FloatArray,
        rate: Double,
    ): PreparedInput? {
        val targetRate = VocalSpectrogram.sampleRate
        val sameRate = abs(rate - targetRate) <= 1.0
        val resampledLeft = if (sameRate) left else MelSpectrogram.resample(left, rate, targetRate) ?: return null
        if (Thread.currentThread().isInterrupted) return null
        val resampledRight = if (sameRate) right else MelSpectrogram.resample(right, rate, targetRate) ?: return null
        if (Thread.currentThread().isInterrupted) return null

        val spectrogram = VocalSpectrogram.compute(resampledLeft, resampledRight) ?: return null
        if (spectrogram.frames <= 0) return null
        if (spectrogram.frames > FIXED_FRAMES) {
            AnalysisLog.warn("Window of ${spectrogram.frames} frames exceeds the model's $FIXED_FRAMES")
            return null
        }

        val bins = spectrogram.bins
        val requiredBytes = VocalSpectrogram.CHANNELS * bins * FIXED_FRAMES * Float.SIZE_BYTES
        val backing = backingLocked(requiredBytes)
        fillFixedFrames(backing.asFloatBuffer(), spectrogram.values, bins, spectrogram.frames)
        return PreparedInput(frames = spectrogram.frames, bins = bins)
    }

    /**
     * Returns one vocal-presence value per STFT frame in [0, 1], or null when unavailable.
     *
     * The model's input width is fixed at [FIXED_FRAMES] (~22.8 s), which was chosen upstream to
     * cover a transition overlap plus padding. Shorter input is zero-padded; longer is refused
     * rather than chunked, because a transition never needs more than one window.
     */
    fun track(left: FloatArray, right: FloatArray, rate: Double): FloatArray? {
        if (!VocalSpectrogram.available || left.isEmpty() || left.size != right.size ||
            !rate.isFinite() || rate <= 0.0 || Thread.currentThread().isInterrupted
        ) {
            return null
        }

        val started = System.currentTimeMillis()
        return synchronized(lock) {
            if (Thread.currentThread().isInterrupted) return null
            val active = sessionLocked() ?: return null
            runCatching {
                val prepared = prepareIntoBackingLocked(left, right, rate) ?: return null
                if (Thread.currentThread().isInterrupted) return null
                val backing = reusableBacking ?: return null
                val bins = prepared.bins
                val frames = prepared.frames
                val inputName = active.inputNames.firstOrNull() ?: return null
                val environment = OrtEnvironment.getEnvironment()
                val shape = longArrayOf(1, VocalSpectrogram.CHANNELS.toLong(), bins.toLong(), FIXED_FRAMES.toLong())

                // A fresh view per reader rather than rewinding one: FloatBuffer's own
                // rewind() and position(int) are Java 9 covariant overrides that
                // Android's FloatBuffer does not declare, so they compile against the
                // current SDK and throw NoSuchMethodError on the API 28 devices this
                // has to run on. asFloatBuffer() hands back a view at position 0 and
                // has been there since API 1.
                OnnxTensor.createTensor(environment, backing.asFloatBuffer(), shape).use { tensor ->
                    active.run(mapOf(inputName to tensor)).use { outputs ->
                        if (outputs.size() < 1) return null
                        // The output tensor's buffer, not `outputs.get(0).value`: that
                        // property boxes this [1, 2, bins, FIXED_FRAMES] result into
                        // one FloatArray per bin per channel — 4098 objects and ~16MB
                        // per call — when the only thing read from it is a band
                        // average.
                        val target = (outputs.get(0) as? OnnxTensor)?.floatBuffer ?: return null
                        val curve = reduceToBandCurve(backing.asFloatBuffer(), target, bins, frames)
                        AnalysisLog.warn(
                            "vocal mask $frames frames in ${System.currentTimeMillis() - started}ms",
                        )
                        curve
                    }
                }
            }.onFailure { AnalysisLog.warn("Vocal inference failed", it) }.getOrNull()
        }
    }

    /**
     * Writes the spectrogram into the model's fixed width, zero-padding each bin's tail.
     *
     * The stride changes as well as the length: the source is stored at `frames` per bin and the
     * model wants [FIXED_FRAMES], so this is a re-stride rather than an append.
     *
     * Sequential relative puts only. Seeking to each bin's start would be the obvious way to write
     * it, but that needs `FloatBuffer.position(int)`, which Android declares on `Buffer` alone;
     * writing the pad out explicitly keeps every call on a member that has existed since API 1.
     */
    private fun fillFixedFrames(into: FloatBuffer, values: FloatArray, bins: Int, frames: Int) {
        if (frames == FIXED_FRAMES) {
            into.put(values)
            return
        }
        val pad = FloatArray(FIXED_FRAMES - frames)
        for (channel in 0 until VocalSpectrogram.CHANNELS) {
            for (bin in 0 until bins) {
                into.put(values, (channel * bins + bin) * frames, frames)
                into.put(pad)
            }
        }
    }

    /**
     * Averages `mask = target / (mix + eps)` across a frequency band, then across channels.
     *
     * Band-averaging rather than a full per-bin mask: the only consumer is a single number per
     * instant (how vocal this moment is), so per-bin resolution would be work with no reader.
     * Only the frames carrying real audio are reduced; the padded tail's mask is meaningless and
     * folding it in would drag every short window toward silence.
     */
    private fun reduceToBandCurve(
        mix: FloatBuffer,
        target: FloatBuffer,
        bins: Int,
        usableFrames: Int,
    ): FloatArray {
        val lowBin = floor(LOW_HZ * VocalSpectrogram.fftSize / VocalSpectrogram.sampleRate)
            .toInt().coerceAtLeast(0)
        val highBin = ceil(HIGH_HZ * VocalSpectrogram.fftSize / VocalSpectrogram.sampleRate)
            .toInt().coerceAtMost(bins - 1)
        if (highBin <= lowBin || usableFrames <= 0) return FloatArray(0)

        val requiredElements = VocalSpectrogram.CHANNELS * bins * FIXED_FRAMES
        if (mix.limit() < requiredElements || target.limit() < requiredElements) {
            return FloatArray(0)
        }

        // Bulk-copy contiguous [channel, lowBin..highBin, FIXED_FRAMES] slices so we
        // do 2 bulk DirectByteBuffer reads per channel instead of ~680,000 indexed
        // JNI/ByteBuffer gets, and iterate in cache-friendly bin-major order.
        val bandBins = highBin - lowBin + 1
        val bandElements = bandBins * FIXED_FRAMES
        val mixSlice = FloatArray(bandElements)
        val targetSlice = FloatArray(bandElements)
        val sums = DoubleArray(usableFrames)
        val counts = IntArray(usableFrames)

        for (channel in 0 until VocalSpectrogram.CHANNELS) {
            val offset = (channel * bins + lowBin) * FIXED_FRAMES
            // Use Buffer.position(Int) on java.nio.Buffer (exists since API 1) so this
            // stays safe on Android API 26-28 without Java 9 FloatBuffer covariant overrides.
            (mix as java.nio.Buffer).position(offset)
            mix.get(mixSlice, 0, bandElements)
            (target as java.nio.Buffer).position(offset)
            target.get(targetSlice, 0, bandElements)

            var rowBase = 0
            for (b in 0 until bandBins) {
                for (frame in 0 until usableFrames) {
                    val m = mixSlice[rowBase + frame]
                    if (m > 1e-6f && m.isFinite()) {
                        val t = targetSlice[rowBase + frame]
                        if (t.isFinite()) {
                            val ratio = t / m
                            if (ratio.isFinite()) {
                                sums[frame] += ratio.coerceIn(0f, 1f)
                                counts[frame] += 1
                            }
                        }
                    }
                }
                rowBase += FIXED_FRAMES
            }
        }

        return FloatArray(usableFrames) { frame ->
            val c = counts[frame]
            if (c > 0) (sums[frame] / c).toFloat() else 0f
        }
    }

    fun release() {
        synchronized(lock) {
            runCatching { session?.close() }
            session = null
            sessionThreads = 0
            reusableBacking = null
        }
    }

    companion object {
        private const val TAG = "AmeVocalTracker"

        /** Cap intra-op worker threads to prevent starving audio/UI cores on mobile devices. */
        private const val MAX_INFERENCE_THREADS = 4

        /** The weights this tracker needs, named once for every build that ships them. */
        const val MODEL_ASSET = "vocals_umxhq_int8.onnx"

        /** The model's fixed input width, ~22.8 s, chosen upstream to cover a transition overlap. */
        const val FIXED_FRAMES = 960

        /** The band a vocal actually occupies; below and above it the mask says little. */
        private const val LOW_HZ = 200.0
        private const val HIGH_HZ = 4000.0
    }
}
