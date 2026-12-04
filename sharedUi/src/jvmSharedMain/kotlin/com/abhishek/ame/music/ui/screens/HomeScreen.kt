package com.abhishek.ame.music.ui.screens

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cached
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshState
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.abhishek.ame.music.data.model.CARD_ART_PX
import com.abhishek.ame.music.data.model.HEADER_ART_PX
import com.abhishek.ame.music.data.model.HomeShelf
import com.abhishek.ame.music.data.model.ROW_ART_PX
import com.abhishek.ame.music.data.model.ShelfItem
import com.abhishek.ame.music.data.model.ShelfLayout
import com.abhishek.ame.music.data.model.Song
import com.abhishek.ame.music.data.model.TopPick
import com.abhishek.ame.music.data.model.TopPickMood
import com.abhishek.ame.music.data.model.UiState
import com.abhishek.ame.music.data.model.artworkAt
import com.abhishek.ame.music.sharedui.resources.*
import com.abhishek.ame.music.ui.components.HERO_CARD_RATIO
import com.abhishek.ame.music.ui.components.MessageState
import com.abhishek.ame.music.ui.components.PAGE_GUTTER
import com.abhishek.ame.music.ui.components.PullToRefresh
import com.abhishek.ame.music.ui.components.RowMoreButton
import com.abhishek.ame.music.ui.components.SHELF_CARD_WIDTH
import com.abhishek.ame.music.ui.components.SearchPlayingBars
import com.abhishek.ame.music.ui.components.ShelfRow
import com.abhishek.ame.music.ui.components.SignInBanner
import com.abhishek.ame.music.ui.components.contextClick
import com.abhishek.ame.music.ui.components.feedMoreSkeleton
import com.abhishek.ame.music.ui.components.feedSkeleton
import com.abhishek.ame.music.ui.components.heroCardWidth
import com.abhishek.ame.music.ui.components.longPressMenuClickable
import com.abhishek.ame.music.ui.components.recentlyPlayedSkeleton
import com.abhishek.ame.music.ui.components.thumbnailBorder
import com.abhishek.ame.music.ui.components.trackArtSize
import com.abhishek.ame.music.ui.components.trackColumnWidth
import com.abhishek.ame.music.ui.icons.AmeIcons
import com.abhishek.ame.music.ui.player.MeshGradientBackground
import com.abhishek.ame.music.ui.player.MeshPalette
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

/** How far the Listen now heading and feed sit above the shared top inset. */
private val HOME_TITLE_LIFT = 28.dp

private const val RECENTS_TITLE = "Recents"
private const val RECENT_TRACKS_PER_COLUMN = 4
private const val CARD_SUBTITLE_DELIMITER = " • "

private val TrackThumbShape = RoundedCornerShape(7.dp)
private val ShelfCardShape = RoundedCornerShape(12.dp)
private val HeroCardShape = RoundedCornerShape(18.dp)
private val HeroCardScrim = Brush.verticalGradient(
    listOf(Color.Transparent, Color.Black.copy(alpha = 0.78f)),
)

@Immutable
private sealed interface PlayingMatch {
    data object None : PlayingMatch
    data class ByVideoId(val videoId: String) : PlayingMatch
    data class ByItem(val item: ShelfItem) : PlayingMatch

    fun matches(candidate: ShelfItem): Boolean = when (this) {
        None -> false
        is ByVideoId -> candidate.videoId == videoId
        is ByItem -> candidate == item
    }
}

