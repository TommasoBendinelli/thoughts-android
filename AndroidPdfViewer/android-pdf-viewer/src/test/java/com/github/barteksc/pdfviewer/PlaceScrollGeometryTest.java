// Written for Thoughts. License is GPLv3.
package com.github.barteksc.pdfviewer;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class PlaceScrollGeometryTest {

    @Test
    public void thePlaceComesNearTheTopOfTheView() {
        // A point 5000 px down the document in a view 1000 px high: 120 px from the view's top.
        assertEquals(-4880f, PlaceScrollGeometry.nearStartOffset(5000f, 0f, 1000f, 0.12f), 1e-3f);
        // Under a bar 100 px high: 12 % of the 900 px still in view, from its top.
        assertEquals(-4792f, PlaceScrollGeometry.nearStartOffset(5000f, 100f, 1000f, 0.12f), 1e-3f);
    }

    @Test
    public void aPassageInViewAcrossStaysWhereItIs() {
        assertEquals(-200f, PlaceScrollGeometry.revealOffset(-200f, 300f, 900f, 0f, 1080f, 40f), 0f);
    }

    @Test
    public void aPassageOutOfViewAcrossComesInWithTheLeastMove() {
        // Off to the right: its right end at the margin from the view's right.
        assertEquals(-860f, PlaceScrollGeometry.revealOffset(0f, 1200f, 1900f, 0f, 1080f, 40f), 0f);
        // Off to the left: its start at the margin from the view's left.
        assertEquals(-260f, PlaceScrollGeometry.revealOffset(-1000f, 300f, 900f, 0f, 1080f, 40f), 0f);
    }

    @Test
    public void aPassageWiderThanTheViewStartsAtItsLeft() {
        assertEquals(-260f, PlaceScrollGeometry.revealOffset(-1500f, 300f, 2300f, 0f, 1080f, 40f), 0f);
        // A point is a passage without width.
        assertEquals(-1160f, PlaceScrollGeometry.revealOffset(0f, 2200f, 2200f, 0f, 1080f, 40f), 0f);
    }

    @Test
    public void theHighlightLastsThenFades() {
        assertEquals(1f, PlaceScrollGeometry.highlightVisibility(0L, 6000L, 400L), 0f);
        assertEquals(1f, PlaceScrollGeometry.highlightVisibility(5600L, 6000L, 400L), 0f);
        assertEquals(0.5f, PlaceScrollGeometry.highlightVisibility(5800L, 6000L, 400L), 1e-6f);
        assertEquals(0f, PlaceScrollGeometry.highlightVisibility(6000L, 6000L, 400L), 0f);
        assertEquals(0f, PlaceScrollGeometry.highlightVisibility(-1L, 6000L, 400L), 0f);
    }
}
