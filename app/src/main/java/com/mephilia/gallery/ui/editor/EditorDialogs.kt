package com.mephilia.gallery.ui.editor

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.window.DialogProperties
import com.mephilia.gallery.R
import com.mephilia.gallery.ui.theme.Spacing

/** Converts a progress fraction to a percentage. */
private const val PERCENT = 100

/**
 * A dialog showing the progress of a long task (saving, creating a GIF). It can't be dismissed by tapping
 * outside or pressing back, only with the cancel button when [onCancel] is given.
 *
 * @param progress from 0 to 1, or null when unknown (an indeterminate bar is shown).
 * @param onBackground if given, a button lets the task continue in the background and closes the dialog.
 */
@Composable
fun ProgressDialog(title: String, progress: Float?, onCancel: (() -> Unit)? = null, onBackground: (() -> Unit)? = null) {
    AlertDialog(
        onDismissRequest = {},
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
        title = { Text(title) },
        text = {
            Column {
                if (progress == null) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                } else {
                    LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(Spacing.s))
                    Text(stringResource(R.string.percent, (progress * PERCENT).toInt()), style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            if (onBackground != null) TextButton(onClick = onBackground) { Text(stringResource(R.string.action_continue_in_background)) }
        },
        dismissButton = onCancel?.let { { TextButton(onClick = it) { Text(stringResource(R.string.action_cancel)) } } },
    )
}

