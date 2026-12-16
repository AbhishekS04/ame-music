package com.abhishek.ame.music.ui.screens

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.abhishek.ame.music.BuildConfig
import com.abhishek.ame.music.crash.SentryBridge
import com.abhishek.ame.music.data.AppUpdateChecker
import com.abhishek.ame.music.data.settings.AppSettings
import com.abhishek.ame.music.ui.icons.SfIcons
import com.halilibo.richtext.markdown.Markdown
import com.halilibo.richtext.ui.RichTextStyle
import com.halilibo.richtext.ui.material3.RichText
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// Exact Ame Card Colors & Shapes
private val CardBackground = Color(0xFF1C1C1E)
private val CardBorderColor = Color(0x14FFFFFF)
private val CardShape = RoundedCornerShape(20.dp)
private val HeaderTextColor = Color(0xFF8E8E93)

private val BetaAccent = Color(0xFFEF4444)
private val StableAccent = Color(0xFF3B82F6)
private val ReadyAccent = Color(0xFF10B981)

private val CutEase = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)

private enum class UpdateStatusKind {
    CHECKING,
    DOWNLOADING,
    READY,
    FAILED,
    AVAILABLE,
    UP_TO_DATE,
}

private enum class UpdateActionKind {
    INSTALL_READY,
    DOWNLOADING,
    FAILED,
    DOWNLOAD_AVAILABLE,
    CHECK_UPDATES,
}

/**
 * Ame's Updates Screen with full update states and subtle macro animations.
 *
 * Includes:
 * 1. UPDATES card (app name, channel, subtle cut-and-shine version transition, status, animated progress, action).
 * 2. UPDATE CHANNEL selector (Stable vs Beta Pre-release with spring checkmark).
 * 3. Release Notes accordion card with 3D package icon tint transition and smooth changelog reveal.
 * 4. Beta Channel Advisory animated callout banner.
 * 5. Dev Sentry diagnostics (dev builds only).
 */
