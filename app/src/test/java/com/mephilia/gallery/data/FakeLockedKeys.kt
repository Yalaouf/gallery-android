package com.mephilia.gallery.data

import java.security.KeyPair
import java.security.KeyPairGenerator
import javax.crypto.Cipher

/** Small keys keep the tests fast; the real ones are 2048 bits. */
private const val TEST_KEY_BITS = 1024

/**
 * Key pairs in memory standing in for the Android Keystore, which tests can't use. They count the slow private-key
 * operations, and can act as if Android erased a key pair or wants the screen lock checked again.
 */
class FakeLockedKeys : LockedKeys {
    private val pairs = HashMap<String, KeyPair>()

    /** The alias new files use. */
    var current = "test_1"

    /** Aliases Android "erased". */
    val lost = HashSet<String>()

    /** Whether every private-key operation asks for the screen lock again. */
    var needsAuth = false

    /** How many private-key operations were done. */
    var unwraps = 0

    override fun currentAlias(): String {
        pair(current)
        return current
    }

    override fun wrap(alias: String, key: ByteArray): ByteArray =
        Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding").apply { init(Cipher.ENCRYPT_MODE, pair(alias).public) }.doFinal(key)

    override fun unwrap(alias: String, wrapped: ByteArray): ByteArray {
        if (alias in lost) throw LockedKeyLostException()
        if (needsAuth) throw LockedKeyNeedsAuthException()
        unwraps++
        return Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding").apply { init(Cipher.DECRYPT_MODE, pair(alias).private) }.doFinal(wrapped)
    }

    override fun isLost(alias: String): Boolean = alias in lost

    private fun pair(alias: String): KeyPair =
        pairs.getOrPut(alias) { KeyPairGenerator.getInstance("RSA").apply { initialize(TEST_KEY_BITS) }.generateKeyPair() }
}