private fun List<ShelfItem>.resolvePlayingMatch(song: Song?): PlayingMatch {
    song ?: return PlayingMatch.None
    // The card that was played, when the shelf holds it, and only that one —
    // see [com.abhishek.ame.music.data.model.playingRowMatcher], which rows use.
    if (any { it.videoId == song.videoId }) return PlayingMatch.ByVideoId(song.videoId)
    val byName = firstOrNull { it.videoId != null && it.title == song.title && it.subtitle == song.artist }
        ?: return PlayingMatch.None
    return PlayingMatch.ByItem(byName)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    state: UiState<List<HomeShelf>>,
    listState: LazyListState,
    /** The tapped item and the recommendation shelf it came from. */
    onItemClick: (ShelfItem, String) -> Unit,
    onRetry: () -> Unit,
    refreshing: Boolean,
    onRefresh: () -> Unit,
    pullState: PullToRefreshState,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues,
    /** The page's heading, or null for none — the desktop's pages carry no heading. */
    title: String?,
    /** Permanent spacing item above the feed when [title] is null so async top shelves never shift scroll. */
    topHeadroom: Dp = 0.dp,
    signedIn: Boolean = true,
    onSignIn: (() -> Unit)? = null,
    /**
     * Holding a card rather than tapping it. Every card on the feed answers,
     * whichever kind it is: the caller reads the item the same way it does for
     * a tap, so a track card opens the track menu and a card that points at a
     * collection opens the album / playlist one.
     */
    onItemLongPress: ((ShelfItem) -> Unit)? = null,
    // Explore doesn't page — only Home has a continuation worth following.
    onLoadMore: (() -> Unit)? = null,
    loadingMore: Boolean = false,
    recentlyPlayedLoading: Boolean = false,
    /**
     * Whether the feed's first shelf gets the big full-bleed cards. The phone
     * leads with them; on a window as wide as a desktop's they are posters, so
     * there every shelf is the ordinary row.
     */
    leadHero: Boolean = true,
    currentSong: Song? = null,
    isPlaying: Boolean = false,
    /**
     * The "Top Picks for You" row above Recents. Null while it has not been
     * built yet, empty when there is nothing to pick from. The row is only
     * drawn by a caller that can act on it, i.e. passes [onTopPickClick].
     */
    topPicks: List<TopPick>? = null,
    topPicksLoading: Boolean = false,
    /** The signed-in account's name, for the personal station's "Name's Station". */
    listenerName: String? = null,
    onTopPickClick: ((TopPick, String) -> Unit)? = null,
    onTopPickLongPress: ((TopPick) -> Unit)? = null,
    /** A Find Your Mood tile, and its name. The shelf is only drawn when this is set. */
    onMoodClick: ((TopPickMood, String) -> Unit)? = null,
    /** Find Your Mood's Show all: every mood and activity. */
    onMoodsShowAll: () -> Unit = {},
    /** Whether the Top Picks and mood artwork may animate — see [LocalArtworkMotion]. */
    artworkMotion: Boolean = true,
) {
    // Isolate playback state reads inside individual item slots so changing the
    // current song or toggling play/pause never recomposes unaffected shelves.
    val currentSongState = rememberUpdatedState(currentSong)
    val isPlayingState = rememberUpdatedState(isPlaying)

    // Stabilize callback references so shelves and cards skip cleanly on parent recompositions.
    val latestOnItemClick by rememberUpdatedState(onItemClick)
    val latestOnItemLongPress by rememberUpdatedState(onItemLongPress)
    val hasLongPress = onItemLongPress != null
    val stableOnItemClick: (ShelfItem, String) -> Unit = remember {
        { item, shelfTitle -> latestOnItemClick(item, shelfTitle) }
    }
    val stableOnItemLongPress: ((ShelfItem) -> Unit)? = remember(hasLongPress) {
        if (hasLongPress) { item -> latestOnItemLongPress?.invoke(item) } else null
    }

    val feedContentPadding = remember(contentPadding, title) {
        if (title != null) {
            PaddingValues(
                top = (contentPadding.calculateTopPadding() - HOME_TITLE_LIFT).coerceAtLeast(0.dp),
                bottom = contentPadding.calculateBottomPadding(),
            )
        } else {
            contentPadding
        }
    }

    // Top Picks' pictures and motion wait for the feed — see LocalArtworkImages.
    val feedReady = state !is UiState.Loading
    CompositionLocalProvider(
        LocalArtworkMotion provides (artworkMotion && feedReady),
        LocalArtworkImages provides feedReady,
    ) {
        // The loops also hold still while the feed is being scrolled — see
        // LocalArtworkScrolling for why that is asked rather than provided.
        PausedWhileScrolling(listState) {
            PullToRefresh(
                refreshing = refreshing,
                onRefresh = onRefresh,
                state = pullState,
                modifier = modifier,
            ) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    // The heading sits higher than the other tabs' first row: pull the
                    // whole feed up by [HOME_TITLE_LIFT] with it.
                    contentPadding = feedContentPadding,
                ) {
                    if (title != null) {
                        item(key = "home-title") { HomeTitle(title) }
                    } else {
                        item(key = "home-top-anchor") { Spacer(Modifier.height(topHeadroom)) }
                    }
                    if (!signedIn && onSignIn != null) {
                        item(key = "sign-in-banner") {
                            // Read in this item, so a scroll starting or ending
                            // recomposes the banner alone.
                            SignInBanner(
                                onSignIn = onSignIn,
                                modifier = Modifier.padding(bottom = 8.dp),
                                motion = LocalArtworkMotion.current && !listState.isScrollInProgress,
                            )
                        }
                    }
                    if (onTopPickClick != null) {
                        when {
                            !topPicks.isNullOrEmpty() -> item(key = "top-picks") {
                                TopPicksShelf(
                                    picks = topPicks,
                                    listenerName = listenerName,
                                    onClick = onTopPickClick,
                                    onLongPress = onTopPickLongPress,
                                )
                            }
                            topPicks == null && topPicksLoading -> topPicksSkeleton()
                        }
                    }
                    when (state) {
                        is UiState.Loading -> {
                            if (recentlyPlayedLoading) {
                                recentlyPlayedSkeleton()
                                // Recents owns the leading layout while its request is
                                // pending, so the feed behind it starts with ordinary
                                // shelf placeholders rather than another hero card.
                                feedSkeleton(firstIsHero = false)
                            } else {
                                feedSkeleton(firstIsHero = leadHero)
                            }
                        }
                        is UiState.Error -> item(key = "home-error") {
                            MessageState(state.message, actionLabel = stringResource(Res.string.retry), onAction = onRetry)
                        }
                        is UiState.Success -> {
                            if (recentlyPlayedLoading) {
                                recentlyPlayedSkeleton()
                            }
                            // The loading skeleton already owns the hero slot. Until
                            // Recently Played lands, every real shelf must retain its
                            // compact-card layout instead of briefly becoming a hero.
                            itemsIndexedShelves(
                                shelves = state.data,
                                onMoodClick = onMoodClick,
                                onMoodsShowAll = onMoodsShowAll,
                                onItemClick = stableOnItemClick,
                                onItemLongPress = stableOnItemLongPress,
                                currentSongState = currentSongState,
                                isPlayingState = isPlayingState,
                                firstIsHero = leadHero && !recentlyPlayedLoading,
                            )
                            if (loadingMore) feedMoreSkeleton()
                        }
                    }
                }
            }
        }
    }

    if (onLoadMore != null && state is UiState.Success) {
        val loadMore by rememberUpdatedState(onLoadMore)
        // Re-checked on every layout change, rather than on the rising edge of
        // "the tail is in view". A page that appends only a shelf or two leaves
        // the list still near its end, so an edge-triggered effect would never
        // fire a second time: the feed dead-ended at the bottom with no
        // skeleton and no request in flight to explain it. Restarting on
        // [loadingMore] re-checks the moment a page settles, so the next one is
        // asked for while the tail is still on screen to show it loading.
        LaunchedEffect(listState, loadingMore) {
            snapshotFlow {
                val layout = listState.layoutInfo
                (layout.visibleItemsInfo.lastOrNull()?.index ?: -1) to layout.totalItemsCount
            }.collect { (lastVisible, total) ->
                if (!loadingMore && total > 0 && lastVisible >= total - 3) loadMore()
            }
        }
    }
}

/**
 * Recents mirrors the artist page's top-tracks pager. Any other lead shelf keeps
 * Apple's full-bleed treatment, while the remaining shelves use square cards.
 */
