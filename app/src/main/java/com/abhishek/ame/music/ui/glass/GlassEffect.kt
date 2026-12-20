/**
 * Convx Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.abhishek.ame.music.ui.glass

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.abhishek.ame.music.ui.glass.backdrop.Backdrop
import com.abhishek.ame.music.ui.glass.backdrop.BackdropEffectScope
import com.abhishek.ame.music.ui.glass.backdrop.drawBackdrop
import com.abhishek.ame.music.ui.glass.backdrop.effects.blur
import com.abhishek.ame.music.ui.glass.backdrop.effects.colorControls
import com.abhishek.ame.music.ui.glass.backdrop.effects.lens
import com.abhishek.ame.music.ui.glass.backdrop.highlight.Highlight
import com.abhishek.ame.music.ui.glass.backdrop.highlight.HighlightStyle
import com.abhishek.ame.music.ui.glass.backdrop.isRenderEffectSupported
import com.abhishek.ame.music.ui.glass.backdrop.shadow.Shadow
import kotlin.math.abs

/**
 * User-configurable parameters of the liquid glass effect, sourced from DataStore
 * preferences in the settings and distributed through
 * [LocalGlassEffectConfig].
 */
@Stable
data class GlassEffectConfig(
    val globalEnabled: Boolean = true,
    val vibrancy: Float = 1.2f,
    /** Blur in dp applied to glass pills. User requested 2dp for landscape fix. */
    val blurRadius: Float = 2f,
    /** 0..1, mapped to 0..[LENS_MAX_DP] dp of lens refraction height. 0.4 = 40%. */
    val lensHeight: Float = 0.4f,
    /** 0..1, mapped to 0..[LENS_MAX_DP] dp of lens refraction amount. 0.6 = 60%. */
    val lensAmount: Float = 0.6f,
    val chromaticAberration: Boolean = false,
    val depthEffect: Boolean = false,
    /**
     * [Color.Unspecified] means adaptive, which is the default.
     *
     * It used to default to a fixed dark grey, which meant the adaptive branch
     * below was dead code: the film stayed dark over a light page, so in the
     * system's light setting every pill in the app was a dark slab with dark
     * ink on it. A colour set by hand in the settings still wins over the
     * adaptive answer — that is what setting it is for.
     */
    val surfaceTintColor: Color = Color.Unspecified,
    /** Specular rim ("pluck") colour. [Color.Unspecified] keeps the default white. */
    val highlightColor: Color = Color.Unspecified,
    /**
     * A colour of the listener's choosing for the glass, as a hue in degrees.
     *
     * [NO_TINT] leaves the material as it is: a film that follows the page it
     * is on and a white rim. A hue puts that colour through both, by
     * [tintStrength], rather than replacing them — the film still knows
     * whether it is over something light or dark, and only its cast changes.
     * Asked for in #29.
     */
    val tintHue: Float = NO_TINT,
    /** How far the glass is carried towards [tintHue], 0..1. */
    val tintStrength: Float = 0.5f,
    /** Specular rim opacity, 0..1. */
    val highlightOpacity: Float = EdgeHighlightAlpha,
    /** Which rendering style every glass surface uses. */
    val style: GlassStyle = GlassStyle.LIQUID,
    /** Optional override for the backdrop recording/processing scale (0.2..1.0), null = auto by tier. */
    val backdropScaleOverride: Float? = null,
    /** Freeze glass backdrop re-captures while the page scrolls to avoid mid-scroll jank. */
    val freezeOnScroll: Boolean = false,
    /** Keep Frost Blur deep obsidian charcoal with rich color glow instead of grey mist washout. */
    val richFrostColors: Boolean = true,
    /** Wash painted over the nav bar's selection puck. [Color.Unspecified] adapts
     *  to the theme: a dark wash on dark, a light one on light. */
    val puckColor: Color = Color.Unspecified,
    /** Puck wash opacity at rest. It eases toward clear while pressed. */
    val puckOpacity: Float = 0.8f,
    val surfaceOpacity: Float = 0.5f,
    val textColor: Color = Color.White,
    val playerEnabled: Boolean = true,
    val miniPlayerEnabled: Boolean = true,
    val navBarEnabled: Boolean = true,
    /** Tablet side panel — split from [navBarEnabled] so it can differ from the
     *  phone bottom bar's glass setting instead of always mirroring it. */
    val sidePanelEnabled: Boolean = true,
    /** Side panel gets its own effect tuning (unlike the other components,
     *  which all share [vibrancy]/[blurRadius]/[lensHeight]/[lensAmount]) —
     *  defaults match those shared values so it looks identical until
     *  explicitly customized. */
    val sidePanelVibrancy: Float = 1.2f,
    val sidePanelBlurRadius: Float = 2f,
    val sidePanelLensHeight: Float = 0.4f,
    val sidePanelLensAmount: Float = 0.6f,
    val sidePanelColor: Color = Color.Unspecified,
    val sidePanelSurfaceOpacity: Float = 0.5f,
    val sidePanelTextColor: Color = Color.White,
) {
    /** A copy of this config with the shared effect fields swapped for the
     *  side panel's own — pass this to Modifier.liquidGlass for the side
     *  panel instead of the raw config, since liquidGlass always reads the
     *  shared fields generically. */
    fun forSidePanel(): GlassEffectConfig = copy(
        vibrancy = sidePanelVibrancy,
        blurRadius = sidePanelBlurRadius,
        lensHeight = sidePanelLensHeight,
        lensAmount = sidePanelLensAmount,
        surfaceTintColor = sidePanelColor,
        surfaceOpacity = sidePanelSurfaceOpacity,
        textColor = sidePanelTextColor,
    )

    /**
     * Whether the glass effect should be rendered for [component], taking the master
     * switch and the per-component switch into account.
     */
    fun isEnabledFor(component: GlassComponent): Boolean =
        globalEnabled && when (component) {
            GlassComponent.PLAYER -> playerEnabled
            GlassComponent.MINI_PLAYER -> miniPlayerEnabled
            GlassComponent.NAV_BAR -> navBarEnabled
            GlassComponent.SIDE_PANEL -> sidePanelEnabled
        }

    /**
     * True when at least one surface would render glass. Used to decide whether
     * capturing the app backdrop is worth anything at all — with every component
     * off, nothing samples it and recording it is pure cost.
     */
    val anyComponentEnabled: Boolean
        get() = globalEnabled &&
            (playerEnabled || miniPlayerEnabled || navBarEnabled || sidePanelEnabled)
}

