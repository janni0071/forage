package forage.core.library

import forage.core.PlatformId
import forage.core.db.ForageDatabase
import forage.core.importer.Subscription
import forage.core.importer.TakeoutData
import forage.core.importer.TakeoutFolder
import forage.core.source.ChannelFeed
import forage.core.source.VideoStub
import forage.core.importer.WatchEvent
import java.time.Instant

data class ImportSummary(val watchEvents: Int, val playlists: Map<String, Int>, val subscriptions: Int, val positions: Int = 0)

/** What the library knows about a video without any metadata fetch. */
data class LibraryVideo(
    val id: PlatformId,
    val title: String?,
    val channel: PlatformId?,
    val channelName: String?,
    val isShort: Boolean,
    val durationSeconds: Long? = null,
    val uploadedAt: Instant? = null,
)

/** Where a video appears in the library: the history, playlists and the watch-later queue. */
data class VideoInLibrary(
    val watchCount: Int = 0,
    val lastWatched: Instant? = null,
    val playlists: List<String> = emptyList(),
    val savedForLater: Boolean = false,
)

/** Someone followed: a channel, or a performer on platforms without channels. */
data class FollowedChannel(
    val channel: PlatformId,
    val name: String?,
    val avatarUrl: String? = null,
    val checkedAt: Instant? = null,
    val seenAt: Instant? = null,
    /** Why the platform no longer has them, if it doesn't. */
    val gone: String? = null,
    /** When they were followed (imported ones: when imported). */
    val followedAt: Instant? = null,
    /** A notification when they upload. */
    val bell: Boolean = false,
)

/** One upload of someone followed, and whether it came after their uploads were last seen. */
data class Upload(val video: VideoStub, val foundAt: Instant, val isNew: Boolean)

/** A video in the watch-later queue and when it was saved. */
data class SavedVideo(val id: PlatformId, val savedAt: Instant)

/**
 * The vault's library: watch history, imported playlists, subscriptions and the watch-later queue.
 * Shared by every profile in the vault. Importing never touches a profile (SPEC: every import
 * lands videos as watched, not in profile).
 */
class LibraryStore(db: ForageDatabase, private val clock: () -> Instant = Instant::now) {
    private val queries = db.libraryQueries

    /** Adds a Takeout export. Importing the same or an overlapping export again adds nothing twice. */
    fun importTakeout(data: TakeoutData): ImportSummary {
        val now = clock().epochSecond
        var positions = 0
        queries.transaction {
            for (v in data.videos) remember(v.id, v.title, v.channel, v.channelName, v.isShort, v.durationSeconds, v.uploadedAt)
            for (e in data.history.events) {
                remember(e.video, e.title, e.channel, e.channelName, e.isShort)
                queries.insertWatchEvent(e.video.toString(), e.watchedAt?.epochSecond ?: 0)
            }
            for ((playlist, entries) in data.playlists) {
                // YouTube's Watch later is the queue, not a playlist of its own.
                if (playlist in TakeoutFolder.WATCH_LATER) {
                    for (entry in entries) {
                        remember(entry.video, entry.title, entry.channel, entry.channelName, durationSeconds = entry.durationSeconds)
                        queries.insertWatchLater(entry.video.toString(), entry.addedAt?.epochSecond ?: now)
                    }
                    continue
                }
                queries.insertPlaylist(playlist, entries.mapNotNull { it.addedAt?.epochSecond }.minOrNull() ?: now)
                for (entry in entries) {
                    remember(entry.video, entry.title, entry.channel, entry.channelName, durationSeconds = entry.durationSeconds)
                    queries.upsertPlaylistItem(playlist, entry.video.toString(), entry.addedAt?.epochSecond)
                }
            }
            for (s in data.subscriptions) {
                queries.insertSubscription(s.channel.toString(), now)
                queries.updateSubscription(s.name, s.channel.toString())
            }
            // Where you left off, kept as Forage's own player keeps it: from 10 seconds in, and as
            // watched to the end once it's (nearly) played through. A position needs the video's length.
            for ((id, seconds) in data.positions) {
                val duration = video(id)?.durationSeconds?.takeIf { it > 0 } ?: continue
                if (seconds < 10) continue
                savePlaybackPosition(id, if (PlaybackPosition.nearEnd(seconds, duration)) PlaybackPosition.finished(duration) else PlaybackPosition(seconds, duration))
                positions++
            }
        }
        return ImportSummary(data.history.events.size, data.playlists.mapValues { it.value.size }, data.subscriptions.size, positions)
    }