private fun LazyListScope.itemsIndexedShelves(
    shelves: List<HomeShelf>,
    onItemClick: (ShelfItem, String) -> Unit,
    onItemLongPress: ((ShelfItem) -> Unit)?,
    currentSongState: State<Song?>,
    isPlayingState: State<Boolean>,
    firstIsHero: Boolean = true,
    onMoodClick: ((TopPickMood, String) -> Unit)? = null,
    onMoodsShowAll: () -> Unit = {},
) {
    shelves.forEachIndexed { index, shelf ->
        // Find Your Mood follows the lead shelf, as on Apple Music's Home.
        if (index == 1 && onMoodClick != null) {
            item(key = "find-your-mood", contentType = "find_your_mood") {
                FindYourMoodShelf(onMoodClick, onMoodsShowAll)
            }
        }
        item(key = "${shelf.title}#$index", contentType = "shelf") {
            val openItem: (ShelfItem) -> Unit = remember(onItemClick, shelf.title) {
                { item -> onItemClick(item, shelf.title) }
            }
            // Listen again and Quick picks are lists on the web player, as
            // Recents is here: one pager for all three.
            if (shelf.layout == ShelfLayout.LIST ||
                (index == 0 && shelf.title.equals(RECENTS_TITLE, ignoreCase = true))
            ) {
                RecentShelf(
                    shelf = shelf,
                    onItemClick = openItem,
                    onItemLongPress = onItemLongPress,
                    currentSongState = currentSongState,
                    isPlayingState = isPlayingState,
                )
            } else if (index == 0 && firstIsHero && shelf.layout == ShelfLayout.CARDS) {
                HeroShelf(
                    shelf = shelf,
                    onItemClick = openItem,
                    onItemLongPress = onItemLongPress,
                    currentSongState = currentSongState,
                    isPlayingState = isPlayingState,
                )
            } else {
                ShelfImpl(
                    shelf = shelf,
                    onItemClick = openItem,
                    onItemLongPress = onItemLongPress,
                    leadingCard = null,
                    currentSongState = currentSongState,
                    isPlayingState = isPlayingState,
                )
            }
        }
    }
}

