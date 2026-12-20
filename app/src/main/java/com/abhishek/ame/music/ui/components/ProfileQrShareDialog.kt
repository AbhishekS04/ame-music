package com.abhishek.ame.music.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Build
import android.os.Environment
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.MediaStore
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.Toast
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas as ComposeCanvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path as ComposePath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import coil3.compose.AsyncImage
import com.abhishek.ame.music.data.Http
import com.abhishek.ame.music.data.profile.ProfileStore
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.google.zxing.qrcode.encoder.ByteMatrix
import com.google.zxing.qrcode.encoder.Encoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

private const val PIXEL_GRID_COLS = 14
private const val PIXEL_GRID_ROWS = 20

private enum class QrPatternStyle(val label: String) {
    /** Samsung-style crisp circular dots + bold rounded finder eyes (default). */
    DOTTED("Dotted"),
    /** Horizontally connected fluid pills + circular target eyes. */
    FLUID("Fluid"),
    /** Modern squircle modules + rounded finder eyes. */
    ROUNDED("Rounded"),
    /** Faceted crystal diamond modules + chamfered eyes. */
    DIAMOND("Diamond");

    fun next(): QrPatternStyle = entries[(ordinal + 1) % entries.size]
}

private enum class QrCardTheme(val label: String) {
    /** Crisp pixel-art mosaic built from the user's banner/avatar (QR stays razor sharp). */
    PIXEL_MOSAIC("Pixel Card"),
    /** Soft blurred banner with tinted glass depth. */
    BANNER_GLASS("Banner Glass"),
    /** Rich multi-point adaptive aura gradient mesh. */
    AURA("Aura"),
    /** Sleek matte obsidian with subtle metallic rim. */
    OBSIDIAN("Obsidian");

    fun next(): QrCardTheme = entries[(ordinal + 1) % entries.size]
}

private class PixelMosaicData(
    val cols: Int,
    val rows: Int,
    val colors: IntArray,
)

/**
 * Interactive Profile QR Card modal with:
 * - Razor-sharp Samsung-style circular dotted QR code (rendered from ZXing's raw module matrix).
 * - Tap the QR code to cycle styles (`Dotted` -> `Fluid` -> `Rounded` -> `Diamond`) with crisp haptics.
 * - Tap the card background (or Theme pill) to cycle card themes (`Pixel Card` -> `Banner Glass` -> `Aura` -> `Obsidian`)
 *   with crisp haptics — keeping the QR code itself 100% sharp and scannable at all times.
 * - 1-tap high-resolution Download to Gallery, Copy Link, and native Share matching the active theme & style.
 */
