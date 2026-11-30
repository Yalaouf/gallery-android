package com.mephilia.gallery.ui.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.util.Size
import android.view.View
import android.widget.RemoteViews
import com.mephilia.gallery.ExternalActivity
import com.mephilia.gallery.GalleryActivity
import com.mephilia.gallery.R
import com.mephilia.gallery.data.MediaItem
import com.mephilia.gallery.data.MediaQueries
import com.mephilia.gallery.data.MediaRepository
import com.mephilia.gallery.data.Prefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Size of the photo sent to the home screen, in pixels. The picture travels to the launcher in one message, which
 * has a size limit: at this size, in 16-bit colors, it stays well under it.
 */
private const val PHOTO_SIZE_PX = 480

/**
 * The "On this day" home screen widget: a photo taken on today's date in previous years, with how long ago,
 * opening it in the app when tapped. Without such a photo, it says so and opens the app.
 *
 * Android refreshes it every few hours (see the widget's settings in res/xml), so the photo changes during the day
 * and follows the date. Albums hidden from the Photos tab are left out, as in the app; the locked folder never
 * shows, since it isn't part of the gallery.
 */
class OnThisDayWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val pending = goAsync()
        scope.launch {
            try {
                val views = render(context.applicationContext)
                ids.forEach { manager.updateAppWidget(it, views) }
            } finally {
                pending.finish()
            }
        }
    }

    /** The widget's content: one of today's photos from past years, or a message. */
    private suspend fun render(context: Context): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_on_this_day)
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        val photos = try {
            val all = MediaRepository(context).loadAll().filter { !it.isVideo }
            MediaQueries.onThisDay(MediaQueries.withoutExcluded(all, Prefs(context).excludedAlbums), today, zone)
        } catch (_: SecurityException) {
            return message(context, views, R.string.widget_no_access)
        }
        val photo = photos.randomOrNull() ?: return message(context, views, R.string.widget_empty)
        val bitmap = runCatching {
            context.contentResolver.loadThumbnail(photo.uri, Size(PHOTO_SIZE_PX, PHOTO_SIZE_PX), null).copy(Bitmap.Config.RGB_565, false)
        }.getOrNull() ?: return message(context, views, R.string.widget_empty)

        val yearsAgo = today.year - Instant.ofEpochMilli(photo.dateTaken).atZone(zone).year
        views.setImageViewBitmap(R.id.widget_photo, bitmap)
        views.setViewVisibility(R.id.widget_photo, View.VISIBLE)
        views.setViewVisibility(R.id.widget_scrim, View.VISIBLE)
        views.setTextViewText(R.id.widget_title, context.getString(R.string.on_this_day))
        views.setTextViewText(R.id.widget_subtitle, context.resources.getQuantityString(R.plurals.years_ago, yearsAgo, yearsAgo))
        views.setViewVisibility(R.id.widget_subtitle, View.VISIBLE)
        views.setOnClickPendingIntent(R.id.widget_root, openPhoto(context, photo))
        return views
    }

    /** The widget showing only [text], opening the app when tapped. */
    private fun message(context: Context, views: RemoteViews, text: Int): RemoteViews {
        views.setViewVisibility(R.id.widget_photo, View.GONE)
        views.setViewVisibility(R.id.widget_scrim, View.GONE)
        views.setTextViewText(R.id.widget_title, context.getString(R.string.on_this_day))
        views.setTextViewText(R.id.widget_subtitle, context.getString(text))
        views.setViewVisibility(R.id.widget_subtitle, View.VISIBLE)
        val open = Intent(context, GalleryActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        views.setOnClickPendingIntent(R.id.widget_root, PendingIntent.getActivity(context, 0, open, PendingIntent.FLAG_IMMUTABLE))
        return views
    }

    /** Opens [photo] in the app's viewer. */
    private fun openPhoto(context: Context, photo: MediaItem): PendingIntent {
        val view = Intent(Intent.ACTION_VIEW)
            .setDataAndType(photo.uri, photo.mimeType)
            .setClass(context, ExternalActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return PendingIntent.getActivity(context, 1, view, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private companion object {
        /** Runs the updates, which read the gallery, off the main thread. */
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
