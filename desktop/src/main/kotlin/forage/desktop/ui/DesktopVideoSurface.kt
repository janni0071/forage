package forage.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.SwingPanel
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import forage.app.ui.VideoSurface
import forage.core.source.Playback
import forage.desktop.EmbeddedMpv
import forage.desktop.nativeWindow
import javax.swing.SwingUtilities
import kotlin.math.roundToInt

/**
 * Forage's own player on a computer: mpv inside Forage's window ([EmbeddedMpv]). mpv draws into a
 * native window (an AWT `Canvas`), and a native window can't move from one place in Compose to
 * another without being made anew (which mpv's `--wid` can't follow). So the one canvas lives in
 * [Host], laid over the whole window, and goes where the page's player area is ([Player] says
 * where, every time it moves): the video page and full screen show the same mpv. The canvas sits
 * in a panel the size of the part of the player area that's in sight, so scrolling cuts the video
 * off instead of squeezing it.
 */
class DesktopVideoSurface(private val log: () -> java.io.File? = { null }) : VideoSurface {
    private val canvas = java.awt.Canvas().apply { background = java.awt.Color.BLACK }
    private val panel = javax.swing.JPanel(null).apply {
        background = java.awt.Color.BLACK
        add(canvas)
    }

    /** Where the player area is: all of it, and the part in sight (window pixels); null while no page shows one. */
    private var area by mutableStateOf<Pair<Rect, Rect>?>(null)

    /** True from starting a video until its picture moves (at most [STARTING_MILLIS]): the page shows its own meanwhile. */
    override var starting by mutableStateOf(false)
        private set

    /** True while a dialog is open over the page: the picture steps aside (it would cover it), the sound plays on. */
    var covered by mutableStateOf(false)

    /** Window pixels per AWT unit (the screen's scale, without Forage's own zoom). */
    var awtScale: Float = 1f

    private var mpv: EmbeddedMpv? = null
    private var playing: Playback? = null
    private var callbacks: Callbacks? = null
    private var claims = 0
    private var lastReport = 0L

    private class Callbacks(
        val fullscreen: Boolean,
        val onFullscreen: (Boolean) -> Unit,
        val onProblem: (String) -> Unit,
        val onEnded: () -> Unit,
        val onPosition: (Long, Long) -> Unit,
        val onShape: (Float) -> Unit,
    )

    /** Whether a video plays here now: keys then go to it. */
    val active: Boolean get() = mpv != null && area != null

    @Composable
    override fun Player(
        playback: Playback,
        fullscreen: Boolean,
        startAt: Long?,
        expectedSeconds: Long?,
        onFullscreen: (Boolean) -> Unit,
        onProblem: (String) -> Unit,
        onEnded: () -> Unit,
        onPosition: (seconds: Long, duration: Long) -> Unit,
        onShape: (Float) -> Unit,
        modifier: Modifier,
    ) {
        SideEffect {
            callbacks = Callbacks(fullscreen, onFullscreen, onProblem, onEnded, onPosition, onShape)
            fitControls()
        }
        // Black where the video goes; the canvas in [Host] covers it.
        Box(
            modifier.background(Color.Black).onGloballyPositioned { c ->
                val at = c.positionInWindow()
                val all = Rect(at.x, at.y, at.x + c.size.width, at.y + c.size.height)
                area = all to c.boundsInWindow()
            },
        )
        DisposableEffect(playback) {
            claims++
            if (playing != playback) start(playback, startAt)
            onDispose {
                claims--
                // The page and full screen hand over to each other: the video carries on. Only
                // when neither shows it for a moment does it stop.
                SwingUtilities.invokeLater {
                    javax.swing.Timer(HANDOVER_MILLIS) {
                        if (claims == 0) {
                            area = null
                            stopPlaying()
                        }
                    }.apply { isRepeats = false }.start()
                }
            }
        }
    }

    private fun start(playback: Playback, startAt: Long?) {
        stopPlaying()
        playing = playback
        starting = true
        // Never hidden for good: a video paused before its picture came (or that never says so) shows anyway.
        javax.swing.Timer(STARTING_MILLIS) { if (playing === playback) starting = false }.apply { isRepeats = false }.start()
        Thread({
            // The canvas has its native window once the host has shown it.
            var wid: Long? = null
            repeat(50) {
                wid = nativeWindow(canvas)
                if (wid != null || playing !== playback) return@repeat
                Thread.sleep(100)
            }
            if (playing !== playback) return@Thread
            val id = wid ?: return@Thread ui { callbacks?.onProblem?.invoke("Forage's window has no place mpv can draw in here") }
            val session = EmbeddedMpv(id, playback, startAt, events(playback), log())
            ui {
                if (playing === playback) {
                    mpv = session
                    session.start()
                    sentControls = null
                    fitControls()
                }
            }
        }, "mpv-embedded-start").apply { isDaemon = true }.start()
    }

    private fun events(playback: Playback) = object : EmbeddedMpv.Events {
        private fun current(block: Callbacks.() -> Unit) = ui { if (playing === playback) callbacks?.block() }
        override fun position(seconds: Double, duration: Double) {
            val now = System.currentTimeMillis()
            if (now - lastReport < REPORT_EVERY_MILLIS) return
            lastReport = now
            current { onPosition(seconds.toLong(), duration.toLong()) }
        }
        override fun paused(paused: Boolean) {
            val m = mpv ?: return
            if (paused && m.duration > 0) current { onPosition(m.seconds.toLong(), m.duration.toLong()) }
        }
        override fun ended() = current { onEnded() }
        override fun started() = ui { if (playing === playback) starting = false }
        override fun shape(aspect: Float) = current { onShape(aspect) }
        override fun fullscreen() = current { onFullscreen(!fullscreen) }
        override fun escape() = current { if (fullscreen) onFullscreen(false) }
        override fun failed(summary: String, details: String) = current {
            starting = false
            onProblem(summary + if (details.isNotBlank()) "\n\n$details" else "")
        }
    }