@Composable
fun ProfileQrShareDialog(
    displayName: String,
    handle: String,
    level: Int,
    streakDays: Int,
    avatarModel: Any?,
    bannerModel: Any?,
    accentColor: Color,
    profileLink: String,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    var sharing by remember { mutableStateOf(false) }
    var qrStyle by remember { mutableStateOf(QrPatternStyle.DOTTED) }
    var cardTheme by remember { mutableStateOf(QrCardTheme.PIXEL_MOSAIC) }

    val qrBounce = remember { Animatable(1f) }
    val cardBounce = remember { Animatable(1f) }

    // Ensure high-contrast QR ink against crisp white tile so every phone camera scans instantly
    val qrInkColor = remember(accentColor) {
        val chroma = maxOf(accentColor.red, accentColor.green, accentColor.blue) -
            minOf(accentColor.red, accentColor.green, accentColor.blue)
        when {
            chroma < 0.06f -> Color(0xFF111318)
            accentColor.luminance() > 0.28f -> lerp(accentColor, Color(0xFF0E1016), 0.62f)
            else -> lerp(accentColor, Color(0xFF090A0E), 0.28f)
        }
    }
    val darkWash = remember(accentColor) { lerp(Color(0xFF09090D), accentColor, 0.14f) }
    val cleanHandle = remember(handle) { handle.trim().removePrefix("@") }

    // Resolve static image for backdrop & pixel mosaic (video banners use their cached poster)
    val staticBannerModel: Any? = remember(bannerModel) {
        when (bannerModel) {
            is File -> {
                if (bannerModel.extension.lowercase() in ProfileStore.VIDEO_EXTENSIONS) {
                    ProfileStore.posterForVideo(bannerModel)?.takeIf { it.isFile }
                } else bannerModel
            }
            is String -> {
                val ext = bannerModel.substringBefore('?').substringAfterLast('.', "").lowercase()
                if (ext in ProfileStore.VIDEO_EXTENSIONS) null else bannerModel
            }
            else -> null
        }
    }

    // Build crisp 14x20 Pixel Mosaic color grid from the user's banner (or avatar / accent fallback)
    val pixelMosaic by produceState<PixelMosaicData>(
        initialValue = remember(accentColor, cleanHandle) {
            generateProceduralPixelMosaic(accentColor, cleanHandle)
        },
        key1 = staticBannerModel,
        key2 = avatarModel,
        key3 = accentColor,
    ) {
        val decoded = withContext(Dispatchers.IO) {
            buildPixelMosaicFromModel(staticBannerModel ?: avatarModel, accentColor, cleanHandle)
        }
        value = decoded
    }

    // Encode true raw QR module ByteMatrix once (~29..37 modules wide, NOT a 256px upscaled bitmap)
    val qrMatrix = remember(profileLink) { encodeRawQrMatrix(profileLink) }

    fun cycleQrStyle() {
        triggerCrispHaptic(context, view, strong = true)
        qrStyle = qrStyle.next()
        scope.launch {
            qrBounce.snapTo(0.94f)
            qrBounce.animateTo(
                targetValue = 1f,
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioMediumBouncy,
                    stiffness = Spring.StiffnessHigh,
                ),
            )
        }
    }

    fun cycleCardTheme() {
        triggerCrispHaptic(context, view, strong = false)
        cardTheme = cardTheme.next()
        scope.launch {
            cardBounce.snapTo(0.975f)
            cardBounce.animateTo(
                targetValue = 1f,
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioMediumBouncy,
                    stiffness = Spring.StiffnessMedium,
                ),
            )
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(darkWash),
        ) {
            // Soft blurred user banner filling the outer modal backdrop
            if (staticBannerModel != null) {
                AsyncImage(
                    model = staticBannerModel,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .then(
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                Modifier.blur(46.dp, BlurredEdgeTreatment.Rectangle)
                            } else Modifier,
                        ),
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            0.0f to darkWash.copy(alpha = 0.76f),
                            0.5f to darkWash.copy(alpha = 0.84f),
                            1.0f to Color(0xFF07070B).copy(alpha = 0.96f),
                        ),
                    ),
            )

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .padding(horizontal = 24.dp, vertical = 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // Top Bar
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.12f))
                            .clickable(onClick = onDismiss),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Close",
                            tint = Color.White,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    Text(
                        text = "Profile QR",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = Color.White,
                    )
                    Spacer(Modifier.size(38.dp))
                }

                Spacer(Modifier.weight(1f))

                // Interactive Aesthetic QR Card (tap card background to switch card themes!)
                Surface(
                    shape = RoundedCornerShape(30.dp),
                    color = Color(0xFF101016),
                    border = BorderStroke(
                        width = 1.dp,
                        color = when (cardTheme) {
                            QrCardTheme.PIXEL_MOSAIC -> Color.White.copy(alpha = 0.24f)
                            QrCardTheme.OBSIDIAN -> accentColor.copy(alpha = 0.34f)
                            else -> Color.White.copy(alpha = 0.20f)
                        },
                    ),
                    shadowElevation = 18.dp,
                    modifier = Modifier
                        .widthIn(max = 336.dp)
                        .fillMaxWidth()
                        .graphicsLayer {
                            scaleX = cardBounce.value
                            scaleY = cardBounce.value
                        }
                        .clip(RoundedCornerShape(30.dp))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) { cycleCardTheme() },
                ) {
                    Box(modifier = Modifier.fillMaxWidth()) {
                        // Theme-specific card background layer (QR tile stays 100% crisp above it)
                        QrCardBackdropLayer(
                            theme = cardTheme,
                            staticBannerModel = staticBannerModel,
                            pixelMosaic = pixelMosaic,
                            accentColor = accentColor,
                            modifier = Modifier.matchParentSize(),
                        )

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 24.dp, vertical = 26.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(11.dp),
                        ) {
                            // 1. Crisp Circular Profile Picture
                            Box(
                                modifier = Modifier
                                    .size(76.dp)
                                    .clip(CircleShape)
                                    .background(Color(0xFF14141C))
                                    .border(2.2.dp, Color.White.copy(alpha = 0.88f), CircleShape),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (avatarModel != null) {
                                    ProfileMediaSurface(
                                        model = avatarModel,
                                        contentDescription = displayName,
                                        allowAnimated = false,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                } else {
                                    Text(
                                        text = displayName.firstOrNull()?.uppercaseChar()?.toString() ?: "A",
                                        style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
                                        color = Color.White,
                                    )
                                }
                            }

                            // 2. Clean @username directly beneath avatar
                            Text(
                                text = if (cleanHandle.isNotBlank()) "@$cleanHandle" else displayName,
                                style = MaterialTheme.typography.titleLarge.copy(
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 20.sp,
                                    letterSpacing = 0.25.sp,
                                ),
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center,
                            )

                            Spacer(Modifier.height(2.dp))

                            // 3. Razor-Sharp Interactive Samsung-Style QR Code (Tap to cycle QR styles!)
                            Surface(
                                shape = RoundedCornerShape(26.dp),
                                color = Color.White,
                                shadowElevation = 14.dp,
                                modifier = Modifier
                                    .graphicsLayer {
                                        scaleX = qrBounce.value
                                        scaleY = qrBounce.value
                                    }
                                    .clip(RoundedCornerShape(26.dp))
                                    .clickable(
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = null,
                                    ) { cycleQrStyle() },
                            ) {
                                StyledQrCode(
                                    matrix = qrMatrix,
                                    style = qrStyle,
                                    size = 228.dp,
                                    foreground = qrInkColor,
                                    background = Color.White,
                                    quietZone = 18.dp,
                                )
                            }
                        }
                    }
                }

                Spacer(Modifier.height(14.dp))

                // Compact Interactive Pills showing active QR style & Card Theme (also tappable!)
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    QrStylePill(
                        icon = Icons.Rounded.QrCode2,
                        label = qrStyle.label,
                        onClick = ::cycleQrStyle,
                    )
                    QrStylePill(
                        icon = if (cardTheme == QrCardTheme.PIXEL_MOSAIC) Icons.Rounded.GridView else Icons.Rounded.AutoAwesome,
                        label = cardTheme.label,
                        onClick = ::cycleCardTheme,
                    )
                }

                Spacer(Modifier.height(6.dp))

                Text(
                    text = "Tap QR for style · Tap card for theme",
                    style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.2.sp),
                    color = Color.White.copy(alpha = 0.56f),
                )

                Spacer(Modifier.weight(1f))

                // Bottom Action Row: Download · Copy Link · Share
                Row(
                    modifier = Modifier
                        .widthIn(max = 336.dp)
                        .fillMaxWidth()
                        .padding(bottom = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    QrActionButton(
                        icon = Icons.Rounded.Download,
                        label = if (saving) "Saving…" else "Download",
                        busy = saving,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            if (saving) return@QrActionButton
                            triggerCrispHaptic(context, view, strong = false)
                            scope.launch {
                                saving = true
                                val ok = saveQrPosterToGallery(
                                    context = context,
                                    displayName = displayName,
                                    handle = cleanHandle,
                                    avatarModel = avatarModel,
                                    bannerModel = staticBannerModel,
                                    accentColor = accentColor,
                                    qrInkColor = qrInkColor,
                                    profileLink = profileLink,
                                    qrStyle = qrStyle,
                                    cardTheme = cardTheme,
                                )
                                saving = false
                                Toast.makeText(
                                    context,
                                    if (ok) "Saved QR card to Gallery" else "Could not save QR card",
                                    Toast.LENGTH_SHORT,
                                ).show()
                            }
                        },
                    )
                    QrActionButton(
                        icon = Icons.Rounded.Link,
                        label = "Copy Link",
                        busy = false,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            triggerCrispHaptic(context, view, strong = false)
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            cm?.setPrimaryClip(ClipData.newPlainText("Ame Profile", profileLink))
                            Toast.makeText(context, "Profile link copied", Toast.LENGTH_SHORT).show()
                        },
                    )
                    QrActionButton(
                        icon = Icons.Rounded.Share,
                        label = if (sharing) "…" else "Share",
                        busy = sharing,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            if (sharing) return@QrActionButton
                            triggerCrispHaptic(context, view, strong = false)
                            scope.launch {
                                sharing = true
                                shareQrPoster(
                                    context = context,
                                    displayName = displayName,
                                    handle = cleanHandle,
                                    avatarModel = avatarModel,
                                    bannerModel = staticBannerModel,
                                    accentColor = accentColor,
                                    qrInkColor = qrInkColor,
                                    profileLink = profileLink,
                                    qrStyle = qrStyle,
                                    cardTheme = cardTheme,
                                )
                                sharing = false
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun QrStylePill(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
) {
    Surface(
        shape = CircleShape,
        color = Color.White.copy(alpha = 0.13f),
        border = BorderStroke(0.75.dp, Color.White.copy(alpha = 0.20f)),
        modifier = Modifier
            .clip(CircleShape)
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 13.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.90f),
                modifier = Modifier.size(14.dp),
            )
            AnimatedContent(
                targetState = label,
                transitionSpec = { fadeIn() togetherWith fadeOut() },
                label = "qrPillLabel",
            ) { text ->
                Text(
                    text = text,
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.15.sp,
                    ),
                    color = Color.White,
                )
            }
        }
    }
}