/**
 * How a glass surface is rendered.
 *
 * The full liquid treatment costs a screen capture plus a RenderEffect chain per
 * surface. The cheaper styles exist both as a performance escape hatch and as a
 * look in their own right — and because with glass off entirely the chrome fell
 * back to an opaque fill, which reads as a black blob over content.
 */
enum class GlassStyle {
    /** Blur + saturation + lens refraction + specular rim. The default. */
    LIQUID,

    /** Blur and saturation only: no lens, no rim, no chromatic aberration.
     *  Still captures the backdrop, so it is frosted, just not refractive. */
    BLUR,

    /** No capture at all — a translucent tinted fill at the configured opacity.
     *  Cheapest by a wide margin: nothing is sampled, nothing is blurred. */
    TRANSPARENT,
}

/**
 * True when [Modifier.liquidGlass] should take its cheap translucent-tint path
 * (no backdrop capture, no RenderEffect) instead of the full liquid treatment:
 * either the user explicitly chose [GlassStyle.TRANSPARENT], or the platform
 * can't do the real blur at all ([renderEffectSupported] false, below Android
 * 12).
 */
fun shouldUseTranslucentGlassFallback(style: GlassStyle, renderEffectSupported: Boolean): Boolean =
    style == GlassStyle.TRANSPARENT || !renderEffectSupported

enum class GlassComponent {
    PLAYER,
    MINI_PLAYER,
    NAV_BAR,
    SIDE_PANEL,
}

/**
 * Maximum lens refraction in dp when the 0..1 preference sliders are at 1. The
 * defaults (0.5) land on the 24dp height/amount used by the library author's
 * Apple-matched LiquidBottomTabs recipe.
 */
internal const val LENS_MAX_DP = 48f

/**
 * How much of a pane's shorter side the lens may approach, per edge.
 *
 * Just under half, so the two edges' refraction meets nowhere: at exactly a
 * half they touch, and touching is the crease itself.
 */
private const val LENS_MAX_SHARE = 0.45f

/** Below this, in pixels, a surface is too small to be worth a lens. */
private const val LENS_MIN_PANE_PX = 24f

