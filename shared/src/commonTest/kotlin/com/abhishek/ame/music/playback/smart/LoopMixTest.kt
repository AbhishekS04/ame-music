package com.abhishek.ame.music.playback.smart

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The web player's engine/loopMix.test.ts, ported: seams, wraps, folds, vocal
 * rejection and the 1-bar fallback. The web's AudioBuffer loudness becomes the
 * analysis's level windows here.
 */
class LoopMixTest {

    /** Loud everywhere except where [quiet] says, at the analyzer's level rate. */
    private fun levels(duration: Double, quiet: List<Pair<Double, Double>> = emptyList()): List<CurveWindow> {
        val frames = (duration * LEVEL_FRAME_RATE).roundToInt()
        val values = FloatArray(frames) { index ->
            val t = index / LEVEL_FRAME_RATE
            if (quiet.any { (a, b) -> t >= a && t < b }) 0f else levelFromRms(0.3).toFloat()
        }
        return listOf(CurveWindow(0.0, LEVEL_FRAME_RATE, values))
    }

    private fun analysis(
        bpm: Double,
        duration: Double,
        vocals: List<CurveWindow> = emptyList(),
        quiet: List<Pair<Double, Double>> = emptyList(),
    ) = TrackAnalysis(
        status = TrackAnalysis.STATUS_READY,
        duration = duration,
        bpm = bpm,
        beatInterval = 60 / bpm,
        beatConfidence = 0.8,
        downbeats = listOf(0.5),
        firstBeat = 0.5,
        vocalWindows = vocals,
        levelWindows = levels(duration, quiet),
    )

    /** A vocal window that is [level] everywhere except [clean] spans. */
    private fun vocals(from: Double, to: Double, level: Float, clean: List<Pair<Double, Double>> = emptyList()): CurveWindow {
        val fps = 10.0
        val values = FloatArray(((to - from) * fps).roundToInt()) { index ->
            val t = from + index / fps
            if (clean.any { (a, b) -> t >= a && t < b }) 0.05f else level
        }
        return CurveWindow(from, fps, values)
    }

    /** Synced lyrics with nothing sung in the searched stretches: every loop is clear. */
    private val clear = emptyList<LoopMix.Span>()

    private fun plan(
        out: TrackAnalysis,
        inn: TrackAnalysis,
        sungOut: List<LoopMix.Span>? = clear,
        sungIn: List<LoopMix.Span>? = clear,
    ) = LoopMix.plan(out, out.duration, inn, inn.duration, 0.0, sungOut, sungIn)

    @Test
    fun loopsWholeBarsOutgoingNearItsEndIncomingAtItsStart() {
        val plan = assertNotNull(plan(analysis(124.0, 200.0), analysis(124.0, 180.0)))
        val bar = 60.0 / 124 * 4
        for (pick in listOf(plan.out, plan.inn)) {
            val bars = (pick.loopStart - 0.5) / bar
            assertTrue(abs(bars - bars.roundToInt()) < 1e-9)
            assertEquals(LoopMix.LOOP_BARS * bar, pick.loopEnd - pick.loopStart, 1e-9)
        }
        assertTrue(plan.out.loopEnd <= 199.5)
        assertTrue(plan.out.loopStart > 200 - 60)
        assertEquals(0.5, plan.inn.loopStart, 1e-9)
    }

    @Test
    fun prefersBarsTheVocalMaskCallsInstrumental() {
        // Outgoing: sung until 176s, then clean instrumental outro 176-198s.
        // Incoming: clean instrumental intro 0-18s, then sung from 18s onward.
        val out = analysis(120.0, 200.0, listOf(vocals(155.0, 200.0, 0.8f, listOf(176.0 to 200.0))))
        val inn = analysis(120.0, 180.0, listOf(vocals(0.0, 35.0, 0.8f, listOf(0.0 to 18.0))))
        val plan = assertNotNull(plan(out, inn, null, null))
        assertTrue(plan.out.loopStart >= 176)
        assertTrue(plan.out.loopEnd <= 199.5)
        assertTrue(plan.out.vocal <= LoopMix.MAX_SUNG_SHARE)
        assertTrue(plan.inn.loopStart >= 0.0)
        assertTrue(plan.inn.loopEnd <= 18.0 + 0.8)
        assertEquals(LoopMix.Check.MASK, plan.out.checkedBy)
    }

