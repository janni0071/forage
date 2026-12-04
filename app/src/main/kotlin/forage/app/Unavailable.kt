package forage.app

/**
 * Why a video can't be watched, said plainly: [label] for the Play button ("Members only"),
 * [explanation] for a line under it. [elsewhere]: it may play where the viewer is signed in
 * (a member, or an adult, on YouTube in their browser or app).
 */
data class Unavailable(val label: String, val explanation: String, val elsewhere: Boolean = false)

/**
 * From the platform's reason (as NewPipe or yt-dlp word it, wrapped as "Not available: video
 * youtube:abc (…)"): the known cases by their words, the rest as unavailable with the platform's
 * own words, without the wrapping.
 */
fun unavailable(reason: String?): Unavailable {
    val text = reason.orEmpty()
    val said = Regex("\\((.*)\\)\\s*$").find(text)?.groupValues?.get(1)?.trim() ?: text.removePrefix("Not available:").trim()
    val lower = said.lowercase()
    return when {
        "member" in lower -> Unavailable(
            "Members only",
            "Only the channel's paying members can watch this, signed in to YouTube. Forage has no account, so it can't play it.",
            elsewhere = true,
        )
        "age" in lower && ("restrict" in lower || "confirm your age" in lower || "inappropriate" in lower) -> Unavailable(
            "Age-restricted",
            "YouTube plays this only to signed-in adults. Forage has no account, so it can't play it.",
            elsewhere = true,
        )
        "private" in lower -> Unavailable("Private video", "Its uploader has made it private.")
        "country" in lower || "geographic" in lower || "region" in lower -> Unavailable(
            "Not in your country", "It isn't offered where you are.",
        )
        "premium" in lower || "paid" in lower || "purchase" in lower || Regex("\\brent").containsMatchIn(lower) -> Unavailable(
            "Paid video", "It's only for those who paid for it.",
        )
        "terminated" in lower -> Unavailable("Unavailable", "The channel that uploaded it no longer exists.")
        else -> Unavailable(
            "Unavailable",
            "The platform says it's no longer available" + (said.takeIf { it.isNotBlank() && it.lowercase() != "not available" }?.let { ": ${it.trimEnd('.')}." } ?: "."),
        )
    }
}
