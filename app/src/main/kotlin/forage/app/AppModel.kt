package forage.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import forage.core.PlatformId
import forage.core.Platforms
import forage.core.db.ForageDatabase
import forage.core.embedding.Embedder
import forage.core.embedding.EmbeddingStore
import forage.core.importer.AppExports
import forage.core.importer.TakeoutData
import forage.core.importer.TakeoutFolder
import forage.core.language.LanguageDetector
import forage.core.library.PlaybackPosition
import forage.core.backup.Backups
import forage.core.recommend.QuickPicks
import forage.core.backup.Export
import forage.core.backup.WrongPinException
import forage.core.library.LibraryStore
import forage.core.library.VideoInLibrary
import forage.core.library.FollowedChannel
import forage.core.library.Upload
import forage.core.source.VideoDetails
import forage.core.library.WatchHistory
import forage.core.library.WatchedVideo
import forage.core.metadata.FetchOutcome
import forage.core.metadata.MetadataCache
import forage.core.metadata.MetadataFetcher
import forage.core.metadata.SearchCache
import forage.core.profile.ProfileRef
import forage.core.profile.ProfileStore
import forage.core.profile.StoredPick
import forage.core.profile.VideoState
import forage.core.recommend.Cluster
import forage.core.recommend.Discover
import forage.core.recommend.EmptyProfileException
import forage.core.recommend.RankingConfig
import forage.core.recommend.TopicPreference
import forage.core.recommend.TopicStore
import forage.core.source.ExtractorSource
import forage.core.source.SourceException
import forage.core.source.VideoStub
import forage.core.source.Capability
import forage.core.source.CreatorOrder
import forage.core.source.Sources
import forage.source.youtube.YouTubeSource
import forage.core.vault.VaultDamagedException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job as CoroutineJob
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant

/** The four tabs (SPEC, Direction: Layout). */
enum class Screen { HOME, DISCOVER, SUBSCRIPTIONS, LIBRARY }

/** Where in the library tab: its overview, or one of the lists it leads to. */
enum class LibraryView { HUB, LIST, PLAYLISTS, PLAYLIST, LATER, TASTE }

enum class ProfileDialog { NEW, EDIT, DELETE, PRIVATE }

/** The lists the library shows: the profile's likes, the history, each playlist, and what was turned down. */
sealed interface LibrarySource {
    val label: String

    data object Liked : LibrarySource { override val label = "Liked" }
    data object History : LibrarySource { override val label = "History" }
    data class Playlist(val name: String, val size: Long) : LibrarySource { override val label = name }
    data object NotInterested : LibrarySource { override val label = "Not interested" }
    data object All : LibrarySource { override val label = "All videos" }
}

/** Narrows the history or a playlist by what the profile thinks of each video. */
enum class StateFilter(val label: String) {
    ALL("All"), LIKED("Liked"), NEITHER("Not liked"), NOT_INTERESTED("Not interested");

    fun matches(state: VideoState?) = when (this) {
        ALL -> true
        LIKED -> state == VideoState.LIKED
        NEITHER -> state == null
        NOT_INTERESTED -> state == VideoState.NOT_INTERESTED
    }
}

/** How a library list is ordered. "Recent" means liked, watched or added most recently, by list. */
enum class ListSort(val label: String) { RECENT("Recent"), OLDEST("Oldest"), MOST_WATCHED("Most watched"), SHORTEST("Shortest") }

/** The orders each list offers. */
fun LibrarySource.sorts(): List<ListSort> = when (this) {
    LibrarySource.History -> listOf(ListSort.RECENT, ListSort.MOST_WATCHED, ListSort.SHORTEST)
    LibrarySource.All -> listOf(ListSort.RECENT, ListSort.OLDEST, ListSort.SHORTEST)
    else -> listOf(ListSort.RECENT, ListSort.OLDEST, ListSort.SHORTEST)
}

/** The library's dialogs for playlists and the history. */
sealed interface LibraryDialog {
    data class AddToPlaylist(val videos: List<PlatformId>) : LibraryDialog
    data object NewPlaylist : LibraryDialog
    data class RenamePlaylist(val name: String) : LibraryDialog
    data class DeletePlaylist(val name: String) : LibraryDialog
    data object ClearHistory : LibraryDialog
}

data class LibraryRow(
    val id: PlatformId,
    val title: String?,
    val channelName: String?,
    val watchCount: Int,
    val lastSeen: Instant?,
    val durationSeconds: Long?,
    val isShort: Boolean,
    val state: VideoState?,
    val hasMetadata: Boolean,
    /** When the profile liked or turned down the video, if it did. */
    val decidedAt: Instant? = null,
)

enum class Feedback { LIKE, NOT_INTERESTED, SAVED }

/** A video in the watch-later queue, with what the queue shows about it. */
data class LaterItem(
    val id: PlatformId,
    val title: String?,
    val channelName: String?,
    val durationSeconds: Long?,
    val uploadedAt: Instant?,
    val savedAt: Instant,
)

/** How the people you follow are ordered, along the top of the subscriptions and in Manage. */
enum class FollowSort(val label: String) { NAME("Name"), LATEST("Latest upload"), FOLLOWED("Recently followed") }

/** How a playlist is ordered: its own order (which can be changed), or by when added or length. */
enum class PlaylistSort(val label: String, val shortLabel: String) {
    CUSTOM("Your order", "Order"), RECENT("Recently added", "Recent"), SHORTEST("Shortest first", "Shortest"),
}

enum class LaterSort(val label: String, val shortLabel: String) {
    RECENT("Recently saved", "Recent"), OLDEST("Oldest first", "Oldest"), SHORTEST("Shortest first", "Shortest"),
}

data class PickView(val pick: StoredPick, val feedback: Set<Feedback>, val isShort: Boolean = false)

/**
 * A video on its own page. What the screen it was opened from knew about it shows at once; the
 * details (description, tags, related videos) follow from the cache or the platform.
 */
/** A video as the phone's media controls show it: its title, who made it, and its picture. */
data class NowPlaying(val title: String?, val creator: String?, val artwork: String?)

data class VideoPage(
    val id: PlatformId,
    val title: String? = null,
    val channel: PlatformId? = null,
    val channelName: String? = null,
    val durationSeconds: Long? = null,
    val uploadedAt: Instant? = null,
    val details: VideoDetails? = null,
    val loading: Boolean = false,
    /** Why the details couldn't be loaded, if they couldn't. */
    val problem: String? = null,
    /** True when the platform says the video is gone. */
    val gone: Boolean = false,
    val state: VideoState? = null,
    /** Performers you follow whose name is only among the video's tags (amateur models often are). */
    val taggedCreators: List<Creator> = emptyList(),
    /** True while the video plays here, on its page, in Forage's own player. */
    val playing: Boolean = false,
    /** Where this play started: where it was left off last time, or null for the start. */
    val playFrom: Long? = null,
    /** What the player plays, once the platform said; null while it's being asked. */
    val playback: forage.core.source.Playback? = null,
    /** Why it won't play here, if it won't. */
    val playbackProblem: String? = null,
    val inLibrary: VideoInLibrary = VideoInLibrary(),
    /** The picture's shape (width over height), once the player has said; null before. */
    val aspect: Float? = null,
    /** Which of [creators] the library follows. */
    val following: Set<PlatformId> = emptySet(),
) {
    val shownTitle: String? get() = details?.metadata?.title ?: title
    val shownChannel: PlatformId? get() = details?.metadata?.channel ?: channel
    val shownChannelName: String? get() = details?.metadata?.channelName ?: channelName
    val shownDuration: Long? get() = details?.metadata?.durationSeconds ?: durationSeconds
    val shownUploadedAt: Instant? get() = details?.metadata?.uploadedAt ?: uploadedAt

    /**
     * Who the video is by: its channel, or on a platform without channels (the private one) each
     * performer, so they can be followed one by one.
     */
    val creators: List<Creator>
        get() {
            val channel = shownChannel
            val name = shownChannelName
            if (channel != null) return listOf(Creator(channel, name ?: "Channel"))
            val site = Edition.vaultSite
            if (site != null && id.platform == site.platform) {
                // The details list every performer; lists before them carry the first two.
                val performers = (details?.metadata?.extra?.get("performers") ?: name).orEmpty()
                val listed = performers.split(", ").map { it.trim() }.filter { it.isNotEmpty() }.distinct()
                    .map { Creator(site.performerId(it), it) }
                return listed + taggedCreators.filter { t -> listed.none { it.id == t.id } }
            }
            return listOfNotNull(name?.let { Creator(null, it) })
        }
}

/** Someone a video is by; [id] is null where they can't be followed. */
data class Creator(val id: PlatformId?, val name: String)

/**
 * Someone's own page: everything they uploaded, newest first or most watched, a page at a time.
 * Each order keeps what it loaded, so switching back is instant. It covers the [above] video pages
 * that were open when it opened; videos opened from it go on top of it.
 */
data class CreatorPage(
    val channel: PlatformId,
    val name: String,
    val order: CreatorOrder = CreatorOrder.LATEST,
    val lists: Map<CreatorOrder, CreatorList> = emptyMap(),
    val above: Int = 0,
    /** Their picture, if their page brought one. */
    val picture: String? = null,
    /** How many follow them on the platform, and what they say about themselves, where it says. */
    val subscribers: Long? = null,
    val description: String? = null,
    /** True while their playlists show instead of their videos. */
    val showingPlaylists: Boolean = false,
    val playlists: CreatorPlaylistList = CreatorPlaylistList(),
    /** The playlist of theirs open, if one is, and its videos as far as loaded. */
    val playlist: forage.core.source.CreatorPlaylist? = null,
    val playlistVideos: CreatorList = CreatorList(),
) {
    /** The videos on screen: the open playlist's, else the chosen order's. */
    val list: CreatorList get() = if (playlist != null) playlistVideos else lists[order] ?: CreatorList()
}

/** A creator's playlists as far as loaded, as [CreatorList] is for videos. */
data class CreatorPlaylistList(
    val playlists: List<forage.core.source.CreatorPlaylist> = emptyList(),
    val next: Any? = null,
    val end: Boolean = false,
    val loading: Boolean = false,
    val problem: String? = null,
)

/** One order of a creator's videos as far as loaded: [next] finds the page after, null with [end]. */
data class CreatorList(
    val videos: List<VideoStub> = emptyList(),
    val next: Any? = null,
    val end: Boolean = false,
    val loading: Boolean = false,
    val problem: String? = null,
)

/** A long-running task. [total] is null when progress can't be counted. */
data class Job(val label: String, val done: Int = 0, val total: Int? = null, val detail: String = "")

/**
 * Everything the desktop UI shows and does, kept free of Compose UI code so it can be tested
 * and driven headlessly. State lives in snapshot state; work runs on [io].
 */
