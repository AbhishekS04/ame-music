package com.abhishek.ame.music.ui.screens

import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.EaseInOut
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.EmojiEvents
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material.icons.rounded.People
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material.icons.rounded.PersonRemove
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Wallpaper
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.imePadding
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.abhishek.ame.music.R
import com.abhishek.ame.music.auth.GoogleAccountSession
import com.abhishek.ame.music.auth.YouTubeProfile
import com.abhishek.ame.music.data.model.Account
import com.abhishek.ame.music.data.profile.FriendProfile
import com.abhishek.ame.music.data.profile.FriendProfileLink
import com.abhishek.ame.music.data.profile.HandleCheckResult
import com.abhishek.ame.music.data.profile.ProfileCloudApi
import com.abhishek.ame.music.data.profile.ProfileFriendRequest
import com.abhishek.ame.music.data.profile.ProfileStore
import com.abhishek.ame.music.data.settings.AppSettings
import com.abhishek.ame.music.data.stats.ListeningStats
import com.abhishek.ame.music.data.stats.ProfileDayActivity
import com.abhishek.ame.music.data.stats.ProfileListeningSnapshot
import com.abhishek.ame.music.ui.components.IosSwitch
import com.abhishek.ame.music.ui.components.ProfileImageCropDialog
import com.abhishek.ame.music.ui.components.ProfileMediaSurface
import com.abhishek.ame.music.ui.components.ProfileQrShareDialog
import com.abhishek.ame.music.ui.components.thumbnailBorder
import com.abhishek.ame.music.ui.components.topBarContentPadding
import com.abhishek.ame.music.ui.icons.SfIcons
import com.abhishek.ame.music.ui.player.PlayerDrawer
import com.abhishek.ame.music.ui.theme.rememberArtworkPalette
import dev.chrisbanes.haze.ExperimentalHazeApi
import dev.chrisbanes.haze.HazeInputScale
import dev.chrisbanes.haze.HazeProgressive
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeEffect
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

// Bold saturated jewel tones for listening intensity
private val HEAT_BOLD_TIER_1 = Color(0xFF00E5FF) // Electric Cyan (<15 min)
private val HEAT_BOLD_TIER_2 = Color(0xFF7C4DFF) // Deep Vivid Violet (15-45 min)
private val HEAT_BOLD_TIER_3 = Color(0xFFFF176B) // Bold Magenta-Rose (45-90 min)
private val HEAT_BOLD_TIER_4 = Color(0xFFFFB300) // Saturated Amber Gold (90m+)

private const val MINUTES_PER_LEVEL = 120L

private fun levelTierTag(level: Int): String = when {
    level >= 500 -> "God"
    level >= 150 -> "Immortal"
    level >= 60 -> "Mythic"
    level >= 15 -> "Legendary"
    level >= 10 -> "Virtuoso"
    level >= 6 -> "Collector"
    level >= 3 -> "Regular"
    else -> "Listener"
}

/**
 * Profile screen following the app's artwork-tinted backdrop pattern:
 * - Animated/static background banner extracts its colors into [rememberArtworkPalette],
 *   tinting the entire page wash & card surfaces cleanly.
 * - Background GIF/video loops smoothly; profile picture animates once (and stays still
 *   everywhere else in the app).
 * - Instagram-style bottom-hero header (left avatar, right name + bio, no dotted ring),
 *   boxless Plays / Level / Days row directly above the bold listening heatmap,
 *   inline Listen-As dropdown, bottom photo/bg editor card, and confirmed Sign Out.
 */
