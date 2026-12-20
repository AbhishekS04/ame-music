package com.abhishek.ame.music.playback.smart

import kotlin.math.max
import kotlin.math.min

/**
 * Tail & ending musical-importance assessment computed from a track's neural
 * vocal windows, high-resolution RMS level windows, and full energy curve.
 *
 * The goal is to separate two completely different kinds of song endings that
 * simple volume thresholds cannot tell apart:
 * - **Clean / fading outros** (`"clean_outro"`): monotonically decaying
 *   instrumental tails where a long DJ beatmatch blend sounds seamless.
 * - **Protected endings** (`"vocal_tail"`, `"late_hook"`, `"soft_coda"`):
 *   final vocal lines, whispered/soft codas, dramatic pauses followed by a
 *   final note or drop, or late energy rebounds that must NOT be cut early.
 */
data class EndingSalience(
    /** Earliest timestamp (track seconds) at which it is safe for a transition to end. */
    val protectedTailEndTime: Double = 0.0,
    /** 0..1 score of how musically salient the final ~12s of the track is. */
    val tailSalience: Double = 0.0,
    /** Diagnostic & routing profile: "clean_outro", "vocal_tail", "late_hook", or "soft_coda". */
    val profile: String = "",
)

/**
 * Analyses the final ~30 seconds of a track to locate late vocals, late
 * musical surges/hooks, and soft codas, returning the hard tail protection
 * floor and salience score.
 */
