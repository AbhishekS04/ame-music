package com.abhishek.ame.music.ui.components

import android.provider.Settings
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlin.math.roundToInt

data class RailTocItem(
    val id: String,
    val label: String,
    val depth: Int = 0,
)

private val RAIL_X = 5.dp
private val LABEL_GAP = 14.dp
internal val RAIL_TURN_SLACK = 2.dp
internal val RAIL_PLANE_HOLE = 4.dp
internal val RAIL_NODE_HOLE = 4.dp
internal val RAIL_PLANE_SIZE = 16.dp

// React Motion { stiffness: 140, damping: 26, mass: 0.6 } converted to mass = 1:
// k' = k / m = 233.33f, dampingRatio = c / (2 * sqrt(k * m)) ≈ 1.42f
internal val RAIL_TRAVEL_SPRING = spring<Float>(
    dampingRatio = 1.42f,
    stiffness = 233.33f,
)

// React Motion { stiffness: 260, damping: 30, mass: 1 }:
// dampingRatio = 30 / (2 * sqrt(260)) ≈ 0.93f
internal val RAIL_TURN_SPRING = spring<Float>(
    dampingRatio = 0.93f,
    stiffness = 260f,
)

@Stable
class RailTocState(
    val scrollState: ScrollState,
) {
    internal var viewportHeight by mutableFloatStateOf(0f)
    internal var viewportRootY by mutableFloatStateOf(Float.NaN)
    internal var pinnedIndex by mutableStateOf<Int?>(null)

    private val sectionSamples = mutableStateMapOf<String, Pair<Float, Int>>()

    internal fun registerSectionRootY(id: String, rootY: Float) {
        sectionSamples[id] = rootY to scrollState.value
    }

    internal fun getSectionContentY(id: String): Float? {
        if (viewportRootY.isNaN()) return null
        val (rootY, scrollAtMeasure) = sectionSamples[id] ?: return null
        return (rootY - viewportRootY) + scrollAtMeasure
    }
}

@Composable
fun rememberRailTocState(
    scrollState: ScrollState = rememberScrollState(),
): RailTocState = remember(scrollState) { RailTocState(scrollState) }

/** Tracks the viewport bounds for an externally scrolled container sharing [state]. */
fun Modifier.railTocViewport(state: RailTocState): Modifier = this
    .onGloballyPositioned { coords ->
        state.viewportHeight = coords.size.height.toFloat()
        state.viewportRootY = coords.positionInRoot().y
    }

/**
 * Attach to the scrollable content container instead of plain `Modifier.verticalScroll`.
 */
fun Modifier.railTocScrollContainer(state: RailTocState): Modifier = this
    .railTocViewport(state)
    .verticalScroll(state.scrollState)

/**
 * Attach to each heading/section composable whose `id` matches a [RailTocItem].
 */
fun Modifier.railTocSection(state: RailTocState, id: String): Modifier =
    this.onGloballyPositioned { coords ->
        state.registerSectionRootY(id, coords.positionInRoot().y)
    }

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

