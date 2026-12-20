package com.abhishek.ame.music.ui.screens

import android.widget.Toast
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.abhishek.ame.music.data.profile.FriendProfile
import com.abhishek.ame.music.data.profile.ProfileCloudApi
import com.abhishek.ame.music.data.profile.ProfileStore
import com.abhishek.ame.music.ui.components.PAGE_GUTTER
import com.abhishek.ame.music.ui.components.ProfileMediaSurface
import com.abhishek.ame.music.ui.player.PlayerDrawer
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Unified frosted Friends & Find People sheet opened from the compact Friends
 * tile on the Profile page. Combines incoming requests, existing friends, and
 * live `@username` search in one sheet — keeping the main Profile page clean.
 */
@Composable
fun ProfileSearchDrawer(
    hazeState: HazeState,
    onDismiss: () -> Unit,
    onOpenCustomize: () -> Unit,
    onOpenFriendProfile: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val selfProfile by ProfileStore.self.collectAsStateWithLifecycle()
    val friends by ProfileStore.friends.collectAsStateWithLifecycle()
    val incomingRequests by ProfileStore.incomingRequests.collectAsStateWithLifecycle()

    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf(ProfileCloudApi.cachedSearchResults("") ?: emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var busyUserIds by remember { mutableStateOf(emptySet<String>()) }
    var busyRequests by remember { mutableStateOf(emptySet<String>()) }

    LaunchedEffect(selfProfile.isCloudLinked) {
        if (selfProfile.isCloudLinked) {
            ProfileCloudApi.refreshFriendsAndRequests()
        }
    }

    LaunchedEffect(query) {
        ProfileStore.init(context)
        val cached = ProfileCloudApi.cachedSearchResults(query)
        if (cached != null) {
            results = cached
            if (ProfileCloudApi.hasFreshSearchCache(query)) {
                loading = false
                return@LaunchedEffect
            }
        }
        if (query.isNotBlank()) delay(260)
        loading = results.isEmpty()
        errorMessage = null
        val res = ProfileCloudApi.searchProfiles(query)
        loading = false
        res.onSuccess { list ->
            results = list
        }.onFailure { err ->
            errorMessage = err.message ?: "Could not search profiles"
        }
    }

    val primaryText = Color.White
    val secondaryText = Color.White.copy(alpha = 0.66f)
    val accent = MaterialTheme.colorScheme.primary
    val onAccent = if (accent.luminance() > 0.45f) Color.Black else Color.White
    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedTextColor = Color.White,
        unfocusedTextColor = Color.White,
        focusedPlaceholderColor = Color.White.copy(alpha = 0.44f),
        unfocusedPlaceholderColor = Color.White.copy(alpha = 0.44f),
        focusedLeadingIconColor = Color.White.copy(alpha = 0.80f),
        unfocusedLeadingIconColor = Color.White.copy(alpha = 0.60f),
        focusedTrailingIconColor = Color.White.copy(alpha = 0.80f),
        unfocusedTrailingIconColor = Color.White.copy(alpha = 0.60f),
        focusedBorderColor = Color.White.copy(alpha = 0.82f),
        unfocusedBorderColor = Color.White.copy(alpha = 0.26f),
        cursorColor = Color.White,
    )

    PlayerDrawer(
        hazeState = hazeState,
        title = "Friends",
        onDismiss = onDismiss,
        maxHeight = 680.dp,
        scrollable = false,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Search input stays pinned above the scrollable list so it NEVER disappears when typing!
            OutlinedTextField(
                value = query,
                onValueChange = { query = it.take(32) },
                placeholder = { Text("Search @username or name") },
                leadingIcon = {
                    Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(19.dp))
                },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { query = "" }) {
                            Icon(Icons.Rounded.Close, contentDescription = "Clear", modifier = Modifier.size(18.dp))
                        }
                    }
                },
                singleLine = true,
                colors = fieldColors,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth(),
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {

            if (!selfProfile.isCloudLinked) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(accent.copy(alpha = 0.18f))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "Claim a @username to add friends & appear in search.",
                        style = MaterialTheme.typography.bodySmall,
                        color = primaryText,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = {
                            onDismiss()
                            onOpenCustomize()
                        },
                    ) {
                        Text("Claim", fontWeight = FontWeight.SemiBold, color = accent)
                    }
                }
            }

            // When not typing a query, surface incoming requests & current friends first
            if (query.isBlank() && incomingRequests.isNotEmpty()) {
                Text(
                    text = "Incoming Requests (${incomingRequests.size})",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = secondaryText,
                )
                incomingRequests.forEach { req ->
                    val busy = req.requestId in busyRequests
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color.White.copy(alpha = 0.07f))
                            .clickable {
                                ProfileStore.cacheViewedProfile(req.profile)
                                onDismiss()
                                onOpenFriendProfile(req.profile.id)
                            }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        UserAvatarThumb(profile = req.profile, primaryText = primaryText)
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = req.profile.displayName,
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = primaryText,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = buildString {
                                    if (req.profile.handle.isNotBlank()) append("@${req.profile.handle}")
                                    append(" · Lv.${req.profile.level}")
                                }.trimStart(' ', '·'),
                                style = MaterialTheme.typography.labelSmall,
                                color = secondaryText,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(accent.copy(alpha = if (busy) 0.45f else 1f))
                                .clickable(enabled = !busy) {
                                    scope.launch {
                                        busyRequests = busyRequests + req.requestId
                                        ProfileCloudApi.respondToRequest(req.requestId, accept = true)
                                            .onSuccess {
                                                Toast.makeText(context, "Friend request accepted", Toast.LENGTH_SHORT).show()
                                            }
                                        busyRequests = busyRequests - req.requestId
                                    }
                                }
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Text(
                                text = "Accept",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = onAccent,
                            )
                        }
                        Box(
                            modifier = Modifier
                                .size(30.dp)
                                .clip(CircleShape)
                                .background(Color.White.copy(alpha = 0.10f))
                                .clickable(enabled = !busy) {
                                    scope.launch {
                                        busyRequests = busyRequests + req.requestId
                                        ProfileCloudApi.respondToRequest(req.requestId, accept = false)
                                        busyRequests = busyRequests - req.requestId
                                    }
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Decline",
                                tint = secondaryText,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }

            if (query.isBlank() && friends.isNotEmpty()) {
                Text(
                    text = "Your Friends (${friends.size})",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = secondaryText,
                )
                friends.forEach { friend ->
                    UserProfileSearchRow(
                        profile = friend.copy(relation = FriendProfile.RELATION_FRIEND),
                        busy = false,
                        darkFrostStyle = true,
                        onOpenProfile = {
                            ProfileStore.cacheViewedProfile(friend)
                            onDismiss()
                            onOpenFriendProfile(friend.id)
                        },
                        onAction = {
                            ProfileStore.cacheViewedProfile(friend)
                            onDismiss()
                            onOpenFriendProfile(friend.id)
                        },
                    )
                }
            }

            if (loading && results.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(24.dp),
                        strokeWidth = 2.5.dp,
                        color = Color.White,
                    )
                }
            } else if (errorMessage != null && results.isEmpty()) {
                Text(
                    text = errorMessage!!,
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFFEF4444),
                    modifier = Modifier.padding(vertical = 10.dp),
                )
            } else {
                val filteredDiscovery = if (query.isBlank()) {
                    val friendIds = friends.mapTo(HashSet()) { it.id }
                    results.filterNot { it.id in friendIds }
                } else {
                    results
                }

                if (filteredDiscovery.isEmpty() && query.isNotBlank()) {
                    Text(
                        text = "No public users found for \"$query\"",
                        style = MaterialTheme.typography.bodySmall,
                        color = secondaryText,
                        modifier = Modifier.padding(vertical = 12.dp),
                    )
                } else if (filteredDiscovery.isNotEmpty()) {
                    Text(
                        text = if (query.isBlank()) "Discover Listeners" else "Users",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = secondaryText,
                    )
                    filteredDiscovery.forEach { profile ->
                        UserProfileSearchRow(
                            profile = profile,
                            busy = profile.id in busyUserIds,
                            darkFrostStyle = true,
                            onOpenProfile = {
                                ProfileStore.cacheViewedProfile(profile)
                                onDismiss()
                                onOpenFriendProfile(profile.id)
                            },
                            onAction = {
                                handleProfileRelationAction(
                                    profile = profile,
                                    isCloudLinked = selfProfile.isCloudLinked,
                                    onNeedCloudProfile = {
                                        onDismiss()
                                        onOpenCustomize()
                                    },
                                    onSetBusy = { busy ->
                                        busyUserIds = if (busy) busyUserIds + profile.id else busyUserIds - profile.id
                                    },
                                    onUpdateProfile = { updated ->
                                        results = results.map { if (it.id == updated.id) updated else it }
                                    },
                                    onToast = { msg -> Toast.makeText(context, msg, Toast.LENGTH_SHORT).show() },
                                    scope = scope,
                                )
                            },
                        )
                    }
                }
            }

            Spacer(Modifier.height(12.dp))
            }
        }
    }
}

