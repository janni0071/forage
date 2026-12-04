package forage.source.youtube

import kotlin.test.Test
import kotlin.test.assertEquals

class SubtitleTracksTest {
    private fun c(lang: String, auto: Boolean, mime: String?, name: String = lang) =
        YouTubeSource.SubtitleCandidate("https://x/$lang/$auto/$mime", lang, name, auto, mime)

    @Test
    fun `one per language and kind, TTML first, the uploader's before the automatic ones`() {
        val tracks = YouTubeSource().subtitleTracks(
            listOf(
                c("de", true, "text/vtt", "Deutsch"), c("de", true, "application/ttml+xml", "Deutsch"),
                c("en", false, "text/vtt", "English"), c("en", false, "text/xml", "English"),
                c("fr", false, "text/xml", "Français"),
            ),
        )
        assertEquals(listOf("English", "Deutsch (auto-generated)"), tracks.map { it.label })
        assertEquals(listOf("text/vtt", "application/ttml+xml"), tracks.map { it.mimeType })
    }
}
