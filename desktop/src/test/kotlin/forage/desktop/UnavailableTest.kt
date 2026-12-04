package forage.desktop

import forage.app.unavailable
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class UnavailableTest {
    @Test
    fun membersOnlyIsSaidSoAndMayPlayWhereSignedIn() {
        val u = unavailable("Not available: video youtube:gshdhd5g (This video is only available for members of the channel of this video)")
        assertEquals("Members only", u.label)
        assertTrue(u.elsewhere)
        assertTrue("youtube:" !in u.explanation)
    }

    @Test
    fun otherKnownCases() {
        assertEquals("Private video", unavailable("Not available: video youtube:a (This video is private)").label)
        assertEquals("Age-restricted", unavailable("Not available: video youtube:a (This age-restricted video cannot be watched anonymously)").label)
        assertEquals("Unavailable", unavailable("Not available: video youtube:a (This video is currently unavailable)").label)
        assertEquals("Not in your country", unavailable("Not available: video youtube:a (This video is not available in client's country)").label)
    }

    @Test
    fun theRestKeepThePlatformsWordsWithoutTheWrapping() {
        val u = unavailable("Not available: video youtube:a (This video has been removed by the uploader)")
        assertEquals("Unavailable", u.label)
        assertEquals("The platform says it's no longer available: This video has been removed by the uploader.", u.explanation)
        assertEquals("The platform says it's no longer available.", unavailable(null).explanation)
    }
}
