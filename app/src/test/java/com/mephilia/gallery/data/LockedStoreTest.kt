package com.mephilia.gallery.data

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import com.mephilia.gallery.media
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.RandomAccessFile

/** The locked folder holds the only copy of hidden files: it must never lose one, nor show one unencrypted. */
@RunWith(RobolectricTestRunner::class)
class LockedStoreTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val lockedDir = File(context.filesDir, "locked")
    private val keys = FakeLockedKeys()

    @Before
    @After
    fun forgetKeys() = LockedVault.clear()

    /** A store of the locked folder, as each screen of the app creates one. */
    private fun store() = LockedStore(context, keys)

    /** The folder opened again later: the keys in memory are forgotten, as when it's locked. */
    private suspend fun reopen(): LockedFolder {
        LockedVault.clear()
        return store().load()
    }

    /** A source file standing in for a gallery photo or video. */
    private fun source(name: String, bytes: ByteArray, video: Boolean = false): MediaItem {
        val f = File(context.cacheDir, name).apply { writeBytes(bytes) }
        return media(id = name.hashCode().toLong(), name = name, video = video, taken = 1_700_000_000_000, path = "DCIM/Camera/", uri = Uri.fromFile(f))
    }

    /** The encrypted file of a locked [item]. */
    private fun fileOf(item: MediaItem) = File(lockedDir, "${-item.id}.glk")

    /** The plain content of a locked [item], decrypted with the keys unlocked by the last load. */
    private fun contentOf(item: MediaItem): ByteArray {
        val header = LockedFormat.readHeader(fileOf(item))
        return LockedReader(fileOf(item), header, checkNotNull(LockedVault.key(header))).use { it.inputStream().readBytes() }
    }

    /** A plain file hidden by a version before encryption, listed in the old index. */
    private fun legacyItem(number: Long, name: String, bytes: ByteArray): LockedEntry {
        lockedDir.mkdirs()
        val entry = LockedEntry(-number, "$number.jpg", name, "image/jpeg", false, 1_600_000_000_000, "Pictures/Old/", 10, 20, 0)
        val index = LockedIndex(lockedDir)
        val others = index.read().filter { it.file != entry.file }
        File(lockedDir, entry.file).writeBytes(bytes)
        index.write(others + entry)
        return entry
    }

    @Test
    fun hiddenItemsAreEncryptedAndReadBack() = runBlocking {
        val bytes = "a very recognizable photo".repeat(500).toByteArray()
        val added = store().add(source("beach.jpg", bytes))

        assertTrue(added.locked)
        assertTrue(added.id < 0)
        assertEquals("content", added.uri.scheme)
        val stored = String(fileOf(added).readBytes(), Charsets.ISO_8859_1)
        assertFalse("the content is encrypted", stored.contains("recognizable"))
        assertFalse("and so is the name", stored.contains("beach"))

        val listed = reopen().items.single()
        assertEquals("beach.jpg", listed.name)
        assertEquals(1_700_000_000_000, listed.dateTaken)
        assertEquals("DCIM/Camera/", listed.relativePath)
        assertEquals(bytes.size.toLong(), listed.size)
        assertArrayEquals(bytes, contentOf(listed))
    }

    @Test
    fun hidingNeedsNoUnlock() = runBlocking {
        keys.needsAuth = true
        store().add(source("a.jpg", byteArrayOf(1)))
        assertEquals("only the public key was used", 0, keys.unwraps)
    }

    @Test
    fun theKeyringMakesOpeningTakeOneUnwrap() = runBlocking {
        repeat(3) { batch -> store().run { repeat(10) { add(source("b$batch-$it.jpg", byteArrayOf(it.toByte()))) } } }

        assertEquals(30, reopen().items.size)
        assertEquals("one unwrap per batch the first time", 3, keys.unwraps)

        keys.unwraps = 0
        assertEquals(30, reopen().items.size)
        assertEquals("then only the keyring's master key", 1, keys.unwraps)
    }

    @Test
    fun survivesAppRestart() = runBlocking {
        store().add(source("a.jpg", byteArrayOf(1)))
        store().add(source("b.mp4", byteArrayOf(2), video = true))
        val reloaded = reopen().items
        assertEquals(setOf("a.jpg", "b.mp4"), reloaded.map { it.name }.toSet())
        assertTrue(reloaded.single { it.name == "b.mp4" }.isVideo)
    }

    @Test
    fun manyItemsGetDistinctIdsAndFiles() = runBlocking {
        val store = store()
        val added = (1..30).map { store.add(source("p$it.jpg", byteArrayOf(it.toByte()))) }
        assertEquals(30, added.map { it.id }.toSet().size)
        assertEquals(30, added.map { it.uri }.toSet().size)
        assertEquals(30, reopen().items.size)
    }

    @Test
    fun discardDeletesTheFile() = runBlocking {
        val store = store()
        val keep = store.add(source("keep.jpg", byteArrayOf(1)))
        val drop = store.add(source("drop.jpg", byteArrayOf(2)))
        store.discard(listOf(drop.id))
        assertFalse(fileOf(drop).exists())
        assertEquals(listOf(keep.id), reopen().items.map { it.id })
    }

    @Test
    fun aKeyNeedingTheScreenLockAgainFailsTheLoadAndLosesNothing() = runBlocking {
        val item = store().add(source("a.jpg", byteArrayOf(1)))
        LockedVault.clear()
        keys.needsAuth = true

        try {
            store().load()
            fail("the load needs the screen lock")
        } catch (_: LockedKeyNeedsAuthException) {
        }
        assertEquals("nothing counts as lost", 0, store().discardLost())
        assertTrue(fileOf(item).exists())
    }

    @Test
    fun filesOfAnErasedKeyAreReportedAndOnlyTheyCanBeDeleted() = runBlocking {
        val old = store().add(source("old.jpg", byteArrayOf(1)))
        keys.lost += keys.current
        keys.current = "test_2"
        val recent = store().add(source("recent.jpg", byteArrayOf(2)))

        val folder = reopen()
        assertEquals(listOf(recent.id), folder.items.map { it.id })
        assertEquals(1, folder.lost)

        assertEquals(1, store().discardLost())
        assertFalse(fileOf(old).exists())
        assertTrue(fileOf(recent).exists())
        assertTrue("the erased key's keyring is gone", lockedDir.listFiles().orEmpty().none { "test_1" in it.name })
        assertTrue("the current one stays", lockedDir.listFiles().orEmpty().any { "test_2" in it.name })
        assertEquals(0, reopen().lost)
    }

    @Test
    fun aDamagedFileIsReportedWithoutHidingTheOthers() = runBlocking {
        val damaged = store().add(source("damaged.jpg", ByteArray(1000) { 1 }))
        val fine = store().add(source("fine.jpg", byteArrayOf(2)))
        RandomAccessFile(fileOf(damaged), "rw").use { raf ->
            val header = LockedFormat.readHeader(fileOf(damaged))
            raf.seek(header.contentStart - 5)
            raf.write(raf.read() xor 1)
        }

        val folder = reopen()
        assertEquals(listOf(fine.id), folder.items.map { it.id })
        assertEquals(1, folder.lost)
    }

    @Test
    fun restorePutsTheFileBackWhereItWas() = runBlocking {
        val mediaStore = Robolectric.setupContentProvider(FakeMediaStore::class.java, MediaStore.AUTHORITY)
        val bytes = ByteArray(3 * CHUNK_SIZE + 5) { (it * 7).toByte() }
        store().add(source("holiday.jpg", bytes))
        val item = reopen().items.single()

        assertEquals(0, store().restore(listOf(item)))

        val row = mediaStore.rows.values.single()
        assertEquals("holiday.jpg", row.values.getAsString(MediaStore.MediaColumns.DISPLAY_NAME))
        assertEquals("DCIM/Camera/", row.values.getAsString(MediaStore.MediaColumns.RELATIVE_PATH))
        assertEquals(1_700_000_000_000, row.values.getAsLong(MediaStore.MediaColumns.DATE_TAKEN))
        assertEquals(0, row.values.getAsInteger(MediaStore.MediaColumns.IS_PENDING))
        assertArrayEquals("decrypted exactly", bytes, row.file.readBytes())
        assertFalse(fileOf(item).exists())
        assertTrue(reopen().items.isEmpty())
    }

    @Test
    fun restoringWhileLockedFailsAndKeepsTheFile() = runBlocking {
        Robolectric.setupContentProvider(FakeMediaStore::class.java, MediaStore.AUTHORITY)
        val item = store().add(source("a.jpg", byteArrayOf(1)))
        LockedVault.clear()
        assertEquals(1, store().restore(listOf(item)))
        assertTrue(fileOf(item).exists())
    }

    @Test
    fun cancelledRestoreNeverLeavesAnItemInBothPlaces() = runBlocking {
        val mediaStore = Robolectric.setupContentProvider(FakeMediaStore::class.java, MediaStore.AUTHORITY)
        val store = store()
        repeat(3) { store.add(source("p$it.jpg", byteArrayOf(it.toByte()))) }
        val items = reopen().items
        lateinit var job: Job
        mediaStore.onInsert = { job.cancel() }

        job = launch(Dispatchers.Default, start = CoroutineStart.LAZY) { store.restore(items) }
        job.start()
        job.join()

        assertTrue("the restore was cancelled", job.isCancelled)
        assertEquals("every item is back in the gallery", 3, mediaStore.rows.size)
        assertTrue("and none is still locked", reopen().items.isEmpty())
    }

    @Test
    fun restoreFallsBackWhenTheOriginalFolderIsRefused() = runBlocking {
        val mediaStore = Robolectric.setupContentProvider(FakeMediaStore::class.java, MediaStore.AUTHORITY)
        mediaStore.refusedPaths += "DCIM/Camera/"
        store().add(source("x.jpg", byteArrayOf(1, 2)))
        val item = reopen().items.single()
        assertEquals(0, store().restore(listOf(item)))
        assertEquals("Pictures/Gallery/", mediaStore.rows.values.single().values.getAsString(MediaStore.MediaColumns.RELATIVE_PATH))
    }

    @Test
    fun failedRestoreKeepsTheLockedFile() = runBlocking {
        val mediaStore = Robolectric.setupContentProvider(FakeMediaStore::class.java, MediaStore.AUTHORITY)
        mediaStore.refuseEverything = true
        store().add(source("precious.jpg", byteArrayOf(9, 9, 9)))
        val item = reopen().items.single()

        assertEquals(1, store().restore(listOf(item)))
        assertTrue(fileOf(item).exists())
        assertEquals(listOf(item.id), reopen().items.map { it.id })
    }

    @Test
    fun failedWriteRemovesTheHalfMadeGalleryFile() = runBlocking {
        val mediaStore = Robolectric.setupContentProvider(FakeMediaStore::class.java, MediaStore.AUTHORITY)
        mediaStore.failWrites = true
        store().add(source("y.jpg", byteArrayOf(1)))
        val item = reopen().items.single()

        assertEquals(1, store().restore(listOf(item)))
        assertTrue(mediaStore.rows.isEmpty())
        assertTrue(fileOf(item).exists())
    }

    @Test
    fun unreadableSourceLeavesNothingBehind() = runBlocking {
        val missing = media(1, name = "missing.jpg", uri = Uri.fromFile(File(context.cacheDir, "does-not-exist.jpg")))
        assertTrue(runCatching { store().add(missing) }.isFailure)
        assertTrue(reopen().items.isEmpty())
        assertTrue(lockedDir.listFiles().orEmpty().none { it.extension in setOf("glk", "part", "pending") })
    }

    /** A photo in the (fake) gallery, with a MediaStore URI like the real ones. */
    private fun galleryPhoto(mediaStore: FakeMediaStore, name: String, bytes: ByteArray): MediaItem {
        val uri = checkNotNull(context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues()))
        val id = ContentUris.parseId(uri)
        mediaStore.rows.getValue(id).file.writeBytes(bytes)
        return media(id = id, name = name, taken = 1_700_000_000_000, path = "DCIM/Camera/", uri = uri)
    }

    @Test
    fun interruptedMoveIsUndoneWhenTheOriginalIsStillInTheGallery() = runBlocking {
        val mediaStore = Robolectric.setupContentProvider(FakeMediaStore::class.java, MediaStore.AUTHORITY)
        val original = galleryPhoto(mediaStore, "a.jpg", byteArrayOf(1, 2, 3))
        val copy = store().add(original)

        assertTrue("the copy isn't shown", reopen().items.isEmpty())
        assertFalse("and its file is gone", fileOf(copy).exists())
        assertTrue("the original is untouched", mediaStore.rows.containsKey(original.id))
    }

    @Test
    fun interruptedMoveIsKeptWhenTheOriginalIsGone() = runBlocking {
        val mediaStore = Robolectric.setupContentProvider(FakeMediaStore::class.java, MediaStore.AUTHORITY)
        val original = galleryPhoto(mediaStore, "a.jpg", byteArrayOf(4, 5))
        val copy = store().add(original)
        mediaStore.rows.remove(original.id)

        assertEquals(listOf(copy.id), reopen().items.map { it.id })
        assertFalse("no longer pending", File(lockedDir, "${-copy.id}.pending").exists())
    }

    @Test
    fun copyStaysPendingWhenTheOriginalCantBeChecked() = runBlocking {
        val mediaStore = Robolectric.setupContentProvider(FakeMediaStore::class.java, MediaStore.AUTHORITY)
        val original = galleryPhoto(mediaStore, "a.jpg", byteArrayOf(6))
        val copy = store().add(original)
        mediaStore.failQueries = true

        assertEquals(listOf(copy.id), reopen().items.map { it.id })
        assertEquals(original.uri.toString(), File(lockedDir, "${-copy.id}.pending").readText())
    }

    @Test
    fun aDamagedIndexDoesNotMakeAPendingCopyLookLocked() = runBlocking {
        val mediaStore = Robolectric.setupContentProvider(FakeMediaStore::class.java, MediaStore.AUTHORITY)
        legacyItem(321, "old.jpg", byteArrayOf(1))
        val original = galleryPhoto(mediaStore, "a.jpg", byteArrayOf(2, 3))
        val copy = store().add(original)
        File(lockedDir, "index.json").writeText("{ not json")
        File(lockedDir, "index.json.bak").delete()

        val items = reopen().items
        assertTrue("the interrupted copy is still recognized and removed", items.none { it.id == copy.id })
        assertFalse(fileOf(copy).exists())
        assertTrue("the original is untouched", mediaStore.rows.containsKey(original.id))
    }

    @Test
    fun settleFollowsEachOriginal() = runBlocking {
        val mediaStore = Robolectric.setupContentProvider(FakeMediaStore::class.java, MediaStore.AUTHORITY)
        val store = store()
        val deletedOriginal = galleryPhoto(mediaStore, "deleted.jpg", byteArrayOf(1))
        val deleted = store.add(deletedOriginal)
        val declined = store.add(galleryPhoto(mediaStore, "declined.jpg", byteArrayOf(2)))
        mediaStore.rows.remove(deletedOriginal.id)

        store.settle(listOf(deleted.id, declined.id))

        assertEquals("only the copy whose original is gone stays", listOf(deleted.id), reopen().items.map { it.id })
        assertFalse(fileOf(declined).exists())
    }

    @Test
    fun filesHiddenBeforeEncryptionAreShownThenEncrypted() = runBlocking {
        val bytes = "an old plain photo".repeat(100).toByteArray()
        val entry = legacyItem(123, "old.jpg", bytes)

        val before = reopen().items.single()
        assertEquals("file", before.uri.scheme)

        keys.unwraps = 0
        assertEquals(1, store().migrate())

        assertFalse("the plain file is gone", File(lockedDir, "123.jpg").exists())
        assertNull("and out of the old index", LockedIndex(lockedDir).read().firstOrNull { it.id == entry.id })
        assertFalse("which is deleted, with its backup naming the files", File(lockedDir, "index.json").exists())
        assertFalse(File(lockedDir, "index.json.bak").exists())
        val after = reopen().items.single()
        assertEquals(entry.id, after.id)
        assertEquals("content", after.uri.scheme)
        assertEquals("old.jpg", after.name)
        assertEquals("Pictures/Old/", after.relativePath)
        assertEquals(1_600_000_000_000, after.dateTaken)
        assertArrayEquals(bytes, contentOf(after))
        assertEquals("the migrated keys went straight into the keyring", 1, keys.unwraps)
    }

    @Test
    fun anInterruptedMigrationShowsTheItemOnce() = runBlocking {
        val bytes = byteArrayOf(5, 6, 7)
        legacyItem(456, "old.jpg", bytes)
        store().migrate()
        legacyItem(456, "old.jpg", bytes)

        val items = reopen().items
        assertEquals("the encrypted copy wins", listOf("content"), items.map { it.uri.scheme })
        assertFalse("and the plain twin is removed", File(lockedDir, "456.jpg").exists())
    }

    @Test
    fun aDamagedOldIndexDoesNotListEncryptedFilesTwice() = runBlocking {
        legacyItem(789, "old.jpg", byteArrayOf(1))
        store().add(source("new.jpg", byteArrayOf(2)))
        File(lockedDir, "index.json").writeText("{ not json")
        File(lockedDir, "index.json.bak").delete()

        assertEquals(setOf("new.jpg", "789.jpg"), reopen().items.map { it.name }.toSet())
    }
}
