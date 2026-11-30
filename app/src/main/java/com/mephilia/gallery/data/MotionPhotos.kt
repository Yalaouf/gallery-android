package com.mephilia.gallery.data

import android.content.Context
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.FileInputStream
import java.nio.ByteBuffer

/** Bytes read from the start of a photo to find its XMP data, which comes before the picture itself. */
private const val HEAD_BYTES = 256 * 1024

/** Where the type of an MP4 file's first box is, after its 32-bit size. */
private const val BOX_TYPE_OFFSET = 4L

/** Type of the first box of an MP4 file. */
private val FTYP = "ftyp".toByteArray(Charsets.US_ASCII)

/** How many results [MotionPhotos] keeps, so scrolling back up doesn't read the same files again. */
private const val CACHE_SIZE = 2000

/** Photo types that can be Motion Photos. */
private val MOTION_MIMES = setOf("image/jpeg", "image/jpg", "image/heic", "image/heif")

/** An item of the XMP container directory: `<Container:Item Item:Semantic="…" Item:Length="…" …/>`. */
private val CONTAINER_ITEM = Regex("""<Container:Item\b([^>]*?)/?>""")

/** An attribute of an XMP element: `prefix:Name="value"`. */
private val ATTRIBUTE = Regex("""([\w:]+)="([^"]*)"""")

/** The older way of placing the video: its distance from the end of the file, as an attribute or an element. */
private val MICRO_VIDEO_OFFSET = Regex("""GCamera:MicroVideoOffset(?:="|>)(\d+)""")

/**
 * Where the video of a Motion Photo is in its file.
 *
 * @param start the video's first byte.
 * @param length the video's size in bytes.
 */
data class MotionVideo(val start: Long, val length: Long)

/**
 * Motion Photos: photos that carry a short video, taken around the moment of the photo, appended to the end of
 * their file (Pixel phones, and the other phones using Google's format). The XMP data at the start of the file
 * says where it is.
 */
object MotionPhotos {
    /** Marks a file found not to be a Motion Photo, in [cache]. */
    private val NONE = MotionVideo(-1, 0)

    /** What was found for each file, by URI and modification date. */
    private val cache = LruCache<String, MotionVideo>(CACHE_SIZE)

    /** The video of [item] if it's a Motion Photo, or null. Reads the start of the file once, then remembers. */
    suspend fun videoOf(context: Context, item: MediaItem): MotionVideo? {
        if (item.isVideo || item.mimeType.lowercase() !in MOTION_MIMES) return null
        val key = "${item.uri}@${item.dateModified}"
        cache.get(key)?.let { return it.takeIf { found -> found !== NONE } }
        val found = withContext(Dispatchers.IO) { runCatching { read(context, item) }.getOrNull() }
        cache.put(key, found ?: NONE)
        return found
    }

    /** Reads the start of [item]'s file and checks that a video really starts where its XMP data says. */
    private fun read(context: Context, item: MediaItem): MotionVideo? =
        context.contentResolver.openFileDescriptor(item.uri, "r")?.use { descriptor ->
            val size = descriptor.statSize.takeIf { it > 0 } ?: return null
            FileInputStream(descriptor.fileDescriptor).channel.use { channel ->
                val head = ByteBuffer.allocate(minOf(HEAD_BYTES.toLong(), size).toInt())
                while (head.hasRemaining() && channel.read(head) > 0) Unit
                val video = locate(String(head.array(), 0, head.position(), Charsets.ISO_8859_1), size) ?: return null
                val type = ByteBuffer.allocate(FTYP.size)
                channel.position(video.start + BOX_TYPE_OFFSET)
                while (type.hasRemaining() && channel.read(type) > 0) Unit
                video.takeIf { type.array().contentEquals(FTYP) }
            }
        }

    /**
     * Where the video is in a file of [fileSize] bytes, from the [head] of the file (read as Latin-1 text), or
     * null if it declares none. Two ways are known:
     * - a container directory listing the file's parts in order, the video being the "MotionPhoto" one: each part
     *   after the main picture has a known length, so the video ends where the parts after it begin;
     * - the older "MicroVideoOffset", the video's distance from the end of the file.
     */
    internal fun locate(head: String, fileSize: Long): MotionVideo? {
        val items = CONTAINER_ITEM.findAll(head).map { item ->
            ATTRIBUTE.findAll(item.groupValues[1]).associate { it.groupValues[1].substringAfter(':') to it.groupValues[2] }
        }.toList()
        val index = items.indexOfFirst { it["Semantic"] == "MotionPhoto" }
        if (index >= 0) {
            val lengths = items.drop(index).map { it["Length"]?.toLongOrNull() ?: return null }
            val length = lengths.first()
            val start = fileSize - lengths.sum()
            if (length > 0 && start > 0) return MotionVideo(start, length)
        }
        val offset = MICRO_VIDEO_OFFSET.find(head)?.groupValues?.get(1)?.toLongOrNull() ?: return null
        return if (offset in 1 until fileSize) MotionVideo(fileSize - offset, offset) else null
    }
}
