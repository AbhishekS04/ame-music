package com.abhishek.ame.music.playback.smart

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AutomixRefinementTest {

    private fun steadyTrack(
        id: String,
        bpm: Double = 120.0,
        key: String = "C major",
        duration: Double = 200.0,
        headBpm: Double = bpm,
        tailBpm: Double = bpm,
    ): TrackAnalysis {
        val tailBeat = 60.0 / tailBpm
        val headBeat = 60.0 / headBpm
        val headBeats = generateSequence(0.5) { it + headBeat }.takeWhile { it <= 30.0 }.toList()
        val headDowns = headBeats.filterIndexed { i, _ -> i % 4 == 0 }
        val tailBeats = generateSequence(duration - 42.0) { it + tailBeat }.takeWhile { it < duration - 0.5 }.toList()
        val tailDowns = tailBeats.filterIndexed { i, _ -> i % 4 == 0 }
        val allDowns = (headDowns + tailDowns).distinct().sorted()
        val energy = (0 until (duration * 2).toInt()).map { EnergySample(it / 2.0, 0.35) }
        return TrackAnalysis(
            status = TrackAnalysis.STATUS_READY,
            trackId = id,
            duration = duration,
            contentEndTime = duration - 1.0,
            bpm = tailBpm,
            beatInterval = tailBeat,
            beatConfidence = 0.90,
            downbeats = allDowns,
            firstBeat = 0.5,
            key = key,
            keyConfidence = 0.85,
            audibleStartTime = 0.5,
            mixInTime = headDowns.getOrElse(4) { 8.5 },
            mixInCandidates = listOf(MixCandidate(headDowns.getOrElse(4) { 8.5 }, 0.95, "intro_drop")),
            energyCurve = energy,
            headBeats = BeatSide(headBeats, headDowns, headBpm, 0.90),
            tailBeats = BeatSide(tailBeats, tailDowns, tailBpm, 0.90),
        )
    }

    @Test
    fun camelotWheelAcceptsRelativeMajorMinorAndFifthsAndRejectsSemitoneClash() {
        assertTrue(harmonicallyCompatibleKeys("C major", "C major"))
        assertTrue(harmonicallyCompatibleKeys("C major", "G major"))
        assertTrue(harmonicallyCompatibleKeys("C major", "F major"))
        assertTrue(harmonicallyCompatibleKeys("C major", "A minor"))
        assertTrue(harmonicallyCompatibleKeys("A minor", "C major"))
        assertTrue(harmonicallyCompatibleKeys("A minor", "E minor"))
        assertTrue(harmonicallyCompatibleKeys("A minor", "D minor"))

        // Semitone clash (previously wrongly accepted by pitch-class distance <= 2!)
        assertFalse(harmonicallyCompatibleKeys("C major", "C♯ major"))
        assertFalse(harmonicallyCompatibleKeys("C major", "D major"))
        assertFalse(harmonicallyCompatibleKeys("C major", "F♯ major"))
        assertFalse(harmonicallyCompatibleKeys("C major", "B minor"))
    }

    @Test
    fun phraseSwitchDoesNotJumpBackwardsAcrossSparseDownbeatGap() {
        // Outgoing track has downbeats ONLY in the head (0..30s) and none in the tail.
        // Previously nearestAtOrBefore jumped all the way back to ~28s of a 200s song!
        val base = steadyTrack("out", bpm = 120.0, key = "C major", duration = 200.0)
        val sparseOut = base.copy(
            downbeats = base.headBeats!!.downbeats,
            tailBeats = base.tailBeats!!.copy(downbeats = emptyList()),
        )
        val incoming = steadyTrack("in", bpm = 120.0, key = "G major", duration = 200.0)
        val result = planWsolaTransition(
            analysis = sparseOut,
            nextAnalysis = incoming,
            duration = 200.0,
            nextDuration = 200.0,
            advanced = true,
        )
        assertTrue(result is WsolaPlanResult.Planned, "expected valid WSOLA plan, got $result")
        assertTrue(
            result.transitionStart >= 175.0,
            "transitionStart must stay near outro, not jump back to head downbeats: ${result.transitionStart}",
        )
    }

    @Test
    fun phraseSwitchHonorsSyncedLyricProtectedTailFloor() {
        val out = steadyTrack("out", bpm = 124.0, key = "C major", duration = 200.0)
        val inn = steadyTrack("in", bpm = 124.0, key = "A minor", duration = 200.0)
        val plan = planTransition(
            analysis = out,
            nextAnalysis = inn,
            currentTrack = TransitionTrackInfo("out", 200_000L),
            nextTrack = TransitionTrackInfo("in", 200_000L),
            currentTime = 140.0,
            duration = 200.0,
            mode = CrossfadeMode.SMART,
            advanced = true,
            protectedTailFloor = 197.8,
        )
        assertTrue(
            plan.transitionEnd >= 197.3,
            "phraseSwitch/mixPlan must never end before lyric tail floor 197.8s, got ${plan.transitionEnd}",
        )
    }

    @Test
    fun incomingMixUsesHeadBpmRatherThanOutroBpm() {
        // Incoming song starts at 120 BPM (matches outgoing!) and speeds up to 160 BPM in its outro.
        val out = steadyTrack("out", bpm = 120.0, key = "C major")
        val inn = steadyTrack("in", bpm = 160.0, headBpm = 120.0, tailBpm = 160.0, key = "C major")
        assertEquals(120.0, incomingBpmOf(inn), 1e-6)
        val verdict = assessTransitionTier(out, inn, advanced = true)
        assertEquals(TransitionTier.BEATMATCHED, verdict.tier)
        val plan = planTransition(
            analysis = out,
            nextAnalysis = inn,
            currentTrack = TransitionTrackInfo("out", 200_000L),
            nextTrack = TransitionTrackInfo("in", 200_000L),
            currentTime = 120.0,
            duration = 200.0,
            mode = CrossfadeMode.SMART,
            advanced = true,
        )
        assertEquals(TransitionStyle.DJ_BLEND, plan.transitionStyle)
        assertEquals(1.0, plan.incomingPlaybackRate, 1e-3)
    }

    @Test
    fun incomingCueNeverSkipsPastFirstVocalLine() {
        val out = steadyTrack("out", bpm = 120.0, key = "C major")
        // Drop is at 24s, but the singer enters at 4.5s!
        val innBase = steadyTrack("in", bpm = 120.0, key = "C major")
        val inn = innBase.copy(
            mixInTime = 24.5,
            mixInCandidates = listOf(MixCandidate(24.5, 1.0, "main_drop")),
        )
        val plan = planTransition(
            analysis = out,
            nextAnalysis = inn,
            currentTrack = TransitionTrackInfo("out", 200_000L),
            nextTrack = TransitionTrackInfo("in", 200_000L),
            currentTime = 120.0,
            duration = 200.0,
            mode = CrossfadeMode.SMART,
            advanced = true,
            incomingFirstVocalCeiling = 4.5,
        )
        assertTrue(
            plan.incomingCueTime <= 4.5,
            "incoming cue (${plan.incomingCueTime}s) must not skip past first vocal at 4.5s",
        )
    }

    @Test
    fun beatmatchedIncomingCueLandsOnIncomingDownbeat() {
        val out = steadyTrack("out", bpm = 120.0, key = "C major")
        val inn = steadyTrack("in", bpm = 120.0, key = "D minor") // incompatible key -> hits mixPlan sameBeatBlend
        val plan = planTransition(
            analysis = out,
            nextAnalysis = inn,
            currentTrack = TransitionTrackInfo("out", 200_000L),
            nextTrack = TransitionTrackInfo("in", 200_000L),
            currentTime = 120.0,
            duration = 200.0,
            mode = CrossfadeMode.SMART,
            advanced = true,
        )
        assertEquals(TransitionStyle.DJ_BLEND, plan.transitionStyle)
        val headDowns = inn.headBeats!!.downbeats
        val nearestDist = headDowns.minOf { abs(it - plan.incomingCueTime) }
        assertTrue(
            nearestDist < 0.02,
            "beatmatched incoming cue (${plan.incomingCueTime}s) should align to an incoming downbeat (nearest dist=$nearestDist)",
        )
    }
}
