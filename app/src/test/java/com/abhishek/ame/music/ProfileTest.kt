package com.abhishek.ame.music

import com.abhishek.ame.music.data.profile.FriendProfile
import com.abhishek.ame.music.data.profile.FriendProfileLink
import com.abhishek.ame.music.data.profile.ProfileStore
import com.abhishek.ame.music.data.profile.SelfProfile
import com.abhishek.ame.music.data.stats.ProfileDayActivity
import com.abhishek.ame.music.data.stats.ProfileListeningSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate

class ProfileTest {

    @Test
    fun `empty snapshot builds 14 Sunday-to-Saturday weeks ending on today's week`() {
        val sampleDay = LocalDate.of(2026, 12, 18) // Friday
        val snapshot = ProfileListeningSnapshot.empty(today = sampleDay)
        assertEquals(7, snapshot.weekDays.size)
        assertEquals(DayOfWeek.MONDAY, snapshot.weekDays.first().date.dayOfWeek)
        assertEquals(DayOfWeek.SUNDAY, snapshot.weekDays.last().date.dayOfWeek)
        assertEquals(14 * 7, snapshot.heatmapDays.size)
        assertEquals(DayOfWeek.SUNDAY, snapshot.heatmapDays.first().date.dayOfWeek)
        assertEquals(DayOfWeek.SATURDAY, snapshot.heatmapDays.last().date.dayOfWeek)
        assertEquals(1, snapshot.heatmapDays.count { it.isToday })
    }

    @Test
    fun `friend link round-trips self profile without a server database`() {
        val today = LocalDate.of(2026, 12, 18)
        val monday = today.minusDays((today.dayOfWeek.value - 1).toLong())
        val stats = ProfileListeningSnapshot(
            totalPlays = 148,
            totalMinutes = 720,
            activeDays = 19,
            currentStreakDays = 6,
            level = 7,
            weekDays = (0L..6L).map { offset ->
                ProfileDayActivity(
                    date = monday.plusDays(offset),
                    dayOfMonth = monday.plusDays(offset).dayOfMonth,
                    seconds = if (offset % 2L == 0L) 1800 else 0,
                    isToday = monday.plusDays(offset) == today,
                )
            },
            topArtist = "Arijit Singh",
        )
        val self = SelfProfile(
            id = "AB12CD34",
            customName = "Abhishek",
            handle = "abhi",
            bio = "Late night melodies",
            accentColorHex = 0xFF38BDF8L,
        )
        val link = FriendProfileLink.buildLink(
            self = self,
            fallbackName = "Fallback",
            avatarUrl = "https://example.com/avatar.jpg",
            stats = stats,
        )
        val parsed = FriendProfileLink.parse(link)
        assertNotNull(parsed)
        assertEquals("AB12CD34", parsed!!.id)
        assertEquals("Abhishek", parsed.displayName)
        assertEquals("abhi", parsed.handle)
        assertEquals("Late night melodies", parsed.bio)
        assertEquals("https://example.com/avatar.jpg", parsed.avatarUrl)
        assertEquals(0xFF38BDF8L, parsed.accentColorHex)
        assertEquals(148, parsed.totalPlays)
        assertEquals(7, parsed.level)
        assertEquals(19, parsed.activeDays)
        assertEquals(6, parsed.streakDays)
        assertEquals("Arijit Singh", parsed.topArtist)
        assertEquals(stats.weekActivityBits, parsed.weekActivityBits)
        assertNull(FriendProfileLink.parse("not-a-valid-friend-code"))
    }

    @Test
    fun `gif frame delay normalizer slows frantic loops while keeping normal cadence`() {
        // Minimal GIF89a with two Graphic Control Extensions: 10ms (fast) and 80ms (normal)
        val gif = byteArrayOf(
            'G'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(),
            '8'.code.toByte(), '9'.code.toByte(), 'a'.code.toByte(),
            1, 0, 1, 0, 0, 0, 0, // Logical Screen Descriptor (no GCT)
            0x21, 0xF9.toByte(), 0x04, 0x00, 0x01, 0x00, 0x00, 0x00, // 1 cs (10ms) -> clamped to 6 cs
            0x21, 0xF9.toByte(), 0x04, 0x00, 0x08, 0x00, 0x00, 0x00, // 8 cs (80ms) -> preserved
            0x3B, // Trailer
        )
        val changed = ProfileStore.clampGifFrameDelays(gif)
        assertEquals(true, changed)
        assertEquals(6, gif[17].toInt() and 0xFF)
        assertEquals(8, gif[25].toInt() and 0xFF)
    }

    @Test
    fun `heatmap compact encoding round-trips all 5 intensity tiers across 14 weeks`() {
        val today = LocalDate.of(2026, 12, 18)
        val base = ProfileListeningSnapshot.empty(today = today).heatmapDays
        val synthetic = base.mapIndexed { idx, cell ->
            val secs = when (idx % 5) {
                0 -> 0
                1 -> 10 * 60
                2 -> 30 * 60
                3 -> 60 * 60
                else -> 110 * 60
            }
            cell.copy(seconds = secs)
        }
        val compact = ProfileStore.encodeHeatmapCompact(synthetic)
        assertEquals(98, compact.length)
        assertTrue(compact.startsWith("0123401234"))

        val friend = FriendProfile(
            id = "u_test",
            displayName = "Test",
            handle = "tester",
            heatmapCompact = compact,
        )
        val decoded = friend.heatmapDays(today = today)
        assertEquals(98, decoded.size)
        assertEquals(0, decoded[0].seconds)
        assertTrue(decoded[1].seconds in 1 until 15 * 60)
        assertTrue(decoded[2].seconds in 15 * 60 until 45 * 60)
        assertTrue(decoded[3].seconds in 45 * 60 until 90 * 60)
        assertTrue(decoded[4].seconds >= 90 * 60)
        assertEquals(1, decoded.count { it.isToday })
    }

    @Test
    fun `self profile cloud link status requires userId, token, and handle`() {
        val local = SelfProfile(id = "AB12CD34", customName = "Abhi")
        assertFalse(local.isCloudLinked)

        val linked = local.copy(
            cloudUserId = "u_1234",
            cloudToken = "tok_secret",
            handle = "abhi",
        )
        assertTrue(linked.isCloudLinked)
    }

    @Test
    fun `cloud profile QR urls and deep links parse cleanly to handle`() {
        val webUrl = FriendProfileLink.buildCloudProfileUrl("@Abhishek")
        assertEquals("https://ame-profiles.abhishek23main.workers.dev/u/@abhishek", webUrl)

        val fromWeb = FriendProfileLink.parse(webUrl)
        assertNotNull(fromWeb)
        assertEquals("abhishek", fromWeb!!.handle)

        val fromDeep = FriendProfileLink.parse("ame://friend?u=abhishek")
        assertNotNull(fromDeep)
        assertEquals("abhishek", fromDeep!!.handle)
    }
}