    @Test
    fun refusesToSkipFinalVocalChorusToGrabAnEarlierBreak() {
        // Instrumental break at 155-170s, but final vocal chorus runs 170-198s:
        // LoopMix must NEVER hijack the song before its final vocal finishes.
        val out = analysis(120.0, 200.0, listOf(vocals(140.0, 200.0, 0.8f, listOf(155.0 to 170.0))))
        val inn = analysis(120.0, 180.0, listOf(vocals(0.0, 35.0, 0.8f, listOf(0.0 to 18.0))))
        assertNull(plan(out, inn, null, null))
    }

    @Test
    fun refusesHarmonicKeyClashWhenKeysAreConfident() {
        val out = analysis(120.0, 200.0).copy(key = "C major", keyConfidence = 0.85)
        val clash = analysis(120.0, 180.0).copy(key = "F♯ major", keyConfidence = 0.85)
        val relative = analysis(120.0, 180.0).copy(key = "A minor", keyConfidence = 0.85)
        assertNull(plan(out, clash))
        assertNotNull(plan(out, relative))
    }

    @Test
    fun skipsAQuietFadeOutForALoopThatGrooves() {
        val out = analysis(120.0, 200.0, quiet = listOf(185.0 to 200.0))
        val plan = assertNotNull(plan(out, analysis(120.0, 180.0)))
        assertTrue(plan.out.loopEnd <= 185)
    }

    @Test
    fun rampsAnyTempoGapFoldingToDoubleOrHalfTimeWhenCloser() {
        val near = assertNotNull(plan(analysis(120.0, 200.0), analysis(134.0, 180.0)))
        assertEquals(1.0, near.fold)
        assertEquals(ceil((134.0 - 120) / 2.5).toInt(), near.rampBars)
        // 111 -> 169 is 58 BPM up, but only 26.5 down to 169's half time: that's the ramp taken
        val wide = assertNotNull(plan(analysis(111.0, 200.0), analysis(169.0, 180.0)))
        assertEquals(2.0, wide.fold)
        assertEquals(ceil((111 - 169.0 / 2) / 2.5).toInt(), wide.rampBars)
        val slow = assertNotNull(plan(analysis(170.0, 200.0), analysis(80.0, 180.0)))
        assertEquals(0.5, slow.fold)
        // the incoming loop can only let go at its own boundary
        for (p in listOf(near, wide, slow)) {
            val inLoopOutBars = LoopMix.LOOP_BARS / p.fold
            assertEquals(0.0, p.totalBars % inLoopOutBars, 1e-9)
        }
    }

    @Test
    fun cutsEachLoopOnDetectedDownbeatsTempoDriftAndAll() {
        // a live-played song: the beat stretches 0.5% over the minute, so a constant grid would miss
        val beats = ArrayList<Double>()
        var t = 140.0
        var beat = 60.0 / 120
        while (t < 199.5) {
            beats += t
            t += beat
            beat *= 1.0002
        }
        val downbeats = beats.filterIndexed { index, _ -> index % 4 == 0 }
        val out = analysis(120.0, 200.0).copy(tailBeats = BeatSide(beats, downbeats, 120.0, 0.9))
        val plan = assertNotNull(plan(out, analysis(120.0, 180.0)))
        assertTrue(plan.out.loopStart in downbeats)
        assertTrue(plan.out.loopEnd in downbeats)
        assertEquals(LoopMix.LOOP_BARS, downbeats.indexOf(plan.out.loopEnd) - downbeats.indexOf(plan.out.loopStart))
        // the loop's tempo is its own length over 16 beats
        assertEquals((plan.out.loopEnd - plan.out.loopStart) / 16, plan.out.beatSec, 1e-12)
    }

