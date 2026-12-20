// Vendored from the Backdrop catalog app, Apache-2.0.
//
//   https://github.com/Kyant0/AndroidLiquidGlass
//   commit b18eb0ff12c616546a68c72e7d0097f1ab286c87
//
// These are the library author's own example components rather than part of the
// published artifact, so there is nothing to depend on — they have to be copied.
// Kept as close to upstream as possible (package line and a few Material
// swaps aside) so a later upstream fix can be diffed in; see LICENSE-backdrop.txt.

package com.abhishek.ame.music.ui.glass

import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.EaseOut
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import kotlin.math.roundToInt
import com.abhishek.ame.music.ui.glass.backdrop.BackdropEffectScope
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastCoerceIn
import androidx.compose.ui.util.fastRoundToInt
import androidx.compose.ui.util.lerp
import com.abhishek.ame.music.ui.glass.backdrop.Backdrop
import com.abhishek.ame.music.ui.glass.backdrop.backdrops.layerBackdrop
import com.abhishek.ame.music.ui.glass.backdrop.backdrops.rememberLayerBackdrop
import com.abhishek.ame.music.ui.glass.backdrop.drawBackdrop
import com.abhishek.ame.music.ui.glass.backdrop.effects.blur
import com.abhishek.ame.music.ui.glass.backdrop.effects.lens
import com.abhishek.ame.music.ui.glass.backdrop.effects.vibrancy
import com.abhishek.ame.music.ui.glass.backdrop.highlight.Highlight
import com.abhishek.ame.music.ui.glass.backdrop.shadow.InnerShadow
import com.abhishek.ame.music.ui.glass.backdrop.shadow.Shadow
import com.abhishek.ame.music.ui.glass.shapes.ContinuousCapsule
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.sign

// The tinted copy is a drawing source, not another shared-transition endpoint.
internal val LocalLiquidBottomTabsReplica = staticCompositionLocalOf { false }
// The geometric shell is a sibling, captured before the selector is drawn.
internal val LocalLiquidBottomTabsSurfaceBackdrop = staticCompositionLocalOf<Backdrop?> { null }

