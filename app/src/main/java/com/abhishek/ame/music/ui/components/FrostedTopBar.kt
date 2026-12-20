package com.abhishek.ame.music.ui.components

import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.Spring
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.material.icons.Icons
import com.abhishek.ame.music.ui.icons.SfIcons
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import kotlinx.coroutines.launch
import com.abhishek.ame.music.R
import com.abhishek.ame.music.data.model.Account
import com.abhishek.ame.music.data.profile.ProfileStore
import com.abhishek.ame.music.data.settings.AppSettings
import java.io.File
import com.abhishek.ame.music.sharedui.resources.Res
import com.abhishek.ame.music.sharedui.resources.ic_logo
import com.abhishek.ame.music.ui.theme.stableStatusBarInsets
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.materials.ExperimentalHazeMaterialsApi
import dev.chrisbanes.haze.materials.HazeMaterials
import org.jetbrains.compose.resources.painterResource
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * The bar's own height, above whatever inset it is sitting under.
 *
 * The single source of truth for it: the bar lays itself out to this, and
 * everything that has to clear the bar — page content padding, either top
 * backdrop, fixed headers that sit directly beneath it — measures from here
 * rather than from a copy of the number.
 */
val TopBarContentHeight = 56.dp

/**
 * The breathing room between the bar's bottom edge and the first thing under
 * it, so content rests below the glass instead of against it.
 */
val TopBarContentGap = 12.dp

/**
 * How much of each end of the bar is spoken for, so a long title truncates
 * instead of running under what sits there.
 *
 * Only ever consumed through the larger of the two — see the title's padding.
 * They are kept apart rather than collapsed into one number because they
 * describe two different things, and the wordmark is the one that changes when
 * the logo or the Dev badge does.
 */
private val BackInset = 54.dp
private val WordmarkInset = 96.dp
private val ActionsInset = 56.dp

/** Between a filling accessory and the actions pill. */
private val ACCESSORY_GAP = 8.dp

/** What the leading end of the bar needs: a back button, or the wordmark. */
private fun leadingInset(hasBack: Boolean): Dp = if (hasBack) BackInset else WordmarkInset

/**
 * How far down the window the bar actually ends: the status bar inset it is
 * pinned under, plus its own height.
 *
 * This has to be read at composition rather than baked in as a constant — the
 * inset is a property of the device and of the window, not of the app. A phone
 * with a cutout, one without, and a freeform window with no status bar at all
 * are all different numbers, and a fixed guess is wrong on all but one of them:
 * too tight and content is clipped under the bar, too loose and every page
 * opens on a band of empty space.
 *
 * The inset is read whether the status bar is showing or not: the player can
 * hide it while it is open, and every page under the player would otherwise
 * slide up into the space it left behind.
 */
@Composable
fun topBarHeight(): Dp =
    stableStatusBarInsets().asPaddingValues().calculateTopPadding() + TopBarContentHeight

/**
 * Where page content should start: clear of the bar, plus [TopBarContentGap].
 */
@Composable
fun topBarContentPadding(): Dp = topBarHeight() + TopBarContentGap

/**
 * The top bar's content — title, back affordance, actions — over no blur of its
 * own.
 *
 * The app mounts it with [transparentBackdrop] and [artworkPageChrome] on every
 * page, in either material: no full-width pane, just floating circles over the
 * shared top gradient — liquid glass when that is on, the navbar's blur when it
 * is not. The bounded-pane path ([TopBarBlur] underneath, lower hairline, solid
 * fill under Reduce dynamic blur) is kept for previews only.
 *
 * Apple Music behaviour: the big in-list header owns the title at rest;
 * once the list scrolls, the small centered title fades in.
 */
