package forage.desktop

import java.io.Closeable
import java.io.File
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import kotlin.concurrent.thread

/**
 * One Forage per data folder: started again (a forage:// link from the browser, the menu entry once
 * more) while it runs, it hands what it was started with to the running one, which shows its window
 * and opens the link, and stops. Over a local socket in the data folder (Linux, macOS, and Windows
 * 10 and later have them), so only this user's Forage hears it.
 */
object SingleInstance {
    /** What a start without a link hands over: just "show yourself". */
    const val SHOW = "show"

    private fun socketFile(dataDir: File) = File(dataDir, "forage.sock")

    /** Hands [message] to the Forage already running on [dataDir]; false when none is (then this one carries on). */
    fun handOver(dataDir: File, message: String): Boolean = runCatching {
        val file = socketFile(dataDir)
        if (!file.exists()) return false
        SocketChannel.open(StandardProtocolFamily.UNIX).use { channel ->
            channel.connect(UnixDomainSocketAddress.of(file.toPath()))
            val bytes = (message.replace('\n', ' ') + "\n").toByteArray(Charsets.UTF_8)
            val buffer = ByteBuffer.wrap(bytes)
            while (buffer.hasRemaining()) channel.write(buffer)
        }
        true
    }.getOrDefault(false)

    /** Whether a Forage runs on [dataDir] (it answers on its socket), without asking it anything. */
    fun running(dataDir: File): Boolean = runCatching {
        val file = socketFile(dataDir)
        if (!file.exists()) return false
        SocketChannel.open(StandardProtocolFamily.UNIX).use { it.connect(UnixDomainSocketAddress.of(file.toPath())) }
        true
    }.getOrDefault(false)

    /**
     * Listens for later starts on [dataDir], each one's message to [received] (on this thread's
     * own listener thread: the caller moves it where it belongs). Closing stops it and removes the socket.
     */
    fun listen(dataDir: File, received: (String) -> Unit): Closeable? = runCatching {
        val file = socketFile(dataDir)
        dataDir.mkdirs()
        // One left over from a Forage that didn't stop cleanly: nothing answers it.
        file.delete()
        val server = ServerSocketChannel.open(StandardProtocolFamily.UNIX)
        server.bind(UnixDomainSocketAddress.of(file.toPath()))
        // Only this user may connect: what's handed over opens in their library.
        runCatching {
            java.nio.file.Files.setPosixFilePermissions(file.toPath(), java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"))
        }
        thread(isDaemon = true, name = "forage-single-instance") {
            while (server.isOpen) {
                val channel = runCatching { server.accept() }.getOrNull() ?: break
                runCatching {
                    channel.use { c ->
                        val text = java.io.InputStreamReader(java.nio.channels.Channels.newInputStream(c), Charsets.UTF_8).buffered().readLine()
                        // A message is one line, a link at most: nothing longer is taken.
                        if (text != null && text.length <= MAX_MESSAGE) received(text.trim())
                    }
                }
            }
        }
        Closeable {
            runCatching { server.close() }
            file.delete()
        }
    }.getOrNull()

    private const val MAX_MESSAGE = 4096
}
