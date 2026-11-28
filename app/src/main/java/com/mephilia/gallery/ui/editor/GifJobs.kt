package com.mephilia.gallery.ui.editor

import android.content.Context
import android.net.Uri
import com.mephilia.gallery.data.MediaEvents
import com.mephilia.gallery.data.MediaItem
import com.mephilia.gallery.data.MediaWriter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** What a GIF export is doing. */
sealed interface GifJobState {
    /** Creating the GIF, [progress] from 0 to 1. */
    data class Working(val progress: Float) : GifJobState

    /** Saved in the gallery as [name], at [uri]. */
    data class Done(val uri: Uri, val name: String) : GifJobState

    /** The export failed because of [error]. */
    data class Failed(val error: Throwable) : GifJobState

    /** The user cancelled it. */
    data object Cancelled : GifJobState
}

/**
 * A GIF being made from the video [videoName]. It runs on its own, outside the screen that started it, so it can
 * go on in the background (see [GifExportService]).
 *
 * @param id the job's number, also used for its notifications.
 */
class GifJob internal constructor(val id: Int, val videoName: String) {
    /** The job's state, starting at no progress. */
    internal val mutableState = MutableStateFlow<GifJobState>(GifJobState.Working(0f))

    /** What the job is doing. */
    val state: StateFlow<GifJobState> = mutableState

    /** Whether it went on in the background, followed by a notification instead of the dialog. */
    @Volatile
    var inBackground = false

    /** The coroutine making the GIF. */
    internal var job: Job? = null

    /** Stops the export; the state becomes [GifJobState.Cancelled]. */
    fun cancel() {
        job?.cancel()
    }
}

/**
 * The GIF exports in progress, kept for the whole life of the app rather than of a screen: the dialog follows one
 * while it's shown, and [GifExportService] takes over when the user continues in the background.
 */
object GifJobs {
    /** Runs the exports, independently of any screen. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Numbers the jobs. */
    private val nextId = AtomicInteger(1)

    /** The jobs not yet followed to their end, by id. */
    private val jobs = ConcurrentHashMap<Int, GifJob>()

    /** The job with [id], if it's still known. */
    fun get(id: Int): GifJob? = jobs[id]

    /** Forgets the job with [id], once its result was shown. */
    fun forget(id: Int) {
        jobs.remove(id)
    }

    /**
     * Starts exporting the part of [item] between [startMs] and [endMs] as a GIF, with the video's [edits], at most
     * [maxSide] pixels on its longest side, [fps] frames per second, looping or not. The GIF is saved as a new image
     * next to the video.
     */
    fun start(
        context: Context,
        item: MediaItem,
        info: VideoInfo,
        startMs: Long,
        endMs: Long,
        edits: PhotoEdits,
        maxSide: Int,
        fps: Int,
        loop: Boolean,
    ): GifJob {
        val app = context.applicationContext
        val gif = GifJob(nextId.getAndIncrement(), item.name)
        jobs[gif.id] = gif
        gif.job = scope.launch {
            val writer = MediaWriter(app)
            var temp: File? = null
            try {
                temp = writer.tempFile(GIF_EXTENSION)
                exportGif(app, item.uri, info, startMs, endMs, edits, maxSide, fps, loop, temp) {
                    gif.mutableState.value = GifJobState.Working(it)
                }
                val name = MediaWriter.copyName(item.name, GIF_EXTENSION)
                val uri = writer.insertCopy(item, temp, name, GIF_MIME)
                MediaEvents.changed()
                gif.mutableState.value = GifJobState.Done(uri, name)
            } catch (e: CancellationException) {
                gif.mutableState.value = GifJobState.Cancelled
                throw e
            } catch (e: Exception) {
                gif.mutableState.value = GifJobState.Failed(e)
            } finally {
                temp?.delete()
            }
        }
        return gif
    }
}