@Composable
fun UpdatesSettingsContent(
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current

    val currentChannel by AppSettings.updateChannel.collectAsStateWithLifecycle()
    val isChecking by AppUpdateChecker.isChecking.collectAsStateWithLifecycle()
    val latestStable by AppUpdateChecker.latestStable.collectAsStateWithLifecycle()
    val latestBeta by AppUpdateChecker.latestBeta.collectAsStateWithLifecycle()
    val downloadState by AppUpdateChecker.download.collectAsStateWithLifecycle()

    val isBeta = currentChannel == AppSettings.UpdateChannel.BETA
    val channelAccent by animateColorAsState(
        targetValue = if (isBeta) BetaAccent else StableAccent,
        animationSpec = tween(durationMillis = 320, easing = FastOutSlowInEasing),
        label = "channelAccent",
    )

    val targetRelease = when (currentChannel) {
        AppSettings.UpdateChannel.STABLE -> latestStable
        AppSettings.UpdateChannel.BETA -> latestBeta
    }

    val isUpdateAvailable = targetRelease != null && AppUpdateChecker.isUpdateEligible(
        targetRelease.version,
        BuildConfig.VERSION_NAME,
        currentChannel,
    )

    val downloadingState = downloadState as? AppUpdateChecker.DownloadState.Downloading
    val readyState = downloadState as? AppUpdateChecker.DownloadState.Ready
    val failedState = downloadState as? AppUpdateChecker.DownloadState.Failed

    val statusKind = when {
        isChecking -> UpdateStatusKind.CHECKING
        downloadingState != null -> UpdateStatusKind.DOWNLOADING
        readyState != null -> UpdateStatusKind.READY
        failedState != null -> UpdateStatusKind.FAILED
        isUpdateAvailable && targetRelease != null -> UpdateStatusKind.AVAILABLE
        else -> UpdateStatusKind.UP_TO_DATE
    }

    val actionKind = when {
        readyState != null -> UpdateActionKind.INSTALL_READY
        downloadingState != null -> UpdateActionKind.DOWNLOADING
        failedState != null && targetRelease != null -> UpdateActionKind.FAILED
        isUpdateAvailable && targetRelease != null -> UpdateActionKind.DOWNLOAD_AVAILABLE
        else -> UpdateActionKind.CHECK_UPDATES
    }

    LaunchedEffect(Unit) {
        if (latestStable == null && latestBeta == null) {
            AppUpdateChecker.check(force = false)
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .padding(bottom = 36.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // ---- SECTION 1: UPDATES CARD ----
        SectionHeader("UPDATES")

        val cardBorderColor by animateColorAsState(
            targetValue = when {
                readyState != null -> ReadyAccent.copy(alpha = 0.28f)
                isChecking -> channelAccent.copy(alpha = 0.28f)
                isUpdateAvailable -> channelAccent.copy(alpha = 0.22f)
                else -> CardBorderColor
            },
            animationSpec = tween(durationMillis = 320),
            label = "updatesCardBorder",
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(CardShape)
                .background(CardBackground)
                .checkingCardSheen(active = isChecking, accent = channelAccent)
                .border(1.dp, cardBorderColor, CardShape)
                .animateContentSize(
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioNoBouncy,
                        stiffness = Spring.StiffnessMediumLow,
                    ),
                )
                .padding(18.dp),
        ) {
            // Row 1: ame, channel, and animated version badge
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top,
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 12.dp),
                ) {
                    Text(
                        text = "ame",
                        style = MaterialTheme.typography.titleLarge.copy(
                            fontWeight = FontWeight.Bold,
                            fontSize = 20.sp,
                        ),
                        color = Color.White,
                    )
                    Spacer(Modifier.height(2.dp))
                    AnimatedContent(
                        targetState = isBeta,
                        transitionSpec = {
                            (fadeIn(tween(220)) + slideInVertically(tween(220)) { it / 3 })
                                .togetherWith(fadeOut(tween(150)) + slideOutVertically(tween(150)) { -it / 3 })
                        },
                        label = "channelLabel",
                    ) { beta ->
                        Text(
                            text = if (beta) "Beta channel" else "Stable channel",
                            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp),
                            color = HeaderTextColor,
                        )
                    }
                }

                UpdatesVersionTransition(
                    currentVersion = BuildConfig.VERSION_NAME,
                    newVersion = if (isUpdateAvailable && !isChecking) targetRelease?.version else null,
                    accentColor = if (readyState != null) ReadyAccent else channelAccent,
                )
            }

            Spacer(Modifier.height(14.dp))

            // Row 2: Smoothly animated status indicator
            AnimatedContent(
                targetState = statusKind,
                transitionSpec = {
                    (fadeIn(tween(240, easing = FastOutSlowInEasing)) +
                        slideInVertically(tween(240, easing = FastOutSlowInEasing)) { 10 })
                        .togetherWith(
                            fadeOut(tween(150)) +
                                slideOutVertically(tween(150)) { -8 },
                        )
                },
                label = "updateStatusRow",
            ) { kind ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    when (kind) {
                        UpdateStatusKind.CHECKING -> {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = channelAccent,
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "Checking for updates…",
                                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.5.sp),
                                color = HeaderTextColor,
                            )
                        }

                        UpdateStatusKind.DOWNLOADING -> {
                            Icon(
                                imageVector = SfIcons.Download,
                                contentDescription = null,
                                tint = channelAccent,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "Downloading update…",
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontSize = 14.5.sp,
                                    fontWeight = FontWeight.Medium,
                                ),
                                color = Color(0xFFE5E5EA),
                            )
                        }

                        UpdateStatusKind.READY -> {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = null,
                                tint = ReadyAccent,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "Ready to install v${targetRelease?.version ?: ""}",
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontSize = 14.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                ),
                                color = ReadyAccent,
                            )
                        }

                        UpdateStatusKind.FAILED -> {
                            Icon(
                                imageVector = SfIcons.Warning,
                                contentDescription = null,
                                tint = BetaAccent,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = failedState?.message ?: "Download failed",
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Medium,
                                ),
                                color = BetaAccent,
                            )
                        }

                        UpdateStatusKind.AVAILABLE -> {
                            val release = targetRelease
                            val statusText = when {
                                release == null -> "Update available"
                                isBeta && !BuildConfig.VERSION_NAME.contains("beta", ignoreCase = true) ->
                                    "Beta available: v${release.version}"
                                !isBeta && BuildConfig.VERSION_NAME.contains("beta", ignoreCase = true) ->
                                    "Stable release: v${release.version}"
                                else -> "Update available: v${release.version}"
                            }
                            Icon(
                                imageVector = SfIcons.Download,
                                contentDescription = null,
                                tint = channelAccent,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = statusText,
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontSize = 14.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                ),
                                color = channelAccent,
                            )
                        }

                        UpdateStatusKind.UP_TO_DATE -> {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = null,
                                tint = HeaderTextColor,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            val upToDateText = when {
                                !isBeta && BuildConfig.VERSION_NAME.contains("beta", ignoreCase = true) ->
                                    "Enrolled in Stable (updates on next stable release)"
                                isBeta && latestBeta == null -> "No beta releases available"
                                else -> "Up to date"
                            }
                            Text(
                                text = upToDateText,
                                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.5.sp),
                                color = HeaderTextColor,
                            )
                        }
                    }
                }
            }

            // Live animated download progress bar with inline Cancel
            AnimatedVisibility(
                visible = downloadingState != null,
                enter = expandVertically(
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioNoBouncy,
                        stiffness = Spring.StiffnessMediumLow,
                    ),
                ) + fadeIn(tween(220)),
                exit = shrinkVertically(tween(200)) + fadeOut(tween(150)),
            ) {
                val rawFraction = downloadingState?.fraction ?: 0f
                val animatedFraction by animateFloatAsState(
                    targetValue = rawFraction.coerceIn(0f, 1f),
                    animationSpec = tween(durationMillis = 180, easing = LinearOutSlowInEasing),
                    label = "downloadFraction",
                )
                Column(modifier = Modifier.fillMaxWidth()) {
                    Spacer(Modifier.height(14.dp))
                    AnimatedShimmerProgressBar(
                        progress = animatedFraction,
                        accentColor = channelAccent,
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Downloading ${(animatedFraction * 100).toInt()}%",
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.5.sp),
                            color = HeaderTextColor,
                        )
                        Text(
                            text = "Cancel",
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                            ),
                            color = HeaderTextColor,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable {
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    AppUpdateChecker.cancelDownload()
                                }
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                }
            }

            Spacer(Modifier.height(18.dp))
            HorizontalDivider(thickness = 0.5.dp, color = Color(0x18FFFFFF))
            Spacer(Modifier.height(14.dp))

            // Row 3: Action Button (Install Now / Download / Retry / Cancel Download / Check for updates)
            AnimatedContent(
                targetState = actionKind,
                transitionSpec = {
                    (fadeIn(tween(240)) + scaleIn(tween(240), initialScale = 0.96f))
                        .togetherWith(fadeOut(tween(150)) + scaleOut(tween(150), targetScale = 0.98f))
                },
                label = "updateActionArea",
            ) { kind ->
                when (kind) {
                    UpdateActionKind.INSTALL_READY -> {
                        PressableActionPill(
                            label = "Install Now",
                            backgroundColor = ReadyAccent,
                            showSheen = true,
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                readyState?.let { AppUpdateChecker.installApk(context, it.file) }
                            },
                        )
                    }

                    UpdateActionKind.DOWNLOADING -> {
                        PressableActionPill(
                            label = "Cancel Download",
                            backgroundColor = Color(0xFF2C2C2E),
                            contentColor = Color(0xFFE5E5EA),
                            showSheen = false,
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                AppUpdateChecker.cancelDownload()
                            },
                        )
                    }

                    UpdateActionKind.FAILED -> {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Box(modifier = Modifier.weight(1f)) {
                                PressableActionPill(
                                    label = "Try Again",
                                    backgroundColor = channelAccent,
                                    showSheen = false,
                                    onClick = {
                                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                        val release = targetRelease ?: return@PressableActionPill
                                        if (release.apkUrl != null) {
                                            scope.launch { AppUpdateChecker.downloadApk(context, release) }
                                        } else {
                                            context.startActivity(
                                                Intent(Intent.ACTION_VIEW, Uri.parse(release.releaseUrl)),
                                            )
                                        }
                                    },
                                )
                            }
                            Box(modifier = Modifier.weight(1f)) {
                                PressableActionPill(
                                    label = "Releases Page",
                                    backgroundColor = Color(0xFF2C2C2E),
                                    contentColor = Color(0xFFE5E5EA),
                                    showSheen = false,
                                    onClick = {
                                        AppUpdateChecker.resetDownload()
                                        targetRelease?.releaseUrl?.let { url ->
                                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                                        }
                                    },
                                )
                            }
                        }
                    }

                    UpdateActionKind.DOWNLOAD_AVAILABLE -> {
                        val release = targetRelease
                        val buttonText = when {
                            release == null -> "Download Update"
                            isBeta && !BuildConfig.VERSION_NAME.contains("beta", ignoreCase = true) ->
                                "Switch to Beta v${release.version}"
                            !isBeta && BuildConfig.VERSION_NAME.contains("beta", ignoreCase = true) ->
                                "Switch to Stable v${release.version}"
                            else -> "Download v${release.version}"
                        }
                        PressableActionPill(
                            label = buttonText,
                            backgroundColor = channelAccent,
                            showSheen = false,
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                if (release == null) return@PressableActionPill
                                if (release.apkUrl != null) {
                                    scope.launch { AppUpdateChecker.downloadApk(context, release) }
                                } else {
                                    context.startActivity(
                                        Intent(Intent.ACTION_VIEW, Uri.parse(release.releaseUrl)),
                                    )
                                }
                            },
                        )
                    }

                    UpdateActionKind.CHECK_UPDATES -> {
                        CheckUpdatesRow(
                            isChecking = isChecking,
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                scope.launch { AppUpdateChecker.check(force = true) }
                            },
                        )
                    }
                }
            }
        }

        // ---- SECTION 2: UPDATE CHANNEL ----
        SectionHeader("UPDATE CHANNEL")

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(CardShape)
                .background(CardBackground)
                .border(1.dp, CardBorderColor, CardShape),
        ) {
            ChannelOptionRow(
                label = "Stable",
                selected = !isBeta,
                accentColor = StableAccent,
                onClick = {
                    if (isBeta) {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        AppSettings.setUpdateChannel(AppSettings.UpdateChannel.STABLE)
                        AppUpdateChecker.resetDownload()
                        AppUpdateChecker.refreshAvailableForChannel(AppSettings.UpdateChannel.STABLE)
                        scope.launch { AppUpdateChecker.check(force = true) }
                    }
                },
            )

            HorizontalDivider(
                modifier = Modifier.padding(horizontal = 18.dp),
                thickness = 0.5.dp,
                color = Color(0x18FFFFFF),
            )

            ChannelOptionRow(
                label = "Beta (Pre-release)",
                selected = isBeta,
                accentColor = BetaAccent,
                onClick = {
                    if (!isBeta) {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        AppSettings.setUpdateChannel(AppSettings.UpdateChannel.BETA)
                        AppUpdateChecker.resetDownload()
                        AppUpdateChecker.refreshAvailableForChannel(AppSettings.UpdateChannel.BETA)
                        scope.launch { AppUpdateChecker.check(force = true) }
                    }
                },
            )
        }

        // ---- SECTION 3: RELEASE NOTES ACCORDION ----
        var notesExpanded by remember { mutableStateOf(false) }
        val chevronRotation by animateFloatAsState(
            targetValue = if (notesExpanded) 90f else 0f,
            animationSpec = spring(
                dampingRatio = 0.65f,
                stiffness = Spring.StiffnessMediumLow,
            ),
            label = "chevronRotation",
        )
        val iconBoxBg by animateColorAsState(
            targetValue = if (notesExpanded) channelAccent.copy(alpha = 0.16f) else Color(0xFF2C2C2E),
            animationSpec = tween(durationMillis = 280),
            label = "notesIconBoxBg",
        )
        val iconBoxBorder by animateColorAsState(
            targetValue = if (notesExpanded) channelAccent.copy(alpha = 0.35f) else Color.Transparent,
            animationSpec = tween(durationMillis = 280),
            label = "notesIconBoxBorder",
        )
        val iconTint by animateColorAsState(
            targetValue = if (notesExpanded) channelAccent else Color.White,
            animationSpec = tween(durationMillis = 280),
            label = "notesIconTint",
        )
        val chevronTint by animateColorAsState(
            targetValue = if (notesExpanded) channelAccent else HeaderTextColor,
            animationSpec = tween(durationMillis = 240),
            label = "chevronTint",
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(CardShape)
                .background(CardBackground)
                .border(1.dp, CardBorderColor, CardShape)
                .animateContentSize(
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioNoBouncy,
                        stiffness = Spring.StiffnessMediumLow,
                    ),
                ),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        notesExpanded = !notesExpanded
                    }
                    .padding(horizontal = 18.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // 3D Package Box Icon Container
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(iconBoxBg)
                        .border(1.dp, iconBoxBorder, RoundedCornerShape(12.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = SfIcons.Apps,
                        contentDescription = null,
                        tint = iconTint,
                        modifier = Modifier.size(22.dp),
                    )
                }

                Spacer(Modifier.width(14.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Release Notes",
                        style = MaterialTheme.typography.bodyLarge.copy(
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 16.sp,
                        ),
                        color = Color.White,
                    )
                    Spacer(Modifier.height(2.dp))
                    val displayVersion = targetRelease?.version ?: latestStable?.version ?: BuildConfig.VERSION_NAME
                    Text(
                        text = "v$displayVersion • ${if (isBeta) "Beta" else "Stable"}",
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp),
                        color = HeaderTextColor,
                    )
                }

                Icon(
                    imageVector = Icons.Rounded.ChevronRight,
                    contentDescription = null,
                    tint = chevronTint,
                    modifier = Modifier
                        .size(20.dp)
                        .rotate(chevronRotation),
                )
            }

            AnimatedVisibility(
                visible = notesExpanded,
                enter = expandVertically(
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioNoBouncy,
                        stiffness = Spring.StiffnessMediumLow,
                    ),
                ) + fadeIn(tween(260, delayMillis = 50, easing = FastOutSlowInEasing)),
                exit = shrinkVertically(
                    animationSpec = tween(220, easing = FastOutSlowInEasing),
                ) + fadeOut(tween(140)),
            ) {
                val contentGlide = remember { Animatable(0f) }
                LaunchedEffect(notesExpanded) {
                    if (notesExpanded) {
                        contentGlide.snapTo(0f)
                        contentGlide.animateTo(
                            targetValue = 1f,
                            animationSpec = tween(durationMillis = 320, easing = CutEase),
                        )
                    }
                }

                Column(modifier = Modifier.fillMaxWidth()) {
                    HorizontalDivider(
                        thickness = 0.5.dp,
                        color = Color(0x18FFFFFF),
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .graphicsLayer {
                                val p = contentGlide.value
                                alpha = p
                                translationY = (1f - p) * 10.dp.toPx()
                            }
                            .padding(horizontal = 20.dp, vertical = 14.dp),
                    ) {
                        val notes = (targetRelease?.notes ?: latestStable?.notes)?.takeIf { it.isNotBlank() }
                            ?: "No changelog published for this build."
                        CompositionLocalProvider(LocalContentColor provides Color.White) {
                            RichText(style = RichTextStyle.Default) {
                                Markdown(notes)
                            }
                        }
                    }
                }
            }
        }

        // ---- SECTION 4: BETA CHANNEL ADVISORY BANNER ----
        AnimatedVisibility(
            visible = isBeta,
            enter = expandVertically(
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioNoBouncy,
                    stiffness = Spring.StiffnessMediumLow,
                ),
            ) + fadeIn(tween(280)) + scaleIn(tween(280), initialScale = 0.97f),
            exit = shrinkVertically(tween(220)) + fadeOut(tween(160)),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(CardShape)
                    .background(Color(0xFF241416))
                    .border(1.dp, Color(0x40EF4444), CardShape)
                    .padding(18.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = SfIcons.Warning,
                        contentDescription = null,
                        tint = BetaAccent,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "Beta Channel Advisory",
                        style = MaterialTheme.typography.bodyLarge.copy(
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp,
                        ),
                        color = BetaAccent,
                    )
                }

                Spacer(Modifier.height(8.dp))

                Text(
                    text = "Beta builds include cutting-edge experimental features, early UI updates, and test pipelines before official public rollout. They may contain bugs, crashes, or unpolished behavior. You can switch back to Stable at any time.",
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontSize = 13.5.sp,
                        lineHeight = 19.sp,
                    ),
                    color = Color(0xFFE5E5EA),
                )
            }
        }

        // ---- SECTION 5: SENTRY DIAGNOSTICS (DEV FULL BUILDS ONLY) ----
        if (!BuildConfig.IS_FOSS && (BuildConfig.BUILD_TYPE == "debug" || BuildConfig.APPLICATION_ID.endsWith(".dev"))) {
            SectionHeader("SENTRY DIAGNOSTICS (DEV ONLY)")

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(CardShape)
                    .background(CardBackground)
                    .border(1.dp, Color(0x25F59E0B), CardShape),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            val ex = RuntimeException(
                                "Ame Dev Test Error: Sentry verification [${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}]",
                            )
                            SentryBridge.captureException(ex)
                            Toast.makeText(context, "Captured & sent test error to Sentry!", Toast.LENGTH_SHORT).show()
                        }
                        .padding(horizontal = 18.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = SfIcons.Bug,
                        contentDescription = null,
                        tint = Color(0xFFF59E0B),
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(14.dp))
                    Column {
                        Text(
                            text = "Send Test Error to Sentry",
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = Color.White,
                        )
                        Text(
                            text = "Captures non-fatal test error with device metadata",
                            style = MaterialTheme.typography.bodySmall,
                            color = HeaderTextColor,
                        )
                    }
                }

                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 18.dp),
                    thickness = 0.5.dp,
                    color = Color(0x18FFFFFF),
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            throw RuntimeException("Ame Dev Fatal Crash: Sentry verification crash [${Build.MANUFACTURER} ${Build.MODEL}]")
                        }
                        .padding(horizontal = 18.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = SfIcons.Warning,
                        contentDescription = null,
                        tint = BetaAccent,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(14.dp))
                    Column {
                        Text(
                            text = "Trigger Test Fatal Crash",
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = Color.White,
                        )
                        Text(
                            text = "Immediate unhandled crash for Sentry verification",
                            style = MaterialTheme.typography.bodySmall,
                            color = HeaderTextColor,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Subtle version transition:
 * 1. Horizontal hairline strikethrough draws smoothly left-to-right across the old version.
 * 2. Old version softly scales down, dims, and steps aside to the left.
 * 3. A whisper-light arrow fades in.
 * 4. The new version glides into place and receives a specular sheen sweep through its letterforms.
 */
@Composable
private fun UpdatesVersionTransition(
    currentVersion: String,
    newVersion: String?,
    accentColor: Color,
) {
    val hasUpdate = !newVersion.isNullOrBlank()

    val cutProgress = remember { Animatable(0f) }
    val newEnterProgress = remember { Animatable(0f) }
    val shineProgress = remember { Animatable(-1f) }

    LaunchedEffect(hasUpdate, newVersion) {
        if (hasUpdate) {
            cutProgress.snapTo(0f)
            newEnterProgress.snapTo(0f)
            shineProgress.snapTo(-1f)

            // Phase 1: subtle horizontal cut across the old version
            launch {
                cutProgress.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(durationMillis = 320, easing = CutEase),
                )
            }
            // Phase 2: new version smoothly glides in right after the cut starts
            delay(170L)
            launch {
                newEnterProgress.animateTo(
                    targetValue = 1f,
                    animationSpec = spring(
                        dampingRatio = 0.82f,
                        stiffness = Spring.StiffnessMediumLow,
                    ),
                )
            }
            // Phase 3: luminous specular shine sweeps across the new version's glyphs
            delay(210L)
            shineProgress.snapTo(-0.45f)
            shineProgress.animateTo(
                targetValue = 1.55f,
                animationSpec = tween(durationMillis = 720, easing = FastOutSlowInEasing),
            )
            shineProgress.snapTo(2f) // Exit offscreen compositing at rest
        } else {
            cutProgress.animateTo(0f, tween(220))
            newEnterProgress.snapTo(0f)
            shineProgress.snapTo(-1f)
        }
    }

    val oldScale by animateFloatAsState(
        targetValue = if (hasUpdate) 0.86f else 1f,
        animationSpec = tween(durationMillis = 360, easing = CutEase),
        label = "oldVersionScale",
    )
    val oldColor by animateColorAsState(
        targetValue = if (hasUpdate) HeaderTextColor.copy(alpha = 0.65f) else accentColor,
        animationSpec = tween(durationMillis = 320),
        label = "oldVersionColor",
    )

    Row(
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = currentVersion,
            style = MaterialTheme.typography.titleMedium.copy(
                fontWeight = if (hasUpdate) FontWeight.Medium else FontWeight.Bold,
                fontSize = 17.sp,
            ),
            color = oldColor,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier
                .graphicsLayer {
                    scaleX = oldScale
                    scaleY = oldScale
                }
                .drawWithContent {
                    drawContent()
                    val p = cutProgress.value
                    if (p > 0.001f) {
                        val y = size.height * 0.54f
                        val endX = size.width * p
                        drawLine(
                            color = HeaderTextColor.copy(alpha = 0.9f),
                            start = Offset(0f, y),
                            end = Offset(endX, y),
                            strokeWidth = 1.4.dp.toPx(),
                            cap = StrokeCap.Round,
                        )
                        if (p < 0.96f) {
                            val tipAlpha = (1f - ((p - 0.65f).coerceAtLeast(0f) / 0.31f)).coerceIn(0f, 1f)
                            drawCircle(
                                color = Color.White.copy(alpha = 0.55f * tipAlpha),
                                radius = 2.2.dp.toPx(),
                                center = Offset(endX, y),
                            )
                        }
                    }
                },
        )

        AnimatedVisibility(
            visible = hasUpdate,
            enter = expandHorizontally(
                animationSpec = tween(durationMillis = 360, easing = CutEase),
                expandFrom = Alignment.Start,
            ) + fadeIn(tween(durationMillis = 280, delayMillis = 120)),
            exit = shrinkHorizontally(tween(220)) + fadeOut(tween(150)),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Spacer(Modifier.width(5.dp))
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                    contentDescription = null,
                    tint = HeaderTextColor.copy(alpha = 0.65f),
                    modifier = Modifier.size(13.dp),
                )
                Spacer(Modifier.width(5.dp))
                Text(
                    text = newVersion.orEmpty(),
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontWeight = FontWeight.Bold,
                        fontSize = 17.sp,
                    ),
                    color = accentColor,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier
                        .graphicsLayer {
                            val enter = newEnterProgress.value
                            alpha = enter.coerceIn(0f, 1f)
                            translationX = (1f - enter) * 10.dp.toPx()
                            val scale = 0.92f + (0.08f * enter)
                            scaleX = scale
                            scaleY = scale
                            if (shineProgress.value in -0.45f..1.55f) {
                                compositingStrategy = CompositingStrategy.Offscreen
                            }
                        }
                        .drawWithContent {
                            drawContent()
                            val sweep = shineProgress.value
                            if (sweep in -0.45f..1.55f) {
                                val cx = size.width * sweep
                                val halfBand = (size.width * 0.36f).coerceAtLeast(18.dp.toPx())
                                drawRect(
                                    brush = Brush.linearGradient(
                                        colors = listOf(
                                            Color.Transparent,
                                            Color.White.copy(alpha = 0.85f),
                                            Color.Transparent,
                                        ),
                                        start = Offset(cx - halfBand, 0f),
                                        end = Offset(cx + halfBand, size.height),
                                    ),
                                    blendMode = BlendMode.SrcAtop,
                                )
                            }
                        },
                )
            }
        }
    }
}

