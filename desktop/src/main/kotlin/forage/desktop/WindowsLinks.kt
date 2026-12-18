package forage.desktop

import java.util.concurrent.TimeUnit

/**
 * forage:// links on Windows (the browser's "Open in Forage" button): Windows learns which program
 * opens them from the registry, which Forage writes for this user (HKEY_CURRENT_USER, no admin
 * rights) as it starts, pointing at itself; only the installed app, not a run from the source.
 * Linux has the menu entry's MimeType instead.
 */
internal object WindowsLinks {
    private const val KEY = "HKCU\\Software\\Classes\\forage"

    fun registerInBackground() {
        if (!Programs.windows) return
        Thread { runCatching { register() } }.apply { isDaemon = true; name = "forage:// links" }.start()
    }

    private fun register() {
        val exe = ProcessHandle.current().info().command().orElse(null) ?: return
        // Started from the source (a plain java.exe): nothing to point links at.
        if (exe.substringAfterLast('\\').startsWith("java", ignoreCase = true)) return
        val command = "\"$exe\" \"%1\""
        // Already pointing here (each start of the same install): nothing to do.
        if (command in query("$KEY\\shell\\open\\command")) return
        reg("add", KEY, "/ve", "/d", "URL:Forage", "/f")
        reg("add", KEY, "/v", "URL Protocol", "/d", "", "/f")
        reg("add", "$KEY\\shell\\open\\command", "/ve", "/d", command, "/f")
    }

    private fun query(key: String): String = runCatching {
        val process = ProcessBuilder("reg", "query", key, "/ve").redirectErrorStream(true).start()
        val text = process.inputStream.bufferedReader().readText()
        process.waitFor(10, TimeUnit.SECONDS)
        text
    }.getOrDefault("")

    private fun reg(vararg args: String) {
        val process = ProcessBuilder(listOf("reg") + args).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
        process.waitFor(10, TimeUnit.SECONDS)
    }
}
