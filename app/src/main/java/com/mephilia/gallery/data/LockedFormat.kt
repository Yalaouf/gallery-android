package com.mephilia.gallery.data

import org.json.JSONObject
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.Channels
import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Plain bytes in each encrypted chunk of a file's content. */
internal const val CHUNK_SIZE = 64 * 1024

/** Bytes of the authentication tag added to each encrypted chunk. */
private const val TAG_BYTES = 16

/** Bits of the authentication tag, as the cipher takes it. */
private const val TAG_BITS = TAG_BYTES * Byte.SIZE_BITS

/** Random bytes starting every nonce of a file; the chunk's index completes it. */
private const val NONCE_PREFIX_BYTES = 8

/** Bytes of a whole nonce: the file's prefix, then a 32-bit index. */
private const val NONCE_BYTES = NONCE_PREFIX_BYTES + Int.SIZE_BYTES

/** Bytes of a content key (AES-256). */
private const val CONTENT_KEY_BYTES = 32

/** Index used in the nonce of the details, which no content chunk ever reaches. */
private const val META_INDEX = -1

/** Marks a chunk of content in the authenticated data. */
private const val KIND_CONTENT: Byte = 0

/** Marks the details in the authenticated data. */
private const val KIND_META: Byte = 1

/** Longest alias name stored in a header, which keeps its length in one byte. */
private const val MAX_ALIAS_BYTES = 255

/** Longest wrapped key stored in a header, which keeps its length in two bytes. */
private const val MAX_WRAPPED_BYTES = 0xFFFF

/** Largest details block read from a header, so a damaged length can't exhaust memory. */
private const val MAX_META_BYTES = 1 shl 20

/** Keeps the low 8 bits of a byte read as an Int. */
private const val BYTE_MASK = 0xFF

/** Bytes of the authenticated data: kind, last flag, then index. */
private const val AAD_BYTES = 2 + Int.SIZE_BYTES

/** The cipher of the content and the details. */
private const val AES_GCM = "AES/GCM/NoPadding"

/** Name of the content key's algorithm. */
private const val AES = "AES"

/** Starts every encrypted file of the locked folder, with the format's version. */
private val MAGIC = "GLK1".toByteArray(Charsets.US_ASCII)

/** JSON field of [LockedMeta.name]. */
private const val META_NAME = "name"

/** JSON field of [LockedMeta.mime]. */
private const val META_MIME = "mime"

/** JSON field of [LockedMeta.isVideo]. */
private const val META_VIDEO = "video"

/** JSON field of [LockedMeta.dateTaken]. */
private const val META_TAKEN = "taken"

/** JSON field of [LockedMeta.relativePath]. */
private const val META_PATH = "path"

/** JSON field of [LockedMeta.width]. */
private const val META_WIDTH = "w"

/** JSON field of [LockedMeta.height]. */
private const val META_HEIGHT = "h"

/** JSON field of [LockedMeta.durationMs]. */
private const val META_DURATION = "duration"

/**
 * What a locked file keeps about its item, encrypted with its content: enough to show it and to put it back where
 * it was. Someone reading the storage only sees numbered files.
 *
 * @param name its original file name.
 * @param relativePath its original folder.
 */
internal data class LockedMeta(
    val name: String,
    val mime: String,
    val isVideo: Boolean,
    val dateTaken: Long,
    val relativePath: String,
    val width: Int,
    val height: Int,
    val durationMs: Long,
) {
    /** These details as JSON bytes. */
    fun toBytes(): ByteArray = JSONObject().apply {
        put(META_NAME, name)
        put(META_MIME, mime)
        put(META_VIDEO, isVideo)
        put(META_TAKEN, dateTaken)
        put(META_PATH, relativePath)
        put(META_WIDTH, width)
        put(META_HEIGHT, height)
        put(META_DURATION, durationMs)
    }.toString().toByteArray()

    companion object {
        /** The details stored as JSON [bytes]. */
        fun fromBytes(bytes: ByteArray): LockedMeta = JSONObject(String(bytes)).run {
            LockedMeta(
                name = getString(META_NAME),
                mime = getString(META_MIME),
                isVideo = getBoolean(META_VIDEO),
                dateTaken = getLong(META_TAKEN),
                relativePath = optString(META_PATH),
                width = optInt(META_WIDTH),
                height = optInt(META_HEIGHT),
                durationMs = optLong(META_DURATION),
            )
        }
    }
}

/**
 * The part of a locked file readable without its key.
 *
 * @param alias the key pair its content key was wrapped with.
 * @param wrappedKey its content key, encrypted with that key pair's public key.
 * @param noncePrefix the random start of its nonces.
 * @param metaCipher its encrypted details.
 * @param contentStart where its encrypted content starts.
 * @param fileSize its size on disk.
 */