@Composable
private fun QrCardBackdropLayer(
    theme: QrCardTheme,
    staticBannerModel: Any?,
    pixelMosaic: PixelMosaicData,
    accentColor: Color,
    modifier: Modifier = Modifier,
) {
    when (theme) {
        QrCardTheme.PIXEL_MOSAIC -> {
            Box(modifier = modifier) {
                ComposeCanvas(modifier = Modifier.fillMaxSize()) {
                    val cols = pixelMosaic.cols
                    val rows = pixelMosaic.rows
                    val cellW = size.width / cols.toFloat()
                    val cellH = size.height / rows.toFloat()
                    val gap = (min(cellW, cellH) * 0.045f).coerceIn(0.6f, 1.4f)
                    drawRect(color = Color(0xFF0B0B10))
                    for (r in 0 until rows) {
                        for (c in 0 until cols) {
                            val tileColor = Color(pixelMosaic.colors[r * cols + c])
                            val left = c * cellW
                            val top = r * cellH
                            drawRect(
                                color = tileColor,
                                topLeft = Offset(left + gap * 0.5f, top + gap * 0.5f),
                                size = Size(cellW - gap, cellH - gap),
                            )
                            // Subtle crisp top-left pixel sheen for tactile mosaic depth
                            drawRect(
                                color = Color.White.copy(alpha = 0.055f),
                                topLeft = Offset(left + gap * 0.5f, top + gap * 0.5f),
                                size = Size(cellW - gap, (cellH * 0.14f).coerceAtLeast(1f)),
                            )
                        }
                    }
                }
                // Balanced dark scrim so white @username and crisp QR tile always pop cleanly
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                0.0f to Color(0xFF0A0A10).copy(alpha = 0.42f),
                                0.48f to Color(0xFF09090F).copy(alpha = 0.52f),
                                1.0f to Color(0xFF07070C).copy(alpha = 0.72f),
                            ),
                        ),
                )
            }
        }

        QrCardTheme.BANNER_GLASS -> {
            Box(modifier = modifier) {
                if (staticBannerModel != null) {
                    AsyncImage(
                        model = staticBannerModel,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxSize()
                            .then(
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                    Modifier.blur(20.dp, BlurredEdgeTreatment.Rectangle)
                                } else Modifier,
                            ),
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                0.0f to lerp(Color(0xFF101016), accentColor, 0.28f).copy(alpha = 0.70f),
                                0.6f to Color(0xFF0D0D14).copy(alpha = 0.82f),
                                1.0f to Color(0xFF090910).copy(alpha = 0.92f),
                            ),
                        ),
                )
            }
        }

        QrCardTheme.AURA -> {
            val auraTop = remember(accentColor) { lerp(Color(0xFF141422), accentColor, 0.52f) }
            val auraMid = remember(accentColor) { lerp(Color(0xFF0C0D16), accentColor, 0.26f) }
            val auraGlow = remember(accentColor) { lerp(accentColor, Color.White, 0.22f) }
            Box(
                modifier = modifier
                    .background(
                        Brush.linearGradient(
                            colors = listOf(auraTop, auraMid, Color(0xFF0A0A12)),
                            start = Offset.Zero,
                            end = Offset(900f, 1300f),
                        ),
                    ),
            ) {
                ComposeCanvas(modifier = Modifier.fillMaxSize()) {
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(auraGlow.copy(alpha = 0.42f), Color.Transparent),
                            center = Offset(size.width * 0.18f, size.height * 0.14f),
                            radius = size.width * 0.85f,
                        ),
                        radius = size.width * 0.85f,
                        center = Offset(size.width * 0.18f, size.height * 0.14f),
                    )
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(accentColor.copy(alpha = 0.34f), Color.Transparent),
                            center = Offset(size.width * 0.88f, size.height * 0.86f),
                            radius = size.width * 0.78f,
                        ),
                        radius = size.width * 0.78f,
                        center = Offset(size.width * 0.88f, size.height * 0.86f),
                    )
                }
            }
        }

        QrCardTheme.OBSIDIAN -> {
            Box(
                modifier = modifier
                    .background(
                        Brush.verticalGradient(
                            0.0f to Color(0xFF15161C),
                            0.5f to Color(0xFF0E0F14),
                            1.0f to Color(0xFF090A0D),
                        ),
                    ),
            ) {
                ComposeCanvas(modifier = Modifier.fillMaxSize()) {
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(accentColor.copy(alpha = 0.16f), Color.Transparent),
                            center = Offset(size.width * 0.5f, size.height * 0.16f),
                            radius = size.width * 0.72f,
                        ),
                        radius = size.width * 0.72f,
                        center = Offset(size.width * 0.5f, size.height * 0.16f),
                    )
                }
            }
        }
    }
}

/**
 * Razor-sharp vector QR code rendered directly from ZXing's raw module [ByteMatrix]
 * (~29..37 modules), supporting Samsung-style circular dots, connected fluid pills,
 * rounded squircles, and faceted diamonds with dedicated custom corner finder eyes.
 */