@Composable
fun ProfileScreen(
    scrollState: ScrollState,
    signedIn: Boolean,
    account: Account?,
    channelName: String?,
    googleAccounts: List<GoogleAccountSession>,
    activeAccountId: String?,
    activeProfileId: String?,
    onRefreshChannels: () -> Unit,
    onSelectProfile: (String, String) -> Unit,
    onSignIn: () -> Unit,
    onSignOut: () -> Unit,
    onOpenReplay: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenDownloads: () -> Unit,
    onOpenListenTogether: () -> Unit,
    onOpenAccountScrobbling: () -> Unit,
    onOpenCustomize: () -> Unit,
    onOpenSearch: () -> Unit,
    onOpenFriendProfile: (String) -> Unit,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current

    LaunchedEffect(Unit) { ProfileStore.init(context) }

    val selfProfile by ProfileStore.self.collectAsStateWithLifecycle()
    val friends by ProfileStore.friends.collectAsStateWithLifecycle()
    val incomingRequests by ProfileStore.incomingRequests.collectAsStateWithLifecycle()
    val reduceDynamicBlur by AppSettings.reduceDynamicBlur.collectAsStateWithLifecycle()
    val progressiveBlurSetting by AppSettings.progressiveBlur.collectAsStateWithLifecycle()
    val spotifyConnected by AppSettings.spotifySpdcToken.collectAsStateWithLifecycle()
    val discordToken by AppSettings.discordToken.collectAsStateWithLifecycle()
    val lastfmSessionKey by AppSettings.lastfmSessionKey.collectAsStateWithLifecycle()
    val listenBrainzToken by AppSettings.listenBrainzToken.collectAsStateWithLifecycle()

    val statsScopeRevision by ListeningStats.scopeRevision.collectAsStateWithLifecycle()
    var listeningSnapshot by remember { mutableStateOf(ProfileListeningSnapshot.empty()) }
    var statsLoaded by remember { mutableStateOf(false) }
    LaunchedEffect(activeAccountId, activeProfileId, signedIn, statsScopeRevision) {
        listeningSnapshot = ListeningStats.profileSnapshot()
        statsLoaded = true
    }

    val resolvedName = selfProfile.customName
        .ifBlank { account?.name.orEmpty() }
        .ifBlank { stringResource(if (signedIn) R.string.signed_in else R.string.app_name) }

    val resolvedBio = selfProfile.bio.ifBlank {
        channelName ?: if (signedIn) stringResource(R.string.youtube_music_account) else ""
    }

    val avatarModel: Any? = selfProfile.customAvatarPath
        ?.takeIf { File(it).isFile }
        ?.let { File(it) }
        ?: selfProfile.cloudAvatarUrl?.takeIf { it.isNotBlank() }
        ?: account?.thumbnailUrl

    val bannerFile: File? = selfProfile.customBannerPath
        ?.takeIf { File(it).isFile }
        ?.let { File(it) }

    val cloudBannerUrl = selfProfile.cloudBannerUrl?.takeIf { it.isNotBlank() }
    val cloudBannerPosterUrl = selfProfile.cloudBannerPosterUrl?.takeIf { it.isNotBlank() }
    val bannerModel: Any? = bannerFile ?: cloudBannerUrl
    val bannerPosterModel: Any? = if (bannerFile == null) cloudBannerPosterUrl else null

    val customAvatarFile: File? = selfProfile.customAvatarPath
        ?.takeIf { File(it).isFile }
        ?.let { File(it) }

    // Pull full-screen color palette directly from the banner image / GIF / video poster
    // (or restored cloud banner poster after reinstall), falling back to the user's avatar.
    val primaryMediaFile = bannerFile ?: customAvatarFile
    var paletteSourcePath by remember(
        primaryMediaFile?.absolutePath,
        cloudBannerPosterUrl,
        cloudBannerUrl,
        selfProfile.cloudAvatarUrl,
        account?.thumbnailUrl,
    ) {
        mutableStateOf(
            primaryMediaFile?.let { file ->
                val isVideo = file.extension.lowercase() in ProfileStore.VIDEO_EXTENSIONS
                if (isVideo) ProfileStore.posterForVideo(file)?.takeIf { it.isFile }?.absolutePath
                else file.absolutePath
            }
                ?: cloudBannerPosterUrl
                ?: cloudBannerUrl?.takeIf {
                    it.substringBefore('?').substringAfterLast('.', "").lowercase() !in ProfileStore.VIDEO_EXTENSIONS
                }
                ?: selfProfile.cloudAvatarUrl?.takeIf { it.isNotBlank() }
                ?: account?.thumbnailUrl?.takeIf { it.isNotBlank() },
        )
    }
    LaunchedEffect(primaryMediaFile?.absolutePath) {
        val file = primaryMediaFile ?: return@LaunchedEffect
        if (file.extension.lowercase() in ProfileStore.VIDEO_EXTENSIONS && paletteSourcePath == null) {
            paletteSourcePath = ProfileStore.ensureVideoPoster(file)?.absolutePath
        }
    }
    val palette = rememberArtworkPalette(imageUrl = paletteSourcePath)
    val adaptedTheme = remember(palette, paletteSourcePath) {
        resolveAdaptiveProfileTheme(
            palette = palette,
            hasCustomMedia = paletteSourcePath != null,
        )
    }
    val hasAdaptedColor = adaptedTheme.hasAdaptedColor
    val bodyBackdrop = adaptedTheme.bodyBackdrop
    val isDarkPage = adaptedTheme.isDarkPage
    val accentColor = adaptedTheme.accentColor
    val cardSurface = adaptedTheme.cardSurface
    val cardBorder = adaptedTheme.cardBorder
    val heatTiers = adaptedTheme.heatTiers
    val primaryText = adaptedTheme.primaryText
    val secondaryText = adaptedTheme.secondaryText
    val subtleAccentIconTint = adaptedTheme.subtleAccentIconTint
    val accentColorHexLong = remember(accentColor) {
        accentColor.toArgb().toLong() and 0xFFFFFFFFL
    }

    // Silent Google profile auto-reclaim on fresh install / cleared data:
    // if Play Services already holds identity consent on this device, automatically
    // restore the user's linked @username without requiring a single tap.
    LaunchedEffect(selfProfile.isCloudLinked) {
        if (selfProfile.isCloudLinked) return@LaunchedEffect
        val outcome = com.abhishek.ame.music.data.profile.ProfileGoogleAuth.authorize(context)
        if (outcome is com.abhishek.ame.music.data.profile.ProfileGoogleAuthOutcome.Authorized) {
            val res = ProfileCloudApi.signInWithGoogle(context, outcome.accessToken).getOrNull()
            if (res is com.abhishek.ame.music.data.profile.GoogleProfileAuthResult.Restored) {
                Toast.makeText(context, "Welcome back, @${res.profile.handle}!", Toast.LENGTH_SHORT).show()
            }
        }
    }

    // Passive cloud sync (only after real stats have loaded!) + live friend list refresh.
    LaunchedEffect(
        selfProfile.isCloudLinked,
        selfProfile.handle,
        selfProfile.isPublic,
        resolvedName,
        resolvedBio,
        statsLoaded,
        listeningSnapshot,
    ) {
        if (selfProfile.isCloudLinked && statsLoaded) {
            ProfileCloudApi.syncSelfProfile(
                context = context,
                displayName = resolvedName,
                bio = resolvedBio,
                accentColorHex = accentColorHexLong,
                avatarExternalUrl = account?.thumbnailUrl,
                isPublic = selfProfile.isPublic,
                stats = listeningSnapshot,
                force = false,
            )
            ProfileCloudApi.refreshFriendsAndRequests()
        }
    }

    var confirmSignOut by rememberSaveable { mutableStateOf(false) }
    var channelsExpanded by rememberSaveable { mutableStateOf(false) }
    var showQrShare by remember { mutableStateOf(false) }

    val maxPullPx = remember(density) { with(density) { 150.dp.toPx() } }
    val pullOffsetPx = remember { Animatable(0f) }
    var heroHeightPx by remember { mutableIntStateOf(0) }

    val stretchConnection = remember(scrollState, maxPullPx) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y < 0f && pullOffsetPx.value > 0f) {
                    val next = (pullOffsetPx.value + available.y).coerceAtLeast(0f)
                    val consumedY = next - pullOffsetPx.value
                    scope.launch { pullOffsetPx.snapTo(next) }
                    return Offset(0f, consumedY)
                }
                return Offset.Zero
            }

            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource,
            ): Offset {
                if (source == NestedScrollSource.UserInput && available.y > 0f && scrollState.value == 0) {
                    val fraction = (pullOffsetPx.value / maxPullPx).coerceIn(0f, 1f)
                    val delta = available.y * (0.48f * (1f - fraction * 0.7f))
                    val next = (pullOffsetPx.value + delta).coerceIn(0f, maxPullPx)
                    scope.launch { pullOffsetPx.snapTo(next) }
                    return Offset(0f, available.y)
                }
                return Offset.Zero
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                if (pullOffsetPx.value > 0f) {
                    pullOffsetPx.animateTo(
                        targetValue = 0f,
                        animationSpec = spring(
                            dampingRatio = Spring.DampingRatioNoBouncy,
                            stiffness = Spring.StiffnessMediumLow,
                        ),
                    )
                }
                return Velocity.Zero
            }
        }
    }

    val bannerHeightDp = remember(heroHeightPx, pullOffsetPx.value, density) {
        with(density) {
            val base = if (heroHeightPx > 0) heroHeightPx.toFloat() else 300.dp.toPx()
            // Extend 64dp past the hero row so the bottom alpha mask dissolves seamlessly
            // behind the stats row with zero hard horizontal crop line.
            (base + 64.dp.toPx() + pullOffsetPx.value).toDp()
        }
    }

    CompositionLocalProvider(LocalOverscrollFactory provides null) {
        val pageBackdropBrush = remember(bodyBackdrop, isDarkPage) {
            Brush.verticalGradient(
                0.00f to bodyBackdrop,
                0.55f to bodyBackdrop,
                1.00f to lerp(bodyBackdrop, if (isDarkPage) Color.Black else Color.White, 0.14f),
            )
        }
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(pageBackdropBrush)
                .nestedScroll(stretchConnection),
        ) {
            // Top-pinned crisp animated/static backdrop dissolving seamlessly into [bodyBackdrop]
            ProfileHeroBannerBackdrop(
                bannerModel = bannerModel,
                posterModel = bannerPosterModel,
                pageWash = bodyBackdrop,
                accentColor = accentColor,
                primaryText = primaryText,
                useProgressiveBlur = !reduceDynamicBlur && progressiveBlurSetting && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(bannerHeightDp)
                    .graphicsLayer {
                        translationY = -scrollState.value.toFloat()
                        val stretch = pullOffsetPx.value
                        if (stretch > 0f && heroHeightPx > 0) {
                            val scale = 1f + (stretch / heroHeightPx.toFloat()) * 0.14f
                            scaleX = scale
                            scaleY = scale
                            transformOrigin = TransformOrigin(0.5f, 0f)
                        }
                    }
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) { onOpenCustomize() },
            )

            // Ambient radial glow sits ABOVE the banner mask so it flows continuously
            // across the entire screen with zero horizontal seam at bannerHeightDp.
            if (hasAdaptedColor) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.radialGradient(
                                colors = listOf(
                                    accentColor.copy(alpha = if (isDarkPage) 0.11f else 0.08f),
                                    Color.Transparent,
                                ),
                                center = Offset(540f, 920f),
                                radius = 1150f,
                            ),
                        ),
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(scrollState)
                    .graphicsLayer { translationY = pullOffsetPx.value }
                    .padding(bottom = contentPadding.calculateBottomPadding() + 24.dp),
            ) {
                // Hero foreground: tall headroom so banner image/GIF is clearly visible above header
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .onSizeChanged { heroHeightPx = it.height }
                        .padding(
                            top = topBarContentPadding() + 184.dp,
                            start = 18.dp,
                            end = 18.dp,
                            bottom = 16.dp,
                        ),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        // Left circular avatar with subtle adaptive accent rim (animates once if GIF/video)
                        Box(
                            modifier = Modifier
                                .size(82.dp)
                                .clip(CircleShape)
                                .background(cardSurface)
                                .then(
                                    if (hasAdaptedColor) {
                                        Modifier.border(
                                            1.5.dp,
                                            accentColor.copy(alpha = if (isDarkPage) 0.55f else 0.45f),
                                            CircleShape,
                                        )
                                    } else {
                                        Modifier.thumbnailBorder(CircleShape)
                                    },
                                )
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                ) { onOpenCustomize() },
                            contentAlignment = Alignment.Center,
                        ) {
                            if (avatarModel != null) {
                                ProfileMediaSurface(
                                    model = avatarModel,
                                    contentDescription = resolvedName,
                                    allowAnimated = true,
                                    animateOnce = false,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            } else {
                                Text(
                                    text = resolvedName.firstOrNull()?.uppercaseChar()?.toString() ?: "A",
                                    style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
                                    color = primaryText,
                                )
                            }
                        }

                        // Right display name + locked @ badge + bio
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = resolvedName,
                                style = MaterialTheme.typography.titleLarge.copy(
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 22.sp,
                                ),
                                color = primaryText,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )

                            if (selfProfile.isCloudLinked && selfProfile.handle.isNotBlank()) {
                                Row(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .clickable { onOpenCustomize() },
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Text(
                                        text = "@${selfProfile.handle}",
                                        style = MaterialTheme.typography.bodyMedium.copy(
                                            fontWeight = FontWeight.Medium,
                                            fontSize = 14.sp,
                                        ),
                                        color = secondaryText,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (!selfProfile.isPublic) {
                                        Icon(
                                            imageVector = SfIcons.Lock,
                                            contentDescription = "Private",
                                            tint = secondaryText,
                                            modifier = Modifier.size(12.dp),
                                        )
                                    }
                                }
                            } else {
                                Row(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(accentColor.copy(alpha = 0.14f))
                                        .clickable { onOpenCustomize() }
                                        .padding(horizontal = 9.dp, vertical = 3.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.PersonAdd,
                                        contentDescription = null,
                                        tint = accentColor,
                                        modifier = Modifier.size(12.dp),
                                    )
                                    Text(
                                        text = "Claim or Restore @username",
                                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                        color = accentColor,
                                    )
                                }
                            }

                            if (resolvedBio.isNotBlank()) {
                                Text(
                                    text = resolvedBio,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = secondaryText,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }

                Column(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    // ── Clean Top Stats Row: Level (with God/Tier) · Friends ───
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ProfileStatColumn(
                            icon = Icons.Rounded.CheckCircle,
                            iconTint = accentColor,
                            value = listeningSnapshot.level.toString(),
                            label = "Level · ${levelTierTag(listeningSnapshot.level)}",
                            valueColor = primaryText,
                            labelColor = if (listeningSnapshot.level >= ListeningStats.MAX_LEVEL) accentColor else secondaryText,
                            modifier = Modifier.weight(1f),
                        )
                        ProfileStatColumn(
                            icon = Icons.Rounded.People,
                            iconTint = if (incomingRequests.isNotEmpty()) accentColor else subtleAccentIconTint,
                            value = friends.size.toString(),
                            label = if (incomingRequests.isNotEmpty()) "Friends •" else "Friends",
                            valueColor = primaryText,
                            labelColor = if (incomingRequests.isNotEmpty()) accentColor else secondaryText,
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .clickable(onClick = onOpenSearch),
                        )
                    }

                    // ── Instagram-Style Action Row: Edit Profile · Share QR ─────
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = cardSurface,
                            border = cardBorder,
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(14.dp))
                                .clickable(onClick = onOpenCustomize),
                        ) {
                            Row(
                                modifier = Modifier.padding(vertical = 10.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Edit,
                                    contentDescription = null,
                                    tint = primaryText,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(Modifier.width(7.dp))
                                Text(
                                    text = "Edit Profile",
                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                    color = primaryText,
                                )
                            }
                        }
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = cardSurface,
                            border = cardBorder,
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(14.dp))
                                .clickable { showQrShare = true },
                        ) {
                            Row(
                                modifier = Modifier.padding(vertical = 10.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.QrCode2,
                                    contentDescription = null,
                                    tint = accentColor,
                                    modifier = Modifier.size(17.dp),
                                )
                                Spacer(Modifier.width(7.dp))
                                Text(
                                    text = "Share QR",
                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                    color = primaryText,
                                )
                            }
                        }
                    }

                    // ── Adaptive Scrollable Listening Heatmap (S M T W T F S) ─
                    if (listeningSnapshot.heatmapDays.isNotEmpty()) {
                        ListeningHeatmapCard(
                            days = listeningSnapshot.heatmapDays,
                            activeDaysTotal = listeningSnapshot.activeDays,
                            heatTiers = heatTiers,
                            containerColor = cardSurface,
                            cardBorder = cardBorder,
                            accentColor = accentColor,
                            primaryText = primaryText,
                            secondaryText = secondaryText,
                        )
                    }

                    // ── Compact Plays & Active Days Box between Heatmap and Streak ─
                    PlaysAndDaysStatBoxes(
                        totalPlays = listeningSnapshot.totalPlays,
                        activeDays = listeningSnapshot.activeDays,
                        containerColor = cardSurface,
                        cardBorder = cardBorder,
                        accentColor = accentColor,
                        primaryText = primaryText,
                        secondaryText = secondaryText,
                    )

                    // ── Enhanced Keep It Up (Streak + Level XP + Rank + Replay) ──
                    StreakAndLevelCard(
                        streakDays = listeningSnapshot.currentStreakDays,
                        level = listeningSnapshot.level,
                        totalMinutes = listeningSnapshot.totalMinutes,
                        topArtist = listeningSnapshot.topArtist,
                        containerColor = cardSurface,
                        cardBorder = cardBorder,
                        accentColor = accentColor,
                        primaryText = primaryText,
                        secondaryText = secondaryText,
                        onClick = onOpenReplay,
                    )

                    // ── Account & Scrobbling (still avatar only) ────────────────
                    val connectedCount = listOf(
                        signedIn,
                        spotifyConnected.isNotBlank(),
                        discordToken.isNotBlank(),
                        lastfmSessionKey.isNotBlank(),
                        listenBrainzToken.isNotBlank(),
                    ).count { it }
                    AccountIntegrationsCard(
                        avatarModel = avatarModel,
                        connectedCount = connectedCount,
                        containerColor = cardSurface,
                        cardBorder = cardBorder,
                        accentColor = accentColor,
                        primaryText = primaryText,
                        secondaryText = secondaryText,
                        onClick = onOpenAccountScrobbling,
                    )

                    // ── App Quick Actions: History · Downloads · Friends · Listen Together ──
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            CompactAppTile(
                                icon = SfIcons.History,
                                title = stringResource(R.string.history),
                                containerColor = cardSurface,
                                cardBorder = cardBorder,
                                accentColor = accentColor,
                                contentColor = primaryText,
                                onClick = onOpenHistory,
                                modifier = Modifier.weight(1f),
                            )
                            CompactAppTile(
                                icon = SfIcons.Download,
                                title = stringResource(R.string.downloads),
                                containerColor = cardSurface,
                                cardBorder = cardBorder,
                                accentColor = accentColor,
                                contentColor = primaryText,
                                onClick = onOpenDownloads,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            CompactAppTile(
                                icon = Icons.Rounded.People,
                                title = if (friends.isNotEmpty()) "Friends (${friends.size})" else "Friends",
                                badgeText = if (incomingRequests.isNotEmpty()) "${incomingRequests.size}" else null,
                                containerColor = cardSurface,
                                cardBorder = cardBorder,
                                accentColor = accentColor,
                                contentColor = primaryText,
                                onClick = onOpenSearch,
                                modifier = Modifier.weight(1f),
                            )
                            CompactAppTile(
                                icon = SfIcons.Groups,
                                title = stringResource(R.string.listen_together),
                                containerColor = cardSurface,
                                cardBorder = cardBorder,
                                accentColor = accentColor,
                                contentColor = primaryText,
                                onClick = onOpenListenTogether,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }

                    // ── Dedicated Bottom Button to Customize Avatar & Background ──
                    CustomizeMediaButtonCard(
                        hasCustomMedia = selfProfile.hasCustomAvatar || selfProfile.hasCustomBanner,
                        containerColor = cardSurface,
                        cardBorder = cardBorder,
                        accentColor = accentColor,
                        primaryText = primaryText,
                        secondaryText = secondaryText,
                        onClick = onOpenCustomize,
                    )

                    // ── Inline Listen-As Dropdown + Confirmed Sign Out ──────────
                    ListenAsAndAuthSection(
                        signedIn = signedIn,
                        channelName = channelName,
                        googleAccounts = googleAccounts,
                        activeAccountId = activeAccountId,
                        activeProfileId = activeProfileId,
                        expanded = channelsExpanded,
                        containerColor = cardSurface,
                        cardBorder = cardBorder,
                        pageWash = bodyBackdrop,
                        accentColor = accentColor,
                        primaryText = primaryText,
                        secondaryText = secondaryText,
                        onToggleExpand = {
                            if (!channelsExpanded) onRefreshChannels()
                            channelsExpanded = !channelsExpanded
                        },
                        onSelectProfile = { accountId, profileId ->
                            onSelectProfile(accountId, profileId)
                            channelsExpanded = false
                        },
                        onAddAccount = {
                            channelsExpanded = false
                            onSignIn()
                        },
                        onSignIn = onSignIn,
                        onRequestSignOut = { confirmSignOut = true },
                    )
                }
            }
        }
    }

    if (showQrShare) {
        val shareLink = remember(selfProfile.isCloudLinked, selfProfile.handle, resolvedName, listeningSnapshot) {
            if (selfProfile.isCloudLinked && selfProfile.handle.isNotBlank()) {
                FriendProfileLink.buildCloudProfileUrl(selfProfile.handle)
            } else {
                FriendProfileLink.buildLink(
                    self = selfProfile,
                    fallbackName = resolvedName,
                    avatarUrl = account?.thumbnailUrl,
                    stats = listeningSnapshot,
                )
            }
        }
        ProfileQrShareDialog(
            displayName = resolvedName,
            handle = selfProfile.handle,
            level = listeningSnapshot.level,
            streakDays = listeningSnapshot.currentStreakDays,
            avatarModel = avatarModel,
            bannerModel = bannerFile ?: cloudBannerPosterUrl ?: cloudBannerUrl ?: avatarModel,
            accentColor = accentColor,
            profileLink = shareLink,
            onDismiss = { showQrShare = false },
        )
    }

    if (confirmSignOut) {
        val activeSession = googleAccounts.firstOrNull { it.accountId == activeAccountId }
        val signingOutOneOfMany = googleAccounts.size > 1
        AlertDialog(
            onDismissRequest = { confirmSignOut = false },
            title = {
                Text(
                    if (signingOutOneOfMany) {
                        "Sign out of ${activeSession?.email?.ifBlank { activeSession.name } ?: "this account"}?"
                    } else {
                        "Sign out of YouTube Music?"
                    },
                )
            },
            text = {
                Text(
                    if (signingOutOneOfMany) {
                        "This account will be removed and Ame will switch to your other signed-in account. Its listening stats stay saved if you sign back in later."
                    } else {
                        "Your YouTube Music session will be signed out. Your local profile photo, background, and listening stats stay saved on this device."
                    },
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmSignOut = false
                        onSignOut()
                    },
                ) {
                    Text(
                        text = stringResource(R.string.sign_out),
                        color = Color(0xFFEF4444),
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmSignOut = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
}

/**
 * Native Ame frosted drawer ([PlayerDrawer]) for customizing the local Profile
 * avatar, background photo/GIF/video, display name, and bio. Automatically
 * dismisses back to the Profile page as soon as new media is picked.
 */
@Composable
fun ProfileCustomizeDrawer(
    hazeState: HazeState,
    account: Account?,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val selfProfile by ProfileStore.self.collectAsStateWithLifecycle()
    var draftName by remember(selfProfile.customName) { mutableStateOf(selfProfile.customName) }
    var draftHandle by remember(selfProfile.handle) { mutableStateOf(selfProfile.handle) }
    var draftBio by remember(selfProfile.bio) { mutableStateOf(selfProfile.bio) }
    var draftIsPublic by remember(selfProfile.isPublic) { mutableStateOf(selfProfile.isPublic) }
    var pickingTarget by remember { mutableStateOf<MediaTarget?>(null) }
    var pendingCrop by remember { mutableStateOf<PendingCrop?>(null) }

    var handleCheck by remember { mutableStateOf<HandleCheckResult?>(null) }
    var checkingHandle by remember { mutableStateOf(false) }
    var isSaving by remember { mutableStateOf(false) }
    var saveError by remember { mutableStateOf<String?>(null) }

    var listeningSnapshot by remember { mutableStateOf(ProfileListeningSnapshot.empty()) }
    LaunchedEffect(Unit) {
        listeningSnapshot = ListeningStats.profileSnapshot()
    }

    LaunchedEffect(draftHandle, selfProfile.handle, selfProfile.isCloudLinked) {
        val cleaned = draftHandle.trim().lowercase().removePrefix("@")
        saveError = null
        if (cleaned.isEmpty()) {
            checkingHandle = false
            handleCheck = null
            return@LaunchedEffect
        }
        if (selfProfile.isCloudLinked && cleaned == selfProfile.handle.lowercase()) {
            checkingHandle = false
            handleCheck = HandleCheckResult(available = true, normalized = cleaned, reason = "Your current @username")
            return@LaunchedEffect
        }
        if (cleaned.length < 3 || !cleaned.matches(Regex("^[a-z0-9._]{3,24}$"))) {
            checkingHandle = false
            handleCheck = HandleCheckResult(
                available = false,
                normalized = cleaned,
                reason = "3–24 chars: lowercase letters, numbers, _ or .",
            )
            return@LaunchedEffect
        }
        checkingHandle = true
        delay(320)
        val res = ProfileCloudApi.checkHandle(cleaned)
        checkingHandle = false
        handleCheck = res.getOrElse {
            HandleCheckResult(available = false, normalized = cleaned, reason = "Offline — check connection")
        }
    }

    val mediaPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        val target = pickingTarget ?: return@rememberLauncherForActivityResult
        pickingTarget = null
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val isAnimated = ProfileStore.isAnimatedMedia(context, uri)
            if (!isAnimated) {
                // Static photo: open interactive pinch/drag cropper so user picks exact framing!
                pendingCrop = PendingCrop(uri = uri, target = target)
                return@launch
            }
            val savedPath = when (target) {
                MediaTarget.AVATAR -> ProfileStore.saveCustomAvatar(context, uri)
                MediaTarget.BANNER -> ProfileStore.saveCustomBanner(context, uri)
            }
            if (savedPath != null) {
                if (ProfileStore.self.value.isCloudLinked) {
                    val isAvatar = target == MediaTarget.AVATAR
                    val upload = ProfileCloudApi.uploadMedia(context, File(savedPath), isAvatar = isAvatar)
                    upload.onSuccess { res ->
                        if (res?.downgradedAnimatedToStill == true) {
                            Toast.makeText(
                                context,
                                "Large animation saved locally & optimized for friends",
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                    }
                }
                onDismiss()
            } else {
                Toast.makeText(context, "Could not load selected media", Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun launchPicker(target: MediaTarget) {
        pickingTarget = target
        mediaPicker.launch(
            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo),
        )
    }

    // PlayerDrawer renders over MenuFrostDark, so always use crisp light-on-dark typography & field colors.
    val primaryText = Color.White
    val secondaryText = Color.White.copy(alpha = 0.68f)
    val baseSurface = Color(0xFF0E0E12)
    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedTextColor = Color.White,
        unfocusedTextColor = Color.White,
        focusedLabelColor = Color.White.copy(alpha = 0.85f),
        unfocusedLabelColor = Color.White.copy(alpha = 0.60f),
        focusedPlaceholderColor = Color.White.copy(alpha = 0.42f),
        unfocusedPlaceholderColor = Color.White.copy(alpha = 0.42f),
        focusedPrefixColor = Color.White.copy(alpha = 0.80f),
        unfocusedPrefixColor = Color.White.copy(alpha = 0.65f),
        focusedBorderColor = Color.White.copy(alpha = 0.85f),
        unfocusedBorderColor = Color.White.copy(alpha = 0.28f),
        cursorColor = Color.White,
    )
    val cleanedHandle = draftHandle.trim().lowercase().removePrefix("@")
    val handleBlocked = cleanedHandle.isNotEmpty() && (checkingHandle || handleCheck?.available == false)

    PlayerDrawer(
        hazeState = hazeState,
        title = "Customize Profile",
        onDismiss = onDismiss,
        maxHeight = 680.dp,
        scrollable = true,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = { launchPicker(MediaTarget.AVATAR) },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.28f)),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
                ) {
                    Icon(Icons.Rounded.PhotoLibrary, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Avatar / GIF", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                OutlinedButton(
                    onClick = { launchPicker(MediaTarget.BANNER) },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.28f)),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
                ) {
                    Icon(Icons.Rounded.Wallpaper, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Bg / GIF / Video", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }

            if (selfProfile.hasCustomAvatar || selfProfile.hasCustomBanner) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (selfProfile.hasCustomAvatar) {
                        TextButton(
                            onClick = {
                                ProfileStore.clearCustomAvatar()
                                if (selfProfile.isCloudLinked) {
                                    scope.launch { ProfileCloudApi.deleteMedia(isAvatar = true) }
                                }
                                onDismiss()
                            },
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Reset Avatar")
                        }
                    }
                    if (selfProfile.hasCustomBanner) {
                        TextButton(
                            onClick = {
                                ProfileStore.clearCustomBanner()
                                if (selfProfile.isCloudLinked) {
                                    scope.launch { ProfileCloudApi.deleteMedia(isAvatar = false) }
                                }
                                onDismiss()
                            },
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Reset Bg")
                        }
                    }
                }
            }

            OutlinedTextField(
                value = draftName,
                onValueChange = { draftName = it.take(40) },
                label = { Text("Display name") },
                placeholder = { Text(account?.name ?: "Ame Listener") },
                singleLine = true,
                colors = fieldColors,
                modifier = Modifier.fillMaxWidth(),
            )

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                OutlinedTextField(
                    value = draftHandle,
                    onValueChange = { input ->
                        draftHandle = input
                            .lowercase()
                            .replace(" ", "")
                            .filter { it in 'a'..'z' || it in '0'..'9' || it == '_' || it == '.' }
                            .take(24)
                    },
                    label = { Text("Username") },
                    placeholder = { Text("pick_a_handle") },
                    prefix = { Text("@") },
                    colors = fieldColors,
                    trailingIcon = {
                        when {
                            checkingHandle -> CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = Color.White,
                            )
                            handleCheck?.available == true -> Icon(
                                imageVector = Icons.Rounded.CheckCircle,
                                contentDescription = "Available",
                                tint = Color(0xFF34C759),
                                modifier = Modifier.size(18.dp),
                            )
                            handleCheck?.available == false -> Icon(
                                imageVector = Icons.Rounded.ErrorOutline,
                                contentDescription = "Unavailable",
                                tint = Color(0xFFEF4444),
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    },
                    isError = handleCheck?.available == false,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                val statusText = when {
                    checkingHandle -> "Checking availability…"
                    handleCheck != null -> {
                        val h = handleCheck!!
                        if (h.available) h.reason ?: "@${h.normalized} is available"
                        else h.reason ?: "Username unavailable"
                    }
                    else -> "Claim a @username so friends can find & add you"
                }
                val statusColor = when {
                    handleCheck?.available == true -> Color(0xFF34C759)
                    handleCheck?.available == false -> Color(0xFFEF4444)
                    else -> secondaryText
                }
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.labelSmall,
                    color = statusColor,
                    modifier = Modifier.padding(start = 4.dp),
                )
            }

            OutlinedTextField(
                value = draftBio,
                onValueChange = { draftBio = it.take(96) },
                label = { Text("Bio or music vibe") },
                maxLines = 2,
                colors = fieldColors,
                modifier = Modifier.fillMaxWidth(),
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(primaryText.copy(alpha = 0.05f))
                    .clickable { draftIsPublic = !draftIsPublic }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Public Profile",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = primaryText,
                    )
                    Text(
                        text = "Allow listeners to find you by @username & view stats",
                        style = MaterialTheme.typography.labelSmall,
                        color = secondaryText,
                    )
                }
                IosSwitch(
                    checked = draftIsPublic,
                    onCheckedChange = { draftIsPublic = it },
                )
            }

            if (saveError != null) {
                Text(
                    text = saveError!!,
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFFEF4444),
                )
            }

            Button(
                enabled = !isSaving && !handleBlocked,
                onClick = {
                    val effectiveName = draftName.trim().ifBlank { account?.name ?: "Ame Listener" }
                    ProfileStore.updateIdentity(
                        customName = draftName,
                        handle = cleanedHandle.ifBlank { selfProfile.handle },
                        bio = draftBio,
                        isPublic = draftIsPublic,
                    )
                    if (cleanedHandle.isBlank() && !selfProfile.isCloudLinked) {
                        onDismiss()
                        return@Button
                    }
                    scope.launch {
                        isSaving = true
                        saveError = null
                        val freshStats = ListeningStats.profileSnapshot()
                        val result = if (!selfProfile.isCloudLinked) {
                            ProfileCloudApi.registerProfile(
                                context = context,
                                handle = cleanedHandle,
                                displayName = effectiveName,
                                bio = draftBio,
                                accentColorHex = selfProfile.accentColorHex,
                                avatarExternalUrl = account?.thumbnailUrl,
                                isPublic = draftIsPublic,
                                stats = freshStats,
                            )
                        } else {
                            ProfileCloudApi.syncSelfProfile(
                                context = context,
                                displayName = effectiveName,
                                handle = cleanedHandle.ifBlank { null },
                                bio = draftBio,
                                accentColorHex = selfProfile.accentColorHex,
                                avatarExternalUrl = account?.thumbnailUrl,
                                isPublic = draftIsPublic,
                                stats = freshStats,
                                force = true,
                            )
                        }
                        isSaving = false
                        result.onSuccess {
                            Toast.makeText(
                                context,
                                if (!selfProfile.isCloudLinked) "Profile live as @$cleanedHandle" else "Profile synced",
                                Toast.LENGTH_SHORT,
                            ).show()
                            onDismiss()
                        }.onFailure { err ->
                            saveError = err.message ?: "Could not sync profile right now"
                        }
                    }
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = primaryText,
                    contentColor = baseSurface,
                ),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
            ) {
                if (isSaving) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = baseSurface,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("Syncing…", fontWeight = FontWeight.SemiBold)
                } else {
                    Text(
                        text = if (!selfProfile.isCloudLinked && cleanedHandle.isNotBlank()) "Claim @$cleanedHandle & Save" else "Save Changes",
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }

            Spacer(Modifier.height(12.dp))
        }
    }

    val cropReq = pendingCrop
    if (cropReq != null) {
        ProfileImageCropDialog(
            sourceUri = cropReq.uri,
            isAvatar = cropReq.target == MediaTarget.AVATAR,
            onCancel = { pendingCrop = null },
            onUseOriginal = {
                val target = cropReq.target
                val uri = cropReq.uri
                pendingCrop = null
                scope.launch {
                    val savedPath = when (target) {
                        MediaTarget.AVATAR -> ProfileStore.saveCustomAvatar(context, uri)
                        MediaTarget.BANNER -> ProfileStore.saveCustomBanner(context, uri)
                    }
                    if (savedPath != null) {
                        if (ProfileStore.self.value.isCloudLinked) {
                            ProfileCloudApi.uploadMedia(
                                context = context,
                                localFile = File(savedPath),
                                isAvatar = target == MediaTarget.AVATAR,
                            )
                        }
                        onDismiss()
                    } else {
                        Toast.makeText(context, "Could not save original image", Toast.LENGTH_SHORT).show()
                    }
                }
            },
            onCropped = { croppedBitmap ->
                val target = cropReq.target
                pendingCrop = null
                scope.launch {
                    val savedPath = when (target) {
                        MediaTarget.AVATAR -> ProfileStore.saveCroppedAvatar(context, croppedBitmap)
                        MediaTarget.BANNER -> ProfileStore.saveCroppedBanner(context, croppedBitmap)
                    }
                    croppedBitmap.recycle()
                    if (savedPath != null) {
                        if (ProfileStore.self.value.isCloudLinked) {
                            ProfileCloudApi.uploadMedia(
                                context = context,
                                localFile = File(savedPath),
                                isAvatar = target == MediaTarget.AVATAR,
                            )
                        }
                        onDismiss()
                    } else {
                        Toast.makeText(context, "Could not save cropped image", Toast.LENGTH_SHORT).show()
                    }
                }
            },
        )
    }
}