/**
 * The full screen player uses a much heavier blur than the glass pills, matching
 * Apple Music where the now playing background is a deep-blurred material while
 * only the small controls are clear liquid glass.
 */
internal const val PLAYER_BLUR_MULTIPLIER = 4f

/**
 * Lowest resolution fraction glass surfaces are rendered at (heavy blur hides it).
 * Keep the ramp in [glassResolutionScale] rather than a flat value.
 */
/** Coarse hardware capability tier used to tune glass quality vs frame pacing. */
enum class DeviceGlassTier {
    /** Low-RAM, pre-Android 12, or < 4 cores: falls back to translucent fill instead of live blur. */
    LOW,
    /** 4-6 GB mid-range devices: lighter frosted/scaled blur and aggressive scroll freeze. */
    MID,
    /** 8 GB+ capable/flagship devices: keeps the full smooth Liquid Glass look. */
    HIGH,
}

internal const val MIN_GLASS_RESOLUTION_SCALE = 0.28f
internal const val FULL_QUALITY_BLUR_DP = 6f

/**
 * Resolution fraction at which a glass surface records and processes its backdrop.
 * Blur masks the upscaling, so the more blur, the lower the resolution can go.
 */
fun glassResolutionScale(
    blurRadiusDp: Float,
    tier: DeviceGlassTier = DeviceGlassTier.HIGH,
    overrideScale: Float? = null,
): Float {
    overrideScale?.let { return it.coerceIn(0.20f, 1f) }
    val (maxScale, minScale, fullBlurDp) = when (tier) {
        DeviceGlassTier.HIGH -> Triple(0.62f, 0.33f, FULL_QUALITY_BLUR_DP)
        DeviceGlassTier.MID -> Triple(0.42f, MIN_GLASS_RESOLUTION_SCALE, 5f)
        DeviceGlassTier.LOW -> Triple(MIN_GLASS_RESOLUTION_SCALE, MIN_GLASS_RESOLUTION_SCALE, 1f)
    }
    val t = (blurRadiusDp / fullBlurDp).coerceIn(0f, 1f)
    return maxScale - t * (maxScale - minScale)
}

/**
 * The backdrop blur pipeline requires [android.graphics.RenderEffect] on a
 * [android.graphics.RenderNode], which is available from Android 12 (API 31).
 */
fun isGlassSupported(sdkInt: Int = Build.VERSION.SDK_INT): Boolean = sdkInt >= Build.VERSION_CODES.S

@Volatile
private var cachedLowRamDevice: Boolean? = null

@Volatile
private var cachedDeviceGlassTier: DeviceGlassTier? = null

fun detectDeviceGlassTier(context: Context): DeviceGlassTier {
    cachedDeviceGlassTier?.let { return it }
    val appContext = context.applicationContext
    val am = appContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
    val memInfo = ActivityManager.MemoryInfo()
    am?.getMemoryInfo(memInfo)
    val totalRamMb = memInfo.totalMem / (1024L * 1024L)
    val isLowRam = am?.isLowRamDevice ?: false
    val cores = Runtime.getRuntime().availableProcessors()
    val tier = when {
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S -> DeviceGlassTier.LOW
        isLowRam || cores < 4 || (totalRamMb in 1L until 3_200L) -> DeviceGlassTier.LOW
        totalRamMb in 1L until 6_500L -> DeviceGlassTier.MID
        else -> DeviceGlassTier.HIGH
    }
    cachedDeviceGlassTier = tier
    cachedLowRamDevice = tier == DeviceGlassTier.LOW
    return tier
}

@Composable
fun rememberDeviceGlassTier(): DeviceGlassTier {
    cachedDeviceGlassTier?.let { return it }
    val context = LocalContext.current
    return remember(context) { detectDeviceGlassTier(context) }
}

/**
 * Devices Android flags as low-RAM ([ActivityManager.isLowRamDevice]) can't push the
 * RenderEffect/RuntimeShader chain (blur + lens + vibrancy, several offscreen layers
 * per glass surface) without dropped frames, so glass is skipped there in favor of the
 * flat fallback color every glass call site already has for [isGlassSupported] == false.
 */
@Composable
fun isLowRamDevice(): Boolean {
    return rememberDeviceGlassTier() == DeviceGlassTier.LOW
}

/** Combines the API-level check with the low-RAM device check; use this to gate glass. */
@Composable
fun isGlassAllowed(): Boolean = isGlassSupported() && !isLowRamDevice()

