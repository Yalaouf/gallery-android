package com.mephilia.gallery.ui.screens.viewer

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MotionPhotosOn
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView
import coil3.compose.AsyncImage
import coil3.compose.AsyncImagePainter
import coil3.request.ImageRequest
import com.mephilia.gallery.R
import com.mephilia.gallery.data.MediaItem
import com.mephilia.gallery.data.MotionPhotos
import com.mephilia.gallery.data.MotionVideo
import com.mephilia.gallery.data.Thumb
import com.mephilia.gallery.ui.components.Zoomable
import com.mephilia.gallery.ui.components.createMotionPlayer
import com.mephilia.gallery.ui.theme.Spacing

/** Photos are decoded at this many times the screen size, to keep detail when zooming in. */
private const val ZOOM_DETAIL_FACTOR = 2

/** Largest size a photo is decoded at, in pixels, to stay within memory and GPU texture limits. */
private const val MAX_DECODED_SIZE_PX = 4096

/**
 * A photo in the viewer, zoomable, with [onTap] called on a single tap.
 *
 * The thumbnail shows until the full picture is decoded. After the file is replaced (edited), the previous
 * version stays on screen until the new one is ready, so there is no black frame. That key is saved state,
 * because the viewer is rebuilt when coming back from the editor.
 *
 * A Motion Photo gets a button, shown with the viewer's bars ([showControls]), that plays its video over the
 * photo once; tapping the video stops it. It stops too when the page isn't the [active] one anymore.
 *
 * @param controlsBottomPadding room taken by the viewer's bottom bar, which the button stays above.
 */
@Composable
internal fun PhotoPage(
    item: MediaItem,
    active: Boolean,
    muted: Boolean,
    showControls: Boolean,
    controlsBottomPadding: Dp,
    onTap: () -> Unit,
) {
    val context = LocalContext.current
    val motion by produceState<MotionVideo?>(null, item.uri, item.dateModified) { value = MotionPhotos.videoOf(context, item) }
    var playing by remember(item.id) { mutableStateOf(false) }
    LaunchedEffect(active) { if (!active) playing = false }
    Box(Modifier.fillMaxSize()) {
        PhotoPicture(item, onTap)
        val video = motion
        if (video != null && playing) MotionVideoPlayer(item, video, muted, onEnd = { playing = false })
        AnimatedVisibility(
            visible = video != null && !playing && showControls,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = controlsBottomPadding + Spacing.l),
        ) {
            FilledTonalButton(onClick = { playing = true }) {
                Icon(Icons.Rounded.MotionPhotosOn, null, Modifier.size(ButtonDefaults.IconSize))
                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                Text(stringResource(R.string.action_play_motion))
            }
        }
    }
}

/** The video of a Motion Photo, over the photo, played once; [onEnd] is called when it ends or is tapped. */
@Composable
private fun MotionVideoPlayer(item: MediaItem, video: MotionVideo, muted: Boolean, onEnd: () -> Unit) {
    val context = LocalContext.current
    val currentOnEnd by rememberUpdatedState(onEnd)
    val player = remember(item.uri, video) {
        createMotionPlayer(context, item.uri, video, muted).apply { playWhenReady = true }
    }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED) currentOnEnd()
            }

            override fun onPlayerError(error: PlaybackException) = currentOnEnd()
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    useController = false
                    this.player = player
                }
            },
            modifier = Modifier.fillMaxSize(),
        )
        Box(
            Modifier
                .fillMaxSize()
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onEnd),
        )
    }
}

/** The photo itself, zoomable, decoded at a size suited to the window. */
@Composable
private fun PhotoPicture(item: MediaItem, onTap: () -> Unit) {
    val context = LocalContext.current
    val window = LocalWindowInfo.current.containerSize
    val maxPx = (maxOf(window.width, window.height) * ZOOM_DETAIL_FACTOR).toInt().coerceAtMost(MAX_DECODED_SIZE_PX)
    var loaded by remember(item.id) { mutableStateOf(false) }
    var shownKey by rememberSaveable(item.id) { mutableStateOf<String?>(null) }
    val key = "full:${item.uri}@${item.dateModified}"

    Zoomable(Modifier.fillMaxSize(), onTap = onTap) {
        if (!loaded) {
            AsyncImage(
                model = Thumb(item),
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )
        }
        AsyncImage(
            model = remember(key, maxPx) {
                ImageRequest.Builder(context)
                    .data(item.uri)
                    .memoryCacheKey(key)
                    .placeholderMemoryCacheKey(shownKey)
                    .size(maxPx)
                    .build()
            },
            contentDescription = item.name,
            contentScale = ContentScale.Fit,
            onState = {
                if (it is AsyncImagePainter.State.Success) {
                    loaded = true
                    shownKey = key
                }
            },
            modifier = Modifier.fillMaxSize(),
        )
    }
}