    @Test
    fun neverCutsOnADownbeatTheModelPutOnTheWrongBeat() {
        val beat = 0.5
        // every bar line at 140 + 2k s, except the one at 190 s, which the model put two beats late
        val downbeats = List(30) { 140 + it * 4 * beat }.map { if (abs(it - 190) < 0.01) 191.0 else it }
        val out = analysis(120.0, 200.0).copy(tailBeats = BeatSide(downbeats, downbeats, 120.0, 0.9))
        val plan = assertNotNull(plan(out, analysis(120.0, 180.0)))
        assertTrue(plan.out.loopStart != 191.0 && plan.out.loopEnd != 191.0)
        assertEquals(LoopMix.LOOP_BARS * 4 * beat, plan.out.loopEnd - plan.out.loopStart, 1e-9)
    }

    @Test
    fun clockWrapsOnlyAtLoopEndsAndTheIncomingSongArrivesAtItsOwnSpeed() {
        val plan = assertNotNull(plan(analysis(111.0, 200.0), analysis(169.0, 180.0)))
        val clock = LoopMix.Clock(plan)
        // each beat's position follows from the last at the beat's own rate; a wrap only at a loop end
        for (side in LoopMix.Side.entries) {
            val pick = if (side == LoopMix.Side.OUT) plan.out else plan.inn
            var previous = LoopMix.positionAt(clock, side, 0.0)!!
            for (k in 1 until clock.beats) {
                val position = LoopMix.positionAt(clock, side, clock.beatTimes[k])!!
                val step = if (side == LoopMix.Side.OUT) pick.beatSec else plan.fold * pick.beatSec
                var expected = previous + step
                if (expected >= pick.loopEnd - 1e-9) expected -= pick.loopEnd - pick.loopStart
                assertEquals(expected, position, 1e-6)
                previous = position
            }
        }
        // the ramp ends at the incoming song's own tempo, so its last looped beat plays at rate 1
        val last = clock.beats - 1
        val rate = clock.tempo(last) * plan.fold * plan.inn.beatSec / 60
        assertEquals(1.0, rate, 1e-9)
        // and the unwrapped incoming position at release is a whole number of its loops
        val loops = (clock.inReleasePosition - plan.inn.loopStart) / (plan.inn.loopEnd - plan.inn.loopStart)
        assertEquals(loops.roundToInt().toDouble(), loops, 1e-9)
        assertEquals(plan.inn.loopEnd + (clock.elementAt - clock.releaseAt), clock.elementTrackTime, 1e-9)
        assertTrue(clock.handoffAt > 0 && clock.handoffAt < clock.releaseAt)
    }

    @Test
    fun maskStatsCountsFramesOverTheThresholdAndIsNullWhereTheMaskDoesNotReach() {
        val windows = listOf(vocals(0.0, 10.0, 0.8f, listOf(0.0 to 5.0)))
        assertEquals(0.5, LoopMix.maskStats(windows, 0.0, 10.0)!!.share, 1e-9)
        assertEquals(0.0, LoopMix.maskStats(windows, 0.0, 5.0)!!.share, 1e-9)
        assertNull(LoopMix.maskStats(windows, 8.0, 14.0))
    }

    @Test
    fun positionIsNothingBeforeTheMixAndTheLoopStartOnItsFirstBeat() {
        val plan = assertNotNull(plan(analysis(111.0, 200.0), analysis(169.0, 180.0)))
        val clock = LoopMix.Clock(plan)
        assertNull(LoopMix.positionAt(clock, LoopMix.Side.OUT, -0.1))
        assertEquals(plan.out.loopStart, LoopMix.positionAt(clock, LoopMix.Side.OUT, 0.0)!!, 1e-9)
        assertEquals(plan.inn.loopStart, LoopMix.positionAt(clock, LoopMix.Side.IN, 0.0)!!, 1e-9)
    }

