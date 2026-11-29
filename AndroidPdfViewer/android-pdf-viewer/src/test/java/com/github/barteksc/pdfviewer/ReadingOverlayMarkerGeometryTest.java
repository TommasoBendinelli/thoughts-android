// Written for Thoughts. License is GPLv3.

package com.github.barteksc.pdfviewer;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Reading overlay comment markers next to their passage (reading-overlays.md §4): right of the
 * passage's lines on the page of its first line, level with that line; in the margin when the text
 * leaves no room; overlapping markers one under the other.
 */
public class ReadingOverlayMarkerGeometryTest {
    private static final float SIZE = 16f;
    private static final float GAP = 6f;
    private static final float NUDGE = 2f;
    /** A page 1000 wide, as a web article saved as PDF: a narrow column from 300 to 700. */
    private static final ReadingOverlayMarkerGeometry.Box PAGE = box(0f, 0f, 1000f, 1400f);

    private static ReadingOverlayMarkerGeometry.Box box(float left, float top, float right, float bottom) {
        return new ReadingOverlayMarkerGeometry.Box(left, top, right, bottom);
    }

    private static ReadingOverlayMarkerGeometry.Mark mark(int page, ReadingOverlayMarkerGeometry.Box... lines) {
        return new ReadingOverlayMarkerGeometry.Mark(page, PAGE, Arrays.asList(lines));
    }

    private static void assertBox(ReadingOverlayMarkerGeometry.Box expected, ReadingOverlayMarkerGeometry.Box actual) {
        String message = expected + " != " + actual;
        assertEquals(message, expected.left, actual.left, 1e-3f);
        assertEquals(message, expected.top, actual.top, 1e-3f);
        assertEquals(message, expected.right, actual.right, 1e-3f);
        assertEquals(message, expected.bottom, actual.bottom, 1e-3f);
    }

    private static List<ReadingOverlayMarkerGeometry.Box> place(ReadingOverlayMarkerGeometry.Mark... marks) {
        return ReadingOverlayMarkerGeometry.place(Arrays.asList(marks), SIZE, GAP, NUDGE);
    }

    @Test public void aNarrowColumnsMarkerSitsJustRightOfItsText() {
        // Three lines of a paragraph; the second is the widest; the first is 20 high, centred at 110.
        ReadingOverlayMarkerGeometry.Box marker = place(mark(0,
                box(320f, 100f, 690f, 120f), box(300f, 124f, 700f, 144f), box(300f, 148f, 520f, 168f))).get(0);
        assertBox(box(706f, 102f, 722f, 118f), marker);
        // Never over the passage's own text, and far from the old margin place (centre at 955).
        assertTrue(marker.left > 700f);
        assertTrue(marker.right < 900f);
    }

    @Test public void textAsWideAsThePageLeavesTheMarkerInTheMargin() {
        // Text to 990: no room for 6 + 16 before 1000; the old place, its centre 45 in from the edge.
        ReadingOverlayMarkerGeometry.Box marker = place(mark(0, box(40f, 200f, 990f, 220f))).get(0);
        assertBox(box(947f, 202f, 963f, 218f), marker);
        // Exactly room for it: right of the text, touching the page's edge.
        assertBox(box(984f, 202f, 1000f, 218f), place(mark(0, box(40f, 200f, 978f, 220f))).get(0));
        // A narrow page: the margin inset is at least 3/4 of the marker.
        ReadingOverlayMarkerGeometry.Mark narrow = new ReadingOverlayMarkerGeometry.Mark(0, box(0f, 0f, 100f, 200f),
                Collections.singletonList(box(10f, 50f, 95f, 60f)));
        assertBox(box(80f, 47f, 96f, 63f),
                ReadingOverlayMarkerGeometry.place(Collections.singletonList(narrow), SIZE, GAP, NUDGE).get(0));
    }

    @Test public void markersThatWouldOverlapGoOneUnderTheOther() {
        // Two marks ending on the same line at the same place: the second goes under the first.
        List<ReadingOverlayMarkerGeometry.Box> same = place(
                mark(0, box(300f, 100f, 700f, 120f)),
                mark(0, box(300f, 104f, 700f, 116f)));
        assertBox(box(706f, 102f, 722f, 118f), same.get(0));
        assertBox(box(706f, 120f, 722f, 136f), same.get(1));
        // Each moved marker can push the next one further down.
        List<ReadingOverlayMarkerGeometry.Box> three = place(
                mark(0, box(300f, 100f, 700f, 120f)),
                mark(0, box(300f, 100f, 700f, 120f)),
                mark(0, box(300f, 100f, 700f, 120f)));
        assertEquals(138f, three.get(2).top, 0f);
        // The upper one keeps its place whatever the order of the marks.
        List<ReadingOverlayMarkerGeometry.Box> reversed = place(
                mark(0, box(300f, 110f, 700f, 130f)),
                mark(0, box(300f, 100f, 700f, 120f)));
        assertEquals(102f, reversed.get(1).top, 0f);
        assertEquals(120f, reversed.get(0).top, 0f);
    }

    @Test public void markersApartOrOnOtherPagesStayWhereTheyAre() {
        List<ReadingOverlayMarkerGeometry.Box> apart = place(
                // Same line, but one passage ends at 400 and the other at 700: side by side.
                mark(0, box(300f, 100f, 400f, 120f)),
                mark(0, box(450f, 100f, 700f, 120f)),
                // Same place on another page.
                mark(1, box(300f, 100f, 700f, 120f)));
        assertBox(box(406f, 102f, 422f, 118f), apart.get(0));
        assertBox(box(706f, 102f, 722f, 118f), apart.get(1));
        assertBox(box(706f, 102f, 722f, 118f), apart.get(2));
        // A mark without lines on its page has no marker.
        assertNull(place(new ReadingOverlayMarkerGeometry.Mark(0, PAGE,
                Collections.<ReadingOverlayMarkerGeometry.Box>emptyList())).get(0));
    }
}