@Composable
private fun StyledQrCode(
    matrix: ByteMatrix?,
    style: QrPatternStyle,
    size: Dp,
    foreground: Color,
    background: Color,
    quietZone: Dp,
) {
    ComposeCanvas(
        modifier = Modifier
            .size(size)
            .background(background),
    ) {
        if (matrix == null || matrix.width <= 0) return@ComposeCanvas
        val n = matrix.width
        val pad = quietZone.toPx()
        val inner = (this.size.minDimension - pad * 2f).coerceAtLeast(1f)
        val cell = inner / n.toFloat()

        // 1. Draw the 3 dedicated corner finder patterns (7x7 each)
        val finderOrigins = arrayOf(
            0 to 0,
            (n - 7) to 0,
            0 to (n - 7),
        )
        for ((ox, oy) in finderOrigins) {
            val left = pad + ox * cell
            val top = pad + oy * cell
            val outerSize = cell * 7f
            val innerSize = cell * 5f
            val pupilSize = cell * 3f
            when (style) {
                QrPatternStyle.DOTTED -> {
                    // Iconic Samsung Quick Share rounded finder eyes
                    drawRoundRect(
                        color = foreground,
                        topLeft = Offset(left, top),
                        size = Size(outerSize, outerSize),
                        cornerRadius = CornerRadius(cell * 2.15f, cell * 2.15f),
                    )
                    drawRoundRect(
                        color = background,
                        topLeft = Offset(left + cell, top + cell),
                        size = Size(innerSize, innerSize),
                        cornerRadius = CornerRadius(cell * 1.45f, cell * 1.45f),
                    )
                    drawRoundRect(
                        color = foreground,
                        topLeft = Offset(left + cell * 2f, top + cell * 2f),
                        size = Size(pupilSize, pupilSize),
                        cornerRadius = CornerRadius(cell * 0.95f, cell * 0.95f),
                    )
                }

                QrPatternStyle.FLUID -> {
                    // Circular concentric target eyes
                    val center = Offset(left + outerSize * 0.5f, top + outerSize * 0.5f)
                    drawCircle(color = foreground, radius = outerSize * 0.5f, center = center)
                    drawCircle(color = background, radius = innerSize * 0.5f, center = center)
                    drawCircle(color = foreground, radius = pupilSize * 0.5f, center = center)
                }

                QrPatternStyle.ROUNDED -> {
                    drawRoundRect(
                        color = foreground,
                        topLeft = Offset(left, top),
                        size = Size(outerSize, outerSize),
                        cornerRadius = CornerRadius(cell * 1.5f, cell * 1.5f),
                    )
                    drawRoundRect(
                        color = background,
                        topLeft = Offset(left + cell, top + cell),
                        size = Size(innerSize, innerSize),
                        cornerRadius = CornerRadius(cell * 0.95f, cell * 0.95f),
                    )
                    drawRoundRect(
                        color = foreground,
                        topLeft = Offset(left + cell * 2f, top + cell * 2f),
                        size = Size(pupilSize, pupilSize),
                        cornerRadius = CornerRadius(cell * 0.65f, cell * 0.65f),
                    )
                }

                QrPatternStyle.DIAMOND -> {
                    drawRoundRect(
                        color = foreground,
                        topLeft = Offset(left, top),
                        size = Size(outerSize, outerSize),
                        cornerRadius = CornerRadius(cell * 1.15f, cell * 1.15f),
                    )
                    drawRoundRect(
                        color = background,
                        topLeft = Offset(left + cell, top + cell),
                        size = Size(innerSize, innerSize),
                        cornerRadius = CornerRadius(cell * 0.7f, cell * 0.7f),
                    )
                    // Crisp centered diamond pupil
                    val cx = left + outerSize * 0.5f
                    val cy = top + outerSize * 0.5f
                    val r = pupilSize * 0.56f
                    val p = ComposePath().apply {
                        moveTo(cx, cy - r)
                        lineTo(cx + r, cy)
                        lineTo(cx, cy + r)
                        lineTo(cx - r, cy)
                        close()
                    }
                    drawPath(p, color = foreground)
                }
            }
        }

        // 2. Draw all data/timing/alignment modules outside the 3 finder boxes
        when (style) {
            QrPatternStyle.DOTTED -> {
                val radius = cell * 0.435f
                for (y in 0 until n) {
                    for (x in 0 until n) {
                        if (isInFinderPattern(x, y, n) || !matrix.isDark(x, y)) continue
                        drawCircle(
                            color = foreground,
                            radius = radius,
                            center = Offset(pad + (x + 0.5f) * cell, pad + (y + 0.5f) * cell),
                        )
                    }
                }
            }

            QrPatternStyle.FLUID -> {
                val barH = cell * 0.84f
                val insetY = (cell - barH) * 0.5f
                val r = barH * 0.5f
                for (y in 0 until n) {
                    var x = 0
                    while (x < n) {
                        if (isInFinderPattern(x, y, n) || !matrix.isDark(x, y)) {
                            x++
                            continue
                        }
                        val runStart = x
                        while (x + 1 < n && !isInFinderPattern(x + 1, y, n) && matrix.isDark(x + 1, y)) {
                            x++
                        }
                        val runLen = x - runStart + 1
                        val left = pad + runStart * cell + (cell - barH) * 0.5f
                        val top = pad + y * cell + insetY
                        val width = (runLen - 1) * cell + barH
                        drawRoundRect(
                            color = foreground,
                            topLeft = Offset(left, top),
                            size = Size(width, barH),
                            cornerRadius = CornerRadius(r, r),
                        )
                        x++
                    }
                }
            }

            QrPatternStyle.ROUNDED -> {
                val mod = cell * 0.88f
                val inset = (cell - mod) * 0.5f
                val cr = CornerRadius(mod * 0.32f, mod * 0.32f)
                for (y in 0 until n) {
                    for (x in 0 until n) {
                        if (isInFinderPattern(x, y, n) || !matrix.isDark(x, y)) continue
                        drawRoundRect(
                            color = foreground,
                            topLeft = Offset(pad + x * cell + inset, pad + y * cell + inset),
                            size = Size(mod, mod),
                            cornerRadius = cr,
                        )
                    }
                }
            }

            QrPatternStyle.DIAMOND -> {
                val half = cell * 0.485f
                val diamondPath = ComposePath()
                for (y in 0 until n) {
                    for (x in 0 until n) {
                        if (isInFinderPattern(x, y, n) || !matrix.isDark(x, y)) continue
                        val cx = pad + (x + 0.5f) * cell
                        val cy = pad + (y + 0.5f) * cell
                        diamondPath.reset()
                        diamondPath.moveTo(cx, cy - half)
                        diamondPath.lineTo(cx + half, cy)
                        diamondPath.lineTo(cx, cy + half)
                        diamondPath.lineTo(cx - half, cy)
                        diamondPath.close()
                        drawPath(diamondPath, color = foreground)
                    }
                }
            }
        }
    }
}