@Composable
fun FrostedTopBar(
    title: String,
    // A lambda, not a value: this flips as a feed leaves its very top, and
    // reading it in the caller would recompose the whole app on that frame of
    // the scroll.
    scrolled: () -> Boolean,
    modifier: Modifier = Modifier,
    /** Leaves the whole bar transparent so the page's own top gradient is the backdrop. */
    transparentBackdrop: Boolean = false,
    /** Circular back surface and no collapsing title, for artwork-led pages. */
    artworkPageChrome: Boolean = false,
    /** Source sampled by floating top-bar surfaces when liquid glass is off. */
    backButtonHazeState: HazeState? = null,
    trailingTitle: String? = null,
    onBack: (() -> Unit)? = null,
    refreshing: Boolean = false,
    // A lambda, not a value: the drag changes every frame, and reading it in
    // the caller would recompose the whole app on each one.
    pullFraction: () -> Float = { 0f },
    /**
     * A page control filling the bar from the leading gutter to [actions] — the
     * Search tab's field — set on a pill of its own; see [AccessoryPill].
     * Root tabs have no back button there for it to collide with.
     */
    accessory: (@Composable () -> Unit)? = null,
    leading: (@Composable () -> Unit)? = null,
    center: (@Composable () -> Unit)? = null,
    showPullIndicator: Boolean = center == null,
    showTrailingChrome: Boolean = true,
    actions: @Composable () -> Unit = {},
) {
    val reduceDynamicBlur by AppSettings.reduceDynamicBlur.collectAsStateWithLifecycle()
    val useFloatingChrome = artworkPageChrome ||
        (LocalLiquidGlassEnabled.current && isGlassSupported())
    val titleAlpha by animateFloatAsState(
        targetValue = if (scrolled() || trailingTitle != null) 1f else 0f,
        animationSpec = tween(220),
        label = "topBarTitleAlpha",
    )
    // Every bounded bar uses the same hairline, whether its pane is blurred or
    // solid. A transparent artwork page has no pane edge for a line to mark.
    val dividerColor by animateColorAsState(
        targetValue = MaterialTheme.colorScheme.outline.copy(
            alpha = when {
                transparentBackdrop -> 0f
                else -> 0.6f
            },
        ),
        animationSpec = tween(220),
        label = "topBarDivider",
    )

    Column(
        modifier = modifier
            .fillMaxWidth()
            .then(
                if (reduceDynamicBlur && !transparentBackdrop) {
                    Modifier.background(MaterialTheme.colorScheme.surface)
                } else Modifier,
            ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(stableStatusBarInsets())
                .height(TopBarContentHeight),
        ) {
            /* Temporarily hidden: keep the scrolling center-title implementation
             * intact so it can be restored without rebuilding its transitions.
             *
            // Artwork pages keep their large in-page heading and never create a
            // duplicate title in the status bar, including in accessibility.
            if (!artworkPageChrome) {
                AnimatedContent(
                    targetState = trailingTitle,
                    transitionSpec = {
                        (fadeIn(animationSpec = tween(260)) + slideInHorizontally(animationSpec = tween(260)) { it / 3 }) togetherWith
                            (fadeOut(animationSpec = tween(200)) + slideOutHorizontally(animationSpec = tween(200)) { -it / 3 })
                    },
                    label = "topBarTitleAnimation",
                    modifier = Modifier
                        .align(Alignment.Center)
                        // Reserve room for whatever flanks the title — and reserve
                        // the *same* room on both sides. Equal is the whole point:
                        // the title is centered within this padded box, so an inset
                        // that differs end to end moves it off the bar's centre by
                        // half that difference. Reserving what each side actually
                        // needs (96dp for the wordmark, 56dp for the actions) put
                        // every root tab's title 20dp right of centre, which is
                        // visible against a status bar clock that is not.
                        .padding(horizontal = max(leadingInset(onBack != null), ActionsInset))
                        .fillMaxWidth()
                        .graphicsLayer { alpha = titleAlpha },
                ) { trailing ->
                    if (trailing != null) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = title,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = trailing,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.End,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                        }
                    } else {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
             */
            // On a pushed page the back affordance is always visible, since
            // there is no large in-list header to fall back on.
            if (onBack != null) {
                if (useFloatingChrome) {
                    ArtworkPageBackButton(
                        onClick = onBack,
                        hazeState = backButtonHazeState,
                        // The surface edge aligns with the floating navbar. The
                        // padding belongs outside the circle; its icon remains
                        // centred in the same 44dp control in every material.
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .padding(start = BAR_GUTTER),
                    )
                } else {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.align(Alignment.CenterStart).padding(start = 4.dp),
                    ) {
                        Icon(
                            SfIcons.ArrowBack,
                            contentDescription = stringResource(R.string.back),
                            tint = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            } else if (leading != null) {
                if (useFloatingChrome) {
                    ArtworkPageActions(
                        hazeState = backButtonHazeState,
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .padding(start = BAR_GUTTER),
                        content = leading,
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .padding(start = 4.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        leading()
                    }
                }
            }
            if (center != null) {
                Box(
                    modifier = Modifier.align(Alignment.Center),
                    contentAlignment = Alignment.Center,
                ) {
                    center()
                }
            }
            // No wordmark at the leading end: the root tabs carry it above
            // their large heading instead (LargePageTitle in :sharedUi).
            // The accessory takes everything from the leading gutter up to the
            // actions, which keep their own width at the trailing end.
            val edge = if (useFloatingChrome) BAR_GUTTER else 4.dp
            Row(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .then(if (accessory != null) Modifier.fillMaxWidth().padding(start = edge) else Modifier)
                    // The page's gutter (the navbar keeps Apple's wider one);
                    // the pill's inset below is internal padding around the
                    // icons, not extra margin.
                    .padding(end = edge),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (accessory != null) {
                    Box(Modifier.weight(1f)) {
                        AccessoryPill(
                            floating = useFloatingChrome,
                            hazeState = backButtonHazeState,
                            content = accessory,
                        )
                    }
                    Spacer(Modifier.width(ACCESSORY_GAP))
                }
                if (showTrailingChrome) {
                    if (useFloatingChrome) {
                        ArtworkPageActions(hazeState = backButtonHazeState, content = actions)
                    } else {
                        actions()
                    }
                }
            }
        }
        HorizontalDivider(thickness = 0.5.dp, color = dividerColor)
        if (showPullIndicator) {
            XRefreshIndicator(refreshing = refreshing, pullFraction = pullFraction)
        }
    }
}

/** Circular floating back affordance, material-matched to the navbar. */
@OptIn(ExperimentalHazeMaterialsApi::class)
@Composable
private fun ArtworkPageBackButton(
    onClick: () -> Unit,
    hazeState: HazeState?,
    modifier: Modifier = Modifier,
) {
    val shape = CircleShape
    val reduceDynamicBlur by AppSettings.reduceDynamicBlur.collectAsStateWithLifecycle()
    val useLiquidGlass = LocalLiquidGlassEnabled.current && isGlassSupported()
    val contentColor = if (useLiquidGlass && !reduceDynamicBlur) {
        glassContentColor()
    } else {
        MaterialTheme.colorScheme.onSurface
    }

    IconButton(
        onClick = onClick,
        modifier = modifier
            .size(TOP_CONTROL_SIZE)
            .then(artworkPageSurface(shape = shape, hazeState = hazeState)),
    ) {
        Icon(
            SfIcons.ArrowBack,
            contentDescription = stringResource(R.string.back),
            tint = contentColor,
        )
    }
}

/** One shared pill for every action at the right of a floating top bar. */
@Composable
private fun ArtworkPageActions(
    hazeState: HazeState?,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    ActionsRow(
        modifier = modifier
            .then(artworkPageSurface(shape = CircleShape, hazeState = hazeState))
            // Keep the right edge fixed while a new action opens room to its
            // left. The surface itself therefore grows instead of jumping to
            // its new width in a single frame.
            .animateContentSize(
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioNoBouncy,
                    stiffness = Spring.StiffnessMediumLow,
                ),
            )
            // One profile target with no inset is a true circle, the back
            // button's size. Once another action exists, Apple's inset opens at
            // both ends. This is layout padding inside the surface, not an
            // outer margin, so BAR_GUTTER remains unchanged.
            .artworkActionEdgePadding(),
    ) {
        // Apple's pill is as tall as its back button, 44pt, where the actions'
        // own 48dp touch targets stood it 4dp taller than the circle beside it.
        CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides TOP_CONTROL_SIZE) {
            content()
        }
    }
}

/**
 * The actions side by side, centred on the pill's height, with Apple's gap
 * between each and the one before it.
 *
 * Each gap opens with the width of the action after it, so one sliding in from
 * nothing — the download ring — brings its gap with it rather than the row
 * jumping by a gap's width the frame it appears.
 */
@Composable
private fun ActionsRow(modifier: Modifier, content: @Composable () -> Unit) {
    Layout(content = content, modifier = modifier) { measurables, constraints ->
        val placeables = measurables.map { it.measure(constraints.copy(minWidth = 0, minHeight = 0)) }
        if (placeables.isEmpty()) {
            return@Layout layout(0, 0) {}
        }
        val target = TOP_CONTROL_SIZE.roundToPx()
        val gap = ACTION_GAP.toPx()
        val gaps = placeables.mapIndexed { index, placeable ->
            if (index == 0) 0 else (gap * (placeable.width.toFloat() / target).coerceIn(0f, 1f)).roundToInt()
        }
        val width = placeables.sumOf { it.width } + gaps.sum()
        val height = placeables.maxOfOrNull { it.height } ?: 0
        layout(width, height) {
            var x = 0
            placeables.forEachIndexed { index, placeable ->
                x += gaps[index]
                placeable.placeRelative(x, (height - placeable.height) / 2)
                x += placeable.width
            }
        }
    }
}

/**
 * The bar's accessory — the Search tab's field — as a squircle pill at the
 * height of the controls beside it. On floating chrome it is cut from the same
 * surface as those controls, its glyphs and words in the glass's content
 * colour; on the plain bar it keeps the field's own fill. Same shape and size
 * either way, so turning Liquid Glass off changes the material and nothing else.
 */
@Composable
private fun AccessoryPill(
    floating: Boolean,
    hazeState: HazeState?,
    content: @Composable () -> Unit,
) {
    val reduceDynamicBlur by AppSettings.reduceDynamicBlur.collectAsStateWithLifecycle()
    val glass = floating && LocalLiquidGlassEnabled.current && isGlassSupported() && !reduceDynamicBlur
    val shape = remember { SquirclePillShape() }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(TOP_CONTROL_SIZE)
            .then(
                if (floating) {
                    artworkPageSurface(shape = shape, hazeState = hazeState)
                } else {
                    Modifier
                        .clip(shape)
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                },
            ),
    ) {
        CompositionLocalProvider(LocalSearchFieldOnSurface provides true) {
            if (glass) {
                val glassContent = glassContentColor()
                MaterialTheme(
                    colorScheme = MaterialTheme.colorScheme.copy(
                        onBackground = glassContent,
                        onSurfaceVariant = glassContent.copy(alpha = ACCESSORY_HINT_ALPHA),
                        primary = glassContent,
                    ),
                    content = content,
                )
            } else {
                content()
            }
        }
    }
}

