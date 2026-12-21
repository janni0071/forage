@file:OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)

package forage.app.ui

import androidx.compose.foundation.layout.widthIn

import androidx.compose.material.icons.automirrored.outlined.Label

import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight

import androidx.compose.material.icons.outlined.Add

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.animation.fadeOut
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.indication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.WatchLater
import androidx.compose.material.icons.filled.WatchLater
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.ThumbUp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.material3.TextButton
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import forage.core.recommend.TopicPreference
import forage.app.AppModel
import forage.app.Feedback
import forage.app.PickView

@Composable
fun DiscoverScreen(model: AppModel) {
    val compact = LocalCompact.current
    val scrolls = headerScrolls()
    val header: @Composable () -> Unit = {
        Column {
            Header(model)
            TasteChips(model)
            if (model.picksQuick) QuickPicksNote(model)
            else if (model.topics.isNotEmpty()) TopicStrip(model)
        }
    }
    // The vault site's Shorties, with Shorts shown: fetched when Discover opens, once in a while.
    LaunchedEffect(model.offersSiteShorts) { model.loadSiteShorts() }
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().padding(screenPadding())) {
            // On a phone the header scrolls away with the cards; in a window it stays above them.
            if (!scrolls || model.picks.isEmpty()) header()
            if (model.picks.isEmpty()) {
                Text(
                    "No recommendations yet. Press \"Find recommendations\": they come from your history, the channels you " +
                        "follow and the videos you like. Nothing is ever recommended unless you ask.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 24.dp),
                )
                ModelReadiness(model)
                SiteShorts(model, emptySet(), Modifier.padding(top = 28.dp))
            } else {
                Box(Modifier.weight(1f).padding(top = if (compact) 0.dp else 16.dp)) {
                    val gridState = rememberLazyGridState()
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(minSize = 290.dp),
                        state = gridState,
                        horizontalArrangement = Arrangement.spacedBy(20.dp),
                        verticalArrangement = Arrangement.spacedBy(28.dp),
                        contentPadding = PaddingValues(end = scrollbarGap(), top = 8.dp, bottom = 96.dp),
                    ) {
                        if (scrolls) item(span = { GridItemSpan(maxLineSpan) }) { header() }
                        // Shorts upright in a row of their own, after the first few videos.
                        val shorts = if (model.offersShorts) model.picks.filter { it.isShort } else emptyList()
                        val wide = model.picks - shorts.toSet()
                        items(wide.take(SHORTS_AFTER), key = { it.pick.position }) { PickCard(model, it) }
                        // The batch's own Shorts, then new ones from the channels you follow.
                        val shortItems = shorts.map { view ->
                            ShortItem(view.pick.video, view.pick.title, view.pick.channelName, view.pick.durationSeconds, { model.showPick(view.pick) }) {
                                Action(Icons.Outlined.ThumbUp, null, Feedback.LIKE in view.feedback) { model.feedback(view, Feedback.LIKE) }
                                Action(Icons.Outlined.Block, null, Feedback.NOT_INTERESTED in view.feedback) { model.feedback(view, Feedback.NOT_INTERESTED) }
                                val saved = Feedback.SAVED in view.feedback
                                Action(if (saved) Icons.Filled.WatchLater else Icons.Outlined.WatchLater, null, saved) { model.feedback(view, Feedback.SAVED) }
                            }
                        } + model.followedShorts.filter { s -> shorts.none { it.pick.video == s.id } }.map { stub ->
                            ShortItem(stub.id, stub.title, stub.channelName, stub.durationSeconds, { model.showVideo(stub) })
                        }
                        if (shortItems.isNotEmpty() && model.offersShorts) item(span = { GridItemSpan(maxLineSpan) }, key = "shorts") {
                            ShortsShelf(model, shortItems)
                        }
                        // The vault site's own feed of upright videos, after the batch's Shorts.
                        if (model.siteShortsShown.isNotEmpty() || (model.siteShortsProblem != null && model.settings.showShorts && model.offersSiteShorts)) item(span = { GridItemSpan(maxLineSpan) }, key = "shorties") {
                            SiteShorts(model, shortItems.map { it.id }.toSet())
                        }
                        items(wide.drop(SHORTS_AFTER), key = { it.pick.position }) { PickCard(model, it) }
                    }
                    Scrollbar(gridState, Modifier.align(Alignment.CenterEnd).fillMaxHeight())
                }
            }
        }
        // A phone's main action floats at the bottom right, where a thumb reaches it, so the
        // header's chips fit on one line. Hidden while a batch is being found.
        if (compact && model.job == null) {
            ExtendedFloatingActionButton(
                onClick = model::discover,
                icon = { Icon(Icons.Filled.AutoAwesome, contentDescription = null) },
                text = { Text(if (model.picks.isEmpty()) "Find recommendations" else "New batch") },
                containerColor = Accent.pastelPink,
                contentColor = Accent.onAccent,
                // Above the search bar.
                modifier = Modifier.align(Alignment.BottomEnd).padding(end = 16.dp, bottom = 80.dp).accentGlow(RoundedCornerShape(16.dp)),
            )
        }
    }
}