internal class LockedHeader(
    val alias: String,
    val wrappedKey: ByteArray,
    val noncePrefix: ByteArray,
    val metaCipher: ByteArray,
    val contentStart: Long,
    val fileSize: Long,
) {
    /** Bytes of encrypted content. */
    private val cipherSize = fileSize - contentStart

    /** Number of encrypted chunks; there is always at least one, possibly empty, so the end can be checked. */
    val chunkCount: Long = (cipherSize + CHUNK_SIZE + TAG_BYTES - 1) / (CHUNK_SIZE + TAG_BYTES)

    /** Size of the plain content. */
    val plainSize: Long = cipherSize - chunkCount * TAG_BYTES

    init {
        if (cipherSize < TAG_BYTES) throw IOException("Truncated locked file")
    }

    /** Where chunk [index] starts in the file. */
    fun chunkStart(index: Long): Long = contentStart + index * (CHUNK_SIZE + TAG_BYTES)

    /** Encrypted size of chunk [index]: full, except for the last one. */
    fun chunkCipherSize(index: Long): Int =
        if (index < chunkCount - 1) CHUNK_SIZE + TAG_BYTES else (cipherSize - (chunkCount - 1) * (CHUNK_SIZE + TAG_BYTES)).toInt()
}

/**
 * The format of the locked folder's encrypted files:
 *
 * ```
 * "GLK1" · alias length (1 byte) · alias · wrapped key length (2 bytes) · wrapped key · nonce prefix (8 bytes)
 *        · details length (4 bytes) · encrypted details · encrypted chunks…
 * ```
 *
 * Each file has its own random content key (AES-256), stored wrapped by a key pair of the Android Keystore. The
 * content is split into chunks of [CHUNK_SIZE] bytes, each encrypted with AES-GCM, so any part of a video can be
 * read without decrypting what's before it. Each chunk's authenticated data says its index and whether it's the
 * last one: a chunk that was changed, moved or cut off is refused, and so is a file missing its end.
 */
internal object LockedFormat {
    /** Source of content keys and nonces. */
    private val random = SecureRandom()

    /** A new random content key. */
    fun newKey(): ByteArray = ByteArray(CONTENT_KEY_BYTES).also(random::nextBytes)

    /**
     * Encrypts [input] with [meta] into [out]. [key] is the content key, and [wrappedKey] the same key wrapped by
     * the key pair [alias]. [input] is read to its end; neither stream is closed.
     */
    fun write(input: InputStream, out: OutputStream, meta: LockedMeta, key: ByteArray, alias: String, wrappedKey: ByteArray) {
        val aliasBytes = alias.toByteArray(Charsets.US_ASCII)
        require(aliasBytes.size <= MAX_ALIAS_BYTES && wrappedKey.size <= MAX_WRAPPED_BYTES)
        val prefix = ByteArray(NONCE_PREFIX_BYTES).also(random::nextBytes)
        val cipher = Cipher.getInstance(AES_GCM)
        val secret = SecretKeySpec(key, AES)
        val metaBytes = meta.toBytes()
        val metaCipher = crypt(cipher, Cipher.ENCRYPT_MODE, secret, prefix, META_INDEX, KIND_META, last = true, metaBytes, metaBytes.size)

        val header = DataOutputStream(out)
        header.write(MAGIC)
        header.writeByte(aliasBytes.size)
        header.write(aliasBytes)
        header.writeShort(wrappedKey.size)
        header.write(wrappedKey)
        header.write(prefix)
        header.writeInt(metaCipher.size)
        header.write(metaCipher)
        header.flush()

        var current = ByteArray(CHUNK_SIZE)
        var next = ByteArray(CHUNK_SIZE)
        var currentSize = fill(input, current)
        var index = 0
        while (true) {
            val nextSize = if (currentSize < CHUNK_SIZE) 0 else fill(input, next)
            val last = nextSize == 0
            out.write(crypt(cipher, Cipher.ENCRYPT_MODE, secret, prefix, index, KIND_CONTENT, last, current, currentSize))
            if (last) break
            index++
            current = next.also { next = current }
            currentSize = nextSize
        }
    }

    /** Reads the header of the locked [file]. */
    fun readHeader(file: File): LockedHeader = RandomAccessFile(file, "r").use { raf ->
        val input = DataInputStream(Channels.newInputStream(raf.channel))
        val magic = ByteArray(MAGIC.size).also { input.readFully(it) }
        if (!magic.contentEquals(MAGIC)) throw IOException("Not a locked file")
        val alias = String(ByteArray(input.readUnsignedByte()).also { input.readFully(it) }, Charsets.US_ASCII)
        val wrapped = ByteArray(input.readUnsignedShort()).also { input.readFully(it) }
        val prefix = ByteArray(NONCE_PREFIX_BYTES).also { input.readFully(it) }
        val metaSize = input.readInt()
        if (metaSize !in TAG_BYTES..MAX_META_BYTES) throw IOException("Damaged locked file")
        val metaCipher = ByteArray(metaSize).also { input.readFully(it) }
        LockedHeader(alias, wrapped, prefix, metaCipher, contentStart = raf.channel.position(), fileSize = raf.length())
    }

