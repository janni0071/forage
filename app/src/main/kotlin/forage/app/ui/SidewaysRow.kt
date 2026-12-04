package forage.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/**
 * A row of cards that scrolls sideways. A phone swipes it; with a mouse, which has no sideways
 * wheel, arrows show at its ends while the pointer is over it (Shift and the wheel, or a
 * touchpad's sideways swipe, scroll it too). A row looked at from its start stays at its start
 * when something new arrives in front (a like synced from another device), rather than keeping
 * the card that used to be first in view and the new one out of sight to its left.
 */
@Composable
fun <T> SidewaysRow(
    items: List<T>,
    key: (T) -> Any,
    modifier: Modifier = Modifier,
    spacing: Dp = 12.dp,
    /** Where the arrows stand, from the top: the middle of the cards' pictures rather than of the whole row. */
    arrowsAt: Dp? = null,
    itemContent: @Composable (T) -> Unit,
) {
    val state = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val hover = remember { MutableInteractionSource() }
    val hovered by hover.collectIsHoveredAsState()
    val first = items.firstOrNull()?.let(key)
    LaunchedEffect(first) {
        // After the row is laid out with the new card: one card in front of where the row was
        // means it was at its start, so it goes back there.
        withFrameNanos { }
        if (state.firstVisibleItemIndex == 1 && state.firstVisibleItemScrollOffset == 0) state.scrollToItem(0)
    }
    Box(modifier.hoverable(hover)) {
        LazyRow(state = state, horizontalArrangement = Arrangement.spacedBy(spacing)) {
            items(items, key = key) { itemContent(it) }
        }
        val page = { direction: Int ->
            scope.launch { state.animateScrollBy(direction * state.layoutInfo.viewportSize.width * 0.8f) }
            Unit
        }
        val top = arrowsAt?.let { Modifier.padding(top = (it - 20.dp).coerceAtLeast(0.dp)) } ?: Modifier
        AnimatedVisibility(
            hovered && state.canScrollBackward, enter = fadeIn(), exit = fadeOut(),
            modifier = Modifier.align(if (arrowsAt != null) Alignment.TopStart else Alignment.CenterStart).then(top).padding(start = 6.dp),
        ) { Arrow(Icons.AutoMirrored.Outlined.KeyboardArrowLeft) { page(-1) } }
        AnimatedVisibility(
            hovered && state.canScrollForward, enter = fadeIn(), exit = fadeOut(),
            modifier = Modifier.align(if (arrowsAt != null) Alignment.TopEnd else Alignment.CenterEnd).then(top).padding(end = 6.dp),
        ) { Arrow(Icons.AutoMirrored.Outlined.KeyboardArrowRight) { page(1) } }
    }
}

@Composable
private fun Arrow(icon: androidx.compose.ui.graphics.vector.ImageVector, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.92f),
        contentColor = MaterialTheme.colorScheme.onSurface,
        shadowElevation = 4.dp,
        modifier = Modifier.size(40.dp).pointerHoverIcon(PointerIcon.Hand),
    ) {
        Box(contentAlignment = Alignment.Center) { Icon(icon, contentDescription = null, modifier = Modifier.size(28.dp)) }
    }
}
