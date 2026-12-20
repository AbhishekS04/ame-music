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

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * The confidence-aware transition policy.
 *
 * Analysis happens ahead of playback (see [TrackAnalyzer]), and the runtime
 * only decides how ambitious a transition the stored evidence can support.
 * Ambition degrades in explicit tiers as certainty falls (see
 * [TransitionTier]) rather than letting one engine quietly do beat math on
 * junk data.
 *
 * Every judgement here is made from stored analysis fields and their
 * confidences; nothing in this file touches PCM.
 */

/**
 * Below this the analyzer's beat grid is treated as a guess, and no renderer
 * may stretch or phase-align against it. Catalog tempo lookups merge in with
 * `beatConfidence` 0, so a metadata BPM alone can never authorize
 * beat-matching.
 */
const val MIN_BEATMATCH_CONFIDENCE = 0.62

/**
 * Below this on both tracks, even the DJ-assisted crossfade (beat-quantized
 * anchors, EQ handoff) is off the table and the mix degrades to a plain fade.
 */
const val MIN_DJ_CONFIDENCE = 0.35

/** One octave either side of a typical dance tempo; outside this the analysis is noise. */
const val MIN_BPM = 40.0
const val MAX_BPM = 220.0

/**
 * The blend's transparent stretch window: the incoming song may be slowed down
 * by at most 8% and sped up by at most 12% to meet the outgoing tempo. Tightened
 * to match Android Sonic's clean range and CrossfadeController.MAX_TOTAL_SPEED_UP
 * so beatmatched blends never produce audible tempo jumps or formant smear;
 * wider gaps cleanly degrade to a DJ filter mix (or a LoopMix tempo ramp).
 */
const val MIN_INCOMING_RATE = 0.92
const val MAX_INCOMING_RATE = 1.12

/**
 * The rate the incoming song plays at to meet [outgoingBpm] (its tempo folded
 * into the outgoing octave first): above 1 speeds it up.
 */
fun incomingRateBetween(outgoingBpm: Double, incomingBpm: Double): Double {
    if (outgoingBpm <= 0 || incomingBpm <= 0) return Double.NaN
    return outgoingBpm / alignTempoOctave(outgoingBpm, incomingBpm)
}

/** Whether a blend can beatmatch this pair inside [MIN_INCOMING_RATE]..[MAX_INCOMING_RATE]. */
fun stretchReachable(outgoingBpm: Double, incomingBpm: Double): Boolean {
    val rate = incomingRateBetween(outgoingBpm, incomingBpm)
    return rate.isFinite() && rate >= MIN_INCOMING_RATE - 1e-9 && rate <= MAX_INCOMING_RATE + 1e-9
}

/**
 * A vocal-activity mask value at or above this counts as singing.
 *
 * Measured on the open-unmix mask (Hymn for the Weekend, 2026-10-23): a clear
 * chorus reads 0.57–0.71, a soft verse over the music 0.2–0.4, an instrumental
 * break 0.02–0.15. The old 0.6 called a soft verse instrumental. The DSP
 * fallback mask is rescaled onto this scale when it is stored (see
 * [heuristicVocalOnModelScale]), and unmeasured instants are stored just under
 * it, so neither trips vocal logic on its own.
 */
const val VOCAL_ACTIVE_THRESHOLD = 0.25

/**
 * The DSP heuristic's vocal value, moved onto the model's scale: its own
 * decision boundary (0.6, where it was tuned) lands on [VOCAL_ACTIVE_THRESHOLD],
 * linearly on either side, so it decides exactly what it used to.
 */
fun heuristicVocalOnModelScale(value: Double): Double {
    if (!value.isFinite()) return value
    val v = value.coerceIn(0.0, 1.0)
    return if (v < HEURISTIC_VOCAL_THRESHOLD) {
        v / HEURISTIC_VOCAL_THRESHOLD * VOCAL_ACTIVE_THRESHOLD
    } else {
        VOCAL_ACTIVE_THRESHOLD + (v - HEURISTIC_VOCAL_THRESHOLD) / (1 - HEURISTIC_VOCAL_THRESHOLD) * (1 - VOCAL_ACTIVE_THRESHOLD)
    }
}

