package com.abhishek.ame.music.ui.replay

import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Path as AndroidPath
import android.graphics.RuntimeShader
import android.os.Build
import android.provider.Settings
import android.view.HapticFeedbackConstants
import androidx.annotation.RequiresApi
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/** Axis of a parent scrollable container that should retain fast flick gestures. */
enum class ScratchScrollAxis {
    NONE,
    HORIZONTAL,
    VERTICAL,
}

/**
 * Imperative controller for [ScratchCard].
 */
@Stable
class ScratchCardState internal constructor(initiallyRevealed: Boolean = false) {
    var isRevealed by mutableStateOf(initiallyRevealed)
        internal set

    var scratchedFraction by mutableFloatStateOf(if (initiallyRevealed) 1f else 0f)
        internal set

    internal var resetNonce by mutableIntStateOf(0)
    internal var revealNonce by mutableIntStateOf(0)

    /** Restores the metallic foil to an unscratched state. */
    fun reset() {
        resetNonce++
    }

    /** Programmatically dissolves (or fades in reduced motion) the remaining foil. */
    fun reveal() {
        if (!isRevealed) {
            revealNonce++
        }
    }
}

@Composable
fun rememberScratchCardState(
    key: Any? = Unit,
    initiallyRevealed: Boolean = false,
): ScratchCardState = remember(key) {
    ScratchCardState(initiallyRevealed = initiallyRevealed)
}

/**
 * Reads the system animator duration scale so reduced motion disables 3D tilt and particles
 * and fades the foil instead of dissolving it.
 */
@Composable
fun rememberReducedMotion(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        try {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            ) == 0f
        } catch (_: Throwable) {
            false
        }
    }
}

/**
 * Lottery-style metallic scratch card with 3D finger tilt, ragged coin/nail scratching,
 * falling metallic foil grains, coarse coverage tracking, haptic ticks, and radial dissolve.
 *
 * - Uses an AGSL RuntimeShader on API 33+ for single-pass brushed metal, holographic sheen,
 *   dynamic bevel, specular band, and noisy dissolve.
 * - Falls back cleanly on API 26–32 using cached procedural brushed grain + layered Compose Brushes.
 * - Supports [enabled] = false to keep the foil locked until unlock criteria are met.
 */
