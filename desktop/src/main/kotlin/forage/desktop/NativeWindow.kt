package forage.desktop

/**
 * The native window behind an AWT component (a heavyweight one, such as a `Canvas`, once it's
 * shown): its X11 window id on Linux (Forage's window runs on X11, through XWayland under
 * Wayland), its HWND on Windows. mpv draws into it when given it as `--wid`. Read from AWT's
 * own peer for the component (needs `--add-exports java.desktop/sun.awt` and `--add-opens` for
 * `sun.awt.X11` or `sun.awt.windows`); null where that's not possible.
 */
internal fun nativeWindow(component: java.awt.Component): Long? = runCatching {
    val accessorType = Class.forName("sun.awt.AWTAccessor\$ComponentAccessor")
    val accessor = Class.forName("sun.awt.AWTAccessor").getMethod("getComponentAccessor").invoke(null)
    val peer = accessorType.getMethod("getPeer", java.awt.Component::class.java).invoke(accessor, component) ?: return null
    val name = when {
        peer.javaClass.name.startsWith("sun.awt.X11.") -> "getWindow"
        peer.javaClass.name.startsWith("sun.awt.windows.") -> "getHWnd"
        else -> return null
    }
    var type: Class<*>? = peer.javaClass
    while (type != null) {
        type.declaredMethods.firstOrNull { it.name == name && it.parameterCount == 0 }?.let { method ->
            method.isAccessible = true
            return (method.invoke(peer) as? Long)?.takeIf { it != 0L }
        }
        type = type.superclass
    }
    null
}.getOrNull()
