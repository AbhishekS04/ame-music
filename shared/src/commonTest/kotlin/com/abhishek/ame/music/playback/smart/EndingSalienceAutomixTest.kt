package com.abhishek.ame.music.playback.smart

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class EndingSalienceAutomixTest {

    private fun energyRamp(duration: Double, step: Double = 1.0, valueAt: (Double) -> Double): List<EnergySample> {
        val out = mutableListOf<EnergySample>()
        var t = 0.0
        while (t <= duration + 1e-6) {
            out += EnergySample(t, valueAt(t))
            t += step
        }
        return out
    }

    private fun steadyBeats(duration: Double, bpm: Double = 120.0): Pair<List<Double>, List<Double>> {
        val interval = 60.0 / bpm
        val beats = mutableListOf<Double>()
        val downbeats = mutableListOf<Double>()
        var i = 0
        var t = 0.0
        while (t <= duration) {
            beats += t
            if (i % 4 == 0) downbeats += t
            i++
            t += interval
        }
        return beats to downbeats
    }

    @Test
    fun `late vocal tail protects song from premature outro_start and energy_cliff cutoffs`() {
        val duration = 200.0
        val vocalRate = 10.0
        val vocalFrames = FloatArray(300) { idx ->
            val t = 170.0 + idx / vocalRate
            // Soft vocal line right at the end: 192s..197.5s
            if (t in 192.0..197.5) 0.24f else 0.04f
        }
        val levelFrames = FloatArray(300) { 0.70f }
        val energy = energyRamp(duration) { t -> if (t < 185.0) 0.30 else 0.14 }

        val ending = assessEndingSalience(
            duration = duration,
            contentEnd = 199.5,
            energyCurve = energy,
            vocalActivityMask = emptyList(),
            vocalWindows = listOf(CurveWindow(170.0, vocalRate, vocalFrames)),
            levelWindows = listOf(CurveWindow(170.0, 10.0, levelFrames)),
        )

        assertEquals("vocal_tail", ending.profile)
        assertTrue(ending.protectedTailEndTime >= 198.0, "expected protected tail >= 198s, got ${ending.protectedTailEndTime}")
        assertTrue(ending.tailSalience >= 0.70, "expected high tailSalience, got ${ending.tailSalience}")

        val analysis = TrackAnalysis(
            status = TrackAnalysis.STATUS_READY,
            trackId = "late-vocal",
            duration = duration,
            contentEndTime = 199.5,
            bpm = 120.0,
            beatInterval = 0.5,
            beatConfidence = 0.90,
            outroStartTime = 188.0,
            mixOutTime = 189.0,
            mixOutCandidates = listOf(
                MixCandidate(189.0, 0.95, "energy_cliff"),
                MixCandidate(188.0, 0.90, "outro_start"),
                MixCandidate(199.5, 0.75, "content_end"),
            ),
            energyCurve = energy,
            protectedTailEndTime = ending.protectedTailEndTime,
            tailSalience = ending.tailSalience,
            endingProfile = ending.profile,
        )

        val anchor = resolveMixOutAnchor(analysis, contentEnd = 199.5, duration = duration)
        assertEquals("content_end", anchor.type)
        assertTrue(anchor.time >= 199.0, "anchor must not cut before late vocal finishes: $anchor")
    }

    @Test
    fun `synced lyric tail floor prevents planTransition from ending before last sung line`() {
        val duration = 200.0
        val (beats, downbeats) = steadyBeats(duration, bpm = 120.0)
        val energy = energyRamp(duration) { 0.28 }
        val outgoing = TrackAnalysis(
            status = TrackAnalysis.STATUS_READY,
            trackId = "out",
            duration = duration,
            contentEndTime = 199.5,
            bpm = 120.0,
            beatInterval = 0.5,
            beatConfidence = 0.92,
            downbeats = downbeats,
            outroStartTime = 188.0,
            mixOutCandidates = listOf(
                MixCandidate(188.0, 0.90, "outro_start"),
                MixCandidate(199.5, 0.75, "content_end"),
            ),
            energyCurve = energy,
            headBeats = BeatSide(beats, downbeats, 120.0, 0.92),
            tailBeats = BeatSide(beats, downbeats, 120.0, 0.92),
        )
        val incoming = outgoing.copy(
            trackId = "in",
            audibleStartTime = 0.0,
            mixInTime = 16.0,
            mixInCandidates = listOf(MixCandidate(16.0, 0.95, "intro_drop")),
        )

        // Synced lyrics end at 196.5s (+ 1.25s margin = 197.75s)
        val plan = planTransition(
            analysis = outgoing,
            nextAnalysis = incoming,
            currentTrack = TransitionTrackInfo("out", 200_000L),
            nextTrack = TransitionTrackInfo("in", 200_000L),
            currentTime = 150.0,
            duration = duration,
            mode = CrossfadeMode.SMART,
            advanced = true,
            protectedTailFloor = 197.75,
        )

        assertTrue(!plan.blocked)
        assertTrue(
            plan.transitionEnd >= 197.70,
            "transitionEnd (${plan.transitionEnd}) must not cut before lyric floor 197.75s",
        )
        assertTrue(
            plan.fadeSeconds <= 6.0,
            "active last-moment lyric tail should use a respectful short blend, got ${plan.fadeSeconds}s",
        )
    }

    @Test
    fun `late hook energy surge in last 10 seconds is detected and protected`() {
        val duration = 180.0
        val levelFrames = FloatArray(300) { idx ->
            val t = 150.0 + idx * 0.1
            when {
                t < 168.0 -> 0.78f
                t < 173.0 -> 0.40f // quiet dramatic dip
                t < 176.5 -> 0.74f // late hook / final hit!
                else -> 0.35f
            }
        }
        val energy = energyRamp(duration) { 0.25 }

        val ending = assessEndingSalience(
            duration = duration,
            contentEnd = 179.0,
            energyCurve = energy,
            vocalActivityMask = emptyList(),
            vocalWindows = emptyList(),
            levelWindows = listOf(CurveWindow(150.0, 10.0, levelFrames)),
        )

        assertEquals("late_hook", ending.profile)
        assertTrue(ending.protectedTailEndTime >= 174.0, "expected surge floor >= 174s, got ${ending.protectedTailEndTime}")
        assertTrue(ending.tailSalience >= 0.65, "expected high salience for late hook, got ${ending.tailSalience}")
    }

    @Test
    fun `monotonically fading instrumental outro allows clean DJ blend`() {
        val duration = 200.0
        val levelFrames = FloatArray(300) { idx ->
            val t = 170.0 + idx * 0.1
            // Smooth monotonic fade from 0.80 down to 0.20 over the last 18s
            if (t < 182.0) 0.80f else (0.80f - ((t - 182.0) / 18.0 * 0.60)).toFloat().coerceAtLeast(0.15f)
        }
        val vocalFrames = FloatArray(300) { 0.03f }
        val energy = energyRamp(duration) { t -> if (t < 182.0) 0.30 else (0.30 * ((200.0 - t) / 18.0)).coerceAtLeast(0.02) }

        val ending = assessEndingSalience(
            duration = duration,
            contentEnd = 199.0,
            energyCurve = energy,
            vocalActivityMask = emptyList(),
            vocalWindows = listOf(CurveWindow(170.0, 10.0, vocalFrames)),
            levelWindows = listOf(CurveWindow(170.0, 10.0, levelFrames)),
        )

        assertEquals("clean_outro", ending.profile)
        assertTrue(ending.tailSalience <= 0.35, "clean fading outro should have low salience, got ${ending.tailSalience}")
    }
}
