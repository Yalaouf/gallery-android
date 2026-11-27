package com.mephilia.gallery.data

import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

/** Name of the locked folder in the app's private storage. */
private const val LOCKED_DIR = "locked"

/** Id slots per millisecond, so items locked in the same millisecond still get different ids. */
private const val ID_SLOTS_PER_MILLI = 1000

/** Keeps locked ids clear of the small negative numbers. */
private const val ID_OFFSET = 10

/** Longest extension kept from the original name; longer ones are probably not extensions. */
private const val MAX_EXTENSION_LENGTH = 5

/** Extension of a locked video whose name has none. */
private const val DEFAULT_VIDEO_EXTENSION = "mp4"

/** Extension of a locked photo whose name has none. */
private const val DEFAULT_PHOTO_EXTENSION = "jpg"

/**
 * The locked folder: files moved into the app's private storage, where other apps (and Android's media index)
 * can't see them. Its [LockedIndex] keeps what's needed to show them and to put them back where they were.
 *
 * Locked items have negative ids, so they never collide with MediaStore ids. Private storage is removed when
 * the app is uninstalled, and it's excluded from cloud backups.
 */
class LockedStore(context: Context) {
    /** Reads the originals and writes the restored files. */
    private val resolver = context.contentResolver

    /** The locked folder in private storage. */
    private val dir = File(context.filesDir, LOCKED_DIR).apply { mkdirs() }

    /** What the locked folder holds. */
    private val index = LockedIndex(dir)

    /**
     * The hidden items, newest first. Copies left pending by an interrupted move are settled first (see [settle]).
     * No move can be running meanwhile: the locked folder is locked again whenever a gallery screen is shown, and
     * only gallery screens move items into it.
     */
    suspend fun load(): List<MediaItem> = withContext(Dispatchers.IO) {
        lock.withLock { settled(index.read(), ids = null) }.mapNotNull { entry ->
            val file = File(dir, entry.file)
            if (!file.exists()) return@mapNotNull null
            MediaItem(
                id = entry.id, uri = Uri.fromFile(file), isVideo = entry.isVideo, name = entry.name, mimeType = entry.mime,
                dateTaken = entry.dateTaken, dateModified = file.lastModified(), size = file.length(),
                width = entry.width, height = entry.height, durationMs = entry.durationMs,
                bucketId = LOCKED_ID, bucketName = "", relativePath = entry.relativePath, locked = true,
            )
        }.sortedByDescending { it.dateTaken }
    }

    /**
     * Copies [item] into the locked folder and returns it as a locked item. The copy stays pending until the
     * caller has asked to delete the original and calls [settle]. If the copy or the index can't be written, the
     * copy is removed and the error is thrown, so the caller keeps the original and the item never shows in both
     * places.
     */
    suspend fun add(item: MediaItem): MediaItem = withContext(Dispatchers.IO) {
        lock.withLock {
            val entries = index.read()
            val id = -(System.currentTimeMillis() * ID_SLOTS_PER_MILLI + entries.size % ID_SLOTS_PER_MILLI) - ID_OFFSET
            val file = File(dir, "${-id}.${extensionOf(item)}")
            try {
                checkNotNull(resolver.openInputStream(item.uri)).use { input ->
                    FileOutputStream(file).use { input.copyToSynced(it) }
                }
                val entry = LockedEntry(
                    id, file.name, item.name, item.mimeType, item.isVideo, item.dateTaken,
                    item.relativePath, item.width, item.height, item.durationMs, source = item.uri.toString(),
                )
                index.write(entries + entry)
            } catch (e: Exception) {
                file.delete()
                throw e
            }
            item.copy(id = id, uri = Uri.fromFile(file), locked = true, bucketId = LOCKED_ID)
        }
    }

