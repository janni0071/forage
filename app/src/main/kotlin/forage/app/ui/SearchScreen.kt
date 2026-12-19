package forage.app.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.automirrored.outlined.PlaylistAdd
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material.icons.filled.WatchLater
import androidx.compose.material.icons.outlined.ThumbUp
import androidx.compose.material.icons.outlined.WatchLater
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import forage.app.AppModel
import forage.core.source.VideoStub

/**
 * The results of a search from the search bar, on a page of their own: big cards, to watch as much
 * as to keep. Back returns to the tab.
 */
@Composable
fun SearchScreen(model: AppModel) {
    val c = MaterialTheme.colorScheme
    val compact = LocalCompact.current
    val state = rememberLazyGridState()
    val saved = model.later.mapTo(HashSet()) { it.id }
    Box(Modifier.fillMaxSize()) {
        LazyVerticalGrid(
            // One card across a phone, as many as fit in a window.
            columns = GridCells.Adaptive(minSize = if (compact) 320.dp else 300.dp),
            state = state,
            modifier = Modifier.fillMaxSize().padding(end = scrollbarGap()),
            horizontalArrangement = Arrangement.spacedBy(20.dp),
            verticalArrangement = Arrangement.spacedBy(if (compact) 22.dp else 28.dp),
            contentPadding = PaddingValues(
                start = if (compact) 16.dp else 32.dp, end = if (compact) 16.dp else 16.dp,
                top = if (compact) 4.dp else 16.dp, bottom = 120.dp,
            ),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column {
                    BackLink("Back", model::back)
                    Text(
                        "Results for \"${model.searchText.trim()}\"",
                        style = if (compact) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineSmall,
                    )
                    if (model.searchPlatforms.size > 1) {
                        val current = model.searchPlatform ?: model.searchPlatforms.first().first
                        Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("On", style = MaterialTheme.typography.labelLarge, color = c.onSurfaceVariant)
                            for ((id, name) in model.searchPlatforms) {
                                ToggleChip(name, id == current) {
                                    if (id != current) {
                                        model.searchPlatform = id
                                        model.searchVideos(model.searchText)
                                    }
                                }
                            }
                        }
                    }
                }
            }
            when {
                model.searching -> item(span = { GridItemSpan(maxLineSpan) }) {
                    Box(Modifier.fillMaxWidth().padding(top = 48.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                }
                model.searchResults.isEmpty() -> item(span = { GridItemSpan(maxLineSpan) }) {
                    Text(model.searchProblem ?: "Nothing found", color = c.onSurfaceVariant, modifier = Modifier.padding(top = 24.dp))
                }
                else -> {
                    // Shorts upright in a row of their own, ahead of the other results.
                    val shorts = model.searchResults.filter { it.isShort }
                    if (shorts.isNotEmpty()) item(span = { GridItemSpan(maxLineSpan) }, key = "shorts") {
                        ShortsShelf(model, shorts.map { stub -> ShortItem(stub.id, stub.title, stub.channelName, stub.durationSeconds, { model.showVideo(stub) }) })
                    }
                    items(model.searchResults.filter { !it.isShort }, key = { it.id.toString() }) { stub ->
                        ResultCard(model, stub, liked = stub.id in model.searchLiked, saved = stub.id in saved)
                    }
                }
            }
        }
        Scrollbar(state, Modifier.align(Alignment.CenterEnd).fillMaxHeight())
    }
}

/** One result: the picture to tap (or hold for a preview), what it is, and Play, Like, Later and Playlist. */
@Composable
fun ResultCard(
    model: AppModel, stub: VideoStub, liked: Boolean, saved: Boolean,
    meta: String = listOfNotNull(stub.channelName, formatAge(stub.uploadedAt), "Short".takeIf { stub.isShort }).joinToString("  ·  "),
) {
    val like = VideoAction(if (liked) Icons.Filled.ThumbUp else Icons.Outlined.ThumbUp, if (liked) "Liked" else "Like", liked) { model.likeFromSearch(stub) }
    val save = VideoAction(if (saved) Icons.Filled.WatchLater else Icons.Outlined.WatchLater, if (saved) "Saved for later" else "Save for later", saved) { model.toggleLater(stub) }
    val playlist = VideoAction(Icons.AutoMirrored.Outlined.PlaylistAdd, "Add to a playlist") { model.openAddToPlaylist(listOf(stub.id)) }
    val notInterested = VideoAction(Icons.Outlined.Block, "Not interested") { model.notInterestedFromSearch(stub) }
    // On a phone: a full-width card, its actions in the ⋮ menu and as swipes.
    if (LocalCompact.current) {
        return VideoCard(
            model, stub.id, stub.title, meta, stub.durationSeconds, { model.showVideo(stub) },
            listOf(like, save, playlist, notInterested),
            right = VideoAction(save.icon, if (saved) "Unsave" else "Save", saved, save.onClick), left = notInterested,
        )
    }
    val c = MaterialTheme.colorScheme
    if (model.removing(stub.id)) return
    val hover = remember { MutableInteractionSource() }
    val hovered by hover.collectIsHoveredAsState()
    val cardHover = remember { MutableInteractionSource() }
    val cardHovered by cardHover.collectIsHoveredAsState()
    val zoom by animateFloatAsState(if (hovered) 1.04f else 1f)
    // Anywhere on the card opens the video; the buttons on its thumbnail do their own thing.
    Column(Modifier.clip(RoundedCornerShape(14.dp)).hoverable(cardHover).clickable { model.showVideo(stub) }.pointerHoverIcon(PointerIcon.Hand)) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(14.dp))
                .background(c.surfaceVariant)
                .hoverable(hover)
                .pointerHoverIcon(PointerIcon.Hand)
                .clickable { model.showVideo(stub) },
        ) {
            if (model.showThumbnails) ThumbnailImage(model, stub.id, large = true, zoom = zoom, preview = hovered)
            formatDuration(stub.durationSeconds)?.let { Badge(it, Modifier.align(Alignment.BottomEnd).padding(8.dp)) }
            // As on YouTube: on the thumbnail while the mouse is over the card; one that's on stays.
            ThumbActions(listOf(like, save, playlist), cardHovered, Modifier.align(Alignment.TopEnd))
        }
        Text(
            stub.title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 10.dp),
        )
        if (meta.isNotEmpty()) {
            Text(meta, style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp, bottom = 4.dp))
        }
    }
}