@Composable
private fun AnimatedShimmerProgressBar(
    progress: Float,
    accentColor: Color,
) {
    val infinite = rememberInfiniteTransition(label = "downloadBarShimmer")
    val shimmerX by infinite.animateFloat(
        initialValue = -0.35f,
        targetValue = 1.35f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1250, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "downloadBarShimmerX",
    )

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(6.dp)
            .clip(RoundedCornerShape(3.dp))
            .background(Color(0x22FFFFFF)),
    ) {
        if (progress > 0.001f) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(progress.coerceIn(0.01f, 1f))
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(3.dp))
                    .background(accentColor)
                    .drawWithContent {
                        drawContent()
                        val cx = size.width * shimmerX
                        val band = (size.width * 0.35f).coerceAtLeast(24.dp.toPx())
                        drawRect(
                            brush = Brush.linearGradient(
                                colors = listOf(
                                    Color.Transparent,
                                    Color.White.copy(alpha = 0.38f),
                                    Color.Transparent,
                                ),
                                start = Offset(cx - band, 0f),
                                end = Offset(cx + band, 0f),
                            ),
                        )
                        // Subtle bright tip at the leading edge
                        drawCircle(
                            color = Color.White.copy(alpha = 0.72f),
                            radius = size.height * 0.55f,
                            center = Offset(size.width - size.height * 0.45f, size.height * 0.5f),
                        )
                    },
            )
        }
    }
}