@Composable
fun ScratchCard(
    modifier: Modifier = Modifier,
    state: ScratchCardState = rememberScratchCardState(),
    enabled: Boolean = true,
    foilColor: Color = Color(0xFFC4C9D2),
    label: String? = "Scratch to reveal",
    brushSize: Dp = 36.dp,
    threshold: Float = 0.55f,
    shape: Shape = RoundedCornerShape(16.dp),
    cornerRadius: Dp = 16.dp,
    maxTiltDegrees: Float = 6f,
    scrollSafeAxis: ScratchScrollAxis = ScratchScrollAxis.VERTICAL,
    reducedMotion: Boolean = rememberReducedMotion(),
    onScratchActiveChange: (Boolean) -> Unit = {},
    onReveal: () -> Unit = {},
    foilOverlay: (@Composable BoxScope.() -> Unit)? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val density = LocalDensity.current
    val view = LocalView.current
    val touchSlop = LocalViewConfiguration.current.touchSlop
    val scope = rememberCoroutineScope()
    val currentOnReveal by rememberUpdatedState(onReveal)
    val currentOnScratchActiveChange by rememberUpdatedState(onScratchActiveChange)
    val clampedThreshold = threshold.coerceIn(0.1f, 0.95f)

    // Key animation/mask controllers on `state` so switching periods never leaks prior foil state.
    val tiltX = remember(state) { Animatable(0f) }
    val tiltY = remember(state) { Animatable(0f) }
    val dissolveProgress = remember(state) { Animatable(if (state.isRevealed) 1f else 0f) }
    val foilAlpha = remember(state) { Animatable(if (state.isRevealed) 0f else 1f) }
    var dissolveOrigin by remember(state) { mutableStateOf(Offset(0.5f, 0.5f)) }

    var cardSize by remember { mutableStateOf(IntSize.Zero) }
    val maskState = remember(state) { ScratchMaskController(gridCols = 24, gridRows = 16) }
    var maskVersion by remember(state) { mutableIntStateOf(0) }

    val grains = remember(state) { mutableListOf<FoilGrain>() }
    var hasActiveGrains by remember(state) { mutableStateOf(false) }
    var grainFrameTick by remember(state) { mutableIntStateOf(0) }

    var lastHapticMs by remember { mutableStateOf(0L) }
    var distSinceHapticPx by remember { mutableFloatStateOf(0f) }

    val agslShader = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            createFoilRuntimeShader()
        } else {
            null
        }
    }
    val fallbackGrainBitmap = remember {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            generateBrushedGrainBitmap(width = 256, height = 128)
        } else {
            null
        }
    }

    val textMeasurer = rememberTextMeasurer()
    val brushRadiusPx = with(density) { (brushSize / 2f).toPx() }
    val gravityPxPerSec2 = with(density) { 1050.dp.toPx() }
    val cornerRadiusPx = with(density) { cornerRadius.toPx() }

    fun triggerReveal(origin: Offset) {
        if (state.isRevealed || !enabled) return
        state.isRevealed = true
        dissolveOrigin = origin
        currentOnScratchActiveChange(false)

        val successConstant = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            HapticFeedbackConstants.CONFIRM
        } else {
            HapticFeedbackConstants.LONG_PRESS
        }
        view.performHapticFeedback(successConstant)

        scope.launch {
            if (reducedMotion) {
                foilAlpha.animateTo(
                    targetValue = 0f,
                    animationSpec = tween(durationMillis = 280, easing = FastOutSlowInEasing),
                )
            } else {
                dissolveProgress.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(durationMillis = 620, easing = FastOutSlowInEasing),
                )
                foilAlpha.snapTo(0f)
            }
            currentOnReveal()
        }

        if (!reducedMotion) {
            scope.launch {
                tiltX.animateTo(0f, spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessMediumLow))
            }
            scope.launch {
                tiltY.animateTo(0f, spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessMediumLow))
            }
        }
    }

    LaunchedEffect(state, state.resetNonce) {
        if (state.resetNonce == 0) return@LaunchedEffect
        maskState.reset()
        maskVersion++
        grains.clear()
        hasActiveGrains = false
        dissolveProgress.snapTo(0f)
        foilAlpha.snapTo(1f)
        tiltX.snapTo(0f)
        tiltY.snapTo(0f)
        dissolveOrigin = Offset(0.5f, 0.5f)
        state.scratchedFraction = 0f
        state.isRevealed = false
    }

    LaunchedEffect(state, state.revealNonce) {
        if (state.revealNonce == 0) return@LaunchedEffect
        triggerReveal(dissolveOrigin)
    }

    LaunchedEffect(state, hasActiveGrains) {
        if (!hasActiveGrains) return@LaunchedEffect
        var prevNanos = 0L
        while (grains.isNotEmpty()) {
            withFrameNanos { frameNanos ->
                val dt = if (prevNanos == 0L) {
                    0.016f
                } else {
                    ((frameNanos - prevNanos) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
                }
                prevNanos = frameNanos

                val drag = 1f - (1.8f * dt).coerceAtMost(0.25f)
                var i = grains.lastIndex
                while (i >= 0) {
                    val g = grains[i]
                    g.age += dt
                    if (g.age >= g.lifetime) {
                        grains.removeAt(i)
                    } else {
                        g.vx *= drag
                        g.vy = g.vy * drag + gravityPxPerSec2 * dt
                        g.x += g.vx * dt
                        g.y += g.vy * dt
                        g.rotationDeg += g.angularVelDeg * dt
                    }
                    i--
                }
                grainFrameTick++
            }
        }
        hasActiveGrains = false
    }

    fun updateTiltForPosition(pos: Offset) {
        if (reducedMotion || cardSize.width <= 0 || cardSize.height <= 0) return
        val nx = ((pos.x / cardSize.width) * 2f - 1f).coerceIn(-1f, 1f)
        val ny = ((pos.y / cardSize.height) * 2f - 1f).coerceIn(-1f, 1f)
        val targetX = -ny * maxTiltDegrees
        val targetY = nx * maxTiltDegrees
        scope.launch {
            tiltX.animateTo(targetX, spring(Spring.DampingRatioNoBouncy, Spring.StiffnessMedium))
        }
        scope.launch {
            tiltY.animateTo(targetY, spring(Spring.DampingRatioNoBouncy, Spring.StiffnessMedium))
        }
    }

    fun releaseTilt() {
        if (reducedMotion) return
        scope.launch {
            tiltX.animateTo(0f, spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessLow))
        }
        scope.launch {
            tiltY.animateTo(0f, spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessLow))
        }
    }

    fun processScratchSegment(from: Offset, to: Offset, dtSec: Float, isStart: Boolean) {
        if (!enabled || state.isRevealed || cardSize.width <= 0 || cardSize.height <= 0) return

        updateTiltForPosition(to)

        val dx = to.x - from.x
        val dy = to.y - from.y
        val dist = hypot(dx, dy)
        val speedPxPerSec = if (dtSec > 0f) dist / dtSec else 0f

        val speedFactor = (1.12f - (speedPxPerSec / 3800f).coerceIn(0f, 0.34f))
        val effectiveRadius = (brushRadiusPx * speedFactor).coerceAtLeast(8f)

        val newlyScratched = maskState.stampRaggedStroke(
            from = from,
            to = to,
            radiusPx = effectiveRadius,
            cardWidth = cardSize.width,
            cardHeight = cardSize.height,
            isStart = isStart,
        )
        maskVersion++

        dissolveOrigin = Offset(
            x = (to.x / cardSize.width).coerceIn(0f, 1f),
            y = (to.y / cardSize.height).coerceIn(0f, 1f),
        )

        if (newlyScratched > 0) {
            val nowMs = System.currentTimeMillis()
            distSinceHapticPx += dist
            if (isStart || (nowMs - lastHapticMs >= 48L && distSinceHapticPx >= brushRadiusPx * 0.45f)) {
                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                lastHapticMs = nowMs
                distSinceHapticPx = 0f
            }

            if (!reducedMotion) {
                val count = (newlyScratched.coerceAtMost(4) + if (dist > brushRadiusPx * 0.4f) 2 else 1)
                val vxBase = if (dtSec > 0f) (dx / dtSec).coerceIn(-650f, 650f) * 0.35f else 0f
                val vyBase = if (dtSec > 0f) (dy / dtSec).coerceIn(-650f, 650f) * 0.25f else 0f
                val densityPx = density.density

                repeat(count) {
                    if (grains.size < 90) {
                        val angle = Random.nextFloat() * (2f * PI.toFloat())
                        val burst = (40f + Random.nextFloat() * 140f) * densityPx
                        grains.add(
                            FoilGrain(
                                x = to.x + (Random.nextFloat() - 0.5f) * effectiveRadius * 1.1f,
                                y = to.y + (Random.nextFloat() - 0.5f) * effectiveRadius * 1.1f,
                                vx = vxBase + cos(angle) * burst,
                                vy = vyBase + sin(angle) * burst * 0.6f - (60f + Random.nextFloat() * 90f) * densityPx,
                                sizePx = (2.2f + Random.nextFloat() * 4.2f) * densityPx,
                                aspect = 0.45f + Random.nextFloat() * 0.55f,
                                rotationDeg = Random.nextFloat() * 360f,
                                angularVelDeg = (Random.nextFloat() - 0.5f) * 620f,
                                age = 0f,
                                lifetime = 0.36f + Random.nextFloat() * 0.34f,
                                shade = 0.78f + Random.nextFloat() * 0.42f,
                            ),
                        )
                    }
                }
                if (grains.isNotEmpty() && !hasActiveGrains) {
                    hasActiveGrains = true
                }
            }
        }

        state.scratchedFraction = maskState.scratchedFraction
        if (state.scratchedFraction >= clampedThreshold) {
            triggerReveal(dissolveOrigin)
        }
    }

    val a11yDescription = when {
        state.isRevealed -> "Scratch card revealed"
        !enabled -> "Scratch card locked"
        else -> label ?: "Scratch card. Rub to reveal hidden content."
    }

    Box(
        modifier = modifier
            .graphicsLayer {
                if (!reducedMotion) {
                    rotationX = tiltX.value
                    rotationY = tiltY.value
                    cameraDistance = 16f * density.density
                }
            }
            .semantics {
                contentDescription = a11yDescription
                if (enabled && !state.isRevealed) {
                    customActions = listOf(
                        CustomAccessibilityAction("Reveal scratch card") {
                            state.reveal()
                            true
                        },
                    )
                }
            },
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(shape)
                .onSizeChanged { newSize ->
                    if (newSize.width > 0 && newSize.height > 0 && newSize != cardSize) {
                        cardSize = newSize
                        maskState.ensureMask(newSize.width, newSize.height)
                        maskVersion++
                    }
                }
                .pointerInput(state, enabled, scrollSafeAxis, reducedMotion, clampedThreshold, brushRadiusPx) {
                    if (!enabled || state.isRevealed) return@pointerInput
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        if (state.isRevealed) return@awaitEachGesture

                        val downTime = down.uptimeMillis
                        val downPos = down.position
                        var scratchEngaged = scrollSafeAxis == ScratchScrollAxis.NONE
                        var lastPos = downPos
                        var lastTime = downTime

                        try {
                            if (scratchEngaged) {
                                currentOnScratchActiveChange(true)
                                down.consume()
                                processScratchSegment(downPos, downPos, 0.016f, isStart = true)
                            }

                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break

                                if (!change.pressed) {
                                    if (scratchEngaged) {
                                        change.consume()
                                    }
                                    break
                                }

                                if (!scratchEngaged) {
                                    if (change.isConsumed) {
                                        break
                                    }
                                    val delta = change.position - downPos
                                    val dist = delta.getDistance()
                                    val elapsed = change.uptimeMillis - downTime

                                    if (dist > touchSlop) {
                                        val yieldToParent = when (scrollSafeAxis) {
                                            ScratchScrollAxis.NONE -> false
                                            ScratchScrollAxis.HORIZONTAL ->
                                                elapsed < 160L && abs(delta.x) > (abs(delta.y) + 0.001f) * 1.35f
                                            ScratchScrollAxis.VERTICAL ->
                                                elapsed < 150L && abs(delta.y) > (abs(delta.x) + 0.001f) * 1.35f
                                        }
                                        if (yieldToParent) {
                                            break
                                        } else {
                                            scratchEngaged = true
                                            currentOnScratchActiveChange(true)
                                            change.consume()
                                            processScratchSegment(
                                                from = downPos,
                                                to = change.position,
                                                dtSec = elapsed.coerceAtLeast(16L) / 1000f,
                                                isStart = true,
                                            )
                                            lastPos = change.position
                                            lastTime = change.uptimeMillis
                                        }
                                    } else if (elapsed >= 150L) {
                                        scratchEngaged = true
                                        currentOnScratchActiveChange(true)
                                        change.consume()
                                        processScratchSegment(downPos, change.position, 0.016f, isStart = true)
                                        lastPos = change.position
                                        lastTime = change.uptimeMillis
                                    }
                                } else {
                                    val pos = change.position
                                    val dtSec = (change.uptimeMillis - lastTime).coerceAtLeast(1L) / 1000f
                                    change.consume()
                                    processScratchSegment(lastPos, pos, dtSec, isStart = false)
                                    lastPos = pos
                                    lastTime = change.uptimeMillis
                                }
                            }
                        } finally {
                            currentOnScratchActiveChange(false)
                            releaseTilt()
                        }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            content()

            val currentAlpha = foilAlpha.value
            val currentDissolve = dissolveProgress.value
            if (!state.isRevealed || (currentAlpha > 0.005f && currentDissolve < 0.999f)) {
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .graphicsLayer { alpha = currentAlpha },
                ) {
                    Canvas(
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                compositingStrategy = CompositingStrategy.Offscreen
                            },
                    ) {
                        @Suppress("UNUSED_VARIABLE")
                        val version = maskVersion

                        val normTiltX = (tiltY.value / maxTiltDegrees.coerceAtLeast(1f)).coerceIn(-1f, 1f)
                        val normTiltY = (-tiltX.value / maxTiltDegrees.coerceAtLeast(1f)).coerceIn(-1f, 1f)

                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && agslShader != null) {
                            drawAgslFoil(
                                shader = agslShader,
                                foilColor = foilColor,
                                tiltNormX = normTiltX,
                                tiltNormY = normTiltY,
                                dissolveProgress = currentDissolve,
                                dissolveOrigin = dissolveOrigin,
                            )
                        } else {
                            drawFallbackFoil(
                                foilColor = foilColor,
                                grainBitmap = fallbackGrainBitmap,
                                tiltNormX = normTiltX,
                                tiltNormY = normTiltY,
                                cornerRadiusPx = cornerRadiusPx,
                            )
                        }

                        if (!label.isNullOrBlank()) {
                            val isDarkFoil = foilColor.luminance() < 0.22f
                            val inkColor = if (isDarkFoil) {
                                Color.White.copy(alpha = 0.90f)
                            } else {
                                Color(0xFF12151B).copy(alpha = 0.88f)
                            }
                            val embossHighlight = if (isDarkFoil) {
                                Color.Black.copy(alpha = 0.35f)
                            } else {
                                Color.White.copy(alpha = 0.58f)
                            }
                            val style = TextStyle(
                                color = inkColor,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 0.6.sp,
                            )
                            val measured = textMeasurer.measure(text = label, style = style)
                            val topLeft = Offset(
                                x = (size.width - measured.size.width) * 0.5f,
                                y = (size.height - measured.size.height) * 0.5f,
                            )
                            drawText(
                                textLayoutResult = measured,
                                color = embossHighlight,
                                topLeft = topLeft + Offset(0f, 1.dp.toPx()),
                            )
                            drawText(
                                textLayoutResult = measured,
                                topLeft = topLeft,
                            )
                        }

                        maskState.imageBitmap?.let { maskBmp ->
                            drawImage(
                                image = maskBmp,
                                dstSize = IntSize(
                                    width = size.width.roundToInt().coerceAtLeast(1),
                                    height = size.height.roundToInt().coerceAtLeast(1),
                                ),
                                blendMode = BlendMode.DstOut,
                            )
                        }

                        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU && currentDissolve > 0.001f) {
                            drawFallbackDissolveCutout(
                                originNormalized = dissolveOrigin,
                                progress = currentDissolve,
                            )
                        }
                    }

                    if (foilOverlay != null && currentDissolve < 0.25f) {
                        foilOverlay()
                    }
                }
            }
        }

        if (hasActiveGrains || grains.isNotEmpty()) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                @Suppress("UNUSED_VARIABLE")
                val tick = grainFrameTick

                for (i in 0 until grains.size) {
                    val g = grains[i]
                    val lifeFrac = (g.age / g.lifetime).coerceIn(0f, 1f)
                    val fade = (1f - lifeFrac * lifeFrac).coerceIn(0f, 1f)
                    val glint = 0.72f + 0.28f * abs(sin(g.rotationDeg * 0.05f))
                    val c = Color(
                        red = (foilColor.red * g.shade * glint).coerceIn(0f, 1f),
                        green = (foilColor.green * g.shade * glint).coerceIn(0f, 1f),
                        blue = (foilColor.blue * g.shade * glint).coerceIn(0f, 1f),
                        alpha = fade,
                    )
                    val w = g.sizePx
                    val h = g.sizePx * g.aspect
                    rotate(degrees = g.rotationDeg, pivot = Offset(g.x, g.y)) {
                        drawRoundRect(
                            color = c,
                            topLeft = Offset(g.x - w * 0.5f, g.y - h * 0.5f),
                            size = Size(w, h),
                            cornerRadius = CornerRadius(h * 0.3f, h * 0.3f),
                        )
                    }
                }
            }
        }
    }
}