/**
 * Full-page Users search view rendered inside Ame's main Search tab when the
 * user selects the "Users" tab alongside YouTube / Library / Add-ons.
 * Only public profiles appear in search results; private profiles remain hidden.
 */
@Composable
fun UsersSearchTabContent(
    query: String,
    contentPadding: PaddingValues,
    onOpenCustomize: () -> Unit,
    onOpenFriendProfile: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val selfProfile by ProfileStore.self.collectAsStateWithLifecycle()

    var results by remember(query) {
        mutableStateOf(ProfileCloudApi.cachedSearchResults(query) ?: emptyList())
    }
    var loading by remember(query) {
        mutableStateOf(ProfileCloudApi.cachedSearchResults(query) == null)
    }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var busyUserIds by remember { mutableStateOf(emptySet<String>()) }

    LaunchedEffect(query) {
        ProfileStore.init(context)
        val cached = ProfileCloudApi.cachedSearchResults(query)
        if (cached != null) {
            results = cached
            loading = false
            if (ProfileCloudApi.hasFreshSearchCache(query)) {
                return@LaunchedEffect
            }
        }
        if (query.isNotBlank()) delay(240)
        loading = results.isEmpty()
        errorMessage = null
        val res = ProfileCloudApi.searchProfiles(query.trim())
        loading = false
        res.onSuccess { list ->
            results = list
        }.onFailure { err ->
            errorMessage = err.message ?: "Could not search users right now"
        }
    }

    val primaryText = MaterialTheme.colorScheme.onSurface
    val secondaryText = MaterialTheme.colorScheme.onSurfaceVariant
    val accent = MaterialTheme.colorScheme.primary

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = PAGE_GUTTER,
            end = PAGE_GUTTER,
            top = 8.dp,
            bottom = contentPadding.calculateBottomPadding() + 16.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (!selfProfile.isCloudLinked) {
            item(key = "users:claim-banner") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(accent.copy(alpha = 0.12f))
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "Claim a @username on your Profile to add friends.",
                        style = MaterialTheme.typography.bodySmall,
                        color = primaryText,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onOpenCustomize) {
                        Text("Claim", fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

        when {
            loading && results.isEmpty() -> {
                item(key = "users:loading") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 40.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(26.dp), strokeWidth = 2.5.dp)
                    }
                }
            }
            errorMessage != null && results.isEmpty() -> {
                item(key = "users:error") {
                    Text(
                        text = errorMessage!!,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(vertical = 24.dp),
                    )
                }
            }
            results.isEmpty() -> {
                item(key = "users:empty") {
                    Text(
                        text = if (query.isBlank()) {
                            "Search Ame listeners by @username or display name."
                        } else {
                            "No public users found for \"${query.trim()}\""
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = secondaryText,
                        modifier = Modifier.padding(vertical = 24.dp),
                    )
                }
            }
            else -> {
                item(key = "users:header") {
                    Text(
                        text = if (query.isBlank()) "Active Listeners" else "Users",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = secondaryText,
                        modifier = Modifier.padding(top = 4.dp, bottom = 2.dp),
                    )
                }
                items(results, key = { it.id }) { profile ->
                    UserProfileSearchRow(
                        profile = profile,
                        busy = profile.id in busyUserIds,
                        darkFrostStyle = false,
                        onOpenProfile = {
                            ProfileStore.cacheViewedProfile(profile)
                            onOpenFriendProfile(profile.id)
                        },
                        onAction = {
                            handleProfileRelationAction(
                                profile = profile,
                                isCloudLinked = selfProfile.isCloudLinked,
                                onNeedCloudProfile = onOpenCustomize,
                                onSetBusy = { busy ->
                                    busyUserIds = if (busy) busyUserIds + profile.id else busyUserIds - profile.id
                                },
                                onUpdateProfile = { updated ->
                                    results = results.map { if (it.id == updated.id) updated else it }
                                    ProfileCloudApi.updateCachedSearchProfile(updated)
                                },
                                onToast = { msg -> Toast.makeText(context, msg, Toast.LENGTH_SHORT).show() },
                                scope = scope,
                            )
                        },
                    )
                }
            }
        }
    }
}

