package com.abhishek.ame.music.ui.screens

import android.app.Activity
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.Wallpaper
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.abhishek.ame.music.data.model.Account
import com.abhishek.ame.music.data.profile.GoogleProfileAuthResult
import com.abhishek.ame.music.data.profile.HandleCheckResult
import com.abhishek.ame.music.data.profile.ProfileCloudApi
import com.abhishek.ame.music.data.profile.ProfileGoogleAuth
import com.abhishek.ame.music.data.profile.ProfileGoogleAuthOutcome
import com.abhishek.ame.music.data.profile.ProfileStore
import com.abhishek.ame.music.data.stats.ListeningStats
import com.abhishek.ame.music.ui.components.IosSwitch
import com.abhishek.ame.music.ui.components.ProfileImageCropDialog
import com.abhishek.ame.music.ui.components.ProfileMediaSurface
import com.abhishek.ame.music.ui.components.topBarContentPadding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private enum class EditMediaTarget { AVATAR, BANNER }
private data class EditPendingCrop(val uri: Uri, val target: EditMediaTarget)

private sealed interface DraftMedia {
    data object Unchanged : DraftMedia
    data object Clear : DraftMedia
    data class FromUri(val uri: Uri, val previewFile: File?) : DraftMedia
    data class FromBitmap(val bitmap: Bitmap, val previewFile: File) : DraftMedia
}

/**
 * Dedicated full-screen Edit Profile page (`AppRoute.EditProfile`).
 * Replaces the fragile bottom-sheet editor so Android's IME/keyboard scrolls
 * seamlessly with zero floating gap, and provides live banner/avatar previews,
 * interactive cropping (or original size), `@username` live validation, bio,
 * and Public/Private visibility control.
 */
