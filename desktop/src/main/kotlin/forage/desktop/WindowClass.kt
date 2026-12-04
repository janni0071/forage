package forage.desktop

import forage.app.Edition

/**
 * The name Linux desktops know Forage's window by, the same as its menu entry's
 * (`/usr/share/applications/<this>.desktop`, which also says it as `StartupWMClass`): the taskbar
 * then shows Forage's icon and name. Java would otherwise call the window after its main class
 * (`forage-desktop-MainKt`), which matches nothing.
 */
internal val windowClass: String get() = (if (Edition.vaultSite != null) "forage-full" else "forage") + "-Forage"

/**
 * Names the window [windowClass] on X11 (and XWayland, where Java's windows run under Wayland):
 * the X toolkit takes the name from a field it reads when the first window opens, so this must run
 * before that. Needs `--add-opens java.desktop/sun.awt.X11=ALL-UNNAMED`; without it, or elsewhere,
 * nothing changes.
 */
internal fun nameWindowClass() {
    if ("linux" !in System.getProperty("os.name").lowercase()) return
    runCatching {
        val toolkit = java.awt.Toolkit.getDefaultToolkit()
        if (toolkit.javaClass.name != "sun.awt.X11.XToolkit") return
        toolkit.javaClass.getDeclaredField("awtAppClassName").apply { isAccessible = true }.set(null, windowClass)
    }
}