internal class PolylinePath(
    val nodes: List<Offset>,
    val points: List<Offset>,
    val cumLengths: FloatArray,
    val nodeLengths: FloatArray,
    val fullPath: Path,
) {
    val totalLength: Float get() = cumLengths.lastOrNull() ?: 0f

    fun pointAt(distance: Float): Offset {
        if (points.isEmpty()) return Offset.Zero
        val d = distance.coerceIn(0f, totalLength)
        if (d <= 0f) return points.first()
        if (d >= totalLength) return points.last()
        for (i in 1 until cumLengths.size) {
            if (cumLengths[i] >= d) {
                val segLen = cumLengths[i] - cumLengths[i - 1]
                val t = if (segLen > 0f) (d - cumLengths[i - 1]) / segLen else 0f
                val p0 = points[i - 1]
                val p1 = points[i]
                return Offset(p0.x + (p1.x - p0.x) * t, p0.y + (p1.y - p0.y) * t)
            }
        }
        return points.last()
    }

    fun writeSubPath(distance: Float, outPath: Path) {
        outPath.reset()
        if (points.isEmpty()) return
        val d = distance.coerceIn(0f, totalLength)
        outPath.moveTo(points[0].x, points[0].y)
        if (d <= 0f) return
        for (i in 1 until points.size) {
            if (cumLengths[i] < d) {
                outPath.lineTo(points[i].x, points[i].y)
            } else {
                val segLen = cumLengths[i] - cumLengths[i - 1]
                val t = if (segLen > 0f) (d - cumLengths[i - 1]) / segLen else 0f
                val p0 = points[i - 1]
                val p1 = points[i]
                outPath.lineTo(p0.x + (p1.x - p0.x) * t, p0.y + (p1.y - p0.y) * t)
                break
            }
        }
    }

    companion object {
        fun fromNodes(nodes: List<Offset>): PolylinePath {
            if (nodes.isEmpty()) {
                return PolylinePath(emptyList(), emptyList(), FloatArray(0), FloatArray(0), Path())
            }
            val pts = mutableListOf(Offset(nodes[0].x, 0f), nodes[0])
            val nodePointIndices = IntArray(nodes.size)
            nodePointIndices[0] = 1
            for (i in 1 until nodes.size) {
                val from = nodes[i - 1]
                val to = nodes[i]
                if (from.x != to.x) {
                    val bend = (to.y - from.y) * 0.3f
                    pts.add(Offset(from.x, from.y + bend))
                    pts.add(Offset(to.x, to.y - bend))
                }
                nodePointIndices[i] = pts.size
                pts.add(to)
            }
            val cum = FloatArray(pts.size)
            for (i in 1 until pts.size) {
                cum[i] = cum[i - 1] + hypot(pts[i].x - pts[i - 1].x, pts[i].y - pts[i - 1].y)
            }
            val nodeLens = FloatArray(nodes.size) { cum[nodePointIndices[it]] }
            val path = Path().apply {
                moveTo(pts[0].x, pts[0].y)
                for (i in 1 until pts.size) lineTo(pts[i].x, pts[i].y)
            }
            return PolylinePath(nodes, pts, cum, nodeLens, path)
        }
    }
}

/** Shared canvas renderer for the masked polyline rail, node dots, and rotated paper plane. */
internal fun DrawScope.drawRailTocOverlay(
    geom: PolylinePath,
    currentDist: Float,
    headingDeg: Float,
    reached: Int,
    foregroundColor: Color,
    railColor: Color,
    layerPaint: Paint,
    filledSubPath: Path,
    planePath: Path,
    nodeHolePx: Float,
    planeHolePx: Float,
    planeSizePx: Float,
) {
    val clampedDist = currentDist.coerceIn(0f, geom.totalLength)
    val planePos = geom.pointAt(clampedDist)
    val pad = 8.dp.toPx()
    val layerRect = Rect(-pad, -pad, size.width + pad, size.height + pad)
    val strokePx = 1.25.dp.toPx()

    // Layer 1: Dashed background rail + filled rail, masked by top fade, node holes & plane hole
    drawIntoCanvas { canvas ->
        canvas.saveLayer(layerRect, layerPaint)

        drawPath(
            path = geom.fullPath,
            color = foregroundColor.copy(alpha = 0.25f),
            style = Stroke(
                width = strokePx,
                cap = StrokeCap.Round,
                join = StrokeJoin.Round,
                pathEffect = PathEffect.dashPathEffect(
                    floatArrayOf(2.dp.toPx(), 5.dp.toPx()),
                ),
            ),
        )

        geom.writeSubPath(clampedDist, filledSubPath)
        drawPath(
            path = filledSubPath,
            color = railColor,
            style = Stroke(
                width = strokePx,
                join = StrokeJoin.Round,
            ),
        )

        val fadeEnd = (geom.nodes[0].y - 4.dp.toPx()).coerceAtLeast(1f)
        drawRect(
            brush = Brush.verticalGradient(
                0f to Color.Transparent,
                1f to Color.White,
                startY = 0f,
                endY = fadeEnd,
                tileMode = TileMode.Clamp,
            ),
            topLeft = Offset(-pad, -pad),
            size = Size(size.width + pad * 2, size.height + pad * 2),
            blendMode = BlendMode.DstIn,
        )

        geom.nodes.forEach { node ->
            drawCircle(
                color = Color.Transparent,
                radius = nodeHolePx,
                center = node,
                blendMode = BlendMode.Clear,
            )
        }
        drawCircle(
            color = Color.Transparent,
            radius = planeHolePx,
            center = planePos,
            blendMode = BlendMode.Clear,
        )

        canvas.restore()
    }

    // Layer 2: Node dots, masked only by the plane hole
    drawIntoCanvas { canvas ->
        canvas.saveLayer(layerRect, layerPaint)

        geom.nodes.forEachIndexed { i, node ->
            val covered = i < reached
            if (covered) {
                drawCircle(
                    color = railColor,
                    radius = 3.dp.toPx(),
                    center = node,
                )
                drawCircle(
                    color = railColor,
                    radius = 3.dp.toPx(),
                    center = node,
                    style = Stroke(width = strokePx),
                )
            } else {
                drawCircle(
                    color = foregroundColor.copy(alpha = 0.30f),
                    radius = 3.25.dp.toPx(),
                    center = node,
                    style = Stroke(width = strokePx),
                )
            }
        }

        drawCircle(
            color = Color.Transparent,
            radius = planeHolePx,
            center = planePos,
            blendMode = BlendMode.Clear,
        )

        canvas.restore()
    }

    // Layer 3: Paper plane rotated along path tangent
    val planeStrokePx = 1.5f * (planeSizePx / 24f)
    withTransform({
        translate(left = planePos.x, top = planePos.y)
        rotate(degrees = headingDeg, pivot = Offset.Zero)
    }) {
        drawPath(
            path = planePath,
            color = Color.Black.copy(alpha = 0.22f),
            style = Stroke(
                width = planeStrokePx + 1.5.dp.toPx(),
                join = StrokeJoin.Round,
            ),
        )
        drawPath(
            path = planePath,
            color = foregroundColor,
        )
        drawPath(
            path = planePath,
            color = foregroundColor,
            style = Stroke(
                width = planeStrokePx,
                join = StrokeJoin.Round,
            ),
        )
    }
}