private enum class MediaTarget { AVATAR, BANNER }
private data class PendingCrop(val uri: Uri, val target: MediaTarget)

private data class AdaptiveProfileTheme(
    val hasAdaptedColor: Boolean,
    val bodyBackdrop: Color,
    val isDarkPage: Boolean,
    val accentColor: Color,
    val cardSurface: Color,
    val cardBorder: BorderStroke,
    val heatTiers: List<Color>,
    val primaryText: Color,
    val secondaryText: Color,
    val subtleAccentIconTint: Color,
)

private fun Color.rgbChroma(): Float =
    maxOf(red, green, blue) - minOf(red, green, blue)

/**
 * Derives a cohesive, high-craft adaptive profile theme from the banner/avatar palette.
 * Prevents greyish bottom edges (e.g. dark steel/armor scenes) from turning the entire
 * page muddy grey or falling back to a clashing multi-color rainbow heatmap.
 */
private fun resolveAdaptiveProfileTheme(
    palette: com.abhishek.ame.music.ui.theme.ArtworkPalette,
    hasCustomMedia: Boolean,
    fallbackAccent: Color? = null,
): AdaptiveProfileTheme {
    val washChroma = palette.wash.rgbChroma()
    val bgChroma = palette.background.rgbChroma()
    val accentChroma = palette.accent.rgbChroma()

    val hasStrongAccent = hasCustomMedia && accentChroma >= 0.035f
    val hasChromaticBg = hasCustomMedia && bgChroma >= 0.032f
    val hasChromaticWash = hasCustomMedia && washChroma >= 0.032f
    val hasAdaptedColor = hasStrongAccent || hasChromaticBg || hasChromaticWash

    val baseDark = palette.background.luminance() < 0.35f
    val bodyBackdrop = when {
        !hasCustomMedia -> palette.wash
        hasChromaticBg && !hasChromaticWash -> {
            // Banner has a real color mood but its bottom strip is dark/greyish:
            // stay anchored to the rich dominant color rather than dull grey.
            val blended = lerp(palette.background, palette.wash, 0.14f)
            if (hasStrongAccent) lerp(blended, palette.accent, if (baseDark) 0.06f else 0.04f) else blended
        }
        !hasChromaticBg && !hasChromaticWash && hasStrongAccent -> {
            // Dark/greyish scene (e.g. Iron Man helmet) with a real accent highlight:
            // deepen muddy grey into sleek tinted obsidian infused with the accent.
            if (baseDark) {
                val deep = lerp(palette.background, Color(0xFF0A0A0F), 0.44f)
                lerp(deep, palette.accent, 0.11f)
            } else {
                lerp(palette.background, palette.accent, 0.07f)
            }
        }
        !hasChromaticBg && !hasChromaticWash -> {
            // Pure monochrome / black-and-white imagery: crisp deep obsidian or clean alabaster.
            if (baseDark) lerp(palette.background, Color(0xFF0B0B10), 0.36f)
            else lerp(palette.background, Color(0xFFF5F6F8), 0.30f)
        }
        else -> {
            // Rich chromatic banner & bottom edge (e.g. Doctor Doom): harmonious blend.
            lerp(palette.background, palette.wash, 0.26f)
        }
    }

    val isDarkPage = bodyBackdrop.luminance() < 0.35f
    val accentColor = when {
        hasStrongAccent -> palette.accent
        hasCustomMedia -> {
            // Monochrome/steel image: sleek platinum/graphite accent that matches the image.
            if (isDarkPage) lerp(palette.onBackground, Color(0xFFDDE2EB), 0.35f)
            else lerp(palette.onBackground, Color(0xFF262B34), 0.35f)
        }
        fallbackAccent != null && fallbackAccent.rgbChroma() >= 0.04f -> fallbackAccent
        else -> palette.accent
    }

    val cardSurface = if (!hasAdaptedColor) {
        if (isDarkPage) lerp(bodyBackdrop, Color.White, 0.075f)
        else lerp(bodyBackdrop, Color.White, 0.48f)
    } else if (isDarkPage) {
        val base = lerp(palette.elevated, bodyBackdrop, 0.36f)
        lerp(base, accentColor, 0.065f)
    } else {
        val base = lerp(Color.White, palette.elevated, 0.40f)
        lerp(base, accentColor, 0.045f)
    }

    val cardBorder = run {
        val rim = if (hasAdaptedColor) lerp(palette.onBackground, accentColor, 0.42f) else palette.onBackground
        BorderStroke(0.75.dp, rim.copy(alpha = if (isDarkPage) 0.18f else 0.14f))
    }

    // Heatmap always harmonizes with the profile's actual adaptive palette (never random rainbow colors).
    val heatTiers = if (hasStrongAccent || !hasCustomMedia) {
        val tierAccent = if (accentColor.rgbChroma() >= 0.035f) accentColor else palette.accent
        listOf(
            lerp(cardSurface, tierAccent, if (isDarkPage) 0.32f else 0.28f),
            lerp(cardSurface, tierAccent, if (isDarkPage) 0.56f else 0.52f),
            tierAccent,
            lerp(tierAccent, if (isDarkPage) Color.White else Color.Black, if (isDarkPage) 0.34f else 0.24f),
        )
    } else {
        // Monochrome / steel banner -> sleek 4-step platinum / graphite tonal ramp
        val monoPeak = if (isDarkPage) Color(0xFFECEFF4) else Color(0xFF1E222A)
        listOf(
            lerp(cardSurface, monoPeak, 0.24f),
            lerp(cardSurface, monoPeak, 0.46f),
            lerp(cardSurface, monoPeak, 0.70f),
            lerp(cardSurface, monoPeak, 0.92f),
        )
    }

    val primaryText = palette.onBackground
    val secondaryText = palette.onBackgroundVariant
    val subtleAccentIconTint = if (hasAdaptedColor) lerp(secondaryText, accentColor, 0.48f) else secondaryText

    return AdaptiveProfileTheme(
        hasAdaptedColor = hasAdaptedColor,
        bodyBackdrop = bodyBackdrop,
        isDarkPage = isDarkPage,
        accentColor = accentColor,
        cardSurface = cardSurface,
        cardBorder = cardBorder,
        heatTiers = heatTiers,
        primaryText = primaryText,
        secondaryText = secondaryText,
        subtleAccentIconTint = subtleAccentIconTint,
    )
}

