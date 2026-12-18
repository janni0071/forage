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
    // One scroll position per page and order: switching back to Latest keeps your place.
    val state = androidx.compose.runtime.key(page.channel, page.above, page.order) { rememberLazyGridState() }
    val list = page.list
    val saved = model.later.mapTo(HashSet()) { it.id }
    // Near the end of what's loaded, the next page.
    LaunchedEffect(state, list.videos.size) {
        snapshotFlow { state.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }
            .collect { last -> if (last >= state.layoutInfo.totalItemsCount - LOAD_AHEAD) model.moreCreatorVideos() }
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
            items(list.videos, key = { it.id.toString() }) { stub ->
                // Their name on every card would only repeat the page's.
                val meta = listOfNotNull(
                    formatViews(stub.views?.toString()), formatAge(stub.uploadedAt), "Short".takeIf { stub.isShort },
                ).joinToString("  ·  ")
                ResultCard(model, stub, liked = stub.id in model.searchLiked, saved = stub.id in saved, meta = meta)
            }
            item(span = { GridItemSpan(maxLineSpan) }, key = "end") {
                Box(Modifier.fillMaxWidth().padding(top = 8.dp), contentAlignment = Alignment.Center) {
                    when {
                        list.loading -> CircularProgressIndicator(Modifier.padding(16.dp))
                        list.problem != null -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(list.problem, color = c.onSurfaceVariant)
                            OutlinedButton(onClick = model::retryCreatorVideos, shape = RoundedCornerShape(12.dp), modifier = Modifier.padding(top = 10.dp)) { Text("Try again") }
                        }
                        list.videos.isEmpty() && list.end -> Text("No videos found", color = c.onSurfaceVariant)
                        list.end -> Text("That's all of them", color = c.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
        Scrollbar(state, Modifier.align(Alignment.CenterEnd).fillMaxHeight())
    }
}

@Composable
private fun CreatorHeader(model: AppModel, page: CreatorPage) {
    val c = MaterialTheme.colorScheme
    val compact = LocalCompact.current
    val followed = model.following.firstOrNull { it.channel == page.channel }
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
                    if (page.channel.id.startsWith("pornstar/")) "Performer" else "Channel",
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
        Row(Modifier.padding(top = 16.dp, bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((order, label) in listOf(CreatorOrder.LATEST to "Latest", CreatorOrder.POPULAR to "Most popular")) {
                androidx.compose.material3.FilterChip(
                    selected = page.order == order,
                    onClick = { model.creatorOrder(order) },
                    label = { Text(label) },
                    shape = RoundedCornerShape(10.dp),
                )
            }
        }
    }
}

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
