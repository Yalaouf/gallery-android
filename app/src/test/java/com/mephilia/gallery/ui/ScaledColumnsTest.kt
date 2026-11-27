package com.mephilia.gallery.ui

import com.mephilia.gallery.ui.components.scaledColumnCount
import org.junit.Assert.assertEquals
import org.junit.Test

/** The column setting is meant for a phone: wider windows get more columns, so thumbnails keep their size. */
class ScaledColumnsTest {
    @Test
    fun phonesKeepTheSetting() {
        for (columns in 2..6) {
            assertEquals(columns, scaledColumnCount(columns, 411f))
            assertEquals("never fewer on a narrow phone", columns, scaledColumnCount(columns, 360f))
        }
    }

    @Test
    fun widerWindowsGetProportionallyMore() {
        assertEquals("landscape phone, beside the rail", 8, scaledColumnCount(4, 834f))
        assertEquals("tablet in landscape", 12, scaledColumnCount(4, 1200f))
        assertEquals("unfolded foldable", 7, scaledColumnCount(4, 761f))
    }

    @Test
    fun thereIsALimit() {
        assertEquals(20, scaledColumnCount(6, 3000f))
    }
}
