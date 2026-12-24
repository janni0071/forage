package forage.desktop

import forage.core.source.Playback
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/**
 * Checks Forage's own player on a computer for real (CI, where a screen is): mpv started by
 * [EmbeddedMpv] into a canvas in a window, playing mpv's own test picture. It must draw inside the
 * canvas (colour on screen where the canvas is), report where it is over its IPC (a named pipe on
 * Windows), and pause when told. Exits 0 when all holds, else 1 with what didn't.
 * Usage: EmbedCheckKt <screenshot.png>
 */
fun main(args: Array<String>) {
    val shot = File(args.firstOrNull() ?: "embed-check.png")
    val frame = javax.swing.JFrame("Forage embed check")
    val canvas = java.awt.Canvas().apply { background = java.awt.Color.BLACK }
    javax.swing.SwingUtilities.invokeAndWait {
        frame.contentPane.layout = null
        frame.contentPane.background = java.awt.Color(0xFC, 0xE4, 0xEC)
        canvas.setBounds(40, 40, 640, 360)
        frame.contentPane.add(canvas)
        frame.setSize(760, 500)
        frame.setLocation(60, 60)
        frame.isVisible = true
    }
    Thread.sleep(1500)
    val wid = nativeWindow(canvas) ?: fail("no native window for the canvas")
    println("Native window: $wid")
    val reported = CountDownLatch(1)
    val pausedSeen = CountDownLatch(1)
    val fullscreenAsked = CountDownLatch(1)
    var problem: String? = null
    val mpv = EmbeddedMpv(
        wid, Playback(videoUrl = "av://lavfi:testsrc2=size=640x360:rate=30"), startAt = null,
        log = File(shot.parentFile ?: File("."), "embed-mpv.log"),
        extraArgs = listOf("--log-file=${File(shot.parentFile ?: File("."), "embed-mpv-full.log").absolutePath}"),
        events = object : EmbeddedMpv.Events {
            override fun position(seconds: Double, duration: Double) = reported.countDown()
            override fun paused(paused: Boolean) { if (paused) pausedSeen.countDown() }
            override fun fullscreen() = fullscreenAsked.countDown()
            override fun failed(summary: String, details: String) { problem = "$summary\n$details" }
        },
    )
    mpv.start()
    Thread.sleep(6000)
    problem?.let { fail("mpv failed: $it") }
    val origin = canvas.locationOnScreen
    val image = java.awt.Robot().createScreenCapture(java.awt.Rectangle(origin.x, origin.y, canvas.width, canvas.height))
    javax.imageio.ImageIO.write(java.awt.Robot().createScreenCapture(frame.bounds), "png", shot)
    var colourful = 0
    for (x in 0 until image.width step 8) for (y in 0 until image.height step 8) {
        val rgb = image.getRGB(x, y)
        val r = rgb shr 16 and 0xff; val g = rgb shr 8 and 0xff; val b = rgb and 0xff
        if (maxOf(r, g, b) - minOf(r, g, b) > 60) colourful++
    }
    val total = (image.width / 8) * (image.height / 8)
    println("Colourful samples in the canvas: $colourful of $total")
    if (!reported.await(10, TimeUnit.SECONDS)) fail("mpv reported no position over its IPC")
    println("Connection for commands open: ${mpv.commandsReady}; lines heard so far: ${mpv.heard}")
    mpv.command("set", "pause", "yes")
    if (!pausedSeen.await(10, TimeUnit.SECONDS)) {
        println("Lines heard by then: ${mpv.heard}; listening stopped by: ${mpv.listenProblem}; answers to commands: ${mpv.answers}")
        File(shot.parentFile ?: File("."), "embed-mpv-full.log").takeIf { it.isFile }?.readLines()
            ?.filter { "ipc" in it.lowercase() || "pause" in it.lowercase() || "client" in it.lowercase() }?.takeLast(60)?.forEach { println("mpv: $it") }
        fail("mpv didn't say it paused (commands open: ${mpv.commandsReady}; last command problem: ${mpv.lastCommandProblem})")
    }
    // F pressed in mpv's picture: Forage is asked to fill the screen (mpv can't from inside its window).
    mpv.command("keypress", "f")
    if (!fullscreenAsked.await(10, TimeUnit.SECONDS)) fail("F in mpv's picture didn't reach Forage")
    if (colourful < total / 4) fail("the test picture isn't inside the canvas (see ${shot.path})")
    mpv.stop()
    println("Embedded mpv: draws in the canvas, reports back, takes commands, passes F on")
    exitProcess(0)
}

private fun fail(why: String): Nothing {
    System.err.println("Embed check failed: $why")
    exitProcess(1)
}
