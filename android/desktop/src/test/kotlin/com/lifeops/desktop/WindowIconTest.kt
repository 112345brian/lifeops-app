package com.lifeops.desktop

import org.junit.Assert.assertEquals
import org.junit.Test

class WindowIconTest {
    @Test fun everySizeIsBundledAtItsOwnSize() {
        assertEquals(WINDOW_ICON_SIZES, windowIcons().map { it.width })
        assertEquals(WINDOW_ICON_SIZES, windowIcons().map { it.height })
    }
}
