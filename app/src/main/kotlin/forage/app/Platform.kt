package forage.app

import androidx.compose.ui.graphics.ImageBitmap
import forage.core.PlatformId
import forage.core.embedding.Embedder
import forage.core.language.LanguageDetector
import forage.core.sql.SqlFile
import java.io.File
import java.io.InputStream

/**
 * What differs between the desktop app and the Android app. The model and the screens are shared;
 * each app passes in its own implementation of this.
 */
interface Platform {
    /** True on phones and tablets: screens adapt to touch, and the system decides which app plays a video. */
    val isMobile: Boolean

    fun decodeImage(bytes: ByteArray): ImageBitmap

    /** Whether the embedding model is already on this device, so loading it needs no download. */
    fun embedderDownloaded(dataDir: File): Boolean

    /** Loads the embedding model, downloading it first if needed; [update] describes the progress. */
    fun loadEmbedder(dataDir: File, update: (String) -> Unit): Embedder

    /**
     * Whether a big download can go ahead without costing mobile data: on Wi-Fi or a wired network.
     * Computers don't tell, and are taken as always on one.
     */
    fun onUnmeteredNetwork(): Boolean = true

    /** The language detector, or null to leave the language filter out. */
    fun loadLanguageDetector(): LanguageDetector?

    /** The players offered in Settings; empty where the system picks the app. */
    val players: List<Player>

    /**
     * The player to recommend, and to choose by itself once it's set up: Forage's own on a phone,
     * mpv on a computer unless the platform says otherwise.
     */
    val recommendedPlayer: Player get() = if (isMobile) Player.IN_APP else Player.MPV

    /** Players offered but not yet tried widely on this platform: labelled "Experimental". */
    val experimentalPlayers: Set<Player> get() = emptySet()

    /** Why [player] can't be used right now, or null. */
    fun playerProblem(player: Player): String?

    /**
     * What the best player needs installed, with whether each part is there (the desktop's mpv:
     * mpv, yt-dlp, Deno); empty where nothing needs installing. Starts small processes: not on
     * the UI thread.
     */
    fun playerParts(): List<PlayerPart> = emptyList()

    /** Installs every missing part of [playerParts], saying what it's doing. Blocks; throws with a readable message. */
    fun installPlayerParts(update: (String) -> Unit) {}

    /**
     * Opens [url], the link to [id]. Throws with a readable message when it can't be opened;
     * [report] gets problems noticed later, such as a player quitting with an error. Players that
     * report back (see [reportsBack]) start where [watching] says and tell it how far they got.
     */
    fun openVideo(id: PlatformId, url: String, player: Player, log: File?, report: (String) -> Unit, watching: Watching? = null)

    /** Whether [player] says how far into [id] it got, and when it closes (mpv does). */
    fun reportsBack(player: Player, id: PlatformId): Boolean = false

    /** Opens [dir] in a file manager. False where that isn't possible. */
    fun openFolder(dir: File): Boolean

    /** Opens a web page in the browser; false where it can't. */
    fun openLink(url: String): Boolean

    /**
     * Shares a video's link: the phone's share sheet, or on a computer, the link to the clipboard.
     * Says what it did ("Link copied"), or null when there's nothing to say (the sheet shows).
     */
    fun share(title: String?, url: String): String?

    /** The text on the clipboard, for offering a copied video link (a computer); null where it isn't read. */
    fun clipboardText(): String? = null

    /** Opening YouTube links from other apps in Forage, where the system lets the user choose that (Android); null elsewhere. */
    val linkOpening: LinkOpening? get() = null

    /** Notifications of new uploads from those with a bell, where the device shows them; null where it can't. */
    val uploadNotices: UploadNotices? get() = null

    /** Unlocking the private vault with a fingerprint (or face), where the device can; null where it can't. */
    val fingerprint: FingerprintUnlock? get() = null

    /** The interface size to use when the user hasn't chosen one. */
    fun automaticUiScale(): Float

    /** Whether this platform has the private vault yet. */
    val hasPrivateVault: Boolean

    /**
     * Opens the private vault for [pin] (with [create], making one if that PIN has none), or
     * returns null when nothing unlocks with it. Throws VaultDamagedException for a vault that
     * can't be read. [settings] are the normal vault's, to start the private vault's in-memory
     * copy from. Each platform keeps its vaults its own way: the desktop seals a whole database,
     * Android encrypts page by page with SQLCipher.
     */
    fun openPrivateVault(dataDir: File, pin: CharArray, create: Boolean, settings: Settings): Storage?

    /**
     * Asks the user for a file with one of [extensions]; [chosen] gets it, perhaps later (a phone's
     * picker answers once the user is back), and isn't called when they cancel.
     */
    fun chooseFile(title: String, extensions: List<String>, chosen: (PickedFile) -> Unit)

