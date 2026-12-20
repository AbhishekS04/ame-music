package com.abhishek.ame.music.ui.components

import androidx.compose.animation.Crossfade
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.abhishek.ame.music.data.model.ROW_ART_PX
import com.abhishek.ame.music.data.model.Song
import com.abhishek.ame.music.data.model.artworkAt
import com.abhishek.ame.music.sharedui.resources.Res
import com.abhishek.ame.music.sharedui.resources.ic_player_next
import com.abhishek.ame.music.sharedui.resources.pause
import com.abhishek.ame.music.sharedui.resources.play
import com.abhishek.ame.music.sharedui.resources.widget_next
import com.abhishek.ame.music.ui.haptics.Haptic
import com.abhishek.ame.music.ui.haptics.rememberHaptics
import com.abhishek.ame.music.ui.player.PlayerDock
import com.abhishek.ame.music.ui.player.PlayerPlatform
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.materials.ExperimentalHazeMaterialsApi
import dev.chrisbanes.haze.materials.HazeMaterials
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import kotlin.math.abs
import kotlin.math.sqrt

/*
 * Moved here from app/ui/components/MiniPlayer.kt.
 *
 * It was one of the two components that made the phone look like itself, and it
 * was only ever blocked from sharing by four things, all of which turned out to
 * need nothing Android: two string resources (they already exist in this
 * module's composeResources), the haptics (this module has a JVM no-op), the
 * music-video surface (now a host call, as the glass bar already reads it), and
 * the artwork lookup (also a host call). Nothing else changed — the geometry,
 * easing and gesture constants below are the phone's own.
 */

/**
 * The transport buttons' touch target. Material's default 48dp is what a bar
 * this slim is really made of, so it sets the height on its own.
 */
private val GLYPH_SLOT = 40.dp

private val GLYPH_SIZE = 26.dp

/** The spinner that stands in for the play glyph, kept in proportion to it. */
private val SPINNER_SIZE = 20.dp

/**
 * The gap between the two transport controls.
 *
 * Material asks for at least 8dp between adjacent touch targets, and these had
 * none: two [GLYPH_SLOT] boxes sharing an edge, so the boundary between "pause"
 * and "skip" was a line with nothing either side of it. What space there looked
 * to be was only the margin each glyph keeps inside its own slot, and a thumb
 * lands on a target's edge far more often than it lands on a glyph's.
 *
 * Taken from the title's width rather than the bar's height, so nothing above
 * or below it moves.
 */
private val TRANSPORT_GAP = 8.dp

/**
 * Vertical padding, which with the 40dp artwork sets the bar's height at 56dp
 * and so its pill radius at 28.
 */
private val ROW_PADDING_VERTICAL = 4.dp

/**
 * Horizontal padding, deliberately larger than the vertical.
 *
 * A pill's ends are semicircles, so the edge nearest the artwork is not the
 * one beside it but the one curving away above and below it. At the artwork's
 * top corner that edge has already come 8.4dp in from the left — level with
 * where square corners would have put the whole side. Padding the ends by the
 * vertical figure would leave the artwork touching the curve; 12 clears it
 * with room, and reads as centred rather than jammed into the round.
 */
private val ROW_PADDING_HORIZONTAL = 12.dp

/**
 * The artwork's corner, on the 8dp every other thumbnail in the app carries.
 *
 * It used to be 7, picked so the bar's corner could sit concentric with it.
 * A pill has no corner to be concentric with — its radius is whatever half the
 * height happens to be — so that constraint is gone and the artwork can go
 * back to matching [SongRow].
 */
private val ART_CORNER = 7.dp

/** Distance that makes a horizontal drag an intentional track change. */
private val TRACK_SWIPE_THRESHOLD = 72.dp

/**
 * How much further a drag may go sideways than up and still be a pull. A
 * thumb swiping up from the bottom of the screen travels on an arc, and judged
 * level, 1:1, a good share of real pulls came out sideways — too short to skip
 * a track, so they did nothing at all. Steeper than about 34 degrees above
 * level is a pull.
 */
