package com.mephilia.gallery.ui.components

import android.content.Context
import android.net.Uri
import androidx.activity.compose.LocalActivity
import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import com.mephilia.gallery.data.MotionVideo

/**
 * A player for the video at [uri], ready to play, [muted] or not. It falls back to another decoder if the
 * hardware one fails to initialize.
 */
@OptIn(UnstableApi::class)
fun createPlayer(context: Context, uri: Uri, muted: Boolean): ExoPlayer =
    ExoPlayer.Builder(context, DefaultRenderersFactory(context).setEnableDecoderFallback(true))
        .build()
        .apply {
            setMuted(muted)
            setMediaItem(MediaItem.fromUri(uri))
            prepare()
        }

/**
 * A player for the video of a Motion Photo: the [video] part of the file at [uri], read in place (nothing is
 * copied, which matters for the locked folder, whose files must never be written decrypted). It plays once.
 */
@OptIn(UnstableApi::class)
fun createMotionPlayer(context: Context, uri: Uri, video: MotionVideo, muted: Boolean): ExoPlayer {
    val source = ProgressiveMediaSource.Factory(DataSource.Factory { RangeDataSource(DefaultDataSource.Factory(context).createDataSource(), video.start, video.length) })
        .createMediaSource(MediaItem.fromUri(uri))
    return ExoPlayer.Builder(context, DefaultRenderersFactory(context).setEnableDecoderFallback(true))
        .build()
        .apply {
            setMuted(muted)
            setMediaSource(source)
            prepare()
        }
}

/**
 * Reads only the [length] bytes from [start] of what [upstream] opens: the video of a Motion Photo, as if it were
 * its own file.
 */
@OptIn(UnstableApi::class)
private class RangeDataSource(private val upstream: DataSource, private val start: Long, private val length: Long) : DataSource {
    override fun addTransferListener(transferListener: TransferListener) = upstream.addTransferListener(transferListener)

    override fun open(dataSpec: DataSpec): Long {
        val remaining = length - dataSpec.position
        val inRange = dataSpec.buildUpon()
            .setPosition(start + dataSpec.position)
            .setLength(if (dataSpec.length == C.LENGTH_UNSET.toLong()) remaining else minOf(dataSpec.length, remaining))
            .build()
        return upstream.open(inRange)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = upstream.read(buffer, offset, length)

    override fun getUri(): Uri? = upstream.uri

    override fun close() = upstream.close()
}

/**
 * When muted, disables the audio track entirely and doesn't request audio focus, so other apps
 * (e.g. YouTube in split screen) keep playing. Unmuted, focus is requested and other apps pause.
 */
fun ExoPlayer.setMuted(muted: Boolean) {
    val handleAudioFocus = !muted
    trackSelectionParameters = trackSelectionParameters.buildUpon()
        .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, muted)
        .build()
    setAudioAttributes(
        AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build(),
        handleAudioFocus,
    )
}

/**
 * True in split screen or a floating window. Reading the configuration makes it re-evaluated on every
 * configuration change.
 */
@Composable
fun isInMultiWindow(): Boolean {
    LocalConfiguration.current
    return LocalActivity.current?.isInMultiWindowMode == true
}
