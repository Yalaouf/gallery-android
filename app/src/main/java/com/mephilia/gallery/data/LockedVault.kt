package com.mephilia.gallery.data

import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * The keys of the locked folder while it's unlocked, in memory only: the content keys of its files, by the
 * digest of their wrapped form, and the master key of each key pair's keyring. [clear] forgets them all when the
 * folder is locked again.
 */
internal object LockedVault {
    /** Content keys, by [digest] of the wrapped key stored in the files' headers. */
    private val contentKeys = ConcurrentHashMap<String, ByteArray>()

    /** Master keys of the keyrings, by key pair alias. */
    private val masterKeys = ConcurrentHashMap<String, ByteArray>()

    /** The content key of the file with [header], or null if it isn't unlocked. */
    fun key(header: LockedHeader): ByteArray? = contentKeys[digest(header.wrappedKey)]

    /** Whether the content key [wrapped] is unlocked. */
    fun has(wrapped: ByteArray): Boolean = contentKeys.containsKey(digest(wrapped))

    /** Keeps [key], whose wrapped form is [wrapped]. */
    fun put(wrapped: ByteArray, key: ByteArray) {
        contentKeys[digest(wrapped)] = key
    }

    /** Keeps the content key stored under [digest] in a keyring. */
    fun putByDigest(digest: String, key: ByteArray) {
        contentKeys[digest] = key
    }

    /** The master key of [alias]'s keyring, or null if it isn't unlocked. */
    fun master(alias: String): ByteArray? = masterKeys[alias]

    /** Keeps the master key of [alias]'s keyring. */
    fun putMaster(alias: String, key: ByteArray) {
        masterKeys[alias] = key
    }

    /** Forgets every key, overwriting them first. */
    fun clear() {
        contentKeys.values.forEach { it.fill(0) }
        masterKeys.values.forEach { it.fill(0) }
        contentKeys.clear()
        masterKeys.clear()
    }

    /** The name a content key is kept under: the SHA-256 of its wrapped form, in hexadecimal. */
    fun digest(wrapped: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(wrapped).joinToString("") { "%02x".format(it) }
}