/**
 * Maps the user-facing vibrancy preference (0..2, default 1) to a saturation multiplier.
 * A value of 1 matches the library's built-in vibrancy effect (saturation x1.5), 0 leaves
 * colors untouched and 2 doubles the saturation.
 */
fun glassSaturation(vibrancy: Float): Float = 1f + 0.5f * vibrancy.coerceIn(0f, 2f)

/**
 * A content colour guaranteed to read against the glass it sits on.
 */
fun glassContentColorFor(behind: Color, tint: Color, opacity: Float): Color {
    val effective = if (tint.isSpecified) {
        lerp(behind, tint, opacity.coerceIn(0f, 1f))
    } else {
        behind
    }
    return if (effective.luminance() > 0.5f) Color(0xFF1A1A1A) else Color.White
}

/**
 * How bright what is behind the glass has to be before the film darkens, and
 * where it has finished darkening. See the use of it in [liquidGlass].
 */
private const val BRIGHT_FROM = 0.42f
private const val BRIGHT_TO = 0.72f

/**
 * How bright the thing behind this app's glass is, 0 to 1.
 *
 * Provided once, near the top of the tree, from the palette of the artwork
 * playing. Anything drawn in glass can read it; nothing has to measure it.
 */
val LocalBackdropLuminance = androidx.compose.runtime.compositionLocalOf { 0f }

private val EdgeHighlightWidth = 0.8f.dp
private const val EdgeHighlightAlpha = 0.55f

private const val HighlightAngleMin = 25f
private const val HighlightAngleMax = 65f
private const val HighlightDriftMillis = 7000

/** Midpoint of the [HighlightAngleMin]..[HighlightAngleMax] sweep — see the use site. */
private const val HighlightAngleFrozen = (HighlightAngleMin + HighlightAngleMax) / 2f

private val NeverHeldWhileMoving: () -> Boolean = { false }
private val DefaultShadowBlock: () -> Shadow? = { Shadow.Default }
private val NoOpSurfaceDraw: DrawScope.() -> Unit = {}

val LocalGlassEffectConfig = staticCompositionLocalOf { GlassEffectConfig() }

/**
 * While this returns true, every glass surface in scope holds the last thing it
 * sampled instead of recording the screen again.
 *
 * Provided app-wide from the page's scroll state. A surface's capture is only
 * worth taking when what is behind it has settled: during a scroll it is a
 * full-screen recording plus a blur and a lens, per surface, per frame, for a
 * refraction nobody can read while the page is flying past underneath.
 */
val LocalGlassFrozen = staticCompositionLocalOf<() -> Boolean> { { false } }

/** The backdrop content (app UI) that glass surfaces sample from. */
val LocalAppBackdrop = staticCompositionLocalOf<Backdrop> { error("No AppBackdrop provided") }

/**
 * When set, glass surfaces in scope pool one recorded+effect-processed layer
 * per bucket this returns instead of a single reused layer — see
 * `drawBackdrop`'s `loopBucket` parameter.
 */
val LocalBackdropLoopBucket = staticCompositionLocalOf<(() -> Int)?> { null }

/**
 * Whether the Apple Music-styled UI (iOS 26/27 liquid glass look, SF-style tab icons,
 * denser glass) is active.
 */
val LocalAppleMusicUi = staticCompositionLocalOf { false }

/**
 * Renders this composable as a liquid glass surface sampling [LocalAppBackdrop].
 *
 * Applies the configured vibrancy, blur and lens refraction effects, then draws the
 * surface tint (theme-adaptive unless the user picked a color). Effects whose
 * parameters make them a no-op are skipped entirely to keep the RenderEffect chain
 * as short as possible, and the backdrop is processed at [glassResolutionScale] of
 * the surface resolution. Returns the receiver unchanged on devices without
 * RenderEffect support.
 */