internal fun buildPlanePath(planeSizePx: Float): Path {
    val s = planeSizePx / 24f
    // M12 2 L20.5 21 L12 17.5 L3.5 21 Z centered at (0, 0)
    return Path().apply {
        moveTo(0f, -10f * s)
        lineTo(8.5f * s, 9f * s)
        lineTo(0f, 5.5f * s)
        lineTo(-8.5f * s, 9f * s)
        close()
    }
}

@Composable
fun RailToc(
    items: List<RailTocItem>,
    state: RailTocState,
    modifier: Modifier = Modifier,
    offset: Dp = 96.dp,
    indent: Dp = 14.dp,
    title: String = "On this page",
    foregroundColor: Color = MaterialTheme.colorScheme.onSurface,
    backgroundColor: Color = MaterialTheme.colorScheme.surface,
    railColor: Color = lerp(backgroundColor, foregroundColor, 0.45f),
    reduceMotion: Boolean = rememberReducedMotion(),
    onItemSelected: ((RailTocItem) -> Unit)? = null,
) {
    if (items.isEmpty()) return

    val density = LocalDensity.current
    val scope = rememberCoroutineScope()

    val railXPx = with(density) { RAIL_X.toPx() }
    val indentPx = with(density) { indent.toPx() }
    val offsetPx = with(density) { offset.toPx() }
    val turnSlackPx = with(density) { RAIL_TURN_SLACK.toPx() }
    val planeHolePx = with(density) { RAIL_PLANE_HOLE.toPx() }
    val nodeHolePx = with(density) { RAIL_NODE_HOLE.toPx() }
    val planeSizePx = with(density) { RAIL_PLANE_SIZE.toPx() }

    val rowCenters = remember(items) {
        mutableStateListOf<Float>().apply { repeat(items.size) { add(0f) } }
    }
    var rowsMeasured by remember(items) { mutableStateOf(false) }

    val polyline by remember(items, railXPx, indentPx) {
        derivedStateOf {
            if (!rowsMeasured || rowCenters.size != items.size) return@derivedStateOf null
            val nodes = items.mapIndexed { i, item ->
                Offset(
                    x = railXPx + item.depth * indentPx,
                    y = rowCenters[i],
                )
            }
            PolylinePath.fromNodes(nodes)
        }
    }

    val distanceAnim = remember { Animatable(0f) }
    val headingAnim = remember { Animatable(180f) }

    var placed by remember(items) { mutableStateOf(false) }
    var facing by remember { mutableIntStateOf(1) }
    var turnFrom by remember { mutableFloatStateOf(0f) }
    var headingTarget by remember { mutableFloatStateOf(180f) }

    // Unpin when the user manually drags the scroll container
    LaunchedEffect(state.scrollState.interactionSource) {
        state.scrollState.interactionSource.interactions.collect { interaction ->
            if (interaction is DragInteraction.Start) {
                state.pinnedIndex = null
            }
        }
    }

    // Compute target distance along the rail from scroll progress or pinned selection
    val targetDistance by remember(polyline, items, offsetPx) {
        derivedStateOf {
            val geom = polyline ?: return@derivedStateOf null
            val nodeLengths = geom.nodeLengths
            if (nodeLengths.isEmpty()) return@derivedStateOf null

            val pinned = state.pinnedIndex
            if (pinned != null) {
                return@derivedStateOf nodeLengths.getOrElse(pinned) { nodeLengths.first() }
            }

            val scrollTop = state.scrollState.value.toFloat()
            val viewHeight = state.viewportHeight
            val remaining = (state.scrollState.maxValue - state.scrollState.value)
                .coerceAtLeast(0)
                .toFloat()
            val line = min(offsetPx, scrollTop)
            val anchor = line + max(0f, viewHeight - line - remaining)

            val tops = items.map { item ->
                val contentY = state.getSectionContentY(item.id)
                if (contentY != null) contentY - scrollTop else Float.POSITIVE_INFINITY
            }

            val index = tops.indexOfLast { it <= anchor }
            when {
                index == -1 -> nodeLengths.first()
                index == nodeLengths.lastIndex -> nodeLengths.last()
                else -> {
                    val span = tops[index + 1] - tops[index]
                    val progress = if (span > 0f) {
                        ((anchor - tops[index]) / span).coerceIn(0f, 1f)
                    } else {
                        0f
                    }
                    nodeLengths[index] + progress * (nodeLengths[index + 1] - nodeLengths[index])
                }
            }
        }
    }

    // Drive travel spring and direction hysteresis
    LaunchedEffect(polyline, reduceMotion) {
        var travelJob: Job? = null
        snapshotFlow { targetDistance }.collect { next ->
            val geom = polyline ?: return@collect
            if (next == null || geom.totalLength <= 0f) return@collect

            if ((next - turnFrom) * facing > 0f) {
                turnFrom = next
            } else if (abs(next - turnFrom) > turnSlackPx) {
                facing = -facing
                turnFrom = next
            }

            if (!placed) {
                placed = true
                distanceAnim.snapTo(next)
                val behind = geom.pointAt((next - 1f).coerceAtLeast(0f))
                val ahead = geom.pointAt((next + 1f).coerceAtMost(geom.totalLength))
                val initialAngle = Math.toDegrees(
                    atan2((ahead.y - behind.y).toDouble(), (ahead.x - behind.x).toDouble()),
                ).toFloat() + 90f + if (facing < 0) 180f else 0f
                headingTarget = initialAngle
                headingAnim.snapTo(initialAngle)
            } else {
                travelJob?.cancel()
                travelJob = launch {
                    if (reduceMotion) {
                        distanceAnim.snapTo(next)
                    } else {
                        distanceAnim.animateTo(next, RAIL_TRAVEL_SPRING)
                    }
                }
            }
        }
    }

    // Follow path tangent on every frame of travel and unwrap heading angle
    LaunchedEffect(polyline, reduceMotion) {
        var turnJob: Job? = null
        snapshotFlow { distanceAnim.value to facing }.collect { (l, currentFacing) ->
            val geom = polyline ?: return@collect
            if (!placed || geom.totalLength <= 0f) return@collect

            val behind = geom.pointAt((l - 1f).coerceAtLeast(0f))
            val ahead = geom.pointAt((l + 1f).coerceAtMost(geom.totalLength))
            val rawAngle = Math.toDegrees(
                atan2((ahead.y - behind.y).toDouble(), (ahead.x - behind.x).toDouble()),
            ).toFloat() + 90f + if (currentFacing < 0) 180f else 0f

            val unwrapped = rawAngle + 360f * round((headingTarget - rawAngle) / 360f)
            if (abs(unwrapped - headingTarget) > 0.05f) {
                headingTarget = unwrapped
                turnJob?.cancel()
                turnJob = launch {
                    if (reduceMotion) {
                        headingAnim.snapTo(unwrapped)
                    } else {
                        headingAnim.animateTo(unwrapped, RAIL_TURN_SPRING)
                    }
                }
            }
        }
    }

    val reached by remember(polyline) {
        derivedStateOf {
            val geom = polyline ?: return@derivedStateOf 1
            geom.nodeLengths.count { it <= distanceAnim.value + 0.5f }.coerceAtLeast(1)
        }
    }
    val activeIndex = (reached - 1).coerceIn(0, items.lastIndex)

    val layerPaint = remember { Paint() }
    val filledSubPath = remember { Path() }
    val planePath = remember(planeSizePx) { buildPlanePath(planeSizePx) }

    Column(modifier = modifier) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(bottom = 12.dp),
        ) {
            Canvas(modifier = Modifier.size(14.dp)) {
                val scale = size.width / 16f
                val strokeWidth = 1.5f * scale
                val color = foregroundColor.copy(alpha = 0.70f)
                drawLine(color, Offset(2f * scale, 4f * scale), Offset(14f * scale, 4f * scale), strokeWidth, StrokeCap.Round)
                drawLine(color, Offset(2f * scale, 8f * scale), Offset(10f * scale, 8f * scale), strokeWidth, StrokeCap.Round)
                drawLine(color, Offset(2f * scale, 12f * scale), Offset(12f * scale, 12f * scale), strokeWidth, StrokeCap.Round)
            }
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = title,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                color = foregroundColor.copy(alpha = 0.70f),
            )
        }

        Box {
            Column {
                items.forEachIndexed { index, item ->
                    val isActive = index == activeIndex
                    val textColor by animateColorAsState(
                        targetValue = if (isActive) foregroundColor else foregroundColor.copy(alpha = 0.50f),
                        animationSpec = tween(200),
                        label = "toc_item_color",
                    )

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .onGloballyPositioned { coords ->
                                val centerY = coords.positionInParent().y + coords.size.height / 2f
                                if (abs(rowCenters[index] - centerY) > 0.5f) {
                                    rowCenters[index] = centerY
                                }
                                if (index == items.lastIndex && !rowsMeasured) {
                                    rowsMeasured = true
                                }
                            }
                            .clip(RoundedCornerShape(6.dp))
                            .semantics { selected = isActive }
                            .clickable(role = Role.Button) {
                                state.pinnedIndex = index
                                val contentY = state.getSectionContentY(item.id)
                                if (contentY != null) {
                                    val targetScroll = (contentY - offsetPx)
                                        .roundToInt()
                                        .coerceIn(0, state.scrollState.maxValue)
                                    scope.launch {
                                        if (reduceMotion) {
                                            state.scrollState.scrollTo(targetScroll)
                                        } else {
                                            state.scrollState.animateScrollTo(targetScroll)
                                        }
                                    }
                                }
                                onItemSelected?.invoke(item)
                            }
                            .padding(
                                start = RAIL_X + indent * item.depth + LABEL_GAP,
                                end = 8.dp,
                                top = 6.dp,
                                bottom = 6.dp,
                            ),
                    ) {
                        Text(
                            text = item.label,
                            fontSize = 14.sp,
                            lineHeight = 20.sp,
                            fontWeight = if (isActive) FontWeight.Medium else FontWeight.Normal,
                            color = textColor,
                        )
                    }
                }
            }

            val geom = polyline
            if (geom != null && geom.totalLength > 0f) {
                Canvas(modifier = Modifier.matchParentSize()) {
                    drawRailTocOverlay(
                        geom = geom,
                        currentDist = distanceAnim.value,
                        headingDeg = headingAnim.value,
                        reached = reached,
                        foregroundColor = foregroundColor,
                        railColor = railColor,
                        layerPaint = layerPaint,
                        filledSubPath = filledSubPath,
                        planePath = planePath,
                        nodeHolePx = nodeHolePx,
                        planeHolePx = planeHolePx,
                        planeSizePx = planeSizePx,
                    )
                }
            }
        }
    }
}
