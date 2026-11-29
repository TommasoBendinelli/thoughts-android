// Written for Thoughts. License is GPLv3.
package com.github.barteksc.pdfviewer;

/**
 * Where the view goes for a place a link names (protocol/agent-notes.md "Links to a place in a
 * PDF"): the place near the top of the view, and its passage in view across. Offsets are the
 * view's scroll offsets (content position on screen = content coordinate + offset), before they
 * are clamped to the document.
 */
final class PlaceScrollGeometry {

    /** The share of the view above the place: near the top, with the line before it in view. */
    static final float TOP_SHARE = 0.12f;

    private PlaceScrollGeometry() {
    }

    /** The offset that shows content coordinate [content] at [share] of the view from its start. */
    static float nearStartOffset(float content, float viewportStart, float viewportEnd, float share) {
        return viewportStart + (viewportEnd - viewportStart) * share - content;
    }

    /**
     * The offset along one axis that brings [start, end] into view with the least move from
     * [current]: unchanged when it is in view already (with [margin] to the view's edges); when it
     * does not fit, its start [margin] from the view's start.
     */
    static float revealOffset(float current, float start, float end,
                              float viewportStart, float viewportEnd, float margin) {
        float size = viewportEnd - viewportStart;
        float edge = Math.max(0f, Math.min(margin, size / 4f));
        if (end - start > size - 2f * edge) {
            return viewportStart + edge - start;
        }
        if (start + current < viewportStart + edge) {
            return viewportStart + edge - start;
        }
        if (end + current > viewportEnd - edge) {
            return viewportEnd - edge - end;
        }
        return current;
    }

    /**
     * How visible a highlight is [elapsed] ms after it appeared, if it lasts [duration] ms and fades
     * out over its last [fade] ms: 1 until the fade, then down to 0.
     */
    static float highlightVisibility(long elapsed, long duration, long fade) {
        if (elapsed < 0 || elapsed >= duration) {
            return 0f;
        }
        long left = duration - elapsed;
        if (fade <= 0 || left >= fade) {
            return 1f;
        }
        return left / (float) fade;
    }
}
