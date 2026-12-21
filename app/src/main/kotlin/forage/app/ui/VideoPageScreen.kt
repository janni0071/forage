package forage.app.ui

import androidx.compose.material.icons.outlined.Add

import androidx.compose.ui.input.pointer.isSecondaryPressed

import androidx.compose.ui.input.pointer.pointerInput

import androidx.compose.foundation.combinedClickable

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Share
import androidx.compose.foundation.layout.RowScope
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.PlaylistAdd
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material.icons.filled.WatchLater
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.ThumbUp
import androidx.compose.material.icons.outlined.WatchLater
import androidx.compose.material.icons.automirrored.filled.PlaylistAddCheck
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import forage.app.AppModel
import forage.app.Creator
import forage.app.VideoPage
import forage.core.profile.VideoState
import forage.core.source.VideoStub

/**
 * A video's own page: what it is, what you've done with it, and Play as the way out. Related
 * videos open their own pages; Back (or Escape) goes back one page.
 */
@Composable
fun VideoPageScreen(model: AppModel, page: VideoPage) {
    val compact = LocalCompact.current
    val focus = remember { FocusRequester() }
    // Keys reach the page only while it has focus: Escape goes back.
    LaunchedEffect(page.id) { runCatching { focus.requestFocus() } }
    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .focusRequester(focus)
            .focusable()
            .onPreviewKeyEvent { event ->
                if (event.type == KeyEventType.KeyDown && event.key == Key.Escape) {
                    model.closeVideo()
                    true
                } else false
            },
    ) {
        // Related videos beside the video in a wide window, below it otherwise.
        val sideBySide = maxWidth >= 1000.dp
        val relatedWidth = if (maxWidth >= 1300.dp) 400.dp else 340.dp
        // The picture takes a little over half the height at most, so Play shows without scrolling.
        val mainWidth = if (compact) Dp.Infinity else minOf(880.dp, maxHeight * 0.55f * 16f / 9f)
        // An upright video (a Short) stands this tall: big, with the title and Play still in view.
        val uprightHeight = maxHeight * 0.6f
        val related = page.details?.related.orEmpty().filter { model.settings.showShorts || !it.isShort }
        val listState = rememberLazyListState()
        LaunchedEffect(page.id) { listState.scrollToItem(0) }
        if (sideBySide) {
            // The video's column as wide as the video, the related videos right beside it; what's
            // left over goes to the far side, not between the two.
            val gutter = 24.dp
            val mainColumn = minOf(mainWidth + gutter, maxWidth - 48.dp - relatedWidth)
            Row(Modifier.fillMaxSize().padding(screenPadding())) {
                Column(Modifier.width(mainColumn).fillMaxHeight()) {
                    // A playing video stays put while the rest scrolls.
                    if (page.playing) {
                        BackRow(model)
                        PlayerArea(model, page, Modifier.widthIn(max = mainWidth).padding(end = gutter), uprightHeight)
                    }
                    LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = listState, contentPadding = PaddingValues(end = gutter, bottom = 48.dp)) {
                        if (!page.playing) item { BackRow(model) }
                        item { Main(model, page, mainWidth, uprightHeight) }
                    }
                }
                val sideState = rememberLazyListState()
                LaunchedEffect(page.id) { sideState.scrollToItem(0) }
                Box(Modifier.weight(1f, fill = false).widthIn(min = relatedWidth, max = 520.dp).fillMaxHeight()) {
                    LazyColumn(Modifier.fillMaxSize().padding(end = scrollbarGap()), state = sideState, contentPadding = PaddingValues(top = 52.dp, bottom = 48.dp)) {
                        relatedItems(model, page, related)
                    }
                    Scrollbar(sideState, Modifier.align(Alignment.CenterEnd).fillMaxHeight())
                }
            }
        } else {
            Column(Modifier.fillMaxSize()) {
                // A playing video stays at the top while the rest scrolls beneath it, as on YouTube.
                if (page.playing) {
                    Column(Modifier.padding(start = if (compact) 16.dp else 32.dp, end = if (compact) 16.dp else 32.dp, top = if (compact) 4.dp else 24.dp)) {
                        BackRow(model)
                        PlayerArea(model, page, Modifier.widthIn(max = mainWidth), uprightHeight)
                    }
                }
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    LazyColumn(
                        Modifier.fillMaxSize().padding(end = scrollbarGap()),
                        state = listState,
                        contentPadding = PaddingValues(
                            start = if (compact) 16.dp else 32.dp, end = if (compact) 16.dp else 16.dp,
                            top = if (page.playing) 0.dp else if (compact) 4.dp else 24.dp, bottom = 48.dp,
                        ),
                    ) {
                        if (!page.playing) item { BackRow(model) }
                        item { Main(model, page, mainWidth, uprightHeight) }
                        relatedItems(model, page, related)
                    }
                    Scrollbar(listState, Modifier.align(Alignment.CenterEnd).fillMaxHeight())
                }
            }
        }
    }
}

