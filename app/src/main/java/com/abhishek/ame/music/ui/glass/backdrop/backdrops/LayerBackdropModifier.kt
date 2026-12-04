/*
 * Vendored from Kyant0/backdrop v2.0.0 (io.github.kyant0:backdrop)
 * https://github.com/Kyant0/backdrop — Copyright 2025 Kyant0, Apache License 2.0
 *
 * Vendored so the library ships as source with this app (binary AARs compiled
 * against older Compose broke at runtime) and to add a backdrop resolution
 * scale for cheaper effect rendering. KMP expect/actual declarations were
 * merged into this single Android source set. Package renamed accordingly.
 */
package com.abhishek.ame.music.ui.glass.backdrop.backdrops

import android.os.SystemClock
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.InspectorInfo
import com.abhishek.ame.music.ui.glass.backdrop.internal.recordLayer
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * @param frozen while this returns true the source is NOT re-recorded: the content is
 *   drawn straight to the screen on Compose's normal incremental path, and sampling glass
 *   surfaces keep replaying the last capture. Used during scroll flings, where re-recording
 *   the whole tree every frame is by far the most expensive thing the app does (measured on
 *   Home: 47ms of record with it, 1.9ms without). The screen itself stays live — only the
 *   blur behind the chrome lags, which is invisible against moving content.
 * @param minCaptureIntervalMs minimum elapsed milliseconds between full-tree [recordLayer]
 *   passes when unfrozen. Intermediate invalidations (such as ambient sky/card shader ticks)
 *   draw directly on Compose's incremental path, and a single coalesced settle capture runs
 *   once the interval elapses so glass never stops on a stale frame. Pass 0L for every-frame
 *   live capture (e.g. during predictive back gestures).
 */
fun Modifier.layerBackdrop(
    backdrop: LayerBackdrop,
    frozen: () -> Boolean = { false },
    minCaptureIntervalMs: Long = 0L,
): Modifier = this then LayerBackdropElement(backdrop, frozen, minCaptureIntervalMs)

private class LayerBackdropElement(
    val backdrop: LayerBackdrop,
    val frozen: () -> Boolean,
    val minCaptureIntervalMs: Long,
) : ModifierNodeElement<LayerBackdropNode>() {

    override fun create(): LayerBackdropNode {
        return LayerBackdropNode(backdrop, frozen, minCaptureIntervalMs)
    }

    override fun update(node: LayerBackdropNode) {
        val backdropChanged = node.backdrop != backdrop
        val intervalDroppedToLive = node.minCaptureIntervalMs != minCaptureIntervalMs && minCaptureIntervalMs <= 0L
        if (backdropChanged) {
            node.backdrop.layerCoordinates = null
            node.backdrop = backdrop
        }
        node.frozen = frozen
        node.minCaptureIntervalMs = minCaptureIntervalMs
        if (backdropChanged || intervalDroppedToLive || (node.wasFrozen && !frozen())) {
            node.forceCaptureNext = true
            node.invalidateDraw()
        }
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "layerBackdrop"
        properties["backdrop"] = backdrop
        properties["minCaptureIntervalMs"] = minCaptureIntervalMs
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is LayerBackdropElement) return false

        if (backdrop != other.backdrop) return false
        if (frozen != other.frozen) return false
        if (minCaptureIntervalMs != other.minCaptureIntervalMs) return false

        return true
    }

    override fun hashCode(): Int {
        var result = backdrop.hashCode()
        result = 31 * result + frozen.hashCode()
        result = 31 * result + minCaptureIntervalMs.hashCode()
        return result
    }
}

private class LayerBackdropNode(
    var backdrop: LayerBackdrop,
    var frozen: () -> Boolean,
    var minCaptureIntervalMs: Long,
) : DrawModifierNode, GlobalPositionAwareModifierNode, Modifier.Node() {

    var wasFrozen: Boolean = false
    var forceCaptureNext: Boolean = false

    private var lastRecordUptimeMs: Long = 0L
    private var lastRecordedSize: Size = Size.Unspecified
    private var deferredCaptureJob: Job? = null

    override fun ContentDrawScope.draw() {
        // Cleared every generation, before children (backdropStaticRegion among
        // them) redraw and repopulate it below — see LayerBackdrop.staticRegions.
        backdrop.staticRegions.clear()

        val isFrozen = frozen()

        // While frozen, take Compose's ordinary draw path instead. That path reuses
        // every child RenderNode that did not change; layer.record { drawContent() }
        // cannot, so it re-issues the whole subtree every frame. Skipping the version
        // bump is what keeps the glass surfaces on their existing captures.
        if (isFrozen && backdrop.hasRecording) {
            wasFrozen = true
            deferredCaptureJob?.cancel()
            deferredCaptureJob = null
            backdrop.onDraw(this@draw)
            return
        }

        // Unfreezing after a fling or a size change always captures immediately so
        // Liquid Glass settles cleanly onto the exact visible content.
        val needsImmediateCapture =
            !backdrop.hasRecording ||
                wasFrozen ||
                forceCaptureNext ||
                size != lastRecordedSize

        val intervalMs = minCaptureIntervalMs
        if (!needsImmediateCapture && intervalMs > 0L) {
            val now = SystemClock.uptimeMillis()
            val elapsed = now - lastRecordUptimeMs
            if (elapsed in 0L until intervalMs) {
                scheduleDeferredCapture(intervalMs - elapsed)
                backdrop.onDraw(this@draw)
                return
            }
        }

        deferredCaptureJob?.cancel()
        deferredCaptureJob = null
        wasFrozen = false
        forceCaptureNext = false
        lastRecordedSize = size
        lastRecordUptimeMs = SystemClock.uptimeMillis()

        // Record the subtree ONCE, then composite that recording to the screen —
        // rather than drawing the tree, then walking it a second time to record
        // it for glass to sample.
        recordLayer(this@LayerBackdropNode, backdrop.graphicsLayer) { backdrop.onDraw(this@draw) }
        drawLayer(backdrop.graphicsLayer)
        // Notify sampling glass surfaces that the source pixels changed, so they
        // re-record their own layers. When the source is static they skip it.
        backdrop.contentRecorded()
    }

    private fun scheduleDeferredCapture(delayMs: Long) {
        if (!isAttached || deferredCaptureJob?.isActive == true) return
        deferredCaptureJob = coroutineScope.launch {
            delay(delayMs.coerceAtLeast(1L))
            if (isAttached && !frozen()) {
                forceCaptureNext = true
                invalidateDraw()
            }
        }
    }

    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        if (coordinates.isAttached) {
            backdrop.layerCoordinates = coordinates
        }
    }

    override fun onDetach() {
        deferredCaptureJob?.cancel()
        deferredCaptureJob = null
        backdrop.layerCoordinates = null
    }
}
