package forage.desktop

import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.ValueLayout

/**
 * Sets an environment variable of this very process, for native libraries that read it as they
 * load (ONNX Runtime's ORT_DISABLE_TELEMETRY): Java has no way to, so it's the C library's setenv
 * (Linux, macOS; _putenv_s on Windows), through Java's foreign function interface (a preview in Java
 * 21: the app starts with --enable-preview). False where it can't.
 */
object ProcessEnvironment {
    fun set(name: String, value: String): Boolean = runCatching {
        val linker = Linker.nativeLinker()
        val windows = "win" in System.getProperty("os.name").lowercase()
        Arena.ofConfined().use { arena ->
            val n = arena.allocateUtf8String(name)
            val v = arena.allocateUtf8String(value)
            val result = if (windows) {
                // The C runtime's copy of the environment, which a native library's getenv reads
                // (ucrtbase, shared by programs built with today's compilers), and Windows' own.
                val putenvAt = linker.defaultLookup().find("_putenv_s").or { java.lang.foreign.SymbolLookup.libraryLookup("ucrtbase", arena).find("_putenv_s") }
                val putenv = linker.downcallHandle(
                    putenvAt.orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS),
                )
                runCatching {
                    val setW = linker.downcallHandle(
                        java.lang.foreign.SymbolLookup.libraryLookup("kernel32", arena).find("SetEnvironmentVariableW").orElseThrow(),
                        FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS),
                    )
                    val wide = { text: String -> arena.allocateArray(ValueLayout.JAVA_CHAR, *(text + "\u0000").toCharArray()) }
                    setW.invokeWithArguments(wide(name), wide(value))
                }
                putenv.invokeWithArguments(n, v) as Int
            } else {
                val setenv = linker.downcallHandle(
                    linker.defaultLookup().find("setenv").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.JAVA_INT),
                )
                setenv.invokeWithArguments(n, v, 1) as Int
            }
            result == 0
        }
    }.getOrDefault(false)
}
