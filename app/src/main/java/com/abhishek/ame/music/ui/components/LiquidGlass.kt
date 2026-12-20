/*
 * The glass rendering itself is Kyant0/backdrop (Apache-2.0), vendored at
 * [com.abhishek.ame.music.ui.glass.backdrop] — see that package for the
 * upstream attribution. This file is the integration glue, adapted from
 * EchoMusicApp/Echo-Music's GlassEffectConfig/Modifier.liquidGlass
 * (GPL-3.0), cut down from Echo's full per-component/vibrancy-slider config
 * to the single on/off switch Ame exposes in Settings. It is used by the
 * floating nav bar and, while enabled, the app-wide floating top controls.
 */
package com.abhishek.ame.music.ui.components

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.abhishek.ame.music.data.settings.AppSettings
import com.abhishek.ame.music.ui.glass.DeviceGlassTier
import com.abhishek.ame.music.ui.glass.LocalGlassFrozen
import com.abhishek.ame.music.ui.glass.backdrop.Backdrop
import com.abhishek.ame.music.ui.glass.backdrop.BackdropEffectScope
import com.abhishek.ame.music.ui.glass.backdrop.backdrops.LayerBackdrop
import com.abhishek.ame.music.ui.glass.backdrop.drawBackdrop
import com.abhishek.ame.music.ui.glass.backdrop.effects.blur
import com.abhishek.ame.music.ui.glass.backdrop.effects.colorControls
import com.abhishek.ame.music.ui.glass.backdrop.effects.lens
import com.abhishek.ame.music.ui.glass.backdrop.highlight.Highlight
import com.abhishek.ame.music.ui.glass.backdrop.highlight.HighlightElement
import com.abhishek.ame.music.ui.glass.backdrop.highlight.HighlightStyle
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.lerp
import com.abhishek.ame.music.ui.glass.GlassStyle
import com.abhishek.ame.music.ui.glass.LocalGlassEffectConfig
import com.abhishek.ame.music.ui.glass.glassSaturation
import com.abhishek.ame.music.ui.glass.glassResolutionScale
import com.abhishek.ame.music.ui.glass.isGlassAllowed
import com.abhishek.ame.music.ui.glass.rememberDeviceGlassTier
import com.abhishek.ame.music.ui.glass.backdrop.internal.ShapeProvider
import com.abhishek.ame.music.ui.glass.backdrop.shadow.Shadow
import kotlin.math.abs
import androidx.compose.ui.unit.dp

/** Whether the liquid glass nav bar is turned on — see [AppSettings.liquidGlass]. */
val LocalLiquidGlassEnabled = staticCompositionLocalOf { false }

/** The backdrop content (app UI) that a liquid glass surface samples from. */
val LocalAppBackdrop = com.abhishek.ame.music.ui.glass.LocalAppBackdrop

/**
 * Where a [liquidGlass] surface composed under it also records the glass it
 * draws — the sampled, blurred and tinted backdrop, without its rim or shadow —
 * so a lens above it can refract that surface rather than the page behind it.
 * The tab bar's travelling selection pill is the one reader; see
 * [com.abhishek.ame.music.ui.components.floatingtabbar.GlassSelectionPill].
 */
internal val LocalGlassExport = compositionLocalOf<LayerBackdrop?> { null }

/**
 * The backdrop blur pipeline requires [android.graphics.RenderEffect] on a
 * [android.graphics.RenderNode], available from Android 12 (API 31).
 */
fun isGlassSupported(sdkInt: Int = Build.VERSION.SDK_INT): Boolean = sdkInt >= Build.VERSION_CODES.S

/** Apple-matched defaults (Echo's GlassEffectConfig()), fixed rather than user sliders. */
private const val VIBRANCY = 1f
private const val BLUR_RADIUS_DP = 8f
private const val LENS_HEIGHT = 0.5f
private const val LENS_AMOUNT = 0.5f
private const val LENS_MAX_DP = 48f
private const val SURFACE_OPACITY = 0.4f

