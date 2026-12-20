package com.abhishek.ame.music

import com.abhishek.ame.music.data.GlassProfile
import com.abhishek.ame.music.ui.glass.DeviceGlassTier
import com.abhishek.ame.music.ui.glass.GlassStyle
import com.abhishek.ame.music.ui.glass.glassResolutionScale
import com.abhishek.ame.music.ui.glass.shouldUseTranslucentGlassFallback
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GlassOptimizationTest {

    @Test
    fun glassResolutionScaleScalesByTierAndBlur() {
        val highNoBlur = glassResolutionScale(0f, DeviceGlassTier.HIGH)
        val high2dpBlur = glassResolutionScale(2f, DeviceGlassTier.HIGH)
        val mid2dpBlur = glassResolutionScale(2f, DeviceGlassTier.MID)
        val low2dpBlur = glassResolutionScale(2f, DeviceGlassTier.LOW)

        assertTrue(highNoBlur > high2dpBlur)
        assertTrue(high2dpBlur > mid2dpBlur)
        assertTrue(mid2dpBlur > low2dpBlur)
        assertEquals(0.45f, glassResolutionScale(2f, DeviceGlassTier.HIGH, overrideScale = 0.45f), 0.001f)
        assertEquals(0.20f, glassResolutionScale(2f, DeviceGlassTier.HIGH, overrideScale = 0.05f), 0.001f)
    }

    @Test
    fun frostProfileUsesSolidBlurWithoutLensRefraction() {
        val frost = GlassProfile.Frost.config()
        assertEquals(GlassStyle.BLUR, frost.style)
        assertEquals(0f, frost.lensHeight, 0.001f)
        assertEquals(0f, frost.lensAmount, 0.001f)
        assertTrue(frost.blurRadius >= 18f)
        assertTrue(frost.surfaceOpacity >= 0.55f)
        assertTrue(frost.richFrostColors)
        assertTrue(frost.freezeOnScroll)
        assertFalse(shouldUseTranslucentGlassFallback(frost.style, renderEffectSupported = true))
    }

    @Test
    fun translucentAndFullProfilesMapLegacyKeysCleanly() {
        val translucent = GlassProfile.Translucent.config()
        assertEquals(GlassStyle.TRANSPARENT, translucent.style)
        assertTrue(shouldUseTranslucentGlassFallback(translucent.style, renderEffectSupported = true))

        val full = GlassProfile.Full.config()
        assertEquals(GlassStyle.LIQUID, full.style)
        assertFalse(shouldUseTranslucentGlassFallback(full.style, renderEffectSupported = true))

        assertEquals(GlassProfile.Translucent, GlassProfile.fromKey("performance"))
        assertEquals(GlassProfile.Frost, GlassProfile.fromKey("frost"))
        assertEquals(GlassProfile.Full, GlassProfile.fromKey("balanced"))
        assertEquals(GlassProfile.Full, GlassProfile.fromKey("quality"))
    }
}
