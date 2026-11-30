package com.mephilia.gallery.data

import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import androidx.core.net.toUri
import java.io.File
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.DigestInputStream
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Name of the locked folder in the app's private storage. */
internal const val LOCKED_DIR = "locked"

/** Extension of an encrypted file of the locked folder. */
internal const val ENCRYPTED_EXTENSION = "glk"

/** Extension of the marker of a copy whose original isn't deleted yet; it holds the original's URI. */
internal const val PENDING_EXTENSION = "pending"

/** Extension of an encrypted file being written. It's never read, and removed if a write is interrupted. */
internal const val PARTIAL_EXTENSION = "part"

/** Id slots per millisecond, so items locked in the same millisecond still get different ids. */
private const val ID_SLOTS_PER_MILLI = 1000

/** Keeps locked ids clear of the small negative numbers. */
private const val ID_OFFSET = 10

/** Digest used to check that a migrated file reads back exactly. */
private const val CHECK_DIGEST = "SHA-256"

/**
 * What [LockedStore.load] found.
 *
 * @param items the hidden items, newest first.
 * @param lost how many files can't be opened anymore, because Android erased their key (the screen lock was
 * removed) or they're damaged.
 */
data class LockedFolder(val items: List<MediaItem>, val lost: Int)

/**
 * The locked folder: files moved into the app's private storage, where other apps (and Android's media index)
 * can't see them, encrypted (see [LockedFormat]) with keys of the Android Keystore that need the fingerprint or
 * screen lock. Each file also holds its item's details (name, date, original folder), encrypted.
 *
 * Items are hidden while the folder is locked: that only needs the public key. Reading them needs the keys
 * unlocked by [load], which must follow a check of the fingerprint or screen lock; they stay in [LockedVault]
 * until the folder is locked again.
 *
 * Files hidden by versions before encryption are plain files listed in a [LockedIndex]; they're shown as they are
 * until [migrate] encrypts them.
 *
 * Locked items have negative ids, so they never collide with MediaStore ids; the file's number is the id without
 * its sign. Private storage is removed when the app is uninstalled, and it's excluded from backups and transfers.
 *
 * @param keys the key pairs protecting the files.
 */
class LockedStore(context: Context, private val keys: LockedKeys = KeystoreLockedKeys()) {
    /** Reads the originals and writes the restored files. */
    private val resolver = context.contentResolver

    /** Builds the URIs the decrypted files are read from. */
    private val packageName = context.packageName

    /** The locked folder in private storage. */
    private val dir = File(context.filesDir, LOCKED_DIR).apply { mkdirs() }

    /** The plain files hidden before encryption. */
    private val index = LockedIndex(dir)

    /** The keyrings, which save unwrapping each file's key on every opening. */
    private val keyring = LockedKeyring(dir, keys)

    /**
     * The content key of the files this store encrypts, with its alias and wrapped form. One key per batch keeps
     * the next opening of the folder fast: a key unwrapped once opens the whole batch.
     */
    private val batch by lazy {
        val alias = keys.currentAlias()
        val key = LockedFormat.newKey()
        Batch(alias, key, keys.wrap(alias, key))
    }

    /**
     * The hidden items, newest first, and how many can't be opened anymore. Unlocks the keys of the files first,
     * which needs a recent check of the fingerprint or screen lock.
     *
     * Copies left pending by an interrupted move are settled first (see [settle]). No move can be running
     * meanwhile: the locked folder is locked again whenever a gallery screen is shown, and only gallery screens
     * move items into it.
     */
    suspend fun load(): LockedFolder = withContext(Dispatchers.IO) {
        lock.withLock {
            settleAll(ids = null)
            val encrypted = encryptedFiles()
            val numbers = encrypted.keys
            val plain = index.read().filter { entry ->
                val twin = numberOf(entry.file) in numbers
                if (twin) File(dir, entry.file).delete()
                !twin
            }
            val headers = encrypted.mapValues { (_, file) -> runCatching { LockedFormat.readHeader(file) }.getOrNull() }
            unlockKeys(headers.values.filterNotNull())
            var lost = 0
            val items = headers.mapNotNull { (number, header) ->
                val meta = header?.let { readable(it) }
                if (meta == null) {
                    lost++
                    return@mapNotNull null
                }
                encryptedItem(number, encrypted.getValue(number), header, meta)
            } + plain.mapNotNull(::plainItem)
            LockedFolder(items.sortedByDescending { it.dateTaken }, lost)
        }
    }