private fun ByteMatrix.isDark(x: Int, y: Int): Boolean = get(x, y).toInt() != 0

private fun isInFinderPattern(x: Int, y: Int, n: Int): Boolean =
    (x < 7 && y < 7) || (x >= n - 7 && y < 7) || (x < 7 && y >= n - 7)

private fun encodeRawQrMatrix(content: String): ByteMatrix? = runCatching {
    Encoder.encode(
        content,
        ErrorCorrectionLevel.M,
        mapOf(EncodeHintType.CHARACTER_SET to "UTF-8"),
    ).matrix
}.getOrNull()

/**
 * Triggers a crisp hardware haptic click (Samsung linear resonant actuator on API 29+,
 * gracefully falling back to [HapticFeedbackConstants.CONTEXT_CLICK]).
 */
private fun triggerCrispHaptic(context: Context, view: View, strong: Boolean) {
    val vibrated = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
            if (vibrator != null && vibrator.hasVibrator()) {
                val effect = VibrationEffect.createPredefined(
                    if (strong) VibrationEffect.EFFECT_CLICK else VibrationEffect.EFFECT_TICK,
                )
                vibrator.vibrate(effect)
                true
            } else {
                false
            }
        } else {
            false
        }
    }.getOrDefault(false)

    if (!vibrated) {
        view.performHapticFeedback(
            if (strong) HapticFeedbackConstants.CONTEXT_CLICK else HapticFeedbackConstants.CLOCK_TICK,
        )
    }
}

@Composable
private fun QrActionButton(
    icon: ImageVector,
    label: String,
    busy: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = Color.White.copy(alpha = 0.12f),
        border = BorderStroke(0.75.dp, Color.White.copy(alpha = 0.18f)),
        modifier = modifier
            .clip(RoundedCornerShape(18.dp))
            .clickable(enabled = !busy, onClick = onClick),
    ) {
        Column(
            modifier = Modifier.padding(vertical = 13.dp, horizontal = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (busy) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    strokeWidth = 2.dp,
                    color = Color.White,
                )
            } else {
                Icon(
                    imageVector = icon,
                    contentDescription = label,
                    tint = Color.White,
                    modifier = Modifier.size(20.dp),
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private fun buildPixelMosaicFromModel(
    model: Any?,
    accentColor: Color,
    seedKey: String,
): PixelMosaicData {
    val bmp = loadBitmapForPoster(model, 240)
        ?: return generateProceduralPixelMosaic(accentColor, seedKey)
    return try {
        val targetRatio = PIXEL_GRID_COLS.toFloat() / PIXEL_GRID_ROWS.toFloat()
        val srcRatio = bmp.width.toFloat() / bmp.height.toFloat()
        val cropW: Int
        val cropH: Int
        if (srcRatio > targetRatio) {
            cropH = bmp.height
            cropW = (bmp.height * targetRatio).toInt().coerceIn(1, bmp.width)
        } else {
            cropW = bmp.width
            cropH = (bmp.width / targetRatio).toInt().coerceIn(1, bmp.height)
        }
        val cropX = ((bmp.width - cropW) / 2).coerceAtLeast(0)
        val cropY = ((bmp.height - cropH) / 2).coerceAtLeast(0)
        val cropped = Bitmap.createBitmap(bmp, cropX, cropY, cropW, cropH)
        val small = Bitmap.createScaledBitmap(cropped, PIXEL_GRID_COLS, PIXEL_GRID_ROWS, true)
        if (cropped !== bmp) cropped.recycle()

        val pixels = IntArray(PIXEL_GRID_COLS * PIXEL_GRID_ROWS)
        small.getPixels(pixels, 0, PIXEL_GRID_COLS, 0, 0, PIXEL_GRID_COLS, PIXEL_GRID_ROWS)
        small.recycle()

        // Ensure opaque alpha and crisp visual depth
        for (i in pixels.indices) {
            pixels[i] = pixels[i] or (0xFF shl 24)
        }
        PixelMosaicData(PIXEL_GRID_COLS, PIXEL_GRID_ROWS, pixels)
    } catch (_: Throwable) {
        generateProceduralPixelMosaic(accentColor, seedKey)
    } finally {
        bmp.recycle()
    }
}

private fun generateProceduralPixelMosaic(
    accentColor: Color,
    seedKey: String,
): PixelMosaicData {
    val colors = IntArray(PIXEL_GRID_COLS * PIXEL_GRID_ROWS)
    val baseDark = lerp(Color(0xFF0D0E15), accentColor, 0.16f)
    val midTone = lerp(Color(0xFF191B26), accentColor, 0.36f)
    val brightTone = lerp(accentColor, Color.White, 0.16f)
    val seed = seedKey.hashCode()
    for (r in 0 until PIXEL_GRID_ROWS) {
        for (c in 0 until PIXEL_GRID_COLS) {
            val h = abs((c * 73856093) xor (r * 19349663) xor seed) % 100
            val gradY = r.toFloat() / (PIXEL_GRID_ROWS - 1).toFloat()
            val cBase = lerp(midTone, baseDark, gradY * 0.72f)
            val pixel = when {
                h < 14 -> lerp(cBase, brightTone, 0.36f)
                h < 42 -> lerp(cBase, accentColor, 0.18f)
                h < 70 -> cBase
                else -> lerp(cBase, Color.Black, 0.24f)
            }
            colors[r * PIXEL_GRID_COLS + c] = pixel.toArgb()
        }
    }
    return PixelMosaicData(PIXEL_GRID_COLS, PIXEL_GRID_ROWS, colors)
}

private suspend fun saveQrPosterToGallery(
    context: Context,
    displayName: String,
    handle: String,
    avatarModel: Any?,
    bannerModel: Any?,
    accentColor: Color,
    qrInkColor: Color,
    profileLink: String,
    qrStyle: QrPatternStyle,
    cardTheme: QrCardTheme,
): Boolean = withContext(Dispatchers.IO) {
    runCatching {
        val poster = renderQrPosterBitmap(
            displayName = displayName,
            handle = handle,
            avatarModel = avatarModel,
            bannerModel = bannerModel,
            accentColor = accentColor,
            qrInkColor = qrInkColor,
            profileLink = profileLink,
            qrStyle = qrStyle,
            cardTheme = cardTheme,
        ) ?: return@runCatching false

        val safeName = (handle.ifBlank { "profile" }).replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val fileName = "ame_qr_${safeName}_${System.currentTimeMillis()}.png"
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/Ame")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: return@runCatching false
        resolver.openOutputStream(uri)?.use { out ->
            poster.compress(Bitmap.CompressFormat.PNG, 100, out)
        } ?: return@runCatching false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        }
        poster.recycle()
        true
    }.getOrDefault(false)
}

private suspend fun shareQrPoster(
    context: Context,
    displayName: String,
    handle: String,
    avatarModel: Any?,
    bannerModel: Any?,
    accentColor: Color,
    qrInkColor: Color,
    profileLink: String,
    qrStyle: QrPatternStyle,
    cardTheme: QrCardTheme,
) {
    val sharedUri = withContext(Dispatchers.IO) {
        runCatching {
            val poster = renderQrPosterBitmap(
                displayName = displayName,
                handle = handle,
                avatarModel = avatarModel,
                bannerModel = bannerModel,
                accentColor = accentColor,
                qrInkColor = qrInkColor,
                profileLink = profileLink,
                qrStyle = qrStyle,
                cardTheme = cardTheme,
            ) ?: return@runCatching null
            val dir = File(context.cacheDir, "shared").apply { mkdirs() }
            val safeName = (handle.ifBlank { "profile" }).replace(Regex("[^a-zA-Z0-9._-]"), "_")
            val file = File(dir, "ame_qr_$safeName.png")
            file.outputStream().use { out -> poster.compress(Bitmap.CompressFormat.PNG, 100, out) }
            poster.recycle()
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        }.getOrNull()
    }

    val intent = if (sharedUri != null) {
        Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, sharedUri)
            putExtra(Intent.EXTRA_TEXT, profileLink)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    } else {
        Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, profileLink)
        }
    }
    runCatching {
        context.startActivity(Intent.createChooser(intent, "Share Profile"))
    }
}

