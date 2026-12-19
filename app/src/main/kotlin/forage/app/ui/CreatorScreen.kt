package forage.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material.icons.automirrored.outlined.PlaylistPlay
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.outlined.NotificationsNone
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import forage.app.AppModel
import forage.app.Creator
import forage.app.CreatorPage
import forage.core.source.CreatorOrder

/**
 * Someone's own page: all their videos, the newest first or their most watched, loading more on
 * the way down; Follow, and the bell for a notification when they upload. Back returns to where it
 * was opened from.
 */
@Composable
fun CreatorScreen(model: AppModel, page: CreatorPage) {
    val c = MaterialTheme.colorScheme
    val compact = LocalCompact.current
    val playlists = page.showingPlaylists && page.playlist == null
    // One scroll position per page and list: switching back to Latest keeps your place.
    val state = androidx.compose.runtime.key(page.channel, page.above, page.order, page.showingPlaylists, page.playlist?.url) { rememberLazyGridState() }
    val list = page.list
    val shelf = page.playlists
    val saved = model.later.mapTo(HashSet()) { it.id }
    // Near the end of what's loaded, the next page.
    LaunchedEffect(state, list.videos.size, shelf.playlists.size, playlists) {
        snapshotFlow { state.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }
            .collect { last ->
                if (last >= state.layoutInfo.totalItemsCount - LOAD_AHEAD) {
                    if (playlists) model.moreCreatorPlaylists() else model.moreCreatorVideos()
                }
            }
    }
    Box(Modifier.fillMaxSize()) {
        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = if (compact) 320.dp else 300.dp),
            state = state,
            modifier = Modifier.fillMaxSize().padding(end = scrollbarGap()),
            horizontalArrangement = Arrangement.spacedBy(20.dp),
            verticalArrangement = Arrangement.spacedBy(if (compact) 22.dp else 28.dp),
            contentPadding = PaddingValues(
                start = if (compact) 16.dp else 32.dp, end = 16.dp,
                top = if (compact) 4.dp else 16.dp, bottom = 120.dp,
            ),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }, key = "header") { CreatorHeader(model, page) }
            if (playlists) {
                items(shelf.playlists, key = { it.url }) { PlaylistCard(model, it) { model.openCreatorPlaylist(it) } }
                item(span = { GridItemSpan(maxLineSpan) }, key = "end") {
                    ListEnd(shelf.loading, shelf.problem, shelf.playlists.isEmpty() && shelf.end, shelf.end, "No playlists", model::retryCreatorPlaylists)
                }
            } else {
                page.playlist?.let { open ->
                    item(span = { GridItemSpan(maxLineSpan) }, key = "playlist") {
                        Column {
                            BackLink("Playlists", model::closeCreatorPlaylist)
                            Text(open.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                            open.videoCount?.let { n ->
                                Text(if (n == 1L) "1 video" else "$n videos", style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant)
                            }
                        }
                    }
                }
                items(list.videos, key = { it.id.toString() }) { stub ->
                    // Their name on every card would only repeat the page's (a playlist can hold others' videos).
                    val by = stub.channelName.takeIf { page.playlist != null && stub.channel != page.channel }
                    val meta = listOfNotNull(
                        by, formatViews(stub.views?.toString()), formatAge(stub.uploadedAt), "Short".takeIf { stub.isShort },
                    ).joinToString("  ·  ")
                    ResultCard(model, stub, liked = stub.id in model.searchLiked, saved = stub.id in saved, meta = meta)
                }
                item(span = { GridItemSpan(maxLineSpan) }, key = "end") {
                    ListEnd(list.loading, list.problem, list.videos.isEmpty() && list.end, list.end, "No videos found", model::retryCreatorVideos)
                }
            }
        }
        Scrollbar(state, Modifier.align(Alignment.CenterEnd).fillMaxHeight())
    }
}

/** Under a list: loading, why it stopped (with Try again), or that it's all there is. */
@Composable
private fun ListEnd(loading: Boolean, problem: String?, empty: Boolean, end: Boolean, emptyText: String, retry: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Box(Modifier.fillMaxWidth().padding(top = 8.dp), contentAlignment = Alignment.Center) {
        when {
            loading -> CircularProgressIndicator(Modifier.padding(16.dp))
            problem != null -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(problem, color = c.onSurfaceVariant)
                OutlinedButton(onClick = retry, shape = RoundedCornerShape(12.dp), modifier = Modifier.padding(top = 10.dp)) { Text("Try again") }
            }
            empty -> Text(emptyText, color = c.onSurfaceVariant)
            end -> Text("That's all of them", color = c.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
    }
}

/** One of a creator's playlists: its picture with how many videos it holds, and its name. */
@Composable
private fun PlaylistCard(model: AppModel, playlist: forage.core.source.CreatorPlaylist, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    var image by androidx.compose.runtime.remember(playlist.thumbnailUrl) { androidx.compose.runtime.mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null) }
    LaunchedEffect(playlist.thumbnailUrl) {
        val url = playlist.thumbnailUrl ?: return@LaunchedEffect
        if (model.showThumbnails) image = model.thumbnails.frame(url)
    }
    Column(Modifier.clip(RoundedCornerShape(14.dp)).clickable(onClick = onClick).pointerHoverIcon(PointerIcon.Hand)) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(14.dp)).background(c.surfaceVariant)) {
            image?.let {
                androidx.compose.foundation.Image(it, contentDescription = null, contentScale = androidx.compose.ui.layout.ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
            Row(
                Modifier.align(Alignment.BottomEnd).padding(8.dp).clip(RoundedCornerShape(6.dp))
                    .background(androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.75f)).padding(horizontal = 8.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.AutoMirrored.Outlined.PlaylistPlay, contentDescription = null, tint = androidx.compose.ui.graphics.Color.White, modifier = Modifier.size(16.dp))
                playlist.videoCount?.let {
                    Text(" $it", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, color = androidx.compose.ui.graphics.Color.White)
                }
            }
        }
        Text(
            playlist.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
            maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 10.dp),
        )
        playlist.videoCount?.let { n ->
            Text(if (n == 1L) "1 video" else "$n videos", style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant)
        }
    }
}