@Composable
private fun PressableActionPill(
    label: String,
    backgroundColor: Color,
    contentColor: Color = Color.White,
    showSheen: Boolean,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.97f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium,
        ),
        label = "pillScale",
    )

    val sheenModifier = if (showSheen) {
        val infinite = rememberInfiniteTransition(label = "pillSheen")
        val sweep by infinite.animateFloat(
            initialValue = -0.4f,
            targetValue = 1.6f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 2400, delayMillis = 800, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "pillSheenSweep",
        )
        Modifier.drawWithContent {
            drawContent()
            if (sweep in -0.35f..1.45f) {
                val cx = size.width * sweep
                val band = size.width * 0.24f
                drawRect(
                    brush = Brush.linearGradient(
                        colors = listOf(
                            Color.Transparent,
                            Color.White.copy(alpha = 0.22f),
                            Color.Transparent,
                        ),
                        start = Offset(cx - band, 0f),
                        end = Offset(cx + band, size.height),
                    ),
                )
            }
        }
    } else {
        Modifier
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(RoundedCornerShape(14.dp))
            .background(backgroundColor)
            .then(sheenModifier)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick,
            )
            .padding(vertical = 12.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge.copy(
                fontWeight = FontWeight.Bold,
                fontSize = 15.sp,
            ),
            color = contentColor,
        )
    }
}

