package com.abhishek.ame.music

import com.abhishek.ame.music.auth.GoogleAccountSession
import com.abhishek.ame.music.auth.YouTubeProfile
import com.abhishek.ame.music.auth.adjacentProfile
import com.abhishek.ame.music.auth.flattenedProfiles
import com.abhishek.ame.music.auth.statsScopeKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AccountSessionsTest {
    private val a = GoogleAccountSession("a", "cookie-a", profiles = listOf(
        YouTubeProfile("a-personal", "Personal"), YouTubeProfile("a-brand", "Brand"),
    ))
    private val b = GoogleAccountSession("b", "cookie-b", profiles = listOf(
        YouTubeProfile("b-personal", "Personal"), YouTubeProfile("b-brand", "Brand"),
    ))

    @Test fun `profiles retain account then profile ordering`() {
        assertEquals(listOf("a" to "a-personal", "a" to "a-brand", "b" to "b-personal", "b" to "b-brand"),
            flattenedProfiles(listOf(a, b)))
    }

    @Test fun `next previous and boundaries do not wrap`() {
        assertEquals("a" to "a-brand", adjacentProfile(listOf(a, b), "a", "a-personal", true))
        assertEquals("b" to "b-personal", adjacentProfile(listOf(a, b), "b", "b-brand", false))
        assertNull(adjacentProfile(listOf(a, b), "a", "a-personal", false))
        assertNull(adjacentProfile(listOf(a, b), "b", "b-brand", true))
    }

    @Test fun `one profile has no adjacent profile`() {
        val only = GoogleAccountSession("a", "cookie", profiles = listOf(YouTubeProfile("p", "Personal")))
        assertNull(adjacentProfile(listOf(only), "a", "p", true))
        assertNull(adjacentProfile(listOf(only), "a", "p", false))
    }

    @Test fun `statsScopeKey isolates accounts and survives cookie rotation`() {
        val firstLogin = GoogleAccountSession(
            accountId = "cookie-hash-1",
            cookie = "SAPISID=old",
            email = "User@Example.com",
            profiles = listOf(YouTubeProfile("sync-1", "Personal", dataSyncId = "sync-1")),
            activeProfileId = "sync-1",
        )
        val relogin = firstLogin.copy(accountId = "cookie-hash-2", cookie = "SAPISID=new")
        val secondAccount = GoogleAccountSession(
            accountId = "cookie-hash-3",
            cookie = "SAPISID=other",
            email = "other@example.com",
            profiles = listOf(YouTubeProfile("sync-2", "Other", dataSyncId = "sync-2")),
            activeProfileId = "sync-2",
        )
        assertEquals(statsScopeKey(firstLogin), statsScopeKey(relogin))
        assertNotEquals(statsScopeKey(firstLogin), statsScopeKey(secondAccount))
        assertNull(statsScopeKey(null))
    }
}