/**
 * Resolution fraction the glass surface records and processes its backdrop at.
 *
 * A third, which is what Echo's `glassResolutionScale` comes to at this blur
 * radius. It was briefly raised to a half while the sharp-text bug was being
 * chased — wrongly, as it turned out: the cause was a transparent backdrop, not
 * the resample (see MainActivity's `paintBackdrop`). A third is nine times fewer
 * pixels than full resolution through the colour matrix, the blur and the lens
 * shader, on as many as six surfaces at once in the middle of a fold, and the
 * blur is what hides the upscale.
 */
private const val GLASS_RESOLUTION_SCALE = 0.33f

/**
 * The hairline along a bar's edge, and what stands in for the glass rim
 * wherever the glass itself is not drawn.
 *
 * A surface filled with the theme's own `surface` colour has no edge of its own
 * against a dark page — it is the same near-black the page is. The glass gets
 * its edge from [Highlight], and this is that edge for everything that does not.
 */
internal val GLASS_EDGE_WIDTH = 0.5.dp
internal val GLASS_EDGE_COLOR = Color.White.copy(alpha = 0.10f)

/**
 * Icon and label colour for content sitting on a glass surface.
 *
 * Glass shows whatever is behind it rather than the theme's surface colour, so
 * the usual onSurface greys have nothing dependable to sit against. Pure black
 * or white off the theme's luminance is the only tint that holds against
 * arbitrary artwork, and it is what Echo's own glass nav bar uses.
 */
@Composable
fun glassContentColor(): Color =
    if (MaterialTheme.colorScheme.surface.luminance() > 0.5f) Color.Black else Color.White

/**
 * Selected-tab indicator colour for a glass surface: white in both themes.
 *
 * In light theme that is the inverse of [glassContentColor], a bright lift
 * behind a dark glyph. In dark theme it is a faint white lift over the bar's
 * dark glass rather than a black scrim pressed into it — the selected tab is
 * raised out of the bar, as on iOS, not sunk.
 */
@Composable
fun glassIndicatorColor(): Color =
    if (MaterialTheme.colorScheme.surface.luminance() > 0.5f) {
        Color.White.copy(alpha = 0.5f)
    } else {
        Color.White.copy(alpha = DARK_INDICATOR_OPACITY)
    }

/** The selected tab's pill in dark theme, a step whiter than the bar. */
private const val DARK_INDICATOR_OPACITY = 0.14f

/**
 * A lightweight visual match for liquid glass over a stable background.
 *
 * This keeps the same translucent tint, directional highlight and hairline as
 * [liquidGlass], but intentionally performs no backdrop capture, blur, lens
 * refraction or shadow rendering. When Liquid Glass is disabled or unsupported,
 * [fallbackColor] preserves the control's existing filled appearance.
 */
@Composable
fun Modifier.lightweightLiquidGlass(
    shape: CornerBasedShape,
    fallbackColor: Color,
): Modifier {
    val useGlass = LocalLiquidGlassEnabled.current && isGlassSupported()
    val glassTint = if (MaterialTheme.colorScheme.surface.luminance() > 0.5f) {
        Color(0xFFFAFAFA)
    } else {
        Color(0xFF121212)
    }
    val shapeProvider = ShapeProvider { shape }

    return clip(shape)
        .background(
            color = if (useGlass) glassTint.copy(alpha = SURFACE_OPACITY) else fallbackColor,
            shape = shape,
        )
        .then(
            if (useGlass) {
                HighlightElement(
                    shapeProvider = shapeProvider,
                    highlight = { Highlight.Default },
                )
            } else {
                Modifier
            },
        )
        .border(GLASS_EDGE_WIDTH, GLASS_EDGE_COLOR, shape)
}

