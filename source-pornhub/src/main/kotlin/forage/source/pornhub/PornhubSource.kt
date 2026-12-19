package forage.source.pornhub

import forage.core.PlatformId
import forage.core.source.Capability
import forage.core.source.ChannelFeed
import forage.core.source.CreatorOrder
import forage.core.source.CreatorVideos
import forage.core.source.Playback
import forage.core.source.ExtractorSource
import forage.core.source.SourceException
import forage.core.source.VideoDetails
import forage.core.source.VideoMetadata
import forage.core.source.VideoStub
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap

/**
 * The private platform plugin (SPEC, "Sensitive platforms"): the site's public webmasters API,
 * which answers in JSON without an account or key. Only the private vault offers it.
 *
 * The API has search and per-video lookups but no related videos, so candidates come from
 * searches (see the candidate generator). Thumbnail links are signed and expire after about a
 * day, so they are remembered for a few hours only and looked up again after that.
 */
class PornhubSource(
    private val http: Http = Http.default(),
    /** Gap between two requests, whichever thread sends them. */
    private val pause: Duration = Duration.ofMillis(400),
    private val clock: () -> Instant = Instant::now,
    private val sleep: (Duration) -> Unit = { Thread.sleep(it.toMillis()) },
) : ExtractorSource {
    override val platform = PLATFORM
    override val displayName = "Pornhub"
    override val capabilities = setOf(Capability.SEARCH, Capability.DESCRIPTIVE_TAGS, Capability.CHANNEL_FEED, Capability.SHORTS_FEED)

    /** A GET that returns the status and body; replaceable for tests. */
    fun interface Http {
        fun get(uri: URI): Response

        data class Response(val status: Int, val body: String)

        companion object {
            /** `HttpURLConnection`, which the desktop JVM and Android both have. */
            fun default(): Http = Http { uri ->
                val connection = uri.toURL().openConnection() as java.net.HttpURLConnection
                try {
                    connection.connectTimeout = 10_000
                    connection.readTimeout = 20_000
                    connection.setRequestProperty("Accept", "application/json")
                    val status = connection.responseCode
                    val body = (if (status >= 400) connection.errorStream else connection.inputStream)
                        ?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty()
                    Response(status, body)
                } finally {
                    connection.disconnect()
                }
            }
        }
    }

    /** A video's preview images, best first: the thumbnail, then the alternate one and the preview frames. */
    private data class Thumb(val urls: List<String>, val at: Instant, val frames: List<String> = emptyList())

    private val thumbs = ConcurrentHashMap<String, Thumb>()

    /** Shorties' upright pictures, from the Shorties page, with when they were seen (their links expire too). */
    private val portraits = ConcurrentHashMap<String, Pair<String, Instant>>()
    private val gate = Any()
    private var lastRequest: Instant? = null

    override fun video(id: PlatformId): VideoDetails {
        require(id.platform == platform) { "Not a $displayName id: $id" }
        val json = request("video $id", "video_by_id", "id" to id.id)
        val video = json["video"] as? JsonObject
            ?: throw apiError(json, "video $id", notFoundIsGone = true)
        val parsed = parse(video) ?: throw SourceException("The answer for video $id had no video link")
        return VideoDetails(parsed.copy(id = id), related = emptyList())
    }

    override fun search(query: String): List<VideoStub> {
        val json = request("search '$query'", "search", "search" to query)
        val videos = json["videos"] as? JsonArray ?: run {
            // No results come back as an error object.
            if (isNotFound(json)) return emptyList()
            throw apiError(json, "search '$query'", notFoundIsGone = false)
        }
        return videos.mapNotNull { (it as? JsonObject)?.let(::parse) }.map {
            VideoStub(it.id, it.title, channel = null, it.channelName, it.durationSeconds, isShort = false, it.uploadedAt, it.tags, views = it.extra["viewCount"]?.toLongOrNull())
        }
    }

    /**
     * A performer's newest videos. The API's performer filter covers listed pornstars; amateur
     * models are often only in their videos' tags. So: the filter sorted by newest, then a search
     * for the name by newest and by relevance (a name of common words finds mostly others' videos
     * among the newest), keeping only videos that list the performer or carry their name as a tag.
     */
    override fun channelFeed(channel: PlatformId, name: String?): ChannelFeed {
        val performer = performerName(channel, name)
        val found = LinkedHashMap<PlatformId, VideoStub>()
        fun add(videos: List<VideoStub>) = videos.forEach { found.putIfAbsent(it.id, it) }
        add(performerPage(performer, "stars[]" to performer, "ordering" to "newest").videos)
        if (found.size < ENOUGH_UPLOADS) add(performerPage(performer, "search" to performer, "ordering" to "newest").videos)
        var page = 1
        while (found.size < ENOUGH_UPLOADS && page <= RELEVANCE_PAGES) {
            add(performerPage(performer, "search" to performer, "page" to "$page").videos)
            page++
        }
        return ChannelFeed(found.values.sortedByDescending { it.uploadedAt }, name = performer)
    }

    /**
     * A page of a performer's videos, newest or most viewed first: the API's performer filter, or
     * where it knows nobody by that name (amateur models), a search for the name, keeping the
     * videos that list them or carry their name as a tag. Pages go on while the API has more.
     */
    override fun creatorVideos(channel: PlatformId, name: String?, order: CreatorOrder, next: Any?): CreatorVideos {
        val performer = performerName(channel, name)
        val ordering = if (order == CreatorOrder.POPULAR) "mostviewed" else "newest"
        val at = next as? PerformerPage ?: PerformerPage(byName = false, page = 1)
        fun load(p: PerformerPage) = performerPage(
            performer,
            (if (p.byName) "search" else "stars[]") to performer, "ordering" to ordering, "page" to "${p.page}",
        )
        var place = at
        var found = load(place)
        // Nobody listed by that name: their name as a search instead, from the start.
        if (!at.byName && at.page == 1 && found.videos.isEmpty()) {
            place = PerformerPage(byName = true, page = 1)
            found = load(place)
        }
        val more = found.listed > 0 && place.page < MAX_PERFORMER_PAGES
        return CreatorVideos(found.videos, next = if (more) place.copy(page = place.page + 1) else null, name = performer)
    }

    /** Where the next page of a performer's videos is: which way they're found, and the page. */
    private data class PerformerPage(val byName: Boolean, val page: Int)

    /** The videos of one answer that are the performer's, and how many the answer listed in all. */
    private class Found(val videos: List<VideoStub>, val listed: Int)

    private fun performerName(channel: PlatformId, name: String?): String {
        require(channel.platform == platform) { "Not a $displayName performer: $channel" }
        return name?.trim()?.takeIf { it.isNotEmpty() }
            ?: throw SourceException("Following someone on $displayName needs their name")
    }

    private fun performerPage(performer: String, vararg params: Pair<String, String>): Found {
        val wanted = performer.lowercase()
        val asTag = setOf(wanted, wanted.replace(' ', '-'), wanted.replace(" ", ""))
        val json = request("videos of $performer", "search", *params)
        val videos = json["videos"] as? JsonArray ?: run {
            if (isNotFound(json)) return Found(emptyList(), 0)
            throw apiError(json, "videos of $performer", notFoundIsGone = false)
        }
        val theirs = videos.mapNotNull { (it as? JsonObject) }
            .filter { v ->
                v.names("pornstars", "pornstar_name").any { it.lowercase() == wanted } ||
                    v.names("tags", "tag_name").any { it.lowercase() in asTag }
            }
            .mapNotNull(::parse)
            .map {
                VideoStub(
                    it.id, it.title, channel = null, it.channelName ?: performer, it.durationSeconds, isShort = false, it.uploadedAt, it.tags,
                    views = it.extra["viewCount"]?.toLongOrNull(),
                )
            }
        return Found(theirs, videos.size)
    }

    /** A link to a performer's (or model's, or channel's) page: followed by the name the page is named after. */
    override fun channelFromLink(text: String): Pair<PlatformId, String?>? {
        val slug = PROFILE_LINK.find(text.trim())?.groupValues?.get(2) ?: return null
        val name = slug.split('-', '_').filter { it.isNotEmpty() }.joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }
        return performerId(name) to name
    }

    /**
     * A performer's picture, from their profile page: the image a link to it would preview with
     * (`og:image`), else the avatar on the page. Pornstars, amateur models and channels have
     * pages under different paths, tried in that order. Null where none has one.
     */
    override fun channelPicture(channel: PlatformId): String? {
        if (channel.platform != platform || !channel.id.startsWith("pornstar/")) return null
        val slug = channel.id.removePrefix("pornstar/")
        var pageFound = false
        for (kind in listOf("pornstar", "model", "channels")) {
            waitForTurn()
            val response = try {
                http.get(URI("$SITE/$kind/${URLEncoder.encode(slug, Charsets.UTF_8)}"))
            } catch (e: java.io.IOException) {
                throw SourceException("Couldn't reach $displayName for the picture of $slug: ${e.message ?: e}", e)
            }
            if (response.status == 403 || response.status == 451 || response.status == 429) {
                throw SourceException.Blocked("$displayName refused the page of $slug (HTTP ${response.status})")
            }
            if (response.status != 200) continue
            pageFound = true
            pictureIn(response.body)?.let { return it }
        }
        if (!pageFound) throw SourceException.NotAvailable("No profile page found for $slug")
        return null
    }

    /**
     * Shorties, the site's feed of upright videos: the API doesn't list them, but the Shorties page
     * carries its first few in the page itself. Each visit may bring others, so the page is read a
     * few times, while it does, for a fuller row.
     */
    override fun shortsFeed(): List<VideoStub> {
        val found = LinkedHashMap<String, VideoStub>()
        for (visit in 1..SHORTIES_VISITS) {
            waitForTurn()
            val response = try {
                http.get(URI("$SITE/shorties"))
            } catch (e: java.io.IOException) {
                if (found.isNotEmpty()) break
                throw SourceException("Couldn't reach $displayName for its Shorties: ${e.message ?: e}", e)
            }
            if (response.status == 403 || response.status == 451 || response.status == 429) {
                if (found.isNotEmpty()) break
                throw SourceException.Blocked("$displayName refused its Shorties page (HTTP ${response.status})")
            }
            val shorties = if (response.status == 200) shortiesIn(response.body) else emptyList()
            if (shorties.isEmpty() && found.isEmpty()) {
                throw SourceException.NotAvailable("$displayName's Shorties page didn't list any Shorties (HTTP ${response.status})")
            }
            val before = found.size
            for (shortie in shorties) {
                if (found.putIfAbsent(shortie.stub.id.id, shortie.stub) == null) {
                    shortie.picture?.let { portraits[shortie.stub.id.id] = it to clock() }
                }
            }
            if (found.size == before || found.size >= MAX_SHORTIES) break
        }
        return found.values.take(MAX_SHORTIES)
    }

    /** The upright picture the Shorties page showed for it, while its link is fresh. */
    override fun portraitThumbnailUrl(id: PlatformId): String? =
        portraits[id.id]?.takeIf { id.platform == platform && it.second > clock() - THUMB_MAX_AGE }?.first

    /** The site's own embed player: the officially permitted way to show its videos elsewhere. */
    override fun playback(id: PlatformId): Playback? =
        if (id.platform != platform) null else Playback(embedUrl = "$SITE/embed/${URLEncoder.encode(id.id, Charsets.UTF_8)}")

    override fun watchUrl(id: PlatformId): String {
        require(id.platform == platform) { "Not a $displayName id: $id" }
        return "$SITE/view_video.php?viewkey=${URLEncoder.encode(id.id, Charsets.UTF_8)}"
    }

    override fun thumbnailUrl(id: PlatformId, large: Boolean, fresh: Boolean): String? = thumbnailUrls(id, large, fresh).firstOrNull()

    /**
     * The images seen most recently in a search or lookup, or a fresh lookup when they are old or
     * were never seen (results reused from the search cache carry none). There is only one size.
     */
    override fun thumbnailUrls(id: PlatformId, large: Boolean, fresh: Boolean): List<String> {
        if (id.platform != platform || large) return emptyList()
        if (!fresh) thumbs[id.id]?.takeIf { it.at > clock() - THUMB_MAX_AGE }?.let { return it.urls }
        // A long list asks for many at once, and the site may ask Forage to slow down: back off and try again.
        var wait = Duration.ofSeconds(3)
        repeat(LOOKUP_ATTEMPTS) { attempt ->
            try {
                video(id)
                return thumbs[id.id]?.urls.orEmpty()
            } catch (e: SourceException.Blocked) {
                if (attempt < LOOKUP_ATTEMPTS - 1) sleep(wait)
                wait = wait.multipliedBy(2)
            } catch (e: SourceException) {
                return emptyList()
            }
        }
        return emptyList()
    }

    override fun parseLink(text: String): PlatformId? = Companion.parseLink(text)

    /** The frames from the last search or lookup if recent, otherwise from a lookup. */
    override fun previewFrames(id: PlatformId): List<String> {
        if (id.platform != platform) return emptyList()
        thumbs[id.id]?.takeIf { it.at > clock() - THUMB_MAX_AGE && it.frames.isNotEmpty() }?.let { return it.frames }
        return runCatching { video(id) }.map { thumbs[id.id]?.frames.orEmpty() }.getOrDefault(emptyList())
    }

    private fun parse(video: JsonObject): VideoMetadata? {
        val key = video.string("url")?.let(::viewkey) ?: return null
        val tags = video.names("tags", "tag_name")
        val categories = video.names("categories", "category")
        val performers = video.names("pornstars", "pornstar_name")
        val frames = (video["thumbs"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.string("src") }
            .filter { it.startsWith("https://") }
        val images = (listOfNotNull(video.string("default_thumb"), video.string("thumb")) + frames)
            .filter { it.startsWith("https://") }.distinct()
        val thumb = images.firstOrNull()
        if (images.isNotEmpty()) thumbs[key] = Thumb(images, clock(), frames)
        return VideoMetadata(
            id = PlatformId(platform, key),
            title = unescape(video.string("title").orEmpty()).ifBlank { "(no title)" },
            description = "",
            // Categories describe a video as much as its tags do.
            tags = (categories + tags).distinctBy { it.lowercase() },
            durationSeconds = video.string("duration")?.let(::parseDuration),
            // The API names no uploader; the performers are the closest thing to a creator.
            channel = null,
            channelName = performers.take(MAX_NAMED_PERFORMERS).joinToString(", ").ifEmpty { null },
            language = null,
            thumbnailUrl = thumb,
            uploadedAt = video.string("publish_date")?.let(::parseDate) ?: thumb?.let(::uploadDateFromImage),
            isShort = false,
            extra = buildMap {
                if (performers.isNotEmpty()) put("performers", performers.joinToString(", "))
                if (categories.isNotEmpty()) put("categories", categories.joinToString(", "))
                video.string("views")?.let { put("viewCount", it) }
                video.string("rating")?.let { put("rating", it) }
            },
        )
    }

    private fun request(what: String, endpoint: String, vararg params: Pair<String, String>): JsonObject {
        val query = params.joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, Charsets.UTF_8)}" }
        val uri = URI("$SITE/webmasters/$endpoint?$query")
        waitForTurn()
        val response = try {
            http.get(uri)
        } catch (e: java.io.IOException) {
            throw SourceException("Couldn't reach $displayName for $what: ${e.message ?: e}", e)
        }
        when (response.status) {
            200 -> {}
            403, 451 -> throw SourceException.Blocked(
                "$displayName refused $what (HTTP ${response.status}). The site blocks some regions over age-verification laws; " +
                    "if it opens in your browser, try again later",
            )
            429 -> throw SourceException.Blocked("$displayName asked Forage to slow down ($what)")
            else -> throw SourceException("$displayName answered $what with HTTP ${response.status}")
        }
        val body = response.body.trimStart()
        if (!body.startsWith("{")) {
            throw SourceException.Blocked(
                "$displayName answered $what with a web page instead of data. Where the site requires age verification, " +
                    "it shows that page to programs like Forage too",
            )
        }
        return try {
            Json.parseToJsonElement(body) as JsonObject
        } catch (e: Exception) {
            throw SourceException("$displayName sent an answer to $what that Forage can't read", e)
        }
    }

    private fun waitForTurn() = synchronized(gate) {
        lastRequest?.let { last ->
            val wait = Duration.between(clock(), last + pause)
            if (!wait.isNegative && !wait.isZero) sleep(wait)
        }
        lastRequest = clock()
    }

    private fun isNotFound(json: JsonObject): Boolean {
        val message = json.string("message")?.lowercase() ?: return false
        return NOT_FOUND.any { it in message }
    }

    private fun apiError(json: JsonObject, what: String, notFoundIsGone: Boolean): SourceException {
        val message = json.string("message") ?: "no data"
        return if (notFoundIsGone && isNotFound(json)) SourceException.NotAvailable("Not available: $what ($message)")
        else SourceException("$displayName couldn't answer $what: $message")
    }

    companion object {
        const val PLATFORM = "pornhub"

        private val OG_IMAGE = Regex("""<meta[^>]+property=["']og:image["'][^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
        private val OG_IMAGE_REVERSED = Regex("""<meta[^>]+content=["']([^"']+)["'][^>]+property=["']og:image["']""", RegexOption.IGNORE_CASE)
        private val AVATAR = Regex("""<img[^>]+id=["']getAvatar["'][^>]+src=["']([^"']+)["']""", RegexOption.IGNORE_CASE)

        /** The picture a profile page shows of its performer, if any: an https image address. */
        internal fun pictureIn(html: String): String? =
            sequenceOf(OG_IMAGE, OG_IMAGE_REVERSED, AVATAR)
                .mapNotNull { it.find(html)?.groupValues?.get(1)?.replace("&amp;", "&") }
                .firstOrNull { it.startsWith("https://") }

        private val PROFILE_LINK = Regex("""pornhub\.com/(pornstar|model|channels)/([A-Za-z0-9_-]+)""", RegexOption.IGNORE_CASE)

        /** A performer's feed stops looking once it has this many videos. */
        private const val ENOUGH_UPLOADS = 20

        /** How many pages of a name search by relevance a performer's feed may look through. */
        private const val RELEVANCE_PAGES = 2

        /** A performer's page goes this many pages deep at most (each has up to 30 or so). */
        private const val MAX_PERFORMER_PAGES = 100

        /**
         * A performer as something to follow: the site has no ids for them in its API, only names,
         * and its performer pages are named after them ("pornstar/first-last").
         */
        fun performerId(name: String): PlatformId =
            PlatformId(PLATFORM, "pornstar/" + name.trim().lowercase(java.util.Locale.ROOT).replace(Regex("[^\\p{L}\\p{N}]+"), "-").trim('-'))

        private const val SITE = "https://www.pornhub.com"
        private val THUMB_MAX_AGE = Duration.ofHours(6)
        private const val MAX_NAMED_PERFORMERS = 2
        private const val LOOKUP_ATTEMPTS = 3

        /** A Shorties row has at most this many, from at most this many visits to the page. */
        private const val MAX_SHORTIES = 15
        private const val SHORTIES_VISITS = 3
        private val VIEWKEY = Regex("[A-Za-z0-9]{6,40}")
        private val NOT_FOUND = listOf("no video", "not found", "no such", "removed", "deleted", "inactive")
        private val DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

        /** `view_video.php?viewkey=…`, `/embed/…` and `/shorties/…` links on the site's domains, or `pornhub:<viewkey>`. */
        fun parseLink(text: String): PlatformId? {
            val t = text.trim()
            if (t.startsWith("$PLATFORM:")) return t.removePrefix("$PLATFORM:").takeIf(VIEWKEY::matches)?.let { PlatformId(PLATFORM, it) }
            val uri = runCatching { URI(t) }.getOrNull() ?: return null
            val host = uri.host?.lowercase() ?: return null
            if (!(host == "pornhub.com" || host.endsWith(".pornhub.com") || host == "pornhub.org" || host.endsWith(".pornhub.org"))) return null
            return viewkey(t)?.let { PlatformId(PLATFORM, it) }
        }

        private fun viewkey(url: String): String? {
            val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return null
            val path = uri.path.orEmpty()
            val raw = when {
                path.startsWith("/embed/") -> path.removePrefix("/embed/").substringBefore('/')
                // Shorties (the site's upright feed) are ordinary videos under their own address.
                path.startsWith("/shorties/") -> path.removePrefix("/shorties/").substringBefore('/')
                else -> uri.rawQuery.orEmpty().split('&')
                    .firstOrNull { it.startsWith("viewkey=") }
                    ?.substringAfter('=')
                    ?.let { URLDecoder.decode(it, Charsets.UTF_8) }
            }
            return raw?.takeIf(VIEWKEY::matches)
        }

        /** One Shortie as its page lists it: the video, and its upright picture. */
        internal data class Shortie(val stub: VideoStub, val picture: String?)

        /**
         * The Shorties a Shorties page lists: the page's script holds them as JSON
         * (`JSON_SHORTIES = …([{"vkey": …}, …], …)`), each with its viewkey, title, uploader, length,
         * upright picture and stream sizes. Ones whose streams are wider than tall are left out.
         */
        internal fun shortiesIn(html: String): List<Shortie> {
            val name = html.indexOf("JSON_SHORTIES")
            if (name < 0) return emptyList()
            val start = html.indexOf('[', name).takeIf { it >= 0 && it - name < 80 } ?: return emptyList()
            val end = closingBracket(html, start) ?: return emptyList()
            val list = runCatching { Json.parseToJsonElement(html.substring(start, end + 1)) }.getOrNull() as? JsonArray
                ?: return emptyList()
            return list.mapNotNull { item ->
                val video = item as? JsonObject ?: return@mapNotNull null
                val key = video.string("vkey")?.takeIf(VIEWKEY::matches) ?: return@mapNotNull null
                val sizes = (video["mediaDefinitions"] as? JsonArray).orEmpty().mapNotNull { def ->
                    val d = def as? JsonObject ?: return@mapNotNull null
                    val w = d.string("width")?.toIntOrNull() ?: return@mapNotNull null
                    val h = d.string("height")?.toIntOrNull() ?: return@mapNotNull null
                    w to h
                }
                if (sizes.isNotEmpty() && sizes.none { (w, h) -> h > w }) return@mapNotNull null
                val length = ((video["trackingTimeWatched"] as? JsonObject)?.string("video_duration"))?.toLongOrNull()?.takeIf { it > 0 }
                val picture = video.string("imageUrl")?.takeIf { it.startsWith("https://") }
                Shortie(
                    VideoStub(
                        id = PlatformId(PLATFORM, key),
                        title = unescape(video.string("videoTitle").orEmpty()).ifBlank { "(no title)" },
                        channel = null,
                        channelName = video.string("name")?.let(::unescape)?.ifBlank { null },
                        durationSeconds = length,
                        isShort = true,
                        uploadedAt = picture?.let(::uploadDateFromImage),
                    ),
                    picture,
                )
            }.distinctBy { it.stub.id }
        }

        /** Where the JSON array or object opening at [open] closes, skipping what's inside strings. */
        private fun closingBracket(text: String, open: Int): Int? {
            var depth = 0
            var inString = false
            var i = open
            while (i < text.length) {
                val c = text[i]
                if (inString) {
                    if (c == '\\') i++ else if (c == '"') inString = false
                } else when (c) {
                    '"' -> inString = true
                    '[', '{' -> depth++
                    ']', '}' -> if (--depth == 0) return i
                }
                i++
            }
            return null
        }

        /** "10:30" or "1:02:03". */
        internal fun parseDuration(text: String): Long? {
            val parts = text.trim().split(':').map { it.toLongOrNull() ?: return null }
            if (parts.isEmpty() || parts.size > 3) return null
            return parts.fold(0L) { total, part -> total * 60 + part }.takeIf { it > 0 }
        }

        private val FRAME_NUMBER = Regex("""\)(\d{1,2})\.jpg$""")

        /**
         * The video's numbered frames worked out from one of its image addresses, which differ only in
         * the number before `.jpg` (`…)(mh=…)12.jpg`); empty when the address isn't numbered.
         */
        fun framesFromImage(url: String, count: Int = 16): List<String> {
            val path = url.substringBefore('?')
            val match = FRAME_NUMBER.find(path) ?: return emptyList()
            val number = match.groups[1]!!.range
            return (1..count).map { url.replaceRange(number, it.toString()) }
        }

        private val IMAGE_DATE = Regex("""/videos/(\d{4})(\d{2})/(\d{2})/""")

        /**
         * The day a video was processed, from its image address (`…/videos/202510/05/…`): the upload
         * date, give or take a day, for sources that don't state one (the embed dump).
         */
        fun uploadDateFromImage(url: String): Instant? {
            val (year, month, day) = IMAGE_DATE.find(url)?.destructured ?: return null
            return runCatching { java.time.LocalDate.of(year.toInt(), month.toInt(), day.toInt()).atStartOfDay(ZoneOffset.UTC).toInstant() }
                .getOrNull()?.takeIf { it.atZone(ZoneOffset.UTC).year >= 2005 }
        }

        /** "2025-11-03 08:24:34"; the API doesn't say which time zone, so it's read as UTC. */
        internal fun parseDate(text: String): Instant? =
            runCatching { LocalDateTime.parse(text.trim(), DATE).toInstant(ZoneOffset.UTC) }.getOrNull()

        private val ENTITIES = mapOf("&amp;" to "&", "&quot;" to "\"", "&#39;" to "'", "&#039;" to "'", "&lt;" to "<", "&gt;" to ">")

        private fun unescape(text: String): String = ENTITIES.entries.fold(text) { s, (from, to) -> s.replace(from, to) }.trim()

        private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

        private fun JsonObject.names(list: String, field: String): List<String> =
            (this[list] as? JsonArray).orEmpty().mapNotNull { item: JsonElement ->
                (item as? JsonObject)?.string(field)?.let(::unescape)?.takeIf { it.isNotBlank() }
            }
    }
}