@Composable
private fun BackRow(model: AppModel) = BackLink(if (model.videoStack.size > 1) "Back to the previous video" else "Back", model::closeVideo)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Main(model: AppModel, page: VideoPage, maxWidth: Dp, uprightHeight: Dp) {
    val c = MaterialTheme.colorScheme
    val compact = LocalCompact.current
    val metadata = page.details?.metadata
    // Wide enough for a big picture, narrow enough that Play stays in view.
    Column(Modifier.widthIn(max = maxWidth)) {
        // While it plays, the player sits above the page instead.
        if (!page.playing) BigVideoThumbnail(model, page, uprightHeight)

        Text(
            page.shownTitle ?: "Untitled video",
            style = if (compact) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.SemiBold,
            color = if (page.shownTitle != null) c.onSurface else c.onSurfaceVariant,
            modifier = Modifier.padding(top = 14.dp),
        )
        // The length is on the thumbnail already; here, how many have watched it and when it came out.
        val facts = listOfNotNull(
            formatViews(metadata?.extra?.get("viewCount")),
            formatAge(page.shownUploadedAt),
            "Short".takeIf { metadata?.isShort == true },
        )
        if (facts.isNotEmpty()) {
            Text(facts.joinToString("  ·  "), style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
        }

        ChannelRow(model, page)

        // Play first: it's the way out to the player.
        // A video that can't be watched says why on Play itself ("Members only"), greyed and
        // still, with a line under the buttons; not as an error.
        val cannot = if (page.gone) forage.app.unavailable(page.problem) else null
        val play: @Composable () -> Unit = if (cannot != null) {
            {
                Row(
                    Modifier
                        .then(if (compact) Modifier.fillMaxWidth() else Modifier.width(220.dp))
                        .height(48.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(c.surfaceContainerHighest),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Outlined.Lock, contentDescription = null, tint = c.onSurfaceVariant, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(cannot.label, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = c.onSurfaceVariant)
                }
            }
        } else {
            {
            Row(
                Modifier
                    .then(if (compact) Modifier.fillMaxWidth() else Modifier.width(220.dp))
                    .height(48.dp)
                    .accentGlow(RoundedCornerShape(14.dp))
                    .clip(RoundedCornerShape(14.dp))
                    .background(Accent.pastelPink)
                    .clickable(onClick = model::playPage)
                    .pointerHoverIcon(PointerIcon.Hand),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Filled.PlayArrow, contentDescription = null, tint = Accent.onAccent, modifier = Modifier.size(24.dp))
                Spacer(Modifier.width(8.dp))
                // Where it was left off, Play carries on from there.
                val resume = model.positions[page.id]?.takeIf { !it.finished && model.resumes(page.id) }
                val label = when {
                    page.playing -> "Playing"
                    resume != null -> "Resume from ${formatDuration(resume.seconds)}"
                    else -> "Play"
                }
                Text(label, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = Accent.onAccent)
            }
            }
        }
        val liked = page.state == VideoState.LIKED
        val rejected = page.state == VideoState.NOT_INTERESTED
        val inPlaylists = page.inLibrary.playlists
        val actions: @Composable RowScope.() -> Unit = {
            // Held (or right-clicked): like it for another taste, without switching to it.
            var likeFor by remember { mutableStateOf(false) }
            Box(if (LocalCompact.current) Modifier.weight(1f) else Modifier) {
                PageAction(
                    if (liked) Icons.Filled.ThumbUp else Icons.Outlined.ThumbUp, if (liked) "Liked" else "Like", liked,
                    fill = LocalCompact.current,
                    onLongClick = { likeFor = true },
                ) { model.choose(VideoState.LIKED) }
                androidx.compose.material3.DropdownMenu(expanded = likeFor, onDismissRequest = { likeFor = false }) {
                    Text(
                        "Like for",
                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                    )
                    for ((taste, _) in model.profileList) {
                        androidx.compose.material3.DropdownMenuItem(
                            leadingIcon = { TasteBadge(taste, size = 28) },
                            text = { Text(taste.shownName + if (taste.same(model.profile)) " (this one)" else "") },
                            onClick = {
                                likeFor = false
                                if (taste.same(model.profile)) { if (!liked) model.choose(VideoState.LIKED) } else model.likeInto(listOf(page.id), taste)
                            },
                        )
                    }
                    // A taste of its own, starting with this video.
                    androidx.compose.material3.DropdownMenuItem(
                        leadingIcon = { Icon(Icons.Outlined.Add, contentDescription = null) },
                        text = { Text("New taste…") },
                        onClick = {
                            likeFor = false
                            model.newTasteWith(listOf(page.id))
                        },
                    )
                }
            }
            PageAction(if (rejected) Icons.Filled.Block else Icons.Outlined.Block, "Not interested", rejected) { model.choose(VideoState.NOT_INTERESTED) }
            PageAction(
                if (page.inLibrary.savedForLater) Icons.Filled.WatchLater else Icons.Outlined.WatchLater,
                if (page.inLibrary.savedForLater) "Saved" else "Later", page.inLibrary.savedForLater, onClick = model::toggleLater,
            )
            PageAction(
                if (inPlaylists.isEmpty()) Icons.AutoMirrored.Outlined.PlaylistAdd else Icons.AutoMirrored.Filled.PlaylistAddCheck,
                when (inPlaylists.size) {
                    0 -> "Playlist"
                    1 -> "In 1 playlist"
                    else -> "In ${inPlaylists.size} playlists"
                },
                inPlaylists.isNotEmpty(),
            ) { model.openAddToPlaylist(listOf(page.id)) }
            // The phone's share sheet; on a computer, the link to the clipboard.
            PageAction(Icons.Outlined.Share, "Share", false, onClick = model::sharePage)
        }
        if (compact) {
            Box(Modifier.padding(top = 14.dp)) { play() }
            Row(Modifier.fillMaxWidth().padding(top = 14.dp), horizontalArrangement = Arrangement.SpaceBetween) { actions() }
        } else {
            // The actions move below Play when the column is too narrow for both.
            FlowRow(
                Modifier.padding(top = 18.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                itemVerticalAlignment = Alignment.Top,
            ) {
                // Level with the round buttons, not with their labels below: their circles are
                // 44 dp tall under 4 dp of padding, so their middle is 26 dp down, as Play's is here.
                Box(Modifier.padding(top = 2.dp, end = 8.dp)) { play() }
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) { actions() }
            }
        }

        LibraryNote(page)

        when {
            page.loading && page.details == null -> Row(Modifier.padding(top = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(12.dp))
                Text("Loading the description and related videos", style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant)
            }
            cannot != null -> Column(Modifier.padding(top = 16.dp)) {
                Text(cannot.explanation, style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant)
                if (cannot.elsewhere) {
                    TextButton(onClick = model::playElsewhere, contentPadding = PaddingValues(horizontal = 0.dp)) { Text("Open it on YouTube") }
                }
            }
            page.problem != null && page.details == null -> Column(Modifier.padding(top = 24.dp)) {
                Text("Couldn't load the details: ${page.problem}", style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant)
                OutlinedButton(onClick = model::retryVideo, shape = RoundedCornerShape(12.dp), modifier = Modifier.padding(top = 8.dp)) { Text("Try again") }
            }
        }

        metadata?.description?.trim()?.takeIf { it.isNotEmpty() }?.let { Description(it) }
        val tags = metadata?.tags.orEmpty().filter { it.isNotBlank() }.distinct().take(16)
        if (tags.isNotEmpty()) {
            FlowRow(Modifier.padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                tags.forEach { TagChip(model, page, it) }
            }
        }
    }
}

/** The thumbnail: previews on hover or while held, and plays when clicked or tapped. */
@Composable
private fun BigVideoThumbnail(model: AppModel, page: VideoPage, uprightHeight: Dp) {
    // An upright video (a Short) shows its upright picture, standing in the middle.
    if (model.upright(page)) {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            VideoPicture(model, page, Modifier.height(uprightHeight).aspectRatio(page.aspect ?: (9f / 16f), matchHeightConstraintsFirst = true), upright = true)
        }
    } else {
        VideoPicture(model, page, Modifier.fillMaxWidth().aspectRatio(16f / 9f), upright = false)
    }
}