private const val PULL_BIAS = 1.5f

/**
 * The finger distance over which the bar's own rise slows to about half its
 * starting rate. It is the player that follows the finger; the bar gives a
 * little and then less, so the pull visibly takes hold of something before
 * the player has come up over it.
 */
private val PULL_LIFT_EASE = 72.dp

/** The bar's rise per pixel of finger as a pull starts. */
private const val PULL_LIFT_RATE = 0.5f

/**
 * How far the bar rises for [pulled] pixels of finger: [PULL_LIFT_RATE] of the
 * finger to begin with, slowing the further it goes — a rubber band with no
 * end to it, so the bar keeps creeping up for as long as the finger does
 * rather than meeting a ceiling. Its rate is RATE / sqrt(1 + pulled / ease).
 */
private fun pullLift(pulled: Float, ease: Float): Float =
    if (pulled <= 0f || ease <= 0f) {
        0f
    } else {
        PULL_LIFT_RATE * 2f * ease * (sqrt(1f + pulled / ease) - 1f)
    }

/**
 * Pulling the mini player up into the full player, the way the full player is
 * pulled back down into it: the player follows the finger the whole way, and
 * on release carries on to whichever end the gesture meant — open for a flick
 * upwards or for most of the way up, closed for anything less.
 *
 * Implemented by the host, which owns the player's sheet.
 */
interface MiniPlayerPull {
    /** The finger moved this far, in pixels — negative is upwards. */
    fun drag(delta: Float)

    /** The finger lifted, moving this fast in pixels a second. */
    fun release(velocity: Float)
}

/**
 * Both of the bar's drags, for both mini-player materials: sideways through
 * the queue — a left swipe advances, a right one goes back, matching the full
 * player's artwork — and up into the player through [pull].
 *
 * One detector rather than one per axis, so a gesture is decided once, by the
 * way it is heading as it passes the touch slop. Two detectors raced each
 * other to their own axis's slop, and the sideways one was asked first — see
 * [PULL_BIAS] for what that did to pulls. The tap to expand is left to the
 * clickable, and is cancelled by this consuming the drag, as it was before.
 *
 * Under a pull the bar itself rises with it, less and less ([pullLift]), so this goes
 * where the bar's own transforms start: the finger is read outside that lift,
 * so a rising bar doesn't take distance off the finger it is following.
 *
 * Track swipes wait until the finger lifts, so one long gesture never skips
 * more than one item.
 */