/** Where the DSP heuristic was tuned to call a frame sung. */
private const val HEURISTIC_VOCAL_THRESHOLD = 0.6

/**
 * How much of the outgoing track's remaining *music* a transition may skip by
 * ending before its content does. A transition is allowed to leave a short
 * tail unplayed; it is not allowed to cut the song short.
 */
const val MAX_DISCARDED_MUSIC_SECONDS = 12.0

/**
 * Fraction of a track's own loud-end reference below which a sample counts as
 * silence rather than music, so a genuine gap costs nothing against the budget.
 */
private const val AUDIBLE_ENERGY_FRACTION = 0.1

/**
 * How much each candidate type is trusted as an entry point before scoring.
 * Drops are where an arrangement arrives, so they dominate; a pickup is just
 * "the file starts making sound" and a phrase boundary is only a grid line.
 */
private val MIX_IN_TYPE_WEIGHT = mapOf(
    "main_drop" to 0.5,
    "intro_drop" to 0.4,
    "pickup" to 0.15,
    "phrase" to 0.1,
)

/**
 * Mirrors the analyzer's own scoring of mix-out candidates, used when an
 * analysis carries the scalar fields but not the candidate list.
 */
private val MIX_OUT_TYPE_SCORE = mapOf(
    "energy_cliff" to 0.95,
    "interior_mix_out" to 0.95,
    "outro_start" to 0.9,
    "content_end" to 0.75,
)

/** Non-finite guards, matching the desktop planner's coercion of `NaN`/`Infinity` to zero. */
 fun Double.orZero(): Double = if (isFinite()) this else 0.0

 fun Double?.orZero(): Double = if (this != null && isFinite()) this else 0.0

 fun clamp(value: Double, min: Double, max: Double): Double =
    if (value.isFinite()) max(min, min(max, value)) else min

/**
 * Halves or doubles [incomingBpm] until it is as close as possible to
 * [outgoingBpm], the way a DJ counts a 63 BPM track against a 126 BPM one.
 */
fun alignTempoOctave(outgoingBpm: Double, incomingBpm: Double): Double {
    if (outgoingBpm <= 0 || incomingBpm <= 0) return incomingBpm
    var aligned = incomingBpm
    while (aligned / outgoingBpm > 1.5) aligned /= 2
    while (aligned / outgoingBpm < 0.67) aligned *= 2
    return aligned
}

/**
 * Mean vocal activity over [start]..[end] on a track's own timeline, or null
 * when the analysis carries no usable mask there. The mask is indexed against
 * [TrackAnalysis.energyCurve] times.
 */
fun vocalActivityBetween(analysis: TrackAnalysis, start: Double, end: Double): Double? {
    val mask = analysis.vocalActivityMask
    val curve = analysis.energyCurve
    if (mask.isEmpty() || mask.size != curve.size || end <= start) return null
    var sum = 0.0
    var count = 0
    for (index in mask.indices) {
        val time = curve[index].time
        if (!time.isFinite() || time < start || time > end) continue
        val value = mask[index]
        if (!value.isFinite()) continue
        sum += value
        count += 1
    }
    return if (count > 0) sum / count else null
}

/**
 * Both windows measurably singing at once. Null means "no evidence", which
 * never blocks; absence of a mask is not absence of a vocal, but acting on it
 * would punish every track a fallback analyzer handled.
 */
fun isVocalClash(outgoingActivity: Double?, incomingActivity: Double?): Boolean =
    outgoingActivity != null &&
        incomingActivity != null &&
        outgoingActivity >= VOCAL_ACTIVE_THRESHOLD &&
        incomingActivity >= VOCAL_ACTIVE_THRESHOLD