fun assessEndingSalience(
    duration: Double,
    contentEnd: Double,
    energyCurve: List<EnergySample>,
    vocalActivityMask: List<Double>,
    vocalWindows: List<CurveWindow>,
    levelWindows: List<CurveWindow>,
): EndingSalience {
    val end = contentEnd.takeIf { it.isFinite() && it > 0.0 }
        ?: duration.takeIf { it.isFinite() && it > 0.0 }
        ?: return EndingSalience()
    if (end < 10.0) return EndingSalience()

    val tailWindowStart = max(0.0, end - TAIL_ANALYSIS_WINDOW_SECONDS)
    val lateWindowStart = max(0.0, end - LATE_WINDOW_SECONDS)

    // 1. High-resolution neural vocal tail scan (43 Hz Open-Unmix windows),
    // catching even soft/whispered final vocal lines below the clash threshold.
    val lastNeuralVocal = lastSustainedVocalTime(
        windows = vocalWindows,
        from = tailWindowStart,
        to = end,
    )
    // Fallback to coarse vocal mask when high-res windows aren't present.
    val lastCoarseVocal = if (lastNeuralVocal == null && vocalActivityMask.size == energyCurve.size) {
        energyCurve.indices.lastOrNull { idx ->
            val t = energyCurve[idx].time
            val v = vocalActivityMask[idx]
            t.isFinite() && t in tailWindowStart..end && v.isFinite() && v >= SOFT_VOCAL_THRESHOLD
        }?.let { energyCurve[it].time }
    } else {
        null
    }
    val lastVocalTime = lastNeuralVocal ?: lastCoarseVocal
    val vocalFloor = lastVocalTime?.let { min(end, it + VOCAL_TAIL_MARGIN_SECONDS) } ?: 0.0

    // 2. High-resolution 10 Hz RMS level analysis for late hooks/surges & soft codas.
    val fineTail = collectTailLevels(levelWindows, energyCurve, tailWindowStart, end)
    val trackRefLevel = referenceLevelOf(levelWindows, energyCurve)

    var lastSurgeTime: Double? = null
    var softCodaEnd: Double? = null
    var fadeScore = 0.0

    if (fineTail.size >= 8 && trackRefLevel > 0.05) {
        // Detect late energy surges / re-entries (e.g. final vocal tag, guitar hit,
        // beat return after a dramatic pause) in the final 18s.
        val lateSurgeStart = max(tailWindowStart, end - LATE_SURGE_LOOKBACK_SECONDS)
        for (i in 4 until fineTail.size) {
            val (t, level) = fineTail[i]
            if (t < lateSurgeStart) continue
            // Compare against preceding 1.5s bed
            val prevStart = max(0, i - 15)
            val prevEnd = max(prevStart + 1, i - 2)
            var prevSum = 0.0
            for (j in prevStart until prevEnd) prevSum += fineTail[j].second
            val prevMean = prevSum / (prevEnd - prevStart)
            // Level scale is -60..0 dBFS mapped onto 0..1, so +0.06 ≈ +3.6 dB jump.
            val jump = level - prevMean
            val audible = level >= max(SOFT_CODA_MIN_LEVEL, trackRefLevel - 0.30)
            if (audible && jump >= LATE_SURGE_MIN_JUMP) {
                lastSurgeTime = t
            }
        }

        // Measure whether the last 12s is monotonically fading out vs holding a steady coda.
        val finalSamples = fineTail.filter { it.first >= lateWindowStart }
        if (finalSamples.size >= 6) {
            val third = max(2, finalSamples.size / 3)
            val earlyMean = finalSamples.take(third).map { it.second }.average()
            val midMean = finalSamples.drop(third).take(third).map { it.second }.average()
            val lateMean = finalSamples.takeLast(third).map { it.second }.average()
            val totalDrop = earlyMean - lateMean
            val monotonic = earlyMean >= midMean - 0.015 && midMean >= lateMean - 0.015
            fadeScore = when {
                monotonic && totalDrop >= 0.14 -> 1.0
                monotonic && totalDrop >= 0.08 -> 0.7
                totalDrop >= 0.10 -> 0.45
                else -> 0.0
            }
            // Non-decaying soft coda: steady audible music near the very end without fading away.
            val lastAudible = finalSamples.lastOrNull { it.second >= SOFT_CODA_MIN_LEVEL }?.first
            if (lastAudible != null && fadeScore < 0.45 && lateMean >= SOFT_CODA_MIN_LEVEL) {
                softCodaEnd = min(end, lastAudible + CODA_TAIL_MARGIN_SECONDS)
            }
        }
    }

    val surgeFloor = lastSurgeTime?.let { min(end, it + SURGE_TAIL_MARGIN_SECONDS) } ?: 0.0
    val codaFloor = softCodaEnd ?: 0.0

    val protectedEnd = maxOf(vocalFloor, surgeFloor, codaFloor).coerceIn(0.0, end)

    // Compute tailSalience (0 = clean repetitive fade-out, 1 = active vocal/hook right at the end).
    val vocalProximity = if (lastVocalTime != null && lastVocalTime >= lateWindowStart) {
        ((lastVocalTime - lateWindowStart) / max(1.0, end - lateWindowStart)).coerceIn(0.0, 1.0)
    } else {
        0.0
    }
    val surgeProximity = if (lastSurgeTime != null && lastSurgeTime >= lateWindowStart) {
        ((lastSurgeTime - lateWindowStart) / max(1.0, end - lateWindowStart)).coerceIn(0.0, 1.0)
    } else {
        0.0
    }

    val salience = when {
        lastVocalTime != null && lastVocalTime >= end - 10.0 -> (0.72 + 0.28 * vocalProximity).coerceIn(0.0, 1.0)
        lastSurgeTime != null && lastSurgeTime >= end - 10.0 -> (0.68 + 0.30 * surgeProximity).coerceIn(0.0, 1.0)
        codaFloor >= end - 4.0 -> (0.60 - 0.30 * fadeScore).coerceIn(0.25, 0.85)
        fadeScore >= 0.7 -> (0.20 * (1.0 - fadeScore) + 0.15 * vocalProximity).coerceIn(0.0, 0.35)
        else -> (0.40 + 0.35 * max(vocalProximity, surgeProximity) - 0.25 * fadeScore).coerceIn(0.0, 1.0)
    }

    val profile = when {
        lastVocalTime != null && lastVocalTime >= end - 12.0 && vocalFloor >= surgeFloor -> "vocal_tail"
        lastSurgeTime != null && lastSurgeTime >= end - 12.0 -> "late_hook"
        codaFloor >= end - 4.0 && fadeScore < 0.45 -> "soft_coda"
        fadeScore >= 0.7 && protectedEnd <= end - 6.0 -> "clean_outro"
        else -> "standard_tail"
    }

    return EndingSalience(
        protectedTailEndTime = protectedEnd,
        tailSalience = salience,
        profile = profile,
    )
}

