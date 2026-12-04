package com.abhishek.ame.music.ui.components

import android.graphics.Matrix as AndroidMatrix
import androidx.annotation.DrawableRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.VectorGroup
import androidx.compose.ui.graphics.vector.VectorPath
import androidx.compose.ui.graphics.vector.toPath
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.max
import kotlin.math.pow

/**
 * Single-layer AMOLED vector-mask splash overlay using [logoRes] (`R.drawable.ic_logo`).
 *
 * Waits cleanly until the Android 12+ SplashScreen exits (or times out safely for warm
 * `onCreate` launches), holds the pixel-matched thin-bordered white `ame` SVG through a brief
 * inhale (`1f -> 0.92f`), and right as the zoom begins opens the strict `BlendMode.DstOut`
 * vector portal all the way past every screen edge.
 */
@Composable
fun AmeSplashScreen(
    @DrawableRes logoRes: Int,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    readyToAnimate: Boolean = true,
    maskBackdropColor: Color = Color.Black,
    borderColor: Color = Color.White,
    // Matches the 131.84dp white wordmark inside ic_splash_logo.xml for a zero-jump handoff
    logoWidth: Dp = 131.84.dp,
    borderWidth: Dp = 1.dp,
    // Dead-center inside the solid vertical middle stem of `'m'` in ic_logo.xml
    pivotXFraction: Float = 0.5206f,
    pivotYFraction: Float = 0.51f,
    targetZoomScale: Float = 54f,
    onSplashFinished: () -> Unit = {},
    content: @Composable () -> Unit,
) {
    var showSplash by remember(enabled) { mutableStateOf(enabled) }
    var maskActive by remember(enabled) { mutableStateOf(false) }

    val readyState = rememberUpdatedState(readyToAnimate)
    val logoVector = ImageVector.vectorResource(id = logoRes)
    val normalizedLogo = remember(logoVector) { extractNormalizedLogoPath(logoVector) }

    // Animation states
    val whiteFillAlpha = remember { Animatable(1f) }
    val inhaleScale = remember { Animatable(1f) }
    val zoomProgress = remember { Animatable(0f) }

    LaunchedEffect(enabled) {
        if (!enabled) {
            showSplash = false
            return@LaunchedEffect
        }

        // Wait for Compose Frame 1 + OS SplashScreen removal (bounded at 180ms so warm
        // launches that skip the system SplashScreen listener still animate reliably).
        withFrameNanos {}
        withTimeoutOrNull(180L) {
            snapshotFlow { readyState.value }.first { it }
        }
        // Let GlassWarmUp & initial Home layout frame settle cleanly before motion starts.
        withFrameNanos {}
        delay(35)

        // Phase 1: Brief cushioned inhale with solid white SVG + border (no masking yet)
        inhaleScale.animateTo(
            targetValue = INHALE_SCALE,
            animationSpec = tween(
                durationMillis = 210,
                easing = CubicBezierEasing(0.36f, 0f, 0.22f, 1f),
            ),
        )

        // Phase 2: Open DstOut mask right as the zoom begins, dissolving white fill cleanly
        // into the live app while the crisp white border frames the zooming cutout to the end.
        maskActive = true
        coroutineScope {
            launch {
                whiteFillAlpha.animateTo(
                    targetValue = 0f,
                    animationSpec = tween(
                        durationMillis = 220,
                        easing = CubicBezierEasing(0.35f, 0f, 0.25f, 1f),
                    ),
                )
            }
            launch {
                zoomProgress.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(
                        durationMillis = 760,
                        easing = CubicBezierEasing(0.42f, 0f, 0.18f, 1f),
                    ),
                )
            }
        }

        showSplash = false
        onSplashFinished()
    }

    Box(modifier = modifier.fillMaxSize()) {
        // Real app content underneath — revealed strictly through the vector cutout
        content()

        if (showSplash && normalizedLogo.width > 0f && normalizedLogo.height > 0f) {
            // Keep Offscreen active while showSplash is true so there is zero mid-flight
            // FBO reallocation stutter; avoid object allocations inside Canvas draw pass.
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        compositingStrategy = CompositingStrategy.Offscreen
                    },
            ) {
                val logoWidthPx = logoWidth.toPx()
                val borderWidthPx = borderWidth.toPx()

                // Compute minimum end scale that pushes `'m'`'s center stem edges past
                // all four viewport boundaries with tight margin to keep GPU bounds lean.
                val stemHalfWidthPx = logoWidthPx * (27f / 824f)
                val stemHalfHeightPx = logoWidthPx * (73f / 824f)
                val clearHorizZoom = (size.width * 0.52f + borderWidthPx) / stemHalfWidthPx
                val clearVertZoom = (size.height * 0.52f + borderWidthPx) / stemHalfHeightPx
                val endScale = max(targetZoomScale, max(clearHorizZoom, clearVertZoom))

                val zoom = inhaleScale.value * (endScale / INHALE_SCALE).pow(zoomProgress.value)
                val baseScale = logoWidthPx / normalizedLogo.width
                val logoHeightPx = normalizedLogo.height * baseScale
                val left = (size.width - logoWidthPx) * 0.5f
                val top = (size.height - logoHeightPx) * 0.5f
                val pivot = Offset(
                    x = left + logoWidthPx * pivotXFraction,
                    y = top + logoHeightPx * pivotYFraction,
                )

                // 1. Pure AMOLED black splash backdrop
                drawRect(color = maskBackdropColor)

                val fillAlpha = whiteFillAlpha.value
                val totalScale = baseScale * zoom
                val visualBorderPx = borderWidthPx * zoom.coerceAtLeast(0.5f).pow(0.18f)
                val strokeWidthInPathCoords = visualBorderPx / totalScale

                scale(
                    scaleX = zoom,
                    scaleY = zoom,
                    pivot = pivot,
                ) {
                    translate(left = left, top = top) {
                        scale(
                            scaleX = baseScale,
                            scaleY = baseScale,
                            pivot = Offset.Zero,
                        ) {
                            // 2. DstOut silhouette opens right as zoom begins
                            if (maskActive) {
                                drawPath(
                                    path = normalizedLogo.path,
                                    color = Color.Black,
                                    alpha = 1f,
                                    style = Fill,
                                    blendMode = BlendMode.DstOut,
                                )
                            }

                            // 3. Solid white SVG fill (1f during inhale, dissolving cleanly at zoom start)
                            if (fillAlpha > 0.001f) {
                                drawPath(
                                    path = normalizedLogo.path,
                                    color = Color.White,
                                    alpha = fillAlpha,
                                    style = Fill,
                                )
                            }

                            // 4. Crisp thin white border sealing the cutout edge cleanly to the end
                            drawPath(
                                path = normalizedLogo.path,
                                color = borderColor,
                                alpha = 1f,
                                style = Stroke(
                                    width = strokeWidthInPathCoords,
                                    join = StrokeJoin.Round,
                                    cap = StrokeCap.Round,
                                ),
                            )
                        }
                    }
                }
            }
        }
    }
}