/**
 * How strongly two windows sing over each other: 0 for nothing worth acting on,
 * 1 for two fully vocal passages landing on one another.
 *
 * [isVocalClash]'s graded counterpart, and the reason for having both. A boolean
 * is the right shape for a routing decision — shorten the overlap or don't — but
 * it is the wrong shape for the renderer, which has to decide *how hard* to pull
 * the two voices apart. A pair scraping over the threshold and two choruses
 * colliding are the same `true` and want visibly different treatment.
 *
 * Governed by the quieter of the two, because a clash needs both sides: an
 * instrumental passage under a vocal is not a clash however loud the vocal is,
 * and taking a mean would let one strong side manufacture one.
 *
 * Null on either side is no evidence and answers zero, which leaves whatever the
 * caller would have done anyway. Absence of a mask is not absence of a vocal —
 * but acting on it would filter every track a fallback analyzer handled.
 */
fun vocalOverlapAmount(outgoingActivity: Double?, incomingActivity: Double?): Double {
    if (outgoingActivity == null || incomingActivity == null) return 0.0
    val both = min(outgoingActivity, incomingActivity)
    if (both <= VOCAL_ACTIVE_THRESHOLD) return 0.0
    return ((both - VOCAL_ACTIVE_THRESHOLD) / (1.0 - VOCAL_ACTIVE_THRESHOLD)).coerceIn(0.0, 1.0)
}

/**
 * The fraction of a planned overlap where **both** tracks are singing at the
 * same instant, or null when either side has no mask.
 *
 * Why this exists alongside [vocalActivityBetween]: that one answers with a
 * *mean* over the window, and a mean is the wrong statistic for a clash. Twelve
 * seconds holding three seconds of vocal and nine of instrumental averages well
 * under [VOCAL_ACTIVE_THRESHOLD] and reads as clear — while the listener plainly
 * hears two voices for those three seconds. Every clash short of about half the
 * overlap was being averaged into silence, which is why a transition could be
 * planned as clean and still land two vocals on top of each other.
 *
 * Instant by instant instead. The outgoing track's own energy-curve samples are
 * the clock; each is mapped onto the incoming timeline through [rate], because a
 * stretched incoming track covers proportionally more of its own timeline in the
 * same wall-clock second. Unmeasured regions sit at the analyzer's neutral 0.5,
 * below the threshold, so they count as "not singing" rather than as evidence.
 *
 * Both curves are time-ascending, so the incoming index only ever moves forward:
 * this is one pass over each, not a search per sample.
 */
fun simultaneousVocalFraction(
    outgoing: TrackAnalysis,
    incoming: TrackAnalysis,
    outStart: Double,
    outEnd: Double,
    inStart: Double,
    rate: Double,
): Double? {
    val outMask = outgoing.vocalActivityMask
    val outCurve = outgoing.energyCurve
    val inMask = incoming.vocalActivityMask
    val inCurve = incoming.energyCurve
    if (outMask.isEmpty() || outMask.size != outCurve.size) return null
    if (inMask.isEmpty() || inMask.size != inCurve.size) return null
    if (outEnd <= outStart) return null
    val step = if (rate.isFinite() && rate > 0) rate else 1.0

    var inIndex = 0
    var both = 0
    var total = 0
    for (index in outMask.indices) {
        val time = outCurve[index].time
        if (!time.isFinite() || time < outStart) continue
        if (time > outEnd) break
        total += 1
        val outVal = outMask[index]
        if (!outVal.isFinite() || outVal < VOCAL_ACTIVE_THRESHOLD) continue
        val target = inStart + (time - outStart) * step
        while (inIndex + 1 < inCurve.size && inCurve[inIndex + 1].time <= target) inIndex += 1
        val inVal = inMask[inIndex]
        if (inVal.isFinite() && inVal >= VOCAL_ACTIVE_THRESHOLD) both += 1
    }
    return if (total > 0) both.toDouble() / total else null
}