/**
 * The vault site's Shorties in an upright row ([AppModel.siteShortsShown]), leaving out those
 * [shown] already; where they couldn't be fetched, why.
 */
@Composable
private fun SiteShorts(model: AppModel, shown: Set<forage.core.PlatformId>, modifier: Modifier = Modifier) {
    val items = model.siteShortsShown.filter { it.id !in shown }.map { stub ->
        ShortItem(stub.id, stub.title, stub.channelName, stub.durationSeconds, { model.showVideo(stub) })
    }
    if (items.isNotEmpty()) {
        ShortsShelf(model, items, modifier, title = "Shorties")
    } else if (model.siteShortsProblem != null && model.settings.showShorts && model.offersSiteShorts) {
        Text(
            "Couldn't load the Shorties: ${model.siteShortsProblem}",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = modifier,
        )
    }
}

@Composable
private fun Header(model: AppModel) {
    var search by remember { mutableStateOf(model.settings.searchYouTube) }
    var shorts by remember { mutableStateOf(model.settings.showShorts) }
    ScreenHeader(
        "Discover",
        model.discoverNote ?: if (model.picks.isEmpty()) "Recommendations from what you like, only when you ask"
        else "${model.picks.size} picks in the last batch",
    ) {
        ToggleChip(if (model.isPrivate) "Search online" else "Search YouTube", search) { search = it; model.settings.searchYouTube = it }
        // Only where Shorts can turn up: the vault without YouTube has none.
        if (model.offersShorts) ToggleChip("Shorts", shorts) { shorts = it; model.changeShowShorts(it) }
        // In the vault with YouTube too: which platform's videos to suggest.
        if (model.isPrivate && model.searchPlatforms.size > 1) {
            Spacer(Modifier.width(6.dp))
            ToggleChip("Both", model.discoverPlatform == null) { model.changeDiscoverPlatform(null) }
            for ((id, name) in model.searchPlatforms) {
                ToggleChip(name, model.discoverPlatform == id) { model.changeDiscoverPlatform(if (it) id else null) }
            }
        }
        if (!LocalCompact.current) {
            Spacer(Modifier.width(6.dp))
            AccentButton(if (model.picks.isEmpty()) "Find recommendations" else "New batch", Icons.Filled.AutoAwesome, enabled = model.job == null, onClick = model::discover)
        }
    }
}

/**
 * Says what quick picks are: found without the recommendation model, from the history, those
 * followed and what's related to the likes; Discover's own, from what each video is about, follow.
 */
@Composable
private fun QuickPicksNote(model: AppModel) {
    val c = MaterialTheme.colorScheme
    Column(Modifier.padding(top = 12.dp).fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(c.surfaceContainer).padding(14.dp)) {
        Text("Quick picks", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        val likes = model.profileSize
        Text(
            "From the channels you follow and watch, and videos related to what you liked. " +
                (if (likes < 3) "Like a few videos you enjoy, and the next batch picks by what they're about, matching your taste far better."
                else "As soon as the recommendation model is ready, Forage picks by what each video is about, matching your taste far better."),
            style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp),
        )
        ModelReadiness(model)
    }
}

/**
 * How the recommendation model is coming along, while it isn't ready: downloading (how much of
 * it is there), waiting for Wi-Fi (with a way to go ahead anyway), or why it couldn't.
 */