class AppModel(
    val dataDir: File,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val storage: Storage,
    /** Shared with the private vault's model, so the models load only once. */
    private val models: Models,
    /** What the desktop and Android apps do differently. */
    val platform: Platform,
    /** The private vault also offers the sensitive platform (SPEC, "Sensitive platforms"). */
    private val privateSourceFactory: () -> ExtractorSource = defaultPrivateSources,
    /** Replaceable for tests; created on first use otherwise, since it starts network clients. Last, so tests can pass it as a trailing lambda. */
    private val sourceFactory: () -> ExtractorSource = { YouTubeSource() },
) {
    val db: ForageDatabase = storage.db
    val cache = MetadataCache(db)
    val library = LibraryStore(db)
    val profiles = ProfileStore(db)
    val isPrivate = storage.isPrivate
    val settings = storage.settings

    /** The profile everything on screen belongs to. Profiles share the vault's library but nothing else. */
    var profile by mutableStateOf(
        settings.lastProfile?.let(profiles::find) ?: profiles.profiles().firstOrNull()
            ?: profiles.profile(if (storage.isPrivate) "Private" else ProfileStore.DEFAULT)
    )
        private set

    /** Every profile in this vault with the number of videos in it, for the switcher. */
    var profileList by mutableStateOf<List<Pair<ProfileRef, Int>>>(emptyList())
        private set

    var settingsOpen by mutableStateOf(false)

    /** The part of Settings showing; null for the overview (on a phone; a window always shows one). */
    var settingsPage by mutableStateOf<SettingsPage?>(null)

    /** Opens Settings at [page] (the sync status opens it at Sync). */
    fun openSettings(page: SettingsPage? = null) {
        settingsPage = page
        settingsOpen = true
    }

    /** Takes effect at the next start: the window is created with or without the system frame. */
    var systemTitleBar by mutableStateOf(settings.systemTitleBar)
        private set

    fun useSystemTitleBar(on: Boolean) {
        settings.systemTitleBar = on
        systemTitleBar = on
    }

    /** Where videos open, on platforms that offer a choice; the first usable one until the user picks. */
    var player by mutableStateOf(
        settings.player ?: platform.players.firstOrNull { it != Player.BROWSER && platform.playerProblem(it) == null } ?: Player.BROWSER
    )
        private set

    fun choosePlayer(value: Player) {
        settings.player = value
        player = value
    }

    /** Each player's problem (null when it's ready), as last checked by [checkPlayers]. */
    var playerProblems by mutableStateOf<Map<Player, String?>>(emptyMap())
        private set

    /** What the best player needs installed, and whether it is (the desktop's mpv). */
    var playerParts by mutableStateOf<List<PlayerPart>>(emptyList())
        private set
    var playerSetupStatus by mutableStateOf<String?>(null)
        private set
    var playerSetupProblem by mutableStateOf<String?>(null)
        private set

    /** Looks for the players and what they need (small processes, so off the UI thread). */
    fun checkPlayers() {
        ownScope.launch {
            val (problems, parts) = withContext(Dispatchers.IO) {
                platform.players.associateWith { platform.playerProblem(it) } to platform.playerParts()
            }
            playerProblems = problems
            playerParts = parts
        }
    }

    /**
     * Installs what the best player still needs (mpv, yt-dlp, Deno on the desktop), then makes it
     * the player unless another working one was chosen on purpose.
     */
    fun setUpPlayer() {
        if (playerSetupStatus != null) return
        playerSetupStatus = "Getting ready"
        playerSetupProblem = null
        ownScope.launch {
            try {
                withContext(Dispatchers.IO) { platform.installPlayerParts { playerSetupStatus = it } }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                playerSetupProblem = e.message ?: e.javaClass.simpleName
            } finally {
                playerSetupStatus = null
            }
            val (problems, parts) = withContext(Dispatchers.IO) {
                platform.players.associateWith { platform.playerProblem(it) } to platform.playerParts()
            }
            playerProblems = problems
            playerParts = parts
            val best = platform.recommendedPlayer
            if (playerSetupProblem == null && parts.all { it.ready } && problems[best] == null) {
                if (player == Player.BROWSER || settings.player == null || problems[player] != null) choosePlayer(best)
                message = if (player == Player.IN_APP) "mpv is ready: videos play right here, without ads, and Forage remembers where you stopped"
                else "mpv is ready: no ads, and Forage remembers where you stopped"
            }
        }
    }

    /** Opens the folder the vault lives in, in the system's file manager. */
    fun openDataFolder() {
        if (!platform.openFolder(dataDir.absoluteFile)) message = "Couldn't open the folder: ${dataDir.absolutePath}"
    }

    // Backups and exports.

    /**
     * Where the main library's automatic backups go (one a day, the last [KEPT_BACKUPS] kept). The
     * private vault has none: they'd need its PIN, which Forage doesn't keep.
     */
    val backupsDir: File? get() = if (isPrivate) null else File(dataDir, "backups")

    /** The automatic backups there are, newest first. */
    var automaticBackups by mutableStateOf<List<File>>(emptyList())
        private set

    /** The vault's "Back up now" waits for the PIN to seal the backup with. */
    var askingBackupPin by mutableStateOf(false)

    /** A backup picked to restore, sealed: waiting for its PIN (with why the last one didn't open it). */
    var restorePinFor by mutableStateOf<Pair<PickedFile, String?>?>(null)
        private set

    /** A backup read and ready to restore, once the user says yes. */
    var restoreOffer by mutableStateOf<RestoreOffer?>(null)
        private set

    class RestoreOffer(val contents: Backups.Contents, val name: String) {
        val about get() = contents.about
        /** What it holds, in a line. */
        val summary: String
            get() = listOf(
                contents.rowCount("profile_video", "state", "liked") to "liked",
                contents.rowCount("watch_event") to "in the history",
                contents.rowCount("playlist") to "playlists",
                contents.rowCount("watch_later") to "saved for later",
                contents.rowCount("subscription") to "followed",
            ).filter { it.first > 0 }.joinToString(", ") { (n, what) -> "%,d %s".format(n, what) }.ifEmpty { "nothing yet" }
    }

    private fun backupName(kind: String = "backup") =
        "forage-${if (isPrivate) "vault-" else ""}$kind-${java.time.LocalDate.now()}.${if (kind == "backup") "forage" else "json"}"

    /** Back up now: to a file the user chooses (somewhere safe, another device, a cloud folder). */
    fun backUp() {
        if (isPrivate) {
            askingBackupPin = true
            return
        }
        saveBackup(null)
    }

    /** The vault's backup, sealed with [pin] (it can be the vault's own). */
    fun backUpWithPin(pin: CharArray) {
        askingBackupPin = false
        saveBackup(pin)
    }

    private fun saveBackup(pin: CharArray?) {
        platform.saveFile("Back up your library", backupName(), "application/octet-stream") { target ->
            runJob("Backing up") {
                target.open().use { Backups.write(storage.driver, it, platform.deviceName, pin) }
                pin?.fill(' ')
                "Backed up to ${target.name}"
            }
        }
    }

    /** Once a day, as Forage starts: a backup into [backupsDir], keeping the last few. */
    fun backUpAutomatically(now: Instant = Instant.now()) = launchQuiet {
        val dir = backupsDir ?: return@launchQuiet
        val newest = listBackups(dir).firstOrNull()
        if (newest == null || newest.lastModified() < now.minus(java.time.Duration.ofHours(20)).toEpochMilli()) {
            writeAutomaticBackup(dir, "forage-${java.time.LocalDate.ofInstant(now, java.time.ZoneId.systemDefault())}.forage")
        }
        automaticBackups = listBackups(dir)
    }

    private fun writeAutomaticBackup(dir: File, name: String) {
        dir.mkdirs()
        val partial = File(dir, "$name.part")
        partial.outputStream().use { Backups.write(storage.driver, it, platform.deviceName) }
        val file = File(dir, name)
        file.delete()
        check(partial.renameTo(file)) { "Couldn't finish the backup $name" }
        listBackups(dir).drop(KEPT_BACKUPS).forEach { it.delete() }
    }

    private fun listBackups(dir: File): List<File> =
        dir.listFiles { f -> f.isFile && f.name.endsWith(".forage") }.orEmpty().sortedByDescending { it.lastModified() }

    /** Restore from a backup file the user picks. */
    fun chooseBackup() = platform.chooseFile("Restore from a backup", listOf("forage")) { offerRestore(it) }

    /** Restore one of the automatic backups. */
    fun restoreAutomatic(file: File) = offerRestore(PickedFile(file.name, file.length()) { file.inputStream() })

    /** Reads [file] and offers to restore it, asking for its PIN first if it's sealed. */
    fun offerRestore(file: PickedFile, pin: CharArray? = null) = launchQuiet {
        restorePinFor = null
        val bytes = file.open().use { it.readBytes() }
        if (Backups.isSealed(bytes) && pin == null) {
            restorePinFor = file to null
            return@launchQuiet
        }
        val contents = try {
            Backups.read(java.io.ByteArrayInputStream(bytes), pin)
        } catch (e: WrongPinException) {
            restorePinFor = file to e.message
            return@launchQuiet
        } catch (e: Exception) {
            message = e.message ?: "Couldn't read that backup"
            return@launchQuiet
        } finally {
            pin?.fill(' ')
        }
        // Each library takes its own: a vault's backup would land unencrypted in the main library.
        when {
            contents.about.private && !isPrivate -> message = "That's a backup of a private vault: restore it from inside the private vault"
            !contents.about.private && isPrivate -> message = "That's a backup of the main library: restore it outside the private vault"
            else -> restoreOffer = RestoreOffer(contents, file.name)
        }
    }

    fun cancelRestore() {
        restoreOffer = null
        restorePinFor = null
    }

    /**
     * Replaces the library with the backup offered. The main library is backed up first, so the
     * restore can be undone (from the automatic backups).
     */
    fun confirmRestore() {
        val offer = restoreOffer ?: return
        restoreOffer = null
        closeAllVideos()
        runJob("Restoring the backup") {
            backupsDir?.let { writeAutomaticBackup(it, "forage-before-restore-${java.time.LocalDate.now()}.forage") }
            Backups.restore(offer.contents, storage.driver, db, platform.scratchDatabase())
            storage.encrypted?.saveIfChanged()
            reload()
            backupsDir?.let { automaticBackups = listBackups(it) }
            "Restored the backup from ${java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm").withZone(java.time.ZoneId.systemDefault()).format(offer.about.createdAt)}"
        }
    }

    /** Everything in the library as readable JSON, for other programs or just to look at. */
    fun exportLibrary() {
        platform.saveFile("Export your library", backupName("library"), "application/json") { target ->
            runJob("Exporting") {
                val json = Export.libraryJson(library, profiles, { source.watchUrl(it) })
                target.open().use { it.write(json.toByteArray()) }
                "Exported to ${target.name}"
            }
        }
    }

    /** How many YouTube channels an export for other apps would hold. */
    val youTubeFollowing: Int get() = following.count { it.channel.platform == forage.core.Platforms.YOUTUBE }

    /** The YouTube channels followed, for NewPipe, FreeTube or LibreTube to import. */
    fun exportSubscriptions() {
        platform.saveFile("Export your subscriptions", "subscriptions-${java.time.LocalDate.now()}.json", "application/json") { target ->
            runJob("Exporting") {
                val json = Export.subscriptionsNewPipe(library)
                target.open().use { it.write(json.toByteArray()) }
                "Exported ${Export.youTubeSubscriptions(library)} subscriptions to ${target.name}"
            }
        }
    }

    var profileMenuOpen by mutableStateOf(false)
    var profileDialog by mutableStateOf<ProfileDialog?>(null)

    private val source by lazy(sourceFactory)
    val thumbnails = Thumbnails(storage.thumbnailsDir, decodeImage = platform::decodeImage) { id, large, fresh ->
        // The catalogue's links are stable; the platform is asked only when they're refused.
        val fromCatalogue = if (!large && !fresh && isPrivate && id.platform == vaultSite?.platform) openCatalogue()?.thumbnailUrl(id) else null
        fromCatalogue?.let { listOf(it) } ?: source.thumbnailUrls(id, large, fresh)
    }

    /**
     * Frames from across the video for a preview on hover; empty where there are none. Worked out
     * from the catalogue's thumbnail where possible, which needs no request; [fromPlatform] asks
     * the platform instead, for when those don't load. Blocks.
     */
    fun previewFrames(id: PlatformId, fromPlatform: Boolean = false): List<String> {
        val site = vaultSite
        if (!fromPlatform && isPrivate && site != null && id.platform == site.platform) {
            openCatalogue()?.thumbnailUrl(id)?.let(site::framesFromImage)?.takeIf { it.isNotEmpty() }?.let { return it }
        }
        return runCatching { source.previewFrames(id) }.getOrDefault(emptyList())
    }

    /** Platforms whose topics are grouped by their tags. */
    private val tagPlatforms by lazy {
        ((source as? Sources)?.members ?: listOf(source))
            .filter { Capability.DESCRIPTIVE_TAGS in it.capabilities }.mapTo(HashSet()) { it.platform }
    }
    private val searchCache = SearchCache(db)
    private val topicStore = TopicStore(db)
    private var otherModelsForgotten = false
    private fun embedder(update: (String) -> Unit = {}): Embedder = models.embedder(update).also {
        if (!otherModelsForgotten) {
            otherModelsForgotten = true
            EmbeddingStore(db, it).forgetOtherModels()
        }
    }

    private fun detector(): LanguageDetector? = models.detector()

    /** Everything this model starts runs here, so locking a private vault can stop all of it. */
    private val ownScope = CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext[CoroutineJob]))

    /** For a private vault's model on the computer: the main library's sync, whose listener the vault's joins. */
    internal var parentSync: SyncController? = null

    /** Sync with the other device: this library's (a private vault syncs on its own, while unlocked). */
    val sync: SyncController? by lazy {
        SyncController(storage, platform, ownScope, io, host = parentSync.takeIf { isPrivate }) { reload() }
    }

    /** The private vault's encrypted copy is written a few seconds after each change. */
    private val saver: CoroutineJob? = storage.encrypted?.let { encrypted ->
        ownScope.launch {
            while (true) {
                delay(5_000)
                withContext(io) { encrypted.saveIfChanged() }
            }
        }
    }

    /**
     * Loads the models in the background so the first Discover doesn't wait for them; the first
     * time, downloads the recommendation model (on a phone, once on Wi-Fi), so that by the time
     * someone has imported and liked a few videos it's there.
     */
    fun warmUp() {
        checkForUpdates()
        if (!models.downloaded) {
            prepareModels()
            return
        }
        launchQuiet {
            inBackground("Loading the recommendation models") {
                embedder()
                // Home's card shows the taste's topics, without anyone asking for them.
                topicsQuietly()
                // One detection loads the language models, which is the slow part.
                detector()?.scores("warming up the language models")
            }
        }
    }

    var screen by mutableStateOf(Screen.HOME)
        private set

    var libraryView by mutableStateOf(LibraryView.HUB)
        private set

    /**
     * Switches tabs from the navigation, leaving any open video pages and search results. The
     * library tab chosen again returns to its overview.
     */
    fun go(to: Screen) {
        closeAllVideos()
        searchShown = false
        if (to == Screen.LIBRARY) libraryView = LibraryView.HUB
        // Leaving the subscriptions, what was new there has been seen.
        if (screen == Screen.SUBSCRIPTIONS && to != Screen.SUBSCRIPTIONS) launchQuiet {
            library.markUploadsSeen()
            loadUploads()
        }
        screen = to
        if (to == Screen.HOME || to == Screen.SUBSCRIPTIONS) refreshFeeds()
        if (to == Screen.HOME) topicsQuietly()
    }

    // Subscriptions (SPEC, Direction: order of work, step 5)

    /** The latest uploads of everyone followed, newest first. */
    var uploads by mutableStateOf<List<Upload>>(emptyList())
        private set
    /** How many of [uploads] came since the subscriptions were last seen. */
    var newUploads by mutableStateOf(0)
        private set
    var checkingFeeds by mutableStateOf(false)
        private set
    var followSort by mutableStateOf(settings.followSort?.let { n -> FollowSort.entries.firstOrNull { it.name == n } } ?: FollowSort.NAME)
        private set

    fun sortFollowing(sort: FollowSort) {
        settings.followSort = sort.name
        followSort = sort
    }

    /** Everyone followed, in the chosen order. */
    val sortedFollowing: List<FollowedChannel>
        get() = when (followSort) {
            FollowSort.NAME -> following.sortedBy { it.name?.lowercase() ?: "" }
            FollowSort.FOLLOWED -> following.sortedByDescending { it.followedAt ?: Instant.MIN }
            FollowSort.LATEST -> {
                val latest = HashMap<PlatformId, Instant>()
                for (u in uploads) {
                    val c = u.video.channel ?: continue
                    val at = u.video.uploadedAt ?: u.foundAt
                    if (latest[c]?.isBefore(at) != false) latest[c] = at
                }
                following.sortedWith(compareByDescending<FollowedChannel> { latest[it.channel] ?: Instant.MIN }.thenBy { it.name?.lowercase() ?: "" })
            }
        }

    /** Pictures of channels on video pages, also of ones nobody follows, as looked up. */
    var channelPictures by mutableStateOf<Map<PlatformId, String?>>(emptyMap())
        private set

    /** Pictures already looked up for those followed whose feeds bring none, without asking again. */
    private fun knownPictures() {
        val add = following.filter { it.avatarUrl == null && it.channel !in channelPictures }
            .mapNotNull { f -> library.channelPicture(f.channel)?.let { f.channel to it.first } }
        if (add.isNotEmpty()) channelPictures = channelPictures + add
    }

    /** The picture of a channel, if one is known: from following it, or looked up for a video page. */
    fun pictureOf(channel: PlatformId?): String? =
        channel?.let { c -> following.firstOrNull { it.channel == c }?.avatarUrl ?: channelPictures[c] }

    /** Looks up the pictures of a video page's channels that aren't known yet, once a week at most. */
    private fun lookUpPictures(page: VideoPage) = lookUpPictures(page.creators.mapNotNull { it.id })

    /**
     * Looks up pictures not known yet. One found is kept for a week, "none" for a day; [force]
     * (Refresh) asks again regardless. Why one is missing goes to [pictureProblems].
     */
    private fun lookUpPictures(channels: List<PlatformId>, force: Boolean = false) {
        val wanted = channels.filter { c ->
            following.none { it.channel == c && it.avatarUrl != null } && (force || c !in channelPictures)
        }
        for (c in wanted) {
            val known = library.channelPicture(c)
            val keep = java.time.Duration.ofDays(if (known?.first != null) 7 else 1)
            if (!force && known != null && known.second.isAfter(Instant.now().minus(keep))) {
                channelPictures = channelPictures + (c to known.first)
                continue
            }
            val url = try {
                source.channelPicture(c).also { if (it == null) pictureProblems = pictureProblems + (c to "their page shows no picture Forage can find") }
            } catch (e: SourceException.Blocked) {
                // Refusing for now: the rest wait for another time, and this one isn't marked as having none.
                known?.first?.let { channelPictures = channelPictures + (c to it) }
                pictureProblems = pictureProblems + (c to "the site refused to show their page")
                return
            } catch (e: SourceException.NotAvailable) {
                pictureProblems = pictureProblems + (c to "no profile page found for them")
                null
            } catch (e: SourceException) {
                pictureProblems = pictureProblems + (c to (e.message ?: "the lookup failed"))
                known?.first
            }
            if (url != null) pictureProblems = pictureProblems - c
            library.rememberChannelPicture(c, url)
            channelPictures = channelPictures + (c to url)
        }
    }

    /** Goes up with each Refresh, so pictures that didn't load are tried again. */
    var pictureAttempt by mutableStateOf(0)
        private set

    /** Why someone's picture is missing, from the last lookup, for Manage. */
    var pictureProblems by mutableStateOf<Map<PlatformId, String>>(emptyMap())
        private set

    /** Why someone followed shows a letter instead of a picture, if Forage knows. */
    fun missingPicture(channel: PlatformId): String? {
        val url = pictureOf(channel) ?: return pictureProblems[channel]
        return thumbnails.pictureProblem(url)?.let { "the picture didn't load: $it" }
    }

    /** The channel the subscriptions are narrowed to, if any. */
    var feedChannel by mutableStateOf<PlatformId?>(null)
    /** True while the subscriptions show the list of who you follow, to change it. */
    var managingFollowing by mutableStateOf(false)

    /** Plays a video from a list (a search result), keeping what the list knew about it for the history. */
    fun play(video: VideoStub) {
        launchQuiet { library.remember(video.id, video.title, video.channel, video.channelName, video.isShort, video.durationSeconds, video.uploadedAt) }
        open(video.id)
    }

    /** Saves a video for later, or takes it off the queue if it's there. */
    fun toggleLater(video: VideoStub) {
        val saved = later.any { it.id == video.id }
        launchQuiet {
            library.remember(video.id, video.title, video.channel, video.channelName, video.isShort, video.durationSeconds, video.uploadedAt)
            if (saved) library.removeFromWatchLater(video.id) else library.saveForLater(video.id)
            loadLater()
            loadPicks()
            message = if (saved) "Taken off watch later" else "Saved \"${video.title}\" for later"
        }
    }

    private fun loadUploads() {
        // Marked "not interested" (say, someone else's video carrying their name as a tag): not shown.
        val rejected = profiles.entries(profile, VideoState.NOT_INTERESTED).mapTo(HashSet()) { it.video }
        // Shorts (from channels' Shorts tabs, or found out to be) are marked, and left out unless shown.
        uploads = library.uploads().filter { it.video.id !in rejected }
            .map { if (it.video.id in shortIds && !it.video.isShort) it.copy(video = it.video.copy(isShort = true)) else it }
            .filter { settings.showShorts || !it.video.isShort }
        newUploads = uploads.count { it.isNew && !it.video.isShort }
    }

    /**
     * Looks up the latest uploads of everyone followed, one channel after another, in the
     * background. Without [force] only channels not checked in the last half hour are asked.
     */
    fun refreshFeeds(force: Boolean = false) {
        if (checkingFeeds || Capability.CHANNEL_FEED !in source.capabilities) return
        // Those with a bell first: their notifications shouldn't wait for everyone else.
        val due = dueFeeds(if (force) null else java.time.Duration.ofMinutes(FEED_INTERVAL_MINUTES)).sortedByDescending { it.bell }
        if (due.isEmpty()) {
            if (force) message = "Nobody to check yet: follow channels from a video's page"
            return
        }
        checkingFeeds = true
        if (force) pictureAttempt++
        launchQuiet {
            try {
                checkFeeds(due, force)
            } finally {
                checkingFeeds = false
            }
        }
    }

    /**
     * Those followed whose uploads are due a look: not checked within [interval] (null: all of them).
     * One that's gone is asked again weekly, in case it comes back.
     */
    private fun dueFeeds(interval: java.time.Duration?, only: (FollowedChannel) -> Boolean = { true }): List<FollowedChannel> {
        val cutoff = interval?.let { Instant.now().minus(it) }
        val goneCutoff = Instant.now().minus(java.time.Duration.ofDays(7))
        return library.following().filter(only)
            .filter { cutoff == null || (it.checkedAt?.isBefore(if (it.gone != null) goneCutoff else cutoff) ?: true) }
            .filter { source.forPlatform(it.channel.platform)?.capabilities?.contains(Capability.CHANNEL_FEED) == true }
    }

    private suspend fun checkFeeds(due: List<FollowedChannel>, force: Boolean) {
        inBackground(if (due.size == 1) "Checking 1 channel for new uploads" else "Checking ${due.size} channels for new uploads") {
            var failed = 0
            var blocked: String? = null
            val ring = ArrayList<NewUpload>()
            for ((i, channel) in due.withIndex()) {
                if (i > 0) delay(FEED_PAUSE_MILLIS)
                try {
                    val feed = source.channelFeed(channel.channel, channel.name)
                    // With Shorts shown, the channel's Shorts tab too (its videos tab leaves them out).
                    val shorts = if (settings.showShorts) {
                        // Only dated ones: without a date, one would count as uploaded when found
                        // (the tab gives none, and those its RSS feed doesn't date are older).
                        runCatching { source.channelShorts(channel.channel, channel.name) }.getOrDefault(emptyList())
                            .filter { it.uploadedAt != null }.take(SHORTS_PER_CHANNEL)
                    } else emptyList()
                    shorts.forEach { library.noteShort(it.id, true) }
                    if (shorts.isNotEmpty()) shortIds = shortIds + shorts.map { it.id }
                    val found = library.storeFeed(channel.channel, feed.copy(videos = feed.videos + shorts), keep = 30 + shorts.size)
                    if (channel.bell && bellsHere) ring += ringFor(channel, feed.name, found)
                } catch (e: SourceException.Blocked) {
                    // The platform is refusing for now; the rest can wait for the next check.
                    blocked = e.message
                    break
                } catch (e: SourceException.NotAvailable) {
                    // Removed or terminated: shown as gone, and asked again only now and then.
                    library.markGone(channel.channel, e.cause?.message ?: e.message ?: "No longer available")
                } catch (e: SourceException) {
                    failed++
                }
                if (i % 5 == 4) loadUploads()
            }
            loadUploads()
            following = library.following()
            if (ring.isNotEmpty()) platform.uploadNotices?.takeIf { it.allowed }?.show(ring.sortedByDescending { it.video.uploadedAt })
            // Those whose feed brings no picture (performers) get theirs from their page.
            lookUpPictures(following.filter { it.avatarUrl == null && it.gone == null }.map { it.channel }, force)
            when {
                blocked != null -> message = "Stopped checking subscriptions: $blocked"
                failed > 0 && force -> message = "Couldn't check $failed of ${due.size} channels; the rest are up to date"
                force -> message = if (newUploads == 0) "No new uploads" else if (newUploads == 1) "1 new upload" else "$newUploads new uploads"
            }
        }
    }

    /**
     * What a check found that rings [channel]'s bell: videos it hadn't listed before, uploaded in
     * the last few days (one made public long after it went up isn't news), and not Shorts.
     */
    private fun ringFor(channel: FollowedChannel, feedName: String?, found: List<VideoStub>): List<NewUpload> {
        val recent = Instant.now().minus(java.time.Duration.ofDays(BELL_MAX_AGE_DAYS))
        val rejected = profiles.entries(profile, VideoState.NOT_INTERESTED).mapTo(HashSet()) { it.video }
        return found.filter { !it.isShort && it.id !in shortIds && it.id !in rejected && (it.uploadedAt == null || it.uploadedAt!!.isAfter(recent)) }
            .map { v ->
                val creator = channel.name ?: feedName ?: v.channelName ?: "Someone you follow"
                NewUpload(v, creator, source.thumbnailUrl(v.id, large = true), source.watchUrl(v.id))
            }
    }

    // Bells: a notification when someone followed uploads

    /** Whether bells ring here: not in the private vault, whose notifications would show what's in it. */
    val bellsHere: Boolean get() = !isPrivate

    /** Rings a bell for [channel] when they upload, or stops; asks for notifications first where the system wants that. */
    fun toggleBell(channel: PlatformId) {
        if (!bellsHere) return
        val on = following.firstOrNull { it.channel == channel }?.bell != true
        fun set() = launchQuiet {
            library.setBell(channel, on)
            following = library.following()
            platform.uploadNotices?.checkInBackground(following.any { it.bell && it.gone == null })
        }
        val name = following.firstOrNull { it.channel == channel }?.name ?: "them"
        val notices = platform.uploadNotices
        if (!on) {
            set()
            message = "No more notifications for $name"
            return
        }
        if (notices == null) {
            set()
            message = "Bell on for $name. This device can't show notifications, but your others will"
            return
        }
        notices.ask { allowed ->
            set()
            message = if (allowed) "You'll get a notification when $name uploads"
            else "Bell on for $name, but notifications are off for Forage: allow them in the system's settings"
        }
    }

    private var watchingUploads = false

    /**
     * While Forage runs, looks for new uploads every half hour when someone has a bell, so their
     * notifications come without visiting Subscriptions (a computer's only way: it notifies only
     * while open). Started once, for the main library.
     */
    fun watchForUploads() {
        if (!bellsHere || watchingUploads) return
        watchingUploads = true
        ownScope.launch {
            while (true) {
                val bells = following.any { it.bell && it.gone == null }
                platform.uploadNotices?.checkInBackground(bells)
                if (bells) refreshFeeds()
                delay(FEED_INTERVAL_MINUTES * 60_000)
            }
        }
    }

    /**
     * The check a phone makes in the background for those with a bell (others wait for the next
     * visit), and the notifications it brings. Blocks until it's done. A check already running (a
     * visit's, which takes those with a bell first) is waited for, a few minutes at most: the
     * system pauses Forage in the background once this returns, and that check with it.
     */
    suspend fun checkBells() {
        if (!bellsHere || Capability.CHANNEL_FEED !in source.capabilities) return
        kotlinx.coroutines.withTimeoutOrNull(BELL_WAIT_MILLIS) { while (checkingFeeds) delay(1_000) }
        if (checkingFeeds) return
        val due = withContext(io) { dueFeeds(java.time.Duration.ofMinutes(BELL_RECHECK_MINUTES)) { it.bell } }
        if (due.isEmpty()) return
        checkingFeeds = true
        try {
            withContext(io) { checkFeeds(due, force = false) }
        } finally {
            checkingFeeds = false
        }
    }

    /** Opens a list from the library's overview, e.g. the likes or one playlist. */
    fun openLibrary(view: LibraryView, source: LibrarySource? = null) {
        closeAllVideos()
        searchShown = false
        screen = Screen.LIBRARY
        libraryView = view
        if (source != null && source != currentSource) selectSource(source)
        if (view == LibraryView.TASTE && !topicsCurrent && job == null && profileSize > 0) loadTopics()
    }

    /** Whether Back has somewhere to go inside the app: a video page, search results or a library list. */
    val canGoBack: Boolean get() = (welcome != null && !welcome!!.first) || playerFullscreen || creatorPage != null || videoPage != null || searchShown || (screen == Screen.LIBRARY && libraryView != LibraryView.HUB)

    fun back() {
        when {
            welcome != null && !welcome!!.first -> welcomeBack()
            playerFullscreen -> playerFullscreen = false
            creatorPage?.playlist != null -> closeCreatorPlaylist()
            creatorPage != null -> closeCreator()
            videoPage != null -> closeVideo()
            searchShown -> searchShown = false
            screen == Screen.LIBRARY && libraryView == LibraryView.PLAYLIST && reorderingPlaylist -> reorderingPlaylist = false
            screen == Screen.LIBRARY && libraryView == LibraryView.PLAYLIST -> libraryView = LibraryView.PLAYLISTS
            screen == Screen.LIBRARY && libraryView != LibraryView.HUB -> {
                libraryView = LibraryView.HUB
                selection = emptySet()
            }
        }
    }

    // A playlist, on a page of its own like the watch-later queue

    /** The playlist on screen, in [LibraryView.PLAYLIST]. */
    var openPlaylistName by mutableStateOf<String?>(null)
        private set
    var playlistItems by mutableStateOf<List<LaterItem>>(emptyList())
        private set
    /** The playlist's own order, until the user picks another. */
    var playlistSort by mutableStateOf(PlaylistSort.CUSTOM)

    val sortedPlaylist: List<LaterItem>
        get() = when (playlistSort) {
            PlaylistSort.CUSTOM -> playlistItems
            PlaylistSort.RECENT -> playlistItems.sortedByDescending { it.savedAt }
            PlaylistSort.SHORTEST -> playlistItems.sortedBy { it.durationSeconds ?: Long.MAX_VALUE }
        }

    /** True while the playlist on screen shows handles to drag its videos into a new order. */
    var reorderingPlaylist by mutableStateOf(false)

    /** Each playlist's first video, for the covers on the playlists page. */
    var playlistCovers by mutableStateOf<Map<String, PlatformId>>(emptyMap())
        private set

    /** Saves a new order for the playlist on screen, e.g. after dragging a video elsewhere. */
    fun reorderPlaylist(ids: List<PlatformId>) {
        val name = openPlaylistName ?: return
        val byId = playlistItems.associateBy { it.id }
        playlistItems = ids.mapNotNull { byId[it] } + playlistItems.filter { it.id !in ids }
        launchQuiet {
            library.reorderPlaylist(name, ids)
            playlistCovers = library.playlistCovers()
        }
    }

    fun openPlaylist(name: String) {
        closeAllVideos()
        searchShown = false
        screen = Screen.LIBRARY
        libraryView = LibraryView.PLAYLIST
        if (openPlaylistName != name) playlistSort = PlaylistSort.CUSTOM
        reorderingPlaylist = false
        openPlaylistName = name
        playlistItems = emptyList()
        launchQuiet { loadPlaylist() }
    }

    private fun loadPlaylist() {
        val name = openPlaylistName ?: return
        val meta = cache.allMetadata()
        val known = library.allVideos().associateBy { it.id }
        playlistItems = library.playlistItems(name).map { (id, added) -> laterItem(id, added ?: Instant.EPOCH, meta, known) }
    }

    private fun laterItem(
        id: PlatformId,
        at: Instant,
        meta: Map<PlatformId, forage.core.source.VideoMetadata>,
        known: Map<PlatformId, forage.core.library.LibraryVideo>,
    ): LaterItem {
        val m = meta[id]
        val k = known[id]
        return LaterItem(id, m?.title ?: k?.title, m?.channelName ?: k?.channelName, m?.durationSeconds ?: k?.durationSeconds, m?.uploadedAt ?: k?.uploadedAt, at)
    }

    // Search (SPEC, Direction: "Search within reach")

    /** What the search bar holds outside the library, where it searches the platforms. */
    var searchText by mutableStateOf("")

    /** True while the search results are on screen. */
    var searchShown by mutableStateOf(false)
        private set

    /** Set to put the cursor in the search bar, e.g. from Home's "Get started". */
    var focusSearch by mutableStateOf(0)
        private set

    fun askForSearch() {
        focusSearch++
    }

    /**
     * Runs the search bar's search. In the library it searches your own videos (all of them, from
     * the overview); anywhere else the platforms, with the results on a page of their own.
     */
    fun submitSearch() {
        if (screen == Screen.LIBRARY) {
            if (libraryView != LibraryView.LIST) openLibrary(LibraryView.LIST, LibrarySource.All)
            return
        }
        val q = searchText.trim()
        if (q.isEmpty()) return
        closeAllVideos()
        searchShown = true
        searchVideos(q)
    }

    // Home and the library overview

    /** The most recently watched videos, newest first. */
    var recentlyWatched by mutableStateOf<List<LibraryRow>>(emptyList())
        private set
    var recentlyLiked by mutableStateOf<List<LibraryRow>>(emptyList())
        private set
    /** How many different videos the history holds. */
    var historySize by mutableStateOf(0L)
        private set
    /** The channels and performers this vault follows. */
    var following by mutableStateOf<List<FollowedChannel>>(emptyList())
        private set
    /** Whether anything was ever imported, for Home's "Get started". */
    var imported by mutableStateOf(false)
        private set
    var hasSearched by mutableStateOf(settings.hasSearched)
        private set

    /** Searches the platforms for [text], e.g. a tag tapped on a video page. */
    fun searchFor(text: String) {
        searchText = text
        closeAllVideos()
        searchShown = true
        searchVideos(text)
    }

    /** Whether the private platform's performers can be followed here (the private vault). */
    val followsPerformers: Boolean get() = vaultSite?.let { site -> searchPlatforms.any { it.first == site.platform } } == true

    /** Follows a performer by name, e.g. one named only in a video's tags. */
    fun followPerformer(name: String) {
        val clean = name.trim().split(Regex("\\s+")).joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }
        if (clean.isEmpty()) return
        val id = vaultSite?.performerId(clean) ?: return
        launchQuiet {
            library.follow(id, clean)
            following = library.following()
            // Open pages that carry the name among their tags now list them.
            videoStack = videoStack.map { p ->
                val tagged = p.copy(taggedCreators = taggedCreators(p.details?.metadata?.tags.orEmpty(), p.id))
                tagged.copy(following = followed(tagged))
            }
            loadHome()
            message = "Following $clean. Their uploads show in Subscriptions after the next check."
            refreshFeeds()
        }
    }

    /**
     * Follows from what was typed in Manage: a link to a channel or performer page, or (where
     * performers can be followed) a performer's name. Returns why it can't, or null.
     */
    fun followFromText(text: String): String? {
        val t = text.trim()
        if (t.isEmpty()) return "Type a name or paste a link"
        val looksLikeLink = "://" in t || t.startsWith("www.") || ".com/" in t
        if (!looksLikeLink && !followsPerformers) return "Paste a link to a YouTube channel"
        if (!looksLikeLink) {
            followPerformer(t)
            return null
        }
        launchQuiet {
            val found = try {
                source.channelFromLink(t)
            } catch (e: SourceException) {
                message = e.message ?: "Couldn't open that link"
                return@launchQuiet
            }
            if (found == null) {
                message = "That isn't a link to a channel Forage knows" + if (followsPerformers) " or to a performer's page" else ""
                return@launchQuiet
            }
            val (channel, name) = found
            library.follow(channel, name)
            following = library.following()
            refreshFollowing()
            loadHome()
            message = "Following ${name ?: "the channel"}. Their uploads show after the next check."
            refreshFeeds()
        }
        return null
    }

    /** Follows someone again from the subscriptions list. */
    fun follow(subscription: FollowedChannel) = launchQuiet {
        library.follow(subscription.channel, subscription.name)
        refreshFollowing()
        loadHome()
        message = "Following ${subscription.name ?: "them"} again"
    }

    private fun refreshFollowing() {
        videoStack = videoStack.map { it.copy(following = followed(it)) }
    }

    /** Stops following someone from the subscriptions list. */
    fun unfollow(channel: PlatformId) = launchQuiet {
        val name = following.firstOrNull { it.channel == channel }?.name
        library.unfollow(channel)
        refreshFollowing()
        loadHome()
        message = "Stopped following ${name ?: "them"}"
    }

    // Video pages (SPEC, Direction: "a video page behind every video")

    /** The pages opened one from another, the one on screen last. */
    var videoStack by mutableStateOf<List<VideoPage>>(emptyList())
        private set
    val videoPage: VideoPage? get() = videoStack.lastOrNull()

    /** Opens a video's page, starting from what the caller already knows about it. */
    fun showVideo(
        id: PlatformId,
        title: String? = null,
        channel: PlatformId? = null,
        channelName: String? = null,
        durationSeconds: Long? = null,
        uploadedAt: Instant? = null,
        /** Starts it too, where Forage plays videos itself ([playsOnOpen]). */
        play: Boolean = playsOnOpen,
    ) {
        if (videoPage?.id == id && creatorPage == null) return
        // Only the page on screen plays.
        videoStack = videoStack.map { if (it.playing) it.copy(playing = false, playback = null) else it } +
            VideoPage(id, title, channel, channelName, durationSeconds, uploadedAt, loading = true, aspect = shapes[id])
        launchQuiet { loadPage(id, fetch = true) }
        if (play) startOnOpen(id)
    }

    /**
     * Whether a video playing in Forage's own player plays on with Forage out of sight (its sound,
     * with controls in the notification and on the lock screen): the setting, the private vault's
     * own (off unless switched on there).
     */
    val playsInBackground: Boolean get() = if (isPrivate) vaultBackgroundPlay else settings.backgroundPlay

    /**
     * The private vault's own background play, kept inside the vault (its database: a vault's
     * settings are a copy made at unlocking and saved nowhere, so a choice there was gone at the
     * next unlock). Off unless switched on.
     */
    var vaultBackgroundPlay by mutableStateOf(false)
        private set

    /** Background play on or off: the vault's own choice in the vault, the device's elsewhere. */
    fun changeBackgroundPlay(on: Boolean) {
        if (isPrivate) {
            library.setPreference(VAULT_BACKGROUND_PLAY, if (on) "on" else "off")
            vaultBackgroundPlay = on
        } else {
            settings.backgroundPlay = on
        }
    }

    /**
     * What the phone's media controls show for the video playing here: in the private vault only
     * that it's the vault, never what (the lock screen shows it to anyone).
     */
    fun nowPlaying(): NowPlaying? {
        val page = videoStack.lastOrNull { it.playing } ?: return null
        if (isPrivate) return NowPlaying("Private vault", "Forage", null)
        return NowPlaying(page.shownTitle, page.shownChannelName, source.thumbnailUrl(page.id, large = true))
    }

    /**
     * Opening a video starts it, as on YouTube, where Forage plays videos itself (the phone's own
     * player, mpv inside a computer's window): lists need no Play button. Elsewhere (mpv's own
     * window, the browser) its page opens and Play there starts it.
     */
    val playsOnOpen: Boolean get() = player == Player.IN_APP && Player.IN_APP in platform.players

    /** Started by opening them, not yet in the history: they go in once they've played a few seconds (see [notePosition]). */
    private val startedByOpening = HashSet<PlatformId>()

    private fun startOnOpen(id: PlatformId) {
        startedByOpening += id
        playHere(id, record = false)
    }

    /** A video started by opening it has played long enough to count as watched: into the history, as Play would put it. */
    private fun recordStartedWatch(id: PlatformId) {
        if (!startedByOpening.remove(id) || !recordHistory) return
        updatePage(id) { it.copy(inLibrary = it.inLibrary.copy(watchCount = it.inLibrary.watchCount + 1, lastWatched = Instant.now())) }
        val page = videoStack.lastOrNull { it.id == id }
        launchQuiet {
            page?.let { rememberPage(it) }
            library.recordWatch(id)
            if (currentSource == LibrarySource.History) loadRows()
        }
    }

    fun showPick(pick: StoredPick) = showVideo(pick.video, pick.title, pick.channel, pick.channelName, pick.durationSeconds, pick.uploadedAt)

    fun showLater(item: LaterItem) = showVideo(item.id, item.title, null, item.channelName, item.durationSeconds, item.uploadedAt)

    fun showVideo(stub: VideoStub) {
        // Known to be a Short: its page shows it upright from the start.
        if (stub.isShort && stub.id !in shortIds) shortIds = shortIds + stub.id
        showVideo(stub.id, stub.title, stub.channel, stub.channelName, stub.durationSeconds, stub.uploadedAt)
    }

    fun showRow(row: LibraryRow) = showVideo(row.id, row.title, null, row.channelName, row.durationSeconds)

    /** Back from the page on screen to the one before, or to the screen it was opened from. */
    fun closeVideo() {
        playerFullscreen = false
        if (videoStack.isNotEmpty()) videoStack = videoStack.dropLast(1)
        // A creator's page opened over the video closed goes with it.
        if (creatorStack.any { it.above > videoStack.size }) creatorStack = creatorStack.filter { it.above <= videoStack.size }
    }

    fun closeAllVideos() {
        playerFullscreen = false
        if (videoStack.isNotEmpty()) videoStack = emptyList()
        if (creatorStack.isNotEmpty()) creatorStack = emptyList()
    }

    // Creators' pages

    /** Creators' pages opened, oldest first, each over the video pages open when it opened. */
    var creatorStack by mutableStateOf<List<CreatorPage>>(emptyList())
        private set

    /** The creator's page on screen: the last opened, unless videos opened from it are on top. */
    val creatorPage: CreatorPage? get() = creatorStack.lastOrNull()?.takeIf { it.above >= videoStack.size }

    /** Whether [channel]'s videos can be listed on a page of theirs here. */
    fun hasCreatorPage(channel: PlatformId?): Boolean =
        channel != null && source.forPlatform(channel.platform)?.capabilities?.contains(Capability.CHANNEL_FEED) == true

    /** Opens someone's page, with their latest videos. */
    fun openCreator(channel: PlatformId, name: String?) {
        if (!hasCreatorPage(channel)) return
        if (creatorPage?.channel == channel) return
        playerFullscreen = false
        // Only the page on screen plays.
        videoStack = videoStack.map { if (it.playing) it.copy(playing = false, playback = null) else it }
        val known = following.firstOrNull { it.channel == channel }
        creatorStack = creatorStack + CreatorPage(channel, name ?: known?.name ?: "Channel", above = videoStack.size)
        loadCreatorVideos()
    }

    fun openCreator(creator: Creator) = creator.id?.let { openCreator(it, creator.name) }

    fun closeCreator() {
        if (creatorStack.isNotEmpty()) creatorStack = creatorStack.dropLast(1)
    }

    /** Their newest videos or their most watched; loads the first page of an order not loaded yet. */
    fun creatorOrder(order: CreatorOrder) {
        val page = creatorPage ?: return
        if (page.order == order && !page.showingPlaylists) return
        updateCreator(page) { it.copy(order = order, showingPlaylists = false, playlist = null) }
        if (page.lists[order] == null) loadCreatorVideos()
    }

    /** Whether [channel]'s playlists can be listed on their page. */
    fun hasCreatorPlaylists(channel: PlatformId): Boolean =
        source.forPlatform(channel.platform)?.capabilities?.contains(Capability.CREATOR_PLAYLISTS) == true

    /** Their playlists instead of their videos; the first page loads the first time. */
    fun showCreatorPlaylists() {
        val page = creatorPage ?: return
        updateCreator(page) { it.copy(showingPlaylists = true, playlist = null) }
        if (page.playlists.playlists.isEmpty() && !page.playlists.end) loadCreatorPlaylists()
    }

    /** The next page of their playlists, near the end of those shown. */
    fun moreCreatorPlaylists() {
        val shelf = creatorPage?.takeIf { it.showingPlaylists && it.playlist == null }?.playlists ?: return
        if (shelf.loading || shelf.end || shelf.problem != null || shelf.playlists.isEmpty()) return
        loadCreatorPlaylists()
    }

    fun retryCreatorPlaylists() {
        val page = creatorPage ?: return
        updateCreator(page) { it.copy(playlists = it.playlists.copy(problem = null)) }
        loadCreatorPlaylists()
    }

    private fun loadCreatorPlaylists() {
        val page = creatorPage ?: return
        val shelf = page.playlists
        if (shelf.loading || shelf.end) return
        fun change(f: (CreatorPlaylistList) -> CreatorPlaylistList) = updateCreator(page) { it.copy(playlists = f(it.playlists)) }
        change { it.copy(loading = true, problem = null) }
        ownScope.launch {
            try {
                val found = withContext(io) { source.creatorPlaylists(page.channel, shelf.next) }
                change { l ->
                    val known = l.playlists.mapTo(HashSet()) { it.url }
                    val add = found.playlists.filter { it.url !in known }
                    l.copy(playlists = l.playlists + add, next = found.next, end = found.next == null || add.isEmpty(), loading = false)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                change { it.copy(loading = false, problem = (e as? SourceException)?.message ?: "Their playlists couldn't be loaded: ${e.message ?: e}") }
            }
        }
    }

    /** One of their playlists, its videos in its order. */
    fun openCreatorPlaylist(playlist: forage.core.source.CreatorPlaylist) {
        val page = creatorPage ?: return
        updateCreator(page) { it.copy(playlist = playlist, playlistVideos = CreatorList()) }
        loadCreatorVideos()
    }

    /** Back from a playlist to the list of them. */
    fun closeCreatorPlaylist() {
        val page = creatorPage ?: return
        updateCreator(page) { it.copy(playlist = null, playlistVideos = CreatorList()) }
    }

    /** The next page of the list on screen, near its end; nothing while one loads or at the end. */
    fun moreCreatorVideos() {
        val list = creatorPage?.list ?: return
        if (list.loading || list.end || list.problem != null || list.videos.isEmpty()) return
        loadCreatorVideos()
    }

    /** Tries the list on screen again after it failed. */
    fun retryCreatorVideos() {
        val page = creatorPage ?: return
        updateCreator(page) { it.copy(lists = it.lists + (it.order to it.list.copy(problem = null))) }
        loadCreatorVideos()
    }

    private fun loadCreatorVideos() {
        val page = creatorPage ?: return
        val order = page.order
        val playlist = page.playlist
        val list = page.list
        if (list.loading || list.end) return
        val first = list.videos.isEmpty()
        // Into the list it was asked for, even if another shows by the time it comes.
        fun change(f: (CreatorList) -> CreatorList) = updateCreator(page) { p ->
            when {
                playlist == null -> p.copy(lists = p.lists + (order to f(p.lists[order] ?: CreatorList())))
                p.playlist == playlist -> p.copy(playlistVideos = f(p.playlistVideos))
                else -> p
            }
        }
        change { it.copy(loading = true, problem = null) }
        ownScope.launch {
            try {
                val liked = if (first) withContext(io) { profiles.entries(profile, VideoState.LIKED).mapTo(HashSet()) { it.video } } else null
                val rejected = withContext(io) { profiles.entries(profile, VideoState.NOT_INTERESTED).mapTo(HashSet()) { it.video } }
                val seen = list.videos.mapTo(HashSet()) { it.id }
                // A page can bring nothing to show (all Shorts, all seen, or on the private site
                // all someone else's): the next one then, a few at most, so the list moves on.
                var next = list.next
                var add = emptyList<VideoStub>()
                var found: forage.core.source.CreatorVideos? = null
                var pages = 0
                while (pages < EMPTY_PAGES_IN_A_ROW && (pages == 0 || next != null)) {
                    found = withContext(io) {
                        if (playlist != null) source.playlistVideos(playlist, next) else source.creatorVideos(page.channel, page.name, order, next)
                    }
                    add = found.videos.map(::withShortKnown).filter { it.id !in seen && it.id !in rejected && (settings.showShorts || !it.isShort) }
                        .distinctBy { it.id }
                    next = found.next
                    pages++
                    if (add.isNotEmpty()) break
                }
                if (liked != null) searchLiked = searchLiked + liked
                change { l -> l.copy(videos = l.videos + add, next = next, end = next == null || add.isEmpty(), loading = false) }
                val got = found!!
                if (playlist == null && (got.name != null || got.avatarUrl != null || got.subscribers != null || got.description != null)) {
                    updateCreator(page) {
                        it.copy(
                            name = got.name ?: it.name, picture = got.avatarUrl ?: it.picture,
                            subscribers = got.subscribers ?: it.subscribers, description = got.description ?: it.description,
                        )
                    }
                }
                if (pictureOf(page.channel) == null && got.avatarUrl == null) launchQuiet { lookUpPictures(listOf(page.channel)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: SourceException) {
                change { it.copy(loading = false, problem = e.message ?: "Their videos couldn't be loaded") }
            } catch (e: Throwable) {
                change { it.copy(loading = false, problem = "Their videos couldn't be loaded: ${e.message ?: e}") }
            }
        }
    }

    /** Changes the page opened for [page]'s creator at [page]'s place, if it's still open. */
    private fun updateCreator(page: CreatorPage, change: (CreatorPage) -> CreatorPage) {
        creatorStack = creatorStack.map { if (it.channel == page.channel && it.above == page.above) change(it) else it }
    }

    /** Fetches the details again after they failed to load. */
    fun retryVideo() {
        val page = videoPage ?: return
        updatePage(page.id) { it.copy(loading = true, problem = null) }
        launchQuiet { loadPage(page.id, fetch = true) }
    }

    /** Applies [change] to the open pages of [id]. */
    private fun updatePage(id: PlatformId, change: (VideoPage) -> VideoPage) {
        videoStack = videoStack.map { if (it.id == id) change(it) else it }
    }

    private suspend fun loadPage(id: PlatformId, fetch: Boolean) {
        val known = library.video(id)
        val state = profiles.entries(profile).firstOrNull { it.video == id }?.state
        updatePage(id) { page ->
            page.copy(
                title = page.title ?: known?.title,
                channel = page.channel ?: known?.channel,
                channelName = page.channelName ?: known?.channelName,
                durationSeconds = page.durationSeconds ?: known?.durationSeconds,
                uploadedAt = page.uploadedAt ?: known?.uploadedAt,
                details = page.details ?: cache.video(id),
                state = state,
                inLibrary = library.about(id),
            )
        }
        updatePage(id) { page ->
            // The performers from the tags first: who you follow among them depends on them.
            val tagged = page.copy(taggedCreators = taggedCreators(page.details?.metadata?.tags.orEmpty(), id))
            tagged.copy(following = followed(tagged))
        }
        if (!fetch || videoStack.none { it.id == id && it.details == null }) {
            updatePage(id) { it.copy(loading = false) }
            videoStack.lastOrNull { it.id == id }?.let(::lookUpPictures)
            findRelated(id)
            return
        }
        val outcome = MetadataFetcher(source, cache).fetch(id)
        updatePage(id) { page ->
            when (outcome) {
                is FetchOutcome.Fetched -> page.copy(details = outcome.details, loading = false, taggedCreators = taggedCreators(outcome.details.metadata.tags, id))
                is FetchOutcome.Cached -> page.copy(details = outcome.details, loading = false, taggedCreators = taggedCreators(outcome.details.metadata.tags, id))
                // Started on opening it: the player stops trying too.
                is FetchOutcome.Unavailable -> page.copy(loading = false, gone = true, problem = outcome.reason, playing = false, playback = null, playbackProblem = null)
                is FetchOutcome.Failed -> page.copy(loading = false, problem = outcome.error.message ?: "The platform didn't answer")
            }
        }
        updatePage(id) { it.copy(following = followed(it)) }
        videoStack.lastOrNull { it.id == id }?.let(::lookUpPictures)
        findRelated(id)
    }

    /**
     * Related videos where the platform sends none (the private one): the catalogue's videos that
     * share the most telling tags, or without a catalogue a search for the first performer, or
     * else for the video's rarest-looking tags.
     */
    private fun findRelated(id: PlatformId) {
        val page = videoStack.lastOrNull { it.id == id } ?: return
        val details = page.details ?: return
        if (details.related.isNotEmpty() || id.platform != vaultSite?.platform) return
        val tags = details.metadata.tags
        val related = try {
            val catalogue = openCatalogue()
            if (catalogue != null && tags.isNotEmpty()) {
                catalogue.matching(tags.associateWith { 1.0 }, RELATED_COUNT, exclude = setOf(id)).map { it.stub }
            } else {
                val query = page.creators.firstOrNull()?.name ?: tags.take(3).joinToString(" ")
                if (query.isBlank()) emptyList()
                else source.forPlatform(id.platform)?.search(query).orEmpty().filter { it.id != id }.take(RELATED_COUNT)
            }
        } catch (e: SourceException) {
            emptyList()
        }
        if (related.isNotEmpty()) updatePage(id) { p -> p.details?.let { p.copy(details = it.copy(related = related)) } ?: p }
    }

    /** Performers you follow (on the video's platform) whose name is among [tags]. */
    private fun taggedCreators(tags: List<String>, video: PlatformId): List<Creator> {
        val site = vaultSite ?: return emptyList()
        if (video.platform != site.platform || tags.isEmpty()) return emptyList()
        val given = tags.mapTo(HashSet()) { it.lowercase() }
        return following.filter { site.isPerformer(it.channel) }
            .filter { f -> f.name?.let { n -> nameVariants(n).any { it in given } } == true }
            .map { Creator(it.channel, it.name!!) }
    }

    /** How a name can appear as a tag: "candy love", "candy-love", "candylove". */
    private fun nameVariants(name: String): Set<String> = name.trim().lowercase().let { setOf(it, it.replace(' ', '-'), it.replace(" ", "")) }

    private fun followed(page: VideoPage): Set<PlatformId> = page.creators.mapNotNull { it.id }.filterTo(HashSet(), library::follows)

    /** Keeps what the page shows about its video in the library, so lists show it before any fetch. */
    private fun rememberPage(page: VideoPage) = library.remember(
        page.id, page.shownTitle, page.shownChannel, page.shownChannelName,
        page.details?.metadata?.isShort ?: false, page.shownDuration, page.shownUploadedAt,
    )

    /** Like, Not interested, or (the same again) neither, for the video on screen. */
    fun choose(state: VideoState) {
        val page = videoPage ?: return
        val next = if (page.state == state) null else state
        updatePage(page.id) { it.copy(state = next) }
        launchQuiet { rememberPage(page) }
        mark(listOf(page.id), next)
        launchQuiet { loadPicks() }
    }

    fun toggleLater() {
        val page = videoPage ?: return
        val saved = !page.inLibrary.savedForLater
        updatePage(page.id) { it.copy(inLibrary = it.inLibrary.copy(savedForLater = saved)) }
        launchQuiet {
            rememberPage(page)
            if (saved) library.saveForLater(page.id) else library.removeFromWatchLater(page.id)
            loadLater()
            loadPicks()
            message = if (saved) "Saved for later" else "Taken off watch later"
        }
    }

    /** Follows a channel or performer of the video on screen, or stops following them. */
    fun toggleFollow(creator: Creator) {
        val id = creator.id ?: return
        val follow = following.none { it.channel == id }
        // Every open page with them follows along.
        fun apply() {
            videoStack = videoStack.map { p ->
                if (p.creators.none { it.id == id }) p else p.copy(following = if (follow) p.following + id else p.following - id)
            }
        }
        apply()
        // Their page shows it at once too.
        following = if (follow) following + FollowedChannel(id, creator.name, followedAt = Instant.now()) else following.filter { it.channel != id }
        launchQuiet {
            if (follow) library.follow(id, creator.name) else library.unfollow(id)
            loadHome()
            message = if (follow) "Following ${creator.name}" else "Stopped following ${creator.name}"
        }
    }

    /** Plays the video on screen. */
    fun playPage() {
        val page = videoPage ?: return
        // Already playing here: Play has nothing more to do.
        if (page.playing && page.playbackProblem == null) return
        // Pressed Play: it counts at once, whether or not opening it had started it.
        startedByOpening -= page.id
        launchQuiet { rememberPage(page) }
        open(page.id)
        if (recordHistory) {
            updatePage(page.id) { it.copy(inLibrary = it.inLibrary.copy(watchCount = it.inLibrary.watchCount + 1, lastWatched = Instant.now())) }
        }
    }

    /** Refreshes the open pages after the library or likes changed elsewhere, e.g. a playlist dialog. */
    private fun refreshPages() {
        for (page in videoStack.distinctBy { it.id }) {
            val state = profiles.entries(profile).firstOrNull { it.video == page.id }?.state
            updatePage(page.id) { it.copy(state = state, inLibrary = library.about(page.id)) }
        }
    }

    var showThumbnails by mutableStateOf(settings.showThumbnails)
        private set

    var libraryGrid by mutableStateOf(settings.libraryGrid)
        private set

    fun showLibraryAsGrid(grid: Boolean) {
        settings.libraryGrid = grid
        libraryGrid = grid
    }

    var theme by mutableStateOf(settings.theme)
        private set

    /** The interface size the user chose; null means automatic. */
    var uiScale by mutableStateOf(settings.uiScale)
        private set

    fun changeUiScale(value: Float?) {
        settings.uiScale = value
        uiScale = value
    }

    /** The size actually used: the user's choice, or the automatic one. */
    val effectiveUiScale: Float get() = uiScale ?: autoUiScale

    private val autoUiScale by lazy { platform.automaticUiScale() }

    /** The private vault's look, kept inside the vault; null in the normal library, which follows [theme]. */
    var vaultLook by mutableStateOf(
        if (!isPrivate) null else library.preference(VAULT_LOOK)?.let { n -> VaultLook.entries.firstOrNull { it.name == n } } ?: VaultLook.NEON
    )
        private set

    fun changeVaultLook(look: VaultLook) {
        if (!isPrivate) return
        library.setPreference(VAULT_LOOK, look.name)
        vaultLook = look
    }

    /** True once Home's "Get started" was put away, kept per vault. */
    var guideHidden by mutableStateOf(library.preference(GUIDE_HIDDEN) == "true")
        private set

    fun hideGuide() {
        library.setPreference(GUIDE_HIDDEN, "true")
        guideHidden = true
    }

    /**
     * The welcome on screen, at a step: at first launch, with an empty library, from the start;
     * later, Get started's Import opens it at the Takeout steps. Null when it's not shown.
     */
    var welcome by mutableStateOf<WelcomeStep?>(null)
        private set
    /** The welcome is the one at first launch, which once closed doesn't come back. */
    var welcomeAtFirstLaunch by mutableStateOf(false)
        private set
    private var welcomeChecked = false

    /** At the first load: an empty main library that hasn't been welcomed is welcomed. */
    private fun checkWelcome() {
        if (welcomeChecked || isPrivate) return
        welcomeChecked = true
        if (settings.welcomeDone) return
        val empty = historySize == 0L && profileSize == 0 && following.isEmpty() && !imported && library.watchLater().isEmpty()
        if (empty) {
            welcomeAtFirstLaunch = true
            welcome = WelcomeStep.HELLO
        } else {
            // A library from before the welcome existed, or one that arrived another way.
            settings.welcomeDone = true
        }
    }

    /** The welcome from the start, from Settings (to go through it again, or after skipping it). */
    fun showWelcome() {
        settingsOpen = false
        welcomeAtFirstLaunch = true
        welcome = if (isPrivate) WelcomeStep.VAULT_HELLO else WelcomeStep.HELLO
    }

    fun welcomeTo(step: WelcomeStep) {
        welcome = step
    }

    // Updates (opt-in): Forage's latest release on GitHub, once a day.

    /** Whether to look for new versions: null until asked. Per device, never in the private vault. */
    var updateCheck by mutableStateOf(if (isPrivate) false else settings.updateCheck)
        private set

    /** A newer version than this one, while it hasn't been put away. */
    var availableUpdate by mutableStateOf<Update?>(null)
        private set

    /** How the last look went, for Settings ("Up to date", or why it couldn't look). */
    var updateStatus by mutableStateOf<String?>(null)
        private set

    /** Where the latest release is read from; tests give their own. */
    internal var fetchLatestRelease: () -> String? = Updates::fetchLatest

    fun changeUpdateCheck(on: Boolean) {
        if (isPrivate) return
        settings.updateCheck = on
        updateCheck = on
        if (on) checkForUpdates(manual = true) else availableUpdate = null
    }

    /** Looks for a new version: once a day by itself (when allowed), or now ([manual], from Settings). */
    fun checkForUpdates(manual: Boolean = false) {
        if (isPrivate || (!manual && updateCheck != true)) return
        val now = java.time.Instant.now().epochSecond
        if (!manual && now - settings.lastUpdateCheck < 20 * 3600) return
        updateStatus = "Looking for a new version…"
        launchQuiet {
            val found = try {
                fetchLatestRelease()?.let { Updates.newer(it, FORAGE_VERSION) { v -> Edition.releaseFile(v, platform.isMobile, windows = "win" in System.getProperty("os.name").lowercase()) } }
            } catch (e: Exception) {
                updateStatus = "Couldn't look for a new version (${e.message ?: e.javaClass.simpleName})"
                return@launchQuiet
            }
            settings.lastUpdateCheck = now
            updateStatus = if (found == null) "Forage $FORAGE_VERSION is the latest version" else "Forage ${found.version} is out"
            // A version put away on Home isn't mentioned there again; Settings still says it's out.
            availableUpdate = found?.takeIf { manual || it.version != settings.skippedUpdate }
        }
    }

    /** Home's note put away: this version isn't mentioned again. */
    fun skipUpdate() {
        availableUpdate?.let { settings.skippedUpdate = it.version }
        availableUpdate = null
    }

    /** The step the welcome was opened at later on (Get started, the library), for where Back goes. */
    private var welcomeOpenedAt: WelcomeStep? = null

    /** The steps for importing from YouTube, from Get started. */
    fun openTakeoutGuide() {
        welcomeOpenedAt = WelcomeStep.TAKEOUT
        welcome = WelcomeStep.TAKEOUT
    }

    /** The ways to bring a library in (Takeout, another app, another device), from the library. */
    fun openImportGuide() {
        welcomeOpenedAt = WelcomeStep.BRING
        welcome = WelcomeStep.BRING
    }

    /** Where Back goes from [step] within the welcome; null where it leaves the welcome (or, at its start, does nothing). */
    fun welcomeParent(step: WelcomeStep): WelcomeStep? {
        val fromChoices = welcomeAtFirstLaunch || welcomeOpenedAt == WelcomeStep.BRING
        return when (step) {
            WelcomeStep.BRING -> if (welcomeAtFirstLaunch) WelcomeStep.HELLO else null
            WelcomeStep.TAKEOUT, WelcomeStep.PAIR, WelcomeStep.APPS -> if (fromChoices) WelcomeStep.BRING else null
            WelcomeStep.PLAYER -> WelcomeStep.BRING
            WelcomeStep.VAULT_LOOK -> WelcomeStep.VAULT_HELLO
            WelcomeStep.VAULT_PLATFORMS -> WelcomeStep.VAULT_LOOK
            WelcomeStep.VAULT_EXTRAS -> if (Edition.vaultSite != null) WelcomeStep.VAULT_PLATFORMS else WelcomeStep.VAULT_LOOK
            WelcomeStep.HELLO, WelcomeStep.VAULT_HELLO -> null
        }
    }

    /**
     * A way in was chosen (an import started, paired, starting fresh): at first launch on a
     * computer, which player to use is next; otherwise the welcome is done.
     */
    fun welcomeChosen() {
        if (welcomeAtFirstLaunch && !platform.isMobile && welcome != WelcomeStep.PLAYER) welcome = WelcomeStep.PLAYER
        else closeWelcome()
    }

    fun closeWelcome() {
        welcome = null
        welcomeOpenedAt = null
        if (welcomeAtFirstLaunch) {
            // The vault's welcome comes once, as it's created; nothing to remember outside it.
            if (!isPrivate) settings.welcomeDone = true
            welcomeAtFirstLaunch = false
        }
    }

    /** Back within the welcome: a step back, or out of steps opened on their own. */
    fun welcomeBack() {
        val step = welcome ?: return
        if (step.first) return
        welcome = welcomeParent(step)
        if (welcome == null) closeWelcome()
    }

    fun changeTheme(value: Theme) {
        settings.theme = value
        theme = value
    }

    fun setThumbnails(on: Boolean) {
        settings.showThumbnails = on
        showThumbnails = on
    }

    // Library
    var sources by mutableStateOf<List<LibrarySource>>(listOf(LibrarySource.Liked, LibrarySource.History))
        private set
    var currentSource by mutableStateOf<LibrarySource>(LibrarySource.Liked)
        private set
    var query by mutableStateOf("")
    var stateFilter by mutableStateOf(StateFilter.ALL)
    var listSort by mutableStateOf(ListSort.RECENT)
        private set
    var libraryDialog by mutableStateOf<LibraryDialog?>(null)

    /** Whether videos opened from Forage go into the history; the "Pause history" switch. */
    var recordHistory by mutableStateOf(settings.recordHistory)
        private set

    fun changeRecordHistory(on: Boolean) {
        settings.recordHistory = on
        recordHistory = on
        message = if (on) "History is on again" else "History paused: videos you open aren't recorded"
    }

    fun sortList(sort: ListSort) {
        listSort = sort
        launchQuiet { loadRows() }
    }
    var rows by mutableStateOf<List<LibraryRow>>(emptyList())
        private set
    var selection by mutableStateOf<Set<PlatformId>>(emptySet())
        private set
    /** How many videos the profile likes. */
    var profileSize by mutableStateOf(0)
        private set
    var notInterestedSize by mutableStateOf(0)
        private set
    /** True while the vault has no videos at all, so the library can say how to start. */
    var libraryEmpty by mutableStateOf(false)
        private set
    var addDialogOpen by mutableStateOf(false)

    // Discover
    var picks by mutableStateOf<List<PickView>>(emptyList())
        private set
    var topics by mutableStateOf<List<Cluster>>(emptyList())
        internal set
    var discoverNote by mutableStateOf<String?>(null)
        private set
    /** True once [topics] reflects the profile as it is now. */
    var topicsCurrent by mutableStateOf(false)
        private set

    // Watch later
    var later by mutableStateOf<List<LaterItem>>(emptyList())
        private set
    var laterSort by mutableStateOf(LaterSort.RECENT)

    /** The queue in the chosen order; videos of unknown length go last when sorting by length. */
    val sortedLater: List<LaterItem> get() = sorted(later, laterSort)

    private fun sorted(items: List<LaterItem>, sort: LaterSort): List<LaterItem> = when (sort) {
        LaterSort.RECENT -> items.sortedByDescending { it.savedAt }
        // Stable, so a playlist's videos added at the same moment keep their order.
        LaterSort.OLDEST -> items.sortedBy { it.savedAt }
        LaterSort.SHORTEST -> items.sortedBy { it.durationSeconds ?: Long.MAX_VALUE }
    }

    // Status
    var job by mutableStateOf<Job?>(null)
        private set
    var message by mutableStateOf<String?>(null)

    /** A video taken off a list (swiped away), waiting [UNDO_SECONDS] for Undo before it's done. */
    class PendingRemoval(val id: PlatformId, val text: String, internal val commit: () -> Unit)

    /** The removal waiting for Undo, if any: its video is hidden from its list meanwhile. */
    var pendingRemoval by mutableStateOf<PendingRemoval?>(null)
        private set
    private var pendingRemovalJob: CoroutineJob? = null

    /**
     * Takes [id] off a list at once, saying [text] with Undo; [commit] does it a few seconds later
     * unless undone (or when another removal comes, or Forage closes). Waiting rather than undoing
     * after the fact works the same for every list: a history entry, once removed, couldn't be put back.
     */
    fun removeWithUndo(id: PlatformId, text: String, commit: () -> Unit) {
        commitPendingRemoval()
        val removal = PendingRemoval(id, text, commit)
        pendingRemoval = removal
        pendingRemovalJob = ownScope.launch {
            delay(UNDO_SECONDS * 1000)
            if (pendingRemoval === removal) commitPendingRemoval()
        }
    }

    /** Undo: the video comes back where it was, nothing was changed. */
    fun undoRemoval() {
        pendingRemovalJob?.cancel()
        pendingRemoval = null
    }

    /** Does the waiting removal now. */
    fun commitPendingRemoval() {
        val removal = pendingRemoval ?: return
        pendingRemovalJob?.cancel()
        pendingRemoval = null
        removal.commit()
    }

    /** The first time a phone shows videos that can be swiped: says so, once. */
    fun swipeTip() {
        if (settings.swipeTipShown || !platform.isMobile) return
        settings.swipeTipShown = true
        message = "Tip: swipe a video right or left for quick actions; ⋮ has them all"
    }

    /** Whether [id] is hidden from its list while its removal waits for Undo. */
    fun removing(id: PlatformId): Boolean = pendingRemoval?.id == id

    /**
     * A player quit with an error, with what it said last: shown until it's closed, in full and
     * copyable (a toast is gone before a long error can be read).
     */
    var playerFailure by mutableStateOf<String?>(null)

    /**
     * Whether one of Forage's dialogs (or the profile menu) is open: a video playing in a computer's
     * window steps aside meanwhile, since its picture would cover the dialog.
     */
    val dialogOpen: Boolean
        get() = settingsOpen || restoreOffer != null || profileMenuOpen || profileDialog != null ||
            libraryDialog != null || addDialogOpen || playerFailure != null

    /** Small tasks running without a progress bar, e.g. fetching details after feedback. */
    var background by mutableStateOf<String?>(null)
        private set
    private var backgroundCount = 0

    val visibleRows: List<LibraryRow>
        get() {
            val q = query.trim()
            // The state filter only applies where states are mixed: the history and playlists.
            val mixed = currentSource is LibrarySource.History || currentSource is LibrarySource.Playlist || currentSource == LibrarySource.All
            val filter = if (mixed) stateFilter else StateFilter.ALL
            return rows.filter { row ->
                filter.matches(row.state) && (q.isEmpty() ||
                    row.title?.contains(q, ignoreCase = true) == true || row.channelName?.contains(q, ignoreCase = true) == true)
            }
        }

    /** Loads everything shown on screen. */
    suspend fun reload(
        /** Starts the check of the subscriptions Home's row wants; not when Forage was started only for a check in the background. */
        refresh: Boolean = true,
    ) = withContext(io) {
        shortIds = library.shortIds()
        watchedIds = library.watchedIds()
        if (refresh && screen == Screen.HOME) refreshFeeds()
        loadSources()
        loadProfiles()
        loadRows()
        loadPicks()
        loadLater()
        positions = library.playbackPositions()
        if (isPrivate) {
            loadVaultYouTube()
            describeCatalogue()
            blockAds = library.preference(BLOCK_ADS) != "off"
            vaultBackgroundPlay = library.preference(VAULT_BACKGROUND_PLAY) == "on"
            AdBlocking.enabled = blockAds
        }
    }

    private fun loadSources() {
        val playlists = library.playlists().map { (name, size) -> LibrarySource.Playlist(name, size) }
        sources = listOf(LibrarySource.Liked, LibrarySource.History) + playlists + LibrarySource.NotInterested + LibrarySource.All
        playlistCovers = library.playlistCovers()
        if (currentSource !in sources) {
            // A playlist whose size changed is still the same playlist.
            val name = (currentSource as? LibrarySource.Playlist)?.name
            currentSource = playlists.firstOrNull { it.name == name } ?: LibrarySource.Liked
        }
    }

    fun selectSource(source: LibrarySource) {
        if (source != currentSource) listSort = ListSort.RECENT
        currentSource = source
        selection = emptySet()
        launchQuiet { loadRows() }
    }

    fun toggle(id: PlatformId) {
        selection = if (id in selection) selection - id else selection + id
    }

    fun selectVisible() { selection = selection + visibleRows.map { it.id } }

    fun clearSelection() { selection = emptySet() }

    /** Sets the profile state of the selected videos; null clears it. */
    fun markSelected(state: VideoState?) = mark(selection.toList(), state)

    /** Likes, rejects or (null) clears [ids]. Clears the selection afterwards. */
    fun mark(ids: List<PlatformId>, state: VideoState?) {
        if (ids.isEmpty()) return
        topicsCurrent = false
        launchQuiet {
            ids.forEach { library.remember(it) }
            profiles.mark(profile, ids, state)
            val count = if (ids.size == 1) "1 video" else "${ids.size} videos"
            message = when (state) {
                VideoState.LIKED -> "Liked $count"
                VideoState.NOT_INTERESTED -> "Marked $count not interested"
                null -> if (ids.size == 1) "Removed your choice for 1 video" else "Removed your choice for ${ids.size} videos"
            }
            selection = emptySet()
            loadRows()
            loadProfiles()
            refreshPages()
            if (state == VideoState.NOT_INTERESTED || state == null) loadUploads()
            if (state != null) fetchMissingDetails(ids)
        }
    }

    /**
     * A like counts right away, and its video's details follow in the background, since
     * recommendations need them. Big selections are left to "Fetch details", which shows progress.
     */
    private suspend fun fetchMissingDetails(ids: List<PlatformId>) {
        val missing = ids.filter { cache.video(it) == null }
        if (missing.isEmpty()) return
        if (missing.size > BACKGROUND_FETCH_LIMIT) {
            message = "${message.orEmpty()}. ${missing.size} still need details for recommendations: use \"Fetch details\""
            return
        }
        inBackground(if (missing.size == 1) "Fetching the video's details" else "Fetching details of ${missing.size} videos") {
            val summary = MetadataFetcher(source, cache).fetchAll(missing) { _, _ -> }
            loadRows()
            if (summary.failed > 0) message = "Couldn't fetch details of ${summary.failed} videos; \"Fetch details\" tries again"
        }
    }

    // Playlists and the history

    fun openAddToPlaylist(ids: List<PlatformId>) {
        if (ids.isNotEmpty()) libraryDialog = LibraryDialog.AddToPlaylist(ids)
    }

    /** Adds [ids] to a playlist, making it if it's new. Returns why it couldn't, or null. */
    fun addToPlaylist(name: String, ids: List<PlatformId>): String? {
        val clean = playlistName(name) ?: return "Give the playlist a name"
        libraryDialog = null
        launchQuiet {
            val added = library.addToPlaylist(clean, ids)
            selection = emptySet()
            loadSources()
            loadRows()
            if (openPlaylistName == clean) loadPlaylist()
            refreshPages()
            message = when {
                added == 0 -> "Already in \"$clean\""
                added == 1 -> "Added 1 video to \"$clean\""
                else -> "Added $added videos to \"$clean\""
            }
        }
        return null
    }

    /** Makes an empty playlist and shows it. Returns why it couldn't, or null. */
    fun createPlaylist(name: String): String? {
        val clean = playlistName(name) ?: return "Give the playlist a name"
        if (!library.createPlaylist(clean)) return "There's already a playlist called \"$clean\""
        libraryDialog = null
        loadSources()
        openPlaylist(clean)
        message = "Made \"$clean\". Add videos to it from their page, or from the history and your likes."
        return null
    }

    fun renamePlaylist(old: String, new: String): String? {
        val clean = playlistName(new) ?: return "Give the playlist a name"
        if (!library.renamePlaylist(old, clean)) return "There's already a playlist called \"$clean\""
        libraryDialog = null
        val wasOpen = (currentSource as? LibrarySource.Playlist)?.name == old
        loadSources()
        if (wasOpen) currentSource = sources.first { it is LibrarySource.Playlist && it.name == clean }
        if (openPlaylistName == old) openPlaylistName = clean
        refreshPages()
        message = "Renamed to \"$clean\""
        return null
    }

    fun deletePlaylist(name: String) {
        libraryDialog = null
        if (openPlaylistName == name) {
            openPlaylistName = null
            if (libraryView == LibraryView.PLAYLIST) libraryView = LibraryView.PLAYLISTS
        }
        launchQuiet {
            library.deletePlaylist(name)
            loadSources()
            loadRows()
            refreshPages()
            message = "Deleted \"$name\". Its videos are still in your library."
        }
    }

    /** Takes [ids] out of the playlist on screen. */
    fun removeFromPlaylist(ids: List<PlatformId>) {
        val playlist = (if (libraryView == LibraryView.PLAYLIST) openPlaylistName else null)
            ?: (currentSource as? LibrarySource.Playlist)?.name ?: return
        launchQuiet {
            library.removeFromPlaylist(playlist, ids)
            selection = emptySet()
            loadSources()
            loadRows()
            if (openPlaylistName == playlist) loadPlaylist()
            refreshPages()
            message = if (ids.size == 1) "Removed 1 video from \"$playlist\"" else "Removed ${ids.size} videos from \"$playlist\""
        }
    }

    /** Takes [ids] out of the history. */
    fun forget(ids: List<PlatformId>) = launchQuiet {
        library.forget(ids)
        positions = positions - ids.toSet()
        selection = emptySet()
        loadRows()
        message = if (ids.size == 1) "Removed 1 video from the history" else "Removed ${ids.size} videos from the history"
    }

    fun clearHistory() {
        libraryDialog = null
        launchQuiet {
            library.clearHistory()
            positions = emptyMap()
            loadRows()
            message = "Cleared the history. Your likes, playlists and watch later are unchanged."
        }
    }

    private fun playlistName(name: String) = name.trim().take(MAX_PLAYLIST_NAME).takeIf { it.isNotEmpty() }

    /** Fetches metadata for the selection, or for every undecided-but-relevant profile video when nothing is selected. */
    fun fetchDetails() {
        val ids = selection.toList().ifEmpty { rows.filter { !it.hasMetadata }.map { it.id }.take(FETCH_BATCH) }
        if (ids.isEmpty()) {
            message = "Every video here already has its details"
            return
        }
        fetchDetailsOf(ids)
    }

    /**
     * Fetches details for the videos of the queue or a playlist that have no title yet, in the
     * order shown, at most [FETCH_BATCH] at a time: an imported queue can hold thousands, which
     * would take hours at the pace the platform allows.
     */
    fun fetchMissing(items: List<LaterItem>) {
        val ids = items.filter { it.title == null }.map { it.id }.take(FETCH_BATCH)
        if (ids.isNotEmpty()) fetchDetailsOf(ids)
    }

    /** The names of the platforms [ids] are on ("YouTube", "YouTube and Pornhub"), for what's said while fetching. */
    private fun platformNames(ids: List<PlatformId>): String =
        ids.map { it.platform }.distinct().map { source.forPlatform(it)?.displayName ?: it }.joinToString(" and ").ifEmpty { source.displayName }

    private fun fetchDetailsOf(ids: List<PlatformId>) {
        runJob("Fetching details from ${platformNames(ids)}", ids.size) { update ->
            val job = currentCoroutineContext()[CoroutineJob]
            val summary = MetadataFetcher(source, cache).fetchAll(ids) { id, outcome ->
                if (job?.isActive == false) throw CancellationException("Stopped")
                val text = when (outcome) {
                    is FetchOutcome.Cached -> "cached"
                    is FetchOutcome.Fetched -> outcome.details.metadata.title
                    is FetchOutcome.Unavailable -> "gone: $id"
                    is FetchOutcome.Failed -> "failed: $id"
                }
                update(text)
            }
            selection = emptySet()
            loadRows()
            loadLater()
            loadPlaylist()
            buildString {
                append("Fetched ${summary.fetched}")
                if (summary.cached > 0) append(", ${summary.cached} already had details")
                if (summary.unavailable > 0) append(", ${summary.unavailable} no longer available")
                if (summary.failed > 0) append(", ${summary.failed} failed")
                if (summary.stoppedEarly) append(". ${platformNames(ids)} kept refusing; try again later to continue")
            }
        }
    }

    /**
     * Imports an export: a Takeout folder, or a file, told apart by its contents (a Takeout zip, or
     * NewPipe's, FreeTube's or LibreTube's export; see [AppExports]).
     */
    fun importFile(file: File) =
        if (file.isDirectory) importData(file.name) { TakeoutFolder.read(file) } else importFile(file.name) { file.inputStream() }

    /** Imports the export [open] opens (afresh each time it's called), wherever it comes from (a phone's file picker, say). */
    fun importFile(name: String, open: () -> java.io.InputStream) = importData(name) {
        AppExports.read(name, open, platform::scratchDatabase, File(dataDir, "import-tmp"))
    }

    private fun importData(name: String, read: () -> TakeoutData) = runJob("Importing $name") { _ ->
        val data = read()
        val summary = library.importTakeout(data)
        reload()
        describeImport(data.source, summary)
    }

    private fun describeImport(source: String, s: forage.core.library.ImportSummary): String {
        fun count(n: Int, one: String, many: String = one + "s") = "$n ${if (n == 1) one else many}"
        val parts = buildList {
            if (s.watchEvents > 0) add(count(s.watchEvents, "history entry", "history entries"))
            if (s.playlists.isNotEmpty()) add(count(s.playlists.size, "playlist"))
            if (s.subscriptions > 0) add(count(s.subscriptions, "subscription"))
            if (s.positions > 0) add("where you left off in ${count(s.positions, "video")}")
        }
        if (parts.isEmpty()) return "Nothing to import from $source in that file"
        val list = if (parts.size == 1) parts.single() else parts.dropLast(1).joinToString(", ") + " and " + parts.last()
        return "Imported from $source: $list." + if (s.watchEvents > 0 || s.playlists.isNotEmpty()) " Nothing was liked; that's up to you." else ""
    }

    // Profiles

    fun switchProfile(to: ProfileRef) {
        profileMenuOpen = false
        if (to.same(profile)) return
        profile = to
        settings.lastProfile = to.name
        // Everything shown belongs to the old profile until reloaded.
        topics = emptyList()
        topicsCurrent = false
        discoverNote = null
        picks = emptyList()
        selection = emptySet()
        launchQuiet {
            loadRows()
            loadPicks()
            loadProfiles()
            refreshPages()
            topicsQuietly()
        }
        message = "Switched to ${to.label}"
    }

    /** Why [name] can't be a taste's name (besides [except]'s own), or null. */
    private fun tasteNameProblem(name: String, except: ProfileRef? = null): String? = when {
        name.isEmpty() -> "Give the taste a name"
        name.length > 40 -> "Keep it under 40 characters"
        name.equals(ProfileStore.EVERYTHING, ignoreCase = true) || name == ProfileStore.DEFAULT -> "That name is Everything's"
        profiles.find(name)?.takeIf { !it.same(except) } != null -> "There's already a taste called \"$name\""
        else -> null
    }

    /** Videos to like in the next taste made (from "New taste…" under a held Like). */
    private var likesForNewTaste: List<PlatformId> = emptyList()

    /** Whether New taste will start with videos (a held Like's). */
    val newTasteHasLikes: Boolean get() = likesForNewTaste.isNotEmpty()

    /** New taste closed without making one: its videos are forgotten. */
    fun cancelNewTaste() {
        likesForNewTaste = emptyList()
        profileDialog = null
    }

    /** Opens New taste for a taste starting with [ids]. */
    fun newTasteWith(ids: List<PlatformId>) {
        likesForNewTaste = ids
        profileDialog = ProfileDialog.NEW
    }

    /** Creates a taste (with any videos [newTasteWith] gave it) and switches to it. Returns why it couldn't, or null. */
    fun createProfile(name: String, emoji: String? = null): String? {
        val clean = name.trim()
        tasteNameProblem(clean)?.let { return it }
        val created = profiles.setEmoji(profiles.profile(clean), emoji)
        likesForNewTaste.takeIf { it.isNotEmpty() }?.let { profiles.mark(created, it, VideoState.LIKED) }
        likesForNewTaste = emptyList()
        profileDialog = null
        switchProfile(created)
        loadProfiles()
        message = "Created ${created.label}. Like videos to give it a taste; they count in Everything too."
        return null
    }

    /** Renames the taste on screen and changes its emoji (Everything keeps its name). Returns why it couldn't, or null. */
    fun editTaste(name: String, emoji: String?): String? {
        var edited = profile
        if (!edited.isEverything) {
            val clean = name.trim()
            tasteNameProblem(clean, except = edited)?.let { return it }
            if (clean != edited.name) {
                edited = profiles.rename(edited, clean)
                settings.lastProfile = clean
            }
        }
        edited = profiles.setEmoji(edited, emoji)
        profile = edited
        profileDialog = null
        loadProfiles()
        return null
    }

    /**
     * A new taste from one of the topics of the taste on screen: its liked videos, named after it.
     * Stays on this taste; Discover's chips switch.
     */
    fun makeTasteFrom(topic: forage.core.recommend.Cluster) {
        val base = topic.label.replaceFirstChar { it.uppercase() }.take(40).trim()
        var name = base
        var n = 2
        while (tasteNameProblem(name) != null) name = "${base.take(36)} ${n++}"
        val ids = topic.videos.map { it.id }
        launchQuiet {
            val made = profiles.createWith(name, null, ids)
            loadProfiles()
            message = "Made the taste ${made.label} from ${ids.size} videos. Switch to it on Discover."
        }
    }

    /** Likes [ids] for [taste] (another than the one on screen, say), and so in Everything too. */
    fun likeInto(ids: List<PlatformId>, taste: ProfileRef) = launchQuiet {
        profiles.mark(taste, ids, VideoState.LIKED)
        if (taste.same(profile) || profile.isEverything) {
            topicsCurrent = false
            loadRows()
            refreshPages()
        }
        loadProfiles()
        fetchMissingDetails(ids)
        message = "Liked for ${taste.label}"
    }

    /** Deletes the open profile and switches to another. The last profile can't be deleted. */
    fun deleteProfile() {
        val doomed = profile
        // Everything stays: it holds every like.
        if (doomed.isEverything) return
        val next = profiles.profiles().firstOrNull { it.isEverything } ?: profiles.profiles().firstOrNull { !it.same(doomed) } ?: return
        profileDialog = null
        switchProfile(next)
        launchQuiet {
            profiles.delete(doomed)
            loadProfiles()
        }
        closeAllVideos()
        message = "Deleted ${doomed.label}. Its likes stay in Everything; the library and watch later queue are unchanged."
    }

    private fun loadProfiles() {
        // Everything first, then the tastes as made.
        profileList = profiles.profiles().sortedBy { !it.isEverything }.map { it to profiles.entries(it, VideoState.LIKED).size }
        // The one on screen as it's stored now (a name or emoji changed, here or on another device).
        profileList.firstOrNull { it.first.same(profile) }?.first?.let { if (it != profile) profile = it }
    }

    /** The platforms links can be added from in this vault, for the add dialog. */
    val linkPlatforms: String get() = source.displayName

    /**
     * Adds videos by their links (SPEC, Manual add), one or several separated by spaces or lines:
     * fetches their details and likes them. Returns why the text wasn't accepted, or null.
     */
    /**
     * A link opened from elsewhere (another app's YouTube link, a forage:// link from the browser, a
     * copied link): its video's page, playing where Forage plays videos itself. Says why not, or null.
     */
    fun openLink(text: String): String? {
        val id = linkedVideo(text) ?: return "That isn't a link to a video Forage can open"
        profileDialog = null
        profileMenuOpen = false
        settingsOpen = false
        // The video first, even on a first start: the welcome steps aside, without counting as seen.
        welcome = null
        welcomeOpenedAt = null
        showVideo(id)
        return null
    }

    /**
     * A link from elsewhere, opened where it belongs: a link of the vault's own site (Full) only ever
     * in the private vault (unlocked first if it isn't: the dialog asks, then it opens); any other
     * in the library on screen. Says why not, or null. On the main library's model.
     */
    fun openLinkAnywhere(text: String): String? {
        privateModel?.let { vault -> return vault.openLink(text) }
        val site = vaultSite
        val siteLink = site != null && offersPrivateVault && linkWords(text).any { site.parseLink(it) != null }
        if (!siteLink) return openLink(text)
        // Kept until the vault opens (or its dialog is closed), then opened there.
        pendingVaultLink = text
        privateError = null
        settingsOpen = false
        profileMenuOpen = false
        profileDialog = ProfileDialog.PRIVATE
        return null
    }

    /** A link of the vault's site waiting for the vault to be unlocked (see [openLinkAnywhere]). */
    var pendingVaultLink by mutableStateOf<String?>(null)

    /** [text]'s words as links: those inside forage:// links taken out. */
    private fun linkWords(text: String): List<String> =
        text.trim().split(Regex("\\s+")).map { word ->
            if (word.startsWith("forage:", ignoreCase = true)) {
                word.substringAfter(':').removePrefix("//").let { rest ->
                    if (rest.startsWith("http%3A", ignoreCase = true) || rest.startsWith("https%3A", ignoreCase = true)) {
                        runCatching { java.net.URLDecoder.decode(rest, Charsets.UTF_8) }.getOrNull() ?: rest
                    } else rest.replaceFirst(Regex("^(https?):/(?!/)"), "$1://")
                }
            } else word
        }

    /**
     * The video [text] links to: a link on a platform Forage knows, also inside a forage:// link
     * (`forage://https://…`, or with the link encoded, as a browser button sends it); null if none.
     */
    fun linkedVideo(text: String): PlatformId? =
        linkWords(text).firstNotNullOfOrNull { word ->
            // Only what looks like a link: a bare video ID is any 11-letter word ("programming").
            if ('/' !in word && ':' !in word) null else source.parseLink(word)
        }

    /** A video link found on the clipboard, offered for opening (in the status area, with Open). */
    class LinkOffer(val id: PlatformId, val text: String)

    var linkOffer by mutableStateOf<LinkOffer?>(null)
        private set
    private var lastClipboard: String? = null
    private var linkOfferJob: CoroutineJob? = null

    /**
     * The clipboard as Forage comes to the front (a computer: copy a YouTube link anywhere, switch
     * to Forage): a video link there is offered once, for a while; the same text never again.
     */
    fun offerCopiedLink(clipboard: String?) {
        val text = clipboard?.trim()?.takeIf { it.isNotEmpty() && it.length <= 2000 } ?: return
        if (text == lastClipboard) return
        lastClipboard = text
        val id = linkedVideo(text) ?: return
        if (videoPage?.id == id) return
        val title = cache.video(id)?.metadata?.title ?: library.video(id)?.title
        val offer = LinkOffer(id, if (title != null) "Open the copied \"${title.take(60)}\"?" else "Open the copied video link?")
        linkOffer = offer
        linkOfferJob?.cancel()
        linkOfferJob = ownScope.launch {
            delay(LINK_OFFER_SECONDS * 1000)
            if (linkOffer === offer) linkOffer = null
        }
    }

    /** Opens the offered video. */
    fun openLinkOffer() {
        val offer = linkOffer ?: return
        linkOffer = null
        welcome = null
        showVideo(offer.id)
    }

    fun dismissLinkOffer() {
        linkOffer = null
    }

    fun addByLink(text: String): String? {
        val words = text.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return "Paste a link first"
        val ids = words.map { source.parseLink(it) }
        val unknown = words.filterIndexed { i, _ -> ids[i] == null }
        if (unknown.isNotEmpty()) {
            return if (words.size == 1) "That doesn't look like a link to a video on $linkPlatforms"
            else "${unknown.size} of these aren't video links Forage knows, e.g. ${unknown.first().take(60)}"
        }
        val found = ids.filterNotNull().distinct()
        // A link from the private site's Shorties feed is to an upright video: its page opens upright.
        words.forEachIndexed { i, word -> if ("/shorties/" in word) ids[i]?.let { shapes.putIfAbsent(it, 9f / 16f) } }
        closeAddDialog()
        runJob(if (found.size == 1) "Adding a video" else "Adding ${found.size} videos", found.size) { update ->
            val titles = ArrayList<String>()
            val reached = HashSet<PlatformId>()
            var missing = 0
            MetadataFetcher(source, cache).fetchAll(found) { id, outcome ->
                reached += id
                val details = when (outcome) {
                    is FetchOutcome.Fetched -> outcome.details
                    is FetchOutcome.Cached -> outcome.details
                    else -> null
                }
                val v = details?.metadata
                if (v == null) missing++ else titles += v.title
                library.remember(id, v?.title, v?.channel, v?.channelName, v?.isShort ?: false, v?.durationSeconds, v?.uploadedAt)
                update(v?.title ?: "no details yet: $id")
            }
            // Videos the fetch never reached (it stops after repeated failures) still go in, without details.
            found.filter { it !in reached }.forEach { library.remember(it, null, null, null, false, null, null); missing++ }
            profiles.mark(profile, found, VideoState.LIKED)
            topicsCurrent = false
            // Show them where they now are.
            currentSource = LibrarySource.Liked
            loadRows()
            loadProfiles()
            when {
                found.size == 1 && titles.size == 1 -> "Liked \"${titles.single()}\""
                found.size == 1 -> "Liked the video; its details couldn't be fetched yet (Fetch details)"
                missing == 0 -> "Liked ${found.size} videos"
                else -> "Liked ${found.size} videos; $missing still need details (Fetch details)"
            }
        }
        return null
    }

    // The private platform's catalogue (SPEC, "Sensitive platforms"): its embed dump, imported into an
    // index file of its own. It holds only the site's public catalogue, so it isn't encrypted.

    private val catalogueFile = File(dataDir, "catalogues/${vaultSite?.platform ?: "none"}.db")
    private var catalogue: SiteCatalogue? = null
    private val catalogueLock = Any()

    /** Whether this vault can use a catalogue: the private one, which offers the platform. */
    val offersCatalogue: Boolean get() = isPrivate && vaultSite?.let { site -> searchPlatforms.any { it.first == site.platform } } == true

    /** What the catalogue holds, e.g. "4.6 million videos, imported 18 Nov 2026"; null when there is none. */
    var catalogueInfo by mutableStateOf<String?>(null)
        private set

    /** The catalogue if there is a usable one; one an older Forage built is left alone until it's imported again. */
    private fun openCatalogue(): SiteCatalogue? = openAnyCatalogue()?.takeIf { it.current }

    private fun openAnyCatalogue(): SiteCatalogue? = synchronized(catalogueLock) {
        val site = vaultSite
        if (!isPrivate || site == null) return null
        if (catalogue == null && catalogueFile.isFile) catalogue = runCatching { site.openCatalogue(catalogueFile, platform.sqlFiles) }.getOrNull()
        catalogue
    }

    private fun closeCatalogue() = synchronized(catalogueLock) {
        catalogue?.close()
        catalogue = null
    }

    private fun describeCatalogue() {
        val c = openAnyCatalogue()
        catalogueInfo = if (c != null && !c.current) "Imported by an older Forage: import the dump again to use it" else c?.let {
            val count = if (it.size >= 1_000_000) "%.1f million".format(it.size / 1e6) else "%,d".format(it.size)
            val date = java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy")
                .format(java.time.Instant.ofEpochSecond(it.importedAt).atZone(java.time.ZoneId.systemDefault()))
            "$count videos, imported $date"
        }
    }

    /** Asks for the dump (or a catalogue made on another device) and imports it. */
    fun chooseCatalogueFile() = platform.chooseFile(
        "Choose the downloaded embed dump (${vaultSite?.dumpFileName}), or a catalogue made on another device (${catalogueFile.name})",
        listOf("zip", "db"),
        ::importCatalogue,
    )

    /**
     * Imports the site's embed dump (the downloaded zip) as the catalogue, replacing any earlier
     * one when done; or takes over a catalogue another device already made (its pornhub.db), for
     * phones without the memory to import the dump themselves.
     */
    fun importCatalogue(file: PickedFile) {
        val site = vaultSite ?: return
        settingsOpen = false
        runJob("Importing the catalogue") { update ->
            val head = file.open().use { it.readNBytes(16) }
            if (head.decodeToString(0, minOf(head.size, 15)) == "SQLite format 3") {
                update("Copying ${file.name}")
                val incoming = File(catalogueFile.parentFile.apply { mkdirs() }, "${catalogueFile.name}.copying")
                file.open().use { input -> incoming.outputStream().use { input.copyTo(it, 1 shl 20) } }
                val usable = runCatching { site.openCatalogue(incoming, platform.sqlFiles).use { it.current && it.size > 0 } }.getOrDefault(false)
                if (!usable) {
                    incoming.delete()
                    return@runJob "${file.name} isn't a catalogue this version of Forage can use"
                }
                closeCatalogue()
                catalogueFile.delete()
                check(incoming.renameTo(catalogueFile)) { "Couldn't move the catalogue into place" }
                describeCatalogue()
                return@runJob "Took over the catalogue from ${file.name}: ${catalogueInfo.orEmpty()}"
            }
            val job = currentCoroutineContext()[CoroutineJob]
            var shown = -1
            val summary = try {
                site.importCatalogue(file.open, file.size, catalogueFile, progress = { share ->
                    val percent = (share * 100).toInt()
                    if (percent != shown) {
                        shown = percent
                        update("$percent % of ${file.name} read")
                    }
                }, cancelled = { job?.isActive == false }, beforeReplace = ::closeCatalogue, opener = platform.sqlFiles)
            } catch (e: CatalogueLayoutException) {
                return@runJob "${e.message}. Its layout: ${e.layout}"
            } catch (e: OutOfMemoryError) {
                return@runJob OUT_OF_MEMORY
            }
            describeCatalogue()
            "Imported %,d videos into the catalogue (%,d left out with under %,d views, %,d lines unreadable; layout: %s). The zip can go now."
                .format(summary.videos, summary.skippedFewViews, site.catalogueMinViews, summary.skippedUnreadable, summary.layout)
        }
    }

    /**
     * Downloads the dump from the site, imports it and deletes the zip. A download that breaks off
     * or is stopped continues where it stopped the next time.
     */
    fun downloadCatalogue() {
        val site = vaultSite ?: return
        settingsOpen = false
        runJob("Downloading the catalogue") { update ->
            val job = currentCoroutineContext()[CoroutineJob]
            val zip = File(catalogueFile.parentFile.apply { mkdirs() }, site.dumpFileName)
            var shown = -1L
            try {
                site.downloadDump(zip, progress = { done, total ->
                    val mb = done / 10_000_000
                    if (mb != shown) {
                        shown = mb
                        update("%.1f of %s GB".format(done / 1e9, total?.let { "%.1f".format(it / 1e9) } ?: "?"))
                    }
                }, cancelled = { job?.isActive == false })
            } catch (e: SourceException) {
                return@runJob e.message ?: "The download failed"
            }
            var percent = -1
            val summary = try {
                site.importCatalogue({ zip.inputStream() }, zip.length(), catalogueFile, progress = { share ->
                    val p = (share * 100).toInt()
                    if (p != percent) {
                        percent = p
                        update("Importing: $p %")
                    }
                }, cancelled = { job?.isActive == false }, beforeReplace = ::closeCatalogue, opener = platform.sqlFiles)
            } catch (e: CatalogueLayoutException) {
                return@runJob "${e.message}. Its layout: ${e.layout}"
            } catch (e: OutOfMemoryError) {
                return@runJob OUT_OF_MEMORY
            }
            zip.delete()
            describeCatalogue()
            "Downloaded and imported %,d videos into the catalogue.".format(summary.videos)
        }
    }

    fun removeCatalogue() = launchQuiet {
        closeCatalogue()
        catalogueFile.delete()
        catalogueInfo = null
        message = "Removed the catalogue; Discover uses searches only again"
    }

    // Search (SPEC, Manual add): find videos to add without leaving Forage for their links.

    /** The private vault's own site, where this version of Forage has one (Full); what's offered for it still needs the vault. */
    val vaultSite: VaultSite? get() = Edition.vaultSite

    /** Videos known to be Shorts (the platform's lists rarely say; see [checkShorts]). */
    var shortIds by mutableStateOf<Set<PlatformId>>(emptySet())
        private set

    /** Every video in the history, for the "Watched" label on thumbnails without a position. */
    var watchedIds by mutableStateOf<Set<PlatformId>>(emptySet())
        private set

    private fun withShortKnown(stub: VideoStub) = if (!stub.isShort && stub.id in shortIds) stub.copy(isShort = true) else stub

    /**
     * Asks the platform which of [videos] are Shorts, in the background: only those up to three
     * minutes long (no Short is longer) not asked before, the answer kept for good. [then] runs
     * when something was found out.
     */
    private fun checkShorts(videos: List<Pair<PlatformId, Long?>>, then: () -> Unit = {}) {
        val candidates = videos.filter { (id, length) -> length != null && length in 1..MAX_SHORT_SECONDS && id !in shortIds }
        if (candidates.isEmpty()) return
        launchQuiet {
            val asked = withContext(Dispatchers.IO) { library.shortChecked(candidates.map { it.first }) }
            val found = ArrayList<PlatformId>()
            for ((id, _) in candidates.filter { it.first !in asked }.take(SHORT_CHECKS)) {
                val short = withContext(Dispatchers.IO) { runCatching { source.checkShort(id) }.getOrNull() } ?: continue
                library.noteShort(id, short)
                if (short) found += id
                delay(150)
            }
            if (found.isNotEmpty()) {
                shortIds = shortIds + found
                then()
            }
        }
    }

    /**
     * After a batch: picks that turn out to be Shorts move to the Shorts row, or, with Shorts not
     * shown, leave the batch.
     */
    private fun checkPickShorts() = checkShorts(picks.map { it.pick.video to it.pick.durationSeconds }) {
        if (!settings.showShorts) {
            val kept = profiles.picks(profile).filter { it.video !in shortIds }.mapIndexed { i, p -> p.copy(position = i + 1) }
            profiles.savePicks(profile, kept)
        }
        loadPicks()
    }

    /** Shorts switched on or off (Discover's chip, which search and Subscriptions follow too). */
    fun changeShowShorts(on: Boolean) {
        settings.showShorts = on
        launchQuiet { loadUploads() }
        if (on) loadSiteShorts()
        // The channels' Shorts tabs are looked up only while Shorts are shown.
        if (on) refreshFeeds(force = true)
    }

    /** Shorts from the channels you follow, newest first, not yet watched: Discover's Shorts row adds them. */
    val followedShorts: List<VideoStub>
        get() = if (!settings.showShorts) emptyList()
        else uploads.filter { it.video.isShort && it.video.id !in watchedIds }.map { it.video }.take(FOLLOWED_SHORTS)

    /**
     * Whether Shorts can turn up here: YouTube is among the platforms searched, or the vault's own
     * site has a feed of upright videos ([offersSiteShorts]).
     */
    val offersShorts: Boolean get() = searchPlatforms.any { it.first == Platforms.YOUTUBE } || offersSiteShorts

    /** The private vault's site has a feed of upright videos (its Shorties), which Discover shows in a row. */
    val offersSiteShorts: Boolean
        get() = isPrivate && vaultSite?.platform?.let { source.forPlatform(it) }
            ?.let { Capability.SHORTS_FEED in it.capabilities } == true

    /** The vault site's Shorties last fetched, not yet watched; empty until Discover asks with Shorts shown. */
    var siteShorts by mutableStateOf<List<VideoStub>>(emptyList())
        private set

    /** Why the site's Shorties couldn't be fetched, the last time they were asked for. */
    var siteShortsProblem by mutableStateOf<String?>(null)
        private set

    private var siteShortsAt: Instant? = null
    private var siteShortsLoading = false

    /**
     * Fetches the vault site's Shorties for Discover's row, with Shorts shown: once in a while
     * (their picture links expire), or again when [force]d (a new batch).
     */
    fun loadSiteShorts(force: Boolean = false) {
        if (!offersSiteShorts || !settings.showShorts || siteShortsLoading) return
        val at = siteShortsAt
        if (!force && at != null && java.time.Duration.between(at, Instant.now()) < SITE_SHORTS_FRESH) return
        siteShortsLoading = true
        launchQuiet {
            try {
                val found = runCatching { source.shortsFeed() }
                found.onSuccess { list ->
                    siteShorts = list
                    siteShortsProblem = null
                    siteShortsAt = Instant.now()
                    // Their pages open upright.
                    shortIds = shortIds + list.map { it.id }
                }.onFailure { e ->
                    if (e !is SourceException) throw e
                    siteShortsProblem = e.message
                }
            } finally {
                siteShortsLoading = false
            }
        }
    }

    /** The site's Shorties for Discover's row: not watched, and only while its platform is suggested. */
    val siteShortsShown: List<VideoStub>
        get() = if (!settings.showShorts || !offersSiteShorts || discoverPlatform == Platforms.YOUTUBE) emptyList()
        else siteShorts.filter { it.id !in watchedIds }

    /** A Short's upright picture, where its platform has one. */
    fun portraitThumbnailUrl(id: PlatformId): String? = source.portraitThumbnailUrl(id)

    /** The vault's own platform (the sensitive one), by name, for what's said about it. */
    val vaultPlatformName: String get() = allSearchPlatforms.firstOrNull { it.first != Platforms.YOUTUBE }?.second ?: "the site"

    private val allSearchPlatforms: List<Pair<String, String>> by lazy {
        ((source as? Sources)?.members ?: listOf(source))
            .filter { Capability.SEARCH in it.capabilities }.map { it.platform to it.displayName }
    }

    /**
     * The platforms this vault searches and recommends from, as (platform, name): in the private
     * vault the sensitive platform first, and YouTube only if it's used there ([vaultYouTube]).
     */
    val searchPlatforms: List<Pair<String, String>>
        get() = if (!isPrivate) allSearchPlatforms
        else allSearchPlatforms.filter { vaultYouTube || it.first != Platforms.YOUTUBE }.sortedBy { it.first == Platforms.YOUTUBE }

    /**
     * In the private vault, whether YouTube is used too, for videos to keep out of the main
     * library; off unless chosen (on for a vault that had YouTube videos before it was a choice).
     * Always true in the main library.
     */
    var vaultYouTube by mutableStateOf(true)
        private set

    fun changeVaultYouTube(on: Boolean) {
        // Without a site of its own (Standard), the vault is for YouTube.
        if (!isPrivate || Edition.vaultSite == null) return
        library.setPreference(VAULT_YOUTUBE, if (on) "on" else "off")
        vaultYouTube = on
        if (!on) changeDiscoverPlatform(null)
    }

    /** At the vault's first load: whether it uses YouTube, decided once from what's in it. */
    private fun loadVaultYouTube() {
        if (!isPrivate) return
        if (Edition.vaultSite == null) {
            vaultYouTube = true
            return
        }
        vaultYouTube = when (library.preference(VAULT_YOUTUBE)) {
            "on" -> true
            "off" -> false
            else -> {
                val has = library.knownVideoIds().any { it.platform == Platforms.YOUTUBE } ||
                    profiles.entries(profile).any { it.video.platform == Platforms.YOUTUBE } ||
                    library.following().any { it.channel.platform == Platforms.YOUTUBE }
                library.setPreference(VAULT_YOUTUBE, if (has) "on" else "off")
                has
            }
        }
    }

    private var chosenSearchPlatform by mutableStateOf(library.preference(SEARCH_PLATFORM)?.takeIf { it.isNotBlank() })

    /** The platform searched: the last one chosen (remembered per vault), else the first. */
    var searchPlatform: String?
        get() = chosenSearchPlatform?.takeIf { p -> searchPlatforms.any { it.first == p } }
        set(value) {
            chosenSearchPlatform = value
            library.setPreference(SEARCH_PLATFORM, value.orEmpty())
        }

    /** Discover's choice of platform where there are several (the vault with YouTube); null for all. */
    var discoverPlatform by mutableStateOf(library.preference(DISCOVER_PLATFORM)?.takeIf { it.isNotBlank() })
        private set

    fun changeDiscoverPlatform(platform: String?) {
        discoverPlatform = platform
        library.setPreference(DISCOVER_PLATFORM, platform.orEmpty())
    }

    /** The platforms Discover and quick picks suggest from; null for every one there is. */
    private fun suggestedPlatforms(): Set<String>? {
        if (!isPrivate) return null
        val usable = searchPlatforms.map { it.first }
        return discoverPlatform?.takeIf { it in usable }?.let { setOf(it) } ?: usable.toSet()
    }

    /** The source Discover searches: only the platforms suggested from. */
    private fun suggestingSource(): ExtractorSource {
        val platforms = suggestedPlatforms() ?: return source
        return platforms.singleOrNull()?.let { source.forPlatform(it) } ?: source
    }
    var searchResults by mutableStateOf<List<VideoStub>>(emptyList())
        private set
    var searching by mutableStateOf(false)
        private set
    var searchProblem by mutableStateOf<String?>(null)
        private set
    /** Videos from the results the profile likes, from just now or before. */
    var searchLiked by mutableStateOf<Set<PlatformId>>(emptySet())
        private set
    private var searchJob: CoroutineJob? = null

    fun searchVideos(query: String) {
        val q = query.trim()
        if (q.isEmpty()) return
        if (!hasSearched) {
            hasSearched = true
            settings.hasSearched = true
        }
        val platform = searchPlatform ?: searchPlatforms.firstOrNull()?.first ?: return
        val target = source.forPlatform(platform) ?: return
        searchJob?.cancel()
        searching = true
        searchProblem = null
        searchResults = emptyList()
        searchJob = ownScope.launch {
            try {
                val (results, included) = withContext(io) {
                    target.search(q) to profiles.entries(profile, VideoState.LIKED).mapTo(HashSet()) { it.video }
                }
                searchResults = results.map(::withShortKnown).filter { settings.showShorts || !it.isShort }
                checkShorts(results.map { it.id to it.durationSeconds }) {
                    searchResults = searchResults.map(::withShortKnown).filter { settings.showShorts || !it.isShort }
                }
                searchLiked = included
                if (results.isEmpty()) searchProblem = "Nothing found for \"$q\""
            } catch (e: CancellationException) {
                throw e
            } catch (e: SourceException) {
                searchProblem = e.message ?: "The search failed"
            } catch (e: Throwable) {
                searchProblem = "The search failed: ${e.message ?: e}"
            } finally {
                searching = false
            }
        }
    }

    /** Likes a search result, or takes the like back; its details follow in the background. */
    /** Not interested in a search result (swiped away): off the results, with Undo, then a negative example. */
    fun notInterestedFromSearch(stub: VideoStub) = removeWithUndo(stub.id, "Marked not interested") {
        searchResults = searchResults.filter { it.id != stub.id }
        creatorStack = creatorStack.map { p -> p.copy(lists = p.lists.mapValues { (_, l) -> l.copy(videos = l.videos.filter { it.id != stub.id }) }) }
        searchLiked = searchLiked - stub.id
        topicsCurrent = false
        launchQuiet {
            library.remember(stub.id, stub.title, stub.channel, stub.channelName, stub.isShort, stub.durationSeconds, stub.uploadedAt)
            profiles.mark(profile, listOf(stub.id), VideoState.NOT_INTERESTED)
            loadProfiles()
        }
    }

    fun likeFromSearch(stub: VideoStub) {
        if (stub.id in searchLiked) {
            searchLiked = searchLiked - stub.id
            launchQuiet {
                profiles.mark(profile, listOf(stub.id), null)
                topicsCurrent = false
                loadRows()
                loadProfiles()
            }
            return
        }
        searchLiked = searchLiked + stub.id
        launchQuiet {
            library.remember(stub.id, stub.title, stub.channel, stub.channelName, stub.isShort, stub.durationSeconds, stub.uploadedAt)
            profiles.mark(profile, listOf(stub.id), VideoState.LIKED)
            topicsCurrent = false
            loadRows()
            loadProfiles()
            message = "Liked \"${stub.title}\""
            fetchMissingDetails(listOf(stub.id))
        }
    }

    fun closeAddDialog() {
        addDialogOpen = false
    }

    // Topics

    private fun discoverer(embedder: Embedder, withSearch: Boolean = false, shownBefore: Map<PlatformId, Int> = emptyMap()) = Discover(
        cache, library, profiles, EmbeddingStore(db, embedder), detector(),
        suggestingSource().takeIf { withSearch }, RankingConfig(showShorts = settings.showShorts), searchCache, topicStore,
        // Each batch samples other likes to search and look around from.
        seed = System.nanoTime(),
        tagPlatforms = tagPlatforms,
        catalogues = openCatalogue()?.let { mapOf(it.platform to it) }.orEmpty(),
        platforms = suggestedPlatforms(),
        shownBefore = shownBefore,
    )

    /** Groups the profile into topics without running a whole Discover. */
    /**
     * Works out the topics of the taste on screen without saying so (for Home's card), once the
     * recommendation model is loaded and where they aren't current. Quick: the likes' embeddings
     * are stored. Nothing while a job runs, or with too few likes to group.
     */
    fun topicsQuietly() {
        if (topicsCurrent || !models.embedderReady || job != null) return
        val forTaste = profile
        launchQuiet {
            if (profiles.entries(forTaste, VideoState.LIKED).size < TOPIC_LIKES) return@launchQuiet
            val found = runCatching { discoverer(embedder()).topics(forTaste) }.getOrNull() ?: return@launchQuiet
            if (forTaste.same(profile) && !topicsCurrent) {
                topics = found
                topicsCurrent = true
            }
        }
    }

    /** The topic Your taste scrolls to as it opens (from a pick's reason), by name; null for the top. */
    var focusTopic by mutableStateOf<String?>(null)

    /** Your taste, at the topic called [label]. */
    fun openTopic(label: String) {
        focusTopic = label
        openLibrary(LibraryView.TASTE)
    }

    /** Home's card said once what topics are. */
    var tasteIntroShown by mutableStateOf(settings.tasteIntroShown)
        private set

    fun dismissTasteIntro() {
        settings.tasteIntroShown = true
        tasteIntroShown = true
    }

    fun loadTopics() {
        val liked = profiles.entries(profile, VideoState.LIKED).map { it.video }
        if (liked.none { cache.video(it) != null }) {
            message = "Like a few videos to see the topics they fall into"
            return
        }
        runJob("Grouping your likes into topics") { update ->
            update("Loading the models")
            val embedder = embedder(update)
            update("Grouping")
            topics = discoverer(embedder).topics(profile)
            topicsCurrent = true
            "Your likes fall into ${topics.count { !it.isVaried }} topics"
        }
    }

    /** The topic whose name is being edited, by index. */
    var renamingTopic by mutableStateOf<Int?>(null)

    /** Names a topic, or with null or a blank name gives it back its automatic label. */
    fun renameTopic(topic: Cluster, name: String?) {
        renamingTopic = null
        val clean = name?.trim()?.takeIf { it.isNotEmpty() }?.take(TopicStore.MAX_NAME)
        if (clean == topic.customName) return
        launchQuiet {
            topicStore.rename(profile, topic, clean)
            topics = topics.map { if (it.index == topic.index) it.copy(customName = clean) else it }
            message = if (clean == null) "Back to the automatic name: \"${topic.autoLabel}\"" else "Renamed to \"$clean\""
        }
    }

    /** Pins, mutes or (null) frees a topic; takes effect in the next batch. */
    fun setTopicPreference(topic: Cluster, preference: TopicPreference?) = launchQuiet {
        topicStore.set(profile, topic, preference)
        topics = topics.map { if (it.index == topic.index) it.copy(preference = preference) else it }
        message = when (preference) {
            TopicPreference.PINNED -> "Pinned \"${topic.label}\": it gets a few picks in every batch"
            TopicPreference.MUTED -> "Muted \"${topic.label}\": no more picks from it"
            null -> "\"${topic.label}\" is back to normal"
        }
    }

    // Discover

    /**
     * Finds recommendations: Discover's, from what each video is about, once the model is here and
     * there are likes with details to compare with; until then quick picks, at once (from the history,
     * those followed and what's related to the likes), while the model is got ready in the background,
     * after which Discover's take their place by themselves.
     */
    fun discover() {
        loadSiteShorts(force = true)
        if (models.downloaded && hasRankableLikes()) {
            runDiscover()
            return
        }
        runQuickPicks()
        if (!models.downloaded) prepareModels()
    }

    /** Likes Discover can compare with: liked, with details. */
    private fun hasRankableLikes() = profiles.entries(profile, VideoState.LIKED).any { cache.video(it.video) != null }

    /** The batch shown is quick picks (no model yet, or nothing to compare with yet). */
    var picksQuick by mutableStateOf(false)
        private set

    /** The recommendation model being got ready: what's happening, while it is. */
    var modelStatus by mutableStateOf<String?>(null)
        private set

    /** Why the model couldn't be got ready (offline, say); Find recommendations tries again. */
    var modelProblem by mutableStateOf<String?>(null)
        private set

    /** The batches before the one on screen, newest first, per profile, while Forage runs (see [shownBefore]). */
    private val earlierBatches = HashMap<Long, ArrayDeque<Set<PlatformId>>>()

    /**
     * The videos recent batches showed, with how many batches ago (1: the one on screen, kept from
     * the last run; older ones from this run of Forage), so a new batch shows others first.
     */
    private fun shownBefore(): Map<PlatformId, Int> {
        val shown = HashMap<PlatformId, Int>()
        profiles.picks(profile).forEach { shown[it.video] = 1 }
        earlierBatches[profile.id].orEmpty().forEachIndexed { i, batch -> batch.forEach { shown.putIfAbsent(it, i + 2) } }
        return shown
    }

    /** A new batch took the place of [shown]'s latest one, which becomes the one before. */
    private fun batchReplaced(shown: Map<PlatformId, Int>) {
        val last = shown.filterValues { it == 1 }.keys
        if (last.isEmpty()) return
        val batches = earlierBatches.getOrPut(profile.id) { ArrayDeque() }
        batches.addFirst(last)
        while (batches.size > EARLIER_BATCHES) batches.removeLast()
    }

    private fun runQuickPicks() = runJob("Finding quick picks") {
        val shown = shownBefore()
        val found = QuickPicks(
            cache, library, profiles, suggestingSource(), settings.showShorts, platforms = suggestedPlatforms(),
            shownBefore = shown, random = kotlin.random.Random(System.nanoTime()),
        ).run(profile)
        if (found.isNotEmpty()) batchReplaced(shown)
        loadPicks()
        checkPickShorts()
        discoverNote = if (found.isEmpty()) null else "${found.size} quick picks"
        topicsCurrent = false
        if (found.isEmpty()) "Nothing to pick from yet: import your history, follow a few channels or like a few videos"
        else "Found ${found.size} quick picks"
    }

    /** Waiting for Wi-Fi to download the model (a phone on mobile data, or offline). */
    var modelWaitsForWifi by mutableStateOf(false)
        private set

    /** Said yes to downloading the model over mobile data, for as long as the app is open. */
    private var modelOverMobileData = false
    private var modelAttempts = 0

    /**
     * Downloads (once) and loads the model in the background; then Discover's picks replace quick
     * ones. On a phone without Wi-Fi it waits for Wi-Fi, unless [downloadModelOverMobileData]; a
     * download that breaks off is tried again a few times, carrying on where it stopped.
     */
    fun prepareModels() {
        if (modelStatus != null || modelWaitsForWifi) return
        if (!modelOverMobileData && !platform.onUnmeteredNetwork()) {
            waitForWifi()
            return
        }
        modelStatus = "Getting the recommendation model ready"
        modelProblem = null
        launchQuiet {
            try {
                inBackground("Getting the recommendation model ready") {
                    // Downloading takes minutes: on the shared threads, not a private vault's one.
                    withContext(Dispatchers.IO) { models.embedder { modelStatus = it } }
                    embedder()
                }
                modelAttempts = 0
            } catch (e: CancellationException) {
                modelStatus = null
                throw e
            } catch (e: Exception) {
                val retry = ++modelAttempts < MODEL_ATTEMPTS
                modelProblem = "Couldn't get the recommendation model ready (${e.message ?: e.javaClass.simpleName}). " +
                    if (retry) "Trying again in a minute; quick picks meanwhile." else "Quick picks meanwhile; Find recommendations tries again."
                modelStatus = null
                if (retry) {
                    delay(60_000)
                    if (!models.downloaded) prepareModels()
                } else {
                    modelAttempts = 0
                }
                return@launchQuiet
            }
            modelStatus = null
            if (picksQuick && hasRankableLikes() && job == null) runDiscover()
        }
    }

    private fun waitForWifi() {
        modelWaitsForWifi = true
        launchQuiet {
            while (modelWaitsForWifi && !platform.onUnmeteredNetwork()) delay(15_000)
            if (modelWaitsForWifi) {
                modelWaitsForWifi = false
                prepareModels()
            }
        }
    }

    /** Downloads the model now, over mobile data if that's what there is. */
    fun downloadModelOverMobileData() {
        modelOverMobileData = true
        modelWaitsForWifi = false
        prepareModels()
    }

    private fun runDiscover() = runJob("Finding recommendations") { update ->
        update("Loading the models")
        val embedder = embedder(update)
        // Short: a phone shows two lines. Named after what is searched (the vault without YouTube: only its site).
        update(if (settings.searchYouTube) "Searching ${suggestingSource().displayName}" else "Ranking")
        try {
            val shown = shownBefore()
            val result = discoverer(embedder, settings.searchYouTube, shown).run(profile)
            batchReplaced(shown)
            val seconds = result.timings.values.sum() / 1000.0
            topics = result.clusters
            topicsCurrent = true
            discoverNote = buildList {
                add("${result.picks.size} picks from ${result.candidates} candidates in %.0f s".format(seconds))
                if (result.foreignLanguage > 0) add("${result.foreignLanguage} dropped for their language")
                if (result.withoutMetadata > 0) add("${result.withoutMetadata} liked videos still need details")
                if (result.fromCatalogue > 0) add("${result.fromCatalogue} from the catalogue")
                if (result.searchFailures.isNotEmpty()) add("${result.searchFailures.size} searches failed")
            }.joinToString(" · ")
            loadPicks()
            checkPickShorts()
            "Found ${result.picks.size} recommendations"
        } catch (e: EmptyProfileException) {
            "${e.message}. Like a few videos, then fetch their details."
        }
    }

    fun feedback(view: PickView, kind: Feedback) = launchQuiet {
        val id = view.pick.video
        library.remember(
            id, view.pick.title, view.pick.channel, view.pick.channelName,
            durationSeconds = view.pick.durationSeconds, uploadedAt = view.pick.uploadedAt,
        )
        val active = kind in view.feedback
        when (kind) {
            Feedback.LIKE -> if (active) profiles.mark(profile, listOf(id), null) else profiles.like(profile, id)
            Feedback.NOT_INTERESTED -> if (active) profiles.mark(profile, listOf(id), null) else profiles.notInterested(profile, id)
            Feedback.SAVED -> if (active) library.removeFromWatchLater(id) else library.saveForLater(id)
        }
        if (kind != Feedback.SAVED) topicsCurrent = false
        loadPicks()
        loadLater()
        loadProfiles()
        if (!active && kind != Feedback.SAVED) fetchMissingDetails(listOf(id))
    }

    // Watch later

    fun removeFromLater(id: PlatformId) = launchQuiet {
        library.removeFromWatchLater(id)
        loadLater()
        loadPicks()
    }

    /** Off the queue and into the watch history, so it isn't recommended again. */
    fun markWatched(item: LaterItem) = launchQuiet {
        library.markWatched(item.id)
        loadLater()
        loadPicks()
        message = "Marked \"${item.title ?: item.id}\" as watched"
    }

    /** Hands the video to the player, and notes it in the history unless that's paused. */
    fun open(id: PlatformId) {
        if (player == Player.IN_APP && Player.IN_APP in platform.players) return playHere(id)
        // A player that reports back (mpv) starts where the video was left off and says how far it got.
        val starting = "Opening in ${player.label}… getting the video can take a few seconds"
        val watching = if (platform.reportsBack(player, id)) {
            Watching(
                startAt = resumeFrom(id),
                position = { seconds, duration -> scope.launch { notePosition(id, seconds, duration) } },
                closed = { scope.launch { playerClosed(id) } },
                started = { scope.launch { if (message == starting) message = null } },
                stillStarting = {
                    scope.launch {
                        message = "${player.label} is still getting the video. If no window appears, it will say why here" +
                            (storage.playerLog?.let { "; everything it says is in ${it.path}" } ?: "")
                    }
                },
            )
        } else null
        try {
            platform.openVideo(id, source.watchUrl(id), player, storage.playerLog, { problem -> playerFailure = problem }, watching)
        } catch (e: Exception) {
            message = e.message
            return
        }
        notePlayed(id)
        // Until the player's window is up (yt-dlp first fetches the video), say it's on its way.
        if (watching != null) message = starting
        playerOpenWith = id.takeIf { watching != null }
        if (recordHistory) launchQuiet {
            library.recordWatch(id)
            if (currentSource == LibrarySource.History) loadRows()
        }
    }

    // Forage's own player (Android): the video plays on its page.

    /** True while the playing video fills the screen. */
    var playerFullscreen by mutableStateOf(false)

    /** Plays the video on its page, opening the page first where it isn't on screen. */
    private fun playHere(id: PlatformId, record: Boolean = true) {
        if (videoPage?.id != id) showVideo(id, play = false)
        updatePage(id) { it.copy(playing = true, playback = null, playbackProblem = null, playFrom = resumeFrom(id)) }
        launchQuiet {
            if (record && recordHistory) {
                library.recordWatch(id)
                if (currentSource == LibrarySource.History) loadRows()
            }
            val playback = try {
                source.playback(id) ?: throw SourceException("${source.forPlatform(id.platform)?.displayName ?: source.displayName} offers nothing Forage can play")
            } catch (e: SourceException.NotAvailable) {
                // Members only, private, removed: nothing to try again. The page says why on its
                // Play button, as when its details said so first ([VideoPage.gone]).
                updatePage(id) { it.copy(playing = false, playback = null, playbackProblem = null, gone = true, problem = e.message) }
                return@launchQuiet
            } catch (e: SourceException) {
                updatePage(id) { it.copy(playbackProblem = e.message ?: "It won't play here") }
                return@launchQuiet
            }
            updatePage(id) { it.copy(playback = playback.copy(watchUrl = playback.watchUrl ?: source.watchUrl(id))) }
        }
    }

    // Where videos were left off.

    /** Where to start [id]: a little before where it was left off, to pick up the thread; null for the start. */
    private fun resumeFrom(id: PlatformId): Long? =
        positions[id]?.takeIf { !it.finished }?.let { (it.seconds - RESUME_REWIND_SECONDS).coerceAtLeast(0) }?.takeIf { it > 0 }

    /** Whether Play carries on where [id] was left off: Forage's own player does, and so do players that report back. */
    fun resumes(id: PlatformId): Boolean =
        (player == Player.IN_APP && Player.IN_APP in platform.players) || platform.reportsBack(player, id)

    /** Where each video was left off in Forage's own player (or one that reports back); shown as a bar along its thumbnail. */
    var positions by mutableStateOf<Map<PlatformId, PlaybackPosition>>(emptyMap())
        private set

    /**
     * The player says how far into [id] it is. Kept from ten seconds in (unless the history is
     * paused); near the end, it's kept as watched to the end (a full bar on the thumbnail, Play from
     * the start), as YouTube shows it. Watching it again from the start shows the new position once
     * past ten seconds. A position for a video of another length (an ad before it, in an embedded
     * player) isn't the video's.
     */
    fun notePosition(id: PlatformId, seconds: Long, duration: Long) {
        if (!recordHistory || duration <= 0 || seconds < 0) return
        if (id in startedByOpening && seconds >= OPENED_COUNTS_AFTER_SECONDS) recordStartedWatch(id)
        val known = videoStack.lastOrNull { it.id == id }?.shownDuration
        if (known != null && known > 0 && kotlin.math.abs(known - duration) > maxOf(15, known / 20)) return
        when {
            PlaybackPosition.nearEnd(seconds, duration) -> {
                val position = PlaybackPosition.finished(duration)
                if (positions[id] == position) return
                positions = positions + (id to position)
                launchQuiet { library.savePlaybackPosition(id, position) }
            }
            seconds >= MIN_POSITION_SECONDS -> {
                val position = PlaybackPosition(seconds, duration)
                if (positions[id] == position) return
                positions = positions + (id to position)
                launchQuiet { library.savePlaybackPosition(id, position) }
            }
        }
    }

    /** Ad blocking in the embedded player: the private vault's setting, kept inside the vault. */
    var blockAds by mutableStateOf(true)
        private set

    fun changeBlockAds(on: Boolean) {
        // Written at once, as the vault's look is: locking right after mustn't lose it.
        library.setPreference(BLOCK_ADS, if (on) "on" else "off")
        blockAds = on
        AdBlocking.enabled = on
    }

    /** Plays [track] instead of the audio playing now (the original rather than a dub, say), from where it is. */
    fun chooseAudio(track: forage.core.source.AudioTrack) {
        val page = videoPage ?: return
        updatePage(page.id) { p -> p.copy(playback = p.playback?.copy(audioUrl = track.url)) }
    }

    /** Asks for the streams again after a problem; it's the same watch, so the history stays as it is. */
    fun retryPlayback() {
        val page = videoPage ?: return
        playHere(page.id, record = false)
    }

    /**
     * The phone turned sideways while a video plays on its page: it fills the screen, as on YouTube.
     * Not an upright one (a Short): sideways, it would only be smaller.
     */
    fun turnedSideways() {
        val page = videoPage ?: return
        if (page.playing && page.playback != null && page.playbackProblem == null && !upright(page)) playerFullscreen = true
    }

    /**
     * Whether [page]'s video stands upright: as its player says once playing, before that if it's
     * known to be a Short (a Short's page shows its upright picture).
     */
    fun upright(page: VideoPage): Boolean =
        page.aspect?.let { it < 1f } ?: (page.details?.metadata?.isShort == true || page.id in shortIds)

    /** True while an upright video plays: its full screen stays upright. */
    val playingUpright: Boolean get() = videoPage?.let { it.playing && upright(it) } == true

    /**
     * The shapes players reported while Forage runs, so a video's page opens in its shape the next
     * time (the private site's lists don't say which videos stand upright).
     */
    private val shapes = HashMap<PlatformId, Float>()

    /** The player says what shape [id]'s picture is. */
    fun noteShape(id: PlatformId, aspect: Float) {
        if (!aspect.isFinite() || aspect <= 0f) return
        shapes[id] = aspect
        if (videoPage?.id == id && videoPage?.aspect?.let { kotlin.math.abs(it - aspect) < 0.01f } == true) return
        updatePage(id) { it.copy(aspect = aspect) }
    }

    /** The player couldn't play it after all (a stream refused, say). */
    fun playbackFailed(id: PlatformId, problem: String) {
        updatePage(id) { it.copy(playbackProblem = problem) }
        playerFullscreen = false
    }

    /** Stops playing here; the page stays. */
    fun stopPlaying() {
        val page = videoPage ?: return
        playerFullscreen = false
        updatePage(page.id) { it.copy(playing = false, playback = null, playbackProblem = null) }
    }

    /** Shares the link of the video on screen, as the platform shares things. */
    fun sharePage() {
        val page = videoPage ?: return
        message = try {
            platform.share(page.shownTitle, source.watchUrl(page.id))
        } catch (e: Exception) {
            "Couldn't share it: ${e.message ?: e}"
        }
    }

    /** Hands the video on screen to another app after all (LibreTube, NewPipe, a browser). */
    fun playElsewhere() {
        val page = videoPage ?: return
        stopPlaying()
        try {
            platform.openVideo(page.id, source.watchUrl(page.id), Player.OTHER_APP, storage.playerLog, { problem -> message = problem })
        } catch (e: Exception) {
            message = e.message
            return
        }
        notePlayed(page.id)
    }

    // Back from the player: what was handed to a player, to ask about once Forage is in front again.

    /** A video handed to a player, and when. */
    data class Played(val id: PlatformId, val title: String?, val channelName: String?, val at: Instant)

    /** The video last handed to a player, until Forage comes back to the front. */
    private var lastPlayed: Played? = null

    /** The card offered for the video just watched: like it, turn it down, keep it. */
    var backFromPlayer by mutableStateOf<BackFromPlayer?>(null)
        private set

    /** The card's video and what's already true of it. */
    data class BackFromPlayer(val video: Played, val state: VideoState?, val savedForLater: Boolean)

    internal fun notePlayed(id: PlatformId, at: Instant = Instant.now()) {
        val m = cache.video(id)?.metadata
        val known = if (m == null) library.video(id) else null
        lastPlayed = Played(id, m?.title ?: known?.title, m?.channelName ?: known?.channelName ?: m?.extra?.get("performers"), at)
        backFromPlayer = null
    }

    /**
     * Forage is in front again (the phone switched back to it, the window got focus): offers the
     * card for the video last played, if it was handed off a while ago. A glance away doesn't count.
     */
    fun cameBack(now: Instant = Instant.now()) {
        val played = lastPlayed ?: return
        // A player that reports back says when it closed: looking at Forage meanwhile isn't coming back.
        if (playerOpenWith == played.id) return
        if (java.time.Duration.between(played.at, now) < java.time.Duration.ofSeconds(AWAY_SECONDS)) return
        lastPlayed = null
        val state = profiles.entries(profile).firstOrNull { it.video == played.id }?.state
        backFromPlayer = BackFromPlayer(played, state, later.any { it.id == played.id })
    }

    /** The video handed to a player that reports back, while that player is open. */
    private var playerOpenWith: PlatformId? = null

    /** That player closed: the card asks about the video (if it was open a while). */
    internal fun playerClosed(id: PlatformId, now: Instant = Instant.now()) {
        if (playerOpenWith == id) playerOpenWith = null
        cameBack(now)
    }

    fun dismissBackFromPlayer() {
        backFromPlayer = null
    }

    /** Like or Not interested from the card (null takes it back), which then closes. */
    fun answerBackFromPlayer(state: VideoState?) {
        val card = backFromPlayer ?: return
        mark(listOf(card.video.id), state)
        backFromPlayer = null
    }

    /** Later from the card (or, for a video from the queue, Watched: off the queue). */
    fun laterFromBackFromPlayer() {
        val card = backFromPlayer ?: return
        val id = card.video.id
        launchQuiet {
            if (card.savedForLater) {
                library.removeFromWatchLater(id)
                message = "Took \"${card.video.title ?: "the video"}\" off watch later"
            } else {
                library.saveForLater(id)
                message = "Saved \"${card.video.title ?: "the video"}\" for later"
            }
            loadLater()
            loadPicks()
        }
        backFromPlayer = null
    }

    fun playlistFromBackFromPlayer() {
        val card = backFromPlayer ?: return
        openAddToPlaylist(listOf(card.video.id))
        backFromPlayer = null
    }

    // Loading

    private fun loadRows() {
        val entries = profiles.entries(profile)
        val states = entries.associate { it.video to it.state }
        libraryEmpty = library.counts().first == 0L && states.isEmpty()
        profileSize = states.values.count { it == VideoState.LIKED }
        notInterestedSize = states.values.count { it == VideoState.NOT_INTERESTED }
        val videos: List<WatchedVideo> = when (val s = currentSource) {
            // Every list starts most recent first; [listSort] reorders it below.
            LibrarySource.History -> WatchHistory.select(library.events()).sortedByDescending { it.lastWatched ?: Instant.MIN }
            is LibrarySource.Playlist -> WatchHistory.select(library.events(s.name))
            LibrarySource.All -> {
                val watched = WatchHistory.select(library.events()).associateBy { it.video }
                library.allVideos().map { v ->
                    watched[v.id] ?: WatchedVideo(v.id, v.title, v.channel, v.channelName, 0, null, null, v.isShort)
                }
            }
            LibrarySource.Liked, LibrarySource.NotInterested -> {
                val wanted = if (s == LibrarySource.Liked) VideoState.LIKED else VideoState.NOT_INTERESTED
                val watched = WatchHistory.select(library.events()).associateBy { it.video }
                // Most recent decision first; entries come oldest first.
                entries.filter { it.state == wanted }.asReversed().map { e ->
                    watched[e.video] ?: WatchedVideo(e.video, null, null, null, 0, null, null, false)
                }
            }
        }
        val meta = cache.allMetadata()
        rows = toRows(videos, states, meta, entries.associate { it.video to it.changedAt }).let { recent ->
            when (listSort) {
                ListSort.RECENT -> recent
                ListSort.OLDEST -> recent.asReversed()
                ListSort.MOST_WATCHED -> recent.sortedByDescending { it.watchCount }
                ListSort.SHORTEST -> recent.sortedBy { it.durationSeconds ?: Long.MAX_VALUE }
            }
        }
        // Keep the selection to what still exists in this list.
        val ids = rows.mapTo(HashSet()) { it.id }
        selection = selection.filterTo(HashSet()) { it in ids }
        loadHome(entries, meta)
    }

    private fun toRows(
        videos: List<WatchedVideo>,
        states: Map<PlatformId, VideoState>,
        meta: Map<PlatformId, forage.core.source.VideoMetadata>,
        decided: Map<PlatformId, Instant?> = emptyMap(),
    ) =
        videos.map { v ->
            val m = meta[v.video]
            val known = if (m == null && (v.title == null || v.channelName == null)) library.video(v.video) else null
            LibraryRow(
                id = v.video,
                title = m?.title ?: v.title ?: known?.title,
                channelName = m?.channelName ?: v.channelName ?: known?.channelName ?: m?.extra?.get("performers")
                    ?: m?.let { taggedCreators(it.tags, it.id).firstOrNull()?.name },
                watchCount = v.watchCount,
                lastSeen = v.lastWatched,
                durationSeconds = m?.durationSeconds ?: known?.durationSeconds,
                isShort = m?.isShort == true || v.isShort,
                state = states[v.video],
                hasMetadata = m != null,
                decidedAt = decided[v.video],
            )
        }

    /** What Home and the library's overview show. */
    private fun loadHome(
        entries: List<forage.core.profile.ProfileEntry> = profiles.entries(profile),
        meta: Map<PlatformId, forage.core.source.VideoMetadata> = cache.allMetadata(),
    ) {
        val states = entries.associate { it.video to it.state }
        val watched = WatchHistory.select(library.events())
        recentlyWatched = toRows(watched.sortedByDescending { it.lastWatched ?: Instant.MIN }.take(HOME_ROW), states, meta)
        val byVideo = watched.associateBy { it.video }
        recentlyLiked = toRows(
            entries.filter { it.state == VideoState.LIKED }.asReversed().take(HOME_ROW).map { e ->
                byVideo[e.video] ?: WatchedVideo(e.video, null, null, null, 0, null, null, false)
            },
            states, meta,
        )
        historySize = library.watchedVideoCount()
        watchedIds = library.watchedIds()
        following = library.following()
        loadUploads()
        knownPictures()
        imported = library.counts().second > 0 || library.playlists().isNotEmpty()
        checkWelcome()
    }

    private fun loadPicks() {
        val states = profiles.entries(profile).associate { it.video to it.state }
        val saved = library.watchLater().toSet()
        val stored = profiles.picks(profile)
        picksQuick = stored.isNotEmpty() && stored.all { it.foundVia == QuickPicks.FOUND_VIA }
        picks = stored.map { p ->
            PickView(p, buildSet {
                if (states[p.video] == VideoState.LIKED) add(Feedback.LIKE)
                if (states[p.video] == VideoState.NOT_INTERESTED) add(Feedback.NOT_INTERESTED)
                if (p.video in saved) add(Feedback.SAVED)
            }, isShort = p.video in shortIds || cache.video(p.video)?.metadata?.isShort == true || library.video(p.video)?.isShort == true)
        }
    }

    private fun loadLater() {
        val meta = cache.allMetadata()
        // One read of the library instead of one per video: an imported queue holds thousands.
        val known = library.allVideos().associateBy { it.id }
        later = library.savedForLater().map { laterItem(it.id, it.savedAt, meta, known) }
    }

    // Running work

    private fun launchQuiet(block: suspend () -> Unit) {
        ownScope.launch {
            try {
                withContext(io) { block() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // Libraries with native code fail with Errors too; one failed task must not take the app down.
                message = "Something went wrong: ${e.message ?: e}"
            }
        }
    }

    private suspend fun inBackground(label: String, block: suspend () -> Unit) {
        synchronized(this) { backgroundCount++ }
        background = if (backgroundCount == 1) label else "$backgroundCount tasks running in the background"
        try {
            block()
        } finally {
            val left = synchronized(this) { --backgroundCount }
            background = when (left) {
                0 -> null
                1 -> "1 task running in the background"
                else -> "$left tasks running in the background"
            }
        }
    }

    /** Runs one long task at a time, reporting progress in [job] and its outcome in [message]. */
    private fun runJob(label: String, total: Int? = null, block: suspend (update: (String) -> Unit) -> String) {
        if (job != null) {
            message = "Wait for \"${job!!.label}\" to finish first"
            return
        }
        job = Job(label, total = total)
        var done = 0
        val update: (String) -> Unit = { detail ->
            if (total != null) done++
            job = Job(label, done, total, detail)
        }
        ownScope.launch {
            message = try {
                withContext(io) { block(update) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                "$label failed: ${e.message ?: e}"
            } finally {
                job = null
            }
        }
    }

    /** Closes the models and the database, folding pending changes into the database file. */
    fun close() {
        // A removal still waiting for Undo is done (it was meant).
        commitPendingRemoval()
        sync?.stop()
        models.close()
        runCatching { storage.close() }
    }

    /** Stops this model's work and, for the private vault, saves and drops the decrypted copy. */
    suspend fun shutdown() {
        saver?.cancel()
        ownScope.coroutineContext[CoroutineJob]?.cancel()
        withContext(io + NonCancellable) {
            storage.encrypted?.close()
            closeCatalogue()
        }
    }

    // The private vault, opened from the normal vault's model.

    /** Whether "Private profiles…" is offered: in the normal vault, on platforms that have a private vault. */
    val offersPrivateVault get() = !storage.isPrivate && platform.hasPrivateVault

    /** The open private vault, shown instead of this one while it's set. */
    var privateModel by mutableStateOf<AppModel?>(null)
        private set
    var privateError by mutableStateOf<String?>(null)
    var privateBusy by mutableStateOf(false)
        private set

    /** Set on a private vault's model: locks it and returns to the normal vault. */
    var onLock: (() -> Unit)? = null
        private set

    /**
     * Unlocks the private vault for [pin], or with [create] makes one (opening it instead if that
     * PIN has one already). The PIN is wiped from memory afterwards.
     */
    fun unlockPrivate(
        pin: CharArray,
        create: Boolean,
        /** Keep the PIN for unlocking with a fingerprint next time, once it has opened the vault. */
        rememberFingerprint: Boolean = false,
        /** The PIN came from the fingerprint: if it no longer opens anything, it's forgotten. */
        fromFingerprint: Boolean = false,
    ): CoroutineJob? {
        if (!offersPrivateVault || privateBusy) return null
        privateError = null
        privateBusy = true
        val keep = if (rememberFingerprint && platform.fingerprint != null) pin.copyOf() else null
        return scope.launch {
            try {
                val opened = withContext(Dispatchers.IO) {
                    val storage = try {
                        platform.openPrivateVault(dataDir, pin, create, settings)
                    } finally {
                        pin.fill('\u0000')
                    }
                    storage?.let {
                        // One thread for everything: the private vault's database is a single connection.
                        AppModel(
                            dataDir, scope, Dispatchers.IO.limitedParallelism(1), it, models, platform,
                            privateSourceFactory = privateSourceFactory, sourceFactory = privateSourceFactory,
                        ).also { vault -> vault.parentSync = sync }
                    }
                }
                if (opened == null) {
                    keep?.fill('\u0000')
                    if (fromFingerprint) {
                        // The PIN changed, or the vault went: the kept one is no use any more.
                        platform.fingerprint?.disable()
                        privateError = "The fingerprint's PIN doesn't unlock anything now: enter the PIN"
                    } else {
                        privateError = "Nothing unlocks with that PIN"
                    }
                } else {
                    // Asked to: the fingerprint confirms, and the PIN is kept for it.
                    keep?.let { pinToKeep ->
                        platform.fingerprint?.enable(pinToKeep) { kept, problem ->
                            pinToKeep.fill('\u0000')
                            message = if (kept) "Your fingerprint unlocks this vault from now on" else problem
                        }
                    }
                    opened.onLock = { lockPrivate() }
                    opened.reload()
                    // A vault just made: its own welcome (a PIN that opened an existing one finds it filled).
                    if (create && opened.historySize == 0L && opened.profileSize == 0 && opened.following.isEmpty()) {
                        opened.showWelcome()
                    }
                    opened.sync?.start()
                    privateModel = opened
                    // Unlocked for a link of the vault's site: it opens there now.
                    pendingVaultLink?.let { link ->
                        pendingVaultLink = null
                        opened.openLink(link)?.let { problem -> opened.message = problem }
                    }
                    profileDialog = null
                    profileMenuOpen = false
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: VaultDamagedException) {
                privateError = e.message
            } catch (e: Throwable) {
                privateError = "Couldn't open the private vault: ${e.message ?: e}"
            } finally {
                privateBusy = false
            }
        }
    }

    /** Locks the private vault: it disappears at once, then finishes saving in the background. */
    /** The vault opens with a fingerprint, where one is set up for it: asks for it, then unlocks with the kept PIN. */
    fun unlockWithFingerprint() {
        val fingerprint = platform.fingerprint?.takeIf { it.enabled } ?: return
        if (privateBusy) return
        privateError = null
        fingerprint.unlock { pin, problem ->
            if (pin != null) unlockPrivate(pin, create = false, fromFingerprint = true)
            else if (problem != null) privateError = problem
        }
    }

    fun lockPrivate(): CoroutineJob? {
        val open = privateModel ?: return null
        privateModel = null
        // Its sync stops first: nothing more arrives for a vault that's closing.
        open.sync?.stop()
        return scope.launch { open.shutdown() }
    }

    companion object {
        /** No Short is longer than this: longer videos aren't asked about. */
        private const val MAX_SHORT_SECONDS = 180L
        /** At most this many videos asked about being Shorts at a time. */
        private const val SHORT_CHECKS = 40
        /** Shorts kept from each followed channel's Shorts tab. */
        private const val SHORTS_PER_CHANNEL = 10
        /** Shorts from followed channels in Discover's Shorts row. */
        private const val FOLLOWED_SHORTS = 12

        /** How many batches before the last one a new batch remembers, to show other videos first. */
        private const val EARLIER_BATCHES = 2

        /** The site's Shorties are fetched again after this long (their picture links expire within a day). */
        private val SITE_SHORTS_FRESH: java.time.Duration = java.time.Duration.ofMinutes(30)
        /** Tries at getting the model ready (a minute apart) before waiting for Find recommendations. */
        private const val MODEL_ATTEMPTS = 5
        /** Likes beyond this many videos without details wait for "Fetch details". */
        private const val BACKGROUND_FETCH_LIMIT = 30
        /** How many videos a row on Home shows. */
        private const val HOME_ROW = 12
        private const val VAULT_LOOK = "vault.look"
        private const val VAULT_YOUTUBE = "vault.youtube"
        private const val SEARCH_PLATFORM = "search.platform"
        private const val DISCOVER_PLATFORM = "discover.platform"
        private const val BLOCK_ADS = "player.blockAds"
        private const val VAULT_BACKGROUND_PLAY = "player.background"
        private const val GUIDE_HIDDEN = "home.guideHidden"
        /** How many related videos a page shows where Forage finds them itself. */
        private const val RELATED_COUNT = 20
        /** Automatic backups kept: a week's worth. */
        const val KEPT_BACKUPS = 7

        /** Positions closer than this to the start aren't kept: that's barely started. */
        const val MIN_POSITION_SECONDS = 10L

        /** A video started by opening it counts as watched once it has played this long (an accidental tap doesn't). */
        const val OPENED_COUNTS_AFTER_SECONDS = 5L

        /** How long a copied link stays offered. */
        const val LINK_OFFER_SECONDS = 12L

        /** How long a removal waits for Undo. */
        const val UNDO_SECONDS = 5L

        /** Picking up a little before where it was left off. */
        const val RESUME_REWIND_SECONDS = 3L

        /** How long a video must have been away in a player before the "back from the player" card asks about it. */
        private const val AWAY_SECONDS = 15L
        /** Subscriptions are checked at most this often, unless asked. */
        private const val FEED_INTERVAL_MINUTES = 30L

        /** Topics are worked out by themselves (for Home) from this many likes on. */
        private const val TOPIC_LIKES = 5

        /** A creator's page asks for at most this many pages in a row that bring nothing to show. */
        private const val EMPTY_PAGES_IN_A_ROW = 5

        /** A bell rings for videos uploaded at most this long before they were found. */
        private const val BELL_MAX_AGE_DAYS = 3L

        /** The background check for bells skips those checked this recently (by a visit, say). */
        private const val BELL_RECHECK_MINUTES = 10L

        /** The background check waits this long at most for one already running. */
        private const val BELL_WAIT_MILLIS = 5 * 60_000L
        /** A pause between two channels, to be gentle with the platform. */
        private const val FEED_PAUSE_MILLIS = 400L
        /** How many videos one "Fetch details" on the queue or a playlist asks for. */
        const val FETCH_BATCH = 200
        private const val MAX_PLAYLIST_NAME = 60
        private const val OUT_OF_MEMORY = "Not enough memory on this device to import the dump. Import it on a computer instead, " +
            "then copy its catalogue (the catalogues folder in its Forage folder) here and choose it in Settings."
    }
}

/** The parts of Settings, in the order they're listed. */
enum class SettingsPage(val title: String) {
    PLAYBACK("Playback"),
    APPEARANCE("Appearance"),
    PRIVACY("Privacy"),
    CATALOGUE("Catalogue"),
    SYNC("Sync"),
    DATA("Backup & data"),
}

/**
 * The welcome's steps: hello, how to bring a library along, then the way chosen; on a computer,
 * the player. The private vault has its own: what it is, its look, its platforms, what makes it
 * work well.
 */
enum class WelcomeStep(val first: Boolean = false) {
    HELLO(first = true), BRING, TAKEOUT, APPS, PAIR, PLAYER,
    VAULT_HELLO(first = true), VAULT_LOOK, VAULT_PLATFORMS, VAULT_EXTRAS,
}

/** The private vault's sources: YouTube, and the vault's own site where this version has one. */
val defaultPrivateSources: () -> ExtractorSource = {
    Edition.vaultSite?.let { Sources(YouTubeSource(), it.newSource()) } ?: Sources(YouTubeSource())
}
