package com.abhishek.ame.music.ui.components

import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.EaseInOut
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Full-viewport cross-blur transition for swapping app-wide appearance state
 * (such as Light / Dark / AMOLED theme changes):
 * 1. Entering: animates blur 0.dp -> [maxBlur] and tint opacity 0 -> 1 over half of [durationSeconds].
 * 2. Midpoint: invokes [onViewSwap] at peak blur.
 * 3. Exiting: animates blur [maxBlur] -> 0.dp and tint opacity 1 -> 0 over the remaining half.
 */
@Composable
fun CrossBlurPageTransition(
    trigger: Int,
    onViewSwap: () -> Unit = {},
    modifier: Modifier = Modifier,
    durationSeconds: Float = 0.6f,
    maxBlur: Dp = 20.dp,
    easing: Easing = EaseInOut,
    isDarkTheme: Boolean = isSystemInDarkTheme(),
    overlayColor: Color = if (isDarkTheme) {
        Color.Black.copy(alpha = 0.10f)
    } else {
        Color.White.copy(alpha = 0.10f)
    },
    content: @Composable BoxScope.() -> Unit,
) {
    val currentOnViewSwap by rememberUpdatedState(onViewSwap)

    // 0f = idle/sharp, 1f = peak blur + full overlay opacity
    val progress = remember { Animatable(0f) }
    var isTransitioning by remember { mutableStateOf(false) }

    LaunchedEffect(trigger) {
        if (trigger > 0) {
            isTransitioning = true
            val halfDurationMs = ((durationSeconds / 2f) * 1000f).toInt().coerceAtLeast(1)

            // Phase 1: Entering blur
            progress.animateTo(
                targetValue = 1f,
                animationSpec = tween(
                    durationMillis = halfDurationMs,
                    easing = easing,
                ),
            )

            // Midpoint: Swap theme or screen state while blur peaks
            currentOnViewSwap()

            // Phase 2: Exiting blur
            progress.animateTo(
                targetValue = 0f,
                animationSpec = tween(
                    durationMillis = halfDurationMs,
                    easing = easing,
                ),
            )

            isTransitioning = false
        }
    }

    val currentBlur = maxBlur * progress.value
    val supportsNativeBlur = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    // Graceful cross-fade fallback on Android 11 (API 30) and below where Modifier.blur is a no-op
    val effectiveOverlayColor = if (supportsNativeBlur) {
        overlayColor.copy(alpha = overlayColor.alpha * progress.value)
    } else {
        val fallbackBase = if (isDarkTheme) Color.Black else Color.White
        fallbackBase.copy(alpha = 0.65f * progress.value)
    }

    Box(modifier = modifier.fillMaxSize()) {
        // Root content layer (blurred during transition; zero graphics overhead when idle)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .then(
                    if (isTransitioning && currentBlur > 0.dp) {
                        Modifier.blur(
                            radius = currentBlur,
                            edgeTreatment = BlurredEdgeTreatment.Rectangle,
                        )
                    } else {
                        Modifier
                    },
                ),
            content = content,
        )

        // Overlay scrim while transitioning
        if (isTransitioning) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(effectiveOverlayColor)
                    .pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                awaitPointerEvent().changes.forEach { it.consume() }
                            }
                        }
                    },
            )
        }
    }
}
