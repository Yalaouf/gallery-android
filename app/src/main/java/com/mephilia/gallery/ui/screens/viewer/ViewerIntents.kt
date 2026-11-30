package com.mephilia.gallery.ui.screens.viewer

import android.app.WallpaperManager
import android.content.Context
import android.content.Intent
import android.content.pm.LabeledIntent
import android.widget.Toast
import androidx.core.net.toUri
import com.mephilia.gallery.R
import com.mephilia.gallery.data.MediaItem
import java.util.Locale

/** Extra read by some apps handling "set as" to know the type of the picture. */
private const val EXTRA_MIME_TYPE = "mimeType"

/** Geo URI of a place, marked with a pin: latitude and longitude, to about ten centimeters. */
private const val GEO_URI_FORMAT = "geo:%.6f,%.6f?q=%.6f,%.6f"

/**
 * Offers [item] as wallpaper, contact picture… through the apps that support it. Android's own wallpaper screen
 * comes first: on many phones no app answers "set as" with a wallpaper choice (only some, like Google Photos, do),
 * so without it the wallpaper wasn't offered at all.
 */
internal fun setAs(context: Context, item: MediaItem) {
    val intent = Intent(Intent.ACTION_ATTACH_DATA).apply {
        setDataAndType(item.uri, item.mimeType)
        putExtra(EXTRA_MIME_TYPE, item.mimeType)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    val chooser = Intent.createChooser(intent, context.getString(R.string.action_set_as))
    wallpaperIntent(context, item)?.let { chooser.putExtra(Intent.EXTRA_INITIAL_INTENTS, arrayOf(it)) }
    runCatching { context.startActivity(chooser) }
}

/**
 * Android's screen for cropping [item] and setting it as wallpaper (home screen, lock screen or both), labelled
 * "Wallpaper"; null if the phone has none or can't open [item] (for instance a file from another app).
 */
private fun wallpaperIntent(context: Context, item: MediaItem): Intent? = runCatching {
    val crop = WallpaperManager.getInstance(context).getCropAndSetWallpaperIntent(item.uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    val target = crop.resolveActivity(context.packageManager) ?: return@runCatching null
    LabeledIntent(crop, target.packageName, context.getString(R.string.set_as_wallpaper), 0)
}.getOrNull()

/**
 * Opens a maps app at the given place, or says that none is installed.
 * Only the coordinates are handed over: Gallery itself never goes online.
 */
internal fun openInMaps(context: Context, latitude: Double, longitude: Double) {
    val geo = String.format(Locale.ROOT, GEO_URI_FORMAT, latitude, longitude, latitude, longitude)
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, geo.toUri())) }.onFailure {
        Toast.makeText(context, context.getString(R.string.no_maps_app), Toast.LENGTH_SHORT).show()
    }
}