private const val INHALE_SCALE = 0.92f

private data class NormalizedLogoPath(
    val path: Path,
    val width: Float,
    val height: Float,
)

/**
 * Extracts all paths from your VectorDrawable (`R.drawable.ic_logo`), applies any
 * `<group>` transforms, and normalizes the bounds to `(0, 0)` so centering and
 * zoom-pivot alignment are exact regardless of SVG viewBox padding.
 */
private fun extractNormalizedLogoPath(imageVector: ImageVector): NormalizedLogoPath {
    val combinedAndroidPath = android.graphics.Path()
    var detectedFillType = PathFillType.NonZero

    fun collectGroup(group: VectorGroup, parentMatrix: AndroidMatrix) {
        val localMatrix = AndroidMatrix(parentMatrix).apply {
            preTranslate(group.translationX + group.pivotX, group.translationY + group.pivotY)
            preRotate(group.rotation)
            preScale(group.scaleX, group.scaleY)
            preTranslate(-group.pivotX, -group.pivotY)
        }

        for (i in 0 until group.size) {
            when (val node = group[i]) {
                is VectorGroup -> collectGroup(node, localMatrix)
                is VectorPath -> {
                    if (node.pathFillType == PathFillType.EvenOdd) {
                        detectedFillType = PathFillType.EvenOdd
                    }
                    val nodeAndroidPath = node.pathData.toPath().asAndroidPath()
                    nodeAndroidPath.transform(localMatrix)
                    combinedAndroidPath.addPath(nodeAndroidPath)
                }
            }
        }
    }

    collectGroup(imageVector.root, AndroidMatrix())

    val composePath = combinedAndroidPath.asComposePath().apply {
        fillType = detectedFillType
    }

    val bounds = composePath.getBounds()
    if (bounds.isEmpty) {
        return NormalizedLogoPath(composePath, 0f, 0f)
    }

    val normalizedAndroidPath = android.graphics.Path(combinedAndroidPath).apply {
        offset(-bounds.left, -bounds.top)
    }

    return NormalizedLogoPath(
        path = normalizedAndroidPath.asComposePath().apply { fillType = detectedFillType },
        width = bounds.width,
        height = bounds.height,
    )
}
