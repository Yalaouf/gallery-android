package com.mephilia.gallery.ui.editor

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.GifBox
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mephilia.gallery.R
import com.mephilia.gallery.data.MediaItem
import com.mephilia.gallery.ui.components.FailureDialog
import com.mephilia.gallery.ui.components.formatDuration
import com.mephilia.gallery.ui.theme.Spacing

/** The longest sides offered for a GIF, in pixels. */
private val GIF_SIZES = listOf(320, 480, 720, 1080)

/**
 * The frame rates offered for a GIF. 50 fps is the GIF maximum: delays are stored in hundredths of a second, and
 * players slow down delays under 2 (60 fps would play about 4 times too slowly).
 */
private val GIF_FPS = listOf(10, 15, 30, 50)

/** Size and frame rate picked when the dialog opens: the second of each list. */
private const val DEFAULT_CHOICE_INDEX = 1

/** From this size on, a warning says the GIF will be heavy. */
private const val HEAVY_GIF_SIZE = 720

/** Gap between the summary and the heavy GIF warning. */
private val WARNING_GAP = 6.dp

/**
 * Exports the part of a video between [startMs] and [endMs] as a GIF, with the video's [edits]: the user picks
 * the size, smoothness (frame rate) and looping, then follows the progress. The GIF is always saved as a new
 * image next to the video, and a message gives its name.
 *
 * The export runs on its own ([GifJobs]), after the GIFs started before it, which the dialog says while it waits.
 * "Continue in background" closes the dialog and lets [GifExportService]
 * follow it in a notification, without starting over. On Android 13 and later, the notification permission is
 * asked the first time. Closing the dialog any other way cancels the export.
 */
@Composable
fun GifExportFlow(
    item: MediaItem,
    info: VideoInfo,
    startMs: Long,
    endMs: Long,
    edits: PhotoEdits,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    var sizeIndex by rememberSaveable { mutableIntStateOf(DEFAULT_CHOICE_INDEX) }
    var fpsIndex by rememberSaveable { mutableIntStateOf(DEFAULT_CHOICE_INDEX) }
    var loop by rememberSaveable { mutableStateOf(true) }
    var job by remember { mutableStateOf<GifJob?>(null) }

    fun continueInBackground(gif: GifJob) {
        GifExportService.follow(context, gif)
        onDismiss()
    }

    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        job?.let(::continueInBackground)
    }

    DisposableEffect(job) {
        val gif = job
        onDispose { if (gif != null && !gif.inBackground) gif.cancel() }
    }

    val running = job
    if (running == null) {
        AlertDialog(
            onDismissRequest = onDismiss,
            icon = { Icon(Icons.Rounded.GifBox, null) },
            title = { Text(stringResource(R.string.gif_title)) },
            text = {
                GifOptions(
                    durationMs = endMs - startMs,
                    sizeIndex = sizeIndex,
                    fpsIndex = fpsIndex,
                    loop = loop,
                    onSizeChange = { sizeIndex = it },
                    onFpsChange = { fpsIndex = it },
                    onLoopChange = { loop = it },
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    job = GifJobs.start(context, item, info, startMs, endMs, edits, GIF_SIZES[sizeIndex], GIF_FPS[fpsIndex], loop)
                }) { Text(stringResource(R.string.gif_export)) }
            },
            dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
        )
        return
    }

    val state by running.state.collectAsStateWithLifecycle()
    when (val current = state) {
        GifJobState.Queued, is GifJobState.Working -> ProgressDialog(
            title = stringResource(if (current is GifJobState.Working) R.string.gif_creating else R.string.gif_queued),
            progress = (current as? GifJobState.Working)?.progress,
            onCancel = {
                running.cancel()
                onDismiss()
            },
            onBackground = {
                if (needsNotificationPermission(context)) askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                else continueInBackground(running)
            },
        )
        is GifJobState.Done -> LaunchedEffect(current) {
            GifJobs.forget(running.id)
            Toast.makeText(context, resources.getString(R.string.gif_saved, current.name), Toast.LENGTH_LONG).show()
            onDismiss()
        }
        is GifJobState.Failed -> FailureDialog(stringResource(R.string.gif_failed), current.error) {
            GifJobs.forget(running.id)
            onDismiss()
        }
        GifJobState.Cancelled -> LaunchedEffect(current) {
            GifJobs.forget(running.id)
            onDismiss()
        }
    }
}

/** Whether the notification permission must be asked first: Android 13 and later, if it isn't granted yet. */
private fun needsNotificationPermission(context: Context): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED

/**
 * The GIF options: size, smoothness and looping, then a summary (size, duration, frame count)
 * and a warning when the GIF will be heavy.
 */
@Composable
private fun GifOptions(
    durationMs: Long,
    sizeIndex: Int,
    fpsIndex: Int,
    loop: Boolean,
    onSizeChange: (Int) -> Unit,
    onFpsChange: (Int) -> Unit,
    onLoopChange: (Boolean) -> Unit,
) {
    Column {
        Text(stringResource(R.string.gif_size), style = MaterialTheme.typography.labelLarge)
        Spacer(Modifier.height(Spacing.s))
        Choices(GIF_SIZES.map { "$it" }, sizeIndex, onSizeChange)
        Spacer(Modifier.height(Spacing.l))
        Text(stringResource(R.string.gif_smoothness), style = MaterialTheme.typography.labelLarge)
        Spacer(Modifier.height(Spacing.s))
        Choices(GIF_FPS.map { stringResource(R.string.gif_fps, it) }, fpsIndex, onFpsChange)
        Row(
            Modifier
                .fillMaxWidth()
                .padding(top = Spacing.s)
                .clickable { onLoopChange(!loop) },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Rounded.Repeat, null)
            Text(stringResource(R.string.gif_loop), Modifier.weight(1f).padding(start = Spacing.m), style = MaterialTheme.typography.labelLarge)
            Switch(checked = loop, onCheckedChange = onLoopChange)
        }
        Spacer(Modifier.height(Spacing.s))
        val frames = gifFrameCount(durationMs, GIF_FPS[fpsIndex])
        Text(
            pluralStringResource(R.plurals.gif_summary, frames, GIF_SIZES[sizeIndex], formatDuration(durationMs), frames),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (GIF_SIZES[sizeIndex] >= HEAVY_GIF_SIZE) {
            Spacer(Modifier.height(WARNING_GAP))
            Text(
                stringResource(R.string.gif_heavy_warning),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.tertiary,
            )
        }
    }
}

/** A row of segmented buttons, one per label, the one at [selected] highlighted. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Choices(labels: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        labels.forEachIndexed { index, label ->
            SegmentedButton(
                selected = selected == index,
                onClick = { onSelect(index) },
                shape = SegmentedButtonDefaults.itemShape(index, labels.size),
                icon = {},
            ) { Text(label, maxLines = 1) }
        }
    }
}
