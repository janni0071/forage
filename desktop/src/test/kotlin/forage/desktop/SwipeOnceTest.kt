package forage.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.WatchLater
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import forage.app.ui.ForageTheme
import forage.app.ui.SwipeToAct
import forage.app.ui.VideoAction
import kotlin.test.Test
import kotlin.test.assertEquals

/** A swipe does its action once, even when the action changes what the card shows (saved, then not). */
class SwipeOnceTest {
    @OptIn(ExperimentalComposeUiApi::class)
    @Test
    fun `one swipe, one action`() {
        var saved by mutableStateOf(false)
        var calls = 0
        val scene = ImageComposeScene(width = 400, height = 200, density = Density(1f)) {
            ForageTheme {
                SwipeToAct(
                    right = VideoAction(Icons.Outlined.WatchLater, if (saved) "Unsave" else "Save", saved) { calls++; saved = !saved },
                    left = null,
                ) { Box(Modifier.fillMaxWidth().height(150.dp).background(Color.Gray)) }
            }
        }
        var t = 0L
        fun frames(n: Int) = repeat(n) { t += 16_000_000L; scene.render(t) }
        fun swipe() {
            scene.sendPointerEvent(PointerEventType.Press, Offset(40f, 75f))
            for (i in 1..20) { scene.sendPointerEvent(PointerEventType.Move, Offset(40f + i * 16f, 75f)); frames(1) }
            scene.sendPointerEvent(PointerEventType.Release, Offset(360f, 75f))
            frames(120)
        }
        frames(3)
        swipe()
        assertEquals(1, calls)
        assertEquals(true, saved)
        // Back in place, so the next swipe does it again (unsaves).
        swipe()
        scene.close()
        assertEquals(2, calls)
        assertEquals(false, saved)
    }
}