@Composable
fun EditProfileScreen(
    account: Account?,
    onDone: () -> Unit,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val selfProfile by ProfileStore.self.collectAsStateWithLifecycle()

    var draftName by remember(selfProfile.customName) { mutableStateOf(selfProfile.customName) }
    var draftHandle by remember(selfProfile.handle) { mutableStateOf(selfProfile.handle) }
    var draftBio by remember(selfProfile.bio) { mutableStateOf(selfProfile.bio) }
    var draftIsPublic by remember(selfProfile.isPublic) { mutableStateOf(selfProfile.isPublic) }
    var pickingTarget by remember { mutableStateOf<EditMediaTarget?>(null) }
    var pendingCrop by remember { mutableStateOf<EditPendingCrop?>(null) }
    var draftAvatar by remember { mutableStateOf<DraftMedia>(DraftMedia.Unchanged) }
    var draftBanner by remember { mutableStateOf<DraftMedia>(DraftMedia.Unchanged) }

    val draftDir = remember { File(context.cacheDir, "profile_edit_drafts").apply { mkdirs() } }
    DisposableEffect(Unit) {
        onDispose {
            runCatching { draftDir.listFiles()?.forEach { it.delete() } }
        }
    }

    var handleCheck by remember { mutableStateOf<HandleCheckResult?>(null) }
    var checkingHandle by remember { mutableStateOf(false) }
    var isSaving by remember { mutableStateOf(false) }
    var saveError by remember { mutableStateOf<String?>(null) }
    var googleBusy by remember { mutableStateOf(false) }
    var verifiedGoogleToken by remember { mutableStateOf<String?>(null) }

    fun handleGoogleAccessToken(token: String, driveEmail: String? = null) {
        scope.launch {
            googleBusy = true
            saveError = null
            val driveSuffix = if (!driveEmail.isNullOrBlank()) " & Google Drive" else ""
            if (selfProfile.isCloudLinked) {
                ProfileCloudApi.linkGoogleAccount(context, token)
                    .onSuccess {
                        Toast.makeText(
                            context,
                            "Protected @${selfProfile.handle}$driveSuffix",
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                    .onFailure { err ->
                        saveError = err.message ?: "Could not link Google account"
                    }
            } else {
                ProfileCloudApi.signInWithGoogle(context, token)
                    .onSuccess { res ->
                        when (res) {
                            is GoogleProfileAuthResult.Restored -> {
                                Toast.makeText(
                                    context,
                                    "Welcome back, @${res.profile.handle}!",
                                    Toast.LENGTH_SHORT,
                                ).show()
                                googleBusy = false
                                onDone()
                                return@launch
                            }
                            GoogleProfileAuthResult.NeedsHandle -> {
                                verifiedGoogleToken = token
                                Toast.makeText(
                                    context,
                                    "Google$driveSuffix linked — pick your @username below",
                                    Toast.LENGTH_SHORT,
                                ).show()
                            }
                        }
                    }
                    .onFailure { err ->
                        saveError = err.message ?: "Could not sign in with Google"
                    }
            }
            googleBusy = false
        }
    }

    val googleConsentLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult(),
    ) { activityResult ->
        if (activityResult.resultCode != Activity.RESULT_OK) {
            googleBusy = false
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            when (val outcome = ProfileGoogleAuth.completeUnifiedFromIntent(context, activityResult.data)) {
                is ProfileGoogleAuthOutcome.Authorized -> {
                    handleGoogleAccessToken(outcome.accessToken, outcome.driveLinkedEmail)
                }
                is ProfileGoogleAuthOutcome.Error -> {
                    googleBusy = false
                    saveError = outcome.message
                }
                is ProfileGoogleAuthOutcome.NeedsConsent -> {
                    googleBusy = false
                    saveError = "Google sign-in needs confirmation. Please try again."
                }
            }
        }
    }

    fun startGoogleAuth() {
        if (googleBusy || isSaving) return
        scope.launch {
            googleBusy = true
            saveError = null
            when (val outcome = ProfileGoogleAuth.authorizeUnified(context)) {
                is ProfileGoogleAuthOutcome.Authorized -> {
                    handleGoogleAccessToken(outcome.accessToken, outcome.driveLinkedEmail)
                }
                is ProfileGoogleAuthOutcome.NeedsConsent -> {
                    runCatching {
                        googleConsentLauncher.launch(
                            IntentSenderRequest.Builder(outcome.pendingIntent.intentSender).build(),
                        )
                    }.onFailure { err ->
                        googleBusy = false
                        saveError = err.message ?: "Could not open Google sign-in"
                    }
                }
                is ProfileGoogleAuthOutcome.Error -> {
                    googleBusy = false
                    saveError = outcome.message
                }
            }
        }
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
                pendingCrop = EditPendingCrop(uri = uri, target = target)
                return@launch
            }
            // Stage animated media locally for live preview; commit & upload only on Save Changes!
            val previewFile = withContext(Dispatchers.IO) {
                stageUriPreview(context, uri, draftDir, if (target == EditMediaTarget.AVATAR) "av" else "bg")
            }
            val staged = DraftMedia.FromUri(uri = uri, previewFile = previewFile)
            when (target) {
                EditMediaTarget.AVATAR -> draftAvatar = staged
                EditMediaTarget.BANNER -> draftBanner = staged
            }
        }
    }

    fun launchPicker(target: EditMediaTarget) {
        pickingTarget = target
        mediaPicker.launch(
            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo),
        )
    }

    val bannerPreviewModel: Any? = when (val b = draftBanner) {
        DraftMedia.Unchanged -> selfProfile.customBannerPath?.takeIf { File(it).isFile }?.let { File(it) }
            ?: selfProfile.cloudBannerPosterUrl?.takeIf { it.isNotBlank() }
            ?: selfProfile.cloudBannerUrl?.takeIf { it.isNotBlank() }
        DraftMedia.Clear -> null
        is DraftMedia.FromUri -> b.previewFile ?: b.uri
        is DraftMedia.FromBitmap -> b.previewFile
    }
    val avatarPreviewModel: Any? = when (val a = draftAvatar) {
        DraftMedia.Unchanged -> selfProfile.customAvatarPath?.takeIf { File(it).isFile }?.let { File(it) }
            ?: selfProfile.cloudAvatarUrl?.takeIf { it.isNotBlank() }
            ?: account?.thumbnailUrl
        DraftMedia.Clear -> account?.thumbnailUrl
        is DraftMedia.FromUri -> a.previewFile ?: a.uri
        is DraftMedia.FromBitmap -> a.previewFile
    }
    val hasAvatarToReset = when (draftAvatar) {
        DraftMedia.Clear -> false
        DraftMedia.Unchanged -> selfProfile.hasCustomAvatar
        else -> true
    }
    val hasBannerToReset = when (draftBanner) {
        DraftMedia.Clear -> false
        DraftMedia.Unchanged -> selfProfile.hasCustomBanner
        else -> true
    }

    val primaryText = MaterialTheme.colorScheme.onSurface
    val secondaryText = MaterialTheme.colorScheme.onSurfaceVariant
    val surfaceCard = MaterialTheme.colorScheme.surfaceContainerHigh
    val cleanedHandle = draftHandle.trim().lowercase().removePrefix("@")
    val handleBlocked = cleanedHandle.isNotEmpty() && (checkingHandle || handleCheck?.available == false)

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(
                top = topBarContentPadding() + 12.dp,
                start = 18.dp,
                end = 18.dp,
                bottom = contentPadding.calculateBottomPadding() + 28.dp,
            ),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // ── Live Banner + Avatar Preview Header ─────────────────────────────
        Box(modifier = Modifier.fillMaxWidth()) {
            // Banner preview card
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(148.dp)
                    .clip(RoundedCornerShape(22.dp))
                    .background(surfaceCard)
                    .border(0.75.dp, primaryText.copy(alpha = 0.12f), RoundedCornerShape(22.dp))
                    .clickable { launchPicker(EditMediaTarget.BANNER) },
            ) {
                if (bannerPreviewModel != null) {
                    ProfileMediaSurface(
                        model = bannerPreviewModel,
                        contentDescription = "Profile background",
                        allowAnimated = true,
                        animateOnce = false,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                0.0f to Color.Black.copy(alpha = 0.12f),
                                1.0f to Color.Black.copy(alpha = 0.52f),
                            ),
                        ),
                )
                Row(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(10.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(Color.Black.copy(alpha = 0.56f))
                        .clickable { launchPicker(EditMediaTarget.BANNER) }
                        .padding(horizontal = 11.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Wallpaper,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = "Background",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = Color.White,
                    )
                }
            }

            // Overlapping Circular Avatar Preview
            Box(
                modifier = Modifier
                    .padding(top = 104.dp, start = 16.dp)
                    .size(86.dp),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(CircleShape)
                        .background(surfaceCard)
                        .border(3.dp, MaterialTheme.colorScheme.background, CircleShape)
                        .clickable { launchPicker(EditMediaTarget.AVATAR) },
                    contentAlignment = Alignment.Center,
                ) {
                    if (avatarPreviewModel != null) {
                        ProfileMediaSurface(
                            model = avatarPreviewModel,
                            contentDescription = "Profile avatar",
                            allowAnimated = true,
                            animateOnce = false,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        Text(
                            text = (draftName.ifBlank { account?.name ?: "A" }).first().uppercaseChar().toString(),
                            style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
                            color = primaryText,
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary)
                        .border(2.dp, MaterialTheme.colorScheme.background, CircleShape)
                        .clickable { launchPicker(EditMediaTarget.AVATAR) },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PhotoCamera,
                        contentDescription = "Change avatar",
                        tint = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
        }

        // Quick media buttons + optional resets
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OutlinedButton(
                onClick = { launchPicker(EditMediaTarget.AVATAR) },
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(14.dp),
            ) {
                Text("Avatar / GIF", maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            OutlinedButton(
                onClick = { launchPicker(EditMediaTarget.BANNER) },
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(14.dp),
            ) {
                Text("Bg / GIF / Video", maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }

        if (hasAvatarToReset || hasBannerToReset) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (hasAvatarToReset) {
                    TextButton(
                        onClick = { draftAvatar = DraftMedia.Clear },
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Reset Avatar")
                    }
                }
                if (hasBannerToReset) {
                    TextButton(
                        onClick = { draftBanner = DraftMedia.Clear },
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Reset Background")
                    }
                }
            }
        }

        // ── Identity Fields ─────────────────────────────────────────────────
        OutlinedTextField(
            value = draftName,
            onValueChange = { draftName = it.take(40) },
            label = { Text("Display name") },
            placeholder = { Text(account?.name ?: "Ame Listener") },
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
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
                trailingIcon = {
                    when {
                        checkingHandle -> CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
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
                shape = RoundedCornerShape(14.dp),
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
            maxLines = 3,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth(),
        )

        // ── Google Identity Link / Reclaim Card ─────────────────────────────
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = surfaceCard,
            border = BorderStroke(
                0.75.dp,
                if (selfProfile.googleLinked || verifiedGoogleToken != null) {
                    Color(0xFF34C759).copy(alpha = 0.45f)
                } else {
                    primaryText.copy(alpha = 0.10f)
                },
            ),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.VerifiedUser,
                    contentDescription = null,
                    tint = if (selfProfile.googleLinked || verifiedGoogleToken != null) {
                        Color(0xFF34C759)
                    } else {
                        MaterialTheme.colorScheme.primary
                    },
                    modifier = Modifier.size(22.dp),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = when {
                            selfProfile.googleLinked -> "Protected with Google"
                            verifiedGoogleToken != null -> "Google verified"
                            selfProfile.isCloudLinked -> "Link Google for recovery"
                            else -> "Have an existing @username?"
                        },
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = primaryText,
                    )
                    Text(
                        text = when {
                            selfProfile.googleLinked -> "Linked with Google & Drive backup — reclaim @${selfProfile.handle} anytime"
                            verifiedGoogleToken != null -> "Google & Drive linked — pick your @username above and tap Save"
                            selfProfile.isCloudLinked -> "Link Google to protect @${selfProfile.handle} & connect Drive backup"
                            else -> "1-tap Google sign-in restores your profile & connects Drive backup"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = secondaryText,
                    )
                }
                if (!selfProfile.googleLinked && verifiedGoogleToken == null) {
                    OutlinedButton(
                        enabled = !googleBusy && !isSaving,
                        onClick = ::startGoogleAuth,
                        shape = RoundedCornerShape(999.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    ) {
                        if (googleBusy) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 2.dp,
                            )
                        } else {
                            Text(
                                text = if (selfProfile.isCloudLinked) "Link" else "Continue",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            )
                        }
                    }
                }
            }
        }

        // ── Public / Private Toggle ─────────────────────────────────────────
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = surfaceCard,
            border = BorderStroke(0.75.dp, primaryText.copy(alpha = 0.08f)),
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .clickable { draftIsPublic = !draftIsPublic },
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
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
                        text = "Let listeners find you by @username & view your stats",
                        style = MaterialTheme.typography.labelSmall,
                        color = secondaryText,
                    )
                }
                IosSwitch(
                    checked = draftIsPublic,
                    onCheckedChange = { draftIsPublic = it },
                )
            }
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
                scope.launch {
                    isSaving = true
                    saveError = null

                    // 1. Commit staged local avatar & banner changes only now on Save Changes!
                    var committedAvatarPath: String? = null
                    when (val a = draftAvatar) {
                        DraftMedia.Unchanged -> Unit
                        DraftMedia.Clear -> ProfileStore.clearCustomAvatar()
                        is DraftMedia.FromUri -> committedAvatarPath = ProfileStore.saveCustomAvatar(context, a.uri)
                        is DraftMedia.FromBitmap -> {
                            committedAvatarPath = ProfileStore.saveCroppedAvatar(context, a.bitmap)
                            if (!a.bitmap.isRecycled) a.bitmap.recycle()
                        }
                    }
                    var committedBannerPath: String? = null
                    when (val b = draftBanner) {
                        DraftMedia.Unchanged -> Unit
                        DraftMedia.Clear -> ProfileStore.clearCustomBanner()
                        is DraftMedia.FromUri -> committedBannerPath = ProfileStore.saveCustomBanner(context, b.uri)
                        is DraftMedia.FromBitmap -> {
                            committedBannerPath = ProfileStore.saveCroppedBanner(context, b.bitmap)
                            if (!b.bitmap.isRecycled) b.bitmap.recycle()
                        }
                    }

                    // 2. Commit local text identity fields
                    ProfileStore.updateIdentity(
                        customName = draftName,
                        handle = cleanedHandle.ifBlank { selfProfile.handle },
                        bio = draftBio,
                        isPublic = draftIsPublic,
                    )

                    if (cleanedHandle.isBlank() && !selfProfile.isCloudLinked) {
                        isSaving = false
                        Toast.makeText(context, "Profile saved locally", Toast.LENGTH_SHORT).show()
                        onDone()
                        return@launch
                    }

                    // 3. Register or sync profile + upload staged media to Cloudflare
                    val wasCloudLinked = selfProfile.isCloudLinked
                    val freshStats = ListeningStats.profileSnapshot()
                    val result = if (!wasCloudLinked) {
                        val effectiveGoogleToken = verifiedGoogleToken
                            ?: ProfileGoogleAuth.authorizeIdentitySilent(context)
                        ProfileCloudApi.registerProfile(
                            context = context,
                            handle = cleanedHandle,
                            displayName = effectiveName,
                            bio = draftBio,
                            accentColorHex = selfProfile.accentColorHex,
                            avatarExternalUrl = account?.thumbnailUrl,
                            isPublic = draftIsPublic,
                            stats = freshStats,
                            googleAccessToken = effectiveGoogleToken,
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

                    if (result.isFailure) {
                        isSaving = false
                        saveError = result.exceptionOrNull()?.message ?: "Could not sync profile right now"
                        return@launch
                    }

                    var mediaNotice: String? = null
                    if (wasCloudLinked) {
                        if (draftAvatar is DraftMedia.Clear) {
                            ProfileCloudApi.deleteMedia(isAvatar = true)
                        } else if (committedAvatarPath != null) {
                            val up = ProfileCloudApi.uploadMedia(context, File(committedAvatarPath), isAvatar = true)
                            if (up.isFailure) {
                                mediaNotice = up.exceptionOrNull()?.message ?: "Avatar upload failed"
                            } else if (up.getOrNull()?.downgradedAnimatedToStill == true) {
                                mediaNotice = "Avatar GIF > 5 MB was saved as a still image on cloud"
                            }
                        }

                        if (draftBanner is DraftMedia.Clear) {
                            ProfileCloudApi.deleteMedia(isAvatar = false)
                        } else if (committedBannerPath != null) {
                            val up = ProfileCloudApi.uploadMedia(context, File(committedBannerPath), isAvatar = false)
                            if (up.isFailure) {
                                mediaNotice = up.exceptionOrNull()?.message ?: "Background upload failed"
                            } else if (up.getOrNull()?.downgradedAnimatedToStill == true) {
                                mediaNotice = "Banner GIF > 10 MB was saved as a still image on cloud"
                            }
                        }
                    }

                    // Clear cached viewed profile so viewing yourself right away shows fresh media
                    ProfileStore.self.value.let { s ->
                        if (s.handle.isNotBlank()) {
                            ProfileCloudApi.fetchProfile(s.handle).onSuccess { fresh ->
                                ProfileStore.cacheViewedProfile(fresh, markFresh = true)
                                ProfileCloudApi.updateCachedSearchProfile(fresh)
                            }
                        }
                    }

                    isSaving = false
                    Toast.makeText(
                        context,
                        mediaNotice ?: if (!wasCloudLinked) "Profile live as @$cleanedHandle" else "Profile saved",
                        Toast.LENGTH_SHORT,
                    ).show()
                    onDone()
                }
            },
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
            ),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp),
        ) {
            if (isSaving) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onPrimary,
                )
                Spacer(Modifier.width(8.dp))
                Text("Saving…", fontWeight = FontWeight.SemiBold)
            } else {
                Text(
                    text = if (!selfProfile.isCloudLinked && cleanedHandle.isNotBlank()) "Claim @$cleanedHandle & Save" else "Save Changes",
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }

    val cropReq = pendingCrop
    if (cropReq != null) {
        ProfileImageCropDialog(
            sourceUri = cropReq.uri,
            isAvatar = cropReq.target == EditMediaTarget.AVATAR,
            onCancel = { pendingCrop = null },
            onUseOriginal = {
                val target = cropReq.target
                val uri = cropReq.uri
                pendingCrop = null
                scope.launch {
                    val previewFile = withContext(Dispatchers.IO) {
                        stageUriPreview(context, uri, draftDir, if (target == EditMediaTarget.AVATAR) "av" else "bg")
                    }
                    val staged = DraftMedia.FromUri(uri = uri, previewFile = previewFile)
                    when (target) {
                        EditMediaTarget.AVATAR -> draftAvatar = staged
                        EditMediaTarget.BANNER -> draftBanner = staged
                    }
                }
            },
            onCropped = { croppedBitmap ->
                val target = cropReq.target
                pendingCrop = null
                scope.launch {
                    val previewFile = withContext(Dispatchers.IO) {
                        stageBitmapPreview(croppedBitmap, draftDir, if (target == EditMediaTarget.AVATAR) "av" else "bg")
                    }
                    if (previewFile != null) {
                        val staged = DraftMedia.FromBitmap(bitmap = croppedBitmap, previewFile = previewFile)
                        when (target) {
                            EditMediaTarget.AVATAR -> draftAvatar = staged
                            EditMediaTarget.BANNER -> draftBanner = staged
                        }
                    } else {
                        croppedBitmap.recycle()
                        Toast.makeText(context, "Could not preview cropped image", Toast.LENGTH_SHORT).show()
                    }
                }
            },
        )
    }
}

