package com.mephilia.gallery.ui.components

import android.content.Context
import android.widget.Toast
import com.mephilia.gallery.R
import com.mephilia.gallery.data.LockedStore
import com.mephilia.gallery.data.MediaEvents
import com.mephilia.gallery.data.MediaItem
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * Moves items into the locked folder: copies them to private storage, then deletes the originals.
 * Returns true on success.
 *
 * Each copy then follows its original (see [LockedStore.settle]): it's removed again if the original is still in
 * the gallery (deletion declined), and kept if the original is gone. If the move is interrupted (the screen
 * closing, the app being stopped), the copies stay pending and are settled the next time the locked folder opens,
 * so an item never stays both in the gallery and in the locked folder.
 */
suspend fun moveToLocked(context: Context, access: MediaAccess, items: List<MediaItem>): Boolean {
    val store = LockedStore(context)
    val copies = ArrayList<MediaItem>()
    try {
        for (item in items) copies += store.add(item)
    } catch (_: Exception) {
        store.settle(copies.map { it.id })
        Toast.makeText(context, context.getString(R.string.lock_failed), Toast.LENGTH_LONG).show()
        return false
    }
    val deleted = access.delete(items.map { it.uri })
    store.settle(copies.map { it.id })
    if (!deleted) return false
    MediaEvents.removed(items.map { it.id })
    MediaEvents.changed()
    val count = items.size
    Toast.makeText(context, context.resources.getQuantityString(R.plurals.moved_to_locked, count, count), Toast.LENGTH_SHORT).show()
    return true
}

/**
 * Puts locked items back in the gallery, and says how many made it. Runs to the end even if the caller is
 * cancelled, so the lists are updated and the message shown once the items are back.
 */
suspend fun restoreFromLocked(context: Context, items: List<MediaItem>) = withContext(NonCancellable) {
    val failed = LockedStore(context).restore(items)
    MediaEvents.removed(items.map { it.id })
    MediaEvents.changed()
    val restored = items.size - failed
    Toast.makeText(context, context.resources.getQuantityString(R.plurals.restored_from_locked, restored, restored), Toast.LENGTH_SHORT).show()
}

/** Deletes locked items for good. */
suspend fun deleteLocked(context: Context, items: List<MediaItem>) {
    LockedStore(context).discard(items.map { it.id })
    MediaEvents.removed(items.map { it.id })
}

/** Favorites all items, or removes them from favorites if they all are already. */
suspend fun toggleFavorite(access: MediaAccess, items: List<MediaItem>) {
    if (items.isEmpty()) return
    val value = !items.all { it.favorite }
    if (access.setFavorite(items.map { it.uri }, value)) MediaEvents.favorited(items.map { it.id }, value)
}
