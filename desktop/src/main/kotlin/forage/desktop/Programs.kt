package forage.desktop

import java.io.File

/**
 * Finding the programs Forage starts (mpv, FreeTube, yt-dlp, Deno, winget) on Linux and Windows:
 * on the PATH (on Windows by their .exe names), then where they usually install without putting
 * themselves on it.
 */
internal object Programs {
    val windows: Boolean = "win" in System.getProperty("os.name").lowercase()

    private val home = File(System.getProperty("user.home"))

    /** [name] on the PATH, then in [alsoIn]; null where it isn't. */
    fun find(name: String, alsoIn: List<File> = emptyList()): String? {
        val names = if (windows) listOf("$name.exe", "$name.cmd", "$name.bat") else listOf(name)
        val dirs = System.getenv("PATH").orEmpty().split(File.pathSeparator).filter { it.isNotBlank() }.map(::File) + alsoIn
        return dirs.asSequence().flatMap { dir -> names.asSequence().map { File(dir, it) } }
            .firstOrNull { it.isFile && (windows || it.canExecute()) }?.path
    }

    /** A program's file name here: `yt-dlp.exe` on Windows, `yt-dlp` elsewhere. */
    fun fileName(name: String) = if (windows) "$name.exe" else name

    private fun env(name: String): File? = System.getenv(name)?.takeIf { it.isNotBlank() }?.let(::File)

    /**
     * Where Windows installs mpv off the PATH: winget's package (an installer, into Program Files,
     * "MPV Player"), other installers, Scoop and Chocolatey.
     */
    val mpvFolders: List<File>
        get() = if (!windows) emptyList() else listOfNotNull(
            env("ProgramFiles")?.resolve("MPV Player"),
            env("ProgramFiles")?.resolve("mpv"),
            env("LOCALAPPDATA")?.resolve("Programs/mpv"),
            home.resolve("scoop/shims"),
            env("ProgramData")?.resolve("chocolatey/bin"),
            // Chocolatey's mpv puts no shim on the PATH, only its folder, for shells opened later.
            env("ProgramData")?.resolve("chocolatey/lib/mpvio.install/tools"),
        )

    /** Where FreeTube's Windows installer puts it (per user, off the PATH). */
    val freeTubeFolders: List<File>
        get() = if (!windows) emptyList() else listOfNotNull(env("LOCALAPPDATA")?.resolve("Programs/FreeTube"))
}
