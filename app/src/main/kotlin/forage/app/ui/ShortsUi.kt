package forage.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import forage.app.AppModel
import forage.core.PlatformId

/** A Short, as a row of upright cards shows it. */
class ShortItem(
    val id: PlatformId,
    val title: String?,
    val channelName: String?,
    val durationSeconds: Long?,
    val open: () -> Unit,
    /** Its buttons under the title (like, save…), small, as fits an upright card. */
    val actions: @Composable RowScope.() -> Unit = {},
)

/**
 * Shorts in a row of their own, upright as they're made (9:16), rather than squeezed into the wide
 * cards of ordinary videos; the row scrolls sideways. [title] names the row (the private site
 * calls its own "Shorties").
 */
@Composable
fun ShortsShelf(model: AppModel, shorts: List<ShortItem>, modifier: Modifier = Modifier, title: String = "Shorts") {
    if (shorts.isEmpty()) return
    val compact = LocalCompact.current
    Column(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 10.dp)) {
            Icon(Icons.Outlined.Bolt, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 6.dp))
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(shorts, key = { it.id.toString() }) { ShortCard(model, it, if (compact) 136.dp else 168.dp) }
        }
    }
}

@Composable
private fun ShortCard(model: AppModel, short: ShortItem, width: Dp) {
    Column(Modifier.width(width).clip(RoundedCornerShape(14.dp)).clickable(onClick = short.open).pointerHoverIcon(PointerIcon.Hand)) {
        Box(Modifier.fillMaxWidth().aspectRatio(9f / 16f).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceVariant)) {
            if (model.showThumbnails) PortraitThumbnail(model, short.id)
            formatDuration(short.durationSeconds)?.let { Badge(it, Modifier.align(Alignment.BottomEnd).padding(6.dp)) }
        }
        Text(
            short.title ?: "Untitled",
            style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold,
            minLines = 2, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp),
        )
        short.channelName?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp), content = short.actions)
    }
}

/**
 * A Short's upright picture filling its card; where the platform has none (or it won't load), its
 * wide thumbnail, cropped to the middle, which is where a Short's picture is.
 */
@Composable
fun BoxScope.PortraitThumbnail(model: AppModel, id: PlatformId) {
    var image by remember(id) { mutableStateOf<ImageBitmap?>(null) }
    var failed by remember(id) { mutableStateOf(false) }
    LaunchedEffect(id) {
        val url = model.portraitThumbnailUrl(id)
        image = url?.let { model.thumbnails.frame(it) }
        failed = image == null
    }
    val shown = image
    when {
        shown != null -> Image(shown, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize())
        failed -> ThumbnailImage(model, id, large = true)
    }
    if (shown != null) model.positions[id]?.let { ResumeBar(it.fraction) } ?: WatchedLabel(model, id)
}