@Composable
private fun ModelReadiness(model: AppModel) {
    val c = MaterialTheme.colorScheme
    model.modelProblem?.let {
        Text(it, style = MaterialTheme.typography.bodySmall, color = c.error, modifier = Modifier.padding(top = 8.dp))
    }
    model.modelStatus?.let { status ->
        Row(Modifier.padding(top = 8.dp)) {
            CircularProgressIndicator(Modifier.padding(top = 2.dp).size(14.dp), strokeWidth = 2.dp)
            Text(status, style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant, modifier = Modifier.padding(start = 8.dp))
        }
    }
    if (model.modelWaitsForWifi) {
        Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "The recommendation model (118 MB, once) downloads as soon as you're on Wi-Fi.",
                style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant, modifier = Modifier.weight(1f),
            )
            TextButton(onClick = model::downloadModelOverMobileData) { Text("Download now") }
        }
    }
}

/**
 * Which taste Discover is for: Everything and each taste as chips (one tap switches, and Discover
 * shows that taste's picks), and a new one.
 */
@Composable
private fun TasteChips(model: AppModel) {
    val c = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().padding(top = 10.dp, end = scrollbarGap()).horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("For", style = MaterialTheme.typography.labelLarge, color = c.onSurfaceVariant)
        for ((taste, _) in model.profileList) {
            val current = taste.same(model.profile)
            androidx.compose.material3.FilterChip(
                selected = current,
                onClick = { if (!current) model.switchProfile(taste) },
                label = { Text(taste.label, maxLines = 1) },
                shape = RoundedCornerShape(10.dp),
            )
        }
        androidx.compose.material3.AssistChip(
            onClick = { model.profileDialog = forage.app.ProfileDialog.NEW },
            label = { Text("New taste", maxLines = 1) },
            leadingIcon = { Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp)) },
            shape = RoundedCornerShape(10.dp),
        )
    }
}

/**
 * The taste's topics as a row of chips after "Your taste", where they're seen, pinned, muted or
 * made tastes of their own.
 */
