package com.mephilia.gallery.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp

/** Width from which the window counts as wide: Material's "medium" windows (unfolded phones, tablets, landscape). */
private const val WIDE_WIDTH_DP = 600

/**
 * How much room the window has, to lay screens out for phones, landscape, unfolded foldables and tablets.
 *
 * @param wide at least [WIDE_WIDTH_DP] wide: the home screen uses a side navigation rail instead of the floating bar.
 * @param sideBySide wide and wider than tall: editors put their tools next to the preview instead of under it.
 */
@Immutable
data class WindowLayout(val wide: Boolean, val sideBySide: Boolean)

/**
 * The layout of the current window. It follows the window itself, not the screen: split screen, a floating
 * window, folding or unfolding, and rotating all change it.
 */
@Composable
fun windowLayout(): WindowLayout {
    val size = LocalWindowInfo.current.containerSize
    val widthDp = with(LocalDensity.current) { size.width.toDp() }
    val wide = widthDp >= WIDE_WIDTH_DP.dp
    return WindowLayout(wide = wide, sideBySide = wide && size.width > size.height)
}
