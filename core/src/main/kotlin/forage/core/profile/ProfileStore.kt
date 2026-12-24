package forage.core.profile

import forage.core.PlatformId
import forage.core.db.ForageDatabase
import forage.core.db.Pick as PickRow
import java.time.Instant

/** A profile's decision about a video. Videos without one are neither liked nor rejected. */
enum class VideoState(val stored: String) {
    /** Liked: part of the profile's taste, which recommendations come from. */
    LIKED("liked"),

    /** "Not interested": never suggested, and steers recommendations away from similar videos. */
    NOT_INTERESTED("not_interested");

    companion object {
        fun of(stored: String): VideoState? = entries.firstOrNull { it.stored == stored }
    }
}

/**
 * A profile: a taste, with its own likes, "not interested", topics and picks (the library is
 * shared). [DEFAULT][ProfileStore.DEFAULT] is "Everything", which holds every like.
 */
data class ProfileRef(val id: Long, val name: String, val emoji: String? = null) {
    /** Everything: the first profile, holding every like of every taste. */
    val isEverything: Boolean get() = name == ProfileStore.DEFAULT

    /** How it's called on screen: "Everything" for the first one, else its name. */
    val shownName: String get() = if (isEverything) ProfileStore.EVERYTHING else name

    /** Its emoji and name, as chips and menus show it. */
    val label: String get() = listOfNotNull(emoji?.takeIf { it.isNotBlank() }, shownName).joinToString(" ")

    /** The same profile, however its name or emoji changed. */
    fun same(other: ProfileRef?): Boolean = other != null && other.id == id
}

data class ProfileEntry(
    val video: PlatformId,
    val state: VideoState,
    val weight: Float,
    val source: String,
    /** When the video was liked or turned down. */
    val changedAt: Instant? = null,
)

/** One recommendation of the latest Discover batch, as stored for the feedback buttons. */
data class StoredPick(
    val position: Int,
    val video: PlatformId,
    val title: String,
    val channel: PlatformId?,
    val channelName: String?,
    val score: Float,
    val reason: String,
    val foundVia: String,
    val exploration: Boolean,
    val durationSeconds: Long? = null,
    val uploadedAt: Instant? = null,
)

/** The taste profiles of a vault. Profiles share the vault's library but never each other's decisions. */
class ProfileStore(private val db: ForageDatabase, private val clock: () -> Instant = Instant::now) {
    private val queries = db.libraryQueries

    /** The profile called [name], created on first use. */
    fun profile(name: String = DEFAULT): ProfileRef {
        queries.selectProfileByName(name).executeAsOneOrNull()?.let { return ProfileRef(it.id, it.name, it.emoji) }
        queries.insertProfile(name, clock().epochSecond)
        return queries.selectProfileByName(name).executeAsOne().let { ProfileRef(it.id, it.name, it.emoji) }
    }

    fun profiles(): List<ProfileRef> = queries.selectProfiles().executeAsList().map { ProfileRef(it.id, it.name, it.emoji) }

    /** The profile called [name] if it exists; never creates one. */
    fun find(name: String): ProfileRef? = queries.selectProfileByName(name).executeAsOneOrNull()?.let { ProfileRef(it.id, it.name, it.emoji) }

    /** Renames a taste (not Everything, which other devices know by its name); its likes go along. */
    fun rename(profile: ProfileRef, name: String): ProfileRef {
        require(!profile.isEverything) { "Everything keeps its name" }
        queries.renameProfile(name, profile.id)
        return profile.copy(name = name)
    }

    fun setEmoji(profile: ProfileRef, emoji: String?): ProfileRef {
        val clean = emoji?.trim()?.takeIf { it.isNotEmpty() }
        queries.setProfileEmoji(clean, profile.id)
        return profile.copy(emoji = clean)
    }

    /**
     * A new taste called [name] holding [likes] (a topic's videos, say): they stay liked in
     * Everything too. Returns the taste.
     */
    fun createWith(name: String, emoji: String?, likes: Collection<PlatformId>): ProfileRef {
        val created = setEmoji(profile(name), emoji)
        mark(created, likes, VideoState.LIKED)
        return created
    }

    /**
     * Deletes a profile with its decisions, picks and topic preferences. The vault's library,
     * watch history and watch-later queue are shared and stay.
     */
    fun delete(profile: ProfileRef) {
        queries.transaction {
            queries.deleteProfileVideos(profile.id)
            queries.deletePicks(profile.id)
            db.topicQueries.deleteTopicPreferencesOfProfile(profile.id)
            queries.deleteProfile(profile.id)
        }
    }

    /**
     * Sets the state of [videos] in [profile]; null clears the decision. A like in a taste is a like
     * in Everything too, which holds every like (taking a like back in a taste leaves Everything's).
     */
    fun mark(profile: ProfileRef, videos: Collection<PlatformId>, state: VideoState?, weight: Float = 1f, source: String = MANUAL) {
        val now = clock().epochSecond
        val everything = if (state == VideoState.LIKED && !profile.isEverything) find(DEFAULT) else null
        queries.transaction {
            for (video in videos) {
                if (state == null) queries.deleteProfileVideo(profile.id, video.toString())
                else queries.upsertProfileVideo(profile.id, video.toString(), state.stored, weight.toDouble(), source, now)
                if (everything != null) queries.upsertProfileVideo(everything.id, video.toString(), state!!.stored, weight.toDouble(), source, now)
            }
        }
    }

    fun entries(profile: ProfileRef, state: VideoState? = null): List<ProfileEntry> =
        queries.selectProfileVideos(profile.id).executeAsList()
            .mapNotNull { row -> VideoState.of(row.state)?.let { ProfileEntry(PlatformId.parse(row.video_id), it, row.weight.toFloat(), row.source, Instant.ofEpochSecond(row.changed_at)) } }
            .filter { state == null || it.state == state }

    // Feedback on a recommendation (SPEC, Feedback).

    /** Like on a recommendation: the same as a like anywhere else. */
    fun like(profile: ProfileRef, video: PlatformId) =
        mark(profile, listOf(video), VideoState.LIKED, source = DISCOVER)

    /** "Not interested": becomes a negative example. */
    fun notInterested(profile: ProfileRef, video: PlatformId) =
        mark(profile, listOf(video), VideoState.NOT_INTERESTED, source = DISCOVER)

    /** Replaces the stored Discover batch of [profile]. */
    fun savePicks(profile: ProfileRef, picks: List<StoredPick>) {
        val now = clock().epochSecond
        queries.transaction {
            queries.deletePicks(profile.id)
            for (p in picks) {
                queries.insertPick(
                    PickRow(
                        profile.id, p.position.toLong(), p.video.toString(), p.title, p.channel?.toString(), p.channelName,
                        p.score.toDouble(), p.reason, p.foundVia, p.exploration, now,
                        p.durationSeconds, p.uploadedAt?.epochSecond,
                    )
                )
            }
        }
    }

    fun picks(profile: ProfileRef): List<StoredPick> = queries.selectPicks(profile.id).executeAsList().map {
        StoredPick(
            it.position.toInt(), PlatformId.parse(it.video_id), it.title, it.channel_id?.let(PlatformId::parse), it.channel_name,
            it.score.toFloat(), it.reason, it.found_via, it.exploration,
            it.duration_seconds, it.uploaded_at?.let(Instant::ofEpochSecond),
        )
    }

    companion object {
        const val DEFAULT = "Default"

        /** What [DEFAULT] is called on screen: it holds every like of every taste. */
        const val EVERYTHING = "Everything"
        const val MANUAL = "manual"
        const val DISCOVER = "discover"
    }
}