    @Test
    fun positionStaysInsideEachLoopWrappingBackToItsStart() {
        val plan = assertNotNull(plan(analysis(111.0, 200.0), analysis(169.0, 180.0)))
        val clock = LoopMix.Clock(plan)
        var sawWrap = false
        var last = -1.0
        var t = 0.0
        while (t < clock.releaseAt) {
            val out = LoopMix.positionAt(clock, LoopMix.Side.OUT, t)!!
            assertTrue(out >= plan.out.loopStart - 1e-9 && out <= plan.out.loopEnd + 1e-9)
            if (out < last - 1) sawWrap = true
            last = out
            val inn = LoopMix.positionAt(clock, LoopMix.Side.IN, t)!!
            assertTrue(inn >= plan.inn.loopStart - 1e-9 && inn <= plan.inn.loopEnd + 1e-9)
            t += 0.05
        }
        assertTrue(sawWrap)
    }

    @Test
    fun theIncomingSongGoesOnFromItsLoopEndInRealTimeAndTheOutgoingOneStops() {
        val plan = assertNotNull(plan(analysis(111.0, 200.0), analysis(169.0, 180.0)))
        val clock = LoopMix.Clock(plan)
        assertNull(LoopMix.positionAt(clock, LoopMix.Side.OUT, clock.releaseAt + 0.1))
        assertEquals(plan.inn.loopEnd, LoopMix.positionAt(clock, LoopMix.Side.IN, clock.releaseAt)!!, 1e-9)
        assertEquals(clock.elementTrackTime, LoopMix.positionAt(clock, LoopMix.Side.IN, clock.elementAt)!!, 1e-9)
    }

    @Test
    fun beatPhaseIsZeroOnEveryScheduledBeat() {
        val plan = assertNotNull(plan(analysis(111.0, 200.0), analysis(169.0, 180.0)))
        val clock = LoopMix.Clock(plan)
        assertEquals(0.0, LoopMix.beatPhaseAt(clock, clock.beatTimes[5])!!, 1e-9)
        val mid = (clock.beatTimes[5] + clock.beatTimes[6]) / 2
        assertEquals(0.5, LoopMix.beatPhaseAt(clock, mid)!!, 1e-9)
        assertNull(LoopMix.beatPhaseAt(clock, -1.0))
    }

    @Test
    fun skipsALoopASyncedLineOverlapsAndStartsAfterTheLastSungLine() {
        // Outgoing song: sung until 182.2s, followed by a clean instrumental outro 182.2..200s.
        val sung = listOf(LoopMix.Span(150.0, 172.2), LoopMix.Span(175.0, 182.2))
        val plan = assertNotNull(plan(analysis(120.0, 200.0), analysis(120.0, 180.0), sung, clear))
        for (span in sung) assertTrue(plan.out.loopStart - 0.3 >= span.end || plan.out.loopEnd <= span.start)
        assertTrue(plan.out.loopStart >= 182.2)
        assertEquals(LoopMix.Check.LYRICS, plan.out.checkedBy)
    }

    @Test
    fun refusesLoopMixWhenSyncedLyricsContinueToTheEnd() {
        val sung = listOf(LoopMix.Span(150.0, 172.2), LoopMix.Span(189.0, 199.0))
        assertNull(plan(analysis(120.0, 200.0), analysis(120.0, 180.0), sung, clear))
    }

    @Test
    fun callsASoftVerseSung() {
        // Soft verse (mask 0.3) until 186s, then instrumental outro 186-199.5s.
        val out = analysis(120.0, 200.0, listOf(vocals(155.0, 200.0, 0.3f, listOf(186.0 to 199.5))))
        val plan = assertNotNull(plan(out, analysis(120.0, 180.0), null, clear))
        assertTrue(plan.out.loopStart >= 186.0)
        assertTrue(plan.out.loopEnd <= 199.5)
        assertEquals(LoopMix.Check.MASK, plan.out.checkedBy)
    }

