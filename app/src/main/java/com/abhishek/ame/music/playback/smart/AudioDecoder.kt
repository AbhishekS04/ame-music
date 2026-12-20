/*
 * Modeled on Orchard's own AudioDecoder (https://github.com/SFG5453/Orchard),
 * scoped down to the platform MediaCodec path — Orchard prefers a native
 * libopus decode with the platform decoder as its documented fallback; this
 * only needs the fallback, since Ame has no reason to carry a second
 * Opus decoder purely for background analysis.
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

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.SystemClock
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max

/**
 * Decodes a region of a cached track to mono float PCM, for [TrackAnalyzer].
 *
 * Only a region: a transition only ever reads the tail of the outgoing track
 * and the head of the incoming one, not either track in full, and decoding a
 * whole album's worth of audio to analyse thirty seconds of it would cost
 * battery for nothing.
 *
 * Everything here is best-effort. A codec that will not configure, a
 * container Android cannot parse, a stalled vendor decoder, an oversized
 * stream, or a region past the end — all return null cleanly, and the caller
 * falls back to no analysis, which the transition policy already handles as
 * its bottom rung.
 */
object AudioDecoder {

    private const val TAG = "AmeAudioDecoder"
    private const val TIMEOUT_US = 10_000L

    /**
     * Hard decode stall and wall-clock bounds so a corrupt stream or stuck
     * vendor MediaCodec can never deadlock the single-threaded analysis queue.
     */
    private const val MAX_STALL_CYCLES = 150
    private const val MIN_DECODE_TIMEOUT_MS = 12_000L
    private const val MAX_DECODE_TIMEOUT_MS = 45_000L

    /**
     * Memory guards against OOM on extreme-length DJ sets or high-sample-rate
     * lossless files: ~88 MB peak for mono whole-track decode and ~32 MB total
     * for stereo model/LoopMix regions.
     */
    private const val MAX_MONO_FRAMES = 22_000_000L
    private const val MAX_STEREO_FRAMES = 4_000_000L
    private const val MAX_CHANNELS = 16

    /** Android AudioFormat constants introduced in API 31, safe to match on API 26+. */
    private const val ENCODING_PCM_24BIT_PACKED = 21
    private const val ENCODING_PCM_32BIT = 22

    /** Decoded mono PCM at the container's own sample rate; the caller resamples. */
    data class Pcm(val samples: FloatArray, val sampleRate: Double)

    /**
     * Decoded planar stereo PCM at the container's own sample rate.
     *
     * Planar rather than interleaved because the only consumer is the vocal
     * front end, which wants one array per channel; a mono source is widened
     * by sharing the same samples on both sides, which is what the model was
     * trained to see for centre-panned material anyway.
     */
    data class StereoPcm(val left: FloatArray, val right: FloatArray, val sampleRate: Double)

