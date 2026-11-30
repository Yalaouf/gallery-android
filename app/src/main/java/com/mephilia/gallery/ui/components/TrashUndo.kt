package com.mephilia.gallery.ui.components

import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import com.mephilia.gallery.R
import com.mephilia.gallery.data.MediaEvents
import com.mephilia.gallery.data.MediaItem
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Items just moved to the trash, which [TrashUndoHost] offers to put back with "Undo". Only the latest offer
 * counts: moving other items to the trash replaces it.
 */
object TrashUndo {
    /** The offers; one is kept for a host that's busy showing the previous one. */
    private val flow = MutableSharedFlow<List<MediaItem>>(extraBufferCapacity = 1)

    /** The items just moved to the trash, each time some are. */
    val offers: SharedFlow<List<MediaItem>> = flow

    /** Offers to put [items] back, right after they were moved to the trash. */
    fun offer(items: List<MediaItem>) {
        if (items.isNotEmpty()) flow.tryEmit(items)
    }
}

/**
 * Shows a short message after items are moved to the trash, with an "Undo" button that takes them out of the
 * trash again (asking Android first if needed, as the trash screen's "Restore" does). The message stays a few
 * seconds (longer if the accessibility settings ask for more time), and goes away sooner when other items are
 * moved to the trash.
 */
@Composable
fun TrashUndoHost(modifier: Modifier = Modifier) {
    val resources = LocalResources.current
    val access = rememberMediaAccess()
    val scope = rememberCoroutineScope()
    val host = remember { SnackbarHostState() }
    LaunchedEffect(host) {
        TrashUndo.offers.collectLatest { items ->
            val count = items.size
            val result = host.showSnackbar(
                message = resources.getQuantityString(R.plurals.moved_to_trash, count, count),
                actionLabel = resources.getString(R.string.action_undo),
                duration = SnackbarDuration.Short,
            )
            if (result == SnackbarResult.ActionPerformed) {
                scope.launch { if (access.restore(items.map { it.uri })) MediaEvents.changed() }
            }
        }
    }
    SnackbarHost(host, modifier)
}