    @Test
    fun fallsBackTo2BarLoopAndRefusesChoppy1BarStutters() {
        // Clean 2-bar outro (4s at 120 BPM): 194.5..198.5 after final lyric at 194.0.
        val twoBarSung = listOf(LoopMix.Span(150.0, 194.0))
        val twoBarPlan = assertNotNull(plan(analysis(120.0, 200.0), analysis(120.0, 180.0), twoBarSung, clear))
        assertEquals(2, twoBarPlan.out.bars)

        // Only 1 clean bar exists at the end (196.5..198.5): refused so planner uses clean DJ blend instead.
        val oneBarSung = listOf(LoopMix.Span(150.0, 196.0))
        assertNull(plan(analysis(120.0, 200.0), analysis(120.0, 180.0), oneBarSung, clear))
    }

    @Test
    fun anOpenLinesGuessedTailIsLeftToTheMask() {
        // Line-synced lyrics: last line starts at 184s with no stated end, so its guessed
        // tail stretches to 194s; only the first 2s (184..186s) are certain, and the mask
        // confirms vocals stop at 187s leaving a clean 4-bar outro from 187..199s.
        val lines = listOf(
            LoopMix.Line(176_000L, null, blank = false),
            LoopMix.Line(184_000L, null, blank = false),
        )
        val spans = LoopMix.sungSpans(lines)
        val quiet = listOf(187.0 to 199.5)
        val out = analysis(120.0, 200.0, listOf(vocals(160.0, 200.0, 0.8f, quiet)))
        val plan = assertNotNull(plan(out, analysis(120.0, 180.0), spans, clear))
        assertEquals(LoopMix.Check.LYRICS_AND_MASK, plan.out.checkedBy)
        // never over a line's first words
        for (span in spans) assertTrue(plan.out.loopStart - 0.3 >= span.certainUntil || plan.out.loopEnd <= span.start)
        // and without a mask, the guessed tails still block it
        assertNull(plan(analysis(120.0, 200.0, quiet = listOf(196.0 to 200.0)), analysis(120.0, 180.0), spans, clear))
    }

    @Test
    fun makesNoLoopMixWhenNoBarIsInstrumental() {
        assertNull(plan(analysis(120.0, 200.0), analysis(120.0, 180.0), listOf(LoopMix.Span(0.0, 200.0)), clear))
    }

    @Test
    fun turnsSyncedLinesIntoPaddedSpansALineWithoutAnEndSungUntilTheNext() {
        val spans = LoopMix.sungSpans(
            listOf(
                LoopMix.Line(10_000, 12_000, blank = false),
                LoopMix.Line(13_000, null, blank = false),
                LoopMix.Line(16_000, null, blank = true),
                LoopMix.Line(20_000, 21_000, blank = false),
            ),
        )
        assertEquals(9.85, spans[0].start, 1e-9)
        assertEquals(12.35, spans[0].end, 1e-9)
        assertEquals(16.35, spans[1].end, 1e-9)
        assertEquals(3, spans.size)
    }

    @Test
    fun musicVideosGetNoLoopMixOnEitherSide() {
        val out = analysis(120.0, 200.0)
        val inn = analysis(120.0, 180.0)
        assertNull(LoopMix.plan(out, 200.0, inn, 180.0, 0.0, clear, clear, outVideo = true))
        assertNull(LoopMix.plan(out, 200.0, inn, 180.0, 0.0, clear, clear, inVideo = true))
    }

    @Test
    fun noMaskAndNoLyricsMeansNoLoop() {
        assertNull(plan(analysis(120.0, 200.0), analysis(120.0, 180.0), null, null))
    }
}