@Composable
private fun VideoPicture(model: AppModel, page: VideoPage, modifier: Modifier, upright: Boolean) {
    val hover = remember { MutableInteractionSource() }
    val hovered by hover.collectIsHoveredAsState()
    var holding by remember(page.id) { mutableStateOf(false) }
    val zoom by animateFloatAsState(if (hovered) 1.02f else 1f)
    Box(
        modifier
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .hoverable(hover)
            .pointerHoverIcon(PointerIcon.Hand)
            .tapOrHold(model.platform.isMobile, { if (!page.gone) model.playPage() }) { holding = it },
    ) {
        if (model.showThumbnails) {
            if (upright) PortraitThumbnail(model, page.id) else ThumbnailImage(model, page.id, large = true, zoom = zoom, preview = hovered || holding)
        }
        if (!holding) {
            Box(
                Modifier.align(Alignment.Center).size(64.dp).clip(CircleShape).background(Color.Black.copy(alpha = if (hovered) 0.7f else 0.45f)),
                contentAlignment = Alignment.Center,
            ) {
                if (page.gone) Icon(Icons.Outlined.Lock, contentDescription = "Can't be played", tint = Color.White, modifier = Modifier.size(30.dp))
                else Icon(Icons.Filled.PlayArrow, contentDescription = "Play", tint = Color.White, modifier = Modifier.size(38.dp))
            }
        }
        formatDuration(page.shownDuration)?.let {
            Text(
                it,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = Color.White,
                modifier = Modifier.align(Alignment.BottomEnd).padding(10.dp)
                    .clip(RoundedCornerShape(6.dp)).background(Color.Black.copy(alpha = 0.75f)).padding(horizontal = 7.dp, vertical = 2.dp),
            )
        }
    }
}

