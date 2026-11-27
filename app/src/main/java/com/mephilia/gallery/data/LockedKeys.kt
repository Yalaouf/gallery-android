package com.mephilia.gallery.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.security.keystore.UserNotAuthenticatedException
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.spec.MGF1ParameterSpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource

/** Name of the Android Keystore provider. */
private const val ANDROID_KEYSTORE = "AndroidKeyStore"

/** Start of the aliases of the locked folder's key pairs; the time of creation follows. */
private const val ALIAS_PREFIX = "locked_folder_"

/** Size of the key pairs. */
private const val RSA_KEY_BITS = 2048

/**
 * How long the private key can be used after the fingerprint or screen lock was checked. Opening the locked folder
 * unwraps the keys it needs right after the check, well within this time.
 */
private const val AUTH_TIMEOUT_SECONDS = 60

/** The cipher wrapping content keys. */
private const val RSA_OAEP = "RSA/ECB/OAEPWithSHA-256AndMGF1Padding"

/** Name of the key pairs' algorithm, for rebuilding a public key outside the Keystore. */
private const val RSA = "RSA"

/** OAEP with SHA-256, and SHA-1 for MGF1: the combination every Android Keystore supports. */
private val OAEP_SPEC = OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA1, PSource.PSpecified.DEFAULT)

/** The key pair protecting files is gone: Android erased it, for instance when the screen lock was removed. */
class LockedKeyLostException(cause: Throwable? = null) : Exception("The locked folder's key was erased", cause)

/** The fingerprint or screen lock must be checked again before the key pair can be used. */
class LockedKeyNeedsAuthException(cause: Throwable? = null) : Exception("Unlock the locked folder again", cause)

/**
 * The key pairs protecting the content keys of the locked folder's files. Wrapping uses the public key, so items
 * can be hidden while the folder is locked; unwrapping uses the private key, which never leaves the phone.
 */
interface LockedKeys {
    /** The alias of the key pair new files use, created if there is none or if Android erased the last one. */
    fun currentAlias(): String

    /** [key] encrypted with the public key of [alias]. */
    fun wrap(alias: String, key: ByteArray): ByteArray

    /**
     * The key [wrapped] by [alias].
     *
     * @throws LockedKeyLostException if the key pair was erased.
     * @throws LockedKeyNeedsAuthException if the fingerprint or screen lock wasn't checked recently.
     */
    fun unwrap(alias: String, wrapped: ByteArray): ByteArray

    /** Whether Android erased the key pair [alias], so the files it protects can't be opened anymore. */
    fun isLost(alias: String): Boolean
}

/**
 * Key pairs of the Android Keystore, bound to the fingerprint or screen lock: the private key can only be used
 * within [AUTH_TIMEOUT_SECONDS] of a check, even with full access to the phone. Adding a fingerprint keeps the key,
 * but Android erases it if the screen lock is removed, which makes the files it protects unreadable for good.
 *
 * Creating a key pair needs a screen lock.
 */
class KeystoreLockedKeys : LockedKeys {
    /** The Android Keystore. */
    private val keyStore: KeyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

    @Synchronized
    override fun currentAlias(): String {
        val newest = keyStore.aliases().toList()
            .filter { it.startsWith(ALIAS_PREFIX) }
            .maxByOrNull { it.removePrefix(ALIAS_PREFIX).toLongOrNull() ?: 0 }
        if (newest != null && isUsable(newest)) return newest
        return create()
    }

    override fun wrap(alias: String, key: ByteArray): ByteArray {
        val stored = keyStore.getCertificate(alias)?.publicKey ?: throw LockedKeyLostException()
        val publicKey = KeyFactory.getInstance(RSA).generatePublic(X509EncodedKeySpec(stored.encoded))
        return Cipher.getInstance(RSA_OAEP).apply { init(Cipher.ENCRYPT_MODE, publicKey, OAEP_SPEC) }.doFinal(key)
    }

    override fun unwrap(alias: String, wrapped: ByteArray): ByteArray {
        val privateKey = privateKey(alias) ?: throw LockedKeyLostException()
        val cipher = Cipher.getInstance(RSA_OAEP)
        try {
            cipher.init(Cipher.DECRYPT_MODE, privateKey, OAEP_SPEC)
        } catch (e: KeyPermanentlyInvalidatedException) {
            throw LockedKeyLostException(e)
        } catch (e: UserNotAuthenticatedException) {
            throw LockedKeyNeedsAuthException(e)
        }
        return cipher.doFinal(wrapped)
    }

    override fun isLost(alias: String): Boolean = !isUsable(alias)

    /**
     * Whether [alias] can still decrypt. Starting a decryption tells it without the fingerprint or screen lock:
     * Android refuses either because the key was erased, or because a check is needed.
     */
    private fun isUsable(alias: String): Boolean {
        val privateKey = privateKey(alias) ?: return false
        return try {
            Cipher.getInstance(RSA_OAEP).init(Cipher.DECRYPT_MODE, privateKey, OAEP_SPEC)
            true
        } catch (_: KeyPermanentlyInvalidatedException) {
            false
        } catch (_: UserNotAuthenticatedException) {
            true
        }
    }

    /** The private key of [alias], or null if it's gone. */
    private fun privateKey(alias: String): PrivateKey? = runCatching { keyStore.getKey(alias, null) as? PrivateKey }.getOrNull()

    /** Creates a key pair and returns its alias. */
    private fun create(): String {
        val alias = ALIAS_PREFIX + System.currentTimeMillis()
        val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(RSA_KEY_BITS)
            .setDigests(KeyProperties.DIGEST_SHA256)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_RSA_OAEP)
            .setUserAuthenticationRequired(true)
            .setUserAuthenticationParameters(
                AUTH_TIMEOUT_SECONDS,
                KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL,
            )
            .setInvalidatedByBiometricEnrollment(false)
            .build()
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, ANDROID_KEYSTORE).apply { initialize(spec) }.generateKeyPair()
        return alias
    }
}
