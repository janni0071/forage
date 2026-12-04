package forage.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import forage.app.AppModel
import forage.core.PlatformId
import kotlinx.coroutines.launch

/**
 * Something to do with one video from a list: in its ⋮ menu, as a swipe, or (in a window) as a
 * button on its thumbnail. [active] for one that's on (saved, liked): its button stays, filled.
 */
class VideoAction(val icon: ImageVector, val label: String, val active: Boolean = false, val onClick: () -> Unit)

/** The ⋮ button with a video's actions, each with its icon and what it does. */
@Composable
fun VideoMenu(actions: List<VideoAction>, modifier: Modifier = Modifier) {
    if (actions.isEmpty()) return
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        IconButton(onClick = { open = true }, modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)) {
            Icon(Icons.Filled.MoreVert, contentDescription = "More", tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            for (action in actions) {
                DropdownMenuItem(
                    text = { Text(action.label) },
                    leadingIcon = {
                        Icon(action.icon, contentDescription = null, tint = if (action.active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                    },
                    onClick = { open = false; action.onClick() },
                )
            }
        }
    }
}

/**
 * A video in a phone's list that can be swiped: right for [right] (saving it, say), left for [left]
 * (taking it off the list); their labels a word or two, as the card covers most of the width. The action shows behind the card as it moves, happens once it's swiped
 * far enough, and the card springs back. Without either, just [content].
 */
@Composable
fun SwipeToAct(right: VideoAction?, left: VideoAction?, modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    if (right == null && left == null) return Row(modifier, content = content)
    val state = rememberSwipeToDismissBoxState()
    val scope = rememberCoroutineScope()
    // The box reports a swipe again on every recomposition until the card is back, and the action
    // itself recomposes it (saved, so "Unsave" next): without this one swipe saved and unsaved it
    // over and over while the card crept back. One action per swipe, from the actions as they are now.
    var acted by remember { mutableStateOf(false) }
    val currentRight by rememberUpdatedState(right)
    val currentLeft by rememberUpdatedState(left)
    LaunchedEffect(state.currentValue) { if (state.currentValue == SwipeToDismissBoxValue.Settled) acted = false }
    SwipeToDismissBox(
        state = state,
        modifier = modifier,
        enableDismissFromStartToEnd = right != null,
        enableDismissFromEndToStart = left != null,
        onDismiss = { direction ->
            if (!acted) {
                acted = true
                (if (direction == SwipeToDismissBoxValue.StartToEnd) currentRight else currentLeft)?.onClick?.invoke()
                scope.launch { state.reset() }
            }
        },
        backgroundContent = {
            val toRight = state.dismissDirection == SwipeToDismissBoxValue.StartToEnd
            val action = if (toRight) right else if (state.dismissDirection == SwipeToDismissBoxValue.EndToStart) left else null
            if (action != null) {
                val c = MaterialTheme.colorScheme
                // Saving and the like in the accent; taking off the list in the error colour.
                val (back, front) = if (toRight) Accent.pastelPink to Accent.onAccent else c.errorContainer to c.onErrorContainer
                Row(
                    Modifier.fillMaxSize().clip(RoundedCornerShape(16.dp)).background(back).padding(horizontal = 24.dp),
                    horizontalArrangement = if (toRight) Arrangement.Start else Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // The icon at the edge it's pulled from, the word beside it (short: the card covers the rest).
                    val icon = @Composable { Icon(action.icon, contentDescription = null, tint = front, modifier = Modifier.size(26.dp)) }
                    val word = @Composable { Text(action.label, color = front, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1) }
                    if (toRight) { icon(); Spacer(Modifier.width(10.dp)); word() } else { word(); Spacer(Modifier.width(10.dp)); icon() }
                }
            }
        },
        content = content,
    )
}

/**
 * A video in a phone's list, as the YouTube app shows them: its thumbnail across the whole width,
 * the title and a line about it below, and its other actions in the ⋮ menu beside the title. Tapping
 * opens it (and, with Forage's own player, plays it), holding the thumbnail plays its preview, and
 * it can be swiped ([SwipeToAct]). Gone from the list at once while its removal waits for Undo.
 */
@Composable
fun VideoCard(
    model: AppModel,
    id: PlatformId,
    title: String?,
    meta: String?,
    durationSeconds: Long?,
    open: () -> Unit,
    menu: List<VideoAction>,
    right: VideoAction? = null,
    left: VideoAction? = null,
    /** Above the title, e.g. "UP NEXT". */
    label: String? = null,
    modifier: Modifier = Modifier,
) {
    if (right != null || left != null) LaunchedEffect(Unit) { model.swipeTip() }
    AnimatedVisibility(!model.removing(id), exit = shrinkVertically() + fadeOut()) {
        SwipeToAct(right, left, modifier.padding(vertical = 6.dp)) {
            var holding by remember(id) { mutableStateOf(false) }
            val c = MaterialTheme.colorScheme
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.background).clickable(onClick = open)) {
                Box(
                    Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(16.dp)).background(c.surfaceVariant)
                        .tapOrHold(model.platform.isMobile, open) { holding = it },
                ) {
                    if (model.showThumbnails) ThumbnailImage(model, id, large = true, preview = holding)
                    formatDuration(durationSeconds)?.let { Badge(it, Modifier.align(Alignment.BottomEnd).padding(8.dp)) }
                }
                Row(Modifier.fillMaxWidth().padding(start = 4.dp, top = 10.dp), verticalAlignment = Alignment.Top) {
                    Column(Modifier.weight(1f).padding(top = 2.dp)) {
                        label?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = c.primary, fontWeight = FontWeight.Bold) }
                        Text(
                            title ?: "Untitled video",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        meta?.takeIf { it.isNotBlank() }?.let {
                            Text(it, style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
                        }
                    }
                    VideoMenu(menu)
                }
            }
        }
    }
}

/**
 * A round button on a video's thumbnail (in a window): dark and see-through, shown while [visible]
 * (the mouse is over the video); one that's on stays, filled with the accent. Named on hover.
 */
@Composable
fun ThumbAction(action: VideoAction, visible: Boolean) {
    AnimatedVisibility(visible || action.active, enter = fadeIn(), exit = fadeOut()) {
        Tooltip(
            tooltip = {
                Surface(color = MaterialTheme.colorScheme.inverseSurface, contentColor = MaterialTheme.colorScheme.inverseOnSurface, shape = RoundedCornerShape(8.dp)) {
                    Text(action.label, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp))
                }
            },
            delayMillis = 300,
        ) {
            Box(
                Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(if (action.active) Accent.pastelPink else Color.Black.copy(alpha = 0.62f))
                    .clickable(onClick = action.onClick)
                    .pointerHoverIcon(PointerIcon.Hand),
                contentAlignment = Alignment.Center,
            ) {
                Icon(action.icon, contentDescription = action.label, tint = if (action.active) Accent.onAccent else Color.White, modifier = Modifier.size(19.dp))
            }
        }
    }
}

/** [ThumbAction]s in a row, for the top right corner of a thumbnail. */
@Composable
fun ThumbActions(actions: List<VideoAction>, visible: Boolean, modifier: Modifier = Modifier) {
    Row(modifier.padding(8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (action in actions) ThumbAction(action, visible)
    }
}
