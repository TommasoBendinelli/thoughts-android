// Written for Thoughts. License is GPLv3.

package com.github.barteksc.pdfviewer;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * Where a reading overlay mark's comment marker goes (Thoughts protocol/reading-overlays.md §4):
 * just right of its passage, a small gap after the right edge of the passage's lines on the page of
 * its first line, level with that first line; never over the passage's own text. When the marker
 * would not fit inside the page there (text that fills the page's width), it goes in the page's
 * right margin as before. Markers that would overlap are moved down, one under the other.
 *
 * <p>Plain floats instead of {@code android.graphics.RectF}, so the rules are unit-testable without
 * a device. Rectangles are document coordinates at the current zoom; sizes and gaps are pixels.
 */
final class ReadingOverlayMarkerGeometry {
    /** The old margin place: this much of the page's width, at least 3/4 of the marker, in from its right edge (centre). */
    static final float MARGIN_INSET_RATIO = 0.045f;

    private ReadingOverlayMarkerGeometry() {
    }

    /** A rectangle, left < right and top < bottom. */
    static final class Box {
        final float left;
        final float top;
        final float right;
        final float bottom;

        Box(float left, float top, float right, float bottom) {
            this.left = left;
            this.top = top;
            this.right = right;
            this.bottom = bottom;
        }

        float centerY() {
            return (top + bottom) / 2f;
        }

        Box offsetTo(float newLeft, float newTop) {
            return new Box(newLeft, newTop, newLeft + (right - left), newTop + (bottom - top));
        }

        @Override
        public boolean equals(Object other) {
            if (!(other instanceof Box)) return false;
            Box box = (Box) other;
            return box.left == left && box.top == top && box.right == right && box.bottom == bottom;
        }

        @Override
        public int hashCode() {
            return java.util.Arrays.hashCode(new float[]{left, top, right, bottom});
        }

        @Override
        public String toString() {
            return "Box(" + left + ", " + top + ", " + right + ", " + bottom + ")";
        }
    }

    /** One marker to place: the page of the passage's first line, that page's bounds, and the passage's lines on it (first line first). */
    static final class Mark {
        final int page;
        final Box pageBounds;
        final List<Box> lines;

        Mark(int page, Box pageBounds, List<Box> lines) {
            this.page = page;
            this.pageBounds = pageBounds;
            this.lines = Collections.unmodifiableList(new ArrayList<>(lines));
        }
    }

    /**
     * The marker of each of [marks], in their order (null for one without lines): [size] square,
     * [gap] right of the widest of its passage's lines on its page, centred on the first line; in
     * the margin when that would leave the page. Then, page by page from the top, a marker that
     * overlaps one placed before it (horizontally and vertically, with [nudgeGap] between) goes
     * down under it; the earlier one in [marks] keeps its place on a tie.
     */
    static List<Box> place(List<Mark> marks, float size, float gap, float nudgeGap) {
        float safeSize = Math.max(0f, size);
        List<Box> placed = new ArrayList<>(Collections.nCopies(marks.size(), (Box) null));
        for (int index = 0; index < marks.size(); index++) {
            Box initial = initial(marks.get(index), safeSize, gap);
            placed.set(index, initial);
        }
        List<Integer> order = new ArrayList<>();
        for (int index = 0; index < marks.size(); index++) {
            if (placed.get(index) != null) order.add(index);
        }
        final List<Box> initialBoxes = new ArrayList<>(placed);
        Collections.sort(order, new Comparator<Integer>() {
            @Override
            public int compare(Integer a, Integer b) {
                int byPage = Integer.compare(marks.get(a).page, marks.get(b).page);
                if (byPage != 0) return byPage;
                int byTop = Float.compare(initialBoxes.get(a).top, initialBoxes.get(b).top);
                return byTop != 0 ? byTop : Integer.compare(a, b);
            }
        });
        List<Integer> settled = new ArrayList<>();
        for (int index : order) {
            Box current = placed.get(index);
            boolean moved = true;
            while (moved) {
                moved = false;
                for (int other : settled) {
                    if (marks.get(other).page != marks.get(index).page) continue;
                    Box before = placed.get(other);
                    if (overlaps(current, before, nudgeGap)) {
                        current = current.offsetTo(current.left, before.bottom + nudgeGap);
                        moved = true;
                    }
                }
            }
            placed.set(index, current);
            settled.add(index);
        }
        return placed;
    }

    /** Right of the passage on the marker's page, level with its first line; the margin when it does not fit. */
    static Box initial(Mark mark, float size, float gap) {
        if (mark.lines.isEmpty() || mark.pageBounds == null) return null;
        Box page = mark.pageBounds;
        float textRight = Float.NEGATIVE_INFINITY;
        for (Box line : mark.lines) textRight = Math.max(textRight, line.right);
        float centreY = mark.lines.get(0).centerY();
        float top = centreY - size / 2f;
        float left = textRight + gap;
        if (left + size > page.right) {
            float inset = Math.max(size * 0.75f, (page.right - page.left) * MARGIN_INSET_RATIO);
            left = page.right - inset - size / 2f;
        }
        return new Box(left, top, left + size, top + size);
    }

    private static boolean overlaps(Box a, Box b, float gap) {
        boolean across = a.left < b.right + gap && b.left < a.right + gap;
        boolean down = a.top < b.bottom + gap && b.top < a.bottom + gap;
        return across && down;
    }
}