    /**
     * Finishes moving the items with [ids] into the locked folder, once the deletion of their originals has been
     * asked for (accepted, declined or failed). Each pending copy follows its original: if the original is still
     * in the gallery, the copy is removed; if it's gone, the copy is kept and no longer pending. A copy whose
     * original can't be checked stays pending, to be settled later. A copy is only ever removed while its
     * original exists, so nothing can be lost.
     */
    suspend fun settle(ids: Collection<Long>) {
        withContext(Dispatchers.IO) { lock.withLock { settled(index.read(), ids) } }
    }

    /**
     * Settles the pending copies among [entries] (only those with [ids], or all of them if null; see [settle]),
     * saves the index if anything changed, and returns the entries left. Must be called with [lock] held.
     *
     * A removed copy's file is deleted before the index is saved: if saving fails, the index still lists the
     * entry, but entries whose file is gone are dropped when it's read.
     */
    private fun settled(entries: List<LockedEntry>, ids: Collection<Long>?): List<LockedEntry> {
        fun pending(entry: LockedEntry) = entry.source != null && (ids == null || entry.id in ids)
        if (entries.none(::pending)) return entries
        val kept = entries.mapNotNull { entry ->
            val source = entry.source
            if (source == null || !pending(entry)) return@mapNotNull entry
            when (originalExists(source)) {
                true -> {
                    File(dir, entry.file).delete()
                    null
                }
                false -> entry.copy(source = null)
                null -> entry
            }
        }
        if (kept != entries) runCatching { index.write(kept) }
        return kept
    }

    /** Whether the gallery item at [uri] still exists, or null if that can't be checked. */
    private fun originalExists(uri: String): Boolean? = runCatching {
        resolver.query(Uri.parse(uri), arrayOf(MediaStore.MediaColumns._ID), null, null, null)?.use { it.moveToFirst() }
    }.getOrNull()

    /** Deletes the locked items with [ids] for good. */
    suspend fun discard(ids: Collection<Long>) = withContext(Dispatchers.IO) {
        lock.withLock {
            val (gone, kept) = index.read().partition { it.id in ids }
            gone.forEach { File(dir, it.file).delete() }
            index.write(kept)
        }
    }

    /**
     * Puts [items] back in the gallery, in their original folder with their original date when possible
     * (so they go back to their place in the timeline), otherwise in the app's folder. Returns how many failed.
     *
     * Each item leaves the locked folder as soon as its gallery copy is published, and the restore runs to the end
     * even if the caller is cancelled (the screen closing, for instance). Otherwise the items could end up both in
     * the gallery and still locked, and restoring them again would make duplicates.
     */
    suspend fun restore(items: List<MediaItem>): Int = withContext(Dispatchers.IO + NonCancellable) {
        var failed = 0
        for (item in items) {
            val file = File(item.uri.path ?: continue)
            val uri = insertRestored(item)
            if (uri == null) {
                failed++
                continue
            }
            try {
                file.inputStream().use { resolver.writeSynced(uri, MODE_WRITE, it) }
                resolver.publish(uri)
            } catch (_: Exception) {
                resolver.delete(uri, null, null)
                failed++
                continue
            }
            discard(listOf(item.id))
        }
        failed
    }

    /**
     * A new pending gallery file for [item]: in its original folder with its date, then without the date,
     * then in the app's folder; null if all of these are refused.
     */
    private fun insertRestored(item: MediaItem): Uri? {
        val collection = mediaCollection(item.isVideo)
        fun insert(folder: String, dateTaken: Long?) = resolver.insertPending(collection, item.name, item.mimeType, folder, dateTaken)
        return insert(item.relativePath, item.dateTaken)
            ?: insert(item.relativePath, null)
            ?: insert(StorageFolders.appFolder(item.isVideo), null)
    }

    /** The extension of the locked copy of [item]: its own, or a default one by type. */
    private fun extensionOf(item: MediaItem): String =
        item.name.substringAfterLast('.', "").takeIf { it.length in 1..MAX_EXTENSION_LENGTH }
            ?: if (item.isVideo) DEFAULT_VIDEO_EXTENSION else DEFAULT_PHOTO_EXTENSION

    private companion object {
        /** Serializes changes to the index, across every instance. */
        val lock = Mutex()
    }
}