// -----------------------------------------------------------------------------
// AGSL Metallic Foil Shader (API 33+)
// -----------------------------------------------------------------------------

private const val FOIL_AGSL_SHADER = """
    uniform float2 resolution;
    uniform float2 tilt;
    uniform float4 baseColor;
    uniform float dissolveProgress;
    uniform float2 dissolveOrigin;

    float hash21(float2 p) {
        p = fract(p * float2(123.34, 456.21));
        p += dot(p, p + 45.32);
        return fract(p.x * p.y);
    }

    float valueNoise(float2 p) {
        float2 i = floor(p);
        float2 f = fract(p);
        float2 u = f * f * (3.0 - 2.0 * f);
        float a = hash21(i);
        float b = hash21(i + float2(1.0, 0.0));
        float c = hash21(i + float2(0.0, 1.0));
        float d = hash21(i + float2(1.0, 1.0));
        return mix(mix(a, b, u.x), mix(c, d, u.x), u.y);
    }

    float fbm(float2 p) {
        float v = 0.0;
        float amp = 0.5;
        for (int i = 0; i < 3; i++) {
            v += amp * valueNoise(p);
            p *= 2.07;
            amp *= 0.5;
        }
        return v;
    }

    half4 main(float2 fragCoord) {
        float2 safeRes = max(resolution, float2(1.0, 1.0));
        float2 uv = fragCoord / safeRes;

        float alphaMask = 1.0;
        float rimGlow = 0.0;
        if (dissolveProgress > 0.001) {
            float aspect = safeRes.x / safeRes.y;
            float2 delta = (uv - dissolveOrigin) * float2(aspect, 1.0);
            float dist = length(delta);
            float maxDist = length(float2(aspect, 1.0)) + 0.15;
            float noiseField = fbm(uv * 11.0) * 0.30 + hash21(floor(fragCoord * 0.5)) * 0.06;
            float front = dissolveProgress * (maxDist + 0.38);
            float edge = dist + noiseField;
            alphaMask = smoothstep(front - 0.10, front + 0.02, edge);
            if (alphaMask < 0.01) {
                return half4(0.0);
            }
            rimGlow = smoothstep(front + 0.08, front, edge) * alphaMask * 0.28;
        }

        float diag = clamp(uv.x * 0.65 + uv.y * 0.35 + tilt.x * 0.12 + tilt.y * 0.08, 0.0, 1.0);
        float3 col = mix(baseColor.rgb * 0.84, baseColor.rgb * 1.12, diag);

        float brushed = valueNoise(float2(uv.x * 5.0 + uv.y * 1.5, uv.y * 175.0));
        float fineGrain = hash21(floor(fragCoord * 0.85));
        col *= (0.93 + 0.11 * brushed + 0.04 * (fineGrain - 0.5));

        float holoPhase = uv.x * 1.85 + uv.y * 1.15 + tilt.x * 1.35 - tilt.y * 0.95;
        float3 rainbow = 0.5 + 0.5 * cos(6.28318 * (holoPhase + float3(0.0, 0.33, 0.67)));
        col = mix(col, col * 0.72 + rainbow * 0.45, 0.13);

        float bandCoord = (uv.x * 0.78 + uv.y * 0.42) - (tilt.x * 0.42 + tilt.y * 0.24) - 0.56;
        float primarySpec = exp(-bandCoord * bandCoord * 26.0) * 0.36;
        float secondarySpec = exp(-(bandCoord + 0.24) * (bandCoord + 0.24) * 95.0) * 0.15;
        float3 specTint = mix(float3(1.0), baseColor.rgb * 1.25, 0.22);
        col += specTint * (primarySpec + secondarySpec);

        float bevelPx = 4.5;
        float leftEdge = 1.0 - smoothstep(0.0, bevelPx, fragCoord.x);
        float rightEdge = 1.0 - smoothstep(0.0, bevelPx, safeRes.x - fragCoord.x);
        float topEdge = 1.0 - smoothstep(0.0, bevelPx, fragCoord.y);
        float bottomEdge = 1.0 - smoothstep(0.0, bevelPx, safeRes.y - fragCoord.y);

        float2 lightDir = normalize(float2(-0.65 - tilt.x * 0.75, -0.75 - tilt.y * 0.75));
        float bevelLight =
            topEdge * (-lightDir.y) +
            bottomEdge * (lightDir.y) +
            leftEdge * (-lightDir.x) +
            rightEdge * (lightDir.x);
        col += float3(0.26) * max(bevelLight, 0.0);
        col -= float3(0.18) * max(-bevelLight, 0.0);

        col += float3(rimGlow);
        col = clamp(col, 0.0, 1.0);

        return half4(half3(col * alphaMask), half(alphaMask));
    }
"""

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private fun createFoilRuntimeShader(): RuntimeShader = RuntimeShader(FOIL_AGSL_SHADER)

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private fun DrawScope.drawAgslFoil(
    shader: RuntimeShader,
    foilColor: Color,
    tiltNormX: Float,
    tiltNormY: Float,
    dissolveProgress: Float,
    dissolveOrigin: Offset,
) {
    shader.setFloatUniform("resolution", size.width.coerceAtLeast(1f), size.height.coerceAtLeast(1f))
    shader.setFloatUniform("tilt", tiltNormX, tiltNormY)
    shader.setFloatUniform("baseColor", foilColor.red, foilColor.green, foilColor.blue, 1f)
    shader.setFloatUniform("dissolveProgress", dissolveProgress)
    shader.setFloatUniform("dissolveOrigin", dissolveOrigin.x, dissolveOrigin.y)
    drawRect(brush = ShaderBrush(shader), size = size)
}