/**
 * Just the rim of liquid glass — the directional [Highlight] that catches the
 * light along a glass edge — for a control that keeps its own fill.
 *
 * Over a flat, stable page the blur and lens of [liquidGlass] would sample a
 * single colour and change nothing a reader could see; the rim is the part
 * that reads as glass. No backdrop capture, so it costs a stroke. Nothing at
 * all while Liquid Glass is off or unsupported.
 */
@Composable
fun Modifier.liquidGlassRim(shape: CornerBasedShape): Modifier {
    if (!LocalLiquidGlassEnabled.current || !isGlassSupported()) return this
    val shapeProvider = remember(shape) { ShapeProvider { shape } }
    return then(
        HighlightElement(
            shapeProvider = shapeProvider,
            highlight = { Highlight.Default },
        ),
    )
}

/**
 * Renders this composable as a liquid glass surface sampling [LocalAppBackdrop]:
 * vibrancy, blur and lens refraction, then a theme-adaptive surface tint (light
 * glass on light theme, dark on dark). Returns the receiver unchanged on devices
 * without RenderEffect support — callers should still gate on [isGlassSupported]
 * to fall back to the regular Haze treatment there.
 *
 * Under "reduce dynamic blur" the surface is filled solid instead, which is what
 * that setting promises everywhere else in the app. It is checked here rather
 * than at each call site so there is one answer to it: [MainActivity] also stops
 * recording the backdrop layer when it is on, and a surface that still tried to
 * sample would be sampling a layer nothing is drawing into.
 *
 * [shape] is restricted to [CornerBasedShape] because the backdrop's lens effect
 * throws for any other shape type.
 */