    /** Decrypts the details of a file with [header], using its content [key]. */
    fun readMeta(header: LockedHeader, key: ByteArray): LockedMeta {
        val plain = crypt(
            Cipher.getInstance(AES_GCM), Cipher.DECRYPT_MODE, SecretKeySpec(key, AES),
            header.noncePrefix, META_INDEX, KIND_META, last = true, header.metaCipher, header.metaCipher.size,
        )
        return LockedMeta.fromBytes(plain)
    }

    /**
     * Encrypts or decrypts the first [size] bytes of [data] as the chunk [index] of [kind], with [last] telling
     * whether it ends the file. A refused chunk (changed, moved, cut off) throws an [IOException].
     */
    internal fun crypt(
        cipher: Cipher, mode: Int, key: SecretKeySpec, prefix: ByteArray, index: Int, kind: Byte, last: Boolean,
        data: ByteArray, size: Int,
    ): ByteArray {
        val nonce = ByteBuffer.allocate(NONCE_BYTES).put(prefix).putInt(index).array()
        val aad = ByteBuffer.allocate(AAD_BYTES).put(kind).put(if (last) 1 else 0).putInt(index).array()
        return try {
            cipher.init(mode, key, GCMParameterSpec(TAG_BITS, nonce))
            cipher.updateAAD(aad)
            cipher.doFinal(data, 0, size)
        } catch (e: GeneralSecurityException) {
            throw IOException("Damaged locked file", e)
        }
    }

    /** Reads from [input] until [buffer] is full or the input ends; returns how many bytes were read. */
    private fun fill(input: InputStream, buffer: ByteArray): Int {
        var total = 0
        while (total < buffer.size) {
            val read = input.read(buffer, total, buffer.size - total)
            if (read < 0) break
            total += read
        }
        return total
    }
}

/**
 * Reads the plain content of the locked [file] with [header], decrypting only the chunks that are read. The last
 * chunk read is kept, so reading a file in small pieces decrypts each chunk once.
 *
 * @param key the file's content key.
 */
internal class LockedReader(file: File, private val header: LockedHeader, key: ByteArray) : Closeable {
    /** The encrypted file. */
    private val raf = RandomAccessFile(file, "r")

    /** Reused for every chunk. */
    private val cipher = Cipher.getInstance(AES_GCM)

    /** The content key, as the cipher takes it. */
    private val secret = SecretKeySpec(key, AES)

    /** Encrypted bytes of the chunk being read. */
    private val cipherBuffer = ByteArray(CHUNK_SIZE + TAG_BYTES)

    /** Index of the decrypted chunk in [plain], or -1. */
    private var plainIndex = -1L

    /** The last decrypted chunk. */
    private var plain = ByteArray(0)

    /** Size of the plain content. */
    val size: Long get() = header.plainSize

    /**
     * Copies up to [length] bytes from [position] into [buffer] at [offset]. Returns how many were copied, or -1 at
     * the end of the content.
     *
     * @throws IOException if the file is damaged.
     */
    @Synchronized
    fun read(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
        if (position >= size) return -1
        var done = 0
        var at = position
        while (done < length && at < size) {
            val index = at / CHUNK_SIZE
            val chunk = chunk(index)
            val inChunk = (at - index * CHUNK_SIZE).toInt()
            val count = minOf(length - done, chunk.size - inChunk)
            if (count <= 0) break
            System.arraycopy(chunk, inChunk, buffer, offset + done, count)
            done += count
            at += count
        }
        return done
    }

    /** The plain content as a stream, from its start. */
    fun inputStream(): InputStream = object : InputStream() {
        private var position = 0L

        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) <= 0) -1 else one[0].toInt() and BYTE_MASK
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            val read = this@LockedReader.read(position, b, off, len)
            if (read > 0) position += read
            return read
        }
    }

    /** The decrypted chunk [index]. */
    private fun chunk(index: Long): ByteArray {
        if (index == plainIndex) return plain
        val cipherSize = header.chunkCipherSize(index)
        raf.seek(header.chunkStart(index))
        raf.readFully(cipherBuffer, 0, cipherSize)
        val last = index == header.chunkCount - 1
        plain = LockedFormat.crypt(cipher, Cipher.DECRYPT_MODE, secret, header.noncePrefix, index.toInt(), KIND_CONTENT, last, cipherBuffer, cipherSize)
        plainIndex = index
        return plain
    }

    override fun close() = raf.close()
}