/** The channel, or on platforms without channels each performer, with Follow. */
@Composable
private fun ChannelRow(model: AppModel, page: VideoPage) {
    val creators = page.creators.take(MAX_CREATORS)
    if (creators.isEmpty()) return
    Column(Modifier.padding(top = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        creators.forEach { CreatorRow(model, it, following = it.id in page.following) }
    }
}

private const val MAX_CREATORS = 6

@Composable
private fun CreatorRow(model: AppModel, creator: Creator, following: Boolean) {
    val name = creator.name
    val opens = model.hasCreatorPage(creator.id)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        // Their picture and name open their page, with all their videos.
        Row(
            Modifier
                .weight(1f)
                .clip(RoundedCornerShape(20.dp))
                .then(if (opens) Modifier.clickable { model.openCreator(creator) }.pointerHoverIcon(PointerIcon.Hand) else Modifier)
                .padding(end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Their picture where it's known: for those you follow, from their channel page.
            Avatar(model, name, model.pictureOf(creator.id), 40.dp)
            Spacer(Modifier.width(12.dp))
            // The name takes the room, so Follow buttons line up at the right, one under the other.
            Column(Modifier.weight(1f)) {
                Text(name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (opens) Text("All their videos", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (creator.id != null) {
            Spacer(Modifier.width(8.dp))
            FollowControls(model, creator, following, bell = model.following.any { it.channel == creator.id && it.bell })
        }
    }
}

/** A round button with its label below, as in a phone's share sheet; filled while it's on. */
@Composable
private fun RowScope.PageAction(icon: ImageVector, label: String, active: Boolean, onClick: () -> Unit) =
    PageActionContent(icon, label, active, if (LocalCompact.current) Modifier.weight(1f) else Modifier.width(104.dp), null, onClick)

/** [PageAction] inside a box of its own (with a menu beside it): [fill] takes the box's width, as on a phone. */
@Composable
private fun PageAction(icon: ImageVector, label: String, active: Boolean, fill: Boolean, onLongClick: (() -> Unit)?, onClick: () -> Unit) =
    PageActionContent(icon, label, active, if (fill) Modifier.fillMaxWidth() else Modifier.width(104.dp), onLongClick, onClick)

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun PageActionContent(icon: ImageVector, label: String, active: Boolean, size: Modifier, onLongClick: (() -> Unit)?, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Column(
        Modifier
            // A phone shares its width out among them, so a long label takes two lines there; a
            // window has room for one.
            .then(size)
            .clip(RoundedCornerShape(12.dp))
            .then(
                if (onLongClick == null) Modifier.clickable(onClick = onClick)
                else Modifier.combinedClickable(onClick = onClick, onLongClick = onLongClick)
                    // A right click, with a mouse, does what holding does.
                    .pointerInput(onLongClick) {
                        awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent()
                                if (event.type == androidx.compose.ui.input.pointer.PointerEventType.Press && event.buttons.isSecondaryPressed) onLongClick()
                            }
                        }
                    },
            )
            .pointerHoverIcon(PointerIcon.Hand)
            .padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier.size(44.dp).then(if (active) Modifier.accentGlow(CircleShape, 10.dp) else Modifier)
                .clip(CircleShape).background(if (active) Accent.pastelPink else c.surfaceContainerHigh),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = if (active) Accent.onAccent else c.onSurface, modifier = Modifier.size(21.dp))
        }
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = c.onSurfaceVariant,
            textAlign = TextAlign.Center,
            maxLines = 2,
            modifier = Modifier.padding(top = 5.dp),
        )
    }
}