@OptIn(ExperimentalHazeApi::class)
@Composable
private fun ProfileHeroBannerBackdrop(
    bannerModel: Any?,
    pageWash: Color,
    accentColor: Color,
    primaryText: Color,
    useProgressiveBlur: Boolean,
    modifier: Modifier = Modifier,
    posterModel: Any? = null,
) {
    val bannerHaze = remember { HazeState() }
    val bannerExt = remember(bannerModel) {
        when (bannerModel) {
            is File -> bannerModel.extension.lowercase()
            is String -> bannerModel.substringBefore('?').substringAfterLast('.', "").lowercase()
            else -> ""
        }
    }
    val isVideo = bannerExt in ProfileStore.VIDEO_EXTENSIONS
    val isGif = bannerExt == "gif"
    val usesAndroidViewSurface = isVideo || isGif

    Box(modifier = modifier.clipToBounds()) {
        if (bannerModel != null) {
            // For Compose-rendered static images, apply a true offscreen DstIn alpha mask
            // so pixels dissolve to 0% alpha over ANY background gradient with zero hard seam.
            val maskModifier = if (!usesAndroidViewSurface) {
                Modifier
                    .fillMaxSize()
                    .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
                    .drawWithContent {
                        drawContent()
                        drawRect(
                            brush = Brush.verticalGradient(
                                0.00f to Color.Black,
                                0.36f to Color.Black,
                                0.54f to Color.Black.copy(alpha = 0.84f),
                                0.70f to Color.Black.copy(alpha = 0.46f),
                                0.84f to Color.Black.copy(alpha = 0.14f),
                                0.94f to Color.Black.copy(alpha = 0.03f),
                                1.00f to Color.Transparent,
                            ),
                            blendMode = BlendMode.DstIn,
                        )
                    }
            } else {
                Modifier.fillMaxSize()
            }

            Box(modifier = maskModifier) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .hazeSource(state = bannerHaze),
                ) {
                    ProfileMediaSurface(
                        model = bannerModel,
                        contentDescription = null,
                        allowAnimated = true,
                        animateOnce = false,
                        posterModel = posterModel,
                        modifier = Modifier.fillMaxSize(),
                    )
                }

                if (useProgressiveBlur) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .height(175.dp)
                            .hazeEffect(state = bannerHaze) {
                                backgroundColor = Color.Transparent
                                tints = emptyList()
                                blurRadius = 28.dp
                                noiseFactor = 0f
                                inputScale = HazeInputScale.Fixed(0.33f)
                                progressive = HazeProgressive.verticalGradient(
                                    easing = EaseInOut,
                                    startIntensity = 0f,
                                    endIntensity = 1f,
                                )
                            },
                    )
                } else if (!usesAndroidViewSurface && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    AsyncImage(
                        model = bannerModel,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .height(150.dp)
                            .blur(24.dp, BlurredEdgeTreatment.Rectangle),
                    )
                }
            }

            // For static images, BlendMode.DstIn already dissolved the banner pixels cleanly to
            // 0% alpha (zero seam over any backdrop!). Only draw a subtle top vignette for legibility.
            // For AndroidView GIF/video surfaces (which bypass DstIn), dissolve into [pageWash].
            Box(
                Modifier
                    .fillMaxSize()
                    .background(
                        if (!usesAndroidViewSurface) {
                            Brush.verticalGradient(
                                0.00f to pageWash.copy(alpha = 0.14f),
                                0.24f to Color.Transparent,
                                1.00f to Color.Transparent,
                            )
                        } else {
                            Brush.verticalGradient(
                                0.00f to pageWash.copy(alpha = 0.12f),
                                0.34f to Color.Transparent,
                                0.56f to pageWash.copy(alpha = 0.36f),
                                0.74f to pageWash.copy(alpha = 0.76f),
                                0.88f to pageWash.copy(alpha = 0.95f),
                                0.96f to pageWash.copy(alpha = 0.99f),
                                1.00f to pageWash,
                            )
                        },
                    ),
            )
        } else {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(
                        Brush.radialGradient(
                            colors = listOf(
                                accentColor.copy(alpha = 0.22f),
                                primaryText.copy(alpha = 0.05f),
                                pageWash,
                            ),
                            center = Offset(540f, 180f),
                            radius = 780f,
                        ),
                    ),
            )
        }
    }
}

