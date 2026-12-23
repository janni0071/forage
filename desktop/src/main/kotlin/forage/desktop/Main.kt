package forage.desktop

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.res.loadImageBitmap
import androidx.compose.ui.res.useResource
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.runtime.getValue
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import forage.app.Settings
import forage.app.Theme
import forage.app.Zoom
import forage.app.ui.App
import forage.app.ui.LocalExtras
import forage.desktop.ui.DesktopExtras
import forage.app.ui.ForageTheme
import forage.app.ui.WindowChrome
import forage.desktop.ui.ResizeEdges
import forage.desktop.ui.TitleBar
import forage.desktop.ui.WindowFrame
import forage.desktop.ui.moveWindow
import java.io.File
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import java.awt.GraphicsEnvironment
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import javax.swing.JFileChooser

/** Where the vault lives: `--data DIR`, else `$FORAGE_DATA`, else the platform's per-user data folder. */
fun dataDir(args: Array<String>): File {
    args.indexOf("--data").takeIf { it >= 0 }?.let { i -> args.getOrNull(i + 1)?.let { return File(it) } }
    System.getenv("FORAGE_DATA")?.let { return File(it) }
    val home = System.getProperty("user.home")
    val os = System.getProperty("os.name").lowercase()
    return when {
        "mac" in os -> File(home, "Library/Application Support/Forage")
        "win" in os -> File(System.getenv("APPDATA") ?: home, "Forage")
        else -> File(System.getenv("XDG_DATA_HOME") ?: "$home/.local/share", "forage")
    }
}