/** The field's hint and glyphs on glass, against its typed text at full strength. */
private const val ACCESSORY_HINT_ALPHA = 0.6f

/**
 * Edge padding that collapses only for the profile-only state.
 *
 * Invisible/animating action slots can measure between zero and a full target,
 * so the natural content width—not the number of emitted composables—is the
 * reliable source of truth. At exactly one icon target the pill stays circular;
 * above that it gains Apple's inset while retaining fully round ends.
 */
private fun Modifier.artworkActionEdgePadding(): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints.copy(minWidth = 0))
    val oneActionWidth = TOP_CONTROL_SIZE.roundToPx()
    val extraActionFraction = ((placeable.width - oneActionWidth).toFloat() / oneActionWidth)
        .coerceIn(0f, 1f)
    val edgePadding = (ACTION_EDGE_INSET.roundToPx() * extraActionFraction).roundToInt()
    val width = (placeable.width + edgePadding * 2).coerceIn(constraints.minWidth, constraints.maxWidth)

    layout(width, placeable.height) {
        placeable.placeRelative(edgePadding, 0)
    }
}

/** The navbar's exact material choice, reusable by every floating top control. */
@OptIn(ExperimentalHazeMaterialsApi::class)
@Composable
private fun artworkPageSurface(
    shape: CornerBasedShape,
    hazeState: HazeState?,
): Modifier {
    val container = MaterialTheme.colorScheme.surface
    val reduceDynamicBlur by AppSettings.reduceDynamicBlur.collectAsStateWithLifecycle()
    val useLiquidGlass = LocalLiquidGlassEnabled.current && isGlassSupported()

    return Modifier
        .clip(shape)
        .then(
            when {
                useLiquidGlass -> Modifier.liquidGlass(shape)
                reduceDynamicBlur || hazeState == null -> Modifier.background(container)
                else -> Modifier.optimizedHazeEffect(
                    state = hazeState,
                    style = HazeMaterials.regular(container),
                )
            },
        )
        // Keep the same explicit hairline as FloatingBottomBar. Liquid glass
        // also has its refractive highlight, but the navbar retains this edge
        // so these surfaces do as well.
        .border(GLASS_EDGE_WIDTH, GLASS_EDGE_COLOR, shape)
}