@Composable
fun Modifier.liquidGlass(
    shape: CornerBasedShape,
    /** Drawn over the glass in place of the theme's default tint, when set. */
    surfaceTint: Color? = null,
): Modifier {
    if (!isGlassSupported()) return this
    val reduceDynamicBlur by AppSettings.reduceDynamicBlur.collectAsStateWithLifecycle()
    val config = LocalGlassEffectConfig.current
    if (reduceDynamicBlur || !config.globalEnabled || !isGlassAllowed() || config.style == GlassStyle.TRANSPARENT) {
        val isLightTheme = MaterialTheme.colorScheme.surface.luminance() > 0.5f
        val baseTint = if (isLightTheme) Color(0xFFFAFAFA) else Color(0xFF16161D)
        val fillAlpha = config.surfaceOpacity.coerceIn(0f, 1f)
        val topSheen = if (isLightTheme) {
            baseTint.copy(alpha = fillAlpha)
        } else {
            lerp(baseTint, Color(0xFF282834), 0.28f).copy(alpha = fillAlpha)
        }
        return clip(shape)
            .background(Brush.verticalGradient(listOf(topSheen, baseTint.copy(alpha = fillAlpha))), shape)
            .border(GLASS_EDGE_WIDTH, GLASS_EDGE_COLOR, shape)
    }

    val deviceTier = rememberDeviceGlassTier()
    val backdrop = LocalAppBackdrop.current
    val exportedBackdrop = LocalGlassExport.current
    val frozen = LocalGlassFrozen.current
    val density = LocalDensity.current
    val resolutionScale = glassResolutionScale(
        blurRadiusDp = config.blurRadius,
        tier = deviceTier,
        overrideScale = config.backdropScaleOverride,
    )
    val blurPx = with(density) { config.blurRadius.dp.toPx() } * resolutionScale
    val lensHeightPx = with(density) { (config.lensHeight * LENS_MAX_DP).dp.toPx() } * resolutionScale
    val lensAmountPx = with(density) { (config.lensAmount * LENS_MAX_DP).dp.toPx() } * resolutionScale
    val saturation = glassSaturation(config.vibrancy)
    val plainBlur = config.style == GlassStyle.BLUR

    val isLight = MaterialTheme.colorScheme.surface.luminance() > 0.5f
    val surfaceTintColor = remember(
        surfaceTint,
        isLight,
        plainBlur,
        config.richFrostColors,
        config.tintHue,
        config.tintStrength,
        config.surfaceOpacity,
    ) {
        if (surfaceTint != null) {
            surfaceTint
        } else {
            val themeTint = when {
                isLight -> Color(0xFFFAFAFA)
                plainBlur && config.richFrostColors -> Color(0xFF14141A)
                plainBlur -> Color(0xFF3E3E44)
                else -> Color(0xFF121212)
            }
            val effectiveTint = if (config.tintHue >= 0f && config.tintStrength > 0f) {
                val hsv = FloatArray(3)
                android.graphics.Color.colorToHSV(themeTint.toArgb(), hsv)
                val saturationHsv = (hsv[1] + (0.55f - hsv[1]) * config.tintStrength.coerceIn(0f, 1f)).coerceIn(0f, 1f)
                Color(android.graphics.Color.HSVToColor(floatArrayOf(config.tintHue, saturationHsv, hsv[2])))
            } else {
                themeTint
            }
            effectiveTint.copy(alpha = config.surfaceOpacity)
        }
    }

    val rimColor = remember(config.tintHue, config.tintStrength) {
        if (config.tintHue >= 0f && config.tintStrength > 0f) {
            val hue = Color(android.graphics.Color.HSVToColor(floatArrayOf(config.tintHue, 0.85f, 1f)))
            lerp(Color.White, hue, config.tintStrength)
        } else {
            Color.White
        }
    }
    val rimAlpha = config.highlightOpacity.coerceIn(0f, 1f)

    val shapeBlock: () -> Shape = remember(shape) { { shape } }
    val effectsBlock: BackdropEffectScope.() -> Unit = remember(
        saturation,
        blurPx,
        plainBlur,
        lensHeightPx,
        lensAmountPx,
        config.depthEffect,
        config.chromaticAberration,
    ) {
        {
            if (abs(saturation - 1f) > 0.005f) {
                colorControls(saturation = saturation)
            }
            if (blurPx > 0f) blur(blurPx)
            if (!plainBlur &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                (lensHeightPx > 0f || lensAmountPx > 0f)
            ) {
                lens(
                    refractionHeight = lensHeightPx,
                    refractionAmount = lensAmountPx,
                    depthEffect = config.depthEffect,
                    chromaticAberration = config.chromaticAberration,
                )
            }
        }
    }
    val highlightBlock: (() -> Highlight?)? = remember(plainBlur, rimColor, rimAlpha) {
        if (plainBlur) {
            null
        } else {
            {
                Highlight(
                    width = 0.8f.dp,
                    style = HighlightStyle.Default(
                        color = rimColor.copy(alpha = rimAlpha),
                        angle = 45f,
                    ),
                )
            }
        }
    }
    val shadowBlock: (() -> Shadow?)? = if (!plainBlur && deviceTier == DeviceGlassTier.HIGH) {
        DefaultGlassShadowBlock
    } else {
        null
    }
    val surfaceBlock: DrawScope.() -> Unit = remember(surfaceTintColor) {
        { drawRect(color = surfaceTintColor, size = size) }
    }
    val frostedRimAlpha = if (plainBlur) {
        (config.highlightOpacity * 0.50f).coerceIn(0.10f, 0.28f)
    } else {
        0f
    }

    return drawBackdrop(
        backdrop = backdrop,
        shape = shapeBlock,
        effects = effectsBlock,
        highlight = highlightBlock,
        shadow = shadowBlock,
        onDrawSurface = surfaceBlock,
        exportedBackdrop = exportedBackdrop,
        backdropScale = resolutionScale,
        frozen = frozen,
    ).then(
        if (plainBlur && frostedRimAlpha > 0f) {
            Modifier.border(0.6f.dp, rimColor.copy(alpha = frostedRimAlpha), shape)
        } else {
            Modifier
        },
    )
}

private val DefaultGlassShadowBlock: () -> Shadow? = { Shadow.Default }