/**
 * How much simultaneous vocal a transition may carry before it counts as a
 * clash worth reshaping the overlap for.
 *
 * Not zero. A mask is a model's estimate sampled on a coarse grid, and both
 * edges of a vocal phrase are soft, so demanding literal zero would refuse
 * overlaps that sound clean and spend the fade budget chasing a rounding error.
 * A twentieth of the window is roughly one energy-curve sample either side of a
 * boundary.
 */
const val VOCAL_CLASH_TOLERANCE = 0.05

/**
 * Seconds of audible music in [start]..[end] on a track's own timeline,
 * judged against the track's own loud-end reference so the measure is
 * independent of how the analyzer scales energy. Returns null when there is
 * no usable curve.
 */
fun audibleSecondsBetween(analysis: TrackAnalysis, start: Double, end: Double): Double? {
    val curve = analysis.energyCurve
    if (curve.size < 2 || end <= start) return null
    val energies = curve.map { it.energy }.filter { it.isFinite() && it >= 0 }.sorted()
    if (energies.isEmpty()) return null
    val reference = energies[floor((energies.size - 1) * 0.85).toInt()].orZero()
    if (reference <= 0) return 0.0
    val threshold = reference * AUDIBLE_ENERGY_FRACTION
    val first = curve.first().time
    val last = curve.last().time
    if (!first.isFinite() || !last.isFinite() || last <= first) return null
    val sampleSeconds = (last - first) / (curve.size - 1)
    var audible = 0.0
    for (point in curve) {
        if (!point.time.isFinite() || point.time < start || point.time > end) continue
        if (point.energy >= threshold) audible += sampleSeconds
    }
    return audible
}

/**
 * The earliest point the analysis claims the track makes sound.
 *
 * [TrackAnalysis.firstBeat] is not nullable the way the other two are, and
 * the analyzer uses 0.0 as its "nothing was measured" fallback. Counting that
 * zero as a real audible start pins this to 0 for any track without a beat
 * grid, which silently overrides a measured `audibleStartTime` and tells the
 * planner the whole head of the track is intro it can fade across.
 */
 fun audibleStartOf(analysis: TrackAnalysis): Double {
    val firstBeat = analysis.firstBeat.takeIf { it.isFinite() && it > 0 }
    val candidates = listOfNotNull(analysis.audibleStartTime, analysis.pickupTime, firstBeat)
        .filter { it.isFinite() && it >= 0 }
    return candidates.minOrNull() ?: 0.0
}

/** The value in [values] closest to [target] within [tolerance], or null when none qualifies. */
 fun nearestValue(values: List<Double>, target: Double, tolerance: Double): Double? =
    values.filter { it.isFinite() && abs(it - target) <= tolerance }
        .minByOrNull { abs(it - target) }

/**
 * Ranks a track's analyzed mix-in candidates as entry points for a
 * transition, best first.
 *
 * Selection is a scoring problem, not a type lookup: the analyzer's own
 * score, the candidate type, downbeat alignment, whether there is any intro
 * before the point to bed under the outgoing track, and how vocal that intro
 * is all move a candidate up or down.
 */
fun rankMixInCandidates(analysis: TrackAnalysis): List<RankedMixCandidate> {
    val candidates = analysis.mixInCandidates.filter { it.time.isFinite() && it.time >= 0 }
    if (candidates.isEmpty()) return emptyList()
    val beatSeconds = analysis.beatInterval.orZero()
        .takeIf { it > 0 }
        ?: if (analysis.bpm.orZero() > 0) 60 / analysis.bpm else 0.5
    val audibleStart = audibleStartOf(analysis)
    return candidates.map { candidate ->
        var rankScore = candidate.score.orZero() + (MIX_IN_TYPE_WEIGHT[candidate.type] ?: 0.0)
        if (nearestValue(analysis.downbeats, candidate.time, beatSeconds / 2) != null) rankScore += 0.1
        // A cold open: nothing before the point to play underneath the outgoing track, so entering
        // here means starting the blend on the arrangement.
        if (candidate.time - audibleStart < beatSeconds * 4) rankScore -= 0.2
        // Prefer entries whose run-up is instrumental; an intro that already sings will sing over
        // the outgoing track for the whole pre-roll.
        val vocal = vocalActivityBetween(
            analysis,
            max(audibleStart, candidate.time - beatSeconds * 16),
            candidate.time,
        )
        if (vocal != null) rankScore += (0.5 - vocal) * 0.4
        RankedMixCandidate(
            time = candidate.time,
            score = candidate.score.orZero(),
            type = candidate.type,
            rankScore = rankScore,
        )
    }.sortedByDescending { it.rankScore }
}

