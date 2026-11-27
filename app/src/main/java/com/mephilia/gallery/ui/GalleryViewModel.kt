package com.mephilia.gallery.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import coil3.SingletonImageLoader
import com.mephilia.gallery.data.Album
import com.mephilia.gallery.data.AlbumSort
import com.mephilia.gallery.data.AppSettings
import com.mephilia.gallery.data.FAVORITES_ID
import com.mephilia.gallery.data.LOCKED_ID
import com.mephilia.gallery.data.LatestLoader
import com.mephilia.gallery.data.LOCKED_DIR
import com.mephilia.gallery.data.LockedFolder
import com.mephilia.gallery.data.LockedKeyNeedsAuthException
import com.mephilia.gallery.data.LockedStore
import com.mephilia.gallery.data.LockedVault
import com.mephilia.gallery.data.MediaEvents
import com.mephilia.gallery.data.MediaFilter
import com.mephilia.gallery.data.MediaItem
import com.mephilia.gallery.data.MediaQueries
import com.mephilia.gallery.data.MediaRepository
import com.mephilia.gallery.data.MediaSort
import com.mephilia.gallery.data.ON_THIS_DAY_ID
import com.mephilia.gallery.data.PHOTOS_ID
import com.mephilia.gallery.data.Prefs
import com.mephilia.gallery.data.VIDEOS_ID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.ZoneId
import kotlin.random.Random

/** Changes in the shared storage closer together than this are handled with a single reload. */
private const val CHANGE_DEBOUNCE_MS = 150L

/** Scheme of the plain files hidden before encryption. */
private const val FILE_SCHEME = "file"

/**
 * The gallery's state, shared by every screen: all photos and videos, the lists derived from them (sorted and
 * filtered photos, albums, favorites, on this day), the trash and the locked folder, and the view choices.
 *
 * The lists are recomputed in the background whenever the items or the view choices change. Each list keeps only
 * its latest load, so an older, slower query can't overwrite a newer result. Changes made by the app itself
 * ([MediaEvents]) are applied right away, without waiting for MediaStore's notification and the reload after it.
 */
class GalleryViewModel(app: Application) : AndroidViewModel(app) {
    /** Reads the photos and videos. */
    private val repo = MediaRepository(app)

    /** Remembers the view choices. */
    private val prefs = Prefs(app)

    /** The locked folder. */
    val lockedStore = LockedStore(app)

    /** The locked folder's items, only loaded while it's unlocked. */
    val locked = MutableStateFlow<List<MediaItem>>(emptyList())

    /** Whether the locked folder is unlocked. */
    val lockedUnlocked = MutableStateFlow(false)

    /** How many locked files can't be opened anymore (their key was erased, or they're damaged). */
    val lockedLost = MutableStateFlow(0)

    /** Encrypts the files hidden before encryption, while the folder is unlocked. */
    private var migration: Job? = null

    /** Set while the unlock prompt is shown: its PIN screen hides the app, which must not relock it. */
    @Volatile var authenticating = false

    /** Every photo and video, as loaded. */
    private val all = MutableStateFlow<List<MediaItem>>(emptyList())

    /** Every photo and video, unsorted and unfiltered. */
    val allItems: StateFlow<List<MediaItem>> = all

    /** The items in the trash, if it's shown. */
    val trash = MutableStateFlow<List<MediaItem>>(emptyList())

    /** Whether the first load is still running. */
    val loading = MutableStateFlow(true)

    /** When the app last replaced each file, by id, more precisely than MediaStore's dates. */
    private val replacedAt = HashMap<Long, Long>()

    /** How the photos are sorted. */
    val mediaSort = MutableStateFlow(prefs.mediaSort)

    /** Which items the photos tab shows. */
    val mediaFilter = MutableStateFlow(prefs.mediaFilter)

    /** How the albums are sorted. */
    val albumSort = MutableStateFlow(prefs.albumSort)

    /** Whether the albums are sorted in descending order. */
    val albumSortDescending = MutableStateFlow(prefs.albumSortDescending)

    /** Number of columns of the photo grid. */
    val gridColumns = MutableStateFlow(prefs.gridColumns)

    /** Seed of the random order, changed each time "Random" is picked. */
    private val shuffleSeed = MutableStateFlow(Random.nextLong())

    /** Relative paths of the pinned albums, in the order they were pinned. */
    val pinnedAlbums = MutableStateFlow(prefs.pinnedAlbums)

    /** Relative paths of the albums hidden from the Photos tab and the collections. */
    val excludedAlbums = MutableStateFlow(prefs.excludedAlbums)

    /** Every photo and video outside the excluded albums. */
    val visibleItems: StateFlow<List<MediaItem>> =
        combine(all, excludedAlbums) { items, excluded -> MediaQueries.withoutExcluded(items, excluded) }.inBackground()

    /** The photos tab's items: filtered and sorted, without the excluded albums. */
    val media: StateFlow<List<MediaItem>> =
        combine(visibleItems, mediaSort, mediaFilter, shuffleSeed) { items, sort, filter, seed ->
            MediaQueries.sort(MediaQueries.filter(items, filter), sort, seed)
        }.inBackground()

