package com.abhishek.ame.music

import com.abhishek.ame.music.data.model.SPOTIFY_PENDING_PREFIX
import com.abhishek.ame.music.data.model.Song
import com.abhishek.ame.music.data.sources.SourceRegistry
import com.abhishek.ame.music.data.stats.ListeningAge
import com.abhishek.ame.music.data.stats.ListeningAgeSnapshot
import com.abhishek.ame.music.data.stats.RankedEntry
import com.abhishek.ame.music.data.stats.RankedSong
import com.abhishek.ame.music.data.stats.ReplayPeriod
import com.abhishek.ame.music.data.stats.ReplaySummary
import com.abhishek.ame.music.playback.smart.EnergySample
import com.abhishek.ame.music.playback.smart.TrackAnalysis
import com.abhishek.ame.music.ui.replay.ReplayStoryPage
import com.abhishek.ame.music.ui.replay.findAcousticHookMs
import com.abhishek.ame.music.ui.replay.replayHighlightStartMs
import com.abhishek.ame.music.ui.replay.soundtrackFor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ListeningAgeTest {

    @Test
    fun `remains hidden until minimum song, play, time, and dated-release thresholds are met`() {
        val tooFewSongs = sampleSummary(
            albums = listOf(
                RankedEntry("A1", "Artist", null, "MPRE_1", 15 * 60_000L, 8),
                RankedEntry("A2", "Artist", null, "MPRE_2", 15 * 60_000L, 8),
                RankedEntry("A3", "Artist", null, "MPRE_3", 10 * 60_000L, 6),
            ),
            totalMs = 40 * 60_000L,
            totalPlays = 22,
            distinctSongs = 8,
            distinctAlbums = 3,
        )
        assertNull(
            ListeningAge.analyze(
                tooFewSongs,
                albumYears = mapOf("MPRE_1" to 2022, "MPRE_2" to 2023, "MPRE_3" to 2024),
                currentYear = 2026,
            ),
        )

        val undated = sampleSummary(
            albums = listOf(
                RankedEntry("A1", "Artist", null, "MPRE_1", 20 * 60_000L, 10),
                RankedEntry("A2", "Artist", null, "MPRE_2", 20 * 60_000L, 10),
                RankedEntry("A3", "Artist", null, "MPRE_3", 20 * 60_000L, 10),
            ),
            totalMs = 60 * 60_000L,
            totalPlays = 30,
            distinctSongs = 20,
            distinctAlbums = 3,
        )
        assertNull(ListeningAge.analyze(undated, albumYears = emptyMap(), currentYear = 2026))
    }

    @Test
    fun `5-year window picks dominant era and resists isolated outlier songs`() {
        val baseAlbums = listOf(
            RankedEntry("90s A", "Band 1", null, "MPRE_94", 25 * 60_000L, 7),
            RankedEntry("90s B", "Band 2", null, "MPRE_95", 25 * 60_000L, 7),
            RankedEntry("90s C", "Band 3", null, "MPRE_96", 20 * 60_000L, 5),
            RankedEntry("90s D", "Band 4", null, "MPRE_97", 10 * 60_000L, 3),
            RankedEntry("90s E", "Band 5", null, "MPRE_98", 10 * 60_000L, 3),
        )
        val years = mapOf(
            "MPRE_94" to 1994,
            "MPRE_95" to 1995,
            "MPRE_96" to 1996,
            "MPRE_97" to 1997,
            "MPRE_98" to 1998,
            "MPRE_25" to 2025,
        )

        val initial = ListeningAge.analyze(
            sampleSummary(
                albums = baseAlbums,
                genres = listOf(RankedEntry("Rock", null, null, null, 90 * 60_000L, 25)),
                totalMs = 90 * 60_000L,
                totalPlays = 25,
                distinctSongs = 18,
                distinctAlbums = 5,
                peakHour = 23,
            ),
            albumYears = years,
            currentYear = 2026,
        )
        assertNotNull(initial)
        assertTrue("Expected ~48-52 listening age, got ${initial!!.age}", initial.age in 47..53)
        assertEquals(1994, initial.eraStartYear)

        // Adding a couple of 2025 songs must not shift the winning 5-year window or age.
        val afterOutliers = ListeningAge.analyze(
            sampleSummary(
                albums = baseAlbums + RankedEntry("New Single", "Pop", null, "MPRE_25", 8 * 60_000L, 3),
                genres = listOf(RankedEntry("Rock", null, null, null, 90 * 60_000L, 25)),
                totalMs = 98 * 60_000L,
                totalPlays = 28,
                distinctSongs = 20,
                distinctAlbums = 6,
                peakHour = 23,
            ),
            albumYears = years,
            currentYear = 2026,
        )
        assertNotNull(afterOutliers)
        assertEquals(initial.age, afterOutliers!!.age)
        assertEquals(initial.eraStartYear, afterOutliers.eraStartYear)
    }

    @Test
    fun `hysteresis blocks small shifts and only updates when a new era clearly overtakes`() {
        val summary90s = sampleSummary(
            albums = listOf(
                RankedEntry("90s A", "Band 1", null, "MPRE_94", 20 * 60_000L, 6),
                RankedEntry("90s B", "Band 2", null, "MPRE_95", 15 * 60_000L, 6),
                RankedEntry("90s C", "Band 3", null, "MPRE_96", 10 * 60_000L, 5),
                RankedEntry("90s D", "Band 4", null, "MPRE_97", 8 * 60_000L, 3),
                RankedEntry("90s E", "Band 5", null, "MPRE_98", 7 * 60_000L, 3),
            ),
            totalMs = 60 * 60_000L,
            totalPlays = 23,
            distinctSongs = 16,
            distinctAlbums = 5,
        )
        val years = mapOf(
            "MPRE_94" to 1994,
            "MPRE_95" to 1995,
            "MPRE_96" to 1996,
            "MPRE_97" to 1997,
            "MPRE_98" to 1998,
            "MPRE_21" to 2021,
            "MPRE_22" to 2022,
            "MPRE_23" to 2023,
            "MPRE_24" to 2024,
            "MPRE_25" to 2025,
        )
        val first = ListeningAge.computeCandidate(summary90s, { a, _ -> years[a] }, 2026)!!
        val snapshot = ListeningAgeSnapshot(
            periodKey = "THIS_YEAR:2026",
            profile = first.profile,
            windowMs = first.windowMs,
            datedItems = first.datedItems,
            playsAtUpdate = 23,
            updatedAtMs = 1_000L,
        )

        // New era barely ahead (62m vs 60m, < 15% lead) and only +3 plays -> stays locked.
        val weakChallengerSummary = sampleSummary(
            albums = listOf(
                RankedEntry("2021", "A", null, "MPRE_21", 12 * 60_000L, 6),
                RankedEntry("2022", "B", null, "MPRE_22", 20 * 60_000L, 6),
                RankedEntry("2023", "C", null, "MPRE_23", 12 * 60_000L, 5),
                RankedEntry("2024", "D", null, "MPRE_24", 10 * 60_000L, 5),
                RankedEntry("2025", "E", null, "MPRE_25", 8 * 60_000L, 4),
            ),
            totalMs = 62 * 60_000L,
            totalPlays = 26,
            distinctSongs = 18,
            distinctAlbums = 5,
        )
        val weak = ListeningAge.computeCandidate(weakChallengerSummary, { a, _ -> years[a] }, 2026)!!
        val kept = ListeningAge.stabilize(weak, snapshot, totalPlays = 26, nowMs = 2_000L)
        assertEquals(first.profile.age, kept.profile.age)

        // Strong lead (>= 15% more listening) and >= 10 more plays -> transitions cleanly.
        val strongSummary = sampleSummary(
            albums = listOf(
                RankedEntry("2021", "A", null, "MPRE_21", 20 * 60_000L, 8),
                RankedEntry("2022", "B", null, "MPRE_22", 25 * 60_000L, 9),
                RankedEntry("2023", "C", null, "MPRE_23", 20 * 60_000L, 8),
                RankedEntry("2024", "D", null, "MPRE_24", 15 * 60_000L, 7),
                RankedEntry("2025", "E", null, "MPRE_25", 10 * 60_000L, 5),
            ),
            totalMs = 90 * 60_000L,
            totalPlays = 37,
            distinctSongs = 22,
            distinctAlbums = 5,
        )
        val strong = ListeningAge.computeCandidate(strongSummary, { a, _ -> years[a] }, 2026)!!
        val transitioned = ListeningAge.stabilize(strong, snapshot, totalPlays = 37, nowMs = 2_000L)
        assertEquals(strong.profile.age, transitioned.profile.age)
        assertTrue(transitioned.profile.age < 26)
    }

    @Test
    fun `progress reports missing listening thresholds before dated-release counts`() {
        val early = sampleSummary(
            totalMs = 12 * 60_000L,
            totalPlays = 8,
            distinctSongs = 6,
            distinctAlbums = 2,
        )
        val earlyProgress = ListeningAge.progress(early, { _, _ -> null }, 2026)
        assertEquals(6, earlyProgress.distinctSongs)
        assertEquals(8, earlyProgress.totalPlays)
        assertEquals(12, earlyProgress.totalMinutes)
        assertTrue(!earlyProgress.coreThresholdsMet)
        assertTrue(earlyProgress.requirementSummary.contains("6/15 songs"))

        val needingYears = sampleSummary(
            albums = listOf(RankedEntry("One", "A", null, "MPRE_1", 10 * 60_000L, 5)),
            totalMs = 45 * 60_000L,
            totalPlays = 25,
            distinctSongs = 18,
            distinctAlbums = 4,
        )
        val yearsProgress = ListeningAge.progress(needingYears, { id, _ -> if (id == "MPRE_1") 2020 else null }, 2026)
        assertTrue(yearsProgress.coreThresholdsMet)
        assertEquals(1, yearsProgress.datedItems)
        assertTrue(yearsProgress.requirementSummary.contains("1/5 dated releases"))
    }

    @Test
    fun `soundtrackFor groups paired slides and replayHighlightStartMs targets hook`() {
        val song1 = Song("vid_top_0001", "Anthem", "Artist A", "Album A", durationText = "3:20", albumId = "ALB_A")
        val song2 = Song("vid_art_0002", "Deep Cut", "Artist A", "Album B", durationText = "4:00", albumId = "ALB_B")
        val song3 = Song("vid_alb_0003", "Album Hit", "Artist B", "Top Album", durationText = "0:40", albumId = "ALB_TOP")
        val song4 = Song("vid_era_0004", "Closer", "Artist C", "Album D", durationText = null, albumId = "ALB_D")
        val summary = ReplaySummary(
            period = ReplayPeriod.THIS_YEAR,
            label = "2026",
            totalMs = 90 * 60_000L,
            totalPlays = 40,
            songs = listOf(
                RankedSong(song1, 40 * 60_000L, 20),
                RankedSong(song2, 25 * 60_000L, 10),
                RankedSong(song3, 25 * 60_000L, 10),
                RankedSong(song4, 15 * 60_000L, 5),
            ),
            artists = listOf(RankedEntry("Artist A", null, null, null, 65 * 60_000L, 30)),
            albums = listOf(RankedEntry("Top Album", "Artist B", null, "ALB_TOP", 25 * 60_000L, 10)),
            genres = emptyList(),
            hourOfDay = List(24) { 0L },
            busiestDay = "2026-12-01",
            busiestDayMs = 40 * 60_000L,
            distinctSongs = 4,
            distinctArtists = 3,
            distinctAlbums = 4,
            since = "2026-01",
        )

        // Consecutive slide pairs share tracks seamlessly
        assertEquals("vid_top_0001", summary.soundtrackFor(ReplayStoryPage.INTRO)?.videoId)
        assertEquals("vid_top_0001", summary.soundtrackFor(ReplayStoryPage.MINUTES)?.videoId)
        assertEquals("vid_art_0002", summary.soundtrackFor(ReplayStoryPage.ARTISTS)?.videoId)
        assertEquals("vid_art_0002", summary.soundtrackFor(ReplayStoryPage.SONGS)?.videoId)
        assertEquals("vid_alb_0003", summary.soundtrackFor(ReplayStoryPage.ALBUMS)?.videoId)
        assertEquals("vid_alb_0003", summary.soundtrackFor(ReplayStoryPage.GENRES)?.videoId)
        assertEquals("vid_era_0004", summary.soundtrackFor(ReplayStoryPage.HABITS)?.videoId)
        assertEquals("vid_era_0004", summary.soundtrackFor(ReplayStoryPage.AGE)?.videoId)
        assertEquals("vid_era_0004", summary.soundtrackFor(ReplayStoryPage.SUMMARY)?.videoId)

        // Hook timestamp skips 0:00 slow intros safely (unknown duration waits for STATE_READY container duration)
        assertEquals(52_000L, replayHighlightStartMs(song1)) // 200s * 0.30 = 60s -> capped 52s
        assertEquals(11_200L, replayHighlightStartMs(song3)) // 40s * 0.28
        assertEquals(0L, replayHighlightStartMs(song4)) // unknown duration defers to STATE_READY duration

        // Filters out addon keys and non-YT content:// disguised IDs so addons never mix into Replay
        val addonSong = Song(SourceRegistry.trackKey("tidal", "12345"), "Tidal Track", "Artist X", null)
        val unresolvedSpotify = Song("${SPOTIFY_PENDING_PREFIX}123", "Spotify Unresolved", "Artist Y", null)
        val disguisedLocal = Song("content://media/external/audio/99", "Broken Local", "Artist Z", null)
        val addonSummary = summary.copy(
            songs = listOf(
                RankedSong(addonSong, 90 * 60_000L, 50),
                RankedSong(unresolvedSpotify, 80 * 60_000L, 40),
                RankedSong(disguisedLocal, 70 * 60_000L, 30),
                RankedSong(song1, 40 * 60_000L, 20),
            ),
        )
        assertEquals("vid_top_0001", addonSummary.soundtrackFor(ReplayStoryPage.INTRO)?.videoId)

        // Real acoustic TrackAnalysis locates high-energy vocal chorus & snaps to phrase/downbeat
        val curve = (0..180 step 2).map { sec ->
            val peak = if (sec in 58..76) 0.92 else 0.32
            EnergySample(sec.toDouble(), peak)
        }
        val vocals = curve.map { sample -> if (sample.time in 58.0..76.0) 0.90 else 0.10 }
        val analysis = TrackAnalysis(
            status = TrackAnalysis.STATUS_READY,
            trackId = "vid_top_0001",
            duration = 200.0,
            introEndTime = 14.0,
            outroStartTime = 175.0,
            phraseBoundaries = listOf(14.0, 56.5, 98.0),
            downbeats = listOf(14.0, 56.0, 58.2, 60.0),
            energyCurve = curve,
            vocalActivityMask = vocals,
        )
        assertEquals(56_500L, findAcousticHookMs(analysis, 52_000L))
    }

    private fun sampleSummary(
        albums: List<RankedEntry> = emptyList(),
        genres: List<RankedEntry> = emptyList(),
        totalMs: Long,
        totalPlays: Int,
        distinctSongs: Int,
        distinctAlbums: Int,
        peakHour: Int? = 20,
    ): ReplaySummary {
        val hours = MutableList(24) { 0L }
        if (peakHour != null) hours[peakHour] = totalMs
        return ReplaySummary(
            period = ReplayPeriod.THIS_YEAR,
            label = "2026",
            totalMs = totalMs,
            totalPlays = totalPlays,
            songs = listOf(RankedSong(Song("vid12345678", "Track", "Artist", null), totalMs, totalPlays)),
            artists = listOf(RankedEntry("Artist", null, null, null, totalMs, totalPlays)),
            albums = albums,
            genres = genres,
            hourOfDay = hours,
            busiestDay = "2026-12-01",
            busiestDayMs = totalMs,
            distinctSongs = distinctSongs,
            distinctArtists = 4,
            distinctAlbums = distinctAlbums,
            since = "2026-01",
        )
    }
}