    /** Makes a video known, keeping whatever details were known before where the new ones are missing. */
    fun remember(
        id: PlatformId,
        title: String? = null,
        channel: PlatformId? = null,
        channelName: String? = null,
        isShort: Boolean = false,
        durationSeconds: Long? = null,
        uploadedAt: Instant? = null,
    ) {
        queries.insertLibraryVideo(id.toString(), clock().epochSecond)
        queries.updateLibraryVideo(title, channel?.toString(), channelName, isShort, durationSeconds, uploadedAt?.epochSecond, id.toString())
    }

    fun video(id: PlatformId): LibraryVideo? = queries.selectLibraryVideo(id.toString()).executeAsOneOrNull()
        ?.let {
            LibraryVideo(
                PlatformId.parse(it.id), it.title, it.channel_id?.let(PlatformId::parse), it.channel_name, it.is_short,
                it.duration_seconds, it.uploaded_at?.let(Instant::ofEpochSecond),
            )
        }

    /**
     * The watch history as events, or with [playlist] the videos of that playlist, where "watched
     * at" stands in for "added at" so the same date filters work on both.
     */
    fun events(playlist: String? = null): List<WatchEvent> {
        val known = queries.selectLibraryVideos().executeAsList().associateBy { it.id }
        fun event(videoId: String, at: Long?): WatchEvent {
            val v = known[videoId]
            return WatchEvent(
                video = PlatformId.parse(videoId),
                title = v?.title,
                channel = v?.channel_id?.let(PlatformId::parse),
                channelName = v?.channel_name,
                watchedAt = at?.takeIf { it > 0 }?.let(Instant::ofEpochSecond),
                isShort = v?.is_short ?: false,
            )
        }
        return if (playlist == null) queries.selectWatchEvents().executeAsList().map { event(it.video_id, it.watched_at) }
        else queries.selectPlaylistItems(playlist).executeAsList().map { event(it.video_id, it.added_at) }
    }

    /** Puts a playlist's videos in the order of [videos]; ones it doesn't name keep their places after them. */
    fun reorderPlaylist(name: String, videos: List<PlatformId>) = queries.transaction {
        val rest = queries.selectPlaylistItemsInOrder(name).executeAsList().map { it.video_id }.filter { id -> videos.none { it.toString() == id } }
        (videos.map { it.toString() } + rest).forEachIndexed { i, id -> queries.setPlaylistItemPosition(i.toLong(), name, id) }
    }

    /** Each playlist's first video, for its cover. */
    fun playlistCovers(): Map<String, PlatformId> =
        queries.selectPlaylistCovers().executeAsList().associate { it.playlist to PlatformId.parse(it.video_id) }

    /** A playlist's videos with when each was added, where known, in the playlist's own order. */
    fun playlistItems(name: String): List<Pair<PlatformId, Instant?>> =
        queries.selectPlaylistItemsInOrder(name).executeAsList()
            .map { PlatformId.parse(it.video_id) to it.added_at?.let(Instant::ofEpochSecond) }

    /** Playlist names with their number of videos, the newest playlist first. */
    fun playlists(): Map<String, Long> = queries.selectPlaylists().executeAsList().associate { it.name to it.videos }

    /** Makes an empty playlist; false when one by that name exists already. */
    fun createPlaylist(name: String): Boolean {
        if (name in playlists()) return false
        queries.insertPlaylist(name, clock().epochSecond)
        return true
    }

    /** Renames a playlist; false when [new] is taken. */
    fun renamePlaylist(old: String, new: String): Boolean {
        if (old == new) return true
        if (new in playlists()) return false
        queries.transaction {
            queries.renamePlaylist(new, old)
            queries.renamePlaylistItems(new, old)
        }
        return true
    }

