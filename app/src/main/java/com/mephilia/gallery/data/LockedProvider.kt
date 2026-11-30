package com.mephilia.gallery.data

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.storage.StorageManager
import android.system.ErrnoException
import android.system.OsConstants
import androidx.core.net.toUri
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

/** Suffix of the provider's authority, after the package name. */
private const val AUTHORITY_SUFFIX = ".locked"

/** The only mode the files are opened in. */
private const val READ_ONLY = "r"

/**
 * Serves the locked folder's files decrypted, to the app itself only (it isn't exported): `content://<package>
 * .locked/<number>`. Thumbnails, the viewer, the video player and the details all read locked items through it,
 * like any other file.
 *
 * Each file is opened as a proxy file descriptor: Android calls back for each piece read, and only the chunks read
 * are decrypted, in memory, so videos can be played and sought. Nothing decrypted is ever written to the disk.
 * Files can only be opened while the folder is unlocked.
 */
class LockedProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != READ_ONLY) throw FileNotFoundException("Locked files are read-only")
        val (file, header, key) = open(uri) ?: throw FileNotFoundException("Locked or missing: $uri")
        val reader = LockedReader(file, header, key)
        val storage = checkNotNull(context).getSystemService(StorageManager::class.java)
        return storage.openProxyFileDescriptor(ParcelFileDescriptor.MODE_READ_ONLY, ReaderCallback(reader), handler)
    }

    override fun getType(uri: Uri): String? {
        val (_, header, key) = open(uri) ?: return null
        return runCatching { LockedFormat.readMeta(header, key).mime }.getOrNull()
    }

    /** The encrypted file of [uri], its header and its key, or null if it's missing or the folder is locked. */
    private fun open(uri: Uri): Triple<File, LockedHeader, ByteArray>? {
        val number = uri.lastPathSegment?.toLongOrNull() ?: return null
        val file = File(File(checkNotNull(context).filesDir, LOCKED_DIR), "$number.$ENCRYPTED_EXTENSION")
        if (!file.exists()) return null
        val header = runCatching { LockedFormat.readHeader(file) }.getOrNull() ?: return null
        val key = LockedVault.key(header) ?: return null
        return Triple(file, header, key)
    }

    override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun update(uri: Uri, values: ContentValues?, s: String?, a: Array<out String>?): Int = 0

    override fun delete(uri: Uri, s: String?, a: Array<out String>?): Int = 0

    /** Answers Android's reads of a proxy file descriptor from [reader]. */
    private class ReaderCallback(private val reader: LockedReader) : ProxyFileDescriptorCallback() {
        override fun onGetSize(): Long = reader.size

        override fun onRead(offset: Long, size: Int, data: ByteArray): Int = try {
            reader.read(offset, data, 0, size).coerceAtLeast(0)
        } catch (e: IOException) {
            throw ErrnoException("onRead", OsConstants.EIO, e)
        }

        override fun onRelease() = reader.close()
    }

    companion object {
        /** The thread answering the reads of every open file; never the main thread, which may be the reader. */
        private val handler by lazy { Handler(HandlerThread("locked-files").apply { start() }.looper) }

        /** The URI of the locked file numbered [number], for the app [packageName]. */
        fun uri(packageName: String, number: Long): Uri = "content://$packageName$AUTHORITY_SUFFIX/$number".toUri()
    }
}