@Composable
private fun TopicStrip(model: AppModel) {
    Row(
        Modifier.fillMaxWidth().padding(top = 6.dp, end = scrollbarGap()).horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(onClick = { model.openLibrary(forage.app.LibraryView.TASTE) }, contentPadding = PaddingValues(horizontal = 8.dp)) {
            Text("Your taste", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null, modifier = Modifier.size(18.dp))
        }
        for (topic in model.topics.filter { !it.isVaried }) {
            val c = MaterialTheme.colorScheme
            val (container, content, prefix) = when (topic.preference) {
                TopicPreference.PINNED -> Triple(c.primaryContainer, c.onPrimaryContainer, "Pinned: ")
                TopicPreference.MUTED -> Triple(c.surfaceContainer, c.onSurfaceVariant.copy(alpha = 0.6f), "Muted: ")
                null -> Triple(c.surfaceContainerHigh, c.onSurface, "")
            }
            Text(
                "$prefix${topic.label}  ${topic.videos.size}",
                style = MaterialTheme.typography.labelLarge,
                color = content,
                maxLines = 1,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(container)
                    .clickable { model.openLibrary(forage.app.LibraryView.TASTE) }
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }
    }
}

/**
 * A pick: on a phone it can be swiped too, right to save it for later, left for not interested
 * (the same as its buttons).
 */
@Composable
private fun PickCard(model: AppModel, view: PickView) {
    if (!LocalCompact.current) return PickCardContent(model, view)
    LaunchedEffect(Unit) { model.swipeTip() }
    val saved = Feedback.SAVED in view.feedback
    val rejected = Feedback.NOT_INTERESTED in view.feedback
    SwipeToAct(
        right = VideoAction(if (saved) Icons.Filled.WatchLater else Icons.Outlined.WatchLater, if (saved) "Unsave" else "Save", saved) { model.feedback(view, Feedback.SAVED) },
        left = VideoAction(Icons.Outlined.Block, if (rejected) "Interested after all" else "Not interested", rejected) { model.feedback(view, Feedback.NOT_INTERESTED) },
    ) { PickCardContent(model, view) }
}

@Composable
private fun PickCardContent(model: AppModel, view: PickView) {
    val pick = view.pick
    val rejected = Feedback.NOT_INTERESTED in view.feedback
    val hover = remember { MutableInteractionSource() }
    val hovered by hover.collectIsHoveredAsState()
    val zoom by animateFloatAsState(if (hovered && !rejected) 1.05f else 1f)
    // On a phone, touching and holding the thumbnail plays its preview.
    var holding by remember { mutableStateOf(false) }
    // In a window, the buttons sit on the thumbnail, shown while the mouse is over the card.
    val compact = LocalCompact.current
    val cardHover = remember { MutableInteractionSource() }
    val cardHovered by cardHover.collectIsHoveredAsState()
    val liked = Feedback.LIKE in view.feedback
    val saved = Feedback.SAVED in view.feedback

    // Anywhere on the card opens the video; its buttons do their own thing.
    Column(
        // Opaque, so what a swipe shows behind it stays behind it.
        Modifier.background(MaterialTheme.colorScheme.background).alpha(if (rejected) 0.45f else 1f).clip(RoundedCornerShape(14.dp))
            .hoverable(cardHover)
            .clickable { model.showPick(pick) }.pointerHoverIcon(PointerIcon.Hand),
    ) {
        // The thumbnail: click to watch; zooms gently under the mouse.
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .hoverable(hover)
                .pointerHoverIcon(PointerIcon.Hand)
                .tapOrHold(model.platform.isMobile, { model.showPick(pick) }) { holding = it },
        ) {
            if (model.showThumbnails) ThumbnailImage(model, pick.video, large = true, zoom = zoom, preview = (hovered || holding) && !rejected)
            formatDuration(pick.durationSeconds)?.let {
                Badge(it, Modifier.align(Alignment.BottomEnd).padding(8.dp))
            }
            Row(Modifier.align(Alignment.TopStart).padding(8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (pick.exploration) Badge("Exploration", background = MaterialTheme.colorScheme.tertiary, content = MaterialTheme.colorScheme.onTertiary)
                // On a phone the buttons below say so; in a window those on the thumbnail do.
                if (compact && saved) Badge("Saved", background = Accent.pastelPink, content = Accent.onAccent)
                if (compact && liked) Badge("Liked", background = Accent.pastelPink, content = Accent.onAccent)
            }
            if (!compact) {
                // Like YouTube's: on the thumbnail while the mouse is over the card; one that's on stays, filled.
                ThumbActions(pickActions(model, view), cardHovered, Modifier.align(Alignment.TopEnd))
            }
        }

        Text(
            pick.title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            // Two lines reserved even for short titles, so the cards in a row line up.
            minLines = 2,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 10.dp).clickable { model.showPick(pick) },
        )
        Text(
            listOfNotNull(pick.channelName, formatAge(pick.uploadedAt)).joinToString("  ·  "),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 2.dp),
        )
        // The reason, kept short on the card; the whole of it, and where the pick came from, on hover.
        Tooltip(
            tooltip = {
                Surface(
                    color = MaterialTheme.colorScheme.inverseSurface,
                    contentColor = MaterialTheme.colorScheme.inverseOnSurface,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.width(420.dp),
                ) {
                    Text("Why: ${pick.reason}\nFound via ${pick.foundVia}", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(10.dp))
                }
            },
            delayMillis = 400,
        ) {
            Text(
                shortReason(pick.reason),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
                minLines = 2,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        // The topic of your taste it comes from: a tap shows it there (pin it, mute it, make it a taste).
        TopicLink(model, pickTopic(pick.reason))
        if (compact) {
            // On a phone: across the card's width, each a broad target for a thumb, taller to tap than it looks.
            Row(Modifier.fillMaxWidth().padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TapAction(Icons.Outlined.ThumbUp, "Like", Feedback.LIKE in view.feedback, Modifier.weight(1f)) { model.feedback(view, Feedback.LIKE) }
                TapAction(Icons.Outlined.Block, "Not interested", rejected, Modifier.weight(1.5f)) { model.feedback(view, Feedback.NOT_INTERESTED) }
                TapAction(if (saved) Icons.Filled.WatchLater else Icons.Outlined.WatchLater, null, saved, Modifier.weight(0.8f)) { model.feedback(view, Feedback.SAVED) }
            }
        }
    }
}

/** The reason with its most telling part first: "similar to …" reads better on a small card than the topic. */
/** The topic a pick's reason names ("near your Programming Humor topic"), if it names one. */
internal fun pickTopic(reason: String): String? = Regex("near your (.+?) topic").find(reason)?.groupValues?.get(1)

/** A pick's topic as a small link to Your taste; the same height without one, so cards line up. */
@Composable
private fun TopicLink(model: AppModel, topic: String?) {
    val c = MaterialTheme.colorScheme
    Box(Modifier.height(28.dp), contentAlignment = Alignment.CenterStart) {
        if (topic == null) return@Box
        Row(
            Modifier.clip(RoundedCornerShape(8.dp)).clickable { model.openTopic(topic) }.pointerHoverIcon(PointerIcon.Hand)
                .padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.AutoMirrored.Outlined.Label, contentDescription = null, tint = c.onSurfaceVariant, modifier = Modifier.size(15.dp))
            Text(
                topic, style = MaterialTheme.typography.labelMedium, color = c.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 5.dp).widthIn(max = 240.dp),
            )
            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null, tint = c.onSurfaceVariant, modifier = Modifier.size(16.dp))
        }
    }
}