    private fun stopPlaying() {
        starting = false
        mpv?.stop()
        mpv = null
        playing = null
    }

    override fun release() = stopPlaying()

    /**
     * Keys for the video while it shows and nothing else took them (a text field): Space or K
     * pauses, the arrows go back and on 5 seconds (J and L 10), F fills the screen, M mutes.
     */
    fun key(event: androidx.compose.ui.input.key.KeyEvent): Boolean {
        val m = mpv ?: return false
        if (area == null || event.type != androidx.compose.ui.input.key.KeyEventType.KeyDown) return false
        if (event.isCtrlPressed || event.isAltPressed || event.isMetaPressed) return false
        when (event.key) {
            androidx.compose.ui.input.key.Key.Spacebar, androidx.compose.ui.input.key.Key.K -> m.command("cycle", "pause")
            androidx.compose.ui.input.key.Key.DirectionLeft -> m.command("seek", -5)
            androidx.compose.ui.input.key.Key.DirectionRight -> m.command("seek", 5)
            androidx.compose.ui.input.key.Key.J -> m.command("seek", -10)
            androidx.compose.ui.input.key.Key.L -> m.command("seek", 10)
            androidx.compose.ui.input.key.Key.M -> m.command("cycle", "mute")
            androidx.compose.ui.input.key.Key.F -> callbacks?.let { it.onFullscreen(!it.fullscreen) }
            else -> return false
        }
        return true
    }

    /** The canvas, over the whole window, where the page's player area is; out of sight while there's none. */
    @Composable
    fun Host() {
        val (all, seen) = area ?: (Rect.Zero to Rect.Zero)
        val density = LocalDensity.current
        val inSight = seen.width >= 1f && seen.height >= 1f
        // Stepping aside (a dialog open, or the video still starting): a pixel in the area's corner
        // rather than out of sight. mpv draws nothing into a window that was hidden when it
        // started (seen: the sound and the position went on, the picture stayed black), so its
        // window is never hidden while a video is on the page.
        val aside = covered || starting
        SideEffect {
            areaHeight = all.height
            fitControls()
            if (aside) canvas.setBounds(0, 0, 1, 1)
            // Inside the panel the canvas keeps the whole area's size, offset by what's cut off.
            else canvas.setBounds(
                ((all.left - seen.left) / awtScale).roundToInt(), ((all.top - seen.top) / awtScale).roundToInt(),
                (all.width / awtScale).roundToInt().coerceAtLeast(1), (all.height / awtScale).roundToInt().coerceAtLeast(1),
            )
            panel.isVisible = inSight
        }
        SwingPanel(
            background = Color.Black,
            factory = { panel },
            modifier = when {
                !inSight -> Modifier.size(1.dp)
                aside -> Modifier.offset { IntOffset(seen.left.roundToInt(), seen.top.roundToInt()) }.size(1.dp)
                else -> Modifier.offset { IntOffset(seen.left.roundToInt(), seen.top.roundToInt()) }
                    .size(with(density) { seen.width.toDp() }, with(density) { seen.height.toDp() })
            },
        )
    }

    /** The player area's height in the window's pixels, for the controls' size. */
    private var areaHeight = 0f
    private var sentControls: Controls? = null

    /** mpv's controls as they go for the page or full screen now ([controls]), told to mpv when that changes. */
    private fun fitControls() {
        val session = mpv ?: return
        if (areaHeight < 1f) return
        val wanted = controls(callbacks?.fullscreen == true, areaHeight, awtScale)
        if (wanted == sentControls) return
        sentControls = wanted
        session.controls(wanted.layout, wanted.scale)
    }

    private fun ui(block: () -> Unit) = SwingUtilities.invokeLater(block)

    private companion object {
        const val HANDOVER_MILLIS = 400
        const val STARTING_MILLIS = 20_000
        const val REPORT_EVERY_MILLIS = 2_000L
    }
}

/**
 * On the page: mpv's box this much bigger than its size in pixels. Its bar fits all its buttons in
 * 854 points, so it can't grow in the page's player (880 pixels wide at most on an unscaled
 * screen); the box is 550 wide, and at this size covers little enough of the picture.
 */
internal const val PAGE_CONTROLS = 1.2

/** mpv's controls: their layout (osc.lua's `layout`) and size. */
internal data class Controls(val layout: String, val scale: Double)

/**
 * mpv's controls for the page or [fullscreen], in a player area [heightPx] high (in pixels), on a
 * screen scaled by [screenScale]. On the page, the box at [PAGE_CONTROLS] (times the screen's
 * scale, so a sharper screen doesn't shrink it); in full screen the bar along the bottom, growing
 * with the screen as in mpv's own window (its default: sized for a 720 pixel high video). In
 * steps of 0.05, so a resize by a pixel doesn't resize them.
 */
internal fun controls(fullscreen: Boolean, heightPx: Float, screenScale: Float): Controls {
    fun step(scale: Double) = kotlin.math.round(scale * 20) / 20
    return if (fullscreen) Controls("bottombar", step(maxOf(screenScale.toDouble(), heightPx / 720.0)))
    else Controls("box", step(PAGE_CONTROLS * screenScale))
}