@Composable
fun Modifier.miniPlayerGestures(
    pull: MiniPlayerPull?,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    /** Listening in a party whose host holds the controls. Swipes say so instead of skipping. */
    locked: Boolean = false,
    onBlocked: () -> Unit = {},
): Modifier {
    // Playback state updates can recompose the bar while a finger is down.
    // Keep the gesture coroutine alive through those updates while still
    // dispatching to the latest controller callbacks when the drag finishes.
    val currentPull by rememberUpdatedState(pull)
    val currentOnNext by rememberUpdatedState(onNext)
    val currentOnPrevious by rememberUpdatedState(onPrevious)
    val currentLocked by rememberUpdatedState(locked)
    val currentOnBlocked by rememberUpdatedState(onBlocked)
    val scope = rememberCoroutineScope()
    // Read at draw only, in the layer below: a pull moves the bar without
    // recomposing it.
    val lift = remember { mutableFloatStateOf(0f) }
    val settle = remember { arrayOfNulls<Job>(1) }
    return pointerInput(Unit) {
        val trackThreshold = TRACK_SWIPE_THRESHOLD.toPx()
        val liftEase = PULL_LIFT_EASE.toPx()
        val maxVelocity = viewConfiguration.maximumFlingVelocity
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val pointer = down.id
            // Up to the slop: which way this is heading, or nothing at all.
            var start: PointerInputChange? = null
            var vertical = false
            while (start == null) {
                val change = awaitPointerEvent().changes.firstOrNull { it.id == pointer }
                    ?: return@awaitEachGesture
                // Lifted inside the slop is a tap, and the tap is the clickable's.
                if (!change.pressed || change.isConsumed) return@awaitEachGesture
                val moved = change.position - down.position
                if (moved.getDistance() < viewConfiguration.touchSlop) continue
                vertical = moved.y < 0f && abs(moved.x) < -moved.y * PULL_BIAS
                // Downwards has nothing to do on the bar, and nor has a pull
                // with no player to pull: left as they always were, a drag that
                // ends inside the bar still counts as its tap.
                if (!vertical && abs(moved.x) < abs(moved.y)) return@awaitEachGesture
                if (vertical && currentPull == null) return@awaitEachGesture
                change.consume()
                start = change
            }
            val slopped = start ?: return@awaitEachGesture

            if (!vertical) {
                var dragged = slopped.position.x - down.position.x
                // Read before consuming: a consumed change reports no movement.
                val finished = drag(pointer) { change ->
                    dragged += change.positionChange().x
                    change.consume()
                }
                if (!finished) return@awaitEachGesture
                val crossed = dragged <= -trackThreshold || dragged >= trackThreshold
                when {
                    currentLocked -> if (crossed) currentOnBlocked()
                    dragged <= -trackThreshold -> currentOnNext()
                    dragged >= trackThreshold -> currentOnPrevious()
                }
                return@awaitEachGesture
            }

            val target = currentPull ?: return@awaitEachGesture
            settle[0]?.cancel()
            val tracker = VelocityTracker()
            tracker.addPointerInputChange(down)
            tracker.addPointerInputChange(slopped)
            // The player gets all of it from the touch down, slop included, so
            // it starts out level with the finger. The bar starts from here,
            // from nothing: lifted by the slop as well, it jumped a few pixels
            // in one frame before it began to follow.
            target.drag(slopped.position.y - down.position.y)
            var pulled = 0f
            val finished = drag(pointer) { change ->
                val delta = change.positionChange().y
                change.consume()
                tracker.addPointerInputChange(change)
                pulled -= delta
                target.drag(delta)
                lift.floatValue = pullLift(pulled, liftEase)
            }
            target.release(
                if (finished) tracker.calculateVelocity().y.coerceIn(-maxVelocity, maxVelocity) else 0f,
            )
            // Let go, the bar springs home: under the player on its way up, or
            // in full view if the pull fell short and the player went back.
            val from = lift.floatValue
            settle[0] = scope.launch {
                animate(
                    initialValue = from,
                    targetValue = 0f,
                    animationSpec = spring(
                        dampingRatio = 0.65f,
                        stiffness = Spring.StiffnessMediumLow,
                    ),
                ) { value, _ -> lift.floatValue = value }
            }
        }
    }.graphicsLayer { translationY = -lift.floatValue }
}

/**
 * The mini player's cover as one end of the player opening and closing — see
 * [PlayerDock]. Shared by both mini-player materials.
 *
 * Reports where it is on being placed, and nothing more: the coordinates are
 * the same object for as long as the cover is on screen, and the player turns
 * them into a position only on the frames it is actually flying to them, so a
 * bar folding and unfolding on every scroll pays nothing for this.
 *
 * Stands aside while the player's own artwork is on its way to or from here.
 * Read at draw, off the sheet's offset — a layer property per frame of the
 * sheet's travel, never a recomposition of the bar.
 */
@Composable
fun Modifier.playerDockArt(dock: PlayerDock?, corner: Dp): Modifier {
    if (dock == null) return this
    val placed = remember { arrayOfNulls<LayoutCoordinates>(1) }
    DisposableEffect(dock) {
        onDispose { placed[0]?.let(dock::releaseMiniArt) }
    }
    return this
        .onPlaced { coordinates ->
            placed[0] = coordinates
            dock.reportMiniArt(coordinates, corner)
        }
        .graphicsLayer { alpha = if (dock.coversMiniArt) 0f else 1f }
}

/** The mini player's cover for a music video: 16:9 at the cover's 40dp height. */
private val VIDEO_ART_WIDTH = 60.dp

