package com.lifeops.briefing

import org.junit.Assert.assertEquals
import org.junit.Test

class WidgetFitTest {
    private fun list(items: Int) =
        Block(fixedDp = 30, rowDp = 30, items = items, minRows = 3, maxRows = 8, overflowDp = 20)

    @Test
    fun `a section without room is left out whole, and a smaller one after it still shows`() {
        val fitted = fitBlocks(100, listOf(Block(60), Block(50), Block(40)))
        assertEquals(listOf(Fit(), null, Fit()), fitted.fits)
        assertEquals(0, fitted.spareDp)
    }

    @Test
    fun `a section is drawn small when only that fits`() {
        assertEquals(listOf(Fit(compact = true)), fitBlocks(90, listOf(Block(120, compactDp = 80))).fits)
    }

    @Test
    fun `a list shows fewer rows before it is left out, and counts its more line`() {
        assertEquals(Fit(rows = 1), fitBlocks(80, listOf(list(8))).fits.single())
        assertEquals(null, fitBlocks(79, listOf(list(8))).fits.single())
        assertEquals(Fit(rows = 5), fitBlocks(200, listOf(list(8))).fits.single())
        // Without a more line, all of them fit where they otherwise would not.
        assertEquals(Fit(rows = 4), fitBlocks(150, listOf(list(4))).fits.single())
    }

    @Test
    fun `lists take spare room only after every section has had its turn`() {
        val fitted = fitBlocks(200, listOf(list(8), Block(50)))
        assertEquals(listOf(Fit(rows = 3), Fit()), fitted.fits)
    }
}