fun main(args: Array<String>) {
    // ONNX Runtime (the recommendation model) reports to Microsoft unless this is set before it loads.
    ProcessEnvironment.set(forage.embedding.onnx.ORT_DISABLE_TELEMETRY, "1")
    // Started by the timer to look for new uploads with Forage closed: that, without a window, and done.
    if (BackgroundCheck.ARG in args) {
        runCatching { BackgroundCheck.run(dataDir(args)) }
        kotlin.system.exitProcess(0)
    }
    // Before any window: the taskbar knows the window by this name.
    nameWindowClass()
    val dir = dataDir(args)
    // Started with a link (forage://…, from the browser's button) or again from the menu while
    // Forage runs: the running one shows itself and opens the link, and this one stops.
    val link = args.firstOrNull { it.startsWith("forage:", ignoreCase = true) || it.startsWith("http", ignoreCase = true) }
    if (SingleInstance.handOver(dir, link ?: SingleInstance.SHOW)) return
    // On Windows, forage:// links (the browser's button) reach this Forage.
    WindowsLinks.registerInBackground()
    MpvSetup.toolsDir = File(dir, "tools")
    MpvSetup.updateInBackground()
    // The window opens at a size that fits the interface size, read before anything is shown.
    val startSettings = Settings(File(dir, "settings.properties"))
    val startScale = startSettings.uiScale ?: automaticZoom()
    // Forage draws its own title bar unless asked not to; a window's frame can only be chosen before it opens.
    val ownFrame = !startSettings.systemTitleBar
    application {
        val scope = rememberCoroutineScope()
        val model = remember { DesktopModel(dir, scope) }
        LaunchedEffect(model) {
            model.reload()
            // Started by a link: its video.
            link?.let { model.openLinkAnywhere(it)?.let { problem -> model.message = problem } }
            model.sync?.start()
            model.backUpAutomatically()
            model.warmUp()
            // Notifications of new uploads from those with a bell, while Forage is open.
            model.watchForUploads()
        }
        // Later starts hand over to this one: the window comes to the front and the link opens,
        // in the library on screen (the private vault's while it's unlocked).
        val shown = remember { arrayOfNulls<java.awt.Window>(1) }
        androidx.compose.runtime.DisposableEffect(dir) {
            fun showAndOpen(message: String) {
                scope.launch {
                    shown[0]?.let { window ->
                        (window as? java.awt.Frame)?.let { frame -> if (frame.extendedState and java.awt.Frame.ICONIFIED != 0) frame.extendedState = frame.extendedState and java.awt.Frame.ICONIFIED.inv() }
                        window.toFront()
                        window.requestFocus()
                    }
                    if (message != SingleInstance.SHOW) {
                        // The vault's site's links only ever in the vault (unlocked first); others in the library on screen.
                        model.openLinkAnywhere(message)?.let { problem -> (model.privateModel ?: model).message = problem }
                    }
                }
            }
            val listening = SingleInstance.listen(dir, ::showAndOpen)
            // A notification of a new upload, clicked: its video, the same way.
            DesktopNotices.onOpen = ::showAndOpen
            onDispose {
                listening?.close()
                DesktopNotices.onOpen = {}
            }
        }
        // While the private vault is unlocked, it replaces the normal one on screen.
        val active = model.privateModel ?: model
        val windowState = rememberWindowState(size = startSize(startScale))
        // Forage's own player: mpv inside this window (the vault's never writes a log: nothing of its videos on disk).
        val surface = remember { forage.desktop.ui.DesktopVideoSurface { if (model.privateModel != null) null else File(dir, "logs/player.log") } }
        val close = {
            runBlocking { model.privateModel?.shutdown() }
            model.close()
            exitApplication()
        }
        Window(
            onCloseRequest = close,
            title = "Forage",
            icon = remember { BitmapPainter(useResource("forage.png", ::loadImageBitmap)) },
            state = windowState,
            undecorated = ownFrame,
            onKeyEvent = { event ->
                // The video playing in the window, where nothing else took the key (a text field).
                if (surface.key(event)) return@Window true
                // Ctrl + Plus / Minus / 0, as in browsers.
                if (event.type != KeyEventType.KeyDown || !(event.isCtrlPressed || event.isMetaPressed)) return@Window false
                when (event.key) {
                    Key.Equals, Key.Plus, Key.NumPadAdd -> { active.changeUiScale(Zoom.step(active.effectiveUiScale, up = true)); true }
                    Key.Minus, Key.NumPadSubtract -> { active.changeUiScale(Zoom.step(active.effectiveUiScale, up = false)); true }
                    Key.Zero, Key.NumPad0 -> { active.changeUiScale(null); true }
                    else -> false
                }
            },
        ) {
            val frame = if (ownFrame) remember(window, windowState) { WindowFrame(window, windowState, close) } else null
            shown[0] = window
            // Back from a player (mpv, the browser): the window getting focus again lets Forage ask about the video.
            val current by androidx.compose.runtime.rememberUpdatedState(active)
            androidx.compose.runtime.DisposableEffect(window) {
                val listener = object : java.awt.event.WindowAdapter() {
                    override fun windowGainedFocus(e: java.awt.event.WindowEvent?) {
                        current.cameBack()
                        // A video link copied elsewhere: offered once.
                        current.offerCopiedLink(DesktopPlatform.clipboardText())
                    }
                }
                window.addWindowFocusListener(listener)
                onDispose { window.removeWindowFocusListener(listener) }
            }
            LaunchedEffect(Unit) {
                window.minimumSize = java.awt.Dimension(860, 540)
                // Some Linux desktops report the system frame's size only after the window appears, and
                // the content keeps the size measured before; laying it out again once fixes that.
                if (!ownFrame) {
                    kotlinx.coroutines.delay(600)
                    window.invalidate()
                    window.validate()
                    if (windowState.placement == androidx.compose.ui.window.WindowPlacement.Floating) {
                        val size = windowState.size
                        windowState.size = DpSize(size.width + 1.dp, size.height)
                        kotlinx.coroutines.delay(100)
                        windowState.size = size
                    }
                }
            }
            val systemDark = isSystemInDarkTheme()
            val linuxDark = remember { if ("linux" in System.getProperty("os.name").lowercase()) linuxPrefersDark() else null }
            val dark = when (active.theme) {
                Theme.LIGHT -> false
                Theme.DARK -> true
                Theme.SYSTEM -> linuxDark ?: systemDark
            }
            val base = LocalDensity.current
            surface.awtScale = base.density
            // mpv's picture would cover a dialog: it steps aside while one is open.
            surface.covered = active.dialogOpen
            // A dialog closed: nothing keeps the keys (the button that opened it would take Space
            // again, opening it anew), so they go to the video playing in the window.
            val focus = androidx.compose.ui.platform.LocalFocusManager.current
            LaunchedEffect(active.dialogOpen) { if (!active.dialogOpen) focus.clearFocus(force = true) }
            // The video filling the screen: the window too, back to how it was after.
            val placementBefore = remember { arrayOfNulls<androidx.compose.ui.window.WindowPlacement>(1) }
            LaunchedEffect(active.playerFullscreen) {
                if (active.playerFullscreen) {
                    if (windowState.placement != androidx.compose.ui.window.WindowPlacement.Fullscreen) placementBefore[0] = windowState.placement
                    windowState.placement = androidx.compose.ui.window.WindowPlacement.Fullscreen
                } else placementBefore[0]?.let {
                    windowState.placement = it
                    placementBefore[0] = null
                }
            }
            CompositionLocalProvider(
                LocalDensity provides Density(base.density * active.effectiveUiScale, base.fontScale),
                LocalExtras provides DesktopExtras,
                forage.app.ui.LocalVideoSurface provides surface,
            ) {
            ForageTheme(dark = dark, vault = active.vaultLook) {
                val chrome = frame?.let { f ->
                    WindowChrome(titleBar = { TitleBar(f) }, dragArea = Modifier.moveWindow(f), overlay = { ResizeEdges(f) }, outlined = !f.maximized)
                }
                androidx.compose.foundation.layout.Box {
                    App(active, chrome = chrome, onImport = {
                        val chooser = JFileChooser().apply {
                            fileSelectionMode = JFileChooser.FILES_AND_DIRECTORIES
                            dialogTitle = "Choose an export: Google Takeout (zip or folder), NewPipe (zip), FreeTube (.db) or LibreTube (.json)"
                        }
                        if (chooser.showOpenDialog(window) == JFileChooser.APPROVE_OPTION) model.importFile(chooser.selectedFile)
                    })
                    // Over everything, where a video plays in the window: mpv's picture.
                    surface.Host()
                }
            }
            }
        }
    }
}

/** 1280×860 at the given interface size, but never larger than 90% of the screen. */
private fun startSize(scale: Float): DpSize {
    val screen = runCatching { GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds }.getOrNull()
    val width = 1280f * scale
    val height = 860f * scale
    if (screen == null) return DpSize(width.dp, height.dp)
    // Window sizes are in the system's units, which are pixels when Java isn't scaled.
    return DpSize(minOf(width, screen.width * 0.9f).dp, minOf(height, screen.height * 0.9f).dp)
}