    /**
     * Copies [item] into the locked folder, encrypted, and returns it as a locked item. The copy stays pending
     * until the caller has asked to delete the original and calls [settle]. If the copy can't be written, it's
     * removed and the error is thrown, so the caller keeps the original and the item never shows in both places.
     */
    suspend fun add(item: MediaItem): MediaItem = withContext(Dispatchers.IO) {
        lock.withLock {
            val number = newNumber()
            val marker = file(number, PENDING_EXTENSION)
            val partial = file(number, PARTIAL_EXTENSION)
            try {
                val batch = batch
                writeAtomic(marker, item.uri.toString().toByteArray())
                checkNotNull(resolver.openInputStream(item.uri)) { "Can't open ${item.uri}" }.use { input ->
                    writeEncrypted(input, partial, metaOf(item), batch)
                }
                Files.move(partial.toPath(), file(number, ENCRYPTED_EXTENSION).toPath(), StandardCopyOption.ATOMIC_MOVE)
            } catch (e: Exception) {
                partial.delete()
                file(number, ENCRYPTED_EXTENSION).delete()
                marker.delete()
                throw e
            }
            item.copy(id = -number, uri = LockedProvider.uri(packageName, number), locked = true, bucketId = LOCKED_ID)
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
        withContext(Dispatchers.IO) { lock.withLock { settleAll(ids) } }
    }

    /** Deletes the locked items with [ids] for good. */
    suspend fun discard(ids: Collection<Long>) = withContext(Dispatchers.IO) {
        lock.withLock { remove(ids) }
    }

    /**
     * Deletes for good the files that can't be opened anymore (see [LockedFolder.lost]): those whose key pair
     * Android erased, and damaged ones. A file that only waits for its keys to be unlocked is never deleted.
     * Returns how many were deleted.
     */
    suspend fun discardLost(): Int = withContext(Dispatchers.IO) {
        lock.withLock {
            val lost = encryptedFiles().filter { (_, file) ->
                val header = runCatching { LockedFormat.readHeader(file) }.getOrNull()
                header == null || keys.isLost(header.alias) || (LockedVault.key(header) != null && readable(header) == null)
            }
            remove(lost.keys.map { -it })
            keyring.aliases().filter(keys::isLost).forEach(keyring::delete)
            lost.size
        }
    }

    /**
     * The details of the file with [header], or null if they can't be read: its key pair was erased (or it isn't
     * unlocked), or the file is damaged.
     */
    private fun readable(header: LockedHeader): LockedMeta? {
        val key = LockedVault.key(header) ?: return null
        return runCatching { LockedFormat.readMeta(header, key) }.getOrNull()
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
            val input = runCatching { openPlain(-item.id) }.getOrNull()
            if (input == null) {
                failed++
                continue
            }
            val uri = insertRestored(item)
            if (uri == null) {
                input.close()
                failed++
                continue
            }
            try {
                input.use { resolver.writeSynced(uri, MODE_WRITE, it) }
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
     * Encrypts the plain files hidden before encryption, one at a time, and returns how many were encrypted. Runs
     * while the folder is unlocked, so the new keys go straight into the keyring.
     *
     * Each file is encrypted next to the plain one, read back and compared, and only then replaces it: if the
     * migration is interrupted, the plain file is still there, and a finished encrypted copy wins over it at the
     * next [load]. Once no plain file is left, the old index and its backup are deleted too, since they list the
     * names and folders in plain text. Deleting a plain file doesn't wipe its data from the flash memory right away.
     */
    suspend fun migrate(): Int = withContext(Dispatchers.IO) {
        val pending = lock.withLock { index.read().filter { it.source == null } }
        if (pending.isEmpty()) return@withContext 0
        val batch = batch
        LockedVault.put(batch.wrapped, batch.key)
        lock.withLock {
            runCatching {
                keyring.master(batch.alias)
                saveKeyring(batch.alias)
            }
        }
        var migrated = 0
        for (entry in pending) {
            val done = lock.withLock { runCatching { migrateOne(entry, batch) }.getOrDefault(false) }
            if (done) migrated++
        }
        lock.withLock { if (index.read().isEmpty()) index.delete() }
        migrated
    }

    /** Encrypts the plain file of [entry] with [batch]; returns whether it was. Must be called with [lock] held. */
    private fun migrateOne(entry: LockedEntry, batch: Batch): Boolean {
        val plain = File(dir, entry.file)
        val number = numberOf(entry.file) ?: return false
        if (!plain.exists()) return false
        val target = file(number, ENCRYPTED_EXTENSION)
        val partial = file(number, PARTIAL_EXTENSION)
        val meta = LockedMeta(entry.name, entry.mime, entry.isVideo, entry.dateTaken, entry.relativePath, entry.width, entry.height, entry.durationMs)
        try {
            val expected = DigestInputStream(plain.inputStream(), MessageDigest.getInstance(CHECK_DIGEST)).use { input ->
                writeEncrypted(input, partial, meta, batch)
                input.messageDigest.digest()
            }
            val header = LockedFormat.readHeader(partial)
            val actual = LockedReader(partial, header, batch.key).use { reader -> digestOf(reader.inputStream()) }
            if (!actual.contentEquals(expected)) throw IOException("Encrypted copy differs")
            Files.move(partial.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
        } catch (e: Exception) {
            partial.delete()
            throw e
        }
        plain.delete()
        runCatching { index.write(index.read().filter { it.id != entry.id }) }
        return true
    }

    /**
     * Unlocks the content keys of the files with [headers] into [LockedVault]: from the keyring of their key pair,
     * or by unwrapping them one by one, which also adds them to the keyring. Files whose key pair was erased are
     * left locked. Must be called with [lock] held.
     *
     * @throws LockedKeyNeedsAuthException if the fingerprint or screen lock wasn't checked recently.
     */
    private fun unlockKeys(headers: List<LockedHeader>) {
        for ((alias, ofAlias) in headers.groupBy { it.alias }) {
            if (ofAlias.all { LockedVault.has(it.wrappedKey) }) continue
            try {
                keyring.load(alias, keyring.master(alias))
                var added = false
                for (wrapped in ofAlias.map { it.wrappedKey }.distinctBy(LockedVault::digest)) {
                    if (LockedVault.has(wrapped)) continue
                    LockedVault.put(wrapped, keys.unwrap(alias, wrapped))
                    added = true
                }
                if (added) saveKeyring(alias)
            } catch (_: LockedKeyLostException) {
            }
        }
    }

    /**
     * Saves [alias]'s keyring with the content keys of its files now unlocked, which also drops the keys of
     * files deleted since. Must be called with [lock] held.
     */
    private fun saveKeyring(alias: String) {
        val master = LockedVault.master(alias) ?: return
        val inUse = encryptedFiles().values
            .mapNotNull { runCatching { LockedFormat.readHeader(it) }.getOrNull() }
            .filter { it.alias == alias }
            .mapNotNull { header -> LockedVault.key(header)?.let { LockedVault.digest(header.wrappedKey) to it } }
            .toMap()
        val unsaved = if (batch.alias == alias) mapOf(LockedVault.digest(batch.wrapped) to batch.key) else emptyMap()
        keyring.save(alias, master, inUse + unsaved)
    }

    /**
     * Settles the pending copies (only those with [ids], or all of them if null; see [settle]): the encrypted ones,
     * marked by a pending marker, and the plain ones of the index. Must be called with [lock] held.
     */
    private fun settleAll(ids: Collection<Long>?) {
        val markers = dir.listFiles().orEmpty().filter { it.extension == PENDING_EXTENSION }
        for (marker in markers) {
            val number = numberOf(marker.name) ?: continue
            if (ids != null && -number !in ids) continue
            when (runCatching { marker.readText() }.getOrNull()?.let(::originalExists)) {
                true -> {
                    file(number, ENCRYPTED_EXTENSION).delete()
                    file(number, PARTIAL_EXTENSION).delete()
                    marker.delete()
                }
                false -> marker.delete()
                null -> Unit
            }
        }
        settledPlain(index.read(), ids)
    }

    /**
     * Settles the plain pending copies among [entries] (see [settleAll]), saves the index if anything changed, and
     * returns the entries left. A removed copy's file is deleted before the index is saved: if saving fails, the
     * index still lists the entry, but entries whose file is gone are dropped when it's read.
     */
    private fun settledPlain(entries: List<LockedEntry>, ids: Collection<Long>?): List<LockedEntry> {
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

    /** Deletes the items with [ids], encrypted or plain. Must be called with [lock] held. */
    private fun remove(ids: Collection<Long>) {
        for (id in ids) {
            for (extension in listOf(ENCRYPTED_EXTENSION, PARTIAL_EXTENSION, PENDING_EXTENSION)) file(-id, extension).delete()
        }
        val entries = index.read()
        val (gone, kept) = entries.partition { it.id in ids }
        if (gone.isEmpty()) return
        gone.forEach { File(dir, it.file).delete() }
        index.write(kept)
    }

    /** The plain content of the item numbered [number]: decrypted, or read as it is if it predates encryption. */
    private fun openPlain(number: Long): InputStream {
        val encrypted = file(number, ENCRYPTED_EXTENSION)
        if (encrypted.exists()) {
            val header = LockedFormat.readHeader(encrypted)
            val key = LockedVault.key(header) ?: throw IOException("The locked folder is locked")
            val reader = LockedReader(encrypted, header, key)
            return object : FilterInputStream(reader.inputStream()) {
                override fun close() = reader.close()
            }
        }
        val entry = index.read().firstOrNull { numberOf(it.file) == number } ?: throw IOException("Unknown locked item")
        return File(dir, entry.file).inputStream()
    }

    /** Encrypts [input] with [meta] into [partial] and syncs it to the disk. */
    private fun writeEncrypted(input: InputStream, partial: File, meta: LockedMeta, batch: Batch) {
        FileOutputStream(partial).use { out ->
            val buffered = out.buffered()
            LockedFormat.write(input, buffered, meta, batch.key, batch.alias, batch.wrapped)
            buffered.flush()
            out.fd.sync()
        }
    }

    /** The encrypted files of the folder, by number. */
    private fun encryptedFiles(): Map<Long, File> =
        dir.listFiles().orEmpty()
            .filter { it.extension == ENCRYPTED_EXTENSION }
            .mapNotNull { file -> numberOf(file.name)?.let { it to file } }
            .toMap()

    /** The locked item of the encrypted [file] numbered [number]. */
    private fun encryptedItem(number: Long, file: File, header: LockedHeader, meta: LockedMeta) = MediaItem(
        id = -number, uri = LockedProvider.uri(packageName, number), isVideo = meta.isVideo, name = meta.name,
        mimeType = meta.mime, dateTaken = meta.dateTaken, dateModified = file.lastModified(), size = header.plainSize,
        width = meta.width, height = meta.height, durationMs = meta.durationMs,
        bucketId = LOCKED_ID, bucketName = "", relativePath = meta.relativePath, locked = true,
    )

    /** The locked item of a plain file hidden before encryption, or null if its file is gone. */
    private fun plainItem(entry: LockedEntry): MediaItem? {
        val file = File(dir, entry.file)
        if (!file.exists()) return null
        return MediaItem(
            id = entry.id, uri = Uri.fromFile(file), isVideo = entry.isVideo, name = entry.name, mimeType = entry.mime,
            dateTaken = entry.dateTaken, dateModified = file.lastModified(), size = file.length(),
            width = entry.width, height = entry.height, durationMs = entry.durationMs,
            bucketId = LOCKED_ID, bucketName = "", relativePath = entry.relativePath, locked = true,
        )
    }

    /** The details [item] keeps once locked. */
    private fun metaOf(item: MediaItem) =
        LockedMeta(item.name, item.mimeType, item.isVideo, item.dateTaken, item.relativePath, item.width, item.height, item.durationMs)

    /** A number no item of the folder uses yet. */
    private fun newNumber(): Long {
        var number = System.currentTimeMillis() * ID_SLOTS_PER_MILLI + ID_OFFSET
        val taken = dir.listFiles().orEmpty().mapNotNullTo(HashSet()) { numberOf(it.name) }
        while (number in taken) number++
        return number
    }

    /** The file numbered [number] with [extension]. */
    private fun file(number: Long, extension: String) = File(dir, "$number.$extension")

    /** Whether the gallery item at [uri] still exists, or null if that can't be checked. */
    private fun originalExists(uri: String): Boolean? = runCatching {
        resolver.query(uri.toUri(), arrayOf(MediaStore.MediaColumns._ID), null, null, null)?.use { it.moveToFirst() }
    }.getOrNull()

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

    /** Writes [bytes] to [file] in one step: a crash leaves no file or the whole one. */
    private fun writeAtomic(file: File, bytes: ByteArray) {
        val temp = File(dir, "${file.name}.$PARTIAL_EXTENSION")
        FileOutputStream(temp).use { out ->
            out.write(bytes)
            out.fd.sync()
        }
        Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    /**
     * A content key for the files of one batch.
     *
     * @param alias the key pair it's wrapped with.
     * @param wrapped the key wrapped by that key pair, as stored in the files.
     */
    private class Batch(val alias: String, val key: ByteArray, val wrapped: ByteArray)

    private companion object {
        /** Serializes changes to the folder, across every instance. */
        val lock = Mutex()

        /** The number at the start of a locked file's [name], or null if it isn't one. */
        fun numberOf(name: String): Long? = name.substringBefore('.').toLongOrNull()?.takeIf { it > 0 }

        /** The digest of everything [input] gives. */
        fun digestOf(input: InputStream): ByteArray {
            val digest = MessageDigest.getInstance(CHECK_DIGEST)
            val buffer = ByteArray(CHUNK_SIZE)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
            return digest.digest()
        }
    }
}
