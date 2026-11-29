// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.html

import org.junit.Assert.assertEquals
import org.junit.Test

/** Where a page's selection icon row goes: above the selection, else below its handles, inside the page. */
class SelectionBarPositionTest {
    // A page 1000 × 2000 at (0, 300) in the window; a bar 400 × 120; handles take 80.
    private fun position(top: Int, bottom: Int, centerX: Int) = selectionBarPosition(
        barWidth = 400, barHeight = 120, pageLeft = 0, pageTop = 300, pageWidth = 1000, pageHeight = 2000,
        selectionTop = top, selectionBottom = bottom, selectionCenterX = centerX, handles = 80,
    )

    @Test
    fun aboveTheSelectionCentredOnIt() {
        assertEquals(300 to 300 + 500 - 120, position(top = 500, bottom = 560, centerX = 500))
    }

    @Test
    fun belowItsHandlesWhenThereIsNoRoomAbove() {
        assertEquals(300 to 300 + 100 + 80, position(top = 40, bottom = 100, centerX = 500))
    }

    @Test
    fun insideThePageAtItsEdges() {
        // Near the left and right edges the bar stays in the page.
        assertEquals(0, position(top = 500, bottom = 560, centerX = 20).first)
        assertEquals(600, position(top = 500, bottom = 560, centerX = 990).first)
        // A selection as tall as the page: the bar sits at the page's bottom, not below it.
        assertEquals(300 + 2000 - 120, position(top = 0, bottom = 1990, centerX = 500).second)
    }
}