    /**
     * Reads the audio duration a fully-cached container advertises, without
     * decoding it. Queue metadata isn't always trustworthy, so this is the
     * fallback [TrackAnalyzer] reaches for when a track's own duration is
     * missing or non-finite.
     */
    fun containerDurationSeconds(source: MediaDataSource): Double? {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(source)
            (0 until extractor.trackCount)
                .mapNotNull { index ->
                    val format = extractor.getTrackFormat(index)
                    val mime = format.getString(MediaFormat.KEY_MIME) ?: return@mapNotNull null
                    if (!mime.startsWith("audio/") || !format.containsKey(MediaFormat.KEY_DURATION)) {
                        return@mapNotNull null
                    }
                    format.getLong(MediaFormat.KEY_DURATION).takeIf { it > 0 }?.div(1_000_000.0)
                }
                .maxOrNull()
                ?.takeIf { it.isFinite() && it > 0 }
        } catch (error: Throwable) {
            Log.w(TAG, "Could not read duration from cached media", error)
            null
        } finally {
            runCatching { extractor.release() }
        }
    }

    /**
     * Decodes [startSeconds] to [endSeconds] of [source], downmixed to mono at
     * the container's native rate.
     *
     * The extractor seeks to the closest sync sample at or before the
     * requested start, so a little more audio than asked for may come back at
     * the front; the caller is given the real start via the returned offset
     * so frame indices still map to true track times.
     *
     * [abort] is polled once per pass of the decode loop; answering true
     * abandons the decode as if it had failed. A whole-track decode is the
     * longest single thing analysis does, and it holds tens of megabytes of
     * PCM while it runs, so the caller that no longer wants the answer wants
     * it stopped rather than merely ignored.
     */
    fun decodeRegion(
        source: MediaDataSource,
        startSeconds: Double,
        endSeconds: Double,
        abort: () -> Boolean = { false },
    ): Pair<Pcm, Double>? {
        val chunks = ArrayList<FloatArray>()
        var totalFrames = 0L
        var abortedByLimit = false
        val decoded = decodeRaw(
            source = source,
            startSeconds = startSeconds,
            endSeconds = endSeconds,
            abort = { abortedByLimit || abort() },
        ) { buffer, info, channels, _, encoding ->
            val chunk = toMono(buffer, info, channels, encoding)
            if (chunk == null) {
                abortedByLimit = true
                return@decodeRaw
            }
            if (chunk.isNotEmpty()) {
                totalFrames += chunk.size
                if (totalFrames > MAX_MONO_FRAMES) {
                    Log.w(TAG, "Mono decode exceeded $MAX_MONO_FRAMES frames; aborting to avoid OOM")
                    abortedByLimit = true
                    return@decodeRaw
                }
                chunks += chunk
            }
        } ?: return null
        if (abortedByLimit || totalFrames <= 0L) return null
        val flat = flatten(chunks) ?: return null
        return Pcm(flat, decoded.first) to decoded.second
    }

    /**
     * As [decodeRegion], but keeping the two channels apart.
     *
     * Only the vocal front end needs this: open-unmix was trained on stereo,
     * and handing it a duplicated mono mix throws away the very stereo
     * information it uses to tell a centred vocal from the instruments
     * around it.
     */
    fun decodeRegionStereo(
        source: MediaDataSource,
        startSeconds: Double,
        endSeconds: Double,
        abort: () -> Boolean = { false },
    ): Pair<StereoPcm, Double>? {
        val left = ArrayList<FloatArray>()
        val right = ArrayList<FloatArray>()
        var totalFrames = 0L
        var abortedByLimit = false
        val decoded = decodeRaw(
            source = source,
            startSeconds = startSeconds,
            endSeconds = endSeconds,
            abort = { abortedByLimit || abort() },
        ) { buffer, info, channels, _, encoding ->
            val added = toStereo(buffer, info, channels, encoding, left, right)
            if (added < 0) {
                abortedByLimit = true
                return@decodeRaw
            }
            if (added > 0) {
                totalFrames += added
                if (totalFrames > MAX_STEREO_FRAMES) {
                    Log.w(TAG, "Stereo decode exceeded $MAX_STEREO_FRAMES frames; aborting to avoid OOM")
                    abortedByLimit = true
                    return@decodeRaw
                }
            }
        } ?: return null
        if (abortedByLimit || totalFrames <= 0L) return null
        val flatLeft = flatten(left) ?: return null
        val flatRight = flatten(right) ?: return null
        return StereoPcm(flatLeft, flatRight, decoded.first) to decoded.second
    }

    /**
     * As [decodeRegion], but handing each decoded mono chunk to [onChunk] instead
     * of keeping it, so a caller that only reduces the audio never holds the
     * region. Returns the output rate paired with the region's real start.
     */
    fun streamRegion(
        source: MediaDataSource,
        startSeconds: Double,
        endSeconds: Double,
        abort: () -> Boolean = { false },
        onChunk: (samples: FloatArray, atSeconds: Double, sampleRate: Int) -> Unit,
    ): Pair<Double, Double>? {
        var encodingError = false
        val decoded = decodeRaw(
            source = source,
            startSeconds = startSeconds,
            endSeconds = endSeconds,
            abort = { encodingError || abort() },
        ) { buffer, info, channels, rate, encoding ->
            val mono = toMono(buffer, info, channels, encoding)
            if (mono == null) {
                encodingError = true
                return@decodeRaw
            }
            if (mono.isNotEmpty()) {
                onChunk(mono, max(0L, info.presentationTimeUs) / 1_000_000.0, rate)
            }
        } ?: return null
        return if (encodingError) null else decoded
    }

    /**
     * Concatenates [chunks] into one contiguous buffer, clearing [chunks]
     * immediately so the caller releases intermediate chunk arrays before any
     * subsequent allocation (e.g., the second stereo channel).
     */
    private fun flatten(chunks: MutableList<FloatArray>): FloatArray? {
        var total = 0L
        for (chunk in chunks) total += chunk.size
        if (total <= 0L || total > Int.MAX_VALUE) {
            chunks.clear()
            return null
        }
        return try {
            val samples = FloatArray(total.toInt())
            var offset = 0
            for (i in chunks.indices) {
                val chunk = chunks[i]
                chunk.copyInto(samples, offset)
                offset += chunk.size
                chunks[i] = EMPTY_FLOATS
            }
            chunks.clear()
            samples
        } catch (oom: OutOfMemoryError) {
            chunks.clear()
            Log.w(TAG, "OOM flattening $total decoded samples", oom)
            null
        }
    }

    /**
     * Runs the decode loop, handing each output buffer to [onBuffer], and
     * returns the output sample rate paired with the region's real start.
     *
     * Shared by the mono and stereo entry points so there is one dequeue loop
     * to get right rather than two that can drift apart; all that differs
     * between them is how a buffer is reduced, which is what [onBuffer] owns.
     */
    private fun decodeRaw(
        source: MediaDataSource,
        startSeconds: Double,
        endSeconds: Double,
        abort: () -> Boolean,
        onBuffer: (ByteBuffer, MediaCodec.BufferInfo, Int, Int, Int) -> Unit,
    ): Pair<Double, Double>? {
        if (!startSeconds.isFinite() || !endSeconds.isFinite() || endSeconds <= startSeconds) return null
        val safeStart = max(0.0, startSeconds)
        val requestedDuration = endSeconds - safeStart
        if (requestedDuration <= 0.0) return null

        val decodeTimeoutMs = (requestedDuration * 250.0).toLong()
            .coerceIn(MIN_DECODE_TIMEOUT_MS, MAX_DECODE_TIMEOUT_MS)
        val deadlineMs = SystemClock.elapsedRealtime() + decodeTimeoutMs

        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(source)
            val trackIndex = (0 until extractor.trackCount).firstOrNull { index ->
                extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: return null
            extractor.selectTrack(trackIndex)
            val format = extractor.getTrackFormat(trackIndex)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return null

            val startUs = (safeStart * 1_000_000.0).toLong()
            val endUs = (endSeconds * 1_000_000.0).toLong()
            extractor.seekTo(startUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)

            codec = runCatching { MediaCodec.createDecoderByType(mime) }
                .onFailure { Log.w(TAG, "No decoder for $mime", it) }
                .getOrNull() ?: return null
            codec.configure(format, null, null, 0)
            codec.start()

            val bufferInfo = MediaCodec.BufferInfo()
            var outputChannels = (format.intOrNull(MediaFormat.KEY_CHANNEL_COUNT) ?: 1)
                .coerceIn(1, MAX_CHANNELS)
            var outputRate = format.intOrNull(MediaFormat.KEY_SAMPLE_RATE) ?: 0
            var outputEncoding = format.intOrNull(MediaFormat.KEY_PCM_ENCODING)
                ?: AudioFormat.ENCODING_PCM_16BIT
            var actualStartSeconds = -1.0
            var sawFirstSample = false
            var extractorExhausted = false
            var inputDone = false
            var outputDone = false
            var stallCycles = 0

            while (!outputDone) {
                // Polled at the top of the loop rather than only around the
                // model passes that follow: everything decoded so far goes with
                // it, and on a long track that is most of what the analysis
                // costs in both time and heap. `finally` still tears the codec
                // and extractor down.
                if (abort() || Thread.currentThread().isInterrupted) return null
                if (SystemClock.elapsedRealtime() > deadlineMs) {
                    Log.w(TAG, "Decode timed out after ${decodeTimeoutMs}ms for [$safeStart, $endSeconds)")
                    return null
                }

                // Every free input slot is filled, and every ready output
                // drained, before anything waits. Feeding one packet and then
                // blocking for its frame left the loop waiting on the codec's
                // latency once per 20 ms Opus frame: about 6 ms each, which is
                // most of what decoding a region cost. It only blocks now when
                // neither side could move.
                var progressed = false
                while (!inputDone) {
                    val inputIndex = codec.dequeueInputBuffer(0L)
                    if (inputIndex < 0) break
                    val inputBuffer = codec.getInputBuffer(inputIndex) ?: break
                    progressed = true
                    if (extractorExhausted) {
                        codec.queueInputBuffer(inputIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                        break
                    }
                    val sampleSize = extractor.readSampleData(inputBuffer, 0)
                    val sampleTimeUs = extractor.sampleTime
                    if (sampleSize <= 0 || (sampleTimeUs >= 0L && sampleTimeUs > endUs)) {
                        codec.queueInputBuffer(inputIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        codec.queueInputBuffer(inputIndex, 0, sampleSize, max(0L, sampleTimeUs), 0)
                        if (!extractor.advance()) {
                            extractorExhausted = true
                        }
                    }
                }

                var outputProgressed = false
                var timeout = if (progressed) 0L else TIMEOUT_US
                while (!outputDone) {
                    val outputIndex = codec.dequeueOutputBuffer(bufferInfo, timeout)
                    if (outputIndex == MediaCodec.INFO_TRY_AGAIN_LATER) break
                    timeout = 0L
                    outputProgressed = true
                    when (outputIndex) {
                        MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val newFormat = codec.outputFormat
                            outputRate = newFormat.intOrNull(MediaFormat.KEY_SAMPLE_RATE) ?: outputRate
                            outputChannels = (newFormat.intOrNull(MediaFormat.KEY_CHANNEL_COUNT) ?: outputChannels)
                                .coerceIn(1, MAX_CHANNELS)
                            outputEncoding = newFormat.intOrNull(MediaFormat.KEY_PCM_ENCODING) ?: outputEncoding
                            if (!isSupportedEncoding(outputEncoding)) {
                                Log.w(TAG, "Unsupported decoded PCM encoding: $outputEncoding")
                                return null
                            }
                        }
                        MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED -> Unit
                        else -> if (outputIndex >= 0) {
                            val isEos = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                            if (isEos) outputDone = true
                            if (bufferInfo.size > 0 && bufferInfo.offset >= 0) {
                                if (!sawFirstSample) {
                                    actualStartSeconds = max(0L, bufferInfo.presentationTimeUs) / 1_000_000.0
                                    sawFirstSample = true
                                }
                                codec.getOutputBuffer(outputIndex)?.let { output ->
                                    if (bufferInfo.offset + bufferInfo.size <= output.capacity()) {
                                        onBuffer(output, bufferInfo, outputChannels, outputRate, outputEncoding)
                                    }
                                }
                                if (bufferInfo.presentationTimeUs > endUs) outputDone = true
                            }
                            codec.releaseOutputBuffer(outputIndex, false)
                            if (abort()) return null
                        }
                    }
                }

                if (progressed || outputProgressed) {
                    stallCycles = 0
                } else if (++stallCycles >= MAX_STALL_CYCLES) {
                    Log.w(TAG, "Decode stalled for $stallCycles cycles (inputDone=$inputDone); aborting")
                    return null
                }
            }

            if (!sawFirstSample || outputRate <= 0) return null
            return outputRate.toDouble() to actualStartSeconds
        } catch (error: Throwable) {
            Log.w(TAG, "Region decode failed", error)
            return null
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun isSupportedEncoding(encoding: Int): Boolean = when (encoding) {
        AudioFormat.ENCODING_PCM_16BIT,
        AudioFormat.ENCODING_PCM_FLOAT,
        AudioFormat.ENCODING_PCM_8BIT,
        ENCODING_PCM_24BIT_PACKED,
        ENCODING_PCM_32BIT -> true
        else -> false
    }

    private fun bytesPerSample(encoding: Int): Int = when (encoding) {
        AudioFormat.ENCODING_PCM_8BIT -> 1
        AudioFormat.ENCODING_PCM_16BIT -> 2
        ENCODING_PCM_24BIT_PACKED -> 3
        AudioFormat.ENCODING_PCM_FLOAT, ENCODING_PCM_32BIT -> 4
        else -> 0
    }

    /** Downmixes one linear-PCM output buffer to mono float in [-1, 1], or null if unsupported. */
    private fun toMono(
        buffer: ByteBuffer,
        info: MediaCodec.BufferInfo,
        channels: Int,
        encoding: Int,
    ): FloatArray? {
        val bps = bytesPerSample(encoding)
        if (bps <= 0) return null
        val safeChannels = max(1, channels)
        val bytesPerFrame = bps * safeChannels
        val frames = info.size / bytesPerFrame
        if (frames <= 0) return EMPTY_FLOATS

        val view = buffer.duplicate().apply {
            order(ByteOrder.LITTLE_ENDIAN)
            position(info.offset)
            limit(info.offset + frames * bytesPerFrame)
        }
        val mono = FloatArray(frames)
        val invChannels = 1f / safeChannels
        when (encoding) {
            AudioFormat.ENCODING_PCM_16BIT -> {
                val shorts = view.asShortBuffer()
                val totalShorts = frames * safeChannels
                val tmp = ShortArray(totalShorts)
                shorts.get(tmp)
                val scale = invChannels / 32768f
                when (safeChannels) {
                    2 -> {
                        var s = 0
                        for (index in 0 until frames) {
                            mono[index] = (tmp[s].toInt() + tmp[s + 1].toInt()) * scale
                            s += 2
                        }
                    }
                    1 -> {
                        for (index in 0 until frames) {
                            mono[index] = tmp[index].toInt() * scale
                        }
                    }
                    else -> {
                        var s = 0
                        for (index in 0 until frames) {
                            var sum = 0
                            for (c in 0 until safeChannels) sum += tmp[s++].toInt()
                            mono[index] = sum * scale
                        }
                    }
                }
            }
            AudioFormat.ENCODING_PCM_FLOAT -> {
                val floats = view.asFloatBuffer()
                val tmp = FloatArray(frames * safeChannels)
                floats.get(tmp)
                var s = 0
                for (index in 0 until frames) {
                    var sum = 0f
                    for (c in 0 until safeChannels) {
                        val v = tmp[s++]
                        if (v.isFinite()) sum += v
                    }
                    mono[index] = (sum * invChannels).coerceIn(-1f, 1f)
                }
            }
            AudioFormat.ENCODING_PCM_8BIT -> {
                val scale = invChannels / 128f
                for (index in 0 until frames) {
                    var sum = 0
                    for (c in 0 until safeChannels) sum += (view.get().toInt() and 0xFF) - 128
                    mono[index] = sum * scale
                }
            }
            ENCODING_PCM_24BIT_PACKED -> {
                val scale = invChannels / 8_388_608f
                for (index in 0 until frames) {
                    var sum = 0L
                    for (c in 0 until safeChannels) sum += readSigned24(view)
                    mono[index] = sum * scale
                }
            }
            ENCODING_PCM_32BIT -> {
                val ints = view.asIntBuffer()
                val scale = invChannels / 2_147_483_648.0
                for (index in 0 until frames) {
                    var sum = 0L
                    for (c in 0 until safeChannels) sum += ints.get()
                    mono[index] = (sum * scale).toFloat()
                }
            }
            else -> return null
        }
        return mono
    }

    /**
     * Splits one linear-PCM output buffer into planar left/right float in
     * [-1, 1], appending each to its own accumulator. Returns the frame count
     * appended, or -1 if the encoding is unsupported.
     *
     * A mono source is widened by giving both sides the same samples, and
     * anything above two channels keeps only the first two: the model's input
     * is stereo, and a downmix of a 5.1 track would put the centre channel —
     * where the vocal usually is — into both sides at half level, which is
     * the opposite of helpful for telling a vocal apart from the bed.
     */
    private fun toStereo(
        buffer: ByteBuffer,
        info: MediaCodec.BufferInfo,
        channels: Int,
        encoding: Int,
        left: MutableList<FloatArray>,
        right: MutableList<FloatArray>,
    ): Int {
        val bps = bytesPerSample(encoding)
        if (bps <= 0) return -1
        val safeChannels = max(1, channels)
        val bytesPerFrame = bps * safeChannels
        val frames = info.size / bytesPerFrame
        if (frames <= 0) return 0

        val view = buffer.duplicate().apply {
            order(ByteOrder.LITTLE_ENDIAN)
            position(info.offset)
            limit(info.offset + frames * bytesPerFrame)
        }
        val leftChunk = FloatArray(frames)
        val rightChunk = FloatArray(frames)
        val extraChannels = safeChannels - 2

        when (encoding) {
            AudioFormat.ENCODING_PCM_16BIT -> {
                val shorts = view.asShortBuffer()
                val tmp = ShortArray(frames * safeChannels)
                shorts.get(tmp)
                val inv = 1f / 32768f
                when (safeChannels) {
                    2 -> {
                        var s = 0
                        for (index in 0 until frames) {
                            leftChunk[index] = tmp[s].toInt() * inv
                            rightChunk[index] = tmp[s + 1].toInt() * inv
                            s += 2
                        }
                    }
                    1 -> {
                        for (index in 0 until frames) {
                            val v = tmp[index].toInt() * inv
                            leftChunk[index] = v
                            rightChunk[index] = v
                        }
                    }
                    else -> {
                        var s = 0
                        for (index in 0 until frames) {
                            leftChunk[index] = tmp[s].toInt() * inv
                            rightChunk[index] = tmp[s + 1].toInt() * inv
                            s += safeChannels
                        }
                    }
                }
            }
            AudioFormat.ENCODING_PCM_FLOAT -> {
                val floats = view.asFloatBuffer()
                val tmp = FloatArray(frames * safeChannels)
                floats.get(tmp)
                var s = 0
                for (index in 0 until frames) {
                    val rawL = tmp[s]
                    val l = if (rawL.isFinite()) rawL.coerceIn(-1f, 1f) else 0f
                    val r = if (safeChannels > 1) {
                        val rawR = tmp[s + 1]
                        if (rawR.isFinite()) rawR.coerceIn(-1f, 1f) else 0f
                    } else {
                        l
                    }
                    s += safeChannels
                    leftChunk[index] = l
                    rightChunk[index] = r
                }
            }
            AudioFormat.ENCODING_PCM_8BIT -> {
                for (index in 0 until frames) {
                    val l = ((view.get().toInt() and 0xFF) - 128) / 128f
                    val r = if (safeChannels > 1) ((view.get().toInt() and 0xFF) - 128) / 128f else l
                    if (extraChannels > 0) view.position(view.position() + extraChannels)
                    leftChunk[index] = l
                    rightChunk[index] = r
                }
            }
            ENCODING_PCM_24BIT_PACKED -> {
                for (index in 0 until frames) {
                    val l = readSigned24(view) / 8_388_608f
                    val r = if (safeChannels > 1) readSigned24(view) / 8_388_608f else l
                    if (extraChannels > 0) view.position(view.position() + extraChannels * 3)
                    leftChunk[index] = l
                    rightChunk[index] = r
                }
            }
            ENCODING_PCM_32BIT -> {
                val ints = view.asIntBuffer()
                for (index in 0 until frames) {
                    val l = (ints.get() / 2_147_483_648.0).toFloat()
                    val r = if (safeChannels > 1) (ints.get() / 2_147_483_648.0).toFloat() else l
                    for (c in 0 until extraChannels) ints.get()
                    leftChunk[index] = l
                    rightChunk[index] = r
                }
            }
            else -> return -1
        }
        left += leftChunk
        right += rightChunk
        return frames
    }

    private fun readSigned24(buffer: ByteBuffer): Int {
        val b0 = buffer.get().toInt() and 0xFF
        val b1 = buffer.get().toInt() and 0xFF
        val b2 = buffer.get().toInt() // sign-extended MSB
        return (b2 shl 16) or (b1 shl 8) or b0
    }

    private val EMPTY_FLOATS = FloatArray(0)

    private fun MediaFormat.intOrNull(key: String): Int? = if (containsKey(key)) getInteger(key) else null
}
