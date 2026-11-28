package com.mephilia.gallery.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.system.ErrnoException
import android.system.OsConstants
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.mephilia.gallery.R
import com.mephilia.gallery.data.MediaEvents
import kotlinx.coroutines.CancellationException
import java.io.FileNotFoundException

/** Longest error details copied, so a deep chain of errors stays a reasonable paste. */
private const val MAX_DETAILS_LENGTH = 8000

/**
 * Why a task failed, as far as the app can tell from the error, with a [message] saying it in plain words and
 * what to do. The error's own text is technical, can mention file paths, and is only shown on request (see
 * [FailureDialog]).
 */
enum class FailureCause(@StringRes val message: Int) {
    /** The storage is full. */
    NoSpace(R.string.failure_no_space),

    /** Android refused: a permission is missing, or the user declined. */
    NotAllowed(R.string.failure_not_allowed),

    /** A file disappeared while it was being used. */
    FileMissing(R.string.failure_file_missing),

    /** Anything else. */
    Unknown(R.string.failure_unknown),
}

/** The cause of this error, from the error itself and the ones it wraps. */
fun Throwable.failureCause(): FailureCause {
    for (error in generateSequence(this) { it.cause }) {
        val errno = (error as? ErrnoException)?.errno
        val text = error.message.orEmpty()
        when {
            errno == OsConstants.ENOSPC || "ENOSPC" in text || "No space left" in text -> return FailureCause.NoSpace
            error is SecurityException || errno == OsConstants.EACCES || errno == OsConstants.EPERM ||
                "EACCES" in text || "EPERM" in text || "Permission denied" in text -> return FailureCause.NotAllowed
            errno == OsConstants.ENOENT || error is FileNotFoundException || "ENOENT" in text ||
                "No such file" in text -> return FailureCause.FileMissing
        }
    }
    return FailureCause.Unknown
}

/** "[what]. [why and what to do]", for a message about a failed task. */
fun failureText(context: Context, @StringRes what: Int, error: Throwable): String =
    context.getString(R.string.failure_sentence, context.getString(what), context.getString(error.failureCause().message))

/**
 * The technical details of [error], to paste into a bug report: the app's and Android's versions, then the error
 * and what it wraps. Nothing is sent anywhere: the user copies them, and decides what to share.
 */
fun failureDetails(context: Context, error: Throwable): String {
    val version = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull()
    val header = "Gallery $version · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · ${Build.MANUFACTURER} ${Build.MODEL}"
    return "$header\n\n${error.stackTraceToString()}".take(MAX_DETAILS_LENGTH)
}

/** Copies [text] to the clipboard. Android 13 and later say so themselves; older versions get a message. */
fun copyFailureDetails(context: Context, text: String) {
    val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText(context.getString(R.string.failure_details_label), text))
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
        Toast.makeText(context, R.string.failure_details_copied, Toast.LENGTH_SHORT).show()
    }
}

/**
 * Runs [block], a task on gallery files; if it fails, says so in plain words ("[what]. [why]") and refreshes the
 * lists, since the files may have changed meanwhile (the next try then starts from what's really there). Returns
 * null on failure, and also when the user declined Android's request.
 */
suspend fun <T> reportingFailures(context: Context, @StringRes what: Int, block: suspend () -> T): T? =
    try {
        block()
    } catch (_: AccessDeniedException) {
        null
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Toast.makeText(context, failureText(context, what, e), Toast.LENGTH_LONG).show()
        MediaEvents.changed()
        null
    }

/**
 * Says that a task failed: [title], then what went wrong in plain words and what to do, from [error]. A discreet
 * button copies the technical details for a bug report.
 */
@Composable
fun FailureDialog(title: String, error: Throwable, onDismiss: () -> Unit) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(stringResource(error.failureCause().message)) },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_ok)) } },
        dismissButton = {
            TextButton(onClick = { copyFailureDetails(context, failureDetails(context, error)) }) {
                Text(stringResource(R.string.action_copy_details))
            }
        },
    )
}
