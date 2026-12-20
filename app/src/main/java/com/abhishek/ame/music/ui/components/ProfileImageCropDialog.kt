package com.abhishek.ame.music.ui.components

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private enum class CropAspectMode(val label: String, val ratio: Float?) {
    ORIGINAL("Original", null),
    WIDE("16:10", 1.45f),
    PORTRAIT("4:5", 0.80f),
    SQUARE("1:1", 1.0f),
}

/**
 * Full-screen interactive pinch-to-zoom & drag-to-pan image cropper for
 * profile avatars and background banners. Supports 1-tap "Use Original"
 * (zero cropping) as well as selectable aspect modes.
 */
@Composable
fun ProfileImageCropDialog(
    sourceUri: Uri,
    isAvatar: Boolean,
    onCancel: () -> Unit,
    onUseOriginal: () -> Unit,
    onCropped: (Bitmap) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var bitmap by remember(sourceUri) { mutableStateOf<Bitmap?>(null) }
    var loadFailed by remember(sourceUri) { mutableStateOf(false) }
    var cropping by remember { mutableStateOf(false) }
    var aspectMode by remember(sourceUri, isAvatar) {
        mutableStateOf(if (isAvatar) CropAspectMode.SQUARE else CropAspectMode.ORIGINAL)
    }

    LaunchedEffect(sourceUri) {
        val decoded = withContext(Dispatchers.IO) { decodeOrientedBitmap(context, sourceUri, 2048) }
        if (decoded != null) {
            bitmap = decoded
        } else {
            loadFailed = true
        }
    }

    var viewportSize by remember { mutableStateOf(IntSize.Zero) }
    var zoom by remember(sourceUri, aspectMode) { mutableFloatStateOf(1f) }
    var pan by remember(sourceUri, aspectMode) { mutableStateOf(Offset.Zero) }

    val frameSize = remember(viewportSize, isAvatar, aspectMode, bitmap) {
        if (viewportSize.width <= 0 || viewportSize.height <= 0) {
            Size.Zero
        } else {
            val maxW = viewportSize.width * 0.90f
            val maxH = viewportSize.height * 0.72f
            val targetRatio = aspectMode.ratio ?: bitmap?.let {
                (it.width.toFloat() / it.height.toFloat()).coerceIn(0.45f, 2.2f)
            } ?: if (isAvatar) 1f else 1.45f
            if (isAvatar && aspectMode == CropAspectMode.SQUARE) {
                val side = min(viewportSize.width, viewportSize.height) * 0.82f
                Size(side, side)
            } else {
                var w = maxW
                var h = w / targetRatio
                if (h > maxH) {
                    h = maxH
                    w = h * targetRatio
                }
                Size(w, h)
            }
        }
    }

    val baseScale = remember(bitmap, frameSize) {
        val bmp = bitmap
        if (bmp == null || frameSize.width <= 0f || frameSize.height <= 0f) {
            1f
        } else {
            max(frameSize.width / bmp.width.toFloat(), frameSize.height / bmp.height.toFloat())
        }
    }

    fun clampPan(rawPan: Offset, currentZoom: Float): Offset {
        val bmp = bitmap ?: return Offset.Zero
        if (frameSize.width <= 0f || frameSize.height <= 0f) return Offset.Zero
        val dispW = bmp.width * baseScale * currentZoom
        val dispH = bmp.height * baseScale * currentZoom
        val maxX = ((dispW - frameSize.width) / 2f).coerceAtLeast(0f)
        val maxY = ((dispH - frameSize.height) / 2f).coerceAtLeast(0f)
        return Offset(
            x = rawPan.x.coerceIn(-maxX, maxX),
            y = rawPan.y.coerceIn(-maxY, maxY),
        )
    }

    Dialog(
        onDismissRequest = { if (!cropping) onCancel() },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xFF0A0A0D))
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            // Top Action Bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "Cancel",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Medium),
                    color = Color.White.copy(alpha = 0.78f),
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(enabled = !cropping, onClick = onCancel)
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                )

                Text(
                    text = if (isAvatar) "Crop Avatar" else "Crop Background",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = Color.White,
                )

                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(
                            if (bitmap != null && !cropping) Color.White
                            else Color.White.copy(alpha = 0.28f),
                        )
                        .clickable(enabled = bitmap != null && !cropping) {
                            val src = bitmap ?: return@clickable
                            if (frameSize.width <= 0f || frameSize.height <= 0f) return@clickable
                            cropping = true
                            scope.launch {
                                val cropped = withContext(Dispatchers.IO) {
                                    cropBitmap(
                                        src = src,
                                        baseScale = baseScale,
                                        zoom = zoom,
                                        pan = pan,
                                        frameSize = frameSize,
                                        targetMaxWidth = if (isAvatar) 512 else 1280,
                                        targetMaxHeight = if (isAvatar) 512 else 900,
                                    )
                                }
                                cropping = false
                                if (cropped != null) onCropped(cropped) else onCancel()
                            }
                        }
                        .padding(horizontal = 16.dp, vertical = 7.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    if (cropping) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = Color.Black,
                        )
                    } else {
                        Text(
                            text = "Apply",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                            color = Color.Black,
                        )
                    }
                }
            }

            // Interactive Crop Viewport
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .clipToBounds()
                    .onSizeChanged { viewportSize = it }
                    .pointerInput(sourceUri, baseScale, frameSize) {
                        detectTransformGestures { _, gesturePan, gestureZoom, _ ->
                            val nextZoom = (zoom * gestureZoom).coerceIn(1f, 5f)
                            val nextPan = clampPan(pan + gesturePan, nextZoom)
                            zoom = nextZoom
                            pan = nextPan
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                val bmp = bitmap
                when {
                    loadFailed -> {
                        Text(
                            text = "Could not load selected image",
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.White.copy(alpha = 0.72f),
                        )
                    }
                    bmp == null -> {
                        CircularProgressIndicator(color = Color.White, strokeWidth = 2.5.dp)
                    }
                    else -> {
                        val imageBitmap = remember(bmp) { bmp.asImageBitmap() }
                        val totalScale = baseScale * zoom
                        // Draw bitmap at exact pixel dimensions with zero layout constraint clipping
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val dispW = (bmp.width * totalScale).roundToInt().coerceAtLeast(1)
                            val dispH = (bmp.height * totalScale).roundToInt().coerceAtLeast(1)
                            val dstLeft = ((size.width - dispW) / 2f + pan.x).roundToInt()
                            val dstTop = ((size.height - dispH) / 2f + pan.y).roundToInt()
                            drawImage(
                                image = imageBitmap,
                                dstOffset = IntOffset(dstLeft, dstTop),
                                dstSize = IntSize(dispW, dispH),
                            )
                        }

                        // Dark scrim with transparent cutout + alignment guides
                        Canvas(
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen),
                        ) {
                            drawRect(Color.Black.copy(alpha = 0.66f))
                            if (frameSize.width > 0f && frameSize.height > 0f) {
                                val left = (size.width - frameSize.width) / 2f
                                val top = (size.height - frameSize.height) / 2f
                                val frameRect = Rect(Offset(left, top), frameSize)
                                if (isAvatar && aspectMode == CropAspectMode.SQUARE) {
                                    val radius = frameSize.width / 2f
                                    drawCircle(
                                        color = Color.Transparent,
                                        radius = radius,
                                        center = frameRect.center,
                                        blendMode = BlendMode.Clear,
                                    )
                                    drawCircle(
                                        color = Color.White.copy(alpha = 0.90f),
                                        radius = radius,
                                        center = frameRect.center,
                                        style = Stroke(width = 1.6.dp.toPx()),
                                    )
                                } else {
                                    val corner = CornerRadius(18.dp.toPx(), 18.dp.toPx())
                                    drawRoundRect(
                                        color = Color.Transparent,
                                        topLeft = frameRect.topLeft,
                                        size = frameRect.size,
                                        cornerRadius = corner,
                                        blendMode = BlendMode.Clear,
                                    )
                                    drawRoundRect(
                                        color = Color.White.copy(alpha = 0.90f),
                                        topLeft = frameRect.topLeft,
                                        size = frameRect.size,
                                        cornerRadius = corner,
                                        style = Stroke(width = 1.6.dp.toPx()),
                                    )
                                    // Subtle rule-of-thirds grid lines
                                    val guideColor = Color.White.copy(alpha = 0.24f)
                                    val stroke = 0.75.dp.toPx()
                                    for (i in 1..2) {
                                        val x = frameRect.left + frameRect.width * (i / 3f)
                                        drawLine(
                                            color = guideColor,
                                            start = Offset(x, frameRect.top),
                                            end = Offset(x, frameRect.bottom),
                                            strokeWidth = stroke,
                                        )
                                        val y = frameRect.top + frameRect.height * (i / 3f)
                                        drawLine(
                                            color = guideColor,
                                            start = Offset(frameRect.left, y),
                                            end = Offset(frameRect.right, y),
                                            strokeWidth = stroke,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Aspect Ratio Selector + 1-Tap Use Original & Reset Controls
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                val modes = if (isAvatar) {
                    listOf(CropAspectMode.SQUARE, CropAspectMode.ORIGINAL)
                } else {
                    listOf(
                        CropAspectMode.ORIGINAL,
                        CropAspectMode.WIDE,
                        CropAspectMode.PORTRAIT,
                        CropAspectMode.SQUARE,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    modes.forEach { mode ->
                        val selected = aspectMode == mode
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(
                                    if (selected) Color.White else Color.White.copy(alpha = 0.12f),
                                )
                                .clickable(enabled = !cropping) { aspectMode = mode }
                                .padding(horizontal = 13.dp, vertical = 6.dp),
                        ) {
                            Text(
                                text = mode.label,
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = if (selected) Color.Black else Color.White,
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(Color.White.copy(alpha = 0.14f))
                            .clickable(enabled = !cropping, onClick = onUseOriginal)
                            .padding(horizontal = 14.dp, vertical = 7.dp),
                    ) {
                        Text(
                            text = "Use Original Size",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = Color.White,
                        )
                    }

                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(Color.White.copy(alpha = 0.12f))
                            .clickable {
                                zoom = 1f
                                pan = Offset.Zero
                            }
                            .padding(horizontal = 12.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "Reset",
                            tint = Color.White,
                            modifier = Modifier.size(15.dp),
                        )
                        Spacer(Modifier.width(5.dp))
                        Text(
                            text = "Reset",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = Color.White,
                        )
                    }
                }
            }
        }
    }
}

private fun decodeOrientedBitmap(context: Context, uri: Uri, maxDim: Int): Bitmap? = runCatching {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        val source = ImageDecoder.createSource(context.contentResolver, uri)
        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val w = info.size.width
            val h = info.size.height
            if (w > maxDim || h > maxDim) {
                val scale = min(maxDim.toFloat() / w, maxDim.toFloat() / h)
                decoder.setTargetSize(
                    (w * scale).roundToInt().coerceAtLeast(1),
                    (h * scale).roundToInt().coerceAtLeast(1),
                )
            }
        }
    } else {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (bounds.outWidth / sample > maxDim * 2 || bounds.outHeight / sample > maxDim * 2) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
    }
}.getOrNull()

private fun cropBitmap(
    src: Bitmap,
    baseScale: Float,
    zoom: Float,
    pan: Offset,
    frameSize: Size,
    targetMaxWidth: Int,
    targetMaxHeight: Int,
): Bitmap? = runCatching {
    val totalScale = (baseScale * zoom).coerceAtLeast(0.0001f)
    val dispW = src.width * totalScale
    val dispH = src.height * totalScale
    val cropLeftDisp = (dispW - frameSize.width) / 2f - pan.x
    val cropTopDisp = (dispH - frameSize.height) / 2f - pan.y

    val srcX = (cropLeftDisp / totalScale).roundToInt().coerceIn(0, (src.width - 1).coerceAtLeast(0))
    val srcY = (cropTopDisp / totalScale).roundToInt().coerceIn(0, (src.height - 1).coerceAtLeast(0))
    val srcW = (frameSize.width / totalScale).roundToInt().coerceIn(1, (src.width - srcX).coerceAtLeast(1))
    val srcH = (frameSize.height / totalScale).roundToInt().coerceIn(1, (src.height - srcY).coerceAtLeast(1))

    val cropped = Bitmap.createBitmap(src, srcX, srcY, srcW, srcH)
    if (cropped.width <= targetMaxWidth && cropped.height <= targetMaxHeight) {
        return@runCatching cropped
    }
    val scale = min(targetMaxWidth.toFloat() / cropped.width, targetMaxHeight.toFloat() / cropped.height)
    val outW = (cropped.width * scale).roundToInt().coerceAtLeast(1)
    val outH = (cropped.height * scale).roundToInt().coerceAtLeast(1)
    Bitmap.createScaledBitmap(cropped, outW, outH, true).also {
        if (it !== cropped) cropped.recycle()
    }
}.getOrNull()