    /** The folders, sorted, with the pinned ones first. */
    val albums: StateFlow<List<Album>> =
        combine(all, albumSort, albumSortDescending, pinnedAlbums) { items, sort, descending, pinned ->
            MediaQueries.pinFirst(MediaQueries.albums(items, sort, descending), pinned)
        }.inBackground()

    /** The favorites, newest first. */
    val favorites: StateFlow<List<MediaItem>> =
        all.map { items -> items.filter { it.favorite }.sortedByDescending { it.dateTaken } }.inBackground()

    /** Photos and videos taken on today's date in previous years, newest year first, without the excluded albums. */
    val onThisDay: StateFlow<List<MediaItem>> =
        visibleItems.map { items ->
            val zone = ZoneId.systemDefault()
            MediaQueries.onThisDay(items, LocalDate.now(zone), zone)
        }.inBackground()

    /**
     * Loads every item. MediaStore dates have a one-second precision: a file the app replaced keeps its more
     * precise replace time unless it changed again since, otherwise the image cache key would flip and the
     * picture reload (a black flash).
     */
    private val mediaLoader = LatestLoader(
        viewModelScope,
        load = { repo.loadAll() },
        apply = { items ->
            all.value = items.map { item ->
                val replaced = replacedAt[item.id]
                if (replaced != null && replaced > item.dateModified) item.copy(dateModified = replaced) else item
            }
            loading.value = false
        },
    )

    /** Loads the trash, or empties it when it's hidden in the settings. */
    private val trashLoader = LatestLoader(
        viewModelScope,
        load = { if (AppSettings.current.showTrash) repo.loadTrash() else emptyList() },
        apply = { trash.value = it },
    )

    /**
     * Loads the locked folder. If it was relocked during the load, the hidden items must not come back into memory.
     * If its keys need the fingerprint or screen lock again, it's locked, so the unlock prompt shows.
     */
    private val lockedLoader = LatestLoader(
        viewModelScope,
        load = { runCatching { lockedStore.load() } },
        apply = { result -> if (lockedUnlocked.value) applyLocked(result) },
    )

    /** Whether [start] was called. */
    private var started = false

    init {
        viewModelScope.launch {
            AppSettings.flow.map { it.showTrash }.distinctUntilChanged().drop(1).collect { reloadTrash() }
        }
        viewModelScope.launch { MediaEvents.events.collect(::onEvent) }
    }

    /**
     * The items of a folder, or of a pseudo album (favorites, on this day, locked folder, all photos, all videos).
     * All photos and all videos follow the chosen sort, but not the photos / videos filter, and leave out the
     * excluded albums.
     */
    fun albumMedia(bucketId: Long): Flow<List<MediaItem>> = when (bucketId) {
        FAVORITES_ID -> favorites
        ON_THIS_DAY_ID -> onThisDay
        LOCKED_ID -> locked
        PHOTOS_ID, VIDEOS_ID -> combine(visibleItems, mediaSort, shuffleSeed) { items, sort, seed ->
            MediaQueries.sort(items.filter { it.isVideo == (bucketId == VIDEOS_ID) }, sort, seed)
        }.flowOn(Dispatchers.Default)
        else -> combine(all, mediaSort, mediaFilter, shuffleSeed) { items, sort, filter, seed ->
            MediaQueries.sort(MediaQueries.filter(items.filter { it.bucketId == bucketId }, filter), sort, seed)
        }.flowOn(Dispatchers.Default)
    }

    /** Unlocks the locked folder and loads its items. */
    fun unlock() {
        lockedUnlocked.value = true
        reloadLocked()
    }

    /**
     * Locks the locked folder again and forgets its items, its keys, and the pictures decrypted from it that are
     * still in the image cache.
     */
    fun relock() {
        lockedUnlocked.value = false
        lockedLoader.cancel()
        migration?.cancel()
        locked.value = emptyList()
        lockedLost.value = 0
        LockedVault.clear()
        val app = getApplication<Application>()
        SingletonImageLoader.get(app).memoryCache?.let { cache ->
            cache.keys.filter { key -> "${app.packageName}.locked/" in key.key || "/files/$LOCKED_DIR/" in key.key }.forEach(cache::remove)
        }
    }

    /** Deletes for good the locked files that can't be opened anymore. */
    fun discardLostLocked() {
        viewModelScope.launch {
            lockedStore.discardLost()
            reloadLocked()
        }
    }

    /**
     * Shows the locked folder's loaded [result], then encrypts the files hidden before encryption, if any. If the
     * keys need the fingerprint or screen lock again, the folder is locked.
     */
    private fun applyLocked(result: Result<LockedFolder>) {
        result.onSuccess { folder ->
            locked.value = folder.items
            lockedLost.value = folder.lost
            if (migration?.isActive != true && folder.items.any { it.uri.scheme == FILE_SCHEME }) {
                migration = viewModelScope.launch {
                    if (LockedStore(getApplication()).migrate() > 0) reloadLocked()
                }
            }
        }.onFailure { error ->
            if (error is LockedKeyNeedsAuthException) relock()
        }
    }

