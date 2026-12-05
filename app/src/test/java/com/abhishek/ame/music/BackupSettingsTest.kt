package com.abhishek.ame.music.data.stats

import com.abhishek.ame.music.data.AppUpdateChecker
import com.abhishek.ame.music.data.settings.AppSettings
import com.abhishek.ame.music.playback.EffectPreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupSettingsTest {

    @Test
    fun backupFilePreservesAppGlassEffectSettingsAndPresets() {
        val file = Backup.BackupFile(
            versionName = "0.1.7-beta1",
            settings = mapOf(
                "liquid_glass" to Backup.PrefValue.of(true)!!,
                "smart_fade_enabled" to Backup.PrefValue.of(true)!!,
                "crossfade_seconds" to Backup.PrefValue.of(6)!!,
            ),
            glassSettings = mapOf(
                "profile" to Backup.PrefValue.of("quality")!!,
                "blur" to Backup.PrefValue.of(4.0f)!!,
                "bar_folds" to Backup.PrefValue.of(false)!!,
            ),
            effectSettings = mapOf(
                "reverb" to Backup.PrefValue.of(0.45f)!!,
                "speed" to Backup.PrefValue.of(1.05f)!!,
                "pitch" to Backup.PrefValue.of(0.95f)!!,
            ),
            effectPresets = listOf(
                EffectPreset(
                    id = "custom-1",
                    name = "Night Mix",
                    speed = 0.9f,
                    pitch = 0.95f,
                    reverbAmount = 0.4f,
                    builtIn = false,
                ),
            ),
        )

        val encoded = Backup.json.encodeToString(Backup.BackupFile.serializer(), file)
        val decoded = Backup.json.decodeFromString(Backup.BackupFile.serializer(), encoded)

        assertEquals(true, decoded.settings["liquid_glass"]?.decoded())
        assertEquals(true, decoded.settings["smart_fade_enabled"]?.decoded())
        assertEquals(6, decoded.settings["crossfade_seconds"]?.decoded())

        assertNotNull(decoded.glassSettings)
        val glass = decoded.glassSettings!!
        assertEquals("quality", glass["profile"]?.decoded())
        assertEquals(4.0f, glass["blur"]?.decoded())
        assertEquals(false, glass["bar_folds"]?.decoded())

        assertNotNull(decoded.effectSettings)
        val effects = decoded.effectSettings!!
        assertEquals(0.45f, effects["reverb"]?.decoded())
        assertEquals(1.05f, effects["speed"]?.decoded())
        assertEquals(0.95f, effects["pitch"]?.decoded())

        assertNotNull(decoded.effectPresets)
        val presets = decoded.effectPresets!!
        assertEquals(1, presets.size)
        assertEquals("Night Mix", presets[0].name)
    }

    @Test
    fun legacyV2BackupDecodesWithNullExtendedSettingBlocks() {
        val raw = """
            {
              "app": "ame",
              "version": 2,
              "settings": {
                "liquid_glass": { "type": "bool", "value": "true" }
              }
            }
        """.trimIndent()

        val decoded = Backup.json.decodeFromString(Backup.BackupFile.serializer(), raw)
        assertEquals(true, decoded.settings["liquid_glass"]?.decoded())
        assertNull(decoded.glassSettings)
        assertNull(decoded.effectSettings)
        assertNull(decoded.effectPresets)
    }

    @Test
    fun betaReleaseIsOfferedOnlyOnBetaChannelAfterStable016() {
        assertTrue(AppUpdateChecker.isUpdateEligible("0.1.7-beta1", "0.1.6", AppSettings.UpdateChannel.BETA))
        assertFalse(AppUpdateChecker.isUpdateEligible("0.1.7-beta1", "0.1.6", AppSettings.UpdateChannel.STABLE))
    }
}
