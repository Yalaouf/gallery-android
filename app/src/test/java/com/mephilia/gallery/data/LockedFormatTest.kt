package com.mephilia.gallery.data

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import kotlin.random.Random

/** The locked folder's files hold the only copy of hidden photos: they must read back exactly, or not at all. */
@RunWith(RobolectricTestRunner::class)
class LockedFormatTest {
    private val meta = LockedMeta("IMG_1.jpg", "image/jpeg", false, 1_700_000_000_000, "DCIM/Camera/", 4000, 3000, 0)
    private val key = LockedFormat.newKey()

    /** [content] encrypted into a temporary file. */
    private fun encrypt(content: ByteArray): File {
        val file = File.createTempFile("locked", ".glk")
        file.outputStream().use { LockedFormat.write(ByteArrayInputStream(content), it, meta, key, "alias_1", byteArrayOf(7, 7, 7)) }
        return file
    }

    /** The whole content of the encrypted [file], read back with its key. */
    private fun decrypt(file: File): ByteArray {
        val header = LockedFormat.readHeader(file)
        return LockedReader(file, header, key).use { it.inputStream().readBytes() }
    }

    @Test
    fun everySizeReadsBackExactly() {
        for (size in listOf(0, 1, CHUNK_SIZE - 1, CHUNK_SIZE, CHUNK_SIZE + 1, 3 * CHUNK_SIZE, 3 * CHUNK_SIZE + 17)) {
            val content = Random(size).nextBytes(size)
            val file = encrypt(content)
            assertArrayEquals("size $size", content, decrypt(file))
            assertEquals("size $size", size.toLong(), LockedFormat.readHeader(file).plainSize)
        }
    }

    @Test
    fun headerAndDetailsReadBack() {
        val file = encrypt(byteArrayOf(1, 2, 3))
        val header = LockedFormat.readHeader(file)
        assertEquals("alias_1", header.alias)
        assertArrayEquals(byteArrayOf(7, 7, 7), header.wrappedKey)
        assertEquals(meta, LockedFormat.readMeta(header, key))
    }

    @Test
    fun theFileHidesTheDetailsAndContent() {
        val content = "a very recognizable photo content".repeat(100).toByteArray()
        val stored = String(encrypt(content).readBytes(), Charsets.ISO_8859_1)
        assertFalse(stored.contains("IMG_1"))
        assertFalse(stored.contains("DCIM"))
        assertFalse(stored.contains("recognizable"))
    }

    @Test
    fun anyPositionCanBeReadWithoutTheStart() {
        val content = Random(1).nextBytes(5 * CHUNK_SIZE + 123)
        val file = encrypt(content)
        LockedReader(file, LockedFormat.readHeader(file), key).use { reader ->
            for (position in listOf(0L, 10L, CHUNK_SIZE - 5L, 2L * CHUNK_SIZE, 5L * CHUNK_SIZE + 100, 3L * CHUNK_SIZE + 7)) {
                val buffer = ByteArray(300)
                val read = reader.read(position, buffer, 0, buffer.size)
                val expected = content.copyOfRange(position.toInt(), minOf(content.size, position.toInt() + 300))
                assertEquals(expected.size, read)
                assertArrayEquals("at $position", expected, buffer.copyOf(read))
            }
            assertEquals(-1, reader.read(content.size.toLong(), ByteArray(10), 0, 10))
        }
    }

    @Test(expected = IOException::class)
    fun aChangedByteIsRefused() {
        val file = encrypt(Random(2).nextBytes(2 * CHUNK_SIZE))
        RandomAccessFile(file, "rw").use { raf ->
            val at = raf.length() - 100
            raf.seek(at)
            val byte = raf.read()
            raf.seek(at)
            raf.write(byte xor 1)
        }
        decrypt(file)
    }

    @Test(expected = IOException::class)
    fun aFileCutAtAChunkBoundaryIsRefused() {
        val file = encrypt(Random(3).nextBytes(3 * CHUNK_SIZE + 10))
        val header = LockedFormat.readHeader(file)
        RandomAccessFile(file, "rw").use { it.setLength(header.chunkStart(2)) }
        decrypt(file)
    }

    @Test(expected = IOException::class)
    fun theWrongKeyIsRefused() {
        val file = encrypt(byteArrayOf(1, 2, 3))
        LockedFormat.readMeta(LockedFormat.readHeader(file), LockedFormat.newKey())
    }
}
