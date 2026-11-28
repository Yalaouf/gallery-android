package com.mephilia.gallery.ui.screens.home

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.History
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import coil3.compose.AsyncImage
import com.mephilia.gallery.data.MediaItem
import com.mephilia.gallery.data.Thumb
import com.mephilia.gallery.ui.theme.Dimens
import com.mephilia.gallery.ui.theme.Spacing

/** Opacity of a cover dimmed under an icon, such as the trash's. */
private const val DIMMED_COVER_ALPHA = 0.35f

/** Darkness of the gradient at the bottom of the "On this day" card, under its text. */
private const val BANNER_SCRIM_ALPHA = 0.6f

/** Opacity of the subtitle on the plain "On this day" card. */
private const val DIMMED_TEXT_ALPHA = 0.7f

/**
 * The "On this day" card, taking the full width at the top of the collections: its [cover] (one of the day's
 * photos) with the [title] and [subtitle] over it, or its icon on a plain background when there's nothing today.
 */
@Composable
internal fun OnThisDayBanner(title: String, subtitle: String, cover: MediaItem?, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier
            .fillMaxWidth()
            .height(Dimens.onThisDayBannerHeight)
            .clip(RoundedCornerShape(Dimens.cardCorner))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(onClick = onClick),
    ) {
        if (cover != null) {
            AsyncImage(Thumb(cover), null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = BANNER_SCRIM_ALPHA)))),
            )
        } else {
            Icon(
                Icons.Rounded.History, null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.align(Alignment.Center).size(Dimens.largeIcon),
            )
        }
        val textColor = if (cover != null) Color.White else MaterialTheme.colorScheme.onSurface
        Column(Modifier.align(Alignment.BottomStart).padding(Spacing.l)) {
            Text(title, color = textColor, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text(subtitle, color = textColor.copy(alpha = if (cover != null) 1f else DIMMED_TEXT_ALPHA), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/**
 * A collection as a list row: a thumbnail of its [cover] (or its [icon] when it has none), its [title] and, if
 * known, its [subtitle] (the item count). With [dimCover], the cover is faded under the icon, as for the trash.
 */
@Composable
internal fun CollectionRow(
    icon: ImageVector,
    title: String,
    subtitle: String?,
    cover: MediaItem?,
    modifier: Modifier = Modifier,
    dimCover: Boolean = false,
    onClick: () -> Unit,
) {
    Row(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Dimens.cardCorner))
            .clickable(onClick = onClick)
            .padding(horizontal = Spacing.s, vertical = Spacing.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(Dimens.collectionThumbnail)
                .clip(RoundedCornerShape(Dimens.listThumbnailCorner))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            contentAlignment = Alignment.Center,
        ) {
            if (cover != null) {
                AsyncImage(
                    Thumb(cover), null, contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize().then(if (dimCover) Modifier.alpha(DIMMED_COVER_ALPHA) else Modifier),
                )
            }
            if (cover == null || dimCover) Icon(icon, null, tint = MaterialTheme.colorScheme.onSurface)
        }
        Spacer(Modifier.width(Spacing.l))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle != null) {
                Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