@Composable
private fun ProfileStatColumn(
    icon: ImageVector,
    iconTint: Color,
    value: String,
    label: String,
    valueColor: Color,
    labelColor: Color,
    rankBadge: String? = null,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.padding(horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Text(
            text = value,
            style = MaterialTheme.typography.titleLarge.copy(
                fontWeight = FontWeight.Bold,
                fontSize = 21.sp,
                fontFeatureSettings = "tnum",
            ),
            color = valueColor,
            textAlign = TextAlign.Center,
            maxLines = 1,
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(13.dp),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = labelColor,
                maxLines = 1,
            )
        }
        if (rankBadge != null) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(iconTint.copy(alpha = 0.16f))
                    .padding(horizontal = 8.dp, vertical = 2.dp),
            ) {
                Text(
                    text = rankBadge,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = iconTint,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun ListeningHeatmapCard(
    days: List<ProfileDayActivity>,
    activeDaysTotal: Int,
    heatTiers: List<Color>,
    containerColor: Color,
    cardBorder: BorderStroke,
    accentColor: Color,
    primaryText: Color,
    secondaryText: Color,
) {
    val tier1 = heatTiers.getOrElse(0) { HEAT_BOLD_TIER_1 }
    val tier2 = heatTiers.getOrElse(1) { HEAT_BOLD_TIER_2 }
    val tier3 = heatTiers.getOrElse(2) { HEAT_BOLD_TIER_3 }
    val tier4 = heatTiers.getOrElse(3) { HEAT_BOLD_TIER_4 }
    val weeks = remember(days) {
        val count = days.size / 7
        (0 until count).map { weekIdx ->
            val start = weekIdx * 7
            days.subList(start, start + 7)
        }
    }
    var selectedCell by remember(days) {
        mutableStateOf(days.lastOrNull { it.isToday } ?: days.lastOrNull())
    }
    val today = remember { LocalDate.now() }
    val dateFormatter = remember { DateTimeFormatter.ofPattern("MMM d", Locale.getDefault()) }
    val rowLabels = remember { listOf("S", "M", "T", "W", "T", "F", "S") }

    val heatScrollState = rememberScrollState()
    LaunchedEffect(weeks.size) {
        heatScrollState.scrollTo(heatScrollState.maxValue)
    }
    val monthFormatter = remember { DateTimeFormatter.ofPattern("MMM", Locale.getDefault()) }
    val cellSize = 15.dp
    val cellGap = 4.dp
    val monthRowHeight = 16.dp

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = containerColor,
        border = cardBorder,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Listening Activity",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = primaryText,
                )
                val infoText = selectedCell?.let { cell ->
                    val label = if (cell.isToday) "Today" else cell.date.format(dateFormatter)
                    when {
                        cell.date.isAfter(today) -> label
                        cell.seconds <= 0 -> "$label · 0 min"
                        cell.seconds < 60 -> "$label · <1 min"
                        else -> "$label · ${cell.seconds / 60} min"
                    }
                } ?: "$activeDaysTotal active days"
                Text(
                    text = infoText,
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                    color = accentColor,
                )
            }

            // Pixel-aligned day-of-week column + smoothly scrollable multi-month/year grid
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(cellGap),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Spacer(Modifier.height(monthRowHeight))
                    rowLabels.forEach { letter ->
                        Box(
                            modifier = Modifier.height(cellSize),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = letter,
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                color = secondaryText,
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier
                        .weight(1f)
                        .horizontalScroll(heatScrollState),
                    horizontalArrangement = Arrangement.spacedBy(cellGap),
                ) {
                    weeks.forEachIndexed { wIdx, week ->
                        val firstDay = week.first().date
                        val prevMonth = weeks.getOrNull(wIdx - 1)?.first()?.date?.month
                        val showMonth = wIdx == 0 || firstDay.month != prevMonth
                        Column(
                            verticalArrangement = Arrangement.spacedBy(cellGap),
                            horizontalAlignment = Alignment.Start,
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(cellSize)
                                    .height(monthRowHeight),
                                contentAlignment = Alignment.CenterStart,
                            ) {
                                if (showMonth) {
                                    Text(
                                        text = firstDay.format(monthFormatter),
                                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp),
                                        color = secondaryText,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Visible,
                                    )
                                }
                            }
                            week.forEach { cell ->
                                val isFuture = cell.date.isAfter(today)
                                val cellColor = when {
                                    isFuture -> primaryText.copy(alpha = 0.04f)
                                    cell.seconds <= 0 -> primaryText.copy(alpha = 0.09f)
                                    cell.seconds < 15 * 60 -> tier1
                                    cell.seconds < 45 * 60 -> tier2
                                    cell.seconds < 90 * 60 -> tier3
                                    else -> tier4
                                }
                                val isSelected = selectedCell?.date == cell.date
                                Box(
                                    modifier = Modifier
                                        .size(cellSize)
                                        .clip(RoundedCornerShape(3.5.dp))
                                        .background(cellColor)
                                        .then(
                                            when {
                                                isSelected -> Modifier.border(
                                                    1.3.dp,
                                                    primaryText,
                                                    RoundedCornerShape(3.5.dp),
                                                )
                                                cell.isToday -> Modifier.border(
                                                    1.dp,
                                                    accentColor.copy(alpha = 0.85f),
                                                    RoundedCornerShape(3.5.dp),
                                                )
                                                else -> Modifier
                                            },
                                        )
                                        .clickable(enabled = !isFuture) {
                                            selectedCell = cell
                                        },
                                )
                            }
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (weeks.size > 16) "Swipe to explore history" else "$activeDaysTotal total active days",
                    style = MaterialTheme.typography.labelSmall,
                    color = secondaryText,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = "Less",
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                        color = secondaryText,
                    )
                    listOf(
                        primaryText.copy(alpha = 0.09f),
                        tier1,
                        tier2,
                        tier3,
                        tier4,
                    ).forEach { swatch ->
                        Box(
                            modifier = Modifier
                                .size(9.dp)
                                .clip(RoundedCornerShape(2.5.dp))
                                .background(swatch),
                        )
                    }
                    Text(
                        text = "More",
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                        color = secondaryText,
                    )
                }
            }
        }
    }
}