/**
 * The account affordance at the right end of the bar.
 *
 * It is the signed-in Google account's own photo — the same one YouTube Music
 * shows there — and tapping it opens Settings, where the account lives. Signed
 * out, or before the account menu has come back, it falls back to a person
 * glyph on a filled circle so the tap target never disappears.
 *
 * The hairline ring is what keeps a photo with light edges from dissolving into
 * the bar's glass; it is the same one thumbnails elsewhere carry.
 */
@Composable
fun TopBarAccountButton(
    account: Account?,
    onClick: () -> Unit,
    onSwipeProfile: ((forward: Boolean) -> Boolean)? = null,
    modifier: Modifier = Modifier,
) {
    val translation = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    // Wrapped in an IconButton so it keeps the touch target, the ripple and the
    // spacing every other action in this bar has.
    IconButton(
        onClick = onClick,
        modifier = modifier
            .graphicsLayer { translationY = translation.value }
            .pointerInput(onSwipeProfile) {
                if (onSwipeProfile == null) return@pointerInput
                var drag = 0f
                detectVerticalDragGestures(
                    onVerticalDrag = { change, amount -> change.consume(); drag += amount },
                    onDragEnd = {
                        if (kotlin.math.abs(drag) < 28f) return@detectVerticalDragGestures
                        if (!onSwipeProfile.invoke(drag > 0f)) scope.launch {
                            translation.snapTo(if (drag > 0f) 9f else -9f)
                            translation.animateTo(0f, spring())
                        }
                    },
                )
            },
    ) {
        val selfProfile by ProfileStore.self.collectAsStateWithLifecycle()
        val photo: Any? = selfProfile.effectiveAvatarModel(account?.thumbnailUrl)
        if (photo != null) {
            ProfileMediaSurface(
                model = photo,
                contentDescription = stringResource(R.string.switch_account),
                allowAnimated = false,
                modifier = Modifier
                    .size(AVATAR_SIZE)
                    .clip(CircleShape)
                    .thumbnailBorder(CircleShape),
            )
        } else {
            Box(
                modifier = Modifier
                    .size(AVATAR_SIZE)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .thumbnailBorder(CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Rounded.Person,
                    contentDescription = stringResource(R.string.switch_account),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

/**
 * Centered AME vector wordmark for the Home top bar, carrying the X-style
 * directional opacity keyframe wave on pull-to-refresh:
 *
 * - Resting: crisp full-opacity glyph with zero offscreen layer overhead.
 * - Pulling: directional opacity gradient sweeps softly across opposite sides of
 *   the wordmark in response to drag progress + slow ambient drift, firing the
 *   crisp threshold haptic bump at fraction >= 1f.
 * - Refreshing: accelerates to a fast keyframe luminance/opacity shimmer across
 *   the strokes until data finishes loading, then settles cleanly back to 1f.
 */
@Composable
fun HomeTopBarLogo(
    refreshing: Boolean,
    pullFraction: () -> Float,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
) {
    val view = LocalView.current
    val currentFraction by rememberUpdatedState(pullFraction)
    val currentRefreshing by rememberUpdatedState(refreshing)
    val reduceDynamicBlur by AppSettings.reduceDynamicBlur.collectAsStateWithLifecycle()
    val useLiquidGlass = LocalLiquidGlassEnabled.current && isGlassSupported()
    val logoTint = if (useLiquidGlass && !reduceDynamicBlur) {
        glassContentColor()
    } else {
        MaterialTheme.colorScheme.onSurface
    }

    val pulling by remember { derivedStateOf { currentFraction() > 0.08f } }
    var settling by remember { mutableStateOf(false) }
    var wasRefreshing by remember { mutableStateOf(refreshing) }

    val thresholdSnap = remember { Animatable(0f) }
    val settleProgress = remember { Animatable(0f) }
    var wavePhase by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(Unit) {
        var armed = true
        snapshotFlow { currentFraction() }.collect { f ->
            if (currentRefreshing) {
                armed = false
                if (thresholdSnap.targetValue != 1f) {
                    launch {
                        thresholdSnap.animateTo(
                            targetValue = 1f,
                            animationSpec = spring(
                                dampingRatio = Spring.DampingRatioNoBouncy,
                                stiffness = Spring.StiffnessMedium,
                            ),
                        )
                    }
                }
            } else {
                if (armed && f >= 1f) {
                    armed = false
                    performPullThresholdHaptic(view)
                    launch {
                        thresholdSnap.animateTo(
                            targetValue = 1f,
                            animationSpec = spring(
                                dampingRatio = Spring.DampingRatioMediumBouncy,
                                stiffness = Spring.StiffnessMedium,
                            ),
                        )
                    }
                } else if (!armed && f < 0.85f) {
                    armed = true
                    if (thresholdSnap.targetValue != 0f) {
                        launch {
                            thresholdSnap.animateTo(
                                targetValue = 0f,
                                animationSpec = spring(
                                    dampingRatio = Spring.DampingRatioNoBouncy,
                                    stiffness = Spring.StiffnessMediumLow,
                                ),
                            )
                        }
                    }
                }
            }
        }
    }

    LaunchedEffect(refreshing) {
        if (refreshing) {
            settling = false
            settleProgress.snapTo(0f)
            if (!wasRefreshing) {
                performRefreshTriggerHaptic(view)
            }
            wasRefreshing = true
        } else if (wasRefreshing) {
            wasRefreshing = false
            settling = true
            performRefreshCompleteHaptic(view)
            settleProgress.snapTo(0f)
            settleProgress.animateTo(1f, tween(durationMillis = 260, easing = FastOutSlowInEasing))
            thresholdSnap.snapTo(0f)
            settling = false
        }
    }

    val clockActive = pulling || refreshing || settling
    LaunchedEffect(clockActive) {
        if (!clockActive) {
            wavePhase = 0f
            return@LaunchedEffect
        }
        var lastNanos = Long.MIN_VALUE
        while (true) {
            withFrameNanos { now ->
                if (lastNanos != Long.MIN_VALUE) {
                    val dt = ((now - lastNanos) / 1_000_000_000f).coerceIn(0f, 0.05f)
                    val speedHz = when {
                        currentRefreshing -> 1.75f
                        settling -> 0.90f
                        else -> 0.55f
                    }
                    wavePhase = (wavePhase + dt * speedHz) % 1f
                }
                lastNanos = now
            }
        }
    }

    val twoPi = (2.0 * PI).toFloat()
    val interactionSource = remember { MutableInteractionSource() }
    Box(
        modifier = modifier
            .then(
                if (onClick != null) {
                    Modifier.clickable(
                        interactionSource = interactionSource,
                        indication = null,
                        onClick = onClick,
                    )
                } else Modifier,
            )
            .graphicsLayer {
                val active = clockActive
                compositingStrategy = if (active) CompositingStrategy.Offscreen else CompositingStrategy.Auto
                val f = currentFraction().coerceAtLeast(0f)
                val emerge = ((f - 0.08f) / 0.92f).coerceIn(0f, 1f)
                val snapOvershoot = (thresholdSnap.value - 1f).coerceAtLeast(0f)
                val scale = when {
                    refreshing -> 1f + 0.025f * (0.5f + 0.5f * sin(wavePhase * twoPi))
                    settling -> {
                        val s = settleProgress.value
                        val bump = if (s < 0.45f) (s / 0.45f) * 0.06f else (1f - (s - 0.45f) / 0.55f) * 0.06f
                        1f + bump
                    }
                    else -> 1f + 0.055f * emerge + snapOvershoot * 0.05f
                }
                scaleX = scale
                scaleY = scale
            }
            .drawWithContent {
                drawContent()
                val f = currentFraction().coerceAtLeast(0f)
                val emerge = ((f - 0.08f) / 0.35f).coerceIn(0f, 1f)
                val depth = when {
                    refreshing -> 0.72f
                    settling -> 0.72f * (1f - settleProgress.value).coerceIn(0f, 1f)
                    else -> 0.66f * emerge
                }
                if (depth > 0.005f) {
                    val sweep = (wavePhase + if (!refreshing && !settling) f * 0.55f else 0f) % 1f
                    // Tilt gradient direction smoothly across passes so left/right and upper/lower sides alternate
                    val tilt = sin(sweep * twoPi) * 0.38f
                    val startY = size.height * (0.5f - tilt)
                    val endY = size.height * (0.5f + tilt)
                    val c0 = Color.Black.copy(alpha = (1f - depth * (0.5f - 0.5f * cos(twoPi * (0.00f - sweep)))).coerceIn(0.24f, 1f))
                    val c1 = Color.Black.copy(alpha = (1f - depth * (0.5f - 0.5f * cos(twoPi * (0.25f - sweep)))).coerceIn(0.24f, 1f))
                    val c2 = Color.Black.copy(alpha = (1f - depth * (0.5f - 0.5f * cos(twoPi * (0.50f - sweep)))).coerceIn(0.24f, 1f))
                    val c3 = Color.Black.copy(alpha = (1f - depth * (0.5f - 0.5f * cos(twoPi * (0.75f - sweep)))).coerceIn(0.24f, 1f))
                    val c4 = Color.Black.copy(alpha = (1f - depth * (0.5f - 0.5f * cos(twoPi * (1.00f - sweep)))).coerceIn(0.24f, 1f))
                    drawRect(
                        brush = Brush.linearGradient(
                            colors = listOf(c0, c1, c2, c3, c4),
                            start = Offset(0f, startY),
                            end = Offset(size.width, endY),
                        ),
                        blendMode = BlendMode.DstIn,
                    )
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painterResource(Res.drawable.ic_logo),
            contentDescription = stringResource(R.string.app_name),
            tint = logoTint,
            modifier = Modifier
                .height(HOME_TOP_LOGO_HEIGHT)
                .aspectRatio(HOME_LOGO_ASPECT),
        )
    }
}

private val HOME_TOP_LOGO_HEIGHT = 26.dp
private const val HOME_LOGO_ASPECT = 860f / 320f

/**
 * Minimalist X (Twitter)-style pull-to-refresh indicator drawn directly below
 * the bar's bottom edge with zero pill/circle container, zero dynamic shadow,
 * and zero per-frame allocations.
 *
 * - Pulling: thin circular progress stroke + crisp downward arrow rotating
 *   smoothly from 0° -> 180° with a bouncy overshoot snap and haptic bump at
 *   fraction >= 1f (re-armed below 0.85f).
 * - Refreshing: morphs into a sleek thin rotating open arc driven strictly in
 *   the draw pass.
 * - Completing (refreshing: true -> false): plays a ~240ms checkmark draw-in
 *   and scale-out pulse with a clean confirmation haptic, then unmounts.
 *
 * Laid out at zero height so the bar keeps its exact height and the indicator
 * overhangs the revealed top headroom without blocking touches.
 */
@Composable
private fun XRefreshIndicator(
    refreshing: Boolean,
    pullFraction: () -> Float,
    modifier: Modifier = Modifier,
) {
    val view = LocalView.current
    val currentFraction by rememberUpdatedState(pullFraction)
    val currentRefreshing by rememberUpdatedState(refreshing)

    val pulling by remember { derivedStateOf { currentFraction() > 0.10f } }
    var completing by remember { mutableStateOf(false) }
    var wasRefreshing by remember { mutableStateOf(refreshing) }

    // Elastic overshoot snap (0f -> 1f with bounce) on crossing >= 1f
    val thresholdSnap = remember { Animatable(0f) }
    // Smooth morph (0f = pull arrow, 1f = spinning arc)
    val refreshMorph = remember { Animatable(if (refreshing) 1f else 0f) }
    // Brief ~240ms completion checkmark + scale-out pulse (0f -> 1f)
    val completionProgress = remember { Animatable(0f) }
    // Draw-phase spinner angle read strictly inside Canvas (zero recompositions)
    var spinAngle by remember { mutableFloatStateOf(0f) }

    // 1. Threshold crossing detection, spring overshoot snap & threshold haptic
    LaunchedEffect(Unit) {
        var armed = true
        snapshotFlow { currentFraction() }.collect { f ->
            if (currentRefreshing) {
                armed = false
                if (thresholdSnap.targetValue != 1f) {
                    launch {
                        thresholdSnap.animateTo(
                            targetValue = 1f,
                            animationSpec = spring(
                                dampingRatio = Spring.DampingRatioNoBouncy,
                                stiffness = Spring.StiffnessMedium,
                            ),
                        )
                    }
                }
            } else {
                if (armed && f >= 1f) {
                    armed = false
                    performPullThresholdHaptic(view)
                    launch {
                        thresholdSnap.animateTo(
                            targetValue = 1f,
                            animationSpec = spring(
                                dampingRatio = Spring.DampingRatioMediumBouncy,
                                stiffness = Spring.StiffnessMedium,
                            ),
                        )
                    }
                } else if (!armed && f < 0.85f) {
                    armed = true
                    if (thresholdSnap.targetValue != 0f) {
                        launch {
                            thresholdSnap.animateTo(
                                targetValue = 0f,
                                animationSpec = spring(
                                    dampingRatio = Spring.DampingRatioNoBouncy,
                                    stiffness = Spring.StiffnessMediumLow,
                                ),
                            )
                        }
                    }
                }
            }
        }
    }

    // 2. Refresh trigger / completion transitions + confirmation haptics
    LaunchedEffect(refreshing) {
        if (refreshing) {
            completing = false
            completionProgress.snapTo(0f)
            if (!wasRefreshing) {
                performRefreshTriggerHaptic(view)
            }
            wasRefreshing = true
            refreshMorph.animateTo(1f, tween(durationMillis = 140, easing = FastOutSlowInEasing))
        } else if (wasRefreshing) {
            wasRefreshing = false
            completing = true
            performRefreshCompleteHaptic(view)
            completionProgress.snapTo(0f)
            completionProgress.animateTo(1f, tween(durationMillis = 240, easing = FastOutSlowInEasing))
            refreshMorph.snapTo(0f)
            thresholdSnap.snapTo(0f)
            completing = false
        } else {
            refreshMorph.snapTo(0f)
        }
    }

    // 3. Lightweight monotonic spinner clock while refreshing (zero recompositions)
    LaunchedEffect(refreshing) {
        if (!refreshing) return@LaunchedEffect
        var lastNanos = Long.MIN_VALUE
        while (true) {
            withFrameNanos { now ->
                if (lastNanos != Long.MIN_VALUE) {
                    val dt = ((now - lastNanos) / 1_000_000_000f).coerceIn(0f, 0.05f)
                    spinAngle = (spinAngle + dt * 420f) % 360f
                }
                lastNanos = now
            }
        }
    }

    if (!refreshing && !pulling && !completing) return

    val density = LocalDensity.current
    val strokePx = with(density) { 2.1.dp.toPx() }
    val trackStrokePx = with(density) { 1.6.dp.toPx() }
    val activeStroke = remember(strokePx) { Stroke(width = strokePx, cap = StrokeCap.Round) }
    val trackStroke = remember(trackStrokePx) { Stroke(width = trackStrokePx, cap = StrokeCap.Round) }

    val activeColor = MaterialTheme.colorScheme.onSurface
    val trackColor = activeColor.copy(alpha = 0.16f)

    Box(
        modifier = modifier
            .layout { measurable, constraints ->
                val placeable = measurable.measure(constraints.copy(minHeight = 0))
                layout(placeable.width, 0) { placeable.place(0, 0) }
            }
            .fillMaxWidth()
            .height(REFRESH_BAND_HEIGHT)
            .clipToBounds(),
        contentAlignment = Alignment.TopCenter,
    ) {
        Canvas(
            modifier = Modifier
                .size(REFRESH_GLYPH_SIZE)
                .graphicsLayer {
                    val f = if (completing) 1f else currentFraction().coerceAtLeast(0f)
                    val restPx = REFRESH_REST_Y.toPx()
                    val overshootPx = REFRESH_OVERSHOOT_Y.toPx()
                    val glyphPx = REFRESH_GLYPH_SIZE.toPx()

                    // Emerge smoothly after the initial touch dead-zone into the revealed pocket
                    val emerge = ((f - 0.10f) / 0.32f).coerceIn(0f, 1f)
                    val yOffset = if (f <= 1f) {
                        val eased = emerge * (1.12f - 0.12f * emerge)
                        -glyphPx * 0.55f + (restPx + glyphPx * 0.55f) * eased
                    } else {
                        val extra = f - 1f
                        restPx + overshootPx * (1f - 1f / (1f + extra * 0.75f))
                    }
                    translationY = yOffset

                    val comp = if (completing) completionProgress.value else 0f
                    val fadeOut = if (completing) {
                        1f - ((comp - 0.58f) / 0.42f).coerceIn(0f, 1f)
                    } else {
                        1f
                    }
                    alpha = ((if (refreshing || completing) 1f else emerge) * fadeOut)
                        .coerceIn(0f, 1f)

                    // Subtle elastic pop at threshold snap and scale-out on completion
                    val snapVal = thresholdSnap.value
                    val snapOvershoot = (snapVal - 1f).coerceAtLeast(0f)
                    val pullScale = if (!refreshing && !completing) {
                        0.72f + 0.28f * emerge + snapOvershoot * 0.45f
                    } else {
                        1f
                    }
                    val compScale = if (completing) {
                        val pop = if (comp < 0.35f) {
                            0.90f + (comp / 0.35f) * 0.18f
                        } else if (comp < 0.58f) {
                            1.08f - ((comp - 0.35f) / 0.23f) * 0.08f
                        } else {
                            1.0f - ((comp - 0.58f) / 0.42f) * 0.28f
                        }
                        pop
                    } else {
                        1f
                    }
                    val finalScale = pullScale * compScale
                    scaleX = finalScale
                    scaleY = finalScale
                },
        ) {
            val inset = strokePx * 1.25f
            val arcSize = Size(size.width - inset * 2f, size.height - inset * 2f)
            val arcTopLeft = Offset(inset, inset)
            val cx = size.width * 0.5f
            val cy = size.height * 0.5f
            val radius = arcSize.width * 0.5f

            if (completing) {
                val comp = completionProgress.value
                // Crisp full ring + progressive checkmark draw-in
                drawArc(
                    color = activeColor.copy(alpha = 0.26f),
                    startAngle = -90f,
                    sweepAngle = 360f,
                    useCenter = false,
                    topLeft = arcTopLeft,
                    size = arcSize,
                    style = trackStroke,
                )
                val ringSweep = (comp / 0.35f).coerceIn(0f, 1f) * 360f
                drawArc(
                    color = activeColor,
                    startAngle = -90f,
                    sweepAngle = ringSweep,
                    useCenter = false,
                    topLeft = arcTopLeft,
                    size = arcSize,
                    style = activeStroke,
                )

                // Two-segment checkmark (zero Path allocation)
                val checkT = ((comp - 0.10f) / 0.44f).coerceIn(0f, 1f)
                if (checkT > 0f) {
                    val p0 = Offset(cx - radius * 0.42f, cy + radius * 0.02f)
                    val p1 = Offset(cx - radius * 0.10f, cy + radius * 0.34f)
                    val p2 = Offset(cx + radius * 0.46f, cy - radius * 0.28f)

                    val leg1 = (checkT / 0.42f).coerceIn(0f, 1f)
                    val leg1End = Offset(
                        p0.x + (p1.x - p0.x) * leg1,
                        p0.y + (p1.y - p0.y) * leg1,
                    )
                    drawLine(
                        color = activeColor,
                        start = p0,
                        end = leg1End,
                        strokeWidth = strokePx,
                        cap = StrokeCap.Round,
                    )

                    if (checkT > 0.42f) {
                        val leg2 = ((checkT - 0.42f) / 0.58f).coerceIn(0f, 1f)
                        val leg2End = Offset(
                            p1.x + (p2.x - p1.x) * leg2,
                            p1.y + (p2.y - p1.y) * leg2,
                        )
                        drawLine(
                            color = activeColor,
                            start = p1,
                            end = leg2End,
                            strokeWidth = strokePx,
                            cap = StrokeCap.Round,
                        )
                    }
                }
                return@Canvas
            }

            val f = currentFraction().coerceAtLeast(0f)
            val morph = refreshMorph.value
            val clamped = f.coerceIn(0f, 1f)

            // Subtle circular track
            drawArc(
                color = trackColor,
                startAngle = -90f,
                sweepAngle = 360f,
                useCenter = false,
                topLeft = arcTopLeft,
                size = arcSize,
                style = trackStroke,
            )

            // Thin circular progress stroke -> morphs into rotating open arc while refreshing
            val pullSweep = (clamped * 300f).coerceIn(0f, 300f)
            val spinSweep = 250f + 35f * sin(spinAngle * (Math.PI.toFloat() / 180f))
            val sweep = pullSweep + (spinSweep - pullSweep) * morph
            val startAngle = -90f + morph * spinAngle + (1f - morph) * (f.coerceIn(0f, 1.8f) * 45f)

            if (sweep > 1f) {
                drawArc(
                    color = activeColor,
                    startAngle = startAngle,
                    sweepAngle = sweep,
                    useCenter = false,
                    topLeft = arcTopLeft,
                    size = arcSize,
                    style = activeStroke,
                )
            }

            // Crisp X-style arrow inside the ring: rotates 0° -> 180° with spring overshoot snap
            val arrowAlpha = (1f - morph * 1.4f).coerceIn(0f, 1f)
            if (arrowAlpha > 0.01f) {
                val baseRot = clamped.pow(1.35f) * 140f
                val snapRot = thresholdSnap.value * 40f
                val totalRot = baseRot + snapRot
                val arrowScale = 1f - morph * 0.35f
                val stemHalf = radius * 0.42f
                val wingX = radius * 0.30f
                val wingY = radius * 0.14f
                val arrowColor = activeColor.copy(alpha = arrowAlpha)

                rotate(degrees = totalRot, pivot = Offset(cx, cy)) {
                    scale(scale = arrowScale, pivot = Offset(cx, cy)) {
                        // Stem (pointing downward at 0°, upward at 180°)
                        drawLine(
                            color = arrowColor,
                            start = Offset(cx, cy - stemHalf),
                            end = Offset(cx, cy + stemHalf),
                            strokeWidth = strokePx,
                            cap = StrokeCap.Round,
                        )
                        // Left chevron wing
                        drawLine(
                            color = arrowColor,
                            start = Offset(cx - wingX, cy + wingY),
                            end = Offset(cx, cy + stemHalf),
                            strokeWidth = strokePx,
                            cap = StrokeCap.Round,
                        )
                        // Right chevron wing
                        drawLine(
                            color = arrowColor,
                            start = Offset(cx + wingX, cy + wingY),
                            end = Offset(cx, cy + stemHalf),
                            strokeWidth = strokePx,
                            cap = StrokeCap.Round,
                        )
                    }
                }
            }
        }
    }
}

private fun performPullThresholdHaptic(view: View) {
    val constant = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE ->
            HapticFeedbackConstants.GESTURE_THRESHOLD_ACTIVATE
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R ->
            HapticFeedbackConstants.GESTURE_START
        else ->
            HapticFeedbackConstants.CLOCK_TICK
    }
    view.performHapticFeedback(constant)
}

private fun performRefreshTriggerHaptic(view: View) {
    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
}

private fun performRefreshCompleteHaptic(view: View) {
    val constant = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        HapticFeedbackConstants.CONFIRM
    } else {
        HapticFeedbackConstants.KEYBOARD_TAP
    }
    view.performHapticFeedback(constant)
}

private val REFRESH_GLYPH_SIZE = 28.dp
private val REFRESH_REST_Y = 14.dp
private val REFRESH_OVERSHOOT_Y = 18.dp
private val REFRESH_BAND_HEIGHT = 76.dp

/**
 * The floating top controls' height — the back circle and the actions pill
 * alike — and each action's slot in the pill: Apple's 44pt.
 */
private val TOP_CONTROL_SIZE = 44.dp

/**
 * Between two actions in the pill, and from each end to the action there,
 * measured off Apple Music's share-and-more pill: 101pt wide, its glyphs
 * centred 23.4pt in from the ends and 54pt apart.
 */
private val ACTION_GAP = 10.dp
private val ACTION_EDGE_INSET = 1.5.dp

/**
 * The account photo's diameter.
 *
 * Smaller than an icon's 24dp box: a filled circle carries more weight than a
 * glyph does, and at 24 it sat heavier in the bar than the wordmark opposite it.
 */
private val AVATAR_SIZE = 28.dp