    /** Reloads the locked folder, if it's unlocked. */
    fun reloadLocked() {
        if (lockedUnlocked.value) lockedLoader.reload()
    }

    /** Loads the gallery and keeps it up to date with the shared storage. Only the first call does anything. */
    @OptIn(FlowPreview::class)
    fun start() {
        if (started) return
        started = true
        viewModelScope.launch {
            reload()
            repo.changes().debounce(CHANGE_DEBOUNCE_MS).collect { reload() }
        }
    }

    /**
     * Reloads when the app comes back to the foreground. While in the background, the app may be frozen by
     * Android, and MediaStore's change notifications (e.g. files deleted from another gallery) are then lost.
     */
    fun refresh() {
        if (started) reload()
    }

    /** Reloads the trash. */
    fun reloadTrash() = trashLoader.reload()

    /** Reloads every item and the trash. */
    fun reload() {
        reloadTrash()
        mediaLoader.reload()
    }

    /** Sorts the photos by [sort]; picking "Random" again shuffles them anew. */
    fun setMediaSort(sort: MediaSort) {
        if (sort == MediaSort.Random) shuffleSeed.value = Random.nextLong()
        mediaSort.value = sort
        prefs.mediaSort = sort
    }

    /** Shows the items [filter] lets through in the photos tab. */
    fun setMediaFilter(filter: MediaFilter) {
        mediaFilter.value = filter
        prefs.mediaFilter = filter
    }

    /** Sorts the albums by [sort]; picking the current sort again reverses the order. */
    fun setAlbumSort(sort: AlbumSort) {
        if (albumSort.value == sort) {
            albumSortDescending.value = !albumSortDescending.value
            prefs.albumSortDescending = albumSortDescending.value
        } else {
            albumSort.value = sort
            prefs.albumSort = sort
        }
    }

    /** Pins the album at [relativePath] at the top of the Albums tab, or unpins it. */
    fun togglePinned(relativePath: String) {
        val pinned = pinnedAlbums.value
        savePinned(if (relativePath in pinned) pinned - relativePath else pinned + relativePath)
    }

    /** Hides the album at [relativePath] from the Photos tab and the collections, or shows it again. */
    fun toggleExcluded(relativePath: String) {
        val excluded = excludedAlbums.value
        saveExcluded(if (relativePath in excluded) excluded - relativePath else excluded + relativePath)
    }

    /** Keeps the pin and exclusion of an album renamed from [oldPath] to [newPath]. */
    fun albumRenamed(oldPath: String, newPath: String) {
        if (oldPath in pinnedAlbums.value) savePinned(pinnedAlbums.value.map { if (it == oldPath) newPath else it })
        if (oldPath in excludedAlbums.value) saveExcluded(excludedAlbums.value - oldPath + newPath)
    }

    /** Forgets the pin and exclusion of the deleted album at [relativePath]. */
    fun albumDeleted(relativePath: String) {
        if (relativePath in pinnedAlbums.value) savePinned(pinnedAlbums.value - relativePath)
        if (relativePath in excludedAlbums.value) saveExcluded(excludedAlbums.value - relativePath)
    }

    /** Sets and saves the pinned albums. */
    private fun savePinned(pinned: List<String>) {
        pinnedAlbums.value = pinned
        prefs.pinnedAlbums = pinned
    }

    /** Sets and saves the excluded albums. */
    private fun saveExcluded(excluded: Set<String>) {
        excludedAlbums.value = excluded
        prefs.excludedAlbums = excluded
    }

    /** Shows the photo grid with [columns] columns. */
    fun setGridColumns(columns: Int) {
        gridColumns.value = columns
        prefs.gridColumns = columns
    }

    /**
     * Applies a change made by the app right away. A load started before the change would bring the old state
     * back, so it's restarted. A replaced file gets a new date, which changes its image cache keys so the new
     * content shows at once.
     */
    private fun onEvent(event: MediaEvents.Event) {
        when (event) {
            is MediaEvents.Event.Favorited -> {
                all.update { items -> items.map { if (it.id in event.ids) it.copy(favorite = event.favorite) else it } }
                mediaLoader.restartIfLoading()
            }
            is MediaEvents.Event.Removed -> {
                locked.update { items -> items.filter { it.id !in event.ids } }
                all.update { items -> items.filter { it.id !in event.ids } }
                trash.update { items -> items.filter { it.id !in event.ids } }
                mediaLoader.restartIfLoading()
                lockedLoader.restartIfLoading()
                reloadTrash()
            }
            is MediaEvents.Event.Replaced -> {
                val now = System.currentTimeMillis()
                replacedAt[event.id] = now
                all.update { items -> items.map { if (it.id == event.id) it.copy(dateModified = now) else it } }
                mediaLoader.restartIfLoading()
            }
            MediaEvents.Event.Changed -> {
                reload()
                reloadLocked()
            }
        }
    }

    /** Computes this flow in the background and keeps its latest value, starting with an empty list. */
    private fun <T> Flow<List<T>>.inBackground(): StateFlow<List<T>> =
        flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
}
