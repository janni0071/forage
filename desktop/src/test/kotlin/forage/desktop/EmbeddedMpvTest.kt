package forage.desktop

import forage.core.source.Playback
import kotlin.test.Test
import kotlin.test.assertEquals

/** What Forage's own player on a computer makes of what mpv says over its IPC. */
class EmbeddedMpvTest {
    private val heard = ArrayList<String>()
    private val mpv = EmbeddedMpv(1L, Playback(videoUrl = "https://example.org/v"), null, object : EmbeddedMpv.Events {
        override fun position(seconds: Double, duration: Double) { heard += "at $seconds of $duration" }
        override fun paused(paused: Boolean) { heard += "paused $paused" }
        override fun ended() { heard += "ended" }
        override fun shape(aspect: Float) { heard += "shape $aspect" }
        override fun fullscreen() { heard += "fullscreen" }
        override fun escape() { heard += "escape" }
    })

    @Test
    fun `positions come once the length is known, and the end, pauses, shape and Forage's own keys are passed on`() {
        mpv.handle("""{"event":"property-change","id":1,"name":"time-pos","data":1.5}""")
        mpv.handle("""{"event":"property-change","id":2,"name":"duration","data":600.0}""")
        mpv.handle("""{"event":"property-change","id":1,"name":"time-pos","data":2.5}""")
        mpv.handle("""{"event":"property-change","id":3,"name":"pause","data":true}""")
        mpv.handle("""{"event":"property-change","id":5,"name":"video-params/aspect","data":1.777778}""")
        mpv.handle("""{"event":"client-message","args":["forage-fullscreen"]}""")
        mpv.handle("""{"event":"client-message","args":["forage-escape"]}""")
        mpv.handle("""{"event":"property-change","id":4,"name":"eof-reached","data":false}""")
        mpv.handle("""{"event":"property-change","id":4,"name":"eof-reached","data":true}""")
        mpv.handle("""{"request_id":0,"error":"success"}""")
        mpv.handle("not json")
        assertEquals(listOf("at 2.5 of 600.0", "paused true", "shape 1.777778", "fullscreen", "escape", "ended"), heard)
        assertEquals(2.5, mpv.seconds)
        assertEquals(600.0, mpv.duration)
    }
}