/** Falls back to the scalar mix-out fields when the analysis carries no candidate list. */
private fun mixOutCandidatesOf(analysis: TrackAnalysis, contentEnd: Double): List<MixCandidate> {
    val supplied = analysis.mixOutCandidates.filter { it.time.isFinite() && it.time > 0 }
    val candidates = supplied.map {
        MixCandidate(time = it.time, score = it.score.orZero(), type = it.type)
    }.toMutableList()
    if (supplied.isEmpty()) {
        val mixOut = analysis.mixOutTime.orZero()
        val outroStart = analysis.outroStartTime.orZero()
        if (mixOut > 0 && mixOut < contentEnd - 1) {
            candidates += MixCandidate(mixOut, 0.95, "energy_cliff")
        }
        if (outroStart > 0 && outroStart < contentEnd - 1) {
            candidates += MixCandidate(outroStart, 0.9, "outro_start")
        }
    }
    // Vocals describe how the overlap should be shaped, not where the outgoing song stops. The
    // incoming instrumental runway can begin under an outgoing vocal; promoting vocal boundaries
    // to exit anchors waits for the easy gap (or skips the vocal tail entirely) instead of asking
    // the filter ride and gain curves to blend it. Only structural and energy candidates choose
    // the exit. The transition always has somewhere to end: where the content does.
    if (candidates.none { abs(it.time - contentEnd) < 0.05 }) {
        candidates += MixCandidate(contentEnd, 0.75, "content_end")
    }
    return candidates
}

/** Resolves the content end from the analysis and the caller's overrides, in priority order. */
private fun resolveContentEnd(analysis: TrackAnalysis, contentEnd: Double, duration: Double): Double =
    contentEnd.orZero().takeIf { it != 0.0 }
        ?: analysis.contentEndTime.orZero().takeIf { it != 0.0 }
        ?: duration.orZero().takeIf { it != 0.0 }
        ?: analysis.duration.orZero()

/**
 * Earliest timestamp on the outgoing track at which a transition may safely
 * end without cutting off late vocals, synced lyrics, a final hook, or a
 * sustained soft coda. Zero when no late-ending protection applies.
 */
fun protectedTailEndOf(
    analysis: TrackAnalysis,
    contentEnd: Double,
    externalTailFloor: Double = 0.0,
): Double {
    val end = contentEnd.orZero()
    if (end <= 0.0) return 0.0
    var floor = max(analysis.protectedTailEndTime.orZero(), externalTailFloor.orZero())
    // Fallback to coarse vocal mask in the final 15s when EndingSalience wasn't precomputed.
    if (analysis.protectedTailEndTime <= 0.0 &&
        analysis.vocalActivityMask.isNotEmpty() &&
        analysis.vocalActivityMask.size == analysis.energyCurve.size
    ) {
        val tailStart = max(0.0, end - 15.0)
        val lastVocal = analysis.energyCurve.indices.lastOrNull { idx ->
            val t = analysis.energyCurve[idx].time
            val v = analysis.vocalActivityMask[idx]
            t.isFinite() && t in tailStart..end && v.isFinite() && v >= SOFT_TAIL_VOCAL_THRESHOLD
        }?.let { analysis.energyCurve[it].time }
        if (lastVocal != null) {
            floor = max(floor, lastVocal + 1.0)
        }
    }
    return clamp(floor, 0.0, end)
}