@Composable
fun Modifier.liquidGlass(
    config: GlassEffectConfig,
    shape: CornerBasedShape = RoundedCornerShape(0.dp),
    applyEdgeEffects: Boolean = true,
    blurRadiusDp: Float = config.blurRadius,
    highlightAlpha: Float = EdgeHighlightAlpha,
    backdropScale: Float = glassResolutionScale(
        blurRadiusDp = blurRadiusDp,
        tier = rememberDeviceGlassTier(),
        overrideScale = config.backdropScaleOverride,
    ),
    frozen: () -> Boolean = LocalGlassFrozen.current,
    heldWhileMoving: () -> Boolean = NeverHeldWhileMoving,
    loopBucket: (() -> Int)? = LocalBackdropLoopBucket.current,
    ownBackdrop: Backdrop? = null,
    layerBlock: (GraphicsLayerScope.() -> Unit)? = null,
    onDrawTint: (DrawScope.() -> Unit)? = null,
): Modifier {
    if (!config.globalEnabled) return this
    val renderEffectUsable = isGlassAllowed()
    val deviceTier = rememberDeviceGlassTier()
    val backdrop = ownBackdrop ?: LocalAppBackdrop.current
    val density = LocalDensity.current
    val resolutionScale = backdropScale.coerceIn(0.05f, 1f)
    // A surface that names its own condition (the tab bar, mid-fold) still
    // obeys the app-wide one: either reason to hold the last capture is enough.
    val appFrozen = LocalGlassFrozen.current
    val heldStill: () -> Boolean = remember(frozen, appFrozen) {
        if (frozen === appFrozen) frozen else ({ frozen() || appFrozen() })
    }
    // Pixel-sized effect parameters operate on the backdrop layer at its recorded
    // resolution, so they are pre-multiplied by the resolution scale to keep the
    // same visual size.
    val blurPx = with(density) { blurRadiusDp.dp.toPx() } * resolutionScale
    val saturation = glassSaturation(config.vibrancy)
    val lensHeightPx = with(density) { (config.lensHeight * LENS_MAX_DP).dp.toPx() } * resolutionScale
    val lensAmountPx = with(density) { (config.lensAmount * LENS_MAX_DP).dp.toPx() } * resolutionScale

    val backdropLuminance = LocalBackdropLuminance.current
    val themeBackground = MaterialTheme.colorScheme.background
    val isLight = remember(themeBackground) { themeBackground.luminance() > 0.5f }
    val plainBlur = config.style == GlassStyle.BLUR
    val surfaceTintColor = remember(
        config.surfaceTintColor,
        config.tintHue,
        config.tintStrength,
        config.richFrostColors,
        plainBlur,
        isLight,
        backdropLuminance,
    ) {
        val base = when {
            config.surfaceTintColor.isSpecified -> config.surfaceTintColor
            isLight -> Color(0xFFFAFAFA)
            (plainBlur || config.style == GlassStyle.TRANSPARENT) && config.richFrostColors -> {
                val bright = ((backdropLuminance - BRIGHT_FROM) / (BRIGHT_TO - BRIGHT_FROM))
                    .coerceIn(0f, 1f)
                lerp(Color(0xFF14141A), Color(0xFF1E1E26), bright)
            }
            else -> {
                val bright = ((backdropLuminance - BRIGHT_FROM) / (BRIGHT_TO - BRIGHT_FROM))
                    .coerceIn(0f, 1f)
                lerp(Color(0xFF4A4A4E), Color(0xFF23232A), bright)
            }
        }
        tinted(base, config.tintHue, config.tintStrength)
    }

    val rimColor = remember(config.highlightColor, config.tintHue, config.tintStrength) {
        val baseRim = if (config.highlightColor.isSpecified) config.highlightColor else Color.White
        tintedRim(baseRim, config.tintHue, config.tintStrength)
    }
    val rimAlpha = (highlightAlpha * (config.highlightOpacity / EdgeHighlightAlpha)).coerceIn(0f, 1f)

    if (shouldUseTranslucentGlassFallback(config.style, renderEffectUsable)) {
        val fillAlpha = config.surfaceOpacity.coerceIn(0f, 1f)
        val topSheen = if (isLight) {
            surfaceTintColor.copy(alpha = fillAlpha)
        } else {
            lerp(surfaceTintColor, Color(0xFF282834), 0.30f).copy(alpha = fillAlpha)
        }
        val bottomFill = surfaceTintColor.copy(alpha = fillAlpha)
        val satinBorderAlpha = (rimAlpha * 0.45f).coerceIn(0.10f, 0.30f)
        return this
            .clip(shape)
            .background(Brush.verticalGradient(listOf(topSheen, bottomFill)))
            .then(
                if (onDrawTint != null) {
                    Modifier.drawBehind { onDrawTint.invoke(this) }
                } else {
                    Modifier
                },
            )
            .border(0.6f.dp, rimColor.copy(alpha = satinBorderAlpha), shape)
    }

    val animatedHighlightAngle = HighlightAngleFrozen
    val shapeBlock: () -> Shape = remember(shape) { { shape } }

    val effectsBlock: BackdropEffectScope.() -> Unit = remember(
        saturation,
        blurPx,
        applyEdgeEffects,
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
            if (blurPx > 0f) {
                blur(blurPx)
            }
            if (!plainBlur &&
                applyEdgeEffects &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                (lensHeightPx > 0f || lensAmountPx > 0f) &&
                minOf(size.width, size.height) > LENS_MIN_PANE_PX
            ) {
                val reach = minOf(size.width, size.height) * LENS_MAX_SHARE
                lens(
                    refractionHeight = lensHeightPx.coerceAtMost(reach),
                    refractionAmount = lensAmountPx.coerceAtMost(reach),
                    depthEffect = config.depthEffect,
                    chromaticAberration = config.chromaticAberration,
                )
            }
        }
    }

    val highlightBlock: (() -> Highlight?)? = remember(
        applyEdgeEffects,
        plainBlur,
        rimColor,
        rimAlpha,
        animatedHighlightAngle,
    ) {
        if (applyEdgeEffects && !plainBlur) {
            {
                Highlight(
                    width = EdgeHighlightWidth,
                    style = HighlightStyle.Default(
                        color = rimColor.copy(alpha = rimAlpha),
                        angle = animatedHighlightAngle,
                    ),
                )
            }
        } else {
            null
        }
    }

    val shadowBlock: (() -> Shadow?)? = if (applyEdgeEffects && !plainBlur && deviceTier == DeviceGlassTier.HIGH) {
        DefaultShadowBlock
    } else {
        null
    }

    val surfaceOpacity = config.surfaceOpacity
    val surfaceBlock: DrawScope.() -> Unit = remember(surfaceTintColor, surfaceOpacity, onDrawTint) {
        if (surfaceOpacity <= 0f && onDrawTint == null) {
            NoOpSurfaceDraw
        } else {
            val fillColor = surfaceTintColor.copy(alpha = surfaceOpacity)
            val block: DrawScope.() -> Unit = {
                if (surfaceOpacity > 0f) {
                    drawRect(color = fillColor, size = size)
                }
                onDrawTint?.invoke(this)
            }
            block
        }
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
        layerBlock = layerBlock,
        backdropScale = resolutionScale,
        frozen = heldStill,
        heldWhileMoving = heldWhileMoving,
        loopBucket = loopBucket,
    ).then(
        if (plainBlur && frostedRimAlpha > 0f) {
            Modifier.border(0.6f.dp, rimColor.copy(alpha = frostedRimAlpha), shape)
        } else {
            Modifier
        },
    )
}