/**
 * Finds the last timestamp in [from]..[to] where the neural vocal curve stays
 * at or above [SOFT_VOCAL_THRESHOLD] for at least [MIN_VOCAL_SUSTAIN_SECONDS].
 */
private fun lastSustainedVocalTime(
    windows: List<CurveWindow>,
    from: Double,
    to: Double,
): Double? {
    var latest: Double? = null
    for (window in windows) {
        if (window.frameRate <= 0.0 || window.values.isEmpty()) continue
        if (window.endTime < from || window.startTime > to) continue
        val minFrames = max(2, (MIN_VOCAL_SUSTAIN_SECONDS * window.frameRate).toInt())
        var run = 0
        for (i in window.values.indices) {
            val t = window.startTime + i / window.frameRate
            if (t < from) continue
            if (t > to) break
            val v = window.values[i]
            if (v.isFinite() && v >= SOFT_VOCAL_THRESHOLD) {
                run++
                if (run >= minFrames) {
                    if (latest == null || t > latest) latest = t
                }
            } else {
                run = 0
            }
        }
    }
    return latest
}

private fun collectTailLevels(
    levelWindows: List<CurveWindow>,
    energyCurve: List<EnergySample>,
    from: Double,
    to: Double,
): List<Pair<Double, Double>> {
    val fine = mutableListOf<Pair<Double, Double>>()
    for (window in levelWindows) {
        if (window.frameRate <= 0.0 || window.values.isEmpty()) continue
        if (window.endTime < from || window.startTime > to) continue
        for (i in window.values.indices) {
            val t = window.startTime + i / window.frameRate
            if (t < from || t > to) continue
            val v = window.values[i].toDouble()
            if (v.isFinite()) fine += t to v.coerceIn(0.0, 1.0)
        }
    }
    if (fine.size >= 8) {
        fine.sortBy { it.first }
        return fine
    }
    // Fallback to coarse energy curve mapped onto levelFromRms scale
    return energyCurve.mapNotNull { sample ->
        if (!sample.time.isFinite() || sample.time !in from..to || !sample.energy.isFinite()) null
        else sample.time to levelFromRms(sample.energy)
    }
}

private fun referenceLevelOf(
    levelWindows: List<CurveWindow>,
    energyCurve: List<EnergySample>,
): Double {
    val all = mutableListOf<Double>()
    for (window in levelWindows) {
        for (v in window.values) {
            if (v.isFinite() && v > 0f) all += v.toDouble()
        }
    }
    if (all.isEmpty()) {
        for (s in energyCurve) {
            if (s.energy.isFinite() && s.energy > 0.0) all += levelFromRms(s.energy)
        }
    }
    if (all.isEmpty()) return 0.0
    all.sort()
    return all[((all.size - 1) * 0.85).toInt()]
}

private const val TAIL_ANALYSIS_WINDOW_SECONDS = 30.0
private const val LATE_WINDOW_SECONDS = 12.0
private const val LATE_SURGE_LOOKBACK_SECONDS = 18.0
private const val SOFT_VOCAL_THRESHOLD = 0.18
private const val MIN_VOCAL_SUSTAIN_SECONDS = 0.25
private const val VOCAL_TAIL_MARGIN_SECONDS = 1.25
private const val SURGE_TAIL_MARGIN_SECONDS = 1.15
private const val CODA_TAIL_MARGIN_SECONDS = 0.75
/** -42 dBFS on the 0..1 levelFromRms scale: (60 - 42) / 60 = 0.30. */
private const val SOFT_CODA_MIN_LEVEL = 0.30
/** +3.6 dB local jump on the 0..1 (-60..0 dBFS) level scale. */
private const val LATE_SURGE_MIN_JUMP = 0.06