@Composable
private fun CheckUpdatesRow(
    isChecking: Boolean,
    onClick: () -> Unit,
) {
    val rotation = if (isChecking) {
        val infinite = rememberInfiniteTransition(label = "checkSpin")
        infinite.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 900, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "checkSpinAngle",
        ).value
    } else {
        0f
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                enabled = !isChecking,
                onClick = onClick,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(32.dp)
                .clip(CircleShape)
                .background(Color(0x18FFFFFF)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = SfIcons.Cached,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier
                    .size(17.dp)
                    .graphicsLayer { rotationZ = rotation },
            )
        }

        Spacer(Modifier.width(14.dp))

        Text(
            text = if (isChecking) "Checking for updates…" else "Check for updates",
            style = MaterialTheme.typography.bodyLarge.copy(
                fontWeight = FontWeight.SemiBold,
                fontSize = 15.sp,
            ),
            color = if (isChecking) HeaderTextColor else Color.White,
        )
    }
}

@Composable
private fun ChannelOptionRow(
    label: String,
    selected: Boolean,
    accentColor: Color,
    onClick: () -> Unit,
) {
    val rowBg by animateColorAsState(
        targetValue = if (selected) accentColor.copy(alpha = 0.06f) else Color.Transparent,
        animationSpec = tween(durationMillis = 240),
        label = "channelRowBg",
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(rowBg)
            .clickable(onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 16.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge.copy(
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                fontSize = 16.sp,
            ),
            color = if (selected) Color.White else Color(0xFFD1D1D6),
        )
        AnimatedVisibility(
            visible = selected,
            enter = scaleIn(
                animationSpec = spring(
                    dampingRatio = 0.55f,
                    stiffness = Spring.StiffnessMedium,
                ),
            ) + fadeIn(tween(180)),
            exit = scaleOut(tween(140)) + fadeOut(tween(140)),
        ) {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = null,
                tint = accentColor,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

/**
 * Subtle top-surface scanning sheen while checking GitHub Releases.
 * Allocates no infinite transition when idle.
 */
@Composable
private fun Modifier.checkingCardSheen(
    active: Boolean,
    accent: Color,
): Modifier {
    if (!active) return this
    val infinite = rememberInfiniteTransition(label = "checkingCardSheen")
    val sweep by infinite.animateFloat(
        initialValue = -0.4f,
        targetValue = 1.4f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1500, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "checkingCardSheenX",
    )
    return this.drawWithContent {
        drawContent()
        val cx = size.width * sweep
        val halfBand = size.width * 0.35f
        drawRect(
            brush = Brush.linearGradient(
                colors = listOf(
                    Color.Transparent,
                    accent.copy(alpha = 0.11f),
                    Color.Transparent,
                ),
                start = Offset(cx - halfBand, 0f),
                end = Offset(cx + halfBand, size.height * 0.4f),
            ),
        )
    }
}

@Composable
private fun SectionHeader(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.labelSmall.copy(
            fontWeight = FontWeight.Bold,
            letterSpacing = 1.sp,
            fontSize = 12.sp,
        ),
        color = HeaderTextColor,
        modifier = Modifier.padding(start = 4.dp),
    )
}
