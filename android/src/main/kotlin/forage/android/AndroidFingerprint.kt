package forage.android

import android.app.Activity
import android.content.Context
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG
import android.hardware.biometrics.BiometricPrompt
import android.os.CancellationSignal
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import forage.app.FingerprintUnlock
import java.io.File
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The private vault's PIN, kept for unlocking it with a fingerprint: encrypted (AES-GCM) with a key
 * in Android's keystore that only a strong biometric releases, for each use, and that Android voids
 * once fingerprints are added or changed. The encrypted PIN sits in the app's files, never backed
 * up; without the key it's of no use.
 */
class AndroidFingerprint(private val context: Context, private val activity: () -> Activity?) : FingerprintUnlock {
    private val file = File(context.noBackupFilesDir, "vault-fingerprint.bin")
    private var kept by mutableStateOf(file.isFile)

    /** Asked as the vault's dialog opens: never lets a problem asking go further than "not available". */
    override val available: Boolean
        get() = runCatching {
            context.getSystemService(BiometricManager::class.java)?.canAuthenticate(BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS
        }.getOrDefault(false)

    override val enabled: Boolean get() = kept

    override fun enable(pin: CharArray, then: (kept: Boolean, problem: String?) -> Unit) {
        val cipher = try {
            deleteKey()
            Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, newKey()) }
        } catch (e: Exception) {
            return then(false, "Couldn't set up the fingerprint: ${e.message ?: e}")
        }
        // Copied: the caller wipes its PIN once this returns, before the fingerprint is given.
        val copy = pin.copyOf()
        ask(cipher, "Unlock the vault with your fingerprint", "Confirm to use it from now on") { confirmed, problem ->
            if (confirmed == null) {
                copy.fill('\u0000')
                return@ask then(false, problem)
            }
            try {
                val bytes = Charsets.UTF_8.encode(CharBuffer.wrap(copy)).let { b -> ByteArray(b.remaining()).also { b.get(it) } }
                val sealed = confirmed.doFinal(bytes)
                bytes.fill(0)
                val iv = confirmed.iv
                file.writeBytes(byteArrayOf(iv.size.toByte()) + iv + sealed)
                kept = true
                then(true, null)
            } catch (e: Exception) {
                then(false, "Couldn't set up the fingerprint: ${e.message ?: e}")
            } finally {
                copy.fill('\u0000')
            }
        }
    }

    override fun unlock(then: (pin: CharArray?, problem: String?) -> Unit) {
        val stored = runCatching { file.readBytes() }.getOrNull()
        val key = runCatching { existingKey() }.getOrNull()
        if (stored == null || stored.isEmpty() || key == null) {
            disable()
            return then(null, "The fingerprint isn't set up any more: enter the PIN")
        }
        val ivLength = stored[0].toInt()
        val cipher = try {
            Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, stored, 1, ivLength)) }
        } catch (e: KeyPermanentlyInvalidatedException) {
            // Fingerprints were added or changed since: Android voided the key, as it should.
            disable()
            return then(null, "Your fingerprints changed, so the vault needs its PIN once more")
        } catch (e: Exception) {
            return then(null, "The fingerprint didn't work: ${e.message ?: e}")
        }
        ask(cipher, "Unlock the private vault", null) { confirmed, problem ->
            if (confirmed == null) return@ask then(null, problem)
            try {
                val bytes = confirmed.doFinal(stored, 1 + ivLength, stored.size - 1 - ivLength)
                val chars = Charsets.UTF_8.decode(ByteBuffer.wrap(bytes))
                val pin = CharArray(chars.remaining()).also { chars.get(it) }
                bytes.fill(0)
                chars.clear()
                then(pin, null)
            } catch (e: Exception) {
                then(null, "The fingerprint didn't work: ${e.message ?: e}")
            }
        }
    }

    override fun disable() {
        file.delete()
        runCatching { deleteKey() }
        kept = false
    }

    /** The system's fingerprint prompt, the cipher unlocked once it's given; null with why, or null alone when cancelled. */
    private fun ask(cipher: Cipher, title: String, subtitle: String?, then: (Cipher?, String?) -> Unit) {
        val shown = activity() ?: return then(null, "Open Forage to use the fingerprint")
        val executor = context.mainExecutor
        try {
            showPrompt(shown, executor, cipher, title, subtitle, then)
        } catch (e: Exception) {
            then(null, "The fingerprint didn't work: ${e.message ?: e}")
        }
    }

    private fun showPrompt(shown: Activity, executor: java.util.concurrent.Executor, cipher: Cipher, title: String, subtitle: String?, then: (Cipher?, String?) -> Unit) {
        val prompt = BiometricPrompt.Builder(shown)
            .setTitle(title)
            .apply { subtitle?.let(::setSubtitle) }
            .setAllowedAuthenticators(BIOMETRIC_STRONG)
            .setNegativeButton("Use PIN", executor) { _, _ -> then(null, null) }
            .build()
        prompt.authenticate(BiometricPrompt.CryptoObject(cipher), CancellationSignal(), executor, object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                then(result.cryptoObject?.cipher, null)
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                // "Use PIN" goes to its own listener; cancelled is the prompt closed another way.
                val cancelled = errorCode == BiometricPrompt.BIOMETRIC_ERROR_CANCELED || errorCode == BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED
                then(null, if (cancelled) null else errString?.toString())
            }
        })
    }

    private fun keystore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun existingKey(): SecretKey? = keystore().getKey(ALIAS, null) as? SecretKey

    private fun deleteKey() = keystore().deleteEntry(ALIAS)

    private fun newKey(): SecretKey = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
        init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                // A strong fingerprint (or face) for every use, and void once they change.
                .setUserAuthenticationRequired(true)
                .setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
                .setInvalidatedByBiometricEnrollment(true)
                .build()
        )
    }.generateKey()

    private companion object {
        const val ALIAS = "forage-vault-fingerprint"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
