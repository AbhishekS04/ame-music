package com.abhishek.ame.music.playback.smart

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BeatTrackerRegularizationTest {

    @Test
    fun viterbiDownbeatTrackerSuppressesStrayOffBeatSpikeAndFillsMissedBar() {
        val fps = 50.0
        val beatInterval = 0.5 // 120 BPM -> 25 frames per beat
        val beatCount = 32 // 8 bars of 4/4
        val beatFrames = List(beatCount) { i -> 25.0 + i * 25.0 }
        val beats = beatFrames.map { it / fps }
        val logits = FloatArray(1000) { -3.5f }

        // True downbeats every 4 beats (0, 4, 8, 12, 16, 20, 24, 28)
        for (i in 0 until beatCount step 4) {
            // Simulate a missed downbeat at bar 3 (beat index 12)!
            if (i != 12) {
                logits[beatFrames[i].toInt()] = 3.2f
            }
        }
        // Inject a stray false downbeat spike on beat 3 of bar 4 (beat index 18)!
        logits[beatFrames[18].toInt()] = 1.8f

        val rawTimes = BeatTracker.pickPeaks(logits).map { it / fps }
        val regularized = BeatTracker.regularizeDownbeats(
            beats = beats,
            beatFrames = beatFrames,
            downbeatLogits = logits,
            rawDownbeatTimes = rawTimes,
            beatInterval = beatInterval,
        )

        val expected = (0 until beatCount step 4).map { beats[it] }
        assertEquals(expected, regularized)
    }

    @Test
    fun viterbiDownbeatTrackerHandlesThreeFourWaltzMeter() {
        val fps = 50.0
        val beatInterval = 0.5
        val beatCount = 24 // 8 bars of 3/4
        val beatFrames = List(beatCount) { i -> 25.0 + i * 25.0 }
        val beats = beatFrames.map { it / fps }
        val logits = FloatArray(800) { -4.0f }

        for (i in 0 until beatCount step 3) {
            logits[beatFrames[i].toInt()] = 3.5f
        }

        val rawTimes = BeatTracker.pickPeaks(logits).map { it / fps }
        val regularized = BeatTracker.regularizeDownbeats(
            beats = beats,
            beatFrames = beatFrames,
            downbeatLogits = logits,
            rawDownbeatTimes = rawTimes,
            beatInterval = beatInterval,
        )

        val expected = (0 until beatCount step 3).map { beats[it] }
        assertEquals(expected, regularized)
        assertTrue(regularized.size == 8)
    }
}