// -----------------------------------------------------------------------------
// API 26-32 Fallback Foil Renderer
// -----------------------------------------------------------------------------

private fun DrawScope.drawFallbackFoil(
    foilColor: Color,
    grainBitmap: ImageBitmap?,
    tiltNormX: Float,
    tiltNormY: Float,
    cornerRadiusPx: Float,
) {
    val shiftX = tiltNormX * size.width * 0.22f
    val shiftY = tiltNormY * size.height * 0.18f

    val darkTone = foilColor.scaleRgb(0.82f)
    val midTone = foilColor
    val lightTone = foilColor.scaleRgb(1.14f)
    drawRect(
        brush = Brush.linearGradient(
            colors = listOf(darkTone, lightTone, midTone, darkTone),
            start = Offset(-shiftX, -shiftY),
            end = Offset(size.width - shiftX, size.height - shiftY),
        ),
        size = size,
    )

    if (grainBitmap != null) {
        drawImage(
            image = grainBitmap,
            dstSize = IntSize(
                width = size.width.roundToInt().coerceAtLeast(1),
                height = size.height.roundToInt().coerceAtLeast(1),
            ),
            alpha = 0.16f,
        )
    }

    val holoOffset = tiltNormX * size.width * 0.35f - tiltNormY * size.height * 0.25f
    drawRect(
        brush = Brush.linearGradient(
            colors = listOf(
                Color(0x00A7F3D0),
                Color(0x227DD3FC),
                Color(0x24E879F9),
                Color(0x20FDE68A),
                Color(0x00A7F3D0),
            ),
            start = Offset(-size.width * 0.25f + holoOffset, 0f),
            end = Offset(size.width * 1.25f + holoOffset, size.height),
        ),
        size = size,
    )

    val specCenter = size.width * (0.5f + tiltNormX * 0.42f + tiltNormY * 0.20f)
    val bandHalf = size.width * 0.28f
    drawRect(
        brush = Brush.linearGradient(
            colors = listOf(
                Color.Transparent,
                Color.White.copy(alpha = 0.12f),
                Color.White.copy(alpha = 0.38f),
                Color.White.copy(alpha = 0.10f),
                Color.Transparent,
            ),
            start = Offset(specCenter - bandHalf, 0f),
            end = Offset(specCenter + bandHalf, size.height * 0.85f),
        ),
        size = size,
    )

    val bevelHighlightAlpha = (0.38f - tiltNormX * 0.12f - tiltNormY * 0.12f).coerceIn(0.14f, 0.55f)
    val bevelShadowAlpha = (0.24f + tiltNormX * 0.10f + tiltNormY * 0.10f).coerceIn(0.10f, 0.42f)
    val strokePx = 2.dp.toPx()
    drawRoundRect(
        brush = Brush.linearGradient(
            colors = listOf(
                Color.White.copy(alpha = bevelHighlightAlpha),
                Color.Transparent,
                Color.Black.copy(alpha = bevelShadowAlpha),
            ),
            start = Offset.Zero,
            end = Offset(size.width, size.height),
        ),
        topLeft = Offset(strokePx * 0.5f, strokePx * 0.5f),
        size = Size(size.width - strokePx, size.height - strokePx),
        cornerRadius = CornerRadius(cornerRadiusPx, cornerRadiusPx),
        style = Stroke(width = strokePx),
    )
}

