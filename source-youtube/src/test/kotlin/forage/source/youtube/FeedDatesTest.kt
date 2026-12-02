package forage.source.youtube

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals

class FeedDatesTest {
    @Test
    fun `each entry's own date, not the feed's`() {
        val xml = """
            <feed><published>2021-05-18T15:24:10+00:00</published>
            <entry><id>yt:video:abc</id><yt:videoId>abc</yt:videoId><published>2026-11-30T17:00:34+00:00</published></entry>
            <entry><yt:videoId>def</yt:videoId><published>2026-11-28T16:45:04+00:00</published></entry>
            </feed>
        """.trimIndent()
        assertEquals(
            mapOf("abc" to Instant.parse("2026-11-30T17:00:34Z"), "def" to Instant.parse("2026-11-28T16:45:04Z")),
            feedDates(xml),
        )
    }
}