private const val SOFT_TAIL_VOCAL_THRESHOLD = 0.20

/**
 * Ranks a track's analyzed mix-out candidates as places for a transition to
 * end, best first.
 *
 * Candidates that would cut before [protectedTailEndOf] (late vocals, synced
 * lyrics, final hooks, or soft codas) or skip more than the salience-aware
 * discarded-music budget are dropped outright: how confidently the analyzer
 * marked an earlier boundary is never a reason to cut a song short.
 */
fun rankMixOutCandidates(
    analysis: TrackAnalysis,
    contentEnd: Double = 0.0,
    duration: Double = 0.0,
    protectedTailFloor: Double = 0.0,
): List<RankedMixCandidate> {
    val end = resolveContentEnd(analysis, contentEnd, duration)
    if (end <= 0) return emptyList()
    val protectedEnd = protectedTailEndOf(analysis, end, protectedTailFloor)
    val salience = analysis.tailSalience.orZero().coerceIn(0.0, 1.0)
    val protectEnding = salience >= 0.50 || (protectedEnd > 0.0 && protectedEnd >= end - 4.5)
    val maxDiscarded = when {
        salience >= 0.70 || (protectedEnd > 0.0 && protectedEnd >= end - 4.0) -> 2.5
        salience >= 0.45 -> 5.0
        else -> MAX_DISCARDED_MUSIC_SECONDS
    }
    return mixOutCandidatesOf(analysis, end)
        .map { candidate ->
            val measured = audibleSecondsBetween(analysis, candidate.time, end)
            val contentEndBoost = if (protectEnding && candidate.type == "content_end") 0.35 else 0.0
            // With no energy curve there is no way to tell skipped music from skipped silence, so
            // the raw gap is charged in full and the budget errs toward playing the track.
            RankedMixCandidate(
                time = candidate.time,
                score = candidate.score,
                type = candidate.type,
                rankScore = candidate.score + (MIX_OUT_TYPE_SCORE[candidate.type] ?: 0.0) + contentEndBoost,
                discardedMusicSeconds = measured ?: max(0.0, end - candidate.time),
                measured = measured != null,
            )
        }
        .filter { candidate ->
            candidate.type == "content_end" || (
                candidate.discardedMusicSeconds <= maxDiscarded &&
                    (protectedEnd <= 0.0 || candidate.time >= protectedEnd - 0.5)
                )
        }
        .sortedWith(compareByDescending<RankedMixCandidate> { it.rankScore }.thenByDescending { it.time })
}

/**
 * Where the outgoing track's transition ends: the best-ranked mix-out
 * candidate that stays inside the discarded-music & protected-tail budget, or
 * the end of content when none does.
 */
fun resolveMixOutAnchor(
    analysis: TrackAnalysis,
    contentEnd: Double = 0.0,
    duration: Double = 0.0,
    protectedTailFloor: Double = 0.0,
): MixOutAnchor {
    val end = resolveContentEnd(analysis, contentEnd, duration)
    val best = rankMixOutCandidates(analysis, end, duration, protectedTailFloor).firstOrNull()
    return MixOutAnchor(
        time = best?.time ?: end,
        type = best?.type ?: "content_end",
        discardedMusicSeconds = best?.discardedMusicSeconds ?: 0.0,
    )
}

/**
 * Decides how ambitious a transition the stored analysis supports.
 *
 * Reasons are ordered most-disqualifying first so callers can surface
 * `reasons.first()` as the routing verdict.
 */
/** Confidence of the outgoing region (prefers the tail model grid when available). */
fun outgoingGridConfidence(analysis: TrackAnalysis): Double =
    (analysis.tailBeats?.confidence ?: analysis.beatConfidence).orZero()

/** Confidence of the incoming region (prefers the head model grid when available). */
fun incomingGridConfidence(analysis: TrackAnalysis): Double =
    (analysis.headBeats?.confidence ?: analysis.beatConfidence).orZero()