@Composable
internal fun UserProfileSearchRow(
    profile: FriendProfile,
    busy: Boolean,
    darkFrostStyle: Boolean,
    onOpenProfile: () -> Unit,
    onAction: () -> Unit,
) {
    val primaryText = if (darkFrostStyle) Color.White else MaterialTheme.colorScheme.onSurface
    val secondaryText = if (darkFrostStyle) Color.White.copy(alpha = 0.66f) else MaterialTheme.colorScheme.onSurfaceVariant
    val rowBg = if (darkFrostStyle) Color.White.copy(alpha = 0.06f) else MaterialTheme.colorScheme.surfaceContainerHigh
    val accent = MaterialTheme.colorScheme.primary
    val onAccent = if (accent.luminance() > 0.45f) Color.Black else Color.White

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(rowBg)
            .clickable(onClick = onOpenProfile)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        UserAvatarThumb(profile = profile, primaryText = primaryText)

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = profile.displayName,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                color = primaryText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = buildString {
                    if (profile.handle.isNotBlank()) append("@${profile.handle}")
                    append(" · Lv.${profile.level}")
                    if (profile.streakDays > 0) append(" · ${profile.streakDays}d")
                }.trimStart(' ', '·'),
                style = MaterialTheme.typography.labelSmall,
                color = secondaryText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        when (profile.relation) {
            FriendProfile.RELATION_SELF -> {
                Text(
                    text = "You",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = secondaryText,
                    modifier = Modifier.padding(horizontal = 8.dp),
                )
            }
            FriendProfile.RELATION_FRIEND -> {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(primaryText.copy(alpha = 0.11f))
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                ) {
                    Text(
                        text = "Friends ✓",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = primaryText,
                    )
                }
            }
            FriendProfile.RELATION_OUTGOING -> {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(primaryText.copy(alpha = 0.11f))
                        .clickable(enabled = !busy, onClick = onAction)
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                ) {
                    Text(
                        text = if (busy) "…" else "Requested",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                        color = secondaryText,
                    )
                }
            }
            FriendProfile.RELATION_INCOMING -> {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(accent)
                        .clickable(enabled = !busy, onClick = onAction)
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Text(
                        text = if (busy) "…" else "Accept",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = onAccent,
                    )
                }
            }
            else -> {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(accent)
                        .clickable(enabled = !busy, onClick = onAction)
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Text(
                        text = if (busy) "…" else "Add",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = onAccent,
                    )
                }
            }
        }
    }
}