@Composable
private fun CreatorHeader(model: AppModel, page: CreatorPage) {
    val c = MaterialTheme.colorScheme
    val compact = LocalCompact.current
    val followed = model.following.firstOrNull { it.channel == page.channel }
    var more by androidx.compose.runtime.remember(page.channel) { androidx.compose.runtime.mutableStateOf(false) }
    Column {
        BackLink("Back", model::back)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Avatar(model, page.name, model.pictureOf(page.channel) ?: page.picture, if (compact) 56.dp else 72.dp)
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    page.name,
                    style = if (compact) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    listOfNotNull(
                        if (page.channel.id.startsWith("pornstar/")) "Performer" else "Channel",
                        formatSubscribers(page.subscribers),
                    ).joinToString("  ·  "),
                    style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant,
                )
            }
            if (!compact) FollowControls(model, Creator(page.channel, page.name), followed != null, followed?.bell == true)
        }
        if (compact) {
            Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                FollowControls(model, Creator(page.channel, page.name), followed != null, followed?.bell == true)
            }
        }
        // What they say about themselves: two lines, the rest on a tap.
        page.description?.let { about ->
            Text(
                about,
                style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant,
                maxLines = if (more) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 12.dp).widthIn(max = 760.dp).clip(RoundedCornerShape(8.dp))
                    .clickable { more = !more }.pointerHoverIcon(PointerIcon.Hand),
            )
        }
        Row(
            Modifier.padding(top = 16.dp, bottom = 4.dp).horizontalScroll(androidx.compose.foundation.rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for ((order, label) in listOf(CreatorOrder.LATEST to "Latest", CreatorOrder.POPULAR to "Most popular")) {
                androidx.compose.material3.FilterChip(
                    selected = page.order == order && !page.showingPlaylists,
                    onClick = { model.creatorOrder(order) },
                    label = { Text(label) },
                    shape = RoundedCornerShape(10.dp),
                )
            }
            if (model.hasCreatorPlaylists(page.channel)) {
                androidx.compose.material3.FilterChip(
                    selected = page.showingPlaylists,
                    onClick = { if (page.showingPlaylists) model.closeCreatorPlaylist() else model.showCreatorPlaylists() },
                    label = { Text("Playlists") },
                    shape = RoundedCornerShape(10.dp),
                )
            }
        }
    }
}

/** "21.5M subscribers", as the platform's counts are read; null when unknown. */
private fun formatSubscribers(count: Long?): String? =
    count?.let { formatViews(it.toString())?.replace(Regex("views?$"), if (it == 1L) "subscriber" else "subscribers") }

/** Follow (or Following) and, for those followed, the bell: a notification when they upload. */
@Composable
fun FollowControls(model: AppModel, creator: Creator, following: Boolean, bell: Boolean) {
    val id = creator.id ?: return
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FollowPill(following) { model.toggleFollow(creator) }
        if (following && model.bellsHere) BellButton(bell) { model.toggleBell(id) }
    }
}

/** "Follow", filled, or "Following", quiet: the same pill everywhere someone can be followed. */
@Composable
fun FollowPill(following: Boolean, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Box(
        Modifier
            .height(36.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(if (following) c.surfaceContainerHigh else c.onSurface)
            .clickable(onClick = onClick)
            .pointerHoverIcon(PointerIcon.Hand)
            .padding(horizontal = 18.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            if (following) "Following" else "Follow",
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = if (following) c.onSurface else c.surface,
        )
    }
}

/** The bell beside Following: filled while it rings for their uploads. */
@Composable
fun BellButton(on: Boolean, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Box(
        Modifier
            .size(36.dp)
            .clip(CircleShape)
            .background(if (on) Accent.pastelPink else c.surfaceContainerHigh)
            .clickable(onClick = onClick)
            .pointerHoverIcon(PointerIcon.Hand),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            if (on) Icons.Filled.NotificationsActive else Icons.Outlined.NotificationsNone,
            contentDescription = if (on) "Notifications on: turn off" else "Notify me of new uploads",
            tint = if (on) Accent.onAccent else c.onSurface,
            modifier = Modifier.size(20.dp),
        )
    }
}

/** How close to the end of what's loaded the next page is asked for, in cards. */
private const val LOAD_AHEAD = 6