/** Outgoing tempo (prefers the tail model grid when available, since tracks can change tempo). */
fun outgoingBpmOf(analysis: TrackAnalysis): Double =
    analysis.tailBeats?.bpm?.takeIf { it.isFinite() && it in MIN_BPM..MAX_BPM }
        ?: analysis.bpm.orZero()

/** Incoming tempo (prefers the head model grid when available, avoiding outro BPM mismatches). */
fun incomingBpmOf(analysis: TrackAnalysis): Double =
    analysis.headBeats?.bpm?.takeIf { it.isFinite() && it in MIN_BPM..MAX_BPM }
        ?: analysis.bpm.orZero()

/**
 * Camelot Wheel position: number 1..12 around the circle of fifths and letter
 * 'A' (minor) or 'B' (major).
 */
data class CamelotKey(val number: Int, val letter: Char)

private val CAMELOT_MAJOR = mapOf(
    "B" to 1, "C♭" to 1,
    "F♯" to 2, "G♭" to 2,
    "D♭" to 3, "C♯" to 3,
    "A♭" to 4, "G♯" to 4,
    "E♭" to 5, "D♯" to 5,
    "B♭" to 6, "A♯" to 6,
    "F" to 7,
    "C" to 8,
    "G" to 9,
    "D" to 10,
    "A" to 11,
    "E" to 12,
)

private val CAMELOT_MINOR = mapOf(
    "A♭" to 1, "G♯" to 1,
    "E♭" to 2, "D♯" to 2,
    "B♭" to 3, "A♯" to 3,
    "F" to 4,
    "C" to 5,
    "G" to 6,
    "D" to 7,
    "A" to 8,
    "E" to 9,
    "B" to 10, "C♭" to 10,
    "F♯" to 11, "G♭" to 11,
    "C♯" to 12, "D♭" to 12,
)

/** Parses an analyzer key string like `"C major"` or `"A minor"` into its Camelot coordinate. */
fun camelotOf(key: String): CamelotKey? {
    val parts = key.trim().split(' ')
    if (parts.size < 2) return null
    val tonic = parts[0].replace('#', '♯').replace('b', '♭')
    val mode = parts[1].lowercase()
    return when {
        mode.startsWith("maj") -> CAMELOT_MAJOR[tonic]?.let { CamelotKey(it, 'B') }
        mode.startsWith("min") -> CAMELOT_MINOR[tonic]?.let { CamelotKey(it, 'A') }
        else -> null
    }
}

/**
 * True Camelot Wheel harmonic compatibility:
 * - Same key (0 steps, e.g. 8A -> 8A)
 * - Adjacent fifth / fourth in the same mode (±1 on the wheel, e.g. 8A -> 7A or 9A)
 * - Relative major / minor (same number, opposite letter, e.g. 8A A minor <-> 8B C major)
 *
 * Rejects dissonant minor-second / tritone clashes (like C major -> C♯ major) that
 * naive pitch-class distance previously misclassified as compatible.
 */
fun harmonicallyCompatibleKeys(left: String, right: String): Boolean {
    val a = camelotOf(left) ?: return false
    val b = camelotOf(right) ?: return false
    val wheelDist = min((a.number - b.number + 12) % 12, (b.number - a.number + 12) % 12)
    return if (a.letter == b.letter) {
        wheelDist <= 1
    } else {
        wheelDist == 0
    }
}

/** Camelot distance (0 = identical, 1 = fifth/relative, up to 6 = tritone clash); null if unparsed. */
fun camelotDistance(left: String, right: String): Int? {
    val a = camelotOf(left) ?: return null
    val b = camelotOf(right) ?: return null
    val wheelDist = min((a.number - b.number + 12) % 12, (b.number - a.number + 12) % 12)
    return wheelDist + if (a.letter != b.letter) 1 else 0
}