@Composable
private fun UserAvatarThumb(
    profile: FriendProfile,
    primaryText: Color,
) {
    Box(
        modifier = Modifier
            .size(44.dp)
            .clip(CircleShape)
            .background(Color(profile.accentColorHex).copy(alpha = 0.22f))
            .border(1.dp, Color(profile.accentColorHex).copy(alpha = 0.50f), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        if (!profile.avatarUrl.isNullOrBlank()) {
            ProfileMediaSurface(
                model = profile.avatarUrl,
                contentDescription = profile.displayName,
                allowAnimated = false,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Text(
                text = profile.displayName.firstOrNull()?.uppercaseChar()?.toString() ?: "A",
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold, fontSize = 15.sp),
                color = primaryText,
            )
        }
    }
}

private fun handleProfileRelationAction(
    profile: FriendProfile,
    isCloudLinked: Boolean,
    onNeedCloudProfile: () -> Unit,
    onSetBusy: (Boolean) -> Unit,
    onUpdateProfile: (FriendProfile) -> Unit,
    onToast: (String) -> Unit,
    scope: kotlinx.coroutines.CoroutineScope,
) {
    when (profile.relation) {
        FriendProfile.RELATION_OUTGOING -> {
            val reqId = profile.requestId ?: return
            scope.launch {
                onSetBusy(true)
                ProfileCloudApi.cancelOutgoingRequest(reqId)
                    .onSuccess {
                        onUpdateProfile(profile.copy(relation = FriendProfile.RELATION_NONE, requestId = null))
                    }
                    .onFailure { onToast(it.message ?: "Could not cancel request") }
                onSetBusy(false)
            }
        }
        FriendProfile.RELATION_INCOMING -> {
            val reqId = profile.requestId ?: return
            scope.launch {
                onSetBusy(true)
                ProfileCloudApi.respondToRequest(reqId, accept = true)
                    .onSuccess {
                        onUpdateProfile(profile.copy(relation = FriendProfile.RELATION_FRIEND, requestId = null))
                        onToast("Friend request accepted")
                    }
                    .onFailure { onToast(it.message ?: "Could not accept request") }
                onSetBusy(false)
            }
        }
        FriendProfile.RELATION_NONE -> {
            if (!isCloudLinked) {
                onNeedCloudProfile()
                return
            }
            scope.launch {
                onSetBusy(true)
                ProfileCloudApi.sendFriendRequest(profile.id)
                    .onSuccess { res ->
                        onUpdateProfile(profile.copy(relation = res.status, requestId = res.requestId))
                        onToast(if (res.status == FriendProfile.RELATION_FRIEND) "Now friends!" else "Friend request sent")
                    }
                    .onFailure { onToast(it.message ?: "Could not send request") }
                onSetBusy(false)
            }
        }
    }
}