/** A hue nobody asked for; see [GlassEffectConfig.tintHue]. */
const val NO_TINT = -1f

/**
 * [base] carried towards the listener's hue, keeping its own lightness.
 */
private fun tinted(base: Color, tintHue: Float, tintStrength: Float): Color {
    if (tintHue < 0f) return base
    val strength = tintStrength.coerceIn(0f, 1f)
    if (strength <= 0f) return base
    val hsv = FloatArray(3)
    android.graphics.Color.colorToHSV(base.toArgb(), hsv)
    val saturation = (hsv[1] + (TINT_SATURATION - hsv[1]) * strength).coerceIn(0f, 1f)
    return Color(android.graphics.Color.HSVToColor(floatArrayOf(tintHue, saturation, hsv[2])))
        .copy(alpha = base.alpha)
}

/** The rim, which goes the whole way: it is the part that reads as lit. */
private fun tintedRim(base: Color, tintHue: Float, tintStrength: Float): Color {
    if (tintHue < 0f) return base
    val strength = tintStrength.coerceIn(0f, 1f)
    if (strength <= 0f) return base
    val hue = Color(
        android.graphics.Color.HSVToColor(floatArrayOf(tintHue, TINT_RIM_SATURATION, 1f)),
    )
    return lerp(base, hue, strength).copy(alpha = base.alpha)
}

/** How coloured the film and the rim go at full strength. */
private const val TINT_SATURATION = 0.55f
private const val TINT_RIM_SATURATION = 0.85f