/** A key the analyzer was confident enough in to gate harmonic mixing on. */
fun trustedKeyOf(analysis: TrackAnalysis, minConfidence: Double = 0.25): String =
    if (analysis.key.isBlank() || analysis.keyConfidence < minConfidence) "" else analysis.key

/**
 * Earliest timestamp where sustained vocals begin in the opening of [analysis],
 * or null when no opening vocal is detected. Used to avoid cueing an incoming
 * track past its first sung line.
 */
fun firstVocalStartOf(analysis: TrackAnalysis, searchUntilSeconds: Double = 45.0): Double? {
    // High-resolution Open-Unmix vocal windows first: require >= 0.45s sustained vocal
    // so an isolated transient or breath does not prematurely lock the intro cue.
    var best = Double.POSITIVE_INFINITY
    for (window in analysis.vocalWindows) {
        val fps = window.frameRate
        if (!fps.isFinite() || fps <= 0.0 || window.values.isEmpty()) continue
        if (window.startTime > searchUntilSeconds) continue
        val minRun = max(1, (0.45 * fps).toInt())
        var run = 0
        for (i in window.values.indices) {
            val t = window.startTime + i / fps
            if (t > searchUntilSeconds) break
            val v = window.values[i]
            if (v.isFinite() && v >= VOCAL_ACTIVE_THRESHOLD) {
                run++
                if (run >= minRun) {
                    val startT = window.startTime + (i - run + 1) / fps
                    if (startT < best) best = startT
                    break
                }
            } else {
                run = 0
            }
        }
    }
    if (best.isFinite()) return best

    // Fallback to energy-aligned vocalActivityMask when vocalWindows are absent.
    val mask = analysis.vocalActivityMask
    val curve = analysis.energyCurve
    if (mask.isNotEmpty() && mask.size == curve.size) {
        for (i in mask.indices) {
            val t = curve[i].time
            if (!t.isFinite() || t < 0.0) continue
            if (t > searchUntilSeconds) break
            val v = mask[i]
            if (v.isFinite() && v >= VOCAL_ACTIVE_THRESHOLD) return t
        }
    }
    return null
}

fun assessTransitionTier(
    analysis: TrackAnalysis,
    nextAnalysis: TrackAnalysis,
    /** Advanced Automix: the same stretch window as classic ([stretchReachable]); kept for callers. */
    advanced: Boolean = false,
): TransitionPolicyVerdict {
    val outgoingBpm = outgoingBpmOf(analysis)
    val incomingBpm = incomingBpmOf(nextAnalysis)
    val outgoingConfidence = outgoingGridConfidence(analysis)
    val incomingConfidence = incomingGridConfidence(nextAnalysis)
    val floorConfidence = min(outgoingConfidence, incomingConfidence)
    val reasons = mutableListOf<String>()

    if (outgoingBpm < MIN_BPM || outgoingBpm > MAX_BPM) reasons += "outgoing-tempo"
    if (incomingBpm < MIN_BPM || incomingBpm > MAX_BPM) reasons += "incoming-tempo"
    if (reasons.isNotEmpty()) {
        return TransitionPolicyVerdict(TransitionTier.PLAIN_CROSSFADE, reasons, floorConfidence)
    }

    if (outgoingConfidence < MIN_DJ_CONFIDENCE && incomingConfidence < MIN_DJ_CONFIDENCE) {
        return TransitionPolicyVerdict(
            TransitionTier.PLAIN_CROSSFADE,
            listOf("beat-confidence"),
            floorConfidence,
        )
    }

    if (!stretchReachable(outgoingBpm, incomingBpm)) reasons += "tempo-distance"
    if (outgoingConfidence < MIN_BEATMATCH_CONFIDENCE || incomingConfidence < MIN_BEATMATCH_CONFIDENCE) {
        reasons += "beat-confidence"
    }

    return TransitionPolicyVerdict(
        tier = if (reasons.isEmpty()) TransitionTier.BEATMATCHED else TransitionTier.DJ_ASSISTED,
        reasons = reasons,
        beatConfidence = floorConfidence,
    )
}
