package com.mephilia.gallery.data

import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Start of the name of a key pair's wrapped master key. */
private const val MASTER_PREFIX = "master-"

/** Start of the name of a key pair's keyring. */
private const val RING_PREFIX = "keyring-"

/** Extension of the keyring files. */
internal const val KEYRING_EXTENSION = "bin"

/** Extension of a keyring file being written. */
private const val RING_TEMP_EXTENSION = "tmp"

/** Bytes of the keyring's nonce. */
private const val RING_NONCE_BYTES = 12

/** Bits of the keyring's authentication tag. */
private const val RING_TAG_BITS = 128

/** The keyring's cipher. */
private const val RING_CIPHER = "AES/GCM/NoPadding"

/** Name of the master key's algorithm. */
private const val RING_KEY_ALGORITHM = "AES"

/**
 * The keyrings of the locked folder in [dir]: for each key pair, the content keys already unwrapped, encrypted with
 * a master key that is itself wrapped by the key pair. Opening the folder then takes one use of the private key
 * (slow, in the phone's secure hardware) instead of one per file.
 *
 * A keyring is only a shortcut: every file keeps its own wrapped key, so a lost or damaged keyring costs time, never
 * a file.
 */
internal class LockedKeyring(private val dir: File, private val keys: LockedKeys) {
    /** Source of master keys and nonces. */
    private val random = SecureRandom()

    /**
     * The master key of [alias], unwrapped (or created) once and kept in [LockedVault]. Creating one needs no
     * fingerprint or screen lock, unwrapping one does.
     *
     * @throws LockedKeyLostException if the key pair was erased.
     * @throws LockedKeyNeedsAuthException if the fingerprint or screen lock wasn't checked recently.
     */
    fun master(alias: String): ByteArray {
        LockedVault.master(alias)?.let { return it }
        val file = masterFile(alias)
        val master = if (file.exists()) {
            keys.unwrap(alias, file.readBytes())
        } else {
            LockedFormat.newKey().also { writeAtomic(file, keys.wrap(alias, it)) }
        }
        LockedVault.putMaster(alias, master)
        return master
    }

    /** Loads [alias]'s keyring into [LockedVault], if there is one and it's readable. */
    fun load(alias: String, master: ByteArray) {
        val file = ringFile(alias)
        if (!file.exists()) return
        runCatching {
            val bytes = file.readBytes()
            val cipher = Cipher.getInstance(RING_CIPHER)
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(master, RING_KEY_ALGORITHM), GCMParameterSpec(RING_TAG_BITS, bytes, 0, RING_NONCE_BYTES))
            val json = JSONObject(String(cipher.doFinal(bytes, RING_NONCE_BYTES, bytes.size - RING_NONCE_BYTES)))
            json.keys().forEach { digest -> LockedVault.putByDigest(digest, Base64.getDecoder().decode(json.getString(digest))) }
        }
    }

    /** Saves [alias]'s keyring with the content [keys] (wrapped key digest to key), encrypted with [master]. */
    fun save(alias: String, master: ByteArray, keys: Map<String, ByteArray>) {
        val json = JSONObject()
        keys.forEach { (digest, key) -> json.put(digest, Base64.getEncoder().encodeToString(key)) }
        val nonce = ByteArray(RING_NONCE_BYTES).also(random::nextBytes)
        val cipher = Cipher.getInstance(RING_CIPHER)
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(master, RING_KEY_ALGORITHM), GCMParameterSpec(RING_TAG_BITS, nonce))
        writeAtomic(ringFile(alias), nonce + cipher.doFinal(json.toString().toByteArray()))
    }

    /** The aliases that have a keyring or a master key here. */
    fun aliases(): Set<String> = dir.listFiles().orEmpty()
        .filter { it.extension == KEYRING_EXTENSION }
        .mapNotNullTo(HashSet()) { file ->
            listOf(MASTER_PREFIX, RING_PREFIX).firstOrNull(file.name::startsWith)?.let { file.nameWithoutExtension.removePrefix(it) }
        }

    /** Deletes [alias]'s keyring and master key. */
    fun delete(alias: String) {
        masterFile(alias).delete()
        ringFile(alias).delete()
    }

    /** Where [alias]'s master key is stored, wrapped. */
    private fun masterFile(alias: String) = File(dir, "$MASTER_PREFIX$alias.$KEYRING_EXTENSION")

    /** Where [alias]'s keyring is stored. */
    private fun ringFile(alias: String) = File(dir, "$RING_PREFIX$alias.$KEYRING_EXTENSION")

    /** Writes [bytes] to [file] in one step: a crash leaves the old file or the new one, never half of one. */
    private fun writeAtomic(file: File, bytes: ByteArray) {
        val temp = File(dir, "${file.name}.$RING_TEMP_EXTENSION")
        FileOutputStream(temp).use { out ->
            out.write(bytes)
            out.fd.sync()
        }
        Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }
}