/** Where the video already is: the history and playlists. */
@Composable
private fun LibraryNote(page: VideoPage) {
    val lib = page.inLibrary
    val parts = listOfNotNull(
        when {
            lib.watchCount == 0 -> null
            lib.watchCount == 1 -> "Watched" + (formatDate(lib.lastWatched)?.let { " on $it" } ?: "")
            else -> "Watched ${lib.watchCount}×" + (formatDate(lib.lastWatched)?.let { ", last on $it" } ?: "")
        },
        lib.playlists.takeIf { it.isNotEmpty() }?.let { "In " + it.joinToString(", ") { name -> "\"$name\"" } },
    )
    if (parts.isEmpty()) return
    Text(
        parts.joinToString("  ·  "),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 10.dp),
    )
}

/** The description, a few lines at first. */
@Composable
private fun Description(text: String) {
    val c = MaterialTheme.colorScheme
    var expanded by remember(text) { mutableStateOf(false) }
    var overflows by remember(text) { mutableStateOf(false) }
    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = 18.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(c.surfaceContainerLow)
            .clickable(enabled = overflows || expanded) { expanded = !expanded }
            .padding(14.dp),
    ) {
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = if (expanded) Int.MAX_VALUE else 4,
            overflow = TextOverflow.Ellipsis,
            onTextLayout = { if (!expanded) overflows = it.hasVisualOverflow },
        )
        if (overflows || expanded) {
            Text(
                if (expanded) "Show less" else "Show more",
                style = MaterialTheme.typography.labelLarge,
                color = c.primary,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
    }
}

private fun LazyListScope.relatedItems(model: AppModel, page: VideoPage, related: List<VideoStub>) {
    if (related.isEmpty()) return
    item {
        Text(
            "Related",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(top = 24.dp, bottom = 10.dp),
        )
    }
    items(related, key = { "${page.id}/${it.id}" }) { stub -> RelatedRow(model, stub) }
}

@Composable
private fun RelatedRow(model: AppModel, stub: VideoStub) {
    val c = MaterialTheme.colorScheme
    val hover = remember { MutableInteractionSource() }
    val hovered by hover.collectIsHoveredAsState()
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(if (hovered) c.surfaceContainerLow else Color.Transparent)
            .hoverable(hover)
            .clickable { model.showVideo(stub) }
            .pointerHoverIcon(PointerIcon.Hand)
            .padding(6.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box {
            Thumbnail(model, stub.id, 152.dp)
            formatDuration(stub.durationSeconds)?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                    modifier = Modifier.align(Alignment.BottomEnd).padding(5.dp)
                        .clip(RoundedCornerShape(4.dp)).background(Color.Black.copy(alpha = 0.75f)).padding(horizontal = 5.dp, vertical = 1.dp),
                )
            }
        }
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(stub.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val meta = listOfNotNull(stub.channelName, formatAge(stub.uploadedAt)).joinToString("  ·  ")
            if (meta.isNotEmpty()) Text(meta, style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 3.dp))
        }
    }
}

/** A tag on a video page: tap it to search for it, or (on the private platform) to follow it as a performer. */
@Composable
private fun TagChip(model: AppModel, page: VideoPage, tag: String) {
    val c = MaterialTheme.colorScheme
    var open by remember { mutableStateOf(false) }
    Box {
        Text(
            tag,
            style = MaterialTheme.typography.labelLarge,
            color = c.onSurface,
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .background(c.surfaceContainerHigh)
                .clickable { open = true }
                .pointerHoverIcon(PointerIcon.Hand)
                .padding(horizontal = 10.dp, vertical = 5.dp),
        )
        androidx.compose.material3.DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            androidx.compose.material3.DropdownMenuItem(
                text = { Text("Search for \"$tag\"") },
                leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                onClick = { open = false; model.searchFor(tag) },
            )
            val site = model.vaultSite
            if (site != null && page.id.platform == site.platform && model.followsPerformers) {
                val name = tag.trim().split(Regex("\\s+")).joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }
                val id = site.performerId(name)
                if (model.following.none { it.channel == id }) {
                    androidx.compose.material3.DropdownMenuItem(
                        text = { Text("Follow \"$name\" as a performer") },
                        leadingIcon = { Icon(Icons.Outlined.PersonAdd, contentDescription = null) },
                        onClick = { open = false; model.followPerformer(name) },
                    )
                }
            }
        }
    }
}