private fun DrawScope.drawFallbackDissolveCutout(
    originNormalized: Offset,
    progress: Float,
) {
    val center = Offset(originNormalized.x * size.width, originNormalized.y * size.height)
    val maxR = hypot(size.width, size.height) * 1.18f
    val mainR = maxR * progress

    drawCircle(
        color = Color.Black,
        radius = mainR,
        center = center,
        blendMode = BlendMode.DstOut,
    )
    val lobes = 10
    for (i in 0 until lobes) {
        val angle = (i.toFloat() / lobes) * (2f * PI.toFloat()) + (i % 3) * 0.17f
        val lobeOffset = mainR * 0.82f
        val lobeRadius = mainR * (0.22f + (i % 4) * 0.05f)
        drawCircle(
            color = Color.Black,
            radius = lobeRadius,
            center = Offset(
                x = center.x + cos(angle) * lobeOffset,
                y = center.y + sin(angle) * lobeOffset,
            ),
            blendMode = BlendMode.DstOut,
        )
    }
    if (progress > 0.72f) {
        val tailAlpha = ((progress - 0.72f) / 0.28f).coerceIn(0f, 1f)
        drawRect(
            color = Color.Black.copy(alpha = tailAlpha),
            size = size,
            blendMode = BlendMode.DstOut,
        )
    }
}

