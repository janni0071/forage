package forage.desktop

import forage.app.AppModel
import forage.app.FingerprintUnlock
import forage.app.Models
import forage.app.Platform
import forage.core.PlatformId
import forage.core.source.Capability
import forage.core.source.ExtractorSource
import forage.core.source.SourceException
import forage.core.source.VideoDetails
import forage.core.source.VideoStub
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Unlocking the private vault with a fingerprint: switched on by choice, with the real key derivation. */
class FingerprintVaultTest {
    /** A fingerprint that always matches: keeps the PIN as given. */
    private class FakeFingerprint : FingerprintUnlock {
        var kept: String? = null
        override val available = true
        override val enabled get() = kept != null
        override fun enable(pin: CharArray, then: (Boolean, String?) -> Unit) {
            kept = String(pin)
            then(true, null)
        }
        override fun unlock(then: (CharArray?, String?) -> Unit) = then(kept?.toCharArray(), null)
        override fun disable() { kept = null }
    }

    private val dir = Files.createTempDirectory("forage-fingerprint").toFile()
    private val fingerprint = FakeFingerprint()
    private val phone = object : Platform by DesktopPlatform {
        override val fingerprint: FingerprintUnlock = this@FingerprintVaultTest.fingerprint
    }
    private val offline = object : ExtractorSource {
        override val platform = "youtube"
        override val capabilities = setOf(Capability.SEARCH)
        override fun video(id: PlatformId): VideoDetails = throw SourceException.NotAvailable("offline")
        override fun search(query: String): List<VideoStub> = emptyList()
        override fun watchUrl(id: PlatformId) = ""
    }
    private val model = AppModel(
        dir, CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined, DesktopStorage.plain(dir), Models(dir, phone), phone,
        privateSourceFactory = { offline },
    ) { offline }

    @AfterTest
    fun cleanUp() {
        model.close()
        dir.deleteRecursively()
    }

    private fun waitUntilIdle() = runBlocking {
        withTimeout(30_000) { while (model.privateBusy) kotlinx.coroutines.delay(20) }
    }

    private fun lock() = runBlocking { withTimeout(30_000) { model.lockPrivate()?.join() } }

    @Test
    fun `ticked once, the fingerprint unlocks the vault, and a PIN that no longer works is forgotten`() {
        // Created without the box: nothing kept.
        model.unlockPrivate("first words".toCharArray(), create = true)
        waitUntilIdle()
        assertNotNull(model.privateModel, model.privateError)
        assertFalse(fingerprint.enabled)
        lock()

        // Unlocked with the box ticked: the PIN is kept, once it has opened the vault.
        model.unlockPrivate("first words".toCharArray(), create = false, rememberFingerprint = true)
        waitUntilIdle()
        assertNotNull(model.privateModel)
        assertEquals("first words", fingerprint.kept)
        lock()

        // A wrong PIN with the box ticked keeps nothing new.
        model.unlockPrivate("wrong words".toCharArray(), create = false, rememberFingerprint = true)
        waitUntilIdle()
        assertNull(model.privateModel)
        assertEquals("first words", fingerprint.kept)

        // The fingerprint alone opens it.
        model.unlockWithFingerprint()
        waitUntilIdle()
        assertNotNull(model.privateModel, model.privateError)
        lock()

        // The kept PIN no longer opens anything (changed elsewhere): it's forgotten, and the PIN is asked for.
        fingerprint.kept = "outdated words"
        model.unlockWithFingerprint()
        waitUntilIdle()
        assertNull(model.privateModel)
        assertFalse(fingerprint.enabled)
        assertTrue(model.privateError!!.contains("enter the PIN"))
    }
}