private fun shortReason(reason: String): String {
    // The topic has a line of its own (see [TopicLink]).
    val parts = reason.removePrefix("exploration: ").split("; ").map { it.replace(Regex(" ?near your .+? topic"), "") }.filter { it.isNotBlank() }
    val similar = parts.firstOrNull { it.startsWith("similar to") }
    val rest = parts.filter { it != similar && it != "recent upload" }
    return listOfNotNull(similar, rest.firstOrNull(), "recent upload".takeIf { "recent upload" in parts })
        .joinToString(" · ")
        .replaceFirstChar { it.uppercase() }
}

@Composable
internal fun Badge(
    text: String,
    modifier: Modifier = Modifier,
    background: Color = Color.Black.copy(alpha = 0.75f),
    content: Color = Color.White,
) {
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.SemiBold,
        color = content,
        modifier = modifier.clip(RoundedCornerShape(5.dp)).background(background).padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

/** A compact pill button that stays filled while its feedback is active. */
@Composable
private fun Action(icon: ImageVector, label: String?, active: Boolean, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val content = if (active) c.onPrimaryContainer else c.onSurfaceVariant
    Row(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(if (active) c.primaryContainer else c.surfaceContainerHigh)
            .clickable(onClick = onClick)
            .pointerHoverIcon(PointerIcon.Hand)
            .padding(start = 9.dp, end = if (label == null) 9.dp else 11.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = content, modifier = Modifier.size(15.dp))
        if (label != null) {
            Spacer(Modifier.width(5.dp))
            Text(label, style = MaterialTheme.typography.labelMedium, color = content, maxLines = 1, softWrap = false)
        }
    }
}

/** A pick's Like, Not interested and Save, for its thumbnail's buttons in a window. */
private fun pickActions(model: AppModel, view: PickView): List<VideoAction> {
    val liked = Feedback.LIKE in view.feedback
    val rejected = Feedback.NOT_INTERESTED in view.feedback
    val saved = Feedback.SAVED in view.feedback
    return listOf(
        VideoAction(Icons.Outlined.ThumbUp, if (liked) "Liked; click to undo" else "Like", liked) { model.feedback(view, Feedback.LIKE) },
        VideoAction(Icons.Outlined.Block, if (rejected) "Not interested; click to undo" else "Not interested", rejected) { model.feedback(view, Feedback.NOT_INTERESTED) },
        VideoAction(if (saved) Icons.Filled.WatchLater else Icons.Outlined.WatchLater, if (saved) "Saved for later; click to remove" else "Save for later", saved) {
            model.feedback(view, Feedback.SAVED)
        },
    )
}

/**
 * [Action] for a thumb: a 36 dp pill filling its share of the row, tappable over 44 dp of height
 * (the space around it counts too), so it's easy to hit without making the card much taller.
 */
@Composable
private fun TapAction(icon: ImageVector, label: String?, active: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val content = if (active) c.onPrimaryContainer else c.onSurfaceVariant
    val touches = remember { MutableInteractionSource() }
    Box(
        modifier.height(44.dp).clickable(touches, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .height(36.dp)
                .clip(RoundedCornerShape(50))
                .background(if (active) c.primaryContainer else c.surfaceContainerHigh)
                // The ripple shows on the pill, wherever the tap landed.
                .indication(touches, androidx.compose.material3.ripple())
                .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Icon(icon, contentDescription = label ?: "Save for later", tint = content, modifier = Modifier.size(18.dp))
            if (label != null) {
                Spacer(Modifier.width(6.dp))
                Text(label, style = MaterialTheme.typography.labelLarge, color = content, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun Hint(text: String) = Surface(
    color = MaterialTheme.colorScheme.inverseSurface,
    contentColor = MaterialTheme.colorScheme.inverseOnSurface,
    shape = RoundedCornerShape(8.dp),
) {
    Text(text, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp))
}

/** How many ordinary picks come before the row of Shorts. */
private const val SHORTS_AFTER = 6