/**
 * The skip glyph's size, from the phone's own copy. Sized against the play
 * glyph beside it the way the full player sizes it against its own play
 * button — about half as wide again and two thirds as tall.
 */
private val NEXT_GLYPH_SIZE = 25.dp

/** Frosted mini player that rides just above the floating tab bar. */
@OptIn(ExperimentalHazeMaterialsApi::class)
@Composable
fun MiniPlayer(
    song: Song,
    isPlaying: Boolean,
    isLoading: Boolean,
    hazeState: HazeState,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onExpand: () -> Unit,
    /** @see com.abhishek.ame.music.data.listentogether.ListenTogether.State.controlsLocked */
    controlsLocked: Boolean = false,
    onBlockedControl: () -> Unit = {},
    /** Where the player's artwork lands when it closes into this bar. */
    dock: PlayerDock? = null,
    /** Dragging the bar up into the player. */
    pull: MiniPlayerPull? = null,
    modifier: Modifier = Modifier,
) {
    val reduceDynamicBlur by PlayerPlatform.host.settings.reduceDynamicBlur.collectAsStateWithLifecycle()
    val musicFirst by PlayerPlatform.host.settings.musicFirst.collectAsStateWithLifecycle()
    val explicitVideos by PlayerPlatform.host.explicitVideos.collectAsStateWithLifecycle()
    val isExplicitVideo = explicitVideos.contains(song.videoId)
    val showAsVideo = song.isVideo && (!musicFirst || isExplicitVideo)
    val haptics = rememberHaptics()
    // percent rather than a dp figure, so the corner stays exactly half the
    // height if the row's contents ever change it — which is what keeps a pill
    // a pill instead of a rounded rectangle. Same idiom as [FloatingBottomBar]
    // directly below it, so the two shapes are the same family.
    val shape = RoundedCornerShape(percent = 50)
    Box(
        modifier = modifier
            .padding(horizontal = BAR_GUTTER)
            // Ahead of the surface, so a pull lifts the whole of it, frost and all.
            .miniPlayerGestures(
                pull = pull,
                onNext = {
                    haptics.play(Haptic.SkipNext)
                    onNext()
                },
                onPrevious = {
                    haptics.play(Haptic.SkipPrevious)
                    onPrevious()
                },
                locked = controlsLocked,
                onBlocked = onBlockedControl,
            )
            .clip(shape)
            .then(
                if (reduceDynamicBlur) {
                    Modifier.background(MaterialTheme.colorScheme.surface)
                } else {
                    Modifier.optimizedHazeEffect(
                        state = hazeState,
                        style = HazeMaterials.thin(MaterialTheme.colorScheme.surface),
                    )
                },
            )
            .border(0.5.dp, Color.White.copy(alpha = 0.10f), shape)
            // Deliberately silent: the whole bar is the target, so it catches
            // stray taps meant for the page behind it, and the sheet rising is
            // its own confirmation. The glyphs on it still buzz.
            .clickable(onClick = onExpand),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    horizontal = ROW_PADDING_HORIZONTAL,
                    vertical = ROW_PADDING_VERTICAL,
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // A music video plays here at its own 16:9, as the web player's
            // mini player does, rather than cropped into the square cover.
            val artWidth by animateDpAsState(
                targetValue = if (showAsVideo) VIDEO_ART_WIDTH else 34.dp,
                label = "miniArtWidth",
            )
            Box(
                modifier = Modifier
                    .size(width = artWidth, height = 34.dp)
                    .playerDockArt(dock, ART_CORNER)
                    .clip(RoundedCornerShape(ART_CORNER))
                    .thumbnailBorder(RoundedCornerShape(ART_CORNER))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
            ) {
                AsyncImage(
                    model = PlayerPlatform.host.rememberRemoteArtworkUrl(song)?.artworkAt(ROW_ART_PX),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
                // A music video keeps playing in the cover's place, cropped to
                // it, as the web player's mini player does — the full player,
                // when it is up, takes the picture over.
                if (showAsVideo) {
                    PlayerPlatform.host.MusicVideo(
                        videoId = song.videoId,
                        fit = false,
                        onRenderedChanged = {},
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                // The badge in the artist line's colour and a long line faded
                // out at its end, as on the glass bar's mini player.
                ExplicitSongTitle(
                    song = song,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                    badgeColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    fadeOverflow = true,
                )
                FadingLine(
                    text = song.artist,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            val playMotion = rememberTransportMotion()
            PlayPauseSlot(
                isPlaying = isPlaying,
                isLoading = isLoading,
                spinnerSlotSize = GLYPH_SLOT,
                spinnerSize = SPINNER_SIZE,
                spinnerStrokeWidth = 2.dp,
                spinnerColor = MaterialTheme.colorScheme.onBackground,
            ) { playing ->
                IconButton(
                    onClick = {
                        haptics.play(if (playing) Haptic.Pause else Haptic.Resume)
                        playMotion.trigger()
                        onPlayPause()
                    },
                    interactionSource = playMotion.interactionSource,
                    modifier = Modifier.size(GLYPH_SLOT),
                ) {
                    PlayPauseMorph(isPlaying = playing) { shownPlaying ->
                        Icon(
                            imageVector = if (shownPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = stringResource(if (shownPlaying) Res.string.pause else Res.string.play),
                            tint = MaterialTheme.colorScheme.onBackground,
                            modifier = playMotion.applyTo(Modifier.size(GLYPH_SIZE)),
                        )
                    }
                }
            }
            Spacer(Modifier.width(TRANSPORT_GAP))
            // Faded and inert rather than removed while the host holds the
            // controls, so the bar keeps its shape — see [controlsLocked].
            val nextMotion = rememberTransportMotion(
                nudgeDirection = 1f,
                heightScale = 0.85f,
            )
            IconButton(
                onClick = {
                    haptics.play(Haptic.SkipNext)
                    nextMotion.trigger()
                    onNext()
                },
                interactionSource = nextMotion.interactionSource,
                enabled = !controlsLocked,
                modifier = Modifier.size(GLYPH_SLOT),
            ) {
                MiniPlayerNextGlyph(
                    tint = MaterialTheme.colorScheme.onBackground
                        .copy(alpha = if (controlsLocked) 0.3f else 1f),
                    motion = nextMotion,
                )
            }
        }
    }
}

/**
 * Coordinates crisp press-scale feedback and directional tap-nudge motion for
 * transport controls (play/pause, next, previous) inside [graphicsLayer] so
 * no frame triggers extra recompositions.
 */
class TransportMotionState internal constructor(
    val interactionSource: MutableInteractionSource,
    private val scaleState: androidx.compose.runtime.State<Float>,
    private val heightScale: Float,
    private val nudgePx: Animatable<Float, *>,
    private val nudgeDistancePx: Float,
    private val nudgeDirection: Float,
    private val scope: CoroutineScope,
) {
    private var nudgeJob: kotlinx.coroutines.Job? = null

    fun trigger() {
        if (nudgeDirection == 0f || nudgeDistancePx <= 0f) return
        nudgeJob?.cancel()
        nudgeJob = scope.launch {
            nudgePx.snapTo(0f)
            nudgePx.animateTo(
                targetValue = nudgeDirection * nudgeDistancePx,
                animationSpec = tween(durationMillis = 85, easing = FastOutSlowInEasing),
            )
            nudgePx.animateTo(
                targetValue = 0f,
                animationSpec = spring(
                    dampingRatio = 0.80f,
                    stiffness = Spring.StiffnessMediumLow,
                ),
            )
        }
    }

    fun applyTo(modifier: Modifier = Modifier, includeHeightScale: Boolean = true): Modifier =
        modifier.graphicsLayer {
            val press = scaleState.value
            scaleX = press
            scaleY = if (includeHeightScale) press * heightScale else press
            translationX = nudgePx.value
        }
}

@Composable
fun rememberTransportMotion(
    nudgeDirection: Float = 0f,
    nudgeDistance: Dp = 3.5.dp,
    heightScale: Float = 1f,
): TransportMotionState {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scaleState = animateFloatAsState(
        targetValue = if (pressed) 0.90f else 1f,
        animationSpec = spring(
            dampingRatio = 0.85f,
            stiffness = Spring.StiffnessMediumLow,
        ),
        label = "transportPressScale",
    )
    val nudgePx = remember { Animatable(0f) }
    val nudgeDistancePx = with(LocalDensity.current) { nudgeDistance.toPx() }
    val scope = rememberCoroutineScope()
    return remember(interactionSource, heightScale, nudgeDistancePx, nudgeDirection) {
        TransportMotionState(
            interactionSource = interactionSource,
            scaleState = scaleState,
            heightScale = heightScale,
            nudgePx = nudgePx,
            nudgeDistancePx = nudgeDistancePx,
            nudgeDirection = nudgeDirection,
            scope = scope,
        )
    }
}

/**
 * Only shows the buffering spinner if loading persists for > 450ms (e.g. slow stream resolve),
 * preventing brief play/pause clicks or fast track skips from flashing a loader.
 */
@Composable
fun PlayPauseSlot(
    isPlaying: Boolean,
    isLoading: Boolean,
    spinnerSlotSize: Dp,
    spinnerSize: Dp,
    spinnerStrokeWidth: Dp,
    spinnerColor: Color,
    content: @Composable (Boolean) -> Unit,
) {
    var showSpinner by remember { mutableStateOf(false) }
    LaunchedEffect(isLoading, isPlaying) {
        if (isLoading && !isPlaying) {
            delay(450L)
            showSpinner = true
        } else {
            showSpinner = false
        }
    }
    Crossfade(
        targetState = showSpinner,
        animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing),
        label = "playPauseSpinnerCrossfade",
    ) { spinning ->
        if (spinning) {
            Box(Modifier.size(spinnerSlotSize), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(
                    color = spinnerColor,
                    strokeWidth = spinnerStrokeWidth,
                    modifier = Modifier.size(spinnerSize),
                )
            }
        } else {
            content(isPlaying)
        }
    }
}

/** Soft, subtle scale + crossfade morph when toggling between Play and Pause. */
@Composable
fun PlayPauseMorph(
    isPlaying: Boolean,
    content: @Composable (Boolean) -> Unit,
) {
    AnimatedContent(
        targetState = isPlaying,
        transitionSpec = {
            (scaleIn(
                initialScale = 0.88f,
                animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing),
            ) + fadeIn(animationSpec = tween(durationMillis = 190, easing = FastOutSlowInEasing))) togetherWith (
                scaleOut(
                    targetScale = 0.88f,
                    animationSpec = tween(durationMillis = 150, easing = FastOutSlowInEasing),
                ) + fadeOut(animationSpec = tween(durationMillis = 150, easing = FastOutSlowInEasing))
            ) using SizeTransform(clip = false)
        },
        label = "playPauseMorph",
    ) { playing ->
        content(playing)
    }
}

/**
 * The full player's skip-forward glyph, at the mini player's scale.
 *
 * Sized against the play glyph beside it the way the full player sizes it
 * against its own play button — about half as wide again and two thirds as
 * tall — and squashed by the same 0.85, so the two players' next buttons
 * read as one glyph at two sizes. Shared with the glass bar's docked player.
 */
@Composable
fun MiniPlayerNextGlyph(
    tint: Color,
    motion: TransportMotionState? = null,
) {
    Icon(
        painter = painterResource(Res.drawable.ic_player_next),
        contentDescription = stringResource(Res.string.widget_next),
        tint = tint,
        modifier = if (motion != null) {
            motion.applyTo(Modifier.size(NEXT_GLYPH_SIZE))
        } else {
            Modifier
                .size(NEXT_GLYPH_SIZE)
                .graphicsLayer { scaleY = 0.85f }
        },
    )
}