private fun stageUriPreview(
    context: android.content.Context,
    uri: Uri,
    draftDir: File,
    prefix: String,
): File? = runCatching {
    val mime = context.contentResolver.getType(uri).orEmpty().lowercase()
    val ext = when {
        mime.contains("gif") -> "gif"
        mime.startsWith("video/") -> if (mime.contains("webm")) "webm" else "mp4"
        mime.contains("webp") -> "webp"
        mime.contains("png") -> "png"
        else -> "jpg"
    }
    val dest = File(draftDir, "${prefix}_${System.currentTimeMillis()}.$ext")
    context.contentResolver.openInputStream(uri)?.use { input ->
        dest.outputStream().use { output -> input.copyTo(output) }
    }
    dest.takeIf { it.isFile && it.length() > 0L }
}.getOrNull()

private fun stageBitmapPreview(
    bitmap: Bitmap,
    draftDir: File,
    prefix: String,
): File? = runCatching {
    val useWebp = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
    val dest = File(draftDir, "${prefix}_${System.currentTimeMillis()}.${if (useWebp) "webp" else "jpg"}")
    val format = if (useWebp) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.JPEG
    dest.outputStream().use { out -> bitmap.compress(format, 88, out) }
    dest.takeIf { it.isFile && it.length() > 0L }
}.getOrNull()