    /** Deletes a playlist. Its videos stay in the library and keep their likes. */
    fun deletePlaylist(name: String) = queries.transaction {
        queries.deletePlaylistItems(name)
        queries.deletePlaylist(name)
    }

    /** Adds videos to a playlist, creating it if needed. Returns how many weren't in it yet. */
    fun addToPlaylist(name: String, videos: Collection<PlatformId>): Int {
        val now = clock().epochSecond
        var added = 0
        queries.transaction {
            queries.insertPlaylist(name, now)
            val present = queries.selectPlaylistItems(name).executeAsList().mapTo(HashSet()) { it.video_id }
            for (v in videos) {
                remember(v)
                if (v.toString() !in present) added++
                queries.insertPlaylistItem(name, v.toString(), now)
            }
        }
        return added
    }

    fun removeFromPlaylist(name: String, videos: Collection<PlatformId>) = queries.transaction {
        videos.forEach { queries.deletePlaylistItem(name, it.toString()) }
    }

    /** Records that a video was opened from Forage, for the history. */
    fun recordWatch(id: PlatformId) {
        queries.transaction {
            remember(id)
            queries.insertWatchEvent(id.toString(), clock().epochSecond)
        }
    }

    /** Takes videos out of the history (and forgets where they were left off). They may be recommended again afterwards. */
    fun forget(videos: Collection<PlatformId>) = queries.transaction {
        videos.forEach {
            queries.deleteWatchEventsOfVideo(it.toString())
            queries.deletePlaybackPosition(it.toString())
        }
    }

    /** Empties the history, imported entries included, and where videos were left off. */
    fun clearHistory() = queries.transaction {
        queries.deleteWatchEvents()
        queries.deletePlaybackPositions()
    }

    /** Where each video was left off in Forage's own player: seconds in, out of how many. */
    fun playbackPositions(): Map<PlatformId, PlaybackPosition> =
        queries.selectPlaybackPositions().executeAsList().associate {
            PlatformId.parse(it.video_id) to PlaybackPosition(it.position_seconds, it.duration_seconds)
        }

    fun savePlaybackPosition(id: PlatformId, position: PlaybackPosition) =
        queries.upsertPlaybackPosition(id.toString(), position.seconds, position.duration, clock().epochSecond)

    fun clearPlaybackPosition(id: PlatformId) = queries.deletePlaybackPosition(id.toString())

    /** When each video was first watched or saved, where the import said so. */
    fun firstSeen(): Map<PlatformId, Instant> {
        val result = HashMap<PlatformId, Instant>()
        fun seen(id: String, at: Long?) {
            if (at != null && at > 0) result.merge(PlatformId.parse(id), Instant.ofEpochSecond(at)) { a, b -> minOf(a, b) }
        }
        queries.selectWatchEvents().executeAsList().forEach { seen(it.video_id, it.watched_at) }
        playlists().keys.forEach { p -> queries.selectPlaylistItems(p).executeAsList().forEach { seen(it.video_id, it.added_at) } }
        return result
    }

    /** Everything watched or saved: never to be recommended, whatever the profile. */
    fun knownVideoIds(): Set<PlatformId> = queries.selectKnownVideoIds().executeAsList().map(PlatformId::parse).toSet()

    /** Follows a channel, as a subscription would; following it again only updates the name. */
    fun follow(channel: PlatformId, name: String?) = queries.transaction {
        queries.insertSubscription(channel.toString(), clock().epochSecond)
        queries.updateSubscription(name, channel.toString())
    }

    /** Stops following a channel, and forgets the uploads found for it. */
    fun unfollow(channel: PlatformId) = queries.transaction {
        queries.deleteSubscription(channel.toString())
        queries.deleteSubscriptionVideos(channel.toString())
    }