@Composable
private fun PlaysAndDaysStatBoxes(
    totalPlays: Int,
    activeDays: Int,
    containerColor: Color,
    cardBorder: BorderStroke,
    accentColor: Color,
    primaryText: Color,
    secondaryText: Color,
) {
    val playsFormatted = remember(totalPlays) { String.format(Locale.US, "%,d", totalPlays) }
    val daysFormatted = remember(activeDays) { String.format(Locale.US, "%,d", activeDays) }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = containerColor,
            border = cardBorder,
            modifier = Modifier.weight(1f),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(accentColor.copy(alpha = 0.15f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = SfIcons.PlayCircle,
                        contentDescription = null,
                        tint = accentColor,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Text(
                        text = playsFormatted,
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontWeight = FontWeight.Bold,
                            fontFeatureSettings = "tnum",
                        ),
                        color = primaryText,
                        maxLines = 1,
                    )
                    Text(
                        text = "Plays",
                        style = MaterialTheme.typography.labelSmall,
                        color = secondaryText,
                    )
                }
            }
        }
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = containerColor,
            border = cardBorder,
            modifier = Modifier.weight(1f),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(accentColor.copy(alpha = 0.15f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = SfIcons.History,
                        contentDescription = null,
                        tint = accentColor,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Text(
                        text = daysFormatted,
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontWeight = FontWeight.Bold,
                            fontFeatureSettings = "tnum",
                        ),
                        color = primaryText,
                        maxLines = 1,
                    )
                    Text(
                        text = "Active Days",
                        style = MaterialTheme.typography.labelSmall,
                        color = secondaryText,
                    )
                }
            }
        }
    }
}

@Composable
private fun StreakAndLevelCard(
    streakDays: Int,
    level: Int,
    totalMinutes: Long,
    topArtist: String?,
    containerColor: Color,
    cardBorder: BorderStroke,
    accentColor: Color,
    primaryText: Color,
    secondaryText: Color,
    onClick: () -> Unit,
) {
    val isMaxLevel = level >= ListeningStats.MAX_LEVEL
    val minsInCurrentLevel = (totalMinutes % MINUTES_PER_LEVEL).toInt()
    val progress = if (isMaxLevel) 1f else (minsInCurrentLevel.toFloat() / MINUTES_PER_LEVEL.toFloat()).coerceIn(0.05f, 1f)
    val minsToNext = (MINUTES_PER_LEVEL - minsInCurrentLevel).toInt()
    val hoursText = remember(totalMinutes) {
        val hrs = totalMinutes / 60.0
        if (hrs >= 10) String.format(Locale.US, "%.0f hrs", hrs)
        else String.format(Locale.US, "%.1f hrs", hrs)
    }
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = containerColor,
        border = cardBorder,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .clickable(onClick = onClick),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Text(
                        text = if (streakDays > 0) "Keep it up! · $streakDays-day streak" else "${levelTierTag(level)} · Replay",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = primaryText,
                    )
                    Text(
                        text = listOfNotNull(
                            hoursText,
                            topArtist?.let { "Top: $it" },
                        ).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = secondaryText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.width(12.dp))
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(accentColor.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.EmojiEvents,
                        contentDescription = stringResource(R.string.replay),
                        tint = accentColor,
                        modifier = Modifier.size(23.dp),
                    )
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "Level $level · ${levelTierTag(level)}",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = primaryText,
                    )
                    Text(
                        text = if (isMaxLevel) "MAX · God Tier" else "${minsToNext}m to Lv.${level + 1}",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isMaxLevel) accentColor else secondaryText,
                    )
                }
                LinearProgressIndicator(
                    progress = { progress },
                    color = accentColor,
                    trackColor = primaryText.copy(alpha = 0.14f),
                    strokeCap = StrokeCap.Round,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(999.dp)),
                )
            }
        }
    }
}

@Composable
private fun AccountIntegrationsCard(
    avatarModel: Any?,
    connectedCount: Int,
    containerColor: Color,
    cardBorder: BorderStroke,
    accentColor: Color,
    primaryText: Color,
    secondaryText: Color,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = containerColor,
        border = cardBorder,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(accentColor.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center,
            ) {
                if (avatarModel != null) {
                    ProfileMediaSurface(
                        model = avatarModel,
                        contentDescription = null,
                        allowAnimated = false,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Icon(
                        imageVector = SfIcons.ManageAccounts,
                        contentDescription = null,
                        tint = primaryText,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.account_scrobbling),
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = primaryText,
                )
                Text(
                    text = "$connectedCount services connected",
                    style = MaterialTheme.typography.bodySmall,
                    color = secondaryText,
                )
            }
            Icon(
                imageVector = SfIcons.ChevronRight,
                contentDescription = null,
                tint = secondaryText,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun CompactAppTile(
    icon: ImageVector,
    title: String,
    containerColor: Color,
    cardBorder: BorderStroke,
    accentColor: Color,
    contentColor: Color,
    onClick: () -> Unit,
    badgeText: String? = null,
    modifier: Modifier = Modifier,
) {
    val badgeContentColor = if (accentColor.luminance() > 0.45f) Color.Black else Color.White
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = containerColor,
        border = cardBorder,
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick),
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(accentColor.copy(alpha = 0.15f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = title,
                        tint = accentColor,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                    color = contentColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )
            }
            if (!badgeText.isNullOrBlank()) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 8.dp, end = 8.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(accentColor)
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = badgeText,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                        color = badgeContentColor,
                    )
                }
            }
        }
    }
}

@Composable
private fun CustomizeMediaButtonCard(
    hasCustomMedia: Boolean,
    containerColor: Color,
    cardBorder: BorderStroke,
    accentColor: Color,
    primaryText: Color,
    secondaryText: Color,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = containerColor,
        border = cardBorder,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(accentColor.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.PhotoLibrary,
                    contentDescription = null,
                    tint = accentColor,
                    modifier = Modifier.size(18.dp),
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = "Edit Photo & Background",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = primaryText,
                )
                Text(
                    text = if (hasCustomMedia) "Photo, GIF or video active" else "Supports photos, GIFs & short videos",
                    style = MaterialTheme.typography.bodySmall,
                    color = secondaryText,
                )
            }
            Icon(
                imageVector = SfIcons.ChevronRight,
                contentDescription = null,
                tint = secondaryText,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun ListenAsAndAuthSection(
    signedIn: Boolean,
    channelName: String?,
    googleAccounts: List<GoogleAccountSession>,
    activeAccountId: String?,
    activeProfileId: String?,
    expanded: Boolean,
    containerColor: Color,
    cardBorder: BorderStroke,
    pageWash: Color,
    accentColor: Color,
    primaryText: Color,
    secondaryText: Color,
    onToggleExpand: () -> Unit,
    onSelectProfile: (String, String) -> Unit,
    onAddAccount: () -> Unit,
    onSignIn: () -> Unit,
    onRequestSignOut: () -> Unit,
) {
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "channel_dropdown_chevron",
    )

    if (signedIn) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = containerColor,
                border = cardBorder,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(onClick = onToggleExpand)
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .background(accentColor.copy(alpha = 0.15f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = SfIcons.SwitchAccount,
                                contentDescription = null,
                                tint = accentColor,
                                modifier = Modifier.size(19.dp),
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.listen_as),
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = primaryText,
                            )
                            Text(
                                text = channelName ?: stringResource(R.string.default_youtube_profile),
                                style = MaterialTheme.typography.bodySmall,
                                color = secondaryText,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Icon(
                            imageVector = Icons.Rounded.KeyboardArrowDown,
                            contentDescription = if (expanded) "Collapse" else "Expand",
                            tint = secondaryText,
                            modifier = Modifier
                                .size(22.dp)
                                .rotate(chevronRotation),
                        )
                    }

                    AnimatedVisibility(
                        visible = expanded,
                        enter = expandVertically() + fadeIn(),
                        exit = shrinkVertically() + fadeOut(),
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            HorizontalDivider(
                                thickness = 0.5.dp,
                                color = primaryText.copy(alpha = 0.1f),
                            )
                            if (googleAccounts.isEmpty()) {
                                Text(
                                    text = "Loading profiles...",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = secondaryText,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                                )
                            } else {
                                val showAccountHeaders = googleAccounts.size > 1
                                googleAccounts.forEach { acct ->
                                    if (showAccountHeaders) {
                                        val accountLabel = acct.email.ifBlank { acct.name }
                                        if (accountLabel.isNotBlank()) {
                                            Text(
                                                text = accountLabel,
                                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                                color = secondaryText,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 2.dp),
                                            )
                                        }
                                    }
                                    acct.profiles.forEach { profile ->
                                        val selected = acct.accountId == activeAccountId &&
                                            profile.profileId == activeProfileId
                                        ChannelDropdownRow(
                                            profile = profile,
                                            selected = selected,
                                            accentColor = accentColor,
                                            primaryText = primaryText,
                                            secondaryText = secondaryText,
                                            onClick = { onSelectProfile(acct.accountId, profile.profileId) },
                                        )
                                    }
                                }
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(onClick = onAddAccount)
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = SfIcons.AddAccount,
                                    contentDescription = null,
                                    tint = accentColor,
                                    modifier = Modifier.size(20.dp),
                                )
                                Spacer(Modifier.width(12.dp))
                                Text(
                                    text = stringResource(R.string.add_account),
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                    color = primaryText,
                                )
                            }
                        }
                    }
                }
            }

            Surface(
                shape = RoundedCornerShape(18.dp),
                color = containerColor,
                border = cardBorder,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .clickable(onClick = onRequestSignOut),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 15.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = SfIcons.Logout,
                        contentDescription = null,
                        tint = Color(0xFFEF4444),
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.sign_out),
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = Color(0xFFEF4444),
                    )
                }
            }
        }
    } else {
        val ctaContentColor = if (accentColor.luminance() > 0.45f) Color.Black else Color.White
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = accentColor,
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .clickable(onClick = onSignIn),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 15.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = SfIcons.Login,
                    contentDescription = null,
                    tint = ctaContentColor,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.sign_in),
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = ctaContentColor,
                )
            }
        }
    }
}