private fun renderQrPosterBitmap(
    displayName: String,
    handle: String,
    avatarModel: Any?,
    bannerModel: Any?,
    accentColor: Color,
    qrInkColor: Color,
    profileLink: String,
    qrStyle: QrPatternStyle,
    cardTheme: QrCardTheme,
): Bitmap? {
    val w = 1080
    val h = 1520
    val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(out)

    val accentArgb = accentColor.toArgb()
    val darkBase = lerp(Color(0xFF0A0A0F), accentColor, 0.16f).toArgb()
    canvas.drawColor(darkBase)

    // 1. Outer Modal Background (soft dark wash)
    val bannerBmp = loadBitmapForPoster(bannerModel, 1080)
    if (bannerBmp != null) {
        val scale = max(w.toFloat() / bannerBmp.width, h.toFloat() / bannerBmp.height)
        val drawW = bannerBmp.width * scale
        val drawH = bannerBmp.height * scale
        val dst = RectF((w - drawW) / 2f, (h - drawH) / 2f, (w + drawW) / 2f, (h + drawH) / 2f)
        canvas.drawBitmap(bannerBmp, null, dst, Paint(Paint.FILTER_BITMAP_FLAG))
    }
    canvas.drawRect(
        0f, 0f, w.toFloat(), h.toFloat(),
        Paint().apply {
            shader = LinearGradient(
                0f, 0f, 0f, h.toFloat(),
                intArrayOf(
                    lerp(Color(0xFF0D0D14), accentColor, 0.20f).copy(alpha = 0.78f).toArgb(),
                    Color(0xFF090910).copy(alpha = 0.88f).toArgb(),
                    Color(0xFF06060A).copy(alpha = 0.96f).toArgb(),
                ),
                floatArrayOf(0f, 0.56f, 1f),
                Shader.TileMode.CLAMP,
            )
        },
    )

    // 2. Inner Card clipped to rounded rect, painted with the active QrCardTheme
    val cardRect = RectF(108f, 180f, w - 108f, h - 180f)
    val cardSave = canvas.save()
    val cardClipPath = Path().apply { addRoundRect(cardRect, 74f, 74f, Path.Direction.CW) }
    canvas.clipPath(cardClipPath)

    when (cardTheme) {
        QrCardTheme.PIXEL_MOSAIC -> {
            val mosaic = buildPixelMosaicFromModel(bannerModel ?: avatarModel, accentColor, handle)
            val cw = cardRect.width() / mosaic.cols.toFloat()
            val ch = cardRect.height() / mosaic.rows.toFloat()
            val gap = 2.6f
            canvas.drawRect(cardRect, Paint().apply { color = Color(0xFF0B0B10).toArgb() })
            val tilePaint = Paint()
            val sheenPaint = Paint().apply { color = Color.White.copy(alpha = 0.055f).toArgb() }
            for (r in 0 until mosaic.rows) {
                for (c in 0 until mosaic.cols) {
                    val left = cardRect.left + c * cw + gap * 0.5f
                    val top = cardRect.top + r * ch + gap * 0.5f
                    tilePaint.color = mosaic.colors[r * mosaic.cols + c]
                    canvas.drawRect(left, top, left + cw - gap, top + ch - gap, tilePaint)
                    canvas.drawRect(left, top, left + cw - gap, top + ch * 0.14f, sheenPaint)
                }
            }
            canvas.drawRect(
                cardRect,
                Paint().apply {
                    shader = LinearGradient(
                        0f, cardRect.top, 0f, cardRect.bottom,
                        intArrayOf(
                            Color(0xFF0A0A10).copy(alpha = 0.42f).toArgb(),
                            Color(0xFF09090F).copy(alpha = 0.52f).toArgb(),
                            Color(0xFF07070C).copy(alpha = 0.72f).toArgb(),
                        ),
                        floatArrayOf(0f, 0.5f, 1f),
                        Shader.TileMode.CLAMP,
                    )
                },
            )
        }

        QrCardTheme.BANNER_GLASS -> {
            if (bannerBmp != null) {
                val scale = max(cardRect.width() / bannerBmp.width, cardRect.height() / bannerBmp.height)
                val dw = bannerBmp.width * scale
                val dh = bannerBmp.height * scale
                canvas.drawBitmap(
                    bannerBmp,
                    null,
                    RectF(cardRect.centerX() - dw / 2f, cardRect.centerY() - dh / 2f, cardRect.centerX() + dw / 2f, cardRect.centerY() + dh / 2f),
                    Paint(Paint.FILTER_BITMAP_FLAG),
                )
            }
            canvas.drawRect(
                cardRect,
                Paint().apply {
                    shader = LinearGradient(
                        0f, cardRect.top, 0f, cardRect.bottom,
                        intArrayOf(
                            lerp(Color(0xFF101016), accentColor, 0.28f).copy(alpha = 0.72f).toArgb(),
                            Color(0xFF0D0D14).copy(alpha = 0.84f).toArgb(),
                            Color(0xFF090910).copy(alpha = 0.93f).toArgb(),
                        ),
                        floatArrayOf(0f, 0.58f, 1f),
                        Shader.TileMode.CLAMP,
                    )
                },
            )
        }

        QrCardTheme.AURA -> {
            canvas.drawRect(
                cardRect,
                Paint().apply {
                    shader = LinearGradient(
                        cardRect.left, cardRect.top, cardRect.right, cardRect.bottom,
                        intArrayOf(
                            lerp(Color(0xFF141422), accentColor, 0.52f).toArgb(),
                            lerp(Color(0xFF0C0D16), accentColor, 0.26f).toArgb(),
                            Color(0xFF0A0A12).toArgb(),
                        ),
                        floatArrayOf(0f, 0.52f, 1f),
                        Shader.TileMode.CLAMP,
                    )
                },
            )
            canvas.drawRect(
                cardRect,
                Paint().apply {
                    shader = RadialGradient(
                        cardRect.left + cardRect.width() * 0.2f,
                        cardRect.top + cardRect.height() * 0.16f,
                        cardRect.width() * 0.85f,
                        lerp(accentColor, Color.White, 0.22f).copy(alpha = 0.40f).toArgb(),
                        android.graphics.Color.TRANSPARENT,
                        Shader.TileMode.CLAMP,
                    )
                },
            )
        }

        QrCardTheme.OBSIDIAN -> {
            canvas.drawRect(
                cardRect,
                Paint().apply {
                    shader = LinearGradient(
                        0f, cardRect.top, 0f, cardRect.bottom,
                        intArrayOf(Color(0xFF15161C).toArgb(), Color(0xFF0E0F14).toArgb(), Color(0xFF090A0D).toArgb()),
                        floatArrayOf(0f, 0.5f, 1f),
                        Shader.TileMode.CLAMP,
                    )
                },
            )
            canvas.drawRect(
                cardRect,
                Paint().apply {
                    shader = RadialGradient(
                        cardRect.centerX(),
                        cardRect.top + cardRect.height() * 0.16f,
                        cardRect.width() * 0.72f,
                        accentColor.copy(alpha = 0.18f).toArgb(),
                        android.graphics.Color.TRANSPARENT,
                        Shader.TileMode.CLAMP,
                    )
                },
            )
        }
    }
    canvas.restoreToCount(cardSave)
    bannerBmp?.recycle()

    canvas.drawRoundRect(
        cardRect, 74f, 74f,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3.5f
            color = Color.White.copy(alpha = 0.22f).toArgb()
        },
    )

    // 3. Circular Avatar at top center
    val avRadius = 104f
    val avCx = w / 2f
    val avCy = cardRect.top + 174f
    val avatarBmp = loadBitmapForPoster(avatarModel, 320)
    if (avatarBmp != null) {
        val save = canvas.save()
        val clipPath = Path().apply { addCircle(avCx, avCy, avRadius, Path.Direction.CW) }
        canvas.clipPath(clipPath)
        val scale = max((avRadius * 2) / avatarBmp.width, (avRadius * 2) / avatarBmp.height)
        val dw = avatarBmp.width * scale
        val dh = avatarBmp.height * scale
        canvas.drawBitmap(
            avatarBmp,
            null,
            RectF(avCx - dw / 2f, avCy - dh / 2f, avCx + dw / 2f, avCy + dh / 2f),
            Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG),
        )
        canvas.restoreToCount(save)
        avatarBmp.recycle()
    } else {
        canvas.drawCircle(avCx, avCy, avRadius, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = accentColor.copy(alpha = 0.30f).toArgb()
        })
        val initPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.WHITE
            textSize = 82f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        val letter = displayName.firstOrNull()?.uppercaseChar()?.toString() ?: "A"
        val bounds = Rect()
        initPaint.getTextBounds(letter, 0, letter.length, bounds)
        canvas.drawText(letter, avCx, avCy - bounds.exactCenterY(), initPaint)
    }
    canvas.drawCircle(avCx, avCy, avRadius, Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 6f
        color = Color.White.copy(alpha = 0.88f).toArgb()
    })

    // 4. Clean @username directly beneath avatar
    val handleText = if (handle.isNotBlank()) "@$handle" else displayName
    val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.WHITE
        textSize = 62f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    canvas.drawText(handleText, w / 2f, avCy + avRadius + 86f, handlePaint)

    // 5. Crisp White Rounded QR Tile + Razor-Sharp Vector QR from raw ByteMatrix
    val qrBoxSize = 684f
    val qrLeft = (w - qrBoxSize) / 2f
    val qrTop = avCy + avRadius + 148f
    val qrRect = RectF(qrLeft, qrTop, qrLeft + qrBoxSize, qrTop + qrBoxSize)
    canvas.drawRoundRect(qrRect, 64f, 64f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.WHITE
    })

    val matrix = encodeRawQrMatrix(profileLink)
    if (matrix != null && matrix.width > 0) {
        drawStyledQrOnAndroidCanvas(
            canvas = canvas,
            matrix = matrix,
            style = qrStyle,
            left = qrLeft,
            top = qrTop,
            boxSize = qrBoxSize,
            quietZonePx = 54f,
            inkArgb = qrInkColor.toArgb(),
            bgArgb = android.graphics.Color.WHITE,
        )
    }

    return out
}