    /** Everyone followed, with their pictures and when they were last checked, by name. */
    fun following(): List<FollowedChannel> = queries.selectSubscriptions().executeAsList().map {
        FollowedChannel(
            PlatformId.parse(it.channel_id), it.name, it.avatar_url,
            it.checked_at?.let(Instant::ofEpochSecond), it.seen_at?.let(Instant::ofEpochSecond), it.gone,
            Instant.ofEpochSecond(it.added_at), it.bell,
        )
    }

    /** Rings a bell for someone followed when they upload, or stops. */
    fun setBell(channel: PlatformId, on: Boolean) = queries.setSubscriptionBell(on, channel.toString())

    /** One of the vault's own preferences (kept inside the vault, so encrypted with a private one). */
    fun preference(key: String): String? = queries.selectPreference(key).executeAsOneOrNull()

    fun setPreference(key: String, value: String) = queries.setPreference(key, value)

    /** A channel's picture as last looked up: null if never, an empty string if it had none. */
    fun channelPicture(channel: PlatformId): Pair<String?, Instant>? =
        queries.selectChannelPicture(channel.toString()).executeAsOneOrNull()?.let { it.url to Instant.ofEpochSecond(it.checked_at) }

    fun rememberChannelPicture(channel: PlatformId, url: String?) =
        queries.upsertChannelPicture(channel.toString(), url, clock().epochSecond)

    /** Notes that the platform no longer has a channel (removed, terminated), so it isn't asked again soon. */
    fun markGone(channel: PlatformId, reason: String) = queries.markSubscriptionGone(reason, clock().epochSecond, channel.toString())

    /**
     * Stores what a channel's feed listed: new videos join its uploads, known ones are updated,
     * and only the newest [keep] stay. Its first check marks everything found as seen, so a
     * channel's back catalogue doesn't arrive as new. Returns the videos found for the first time
     * (none at the first check), for a notification.
     */
    fun storeFeed(channel: PlatformId, feed: ChannelFeed, keep: Int = 30): List<VideoStub> {
        val now = clock().epochSecond
        return queries.transactionWithResult {
            val firstCheck = queries.selectSubscription(channel.toString()).executeAsOneOrNull()?.checked_at == null
            val known = queries.selectSubscriptionVideoIds(channel.toString()).executeAsList().toHashSet()
            feed.videos.forEachIndexed { i, v ->
                // A second apart in the feed's order, so videos with the same rough date keep it.
                queries.insertSubscriptionVideo(
                    channel.toString(), v.id.toString(), v.title, v.channelName, v.durationSeconds, v.uploadedAt?.epochSecond, now - i,
                )
                queries.updateSubscriptionVideo(v.title, v.channelName, v.durationSeconds, v.uploadedAt?.epochSecond, channel.toString(), v.id.toString())
            }
            // Undated Shorts from before their dates were known counted as uploaded when found.
            queries.deleteUndatedShorts(channel.toString())
            // What the channel lists now stays, however many: dropped and found again, it would count as new.
            queries.pruneSubscriptionVideos(channel.toString(), feed.videos.map { it.id.toString() }, keep.toLong())
            queries.markSubscriptionChecked(now, feed.name, feed.avatarUrl, channel.toString())
            if (firstCheck) emptyList() else feed.videos.filter { it.id.toString() !in known }.distinctBy { it.id }
        }
    }

    /** The latest uploads of everyone followed, newest first. */
    fun uploads(limit: Int = 300): List<Upload> = queries.selectUploads(limit.toLong()).executeAsList().map {
        Upload(
            VideoStub(
                PlatformId.parse(it.video_id), it.title, PlatformId.parse(it.channel_id), it.channel_name ?: it.followed_name,
                it.duration_seconds, isShort = false, uploadedAt = it.uploaded_at?.let(Instant::ofEpochSecond),
            ),
            Instant.ofEpochSecond(it.found_at),
            isNew = it.is_new == true,
        )
    }

    /** Everything found so far counts as seen: the next uploads are the new ones. */
    fun markUploadsSeen() = queries.markSubscriptionsSeen(clock().epochSecond)

    fun follows(channel: PlatformId): Boolean = queries.selectSubscription(channel.toString()).executeAsOneOrNull() != null