@Composable
private fun ChannelDropdownRow(
    profile: YouTubeProfile,
    selected: Boolean,
    accentColor: Color,
    primaryText: Color,
    secondaryText: Color,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(if (selected) accentColor.copy(alpha = 0.12f) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (profile.avatar != null) {
            AsyncImage(
                model = profile.avatar,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(30.dp)
                    .clip(CircleShape),
            )
        } else {
            Icon(
                imageVector = SfIcons.AccountPlaceholder,
                contentDescription = null,
                tint = secondaryText,
                modifier = Modifier.size(30.dp),
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = profile.name,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = primaryText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = profile.handle.ifBlank {
                    stringResource(if (profile.isBrandAccount) R.string.brand_account else R.string.personal)
                },
                style = MaterialTheme.typography.labelSmall,
                color = secondaryText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (selected) {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = stringResource(R.string.selected_account),
                tint = accentColor,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

/**
 * Full adaptive-color viewer for another Ame user's profile. Displays their
 * compressed edge-cached banner (static WebP, GIF, or short MP4), avatar,
 * `@username`, bio, friend actions, Plays/Level/Days, 14-week Listening
 * Heatmap, and Streak/Level progress.
 */
@Composable
fun FriendProfileScreen(
    friendId: String,
    scrollState: ScrollState,
    onRequireCloudProfile: () -> Unit,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current

    val selfProfile by ProfileStore.self.collectAsStateWithLifecycle()
    val reduceDynamicBlur by AppSettings.reduceDynamicBlur.collectAsStateWithLifecycle()
    val progressiveBlurSetting by AppSettings.progressiveBlur.collectAsStateWithLifecycle()

    var profile by remember(friendId) { mutableStateOf(ProfileStore.findFriend(friendId)) }
    var loading by remember(friendId) { mutableStateOf(profile == null) }
    var errorMsg by remember(friendId) { mutableStateOf<String?>(null) }
    var actionBusy by remember { mutableStateOf(false) }
    var confirmRemove by remember { mutableStateOf(false) }
    var showQrShare by remember { mutableStateOf(false) }

    LaunchedEffect(friendId) {
        val cached = ProfileStore.findFriend(friendId)
        if (cached != null) profile = cached
        if (cached != null && ProfileStore.isViewedProfileFresh(friendId)) {
            loading = false
            return@LaunchedEffect
        }
        val fetched = ProfileCloudApi.fetchProfile(friendId)
        loading = false
        fetched.onSuccess { fresh ->
            profile = fresh
            ProfileStore.cacheViewedProfile(fresh, markFresh = true)
        }.onFailure { err ->
            if (profile == null) {
                errorMsg = err.message ?: "Profile unavailable"
            }
        }
    }

    val current = profile
    if (current == null) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background),
            contentAlignment = Alignment.Center,
        ) {
            if (loading) {
                CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 2.5.dp)
            } else {
                Text(
                    text = errorMsg ?: "Profile not found",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        return
    }

    // Extract adaptive colors from friend's instant ~20 KB banner poster (or banner/avatar)
    // so colors resolve immediately on Frame 0 before any heavy GIF/MP4 finishes downloading.
    val bannerUrl = current.bannerUrl?.takeIf { it.isNotBlank() }
    val bannerPosterUrl = current.bannerPosterUrl?.takeIf { it.isNotBlank() }
    val avatarUrl = current.avatarUrl?.takeIf { it.isNotBlank() }
    val bannerExt = remember(bannerUrl) {
        bannerUrl?.substringBefore('?')?.substringAfterLast('.', "")?.lowercase().orEmpty()
    }
    var paletteSourceUrl by remember(bannerPosterUrl, bannerUrl, avatarUrl, bannerExt) {
        mutableStateOf(
            bannerPosterUrl
                ?: if (bannerUrl != null && bannerExt !in ProfileStore.VIDEO_EXTENSIONS) bannerUrl
                else avatarUrl,
        )
    }
    LaunchedEffect(bannerPosterUrl, bannerUrl, bannerExt) {
        if (bannerPosterUrl == null && bannerUrl != null && bannerExt in ProfileStore.VIDEO_EXTENSIONS) {
            val cachedVideo = ProfileCloudApi.resolveRemoteAnimatedFile(context, bannerUrl)
            if (cachedVideo != null) {
                val poster = ProfileStore.ensureVideoPoster(cachedVideo)
                if (poster != null && poster.isFile) {
                    paletteSourceUrl = poster.absolutePath
                }
            }
        }
    }

    val palette = rememberArtworkPalette(imageUrl = paletteSourceUrl)
    val fallbackAccent = remember(current.accentColorHex) { Color(current.accentColorHex) }
    val adaptedTheme = remember(palette, paletteSourceUrl, fallbackAccent) {
        resolveAdaptiveProfileTheme(
            palette = palette,
            hasCustomMedia = paletteSourceUrl != null,
            fallbackAccent = fallbackAccent,
        )
    }
    val hasAdaptedColor = adaptedTheme.hasAdaptedColor
    val bodyBackdrop = adaptedTheme.bodyBackdrop
    val isDarkPage = adaptedTheme.isDarkPage
    val accentColor = adaptedTheme.accentColor
    val accentContentColor = if (accentColor.luminance() > 0.45f) Color.Black else Color.White
    val cardSurface = adaptedTheme.cardSurface
    val cardBorder = adaptedTheme.cardBorder
    val heatTiers = adaptedTheme.heatTiers
    val primaryText = adaptedTheme.primaryText
    val secondaryText = adaptedTheme.secondaryText
    val subtleAccentIconTint = adaptedTheme.subtleAccentIconTint
    val heatmapDays = remember(current.heatmapCompact, current.weekActivityBits) {
        current.heatmapDays()
    }

    val maxPullPx = remember(density) { with(density) { 150.dp.toPx() } }
    val pullOffsetPx = remember { Animatable(0f) }
    var heroHeightPx by remember { mutableIntStateOf(0) }

    val stretchConnection = remember(scrollState, maxPullPx) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y < 0f && pullOffsetPx.value > 0f) {
                    val next = (pullOffsetPx.value + available.y).coerceAtLeast(0f)
                    val consumedY = next - pullOffsetPx.value
                    scope.launch { pullOffsetPx.snapTo(next) }
                    return Offset(0f, consumedY)
                }
                return Offset.Zero
            }

            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource,
            ): Offset {
                if (source == NestedScrollSource.UserInput && available.y > 0f && scrollState.value == 0) {
                    val fraction = (pullOffsetPx.value / maxPullPx).coerceIn(0f, 1f)
                    val delta = available.y * (0.48f * (1f - fraction * 0.7f))
                    val next = (pullOffsetPx.value + delta).coerceIn(0f, maxPullPx)
                    scope.launch { pullOffsetPx.snapTo(next) }
                    return Offset(0f, available.y)
                }
                return Offset.Zero
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                if (pullOffsetPx.value > 0f) {
                    pullOffsetPx.animateTo(
                        targetValue = 0f,
                        animationSpec = spring(
                            dampingRatio = Spring.DampingRatioNoBouncy,
                            stiffness = Spring.StiffnessMediumLow,
                        ),
                    )
                }
                return Velocity.Zero
            }
        }
    }

    val bannerHeightDp = remember(heroHeightPx, pullOffsetPx.value, density) {
        with(density) {
            val base = if (heroHeightPx > 0) heroHeightPx.toFloat() else 300.dp.toPx()
            // Extend 64dp past the hero row so the bottom alpha mask dissolves seamlessly
            // behind the stats row with zero hard horizontal crop line.
            (base + 64.dp.toPx() + pullOffsetPx.value).toDp()
        }
    }

    CompositionLocalProvider(LocalOverscrollFactory provides null) {
        val pageBackdropBrush = remember(bodyBackdrop, isDarkPage) {
            Brush.verticalGradient(
                0.00f to bodyBackdrop,
                0.55f to bodyBackdrop,
                1.00f to lerp(bodyBackdrop, if (isDarkPage) Color.Black else Color.White, 0.14f),
            )
        }
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(pageBackdropBrush)
                .nestedScroll(stretchConnection),
        ) {
            ProfileHeroBannerBackdrop(
                bannerModel = bannerUrl,
                posterModel = bannerPosterUrl,
                pageWash = bodyBackdrop,
                accentColor = accentColor,
                primaryText = primaryText,
                useProgressiveBlur = !reduceDynamicBlur && progressiveBlurSetting && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(bannerHeightDp)
                    .graphicsLayer {
                        translationY = -scrollState.value.toFloat()
                        val stretch = pullOffsetPx.value
                        if (stretch > 0f && heroHeightPx > 0) {
                            val scale = 1f + (stretch / heroHeightPx.toFloat()) * 0.14f
                            scaleX = scale
                            scaleY = scale
                            transformOrigin = TransformOrigin(0.5f, 0f)
                        }
                    },
            )

            // Ambient radial glow sits ABOVE the banner mask so it flows continuously
            // across the entire screen with zero horizontal seam at bannerHeightDp.
            if (hasAdaptedColor) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.radialGradient(
                                colors = listOf(
                                    accentColor.copy(alpha = if (isDarkPage) 0.11f else 0.08f),
                                    Color.Transparent,
                                ),
                                center = Offset(540f, 920f),
                                radius = 1150f,
                            ),
                        ),
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(scrollState)
                    .graphicsLayer { translationY = pullOffsetPx.value }
                    .padding(bottom = contentPadding.calculateBottomPadding() + 28.dp),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .onSizeChanged { heroHeightPx = it.height }
                        .padding(
                            top = topBarContentPadding() + 184.dp,
                            start = 18.dp,
                            end = 18.dp,
                            bottom = 16.dp,
                        ),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(82.dp)
                                .clip(CircleShape)
                                .background(cardSurface)
                                .border(
                                    1.5.dp,
                                    accentColor.copy(alpha = if (isDarkPage) 0.55f else 0.45f),
                                    CircleShape,
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (avatarUrl != null) {
                                ProfileMediaSurface(
                                    model = avatarUrl,
                                    contentDescription = current.displayName,
                                    allowAnimated = true,
                                    animateOnce = false,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            } else {
                                Text(
                                    text = current.displayName.firstOrNull()?.uppercaseChar()?.toString() ?: "A",
                                    style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
                                    color = primaryText,
                                )
                            }
                        }

                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = current.displayName,
                                style = MaterialTheme.typography.titleLarge.copy(
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 22.sp,
                                ),
                                color = primaryText,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (current.handle.isNotBlank()) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Text(
                                        text = "@${current.handle}",
                                        style = MaterialTheme.typography.bodyMedium.copy(
                                            fontWeight = FontWeight.Medium,
                                            fontSize = 14.sp,
                                        ),
                                        color = secondaryText,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (!current.isPublic) {
                                        Icon(
                                            imageVector = SfIcons.Lock,
                                            contentDescription = "Private",
                                            tint = secondaryText,
                                            modifier = Modifier.size(12.dp),
                                        )
                                    }
                                }
                            }
                            if (current.bio.isNotBlank()) {
                                Text(
                                    text = current.bio,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = secondaryText,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }

                Column(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    // ── Clean Top Stats Row: Level (with God/Tier) · Friends ───
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ProfileStatColumn(
                            icon = Icons.Rounded.CheckCircle,
                            iconTint = accentColor,
                            value = current.level.toString(),
                            label = "Level · ${levelTierTag(current.level)}",
                            valueColor = primaryText,
                            labelColor = if (current.level >= ListeningStats.MAX_LEVEL) accentColor else secondaryText,
                            modifier = Modifier.weight(1f),
                        )
                        ProfileStatColumn(
                            icon = Icons.Rounded.People,
                            iconTint = subtleAccentIconTint,
                            value = current.friendCount.toString(),
                            label = "Friends",
                            valueColor = primaryText,
                            labelColor = secondaryText,
                            modifier = Modifier.weight(1f),
                        )
                    }

                    // ── Relationship Action Bar + Share QR Button ────────────────
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(modifier = Modifier.weight(1f)) {
                            when (current.relation) {
                                FriendProfile.RELATION_SELF -> {
                                    Surface(
                                        shape = RoundedCornerShape(14.dp),
                                        color = cardSurface,
                                        border = cardBorder,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(14.dp))
                                            .clickable(onClick = onRequireCloudProfile),
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(vertical = 11.dp),
                                            horizontalArrangement = Arrangement.Center,
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.Edit,
                                                contentDescription = null,
                                                tint = primaryText,
                                                modifier = Modifier.size(16.dp),
                                            )
                                            Spacer(Modifier.width(7.dp))
                                            Text(
                                                text = "Edit Profile",
                                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                                color = primaryText,
                                            )
                                        }
                                    }
                                }
                                FriendProfile.RELATION_FRIEND -> {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Surface(
                                            shape = RoundedCornerShape(14.dp),
                                            color = accentColor.copy(alpha = 0.16f),
                                            border = BorderStroke(0.75.dp, accentColor.copy(alpha = 0.35f)),
                                            modifier = Modifier.weight(1f),
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(vertical = 11.dp),
                                                horizontalArrangement = Arrangement.Center,
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Rounded.CheckCircle,
                                                    contentDescription = null,
                                                    tint = accentColor,
                                                    modifier = Modifier.size(17.dp),
                                                )
                                                Spacer(Modifier.width(6.dp))
                                                Text(
                                                    text = "Friends",
                                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                                    color = accentColor,
                                                )
                                            }
                                        }
                                        Surface(
                                            shape = RoundedCornerShape(14.dp),
                                            color = cardSurface,
                                            border = cardBorder,
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(14.dp))
                                                .clickable(enabled = !actionBusy) { confirmRemove = true },
                                        ) {
                                            Box(
                                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Rounded.PersonRemove,
                                                    contentDescription = "Remove Friend",
                                                    tint = secondaryText,
                                                    modifier = Modifier.size(17.dp),
                                                )
                                            }
                                        }
                                    }
                                }
                                FriendProfile.RELATION_INCOMING -> {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Surface(
                                            shape = RoundedCornerShape(14.dp),
                                            color = accentColor,
                                            modifier = Modifier
                                                .weight(1f)
                                                .clip(RoundedCornerShape(14.dp))
                                                .clickable(enabled = !actionBusy && !current.requestId.isNullOrBlank()) {
                                                    val reqId = current.requestId ?: return@clickable
                                                    scope.launch {
                                                        actionBusy = true
                                                        ProfileCloudApi.respondToRequest(reqId, accept = true)
                                                            .onSuccess {
                                                                profile = current.copy(
                                                                    relation = FriendProfile.RELATION_FRIEND,
                                                                    requestId = null,
                                                                    friendCount = current.friendCount + 1,
                                                                )
                                                            }
                                                        actionBusy = false
                                                    }
                                                },
                                        ) {
                                            Box(
                                                modifier = Modifier.padding(vertical = 11.dp),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                Text(
                                                    text = if (actionBusy) "Accepting…" else "Accept",
                                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                                    color = accentContentColor,
                                                )
                                            }
                                        }
                                        Surface(
                                            shape = RoundedCornerShape(14.dp),
                                            color = cardSurface,
                                            border = cardBorder,
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(14.dp))
                                                .clickable(enabled = !actionBusy && !current.requestId.isNullOrBlank()) {
                                                    val reqId = current.requestId ?: return@clickable
                                                    scope.launch {
                                                        actionBusy = true
                                                        ProfileCloudApi.respondToRequest(reqId, accept = false)
                                                            .onSuccess {
                                                                profile = current.copy(
                                                                    relation = FriendProfile.RELATION_NONE,
                                                                    requestId = null,
                                                                )
                                                            }
                                                        actionBusy = false
                                                    }
                                                },
                                        ) {
                                            Box(
                                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                Text(
                                                    text = "Decline",
                                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
                                                    color = secondaryText,
                                                )
                                            }
                                        }
                                    }
                                }
                                FriendProfile.RELATION_OUTGOING -> {
                                    Surface(
                                        shape = RoundedCornerShape(14.dp),
                                        color = cardSurface,
                                        border = cardBorder,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(14.dp))
                                            .clickable(enabled = !actionBusy && !current.requestId.isNullOrBlank()) {
                                                val reqId = current.requestId ?: return@clickable
                                                scope.launch {
                                                    actionBusy = true
                                                    ProfileCloudApi.cancelOutgoingRequest(reqId)
                                                        .onSuccess {
                                                            profile = current.copy(
                                                                relation = FriendProfile.RELATION_NONE,
                                                                requestId = null,
                                                            )
                                                        }
                                                    actionBusy = false
                                                }
                                            },
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(vertical = 11.dp),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Text(
                                                text = if (actionBusy) "Cancelling…" else "Requested · Tap to cancel",
                                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
                                                color = secondaryText,
                                            )
                                        }
                                    }
                                }
                                else -> {
                                    Surface(
                                        shape = RoundedCornerShape(14.dp),
                                        color = accentColor,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(14.dp))
                                            .clickable(enabled = !actionBusy) {
                                                if (!selfProfile.isCloudLinked) {
                                                    onRequireCloudProfile()
                                                    return@clickable
                                                }
                                                scope.launch {
                                                    actionBusy = true
                                                    ProfileCloudApi.sendFriendRequest(current.id)
                                                        .onSuccess { res ->
                                                            profile = current.copy(
                                                                relation = res.status,
                                                                requestId = res.requestId,
                                                            )
                                                            Toast.makeText(
                                                                context,
                                                                if (res.status == FriendProfile.RELATION_FRIEND) "Now friends!" else "Friend request sent",
                                                                Toast.LENGTH_SHORT,
                                                            ).show()
                                                        }
                                                        .onFailure { err ->
                                                            Toast.makeText(
                                                                context,
                                                                err.message ?: "Could not send request",
                                                                Toast.LENGTH_SHORT,
                                                            ).show()
                                                        }
                                                    actionBusy = false
                                                }
                                            },
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(vertical = 11.dp),
                                            horizontalArrangement = Arrangement.Center,
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.PersonAdd,
                                                contentDescription = null,
                                                tint = accentContentColor,
                                                modifier = Modifier.size(17.dp),
                                            )
                                            Spacer(Modifier.width(7.dp))
                                            Text(
                                                text = if (actionBusy) "Sending…" else "Add Friend",
                                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                                color = accentContentColor,
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        if (current.handle.isNotBlank()) {
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = cardSurface,
                                border = cardBorder,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(14.dp))
                                    .clickable { showQrShare = true },
                            ) {
                                Box(
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.QrCode2,
                                        contentDescription = "Share QR",
                                        tint = primaryText,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }
                    }

                    // ── Adaptive Scrollable Listening Heatmap ───────────────────
                    if (heatmapDays.isNotEmpty()) {
                        ListeningHeatmapCard(
                            days = heatmapDays,
                            activeDaysTotal = current.activeDays,
                            heatTiers = heatTiers,
                            containerColor = cardSurface,
                            cardBorder = cardBorder,
                            accentColor = accentColor,
                            primaryText = primaryText,
                            secondaryText = secondaryText,
                        )
                    }

                    // ── Compact Plays & Active Days Box between Heatmap and Streak ─
                    PlaysAndDaysStatBoxes(
                        totalPlays = current.totalPlays,
                        activeDays = current.activeDays,
                        containerColor = cardSurface,
                        cardBorder = cardBorder,
                        accentColor = accentColor,
                        primaryText = primaryText,
                        secondaryText = secondaryText,
                    )

                    // ── Streak & Level Progress ─────────────────────────────────
                    StreakAndLevelCard(
                        streakDays = current.streakDays,
                        level = current.level,
                        totalMinutes = current.totalMinutes,
                        topArtist = current.topArtist,
                        containerColor = cardSurface,
                        cardBorder = cardBorder,
                        accentColor = accentColor,
                        primaryText = primaryText,
                        secondaryText = secondaryText,
                        onClick = {},
                    )
                }
            }
        }
    }

    if (showQrShare && current.handle.isNotBlank()) {
        ProfileQrShareDialog(
            displayName = current.displayName,
            handle = current.handle,
            level = current.level,
            streakDays = current.streakDays,
            avatarModel = avatarUrl,
            bannerModel = bannerPosterUrl ?: bannerUrl ?: avatarUrl,
            accentColor = accentColor,
            profileLink = FriendProfileLink.buildCloudProfileUrl(current.handle),
            onDismiss = { showQrShare = false },
        )
    }

    if (confirmRemove) {
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text("Remove ${current.displayName}?") },
            text = { Text("You can always add them again later by searching @${current.handle}.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmRemove = false
                        scope.launch {
                            actionBusy = true
                            ProfileCloudApi.removeFriend(current.id)
                                .onSuccess {
                                    profile = current.copy(
                                        relation = FriendProfile.RELATION_NONE,
                                        requestId = null,
                                    )
                                    Toast.makeText(context, "Removed from friends", Toast.LENGTH_SHORT).show()
                                }
                            actionBusy = false
                        }
                    },
                ) {
                    Text("Remove", color = Color(0xFFEF4444), fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmRemove = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
}
