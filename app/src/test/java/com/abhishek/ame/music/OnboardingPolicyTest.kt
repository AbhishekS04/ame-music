package com.abhishek.ame.music

import android.content.SharedPreferences
import com.abhishek.ame.music.data.settings.AppSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

class OnboardingPolicyTest {

    @Test
    fun freshInstallShowsOnboardingOnce() {
        val map = mutableMapOf<String, Any?>()
        val prefs = mapPrefs(map)

        val complete = AppSettings.resolveOnboardingComplete(prefs, hasSignedInAccount = false)

        assertFalse(complete)
        assertFalse(map.containsKey("onboarding_complete"))
    }

    @Test
    fun existingUpgradeWithoutOnboardingFlagSkipsOnboardingAndPersistsFlag() {
        val map = mutableMapOf<String, Any?>("theme_mode" to "DARK")
        val prefs = mapPrefs(map)

        val complete = AppSettings.resolveOnboardingComplete(prefs, hasSignedInAccount = false)

        assertTrue(complete)
        assertEquals(true, map["onboarding_complete"])
    }

    @Test
    fun signedInRestoredSessionSkipsOnboardingAndPersistsFlag() {
        val map = mutableMapOf<String, Any?>()
        val prefs = mapPrefs(map)

        val complete = AppSettings.resolveOnboardingComplete(prefs, hasSignedInAccount = true)

        assertTrue(complete)
        assertEquals(true, map["onboarding_complete"])
    }

    @Test
    fun explicitFalseOnboardingFlagIsRespectedEvenWithExistingPrefs() {
        val map = mutableMapOf<String, Any?>(
            "theme_mode" to "DARK",
            "onboarding_complete" to false,
        )
        val prefs = mapPrefs(map)

        val complete = AppSettings.resolveOnboardingComplete(prefs, hasSignedInAccount = true)

        assertFalse(complete)
    }

    private fun mapPrefs(backing: MutableMap<String, Any?>): SharedPreferences {
        val editor = Proxy.newProxyInstance(
            SharedPreferences.Editor::class.java.classLoader,
            arrayOf(SharedPreferences.Editor::class.java),
        ) { proxy, method, args ->
            when (method.name) {
                "putBoolean" -> {
                    backing[args[0] as String] = args[1] as Boolean
                    proxy
                }
                "putString" -> {
                    backing[args[0] as String] = args[1]
                    proxy
                }
                "putInt" -> {
                    backing[args[0] as String] = args[1]
                    proxy
                }
                "remove" -> {
                    backing.remove(args[0] as String)
                    proxy
                }
                "clear" -> {
                    backing.clear()
                    proxy
                }
                "commit" -> true
                "apply" -> Unit
                else -> null
            }
        } as SharedPreferences.Editor

        return Proxy.newProxyInstance(
            SharedPreferences::class.java.classLoader,
            arrayOf(SharedPreferences::class.java),
        ) { _, method, args ->
            when (method.name) {
                "contains" -> backing.containsKey(args[0] as String)
                "getBoolean" -> (backing[args[0] as String] as? Boolean) ?: (args[1] as Boolean)
                "getString" -> (backing[args[0] as String] as? String) ?: (args[1] as? String)
                "getInt" -> (backing[args[0] as String] as? Int) ?: (args[1] as Int)
                "getAll" -> backing.toMap()
                "edit" -> editor
                else -> null
            }
        } as SharedPreferences
    }
}