    /** How this platform opens plain SQLite files, such as the catalogue. */
    val sqlFiles: SqlFile.Opener

    /** An empty database in memory, for putting a backup together before it's restored. */
    fun scratchDatabase(): app.cash.sqldelight.db.SqlDriver

    /**
     * Asks the user where to save a file called [name] (of [mimeType]); [chosen] gets where, perhaps
     * later, and isn't called when they cancel.
     */
    fun saveFile(title: String, name: String, mimeType: String, chosen: (SaveTarget) -> Unit)

    /** This device's name, for telling backups apart ("laptop", "Pixel 9"). */
    val deviceName: String?

    /**
     * Something that tells this installation from others even when the data folder was copied
     * (the machine's id, on Linux); null where that can't be known. Sync notices a library copied
     * in from elsewhere by it.
     */
    val installationId: String? get() = null

    /** Sync starts or stops listening on the network (Android lets broadcasts through to an app only while it asks). */
    fun listening(on: Boolean) {}

    /** What this device is, as other devices are told when syncing: "phone", "tablet" or "computer". */
    val deviceKind: String get() = if (isMobile) "phone" else "computer"
}

/** Where the user chose to save a file: its name, and how to write it. */
class SaveTarget(val name: String, val open: () -> java.io.OutputStream)

/**
 * A video handed to a player that reports back: where it should start (seconds in, or null for
 * the start), and what it's told: how far in it is now and then, and that the player closed.
 */
class Watching(
    val startAt: Long?,
    val position: (seconds: Long, duration: Long) -> Unit,
    val closed: () -> Unit,
    /** The player has begun playing (its first report of where it is). */
    val started: () -> Unit = {},
    /** The player is still getting the video after a while (its window not up yet). */
    val stillStarting: () -> Unit = {},
)

/** A file the user picked: its name and size, and how to read it (a phone's picker gives streams, not paths). */
class PickedFile(val name: String, val size: Long, val open: () -> InputStream)

/** One thing a player needs installed, e.g. mpv's yt-dlp, and whether it's there. */
data class PlayerPart(
    val id: String,
    val name: String,
    /** What it's for, in a sentence. */
    val purpose: String,
    val ready: Boolean,
    /** Where it is, or how it would be installed. */
    val detail: String?,
    /** Whether Forage can install it with a button. */
    val installable: Boolean,
    /** Installing it in a terminal instead. */
    val command: String?,
)

/**
 * The private vault's PIN kept on this device for unlocking it with a fingerprint: encrypted with a
 * key in the device's secure hardware that only a strong fingerprint or face unlock releases, and
 * that the device voids when fingerprints are added or changed. Only once switched on; its being on
 * shows a vault exists, which the vault otherwise never does.
 */
interface FingerprintUnlock {
    /** The device has a strong fingerprint (or face) unlock set up. */
    val available: Boolean

    /** A PIN is kept for it on this device. */
    val enabled: Boolean

    /** Keeps [pin] once the fingerprint confirms; [then] with null when kept, else why not (null too when cancelled: see [kept]). */
    fun enable(pin: CharArray, then: (kept: Boolean, problem: String?) -> Unit)

    /** Asks for the fingerprint, then hands over the kept PIN; null with why (or null when cancelled). */
    fun unlock(then: (pin: CharArray?, problem: String?) -> Unit)

    /** Forgets the kept PIN and its key. */
    fun disable()
}

/**
 * Links from other apps opening in Forage, as the system allows it: on Android only once the user
 * adds them in "Open by default" for Forage (YouTube's own app is the only one Android lets claim
 * YouTube's links by itself).
 */
interface LinkOpening {
    /** The addresses Forage takes links for, e.g. youtube.com and youtu.be. */
    val hosts: List<String>

    /** Those the system opens in Forage now: none until allowed. Asks the system each time. */
    fun openedHere(): Set<String>

    /** The system's page for allowing it. */
    fun openSettings()
}

/**
 * The system's notifications, for new uploads of those followed with a bell. Clicking one opens the
 * video in Forage. On Android they come from a check in the background too; a computer notifies
 * only while Forage is open.
 */
interface UploadNotices {
    /** Whether notifications may show now (on Android, only once allowed). */
    val allowed: Boolean

    /** Asks for notifications where the system wants that; [answer] gets whether they may show. */
    fun ask(answer: (Boolean) -> Unit) = answer(allowed)

    /** Shows one notification per upload, newest first. */
    fun show(uploads: List<NewUpload>)

    /** Checks for uploads with Forage closed, while someone has a bell ([on]), where the system allows that (Android). */
    fun checkInBackground(on: Boolean) {}
}

/** A new upload to notify of: the video, who it's by, and its picture's address. */
data class NewUpload(val video: forage.core.source.VideoStub, val creator: String, val pictureUrl: String?, val link: String)