@Composable
fun LiquidBottomTabs(
    selectedTabIndex: () -> Int,
    onTabSelected: (index: Int) -> Unit,
    backdrop: Backdrop,
    tabsCount: Int,
    modifier: Modifier = Modifier,
    // LOCAL CHANGE: upstream picks these from the system light/dark setting and
    // fills the capsule at 40% opacity, which made this bar read as a solid
    // white slab next to the other glass on screen. They are parameters now, and
    // this app passes a much lighter film so the bar is the same material as
    // everything else. Upstream values kept as the defaults.
    accentColor: Color = Color(0xFF0091FF),
    containerColor: Color = Color(0xFF121212).copy(0.4f),
    // LOCAL CHANGE: upstream pins the bar at 64dp. The player wants a slimmer
    // version of the same control, and copying the file to change one number
    // would leave two of them to keep in step.
    height: Dp = 64f.dp,
    // LOCAL CHANGE: how deep the capsule refracts what is behind it. Upstream's
    // 24dp is tuned for the 64dp bar; on a shorter one the bend coming down from
    // the top edge and the bend coming up from the bottom meet in the middle and
    // leave a hard horizontal seam across the glass. Keep it below half the
    // height.
    lensDepth: Dp = 24f.dp,
    // LOCAL CHANGE: hides the moving capsule without moving it.
    //
    // The bar always has a selected index — it is what the indicator is drawn
    // at — but the app has screens that are none of the tabs, and on those the
    // indicator claimed the app was somewhere it was not. Faded rather than
    // removed, so it comes back where it left and the drag target stays alive.
    indicatorVisible: Boolean = true,
    /**
     * LOCAL CHANGE: what the moving indicator is filled with.
     *
     * Upstream lightens the slot it marks — white at a tenth on a dark bar. The
     * reference this app is matched against does the opposite: it sinks the lit
     * slot into the bar, so the mark is darker than the glass around it. Null
     * keeps upstream's.
     */
    indicatorColor: Color? = null,
    drawContainer: Boolean = true,
    content: @Composable RowScope.() -> Unit
) {
    val isLightTheme = !isSystemInDarkTheme()

    val tabsBackdrop = rememberLayerBackdrop()
    val surfaceBackdrop = LocalLiquidBottomTabsSurfaceBackdrop.current

    // LOCAL CHANGE: the width is read where it is used, not in composition.
    //
    // Upstream measures itself with BoxWithConstraints, which composes its
    // content again for every width it is given. That is free for a bar that
    // stands still and ruinous for one that changes shape: as the bottom bar
    // folds, this group loses a little width on every frame, and every frame
    // recomposed all five tabs twice over (the row and its tinted copy), with
    // the page scrolling underneath. Nothing here needs the width before
    // layout: the drag, the lit slot and the highlight all ask for it when
    // they run.
    val widthPx = remember { mutableFloatStateOf(0f) }

    Box(
        modifier.onSizeChanged { widthPx.floatValue = it.width.toFloat() },
        contentAlignment = Alignment.CenterStart
    ) {
        val density = LocalDensity.current
        val tabWidth: () -> Float = remember(density, tabsCount) {
            { with(density) { (widthPx.floatValue - 8f.dp.toPx()) / tabsCount } }
        }

        val offsetAnimation = remember { Animatable(0f) }

        val isLtr = LocalLayoutDirection.current == LayoutDirection.Ltr
        val animationScope = rememberCoroutineScope()
        var currentIndex by remember(selectedTabIndex) {
            mutableIntStateOf(selectedTabIndex())
        }
        val dampedDragAnimation = remember(animationScope) {
            DampedDragAnimation(
                animationScope = animationScope,
                initialValue = selectedTabIndex().toFloat(),
                valueRange = 0f..(tabsCount - 1).toFloat(),
                visibilityThreshold = 0.001f,
                initialScale = 1f,
                pressedScale = 78f / 56f,
                onDragStarted = {},
                onDragStopped = {
                    val targetIndex = targetValue.fastRoundToInt().fastCoerceIn(0, tabsCount - 1)
                    // LOCAL CHANGE: report a press that lands on the tab that is
                    // already selected.
                    //
                    // Selection is reported by watching `currentIndex` change,
                    // so releasing on the current tab reported nothing at all.
                    // On a screen that is not a tab — a playlist, the settings,
                    // search — the bar still shows one of them as selected, and
                    // that is exactly the tab you press to get back to it. The
                    // press animated and then did nothing.
                    if (targetIndex == currentIndex) onTabSelected(targetIndex)
                    currentIndex = targetIndex
                    animateToValue(targetIndex.toFloat())
                    animationScope.launch {
                        offsetAnimation.animateTo(
                            0f,
                            spring(1f, 300f, 0.5f)
                        )
                    }
                },
                onDrag = { _, dragAmount ->
                    updateValue(
                        (targetValue + dragAmount.x / tabWidth() * if (isLtr) 1f else -1f)
                            .fastCoerceIn(0f, (tabsCount - 1).toFloat())
                    )
                    animationScope.launch {
                        offsetAnimation.snapTo(offsetAnimation.value + dragAmount.x)
                    }
                }
            )
        }
        LaunchedEffect(selectedTabIndex) {
            snapshotFlow { selectedTabIndex() }
                .collectLatest { index ->
                    currentIndex = index
                }
        }
        LaunchedEffect(dampedDragAnimation) {
            snapshotFlow { currentIndex }
                .drop(1)
                .collectLatest { index ->
                    dampedDragAnimation.animateToValue(index.toFloat())
                    onTabSelected(index)
                }
        }

        val interactiveHighlight = remember(animationScope) {
            InteractiveHighlight(
                animationScope = animationScope,
                position = { size, offset ->
                    Offset(
                        if (isLtr) (dampedDragAnimation.value + 0.5f) * tabWidth()
                        else size.width - (dampedDragAnimation.value + 0.5f) * tabWidth(),
                        size.height / 2f
                    )
                }
            )
        }

        Row(
            Modifier
                // LOCAL CHANGE: the shell is made of the app's glass, like every
                // other pane. The puck below keeps its own recipe on purpose —
                // what it does is press-driven, a bend and a rim that only exist
                // while a finger is on it, which is not a material.
                .then(if (drawContainer) Modifier.liquidGlass(
                    config = LocalGlassEffectConfig.current,
                    shape = ContinuousCapsule(),
                    // Follows the setting like everything else; the shell of a
                    // panel switcher is not a different material from the bar.
                    blurRadiusDp = LocalGlassEffectConfig.current.blurRadius,
                    ownBackdrop = backdrop,
                ) else Modifier)
                // Clip the row's rectangular touch glow, not its selector siblings.
                .clip(ContinuousCapsule())
                .then(interactiveHighlight.modifier)
                .height(height)
                .fillMaxWidth()
                .padding(4f.dp),
            verticalAlignment = Alignment.CenterVertically,
            content = content
        )

        CompositionLocalProvider(
            LocalLiquidBottomTabsReplica provides true,
            LocalLiquidBottomTabScale provides {
                lerp(1f, 1.2f, dampedDragAnimation.pressProgress)
            }
        ) {
            // LOCAL CHANGE: only the tabs, tinted, on nothing.
            //
            // This copy used to carry the page and the bar's film under the
            // tabs, and the lit slot drew all of it through itself and then laid
            // its own wash on top. The wash is what makes the slot, and on top
            // it darkened the one tab that has to stand out: at the dark side's
            // strength a white tab came out a flat mid grey. The page now comes
            // through the slot on its own, and this is drawn over the wash; see
            // the two layers below.
            Row(
                Modifier
                    .clearAndSetSemantics {}
                    .alpha(0f)
                    .layerBackdrop(tabsBackdrop)
                    .height(height - 8f.dp)
                    .fillMaxWidth()
                    .padding(horizontal = 4f.dp)
                    .graphicsLayer(colorFilter = ColorFilter.tint(accentColor)),
                verticalAlignment = Alignment.CenterVertically,
                content = content
            )
        }

        val indicatorAlpha by animateFloatAsState(
            targetValue = if (indicatorVisible) 1f else 0f,
            animationSpec = tween(220),
            label = "indicatorAlpha",
        )

        // Where the slot is and how it is bent, shared by its two layers so
        // they move and stretch as one.
        val slotPlacement = Modifier
            .padding(horizontal = 4f.dp)
            .graphicsLayer {
                alpha = indicatorAlpha
                translationX =
                    if (isLtr) dampedDragAnimation.value * tabWidth()
                    else size.width - (dampedDragAnimation.value + 1f) * tabWidth()
            }
        // Grow the sampling surface itself, rather than scaling a capture of
        // the resting slot. Both selector layers keep the same centre and read
        // the page at their actual expanded bounds.
        val slotGrowth = Modifier.layout { measurable, constraints ->
            val velocity = dampedDragAnimation.velocity / 10f
            val scaleX = dampedDragAnimation.scaleX /
                (1f - (velocity * 0.75f).fastCoerceIn(-0.2f, 0.2f))
            val scaleY = dampedDragAnimation.scaleY *
                (1f - (velocity * 0.25f).fastCoerceIn(-0.2f, 0.2f))
            val width = constraints.maxWidth
            val height = constraints.maxHeight
            val expandedWidth = (width * scaleX).roundToInt().coerceAtLeast(1)
            val expandedHeight = (height * scaleY).roundToInt().coerceAtLeast(1)
            val child = measurable.measure(Constraints.fixed(expandedWidth, expandedHeight))
            layout(width, height) {
                child.placeRelative((width - expandedWidth) / 2, (height - expandedHeight) / 2)
            }
        }
        val glassConfig = LocalGlassEffectConfig.current
        val deviceTier = rememberDeviceGlassTier()
        val allowSlotLens = glassConfig.style == GlassStyle.LIQUID &&
            glassConfig.isEnabledFor(GlassComponent.NAV_BAR) &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
        val allowSlotShadows = allowSlotLens && deviceTier == DeviceGlassTier.HIGH
        val capsuleShape = remember { ContinuousCapsule() }
        val capsuleShapeBlock: () -> Shape = remember(capsuleShape) { { capsuleShape } }
        val translucentSlotOnly = !isGlassAllowed() ||
            glassConfig.style == GlassStyle.TRANSPARENT ||
            !glassConfig.isEnabledFor(GlassComponent.NAV_BAR)

        val fallbackWash = remember(indicatorColor, isLightTheme, glassConfig.style) {
            indicatorColor ?: if (isLightTheme) Color.Black.copy(0.12f) else Color.White.copy(0.14f)
        }
        val activeGlowWash = remember(isLightTheme) {
            if (isLightTheme) Color.Black.copy(0.08f) else Color.White.copy(0.14f)
        }

        val slotLens: BackdropEffectScope.() -> Unit = remember(dampedDragAnimation, allowSlotLens) {
            {
                val progress = dampedDragAnimation.pressProgress
                if (allowSlotLens && progress > 0.001f) {
                    lens(
                        10f.dp.toPx() * progress,
                        14f.dp.toPx() * progress,
                        chromaticAberration = true,
                    )
                }
            }
        }
        val hasSurfaceBackdrop = surfaceBackdrop != null
        val slotEffects: BackdropEffectScope.() -> Unit = remember(
            dampedDragAnimation,
            allowSlotLens,
            hasSurfaceBackdrop,
            slotLens,
        ) {
            {
                val progress = dampedDragAnimation.pressProgress.coerceIn(0f, 1f)
                if (!hasSurfaceBackdrop) {
                    vibrancy()
                    val blurPx = 8f.dp.toPx() * (1f - progress)
                    if (blurPx > 0.1f) blur(blurPx)
                } else if (progress > 0.001f) {
                    vibrancy()
                }
                if (allowSlotLens && progress > 0.001f) {
                    slotLens()
                }
            }
        }
        val slotHighlight: () -> Highlight? = remember(dampedDragAnimation) {
            {
                val progress = dampedDragAnimation.pressProgress
                if (progress > 0.001f) Highlight.Default.copy(alpha = progress) else null
            }
        }
        val slotShadow: (() -> Shadow?)? = if (allowSlotShadows) {
            remember(dampedDragAnimation) {
                {
                    val progress = dampedDragAnimation.pressProgress
                    if (progress > 0.001f) Shadow(alpha = progress) else null
                }
            }
        } else {
            null
        }
        val slotInnerShadow: (() -> InnerShadow?)? = if (allowSlotShadows) {
            remember(dampedDragAnimation) {
                {
                    val progress = dampedDragAnimation.pressProgress
                    if (progress > 0.001f) InnerShadow(radius = 8f.dp * progress, alpha = progress) else null
                }
            }
        } else {
            null
        }
        val slotSurface: DrawScope.() -> Unit = remember(
            dampedDragAnimation,
            containerColor,
            fallbackWash,
            activeGlowWash,
            hasSurfaceBackdrop,
        ) {
            {
                val progress = dampedDragAnimation.pressProgress.coerceIn(0f, 1f)
                if (!hasSurfaceBackdrop && progress < 0.999f) {
                    drawRect(containerColor, alpha = 1f - progress)
                }
                if (progress < 0.999f) {
                    drawRect(fallbackWash, alpha = 1f - progress)
                }
                if (progress > 0.001f) {
                    drawRect(activeGlowWash, alpha = 0.35f * progress)
                }
            }
        }

        if (translucentSlotOnly) {
            Box(
                slotPlacement
                    .then(interactiveHighlight.gestureModifier)
                    .then(dampedDragAnimation.modifier)
                    .height(height - 8f.dp)
                    .fillMaxWidth(1f / tabsCount)
                    .then(slotGrowth)
                    .clip(capsuleShape)
                    .background(fallbackWash, capsuleShape)
            )
            Box(
                slotPlacement
                    .height(height - 8f.dp)
                    .fillMaxWidth(1f / tabsCount)
                    .then(slotGrowth)
                    .drawBackdrop(
                        backdrop = tabsBackdrop,
                        shape = capsuleShapeBlock,
                        effects = NoOpTabEffects,
                        highlight = null,
                        shadow = null,
                    )
            )
            return@Box
        }

        // Sample ONLY the tab bar shell ([surfaceBackdrop]) when hosted inside
        // FloatingTabBar so clicking or dragging the fluid bubble refracts the
        // tab bar itself and never exposes raw page text underneath.
        val slotBackdrop = surfaceBackdrop ?: backdrop

        // The slot: the tab bar shell through it, then the wash, the rim and the shadow.
        Box(
            slotPlacement
                .then(interactiveHighlight.gestureModifier)
                .then(dampedDragAnimation.modifier)
                .height(height - 8f.dp)
                .fillMaxWidth(1f / tabsCount)
                .then(slotGrowth)
                .drawBackdrop(
                    backdrop = slotBackdrop,
                    shape = capsuleShapeBlock,
                    effects = slotEffects,
                    highlight = slotHighlight,
                    shadow = slotShadow,
                    innerShadow = slotInnerShadow,
                    onDrawSurface = slotSurface,
                )
        )

        // LOCAL CHANGE: the lit tab, over its slot rather than under the wash.
        // Kept at full 1f scale and interactive (unfrozen) so icons inside the
        // dragging bubble always stay sharp and responsive.
        Box(
            slotPlacement
                .height(height - 8f.dp)
                .fillMaxWidth(1f / tabsCount)
                .then(slotGrowth)
                .drawBackdrop(
                    backdrop = tabsBackdrop,
                    shape = capsuleShapeBlock,
                    effects = slotLens,
                    highlight = null,
                    shadow = null,
                )
        )
    }
}

private val NoOpTabEffects: BackdropEffectScope.() -> Unit = {}