private fun drawStyledQrOnAndroidCanvas(
    canvas: Canvas,
    matrix: ByteMatrix,
    style: QrPatternStyle,
    left: Float,
    top: Float,
    boxSize: Float,
    quietZonePx: Float,
    inkArgb: Int,
    bgArgb: Int,
) {
    val n = matrix.width
    val inner = boxSize - quietZonePx * 2f
    val cell = inner / n.toFloat()
    val startX = left + quietZonePx
    val startY = top + quietZonePx

    val inkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = inkArgb }
    val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = bgArgb }

    // 1. Dedicated 3 corner finder patterns
    val finderOrigins = arrayOf(0 to 0, (n - 7) to 0, 0 to (n - 7))
    for ((ox, oy) in finderOrigins) {
        val fx = startX + ox * cell
        val fy = startY + oy * cell
        val outer = cell * 7f
        val innerSq = cell * 5f
        val pupil = cell * 3f
        when (style) {
            QrPatternStyle.DOTTED -> {
                canvas.drawRoundRect(fx, fy, fx + outer, fy + outer, cell * 2.15f, cell * 2.15f, inkPaint)
                canvas.drawRoundRect(fx + cell, fy + cell, fx + cell + innerSq, fy + cell + innerSq, cell * 1.45f, cell * 1.45f, bgPaint)
                canvas.drawRoundRect(fx + cell * 2f, fy + cell * 2f, fx + cell * 2f + pupil, fy + cell * 2f + pupil, cell * 0.95f, cell * 0.95f, inkPaint)
            }
            QrPatternStyle.FLUID -> {
                val cx = fx + outer * 0.5f
                val cy = fy + outer * 0.5f
                canvas.drawCircle(cx, cy, outer * 0.5f, inkPaint)
                canvas.drawCircle(cx, cy, innerSq * 0.5f, bgPaint)
                canvas.drawCircle(cx, cy, pupil * 0.5f, inkPaint)
            }
            QrPatternStyle.ROUNDED -> {
                canvas.drawRoundRect(fx, fy, fx + outer, fy + outer, cell * 1.5f, cell * 1.5f, inkPaint)
                canvas.drawRoundRect(fx + cell, fy + cell, fx + cell + innerSq, fy + cell + innerSq, cell * 0.95f, cell * 0.95f, bgPaint)
                canvas.drawRoundRect(fx + cell * 2f, fy + cell * 2f, fx + cell * 2f + pupil, fy + cell * 2f + pupil, cell * 0.65f, cell * 0.65f, inkPaint)
            }
            QrPatternStyle.DIAMOND -> {
                canvas.drawRoundRect(fx, fy, fx + outer, fy + outer, cell * 1.15f, cell * 1.15f, inkPaint)
                canvas.drawRoundRect(fx + cell, fy + cell, fx + cell + innerSq, fy + cell + innerSq, cell * 0.7f, cell * 0.7f, bgPaint)
                val cx = fx + outer * 0.5f
                val cy = fy + outer * 0.5f
                val r = pupil * 0.56f
                val p = Path().apply {
                    moveTo(cx, cy - r)
                    lineTo(cx + r, cy)
                    lineTo(cx, cy + r)
                    lineTo(cx - r, cy)
                    close()
                }
                canvas.drawPath(p, inkPaint)
            }
        }
    }

    // 2. Crisp Data Modules
    when (style) {
        QrPatternStyle.DOTTED -> {
            val radius = cell * 0.435f
            for (y in 0 until n) {
                for (x in 0 until n) {
                    if (isInFinderPattern(x, y, n) || !matrix.isDark(x, y)) continue
                    canvas.drawCircle(startX + (x + 0.5f) * cell, startY + (y + 0.5f) * cell, radius, inkPaint)
                }
            }
        }
        QrPatternStyle.FLUID -> {
            val barH = cell * 0.84f
            val insetY = (cell - barH) * 0.5f
            val r = barH * 0.5f
            for (y in 0 until n) {
                var x = 0
                while (x < n) {
                    if (isInFinderPattern(x, y, n) || !matrix.isDark(x, y)) {
                        x++
                        continue
                    }
                    val runStart = x
                    while (x + 1 < n && !isInFinderPattern(x + 1, y, n) && matrix.isDark(x + 1, y)) {
                        x++
                    }
                    val runLen = x - runStart + 1
                    val l = startX + runStart * cell + (cell - barH) * 0.5f
                    val t = startY + y * cell + insetY
                    val width = (runLen - 1) * cell + barH
                    canvas.drawRoundRect(l, t, l + width, t + barH, r, r, inkPaint)
                    x++
                }
            }
        }
        QrPatternStyle.ROUNDED -> {
            val mod = cell * 0.88f
            val inset = (cell - mod) * 0.5f
            val r = mod * 0.32f
            for (y in 0 until n) {
                for (x in 0 until n) {
                    if (isInFinderPattern(x, y, n) || !matrix.isDark(x, y)) continue
                    val l = startX + x * cell + inset
                    val t = startY + y * cell + inset
                    canvas.drawRoundRect(l, t, l + mod, t + mod, r, r, inkPaint)
                }
            }
        }
        QrPatternStyle.DIAMOND -> {
            val half = cell * 0.485f
            val p = Path()
            for (y in 0 until n) {
                for (x in 0 until n) {
                    if (isInFinderPattern(x, y, n) || !matrix.isDark(x, y)) continue
                    val cx = startX + (x + 0.5f) * cell
                    val cy = startY + (y + 0.5f) * cell
                    p.reset()
                    p.moveTo(cx, cy - half)
                    p.lineTo(cx + half, cy)
                    p.lineTo(cx, cy + half)
                    p.lineTo(cx - half, cy)
                    p.close()
                    canvas.drawPath(p, inkPaint)
                }
            }
        }
    }
}

private fun loadBitmapForPoster(model: Any?, maxDim: Int): Bitmap? = runCatching {
    val bytes: ByteArray = when (model) {
        is File -> if (model.isFile) model.readBytes() else return null
        is String -> {
            if (model.startsWith("https://") || model.startsWith("http://")) {
                val req = Request.Builder().url(model).get().build()
                Http.client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return null
                    resp.body.bytes()
                }
            } else {
                val f = File(model)
                if (f.isFile) f.readBytes() else return null
            }
        }
        else -> return null
    }
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    var sample = 1
    while (bounds.outWidth / sample > maxDim * 2 || bounds.outHeight / sample > maxDim * 2) {
        sample *= 2
    }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
}.getOrNull()