private fun generateBrushedGrainBitmap(width: Int, height: Int): ImageBitmap {
    val pixels = IntArray(width * height)
    val rng = Random(42)
    for (y in 0 until height) {
        val rowStreak = (rng.nextFloat() - 0.5f) * 34f
        for (x in 0 until width) {
            val fine = (rng.nextFloat() - 0.5f) * 28f
            val wave = sin(x * 0.045f + y * 0.35f) * 10f
            val v = (128f + rowStreak + fine + wave).roundToInt().coerceIn(0, 255)
            pixels[y * width + x] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }
    }
    val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    bmp.setPixels(pixels, 0, width, 0, 0, width, height)
    return bmp.asImageBitmap()
}

private fun Color.scaleRgb(factor: Float): Color = Color(
    red = (red * factor).coerceIn(0f, 1f),
    green = (green * factor).coerceIn(0f, 1f),
    blue = (blue * factor).coerceIn(0f, 1f),
    alpha = alpha,
)

// -----------------------------------------------------------------------------
// Offscreen Ragged Scratch Mask & Coarse Coverage Grid
// -----------------------------------------------------------------------------

private class ScratchMaskController(
    private val gridCols: Int,
    private val gridRows: Int,
) {
    private var bitmap: Bitmap? = null
    private var canvas: android.graphics.Canvas? = null
    private var maskScale: Float = 1f

    var imageBitmap: ImageBitmap? = null
        private set

    private val grid = BooleanArray(gridCols * gridRows)
    private var scratchedCells = 0

    val scratchedFraction: Float
        get() = scratchedCells.toFloat() / grid.size.toFloat()

    private val stampPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.WHITE
        style = Paint.Style.FILL
    }
    private val chipPath = AndroidPath()

    fun ensureMask(cardWidth: Int, cardHeight: Int) {
        val maxDim = 540
        val longest = max(cardWidth, cardHeight).coerceAtLeast(1)
        val scale = if (longest > maxDim) maxDim.toFloat() / longest else 1f
        val targetW = (cardWidth * scale).roundToInt().coerceAtLeast(1)
        val targetH = (cardHeight * scale).roundToInt().coerceAtLeast(1)

        val prev = bitmap
        if (prev != null && prev.width == targetW && prev.height == targetH) return

        val newBmp = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
        val newCanvas = android.graphics.Canvas(newBmp)
        if (prev != null && !prev.isRecycled) {
            newCanvas.drawBitmap(
                prev,
                null,
                android.graphics.Rect(0, 0, targetW, targetH),
                null,
            )
        }
        bitmap = newBmp
        canvas = newCanvas
        imageBitmap = newBmp.asImageBitmap()
        maskScale = scale
    }

    fun reset() {
        bitmap?.eraseColor(android.graphics.Color.TRANSPARENT)
        grid.fill(false)
        scratchedCells = 0
    }

    fun stampRaggedStroke(
        from: Offset,
        to: Offset,
        radiusPx: Float,
        cardWidth: Int,
        cardHeight: Int,
        isStart: Boolean,
    ): Int {
        val c = canvas ?: return 0
        val dx = to.x - from.x
        val dy = to.y - from.y
        val dist = hypot(dx, dy)
        val angleRad = if (dist > 0.5f) atan2(dy, dx) else Random.nextFloat() * (2f * PI.toFloat())

        val stepPx = (radiusPx * 0.24f).coerceAtLeast(4f)
        val steps = max(1, (dist / stepPx).roundToInt())
        var newlyScratchedTotal = 0

        for (s in 0..steps) {
            val t = if (steps == 0) 1f else s.toFloat() / steps.toFloat()
            val px = from.x + dx * t
            val py = from.y + dy * t
            val isEndCap = (isStart && s == 0) || s == steps

            drawChippedStamp(
                canvas = c,
                cx = px * maskScale,
                cy = py * maskScale,
                r = radiusPx * maskScale,
                angleRad = angleRad,
                roughEnd = isEndCap,
            )

            newlyScratchedTotal += markGridCells(
                cx = px,
                cy = py,
                radiusPx = radiusPx * 0.90f,
                cardWidth = cardWidth,
                cardHeight = cardHeight,
            )
        }
        return newlyScratchedTotal
    }

    private fun drawChippedStamp(
        canvas: android.graphics.Canvas,
        cx: Float,
        cy: Float,
        r: Float,
        angleRad: Float,
        roughEnd: Boolean,
    ) {
        chipPath.reset()
        val vertices = 9
        val stretchAlong = 1.08f
        val stretchAcross = 0.86f
        val cosA = cos(angleRad)
        val sinA = sin(angleRad)

        for (i in 0 until vertices) {
            val theta = (i.toFloat() / vertices) * (2f * PI.toFloat())
            val jitter = 0.72f + Random.nextFloat() * 0.42f
            val localX = cos(theta) * r * stretchAlong * jitter
            val localY = sin(theta) * r * stretchAcross * jitter
            val rx = cx + localX * cosA - localY * sinA
            val ry = cy + localX * sinA + localY * cosA
            if (i == 0) chipPath.moveTo(rx, ry) else chipPath.lineTo(rx, ry)
        }
        chipPath.close()
        canvas.drawPath(chipPath, stampPaint)

        val chipCount = if (roughEnd) 4 else 2
        repeat(chipCount) {
            val a = Random.nextFloat() * (2f * PI.toFloat())
            val dist = r * (0.62f + Random.nextFloat() * 0.58f)
            val chipR = r * (0.14f + Random.nextFloat() * 0.22f)
            canvas.drawCircle(
                cx + cos(a) * dist,
                cy + sin(a) * dist,
                chipR,
                stampPaint,
            )
        }
    }

    private fun markGridCells(
        cx: Float,
        cy: Float,
        radiusPx: Float,
        cardWidth: Int,
        cardHeight: Int,
    ): Int {
        if (cardWidth <= 0 || cardHeight <= 0) return 0
        val cellW = cardWidth.toFloat() / gridCols
        val cellH = cardHeight.toFloat() / gridRows

        val minCol = ((cx - radiusPx) / cellW).toInt().coerceIn(0, gridCols - 1)
        val maxCol = ((cx + radiusPx) / cellW).toInt().coerceIn(0, gridCols - 1)
        val minRow = ((cy - radiusPx) / cellH).toInt().coerceIn(0, gridRows - 1)
        val maxRow = ((cy + radiusPx) / cellH).toInt().coerceIn(0, gridRows - 1)

        val rSq = radiusPx * radiusPx
        var newlyMarked = 0

        for (row in minRow..maxRow) {
            val centerY = (row + 0.5f) * cellH
            val dy = centerY - cy
            for (col in minCol..maxCol) {
                val idx = row * gridCols + col
                if (grid[idx]) continue
                val centerX = (col + 0.5f) * cellW
                val dx = centerX - cx
                if (dx * dx + dy * dy <= rSq) {
                    grid[idx] = true
                    scratchedCells++
                    newlyMarked++
                }
            }
        }
        return newlyMarked
    }
}

private class FoilGrain(
    var x: Float,
    var y: Float,
    var vx: Float,
    var vy: Float,
    val sizePx: Float,
    val aspect: Float,
    var rotationDeg: Float,
    val angularVelDeg: Float,
    var age: Float,
    val lifetime: Float,
    val shade: Float,
)