/** The same four-rows-per-page treatment used by an artist's Top songs. */
@Composable
private fun RecentShelf(
    shelf: HomeShelf,
    onItemClick: (ShelfItem) -> Unit,
    onItemLongPress: ((ShelfItem) -> Unit)?,
    currentSongState: State<Song?>,
    isPlayingState: State<Boolean>,
) {
    val columns = remember(shelf.items) { shelf.items.chunked(RECENT_TRACKS_PER_COLUMN) }
    val playingMatchState = remember(shelf.items, currentSongState) {
        derivedStateOf { shelf.items.resolvePlayingMatch(currentSongState.value) }
    }

    Column(Modifier.padding(bottom = 26.dp)) {
        RecentSectionHeader(title = localizeShelfTitle(shelf.title), subtitle = localizeShelfSubtitle(shelf.subtitle))
        BoxWithConstraints {
            val columnWidth = trackColumnWidth(maxWidth)
            ShelfRow(
                contentPadding = PaddingValues(horizontal = PAGE_GUTTER),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                itemsIndexed(
                    items = columns,
                    key = { colIndex, col ->
                        val lead = col.firstOrNull()
                        val leadId = lead?.videoId ?: lead?.browseId ?: lead?.title ?: ""
                        "$colIndex:$leadId"
                    },
                    contentType = { _, _ -> "recent_column" },
                ) { _, column ->
                    Column(Modifier.width(columnWidth)) {
                        column.forEach { item ->
                            RecentTrackRowSlot(
                                item = item,
                                onItemClick = onItemClick,
                                onItemLongPress = onItemLongPress,
                                playingMatchState = playingMatchState,
                                isPlayingState = isPlayingState,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RecentTrackRowSlot(
    item: ShelfItem,
    onItemClick: (ShelfItem) -> Unit,
    onItemLongPress: ((ShelfItem) -> Unit)?,
    playingMatchState: State<PlayingMatch>,
    isPlayingState: State<Boolean>,
) {
    val onClick = remember(item, onItemClick) { { onItemClick(item) } }
    val onLongPress = remember(item, onItemLongPress) {
        onItemLongPress?.let { cb -> { cb(item) } }
    }
    val isCurrent by remember(item, playingMatchState) {
        derivedStateOf { playingMatchState.value.matches(item) }
    }
    val itemPlaying by remember(item, playingMatchState, isPlayingState) {
        derivedStateOf { isPlayingState.value && playingMatchState.value.matches(item) }
    }
    RecentTrackRow(
        item = item,
        onClick = onClick,
        onLongPress = onLongPress,
        isCurrent = isCurrent,
        isPlaying = itemPlaying,
    )
}

@Composable
private fun RecentSectionHeader(title: String, subtitle: String) {
    Column(
        modifier = Modifier
            .padding(horizontal = PAGE_GUTTER, vertical = 10.dp)
            .fillMaxWidth(),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (subtitle.isNotBlank()) {
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun RecentTrackRow(
    item: ShelfItem,
    onClick: () -> Unit,
    onLongPress: (() -> Unit)?,
    isCurrent: Boolean,
    isPlaying: Boolean,
) {
    CompactTrackRow(
        title = item.title,
        subtitle = item.subtitle,
        thumbnailUrl = item.thumbnailUrl,
        onClick = onClick,
        onLongPress = onLongPress,
        isCurrent = isCurrent,
        isPlaying = isPlaying,
        isVideo = item.isVideo,
    )
}

/**
 * One row of Recents' four-to-a-column pager. Public so the desktop artist page
 * can list its top songs the same way.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun CompactTrackRow(
    title: String,
    subtitle: String,
    thumbnailUrl: String?,
    onClick: () -> Unit,
    onLongPress: (() -> Unit)?,
    isCurrent: Boolean = false,
    isPlaying: Boolean = false,
    /** A music video: its thumbnail at 16:9 rather than squared off. */
    isVideo: Boolean = false,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .longPressMenuClickable(onClick = onClick, onLongClick = onLongPress)
            .contextClick(onLongPress)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.trackArtSize(48.dp, isVideo)) {
            AsyncImage(
                model = thumbnailUrl.artworkAt(ROW_ART_PX),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .matchParentSize()
                    .clip(TrackThumbShape)
                    .thumbnailBorder(TrackThumbShape)
                    .background(MaterialTheme.colorScheme.surfaceVariant),
            )
            if (isCurrent && isPlaying) SearchPlayingBars(Modifier.align(Alignment.Center))
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (onLongPress != null) {
            RowMoreButton(onClick = onLongPress)
        }
    }
}

/**
 * Listen now's large heading, with the wordmark stacked above it.
 *
 * Only the home tab carries it — the top bar no longer shows the logo, so this
 * is where the app's mark lives. Its height is taken from the heading's own
 * font size rather than a fixed dp, so the two keep their proportion under the
 * system font scale.
 */
@Composable
private fun HomeTitle(title: String, modifier: Modifier = Modifier) {
    val style = MaterialTheme.typography.displayLarge
    val logoHeight = with(LocalDensity.current) { (style.fontSize * LOGO_TO_FONT).toDp() }
    Column(modifier = modifier.padding(horizontal = PAGE_GUTTER, vertical = 8.dp)) {
        Icon(
            painter = painterResource(Res.drawable.ic_logo),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier
                .padding(bottom = 14.dp)
                .height(logoHeight)
                .aspectRatio(LOGO_ASPECT),
        )
        // "Listen now" is hidden for now; the wordmark above stays.
        // Text(
        //     text = title,
        //     style = style,
        //     color = MaterialTheme.colorScheme.onBackground,
        // )
    }
}

/** The wordmark's height against the heading's font size. */
private const val LOGO_TO_FONT = 1.15f

/** ic_logo's viewport aspect ratio: 860 / 320 = 2.6875f */
private const val LOGO_ASPECT = 860f / 320f

/**
 * Shared by the home feed, Explore and Library so headings line up across tabs.
 *
 * [onShowAll] is only ever set on Library, whose rows stop at five cards
 * rather than running the shelf's whole length — see [LibraryGridShelf].
 * Home and Explore never pass it, so their heading is unchanged.
 */
@Composable
internal fun SectionHeader(title: String, subtitle: String = "", onShowAll: (() -> Unit)? = null) {
    val displayTitle = localizeShelfTitle(title)
    val displaySubtitle = localizeShelfSubtitle(subtitle)
    Row(
        modifier = Modifier
            .padding(horizontal = PAGE_GUTTER, vertical = 10.dp)
            .fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = displayTitle,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (displaySubtitle.isNotBlank()) {
                Text(
                    text = displaySubtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (onShowAll != null) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = ripple(bounded = true),
                        onClick = onShowAll,
                    )
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = stringResource(Res.string.show_all),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

@Composable
internal fun localizeShelfTitle(title: String): String {
    val trimmed = title.trim()
    return when {
        trimmed.equals("Recents", ignoreCase = true) ||
            trimmed.equals("Recently played", ignoreCase = true) ||
            trimmed.equals("Gần đây", ignoreCase = true) ||
            trimmed.equals("最近", ignoreCase = true) ->
            stringResource(Res.string.shelf_recents)
        trimmed.equals("Playlists", ignoreCase = true) ||
            trimmed.equals("Danh sách phát", ignoreCase = true) ||
            trimmed.equals("再生リスト", ignoreCase = true) ->
            stringResource(Res.string.playlists)
        trimmed.equals("Albums", ignoreCase = true) ||
            trimmed.equals("Album", ignoreCase = true) ||
            trimmed.equals("アルバム", ignoreCase = true) ->
            stringResource(Res.string.albums)
        trimmed.equals("Artists", ignoreCase = true) ||
            trimmed.equals("Nghệ sĩ", ignoreCase = true) ||
            trimmed.equals("アーティスト", ignoreCase = true) ->
            stringResource(Res.string.artists)
        trimmed.equals("Subscriptions", ignoreCase = true) ||
            trimmed.equals("Đã đăng ký", ignoreCase = true) ||
            trimmed.equals("登録チャンネル", ignoreCase = true) ->
            stringResource(Res.string.subscriptions)
        trimmed.equals("Trending community playlists", ignoreCase = true) ||
            trimmed.equals("Danh sách phát cộng đồng thịnh hành", ignoreCase = true) ||
            trimmed.equals("Danh sách phát thịnh hành trong cộng đồng người dùng", ignoreCase = true) ||
            trimmed.equals("急上昇のコミュニティ再生リスト", ignoreCase = true) ->
            stringResource(Res.string.shelf_trending_community_playlists)
        trimmed.equals("Featured playlists for you", ignoreCase = true) ||
            trimmed.equals("Danh sách phát đề xuất cho bạn", ignoreCase = true) ||
            trimmed.equals("Danh sách phát nổi bật dành cho bạn", ignoreCase = true) ||
            trimmed.equals("おすすめの再生リスト", ignoreCase = true) ->
            stringResource(Res.string.shelf_featured_playlists_for_you)
        trimmed.equals("Quick picks", ignoreCase = true) ||
            trimmed.equals("Lựa chọn nhanh", ignoreCase = true) ||
            trimmed.equals("Chọn nhanh đài phát", ignoreCase = true) ||
            trimmed.equals("クイック ミックス", ignoreCase = true) ->
            stringResource(Res.string.shelf_quick_picks)
        trimmed.equals("Listen again", ignoreCase = true) ||
            trimmed.equals("Nghe lại", ignoreCase = true) ||
            trimmed.equals("もう一度聴く", ignoreCase = true) ->
            stringResource(Res.string.shelf_listen_again)
        trimmed.equals("Mixed for you", ignoreCase = true) ||
            trimmed.equals("Dành riêng cho bạn", ignoreCase = true) ||
            trimmed.equals("ミックス", ignoreCase = true) ->
            stringResource(Res.string.shelf_mixed_for_you)
        trimmed.startsWith("Similar to", ignoreCase = true) -> {
            val rest = trimmed.substring(10).trim()
            stringResource(Res.string.shelf_similar_to, rest)
        }
        trimmed.startsWith("Tương tự như", ignoreCase = true) -> {
            val rest = trimmed.substring(12).trim()
            stringResource(Res.string.shelf_similar_to, rest)
        }
        trimmed.equals("Forgotten favorites", ignoreCase = true) ||
            trimmed.equals("Giai điệu quen thuộc", ignoreCase = true) ||
            trimmed.equals("よく聴いたお気に入りの曲", ignoreCase = true) ->
            stringResource(Res.string.shelf_forgotten_favorites)
        trimmed.equals("Recommended music videos", ignoreCase = true) ||
            trimmed.equals("Video âm nhạc đề xuất", ignoreCase = true) ||
            trimmed.equals("おすすめのミュージック ビデオ", ignoreCase = true) ->
            stringResource(Res.string.shelf_recommended_music_videos)
        trimmed.equals("From your library", ignoreCase = true) ||
            trimmed.equals("Từ thư viện của bạn", ignoreCase = true) ||
            trimmed.equals("ライブラリから", ignoreCase = true) ->
            stringResource(Res.string.shelf_from_your_library)
        trimmed.equals("Charts", ignoreCase = true) ||
            trimmed.equals("Bảng xếp hạng", ignoreCase = true) ||
            trimmed.equals("チャート", ignoreCase = true) ->
            stringResource(Res.string.shelf_charts)
        trimmed.equals("New releases", ignoreCase = true) ||
            trimmed.equals("Bản phát hành mới", ignoreCase = true) ||
            trimmed.equals("最新リリース", ignoreCase = true) ->
            stringResource(Res.string.shelf_new_releases)
        trimmed.equals("Top music videos", ignoreCase = true) ||
            trimmed.equals("Video âm nhạc hàng đầu", ignoreCase = true) ||
            trimmed.equals("人気のミュージック ビデオ", ignoreCase = true) ->
            stringResource(Res.string.shelf_top_music_videos)
        trimmed.equals("For you", ignoreCase = true) ||
            trimmed.equals("Dành cho bạn", ignoreCase = true) ||
            trimmed.equals("あなたへのおすすめ", ignoreCase = true) ->
            stringResource(Res.string.shelf_for_you)
        trimmed.equals("Hits today", ignoreCase = true) ||
            trimmed.equals("Today's Hits", ignoreCase = true) ||
            trimmed.equals("Bản hit hôm nay", ignoreCase = true) ||
            trimmed.equals("今日のヒット曲", ignoreCase = true) ->
            stringResource(Res.string.shelf_hits_today)
        trimmed.equals("Artists on the rise", ignoreCase = true) ||
            trimmed.equals("Nghệ sĩ đang lên", ignoreCase = true) ->
            stringResource(Res.string.shelf_artists_on_the_rise)
        trimmed.equals("Concerts", ignoreCase = true) ||
            trimmed.equals("Buổi hòa nhạc", ignoreCase = true) ||
            trimmed.equals("コンサート", ignoreCase = true) ->
            stringResource(Res.string.shelf_concerts)
        trimmed.startsWith("Shorts", ignoreCase = true) ||
            trimmed.equals("Shorts nổi bật", ignoreCase = true) ||
            trimmed.equals("ショート", ignoreCase = true) ->
            stringResource(Res.string.shelf_shorts)
        trimmed.equals("Trending", ignoreCase = true) ||
            trimmed.equals("Thịnh hành", ignoreCase = true) ||
            trimmed.equals("急上昇", ignoreCase = true) ->
            stringResource(Res.string.shelf_trending)
        else -> title
    }
}

@Composable
internal fun localizeShelfSubtitle(subtitle: String): String {
    val trimmed = subtitle.trim()
    return when {
        trimmed.equals("TOP TUNES RIGHT NOW", ignoreCase = true) ||
            trimmed.equals("Top tunes right now", ignoreCase = true) ||
            trimmed.equals("Giai điệu hàng đầu hiện nay", ignoreCase = true) ||
            trimmed.equals("注目の曲", ignoreCase = true) ->
            stringResource(Res.string.shelf_top_tunes_right_now)
        trimmed.equals("From the community", ignoreCase = true) ||
            trimmed.equals("Từ cộng đồng", ignoreCase = true) ||
            trimmed.equals("コミュニティより", ignoreCase = true) ->
            stringResource(Res.string.shelf_from_the_community)
        trimmed.equals("YouTube Charts", ignoreCase = true) ||
            trimmed.equals("Bảng xếp hạng YouTube", ignoreCase = true) ||
            trimmed.equals("YouTube チャート", ignoreCase = true) ->
            stringResource(Res.string.shelf_youtube_charts)
        else -> subtitle
    }
}

private enum class SubtitleTokenKind {
    SONG,
    SINGLE,
    CHART,
    PLAYLIST,
    VIEWS,
    PLAYS,
    SONGS,
}

private class SubtitleSegment(
    val raw: String,
    val kind: SubtitleTokenKind?,
    val count: String? = null,
)

private fun extractDigitCount(trimmed: String): String? {
    val spaceIdx = trimmed.lastIndexOf(' ')
    if (spaceIdx <= 0) return null
    var end = spaceIdx
    while (end > 0 && trimmed[end - 1].isWhitespace()) end--
    var start = 0
    while (start < end && trimmed[start].isWhitespace()) start++
    if (start >= end) return null
    var hasDigit = false
    for (i in start until end) {
        if (trimmed[i].isDigit()) {
            hasDigit = true
            break
        }
    }
    return if (hasDigit) trimmed.substring(start, end) else null
}

private fun parseSubtitleSegment(part: String): SubtitleSegment {
    val trimmed = part.trim()
    if (trimmed.isEmpty()) return SubtitleSegment(part, null)

    val exactKind = when {
        trimmed.equals("Song", ignoreCase = true) ||
            trimmed.equals("Titre", ignoreCase = true) ||
            trimmed.equals("Bài hát", ignoreCase = true) ||
            trimmed == "曲" -> SubtitleTokenKind.SONG
        trimmed.equals("Single", ignoreCase = true) ||
            trimmed.equals("Đĩa đơn", ignoreCase = true) ||
            trimmed == "シングル" -> SubtitleTokenKind.SINGLE
        trimmed.equals("Chart", ignoreCase = true) ||
            trimmed.equals("Bảng xếp hạng", ignoreCase = true) ||
            trimmed == "チャート" -> SubtitleTokenKind.CHART
        trimmed.equals("Playlist", ignoreCase = true) ||
            trimmed.equals("Danh sách phát", ignoreCase = true) ||
            trimmed == "再生リスト" -> SubtitleTokenKind.PLAYLIST
        else -> null
    }
    if (exactKind != null) return SubtitleSegment(part, exactKind)

    val countKind = when {
        trimmed.endsWith(" views", ignoreCase = true) ||
            trimmed.endsWith(" view", ignoreCase = true) ||
            trimmed.endsWith(" lượt xem", ignoreCase = true) ||
            trimmed.endsWith(" 回視聴") ||
            trimmed.endsWith("回視聴") -> SubtitleTokenKind.VIEWS
        trimmed.endsWith(" plays", ignoreCase = true) ||
            trimmed.endsWith(" play", ignoreCase = true) ||
            trimmed.endsWith(" lượt phát", ignoreCase = true) ||
            trimmed.endsWith(" 回再生") ||
            trimmed.endsWith("回再生") -> SubtitleTokenKind.PLAYS
        trimmed.endsWith(" songs", ignoreCase = true) ||
            trimmed.endsWith(" song", ignoreCase = true) ||
            trimmed.endsWith(" bài hát", ignoreCase = true) ||
            trimmed.endsWith(" 曲") ||
            trimmed.endsWith("曲") -> SubtitleTokenKind.SONGS
        else -> null
    }
    if (countKind != null) {
        val count = extractDigitCount(trimmed)
        if (count != null) return SubtitleSegment(part, countKind, count)
    }
    return SubtitleSegment(part, null)
}

/**
 * Returns `null` whenever no part of [subtitle] requires localization so plain
 * artist/album subtitles bypass list splitting and `stringResource` lookups.
 */
private fun parseCardSubtitle(subtitle: String): List<SubtitleSegment>? {
    if (subtitle.isBlank()) return null
    val firstDelim = subtitle.indexOf(CARD_SUBTITLE_DELIMITER)
    if (firstDelim < 0) {
        val seg = parseSubtitleSegment(subtitle)
        return if (seg.kind != null) listOf(seg) else null
    }
    var start = 0
    var anyLocalized = false
    val segments = ArrayList<SubtitleSegment>(3)
    while (true) {
        val delim = subtitle.indexOf(CARD_SUBTITLE_DELIMITER, start)
        val raw = if (delim < 0) subtitle.substring(start) else subtitle.substring(start, delim)
        val seg = parseSubtitleSegment(raw)
        if (seg.kind != null) anyLocalized = true
        segments.add(seg)
        if (delim < 0) break
        start = delim + CARD_SUBTITLE_DELIMITER.length
    }
    return if (anyLocalized) segments else null
}

@Composable
private fun resolveSubtitleSegment(segment: SubtitleSegment): String = when (segment.kind) {
    SubtitleTokenKind.SONG -> stringResource(Res.string.shelf_song_item)
    SubtitleTokenKind.SINGLE -> stringResource(Res.string.shelf_single)
    SubtitleTokenKind.CHART -> stringResource(Res.string.shelf_chart)
    SubtitleTokenKind.PLAYLIST -> stringResource(Res.string.playlist)
    SubtitleTokenKind.VIEWS -> stringResource(Res.string.card_views_format, segment.count.orEmpty())
    SubtitleTokenKind.PLAYS -> stringResource(Res.string.card_plays_format, segment.count.orEmpty())
    SubtitleTokenKind.SONGS -> stringResource(Res.string.card_songs_format, segment.count.orEmpty())
    null -> segment.raw
}

@Composable
internal fun localizeCardSubtitle(subtitle: String): String {
    val segments = remember(subtitle) { parseCardSubtitle(subtitle) } ?: return subtitle
    if (segments.size == 1) {
        return resolveSubtitleSegment(segments[0])
    }
    val sb = StringBuilder(subtitle.length + 8)
    for (i in 0 until segments.size) {
        if (i > 0) sb.append(CARD_SUBTITLE_DELIMITER)
        sb.append(resolveSubtitleSegment(segments[i]))
    }
    return sb.toString()
}

@Composable
private fun HeroShelf(
    shelf: HomeShelf,
    onItemClick: (ShelfItem) -> Unit,
    onItemLongPress: ((ShelfItem) -> Unit)?,
    currentSongState: State<Song?>,
    isPlayingState: State<Boolean>,
) {
    val playingMatchState = remember(shelf.items, currentSongState) {
        derivedStateOf { shelf.items.resolvePlayingMatch(currentSongState.value) }
    }
    Column(Modifier.padding(bottom = 26.dp)) {
        SectionHeader(shelf.title, shelf.subtitle)
        // Measured rather than taken as a share of the parent, because the card
        // has a ceiling as well as a fraction — see [heroCardWidth]. A fixed
        // width is also the only one of the two the aspect ratio below can turn
        // into a height, so the card keeps its shape however it was arrived at.
        BoxWithConstraints {
            val cardWidth = heroCardWidth(maxWidth)
            ShelfRow(
                state = rememberLazyListState(),
                contentPadding = PaddingValues(horizontal = PAGE_GUTTER),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                items(
                    items = shelf.items,
                    key = { item -> item.videoId ?: item.browseId ?: item.title },
                    contentType = { "hero_card" },
                ) { item ->
                    HeroCardSlot(
                        item = item,
                        onItemClick = onItemClick,
                        onItemLongPress = onItemLongPress,
                        modifier = Modifier.width(cardWidth),
                        playingMatchState = playingMatchState,
                        isPlayingState = isPlayingState,
                    )
                }
            }
        }
    }
}

@Composable
private fun HeroCardSlot(
    item: ShelfItem,
    onItemClick: (ShelfItem) -> Unit,
    onItemLongPress: ((ShelfItem) -> Unit)?,
    modifier: Modifier,
    playingMatchState: State<PlayingMatch>,
    isPlayingState: State<Boolean>,
) {
    val onClick = remember(item, onItemClick) { { onItemClick(item) } }
    val onLongPress = remember(item, onItemLongPress) {
        onItemLongPress?.let { cb -> { cb(item) } }
    }
    val isCurrent by remember(item, playingMatchState) {
        derivedStateOf { playingMatchState.value.matches(item) }
    }
    val itemPlaying by remember(item, playingMatchState, isPlayingState) {
        derivedStateOf { isPlayingState.value && playingMatchState.value.matches(item) }
    }
    HeroCard(
        item = item,
        onClick = onClick,
        onLongPress = onLongPress,
        modifier = modifier,
        isCurrent = isCurrent,
        isPlaying = itemPlaying,
    )
}

/** Big card: artwork with the caption laid over a scrim, as on Listen Now. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HeroCard(
    item: ShelfItem,
    onClick: () -> Unit,
    onLongPress: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    isCurrent: Boolean = false,
    isPlaying: Boolean = false,
) {
    Box(
        modifier = modifier
            .aspectRatio(HERO_CARD_RATIO)
            .clip(HeroCardShape)
            .thumbnailBorder(HeroCardShape)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .longPressMenuClickable(onClick = onClick, onLongClick = onLongPress)
            .contextClick(onLongPress),
    ) {
        AsyncImage(
            model = item.thumbnailUrl.artworkAt(HEADER_ART_PX),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
        if (isCurrent && isPlaying) SearchPlayingBars(Modifier.align(Alignment.Center))
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomStart)
                .background(HeroCardScrim)
                .padding(start = 16.dp, end = 16.dp, top = 34.dp, bottom = 14.dp),
        ) {
            Text(
                text = item.title,
                style = MaterialTheme.typography.titleLarge,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (item.subtitle.isNotBlank()) {
                val displaySubtitle = localizeCardSubtitle(item.subtitle)
                Text(
                    text = displaySubtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White.copy(alpha = 0.72f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * [leadingCard] rides at the head of the row, ahead of the content — the
 * Library tab's "New playlist" tile, which belongs among the playlists rather
 * than in a bar somewhere above them. [onItemLongPress] opens the album /
 * playlist menu, and is null only where a card points at something with no
 * track list behind it to act on.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun Shelf(
    shelf: HomeShelf,
    onItemClick: (ShelfItem) -> Unit,
    onItemLongPress: ((ShelfItem) -> Unit)? = null,
    leadingCard: (@Composable () -> Unit)? = null,
    currentSong: Song? = null,
    isPlaying: Boolean = false,
) {
    val currentSongState = rememberUpdatedState(currentSong)
    val isPlayingState = rememberUpdatedState(isPlaying)
    ShelfImpl(
        shelf = shelf,
        onItemClick = onItemClick,
        onItemLongPress = onItemLongPress,
        leadingCard = leadingCard,
        currentSongState = currentSongState,
        isPlayingState = isPlayingState,
    )
}

@Composable
private fun ShelfImpl(
    shelf: HomeShelf,
    onItemClick: (ShelfItem) -> Unit,
    onItemLongPress: ((ShelfItem) -> Unit)?,
    leadingCard: (@Composable () -> Unit)?,
    currentSongState: State<Song?>,
    isPlayingState: State<Boolean>,
) {
    val playingMatchState = remember(shelf.items, currentSongState) {
        derivedStateOf { shelf.items.resolvePlayingMatch(currentSongState.value) }
    }
    val isVideoLayout = shelf.layout == ShelfLayout.VIDEO

    Column(Modifier.padding(bottom = 26.dp)) {
        SectionHeader(shelf.title, shelf.subtitle)
        ShelfRow(
            contentPadding = PaddingValues(horizontal = PAGE_GUTTER),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            leadingCard?.let { card -> item(key = "leading") { card() } }
            items(
                items = shelf.items,
                key = { item -> item.videoId ?: item.browseId ?: item.title },
                contentType = { if (isVideoLayout) "video_card" else "shelf_card" },
            ) { item ->
                ShelfItemSlot(
                    item = item,
                    isVideoLayout = isVideoLayout,
                    onItemClick = onItemClick,
                    onItemLongPress = onItemLongPress,
                    playingMatchState = playingMatchState,
                    isPlayingState = isPlayingState,
                )
            }
        }
    }
}

@Composable
private fun ShelfItemSlot(
    item: ShelfItem,
    isVideoLayout: Boolean,
    onItemClick: (ShelfItem) -> Unit,
    onItemLongPress: ((ShelfItem) -> Unit)?,
    playingMatchState: State<PlayingMatch>,
    isPlayingState: State<Boolean>,
) {
    val onClick = remember(item, onItemClick) { { onItemClick(item) } }
    val onLongPress = remember(item, onItemLongPress) {
        onItemLongPress?.let { cb -> { cb(item) } }
    }
    val isCurrent by remember(item, playingMatchState) {
        derivedStateOf { playingMatchState.value.matches(item) }
    }
    val itemPlaying by remember(item, playingMatchState, isPlayingState) {
        derivedStateOf { isPlayingState.value && playingMatchState.value.matches(item) }
    }
    if (isVideoLayout) {
        VideoShelfCard(
            item = item,
            onClick = onClick,
            onLongPress = onLongPress,
            isCurrent = isCurrent,
            isPlaying = itemPlaying,
        )
    } else {
        ShelfCard(
            item = item,
            onClick = onClick,
            onLongPress = onLongPress,
            isCurrent = isCurrent,
            isPlaying = itemPlaying,
        )
    }
}

/**
 * A music video, as the web player lays one out: the thumbnail at its own
 * 16:9 rather than cropped into a square, the title and credit under it. About
 * as tall as the square cards, so a video shelf sits in the feed's rhythm.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun VideoShelfCard(
    item: ShelfItem,
    onClick: () -> Unit,
    onLongPress: (() -> Unit)? = null,
    modifier: Modifier = Modifier.width(VIDEO_CARD_WIDTH),
    isCurrent: Boolean = false,
    isPlaying: Boolean = false,
    titleColor: Color = MaterialTheme.colorScheme.onBackground,
    subtitleColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    placeholderColor: Color = MaterialTheme.colorScheme.surfaceVariant,
) {
    Column(
        modifier = modifier
            .longPressMenuClickable(onClick = onClick, onLongClick = onLongPress)
            .contextClick(onLongPress),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(VIDEO_ASPECT)
                .clip(ShelfCardShape)
                .thumbnailBorder(ShelfCardShape)
                .background(placeholderColor),
        ) {
            AsyncImage(
                // Video stills are not resizable googleusercontent art; the
                // largest the row listed is already about card size.
                model = item.thumbnailUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            if (isCurrent && isPlaying) SearchPlayingBars(Modifier.align(Alignment.Center))
        }
        Spacer(Modifier.height(10.dp))
        Text(
            text = item.title,
            style = MaterialTheme.typography.titleMedium,
            color = titleColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = localizeCardSubtitle(item.subtitle),
            style = MaterialTheme.typography.bodyMedium,
            color = subtitleColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** A music video's frame. */
const val VIDEO_ASPECT = 16f / 9f

/** Wide enough that a 16:9 card stands about as tall as a square [SHELF_CARD_WIDTH] one. */
val VIDEO_CARD_WIDTH = 248.dp

/**
 * A card that isn't a thing yet — the dashed "New playlist" tile at the head
 * of the Library's playlist row, sized to sit in line with the covers beside
 * it rather than as a button bolted above them.
 */
@Composable
internal fun NewShelfCard(
    icon: ImageVector,
    label: String,
    subtitle: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier.width(SHELF_CARD_WIDTH),
    /** A full-colour mark drawn in place of [icon], for a card that stands for a brand. */
    logo: DrawableResource? = null,
) {
    Column(
        modifier = modifier.clickable(onClick = onClick),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            if (logo != null) {
                // The mark is a disc with the bars cut out, so tinting it
                // leaves the bars clear: white on dark, black on light.
                Icon(
                    painter = painterResource(logo),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.size(44.dp),
                )
            } else {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(34.dp),
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * A device-folder card: mesh gradient in the folder's colours with its glyph
 * on top. One composable for local music, WebDAV and SMB rather than three
 * copies of the same box.
 */
@Composable
private fun ServiceCard(colors: List<Color>, trackKey: String, icon: ImageVector) {
    val palette = remember { MeshPalette(colors) }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .clip(RoundedCornerShape(12.dp)),
        contentAlignment = Alignment.Center,
    ) {
        MeshGradientBackground(
            palette = palette,
            trackKey = trackKey,
            continuous = true,
            blurRadius = 24.dp,
        )
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = Color.White,
            modifier = Modifier.size(40.dp),
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ShelfCard(
    item: ShelfItem,
    onClick: () -> Unit,
    onLongPress: (() -> Unit)? = null,
    modifier: Modifier = Modifier.width(SHELF_CARD_WIDTH),
    /** Set on a Library playlist card that's in [AppSettings.pinnedPlaylists][com.abhishek.ame.music.data.settings.AppSettings.pinnedPlaylists]. */
    isPinned: Boolean = false,
    isCurrent: Boolean = false,
    isPlaying: Boolean = false,
) {
    Column(
        modifier = modifier
            .longPressMenuClickable(onClick = onClick, onLongClick = onLongPress)
            .contextClick(onLongPress),
    ) {
        when (item.browseId) {
            "local:downloads" -> {
                val palette = remember { MeshPalette(listOf(Color(0xFF1E3C72), Color(0xFF2A5298))) }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(1f)
                        .clip(ShelfCardShape),
                    contentAlignment = Alignment.Center,
                ) {
                    MeshGradientBackground(
                        palette = palette,
                        trackKey = "local:downloads",
                        continuous = true,
                        blurRadius = 24.dp,
                    )
                    Icon(
                        imageVector = AmeIcons.Download,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(40.dp),
                    )
                }
            }
            "local:all" -> ServiceCard(
                colors = listOf(Color(0xFF134E5E), Color(0xFF71B280)),
                trackKey = "local:all",
                icon = Icons.Rounded.LibraryMusic,
            )
            "local:cache" -> ServiceCard(
                colors = listOf(Color(0xFF42275A), Color(0xFF734B6D)),
                trackKey = "local:cache",
                icon = Icons.Rounded.Cached,
            )
            "local:webdav" -> ServiceCard(
                colors = listOf(Color(0xFF3A1C71), Color(0xFFD76D77)),
                trackKey = "local:webdav",
                icon = Icons.Rounded.Folder,
            )
            "local:smb" -> ServiceCard(
                colors = listOf(Color(0xFF0F2027), Color(0xFF2C5364)),
                trackKey = "local:smb",
                icon = Icons.Rounded.Storage,
            )
            else -> {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(1f)
                        .clip(ShelfCardShape)
                        .thumbnailBorder(ShelfCardShape)
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                ) {
                    AsyncImage(
                        model = item.thumbnailUrl.artworkAt(CARD_ART_PX),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                    if (isCurrent && isPlaying) SearchPlayingBars(Modifier.align(Alignment.Center))
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (isPinned) {
                Icon(
                    imageVector = AmeIcons.Pin,
                    contentDescription = stringResource(Res.string.pinned),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(14.dp),
                )
                Spacer(Modifier.width(4.dp))
            }
            Text(
                text = item.title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
        }
        val displaySubtitle = localizeCardSubtitle(item.subtitle)
        Text(
            text = displaySubtitle,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