    /** Everything the library holds about one video, for its page. */
    fun about(id: PlatformId): VideoInLibrary {
        val watches = queries.selectWatchEventsOfVideo(id.toString()).executeAsList()
        return VideoInLibrary(
            watchCount = watches.size,
            lastWatched = watches.filter { it > 0 }.maxOrNull()?.let(Instant::ofEpochSecond),
            playlists = queries.selectPlaylistsOfVideo(id.toString()).executeAsList(),
            savedForLater = queries.isSavedForLater(id.toString()).executeAsOne() > 0,
        )
    }

    fun subscriptions(): List<Subscription> =
        queries.selectSubscriptions().executeAsList().map { Subscription(PlatformId.parse(it.channel_id), it.name) }

    fun saveForLater(id: PlatformId) = queries.insertWatchLater(id.toString(), clock().epochSecond)

    fun removeFromWatchLater(id: PlatformId) = queries.deleteWatchLater(id.toString())

    /** The watch-later queue, most recently saved first. */
    fun watchLater(): List<PlatformId> = savedForLater().map { it.id }

    /** The queue with the time each video was saved, most recent first. */
    fun savedForLater(): List<SavedVideo> =
        queries.selectWatchLater().executeAsList().map { SavedVideo(PlatformId.parse(it.video_id), Instant.ofEpochSecond(it.added_at)) }

    /**
     * Takes a video off the queue as watched. It joins the watch history, so it stays out of
     * recommendations; watching never changes a profile.
     */
    fun markWatched(id: PlatformId) {
        queries.transaction {
            queries.insertWatchEvent(id.toString(), clock().epochSecond)
            queries.deleteWatchLater(id.toString())
        }
    }

    /** Every video the library knows, the most recently added first. */
    fun allVideos(): List<LibraryVideo> = queries.selectLibraryVideosNewestFirst().executeAsList().map {
        LibraryVideo(
            PlatformId.parse(it.id), it.title, it.channel_id?.let(PlatformId::parse), it.channel_name, it.is_short,
            it.duration_seconds, it.uploaded_at?.let(Instant::ofEpochSecond),
        )
    }

    /** Which of [ids] were already asked about being a Short. */
    fun shortChecked(ids: Collection<PlatformId>): Set<PlatformId> =
        ids.map { it.toString() }.chunked(500).flatMap { queries.selectShortChecked(it).executeAsList() }.mapTo(HashSet(), PlatformId::parse)

    /** Notes what the platform said about [id] being a Short. */
    fun noteShort(id: PlatformId, isShort: Boolean) = queries.upsertShortCheck(id.toString(), isShort, clock().epochSecond)

    /** The videos known to be Shorts. */
    fun shortIds(): Set<PlatformId> = queries.selectShorts().executeAsList().mapTo(HashSet(), PlatformId::parse)

    /** Every video in the history. */
    fun watchedIds(): Set<PlatformId> = queries.selectWatchedIds().executeAsList().mapTo(HashSet(), PlatformId::parse)

    /** How many different videos the history holds. */
    fun watchedVideoCount(): Long = queries.countWatchedVideos().executeAsOne()

    fun counts(): Pair<Long, Long> = queries.countLibraryVideos().executeAsOne() to queries.countWatchEvents().executeAsOne()
}

/** How far into a video it was left off: [seconds] in, out of [duration]. */
data class PlaybackPosition(val seconds: Long, val duration: Long) {
    val fraction: Float get() = if (duration <= 0) 0f else (seconds.toFloat() / duration).coerceIn(0f, 1f)

    /** Watched to the end: kept so its thumbnail shows it was watched, but Play starts from the beginning. */
    val finished: Boolean get() = duration > 0 && seconds >= duration

    companion object {
        /** What's kept for a video watched to the end (or nearly: within 20 seconds, or past 95 %). */
        fun finished(duration: Long) = PlaybackPosition(duration, duration)

        /** Whether [seconds] into a video [duration] long counts as watched to the end. */
        fun nearEnd(seconds: Long, duration: Long) = seconds >= duration - 20 || seconds >= duration * 0.95
    }
}
