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
import java.nio.FloatBuffer
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Beat and downbeat tracking with the Beat This! model (CPJKU, ISMIR 2024).
 *
 * Why a model at all: tempo and *meter* are different problems. Autocorrelation reads tempo well,
 * but nothing in an autocorrelation says which of four beats is beat one, and a mix that enters on
 * beat three sounds wrong even when every beat lines up.
 *
 * Beat This! is the one that can be shipped: both its code and its trained weights are MIT. Most
 * published MIR weights, Essentia's included, are CC BY-NC-SA.
 *
 * Everything here is optional. A missing model, an unreadable graph, a rate mismatch, too few
 * peaks, all resolve to null, and the caller keeps whatever it had. A missing beat tracker
 * degrades transitions; a throwing one would break playback.
 */
class BeatTracker(
    /**
     * Where the model lives, resolved lazily.
     *
     * A path rather than a [Context]: this is the only thing the tracker ever
     * wanted the platform for, and each application already knows how to put
     * its own copy of the weights somewhere readable — unpacked from assets on
     * Android, from the jar's resources on the desktop.
     */
    private val modelPath: () -> String,
    /** How many threads inference may use; the beat and downbeat pass is the expensive one. */
    private val inferenceThreads: () -> Int,
) {

    /** A tracked grid on the analysed audio's own timeline, in seconds. */
    data class Grid(
        val beats: List<Double>,
        val downbeats: List<Double>,
        val bpm: Double,
        val beatInterval: Double,
        val firstBeat: Double,
        val beatConfidence: Double,
    )

    @Volatile private var session: OrtSession? = null
    @Volatile private var sessionThreads = 0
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
                AnalysisLog.warn("Beat model file missing or empty: ${file.absolutePath}")
                return null
            }
            OrtSession.SessionOptions().use { options ->
                options.setIntraOpNumThreads(threads)
                // Keep inter-op execution single-threaded so ORT does not spin up a
                // second thread pool that contends with real-time audio/UI threads.
                options.setInterOpNumThreads(1)
                options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                // Static memory pattern planning cuts per-layer malloc/free overhead
                // during inference while keeping the arena disabled; sessions are
                // released on idle TTL so background RAM returns to zero.
                options.setCPUArenaAllocator(false)
                options.setMemoryPatternOptimization(true)
                OrtEnvironment.getEnvironment().createSession(file.absolutePath, options).also {
                    session = it
                    sessionThreads = threads
                }
            }
        }.onFailure { AnalysisLog.warn("Beat model unavailable; falling back to no grid", it) }
            .getOrNull()
    }

    /**
     * Tracks [pcm], which must already be mono at [MelSpectrogram.sampleRate].
     *
     * [offsetSeconds] is added to every returned time, so a grid tracked on a decoded region maps
     * back onto the full track's timeline rather than starting at zero.
     */
    fun track(pcm: FloatArray, offsetSeconds: Double = 0.0): Grid? {
        if (pcm.isEmpty() || !offsetSeconds.isFinite() || Thread.currentThread().isInterrupted) {
            return null
        }
        val melStarted = System.currentTimeMillis()
        val spectrogram = MelSpectrogram.compute(pcm) ?: return null
        if (spectrogram.frames <= 0 || spectrogram.mels <= 0 || Thread.currentThread().isInterrupted) {
            return null
        }
        val melMs = System.currentTimeMillis() - melStarted

        val beatLogits = FloatArray(spectrogram.frames)
        val downbeatLogits = FloatArray(spectrogram.frames)
        val inferStarted = System.currentTimeMillis()
        val inferred = synchronized(lock) {
            if (Thread.currentThread().isInterrupted) return null
            val active = sessionLocked() ?: return null
            infer(active, spectrogram, beatLogits, downbeatLogits)
        }
        if (!inferred) return null
        AnalysisLog.warn(
            "mel ${melMs}ms (${spectrogram.frames} frames) " +
                "infer ${System.currentTimeMillis() - inferStarted}ms",
        )

        val fps = MelSpectrogram.frameRate
        if (!fps.isFinite() || fps <= 0.0) return null
        val beatFrames = pickPeaks(beatLogits)
        val beats = beatFrames.map { it / fps + offsetSeconds }
        if (beats.size < MIN_BEATS) return null

        val bpm = tempoFromBeats(beats)
        if (!bpm.isFinite() || bpm <= 0.0) return null

        val beatInterval = 60.0 / bpm
        val rawDownbeatFrames = pickPeaks(downbeatLogits)
        val downbeats = regularizeDownbeats(
            beats = beats,
            beatFrames = beatFrames,
            downbeatLogits = downbeatLogits,
            rawDownbeatTimes = rawDownbeatFrames.map { it / fps + offsetSeconds },
            beatInterval = beatInterval,
        )

        return Grid(
            beats = beats,
            downbeats = downbeats,
            bpm = bpm,
            beatInterval = beatInterval,
            firstBeat = beats.first(),
            beatConfidence = gridConfidence(
                beats,
                beatFrames.map { frame -> beatLogits.getOrElse(frame.roundToInt()) { 0f }.toDouble() },
            ),
        )
    }

    /**
     * Runs the model over the spectrogram in chunks, writing logits into the output arrays.
     *
     * The model reads 1500-frame chunks and has no context at their edges, so [BORDER_FRAMES] are
     * discarded from each side and chunks advance by the difference. The first and last chunk keep
     * their outer border, since there is no neighbouring chunk to supply it.
     */
    private fun infer(
        session: OrtSession,
        spectrogram: MelSpectrogram.Spectrogram,
        beatLogits: FloatArray,
        downbeatLogits: FloatArray,
    ): Boolean = runCatching {
        val environment = OrtEnvironment.getEnvironment()
        val mels = spectrogram.mels
        val name = session.inputNames.firstOrNull() ?: return false
        val stride = CHUNK_FRAMES - 2 * BORDER_FRAMES

        var start = 0
        while (start < spectrogram.frames) {
            if (Thread.currentThread().isInterrupted) return false
            val length = min(CHUNK_FRAMES, spectrogram.frames - start)
            // A chunk shorter than the border padding carries no usable centre.
            if (length <= 2 * BORDER_FRAMES && start > 0) break

            val inputArray = if (start == 0 && length == spectrogram.frames &&
                spectrogram.values.size == length * mels
            ) {
                spectrogram.values
            } else {
                spectrogram.values.copyOfRange(start * mels, (start + length) * mels)
            }
            val shape = longArrayOf(1, length.toLong(), mels.toLong())

            OnnxTensor.createTensor(environment, FloatBuffer.wrap(inputArray), shape).use { tensor ->
                session.run(mapOf(name to tensor)).use { outputs ->
                    if (outputs.size() < 2) return false
                    // Read the native float buffers directly with absolute get() instead of
                    // boxing via `value as Array<FloatArray>`, avoiding extra heap churn and
                    // staying compatible with API 26-28 FloatBuffer.
                    val beatBuf = (outputs.get(0) as? OnnxTensor)?.floatBuffer ?: return false
                    val downbeatBuf = (outputs.get(1) as? OnnxTensor)?.floatBuffer ?: return false
                    val available = min(beatBuf.limit(), downbeatBuf.limit())

                    val keepFrom = if (start == 0) 0 else BORDER_FRAMES
                    val keepTo = min(
                        available,
                        if (start + length >= spectrogram.frames) length else length - BORDER_FRAMES,
                    )
                    for (index in keepFrom until keepTo) {
                        val target = start + index
                        if (target >= beatLogits.size) break
                        val b = beatBuf.get(index)
                        val d = downbeatBuf.get(index)
                        beatLogits[target] = if (b.isFinite()) b else -10f
                        downbeatLogits[target] = if (d.isFinite()) d else -10f
                    }
                }
            }

            if (start + length >= spectrogram.frames) break
            start += stride
        }
        true
    }.onFailure { AnalysisLog.warn("Beat inference failed", it) }.getOrDefault(false)

    fun release() {
        synchronized(lock) {
            runCatching { session?.close() }
            session = null
            sessionThreads = 0
        }
    }

    companion object {
        private const val TAG = "AmeBeatTracker"

        /** Cap intra-op worker threads to prevent starving audio/UI cores on mobile devices. */
        private const val MAX_INFERENCE_THREADS = 4

        /**
         * The weights this tracker needs, named once for every build that ships them.
         *
         * The official final0 checkpoint with only its MatMuls quantized (int8, per channel); the
         * convolutions stay float. The earlier `beat_this_int8.onnx` quantized the convolutions
         * too and found no beats at all. A new name rather than the old one because the app
         * unpacks assets once by name and would keep serving the stale copy.
         */
        const val MODEL_ASSET = "beat_this_final0_q8.onnx"

        /** The broken earlier export, whose unpacked copy is deleted on first use of the new one. */
        const val RETIRED_MODEL_ASSET = "beat_this_int8.onnx"

        /** The window the model was trained on, and the margin discarded from each chunk's edges. */
        const val CHUNK_FRAMES = 1500
        const val BORDER_FRAMES = 6

        /**
         * Window length that costs exactly one inference. A window longer than this splits into
         * two chunks that mostly overlap, paying twice for barely more audio.
         */
        const val WINDOW_SECONDS = (CHUNK_FRAMES - 2 * BORDER_FRAMES) / 50.0

        /** A frame is a beat when it is the maximum of a seven-frame window and its logit positive. */
        private const val PEAK_WINDOW = 7
        private const val MIN_BEATS = 8

        /** Plausible musical tempo, used only to reject a grid the model clearly did not find. */
        private const val MIN_TEMPO = 40.0
        private const val MAX_TEMPO = 220.0

        private fun median(values: List<Double>): Double {
            if (values.isEmpty()) return 0.0
            val sorted = values.sorted()
            return sorted[sorted.size / 2]
        }

        /**
         * Frame indices that are local maxima over [PEAK_WINDOW] and positive, with runs of
         * adjacent peaks collapsed to their mean, then refined to sub-frame resolution.
         *
         * The refinement is not upstream's. The model's frame rate is 50 Hz, so an integer peak
         * quantizes every beat to 20 ms, fine for drawing a grid, but a large share of the flam
         * budget when beat-matching two tracks. Fitting a parabola through the peak and its
         * neighbours recovers where the maximum actually sits.
         */
        fun pickPeaks(logits: FloatArray): List<Double> {
            val half = PEAK_WINDOW / 2
            val peaks = ArrayList<Int>()
            for (index in logits.indices) {
                val value = logits[index]
                if (!value.isFinite() || value <= 0f) continue
                var isMaximum = true
                for (offset in -half..half) {
                    val neighbour = index + offset
                    if (neighbour < 0 || neighbour >= logits.size) continue
                    val nVal = logits[neighbour]
                    if (nVal.isFinite() && nVal > value) {
                        isMaximum = false
                        break
                    }
                }
                if (isMaximum) peaks += index
            }

            // Collapse adjacent frames that tied for the maximum onto their mean.
            val deduped = ArrayList<Int>()
            var index = 0
            while (index < peaks.size) {
                var mean = peaks[index].toDouble()
                var count = 1
                while (index + 1 < peaks.size && peaks[index + 1] - mean <= 1) {
                    index += 1
                    count += 1
                    mean += (peaks[index] - mean) / count
                }
                deduped += mean.roundToInt()
                index += 1
            }

            return deduped.map { frame ->
                if (frame <= 0 || frame + 1 >= logits.size) return@map frame.toDouble()
                val left = logits[frame - 1].toDouble()
                val centre = logits[frame].toDouble()
                val right = logits[frame + 1].toDouble()
                if (!left.isFinite() || !centre.isFinite() || !right.isFinite()) return@map frame.toDouble()
                val denominator = left - 2.0 * centre + right
                if (abs(denominator) <= 1e-9) return@map frame.toDouble()
                frame + (0.5 * (left - right) / denominator).coerceIn(-0.5, 0.5)
            }
        }

        /** Median inter-beat interval as a tempo, or 0 when it is not a plausible one. */
        fun tempoFromBeats(beats: List<Double>): Double {
            if (beats.size < MIN_BEATS) return 0.0
            val gaps = beats.zipWithNext { left, right -> right - left }.filter { it.isFinite() && it > 0.0 }
            if (gaps.size < MIN_BEATS - 1) return 0.0
            val rough = median(gaps)
            if (rough <= 0.0) return 0.0
            // A second pass over gaps close to the first estimate, so a few dropped beats do not
            // drag the interval.
            val kept = gaps.filter { abs(it - rough) <= rough * 0.2 }
            val interval = median(if (kept.size >= 4) kept else gaps)
            if (interval <= 0.0) return 0.0
            val bpm = 60.0 / interval
            return if (bpm in MIN_TEMPO..MAX_TEMPO) bpm else 0.0
        }

        /**
         * How far the grid can be trusted, 0..1: regularity of the spacing weighted by
         * decisiveness of the peaks.
         *
         * Multiplicative in [regular] rather than carrying a fixed additive floor: a
         * rubato acoustic track or speech segment with irregular beat spacing must score
         * low even when individual transients produce strong logits, so weak grids never
         * slip past beatmatch or LoopMix confidence gates.
         */
        fun gridConfidence(beats: List<Double>, peakLogits: List<Double>): Double {
            if (beats.size < MIN_BEATS) return 0.0
            val gaps = beats.zipWithNext { left, right -> right - left }.filter { it.isFinite() && it > 0.0 }
            if (gaps.isEmpty()) return 0.0
            val interval = median(gaps)
            if (interval <= 0.0) return 0.0

            // Fraction of gaps that are one steady beat rather than drift or a hole.
            val regular = gaps.count { abs(it - interval) <= interval * 0.1 }.toDouble() / gaps.size
            // Logits are unbounded; a median around 2 is a decisive peak, around 0 is not.
            val finiteLogits = peakLogits.filter { it.isFinite() }
            val medLogit = if (finiteLogits.isEmpty()) 0.0 else median(finiteLogits)
            val strength = 1.0 / (1.0 + exp(-(medLogit - 0.5)))
            return max(0.0, min(0.95, regular * (0.65 + 0.32 * strength)))
        }

        /**
         * Snaps predicted downbeats onto the beat grid and regularizes them with
         * a lightweight meter-aware Viterbi bar tracker (4/4 or 3/4).
         *
         * This eliminates isolated false downbeat spikes on beat 2/3 (which would
         * otherwise put a mix off-bar) and fills single missed downbeats during
         * drum fills, while still adapting cleanly to real turnaround bars or
         * genuine meter shifts.
         */
        fun regularizeDownbeats(
            beats: List<Double>,
            beatFrames: List<Double>,
            downbeatLogits: FloatArray,
            rawDownbeatTimes: List<Double>,
            beatInterval: Double,
        ): List<Double> {
            if (beats.isEmpty()) return emptyList()
            val maxSnap = if (beatInterval.isFinite() && beatInterval > 0.0) beatInterval * 0.4 else 0.25
            val rawSnapped = rawDownbeatTimes.mapNotNull { time ->
                val nearest = beats.minByOrNull { abs(it - time) } ?: return@mapNotNull null
                if (abs(nearest - time) <= maxSnap) nearest else null
            }.distinct().sorted()

            if (beats.size < MIN_BEATS || beatFrames.size != beats.size || downbeatLogits.isEmpty() ||
                !beatInterval.isFinite() || beatInterval <= 0.0
            ) {
                return rawSnapped
            }

            val gaps = beats.zipWithNext { a, b -> b - a }.filter { it.isFinite() && it > 0.0 }
            if (gaps.isEmpty()) return rawSnapped
            val regular = gaps.count { abs(it - beatInterval) <= beatInterval * 0.14 }.toDouble() / gaps.size
            if (regular < 0.65 || rawSnapped.size < 2) return rawSnapped

            // Per-beat downbeat probability from the peak downbeat logit in +-2 frames.
            val probs = DoubleArray(beats.size) { i ->
                val center = beatFrames[i].roundToInt().coerceIn(0, downbeatLogits.lastIndex)
                var best = Float.NEGATIVE_INFINITY
                val from = max(0, center - 2)
                val to = min(downbeatLogits.lastIndex, center + 2)
                for (k in from..to) {
                    val v = downbeatLogits[k]
                    if (v.isFinite() && v > best) best = v
                }
                if (best.isFinite()) 1.0 / (1.0 + exp(-best.toDouble())) else 0.0
            }

            // Pick meter (4/4 vs 3/4) by checking which meter+phase gives the cleanest
            // separation between downbeat probabilities and off-beat probabilities.
            var bestMeter = 4
            var bestSeparation = Double.NEGATIVE_INFINITY
            for (meter in intArrayOf(4, 3)) {
                val prior = if (meter == 4) 0.06 else 0.0
                for (phase in 0 until meter) {
                    var onSum = 0.0
                    var onCount = 0
                    var offSum = 0.0
                    var offCount = 0
                    for (i in probs.indices) {
                        if (i % meter == phase) {
                            onSum += probs[i]
                            onCount++
                        } else {
                            offSum += probs[i]
                            offCount++
                        }
                    }
                    if (onCount == 0 || offCount == 0) continue
                    val sep = (onSum / onCount) - (offSum / offCount) + prior
                    if (sep > bestSeparation) {
                        bestSeparation = sep
                        bestMeter = meter
                    }
                }
            }
            if (bestSeparation < 0.18) return rawSnapped

            // Viterbi DP over bar position 0..(bestMeter - 1), where state 0 is the downbeat.
            val m = bestMeter
            val n = beats.size
            val dp = Array(n) { DoubleArray(m) { Double.NEGATIVE_INFINITY } }
            val back = Array(n) { IntArray(m) }
            for (s in 0 until m) {
                dp[0][s] = if (s == 0) probs[0] * 1.8 - 0.45 else (1.0 - probs[0]) * 0.45
            }
            for (i in 1 until n) {
                val gap = beats[i] - beats[i - 1]
                val step = (gap / beatInterval).roundToInt().coerceIn(1, m)
                val stepExact = abs(gap - step * beatInterval) <= beatInterval * 0.28
                for (curr in 0 until m) {
                    val emit = if (curr == 0) probs[i] * 1.8 - 0.45 else (1.0 - probs[i]) * 0.45
                    var bestScore = Double.NEGATIVE_INFINITY
                    var bestPrev = 0
                    for (prev in 0 until m) {
                        val expected = (prev + step) % m
                        val trans = when {
                            curr == expected && step == 1 -> 0.0
                            curr == expected && stepExact -> -0.15
                            else -> -2.2
                        }
                        val candidate = dp[i - 1][prev] + trans + emit
                        if (candidate > bestScore) {
                            bestScore = candidate
                            bestPrev = prev
                        }
                    }
                    dp[i][curr] = bestScore
                    back[i][curr] = bestPrev
                }
            }

            var state = (0 until m).maxByOrNull { dp[n - 1][it] } ?: 0
            val states = IntArray(n)
            for (i in n - 1 downTo 0) {
                states[i] = state
                if (i > 0) state = back[i][state]
            }
            val regularized = ArrayList<Double>(n / m + 2)
            for (i in 0 until n) {
                if (states[i] == 0) regularized += beats[i]
            }
            return if (regularized.size >= 2) regularized else rawSnapped
        }
    }
}
