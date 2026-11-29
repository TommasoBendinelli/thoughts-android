// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.links

import com.shockwave.pdfium.PdfiumCore
import java.io.File

/**
 * A passage of a page in PDF points, origin at the bottom left of the page as in the reader's
 * other links: [left] < [right] and [bottom] < [top].
 */
data class PdfPointRect(val left: Float, val bottom: Float, val right: Float, val top: Float)

/**
 * A link from one document, or from an agent note, to a place of another installed PDF
 * (protocol/agent-notes.md "Links to a place in a PDF"): its page, the point ([x], [y], PDF points;
 * NaN when not given) that the reader shows near the top of the view, and the passage ([rect]) it
 * highlights.
 */
data class RemotePdfLink(
    val filename: String,
    val pageIndex: Int,
    val x: Float,
    val y: Float,
    val rect: PdfPointRect? = null,
) {
    /** Whether the link names more than its page. */
    val hasPlace: Boolean get() = x.isFinite() || y.isFinite() || rect != null

    /**
     * The place on a page of [pageWidth] × [pageHeight] points, as fractions of the page from its
     * top left; null when the link names only its page or the page has no size.
     */
    fun placeOnPage(pageWidth: Float, pageHeight: Float): PagePlace? {
        if (!hasPlace || !(pageWidth > 0f && pageHeight > 0f) || !pageWidth.isFinite() || !pageHeight.isFinite()) return null
        val passage = rect?.let { pdfPointRectOnPage(it, pageWidth, pageHeight) }
        val pointX = when {
            x.isFinite() -> (x / pageWidth).coerceIn(0f, 1f)
            y.isFinite() -> Float.NaN
            else -> passage?.left ?: Float.NaN
        }
        val pointY = when {
            y.isFinite() -> ((pageHeight - y) / pageHeight).coerceIn(0f, 1f)
            x.isFinite() -> 0f
            else -> passage?.top ?: 0f
        }
        return PagePlace(pointX, pointY, passage)
    }
}

/**
 * A place on a page as fractions of the page from its top left corner (pixels of the page shown
 * are these times its size on screen): the point [x] (NaN: keep the view's horizontal position),
 * [y], and the passage to highlight.
 */
data class PagePlace(val x: Float, val y: Float, val passage: PageFractionRect?)

/** A rectangle of a page as fractions from its top left corner: [left] < [right], [top] < [bottom]. */
data class PageFractionRect(val left: Float, val top: Float, val right: Float, val bottom: Float)

private val remotePdfPattern = Regex("^${PdfiumCore.REMOTE_PDF_LINK_SCHEME}:([A-Za-z0-9][A-Za-z0-9_.-]*\\.pdf)\\?(.*)$")
private val pagePattern = Regex("[0-9]{1,6}")
private val numberPattern = Regex("[-+]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)")

/**
 * The link [value] names, or null when it is not a link to a page of a Library PDF. The page is
 * required; `x`, `y` and `rect` are optional, in any order, and other parameters are ignored. A
 * place that is not well formed (a coordinate that is not a number, a rect without four numbers,
 * a parameter given twice) is dropped as a whole: the link still opens its page.
 */
fun parseRemotePdfLink(value: String?): RemotePdfLink? {
    val match = value?.let(remotePdfPattern::matchEntire) ?: return null
    val parameters = match.groupValues[2].split('&').map { it.substringBefore('=') to it.substringAfter('=', "") }
    val page = parameters.filter { it.first == "page" }.singleOrNull()?.second
        ?.takeIf(pagePattern::matches)?.toInt() ?: return null
    val pageOnly = RemotePdfLink(match.groupValues[1], page, Float.NaN, Float.NaN)
    val given = parameters.groupBy({ it.first }, { it.second })
    if (listOf("x", "y", "rect").any { (given[it]?.size ?: 0) > 1 }) return pageOnly
    fun number(text: String): Float? = text.trim().takeIf(numberPattern::matches)?.toFloatOrNull()?.takeIf(Float::isFinite)
    val x = given["x"]?.single()?.let { number(it) ?: return pageOnly } ?: Float.NaN
    val y = given["y"]?.single()?.let { number(it) ?: return pageOnly } ?: Float.NaN
    val rect = given["rect"]?.single()?.let { text ->
        val values = text.replace("%2C", ",", ignoreCase = true).split(',').map { number(it) ?: return pageOnly }
        if (values.size != 4) return pageOnly
        pdfPointRect(values[0], values[1], values[2], values[3])
    }
    return pageOnly.copy(x = x, y = y, rect = rect)
}

/** The passage between two corners given in either order; null when it has no area (nothing to highlight). */
fun pdfPointRect(x0: Float, y0: Float, x1: Float, y1: Float): PdfPointRect? =
    PdfPointRect(minOf(x0, x1), minOf(y0, y1), maxOf(x0, x1), maxOf(y0, y1)).takeIf { it.right > it.left && it.top > it.bottom }

/**
 * [rect] of a page [pageWidth] × [pageHeight] points as fractions of the page from its top left:
 * PDF points count up from the bottom of the page, the page on screen down from its top. The part
 * on the page; null when none of it is.
 */
fun pdfPointRectOnPage(rect: PdfPointRect, pageWidth: Float, pageHeight: Float): PageFractionRect? {
    if (!(pageWidth > 0f && pageHeight > 0f)) return null
    val passage = PageFractionRect(
        left = (rect.left / pageWidth).coerceIn(0f, 1f),
        top = ((pageHeight - rect.top) / pageHeight).coerceIn(0f, 1f),
        right = (rect.right / pageWidth).coerceIn(0f, 1f),
        bottom = ((pageHeight - rect.bottom) / pageHeight).coerceIn(0f, 1f),
    )
    return passage.takeIf { it.right > it.left && it.bottom > it.top }
}

/** Only plain Library filenames in [directory] may be opened from a link. */
fun installedRemotePdf(directory: File, filename: String): File? =
    File(directory, filename).takeIf { parseRemotePdfLink("${PdfiumCore.REMOTE_PDF_LINK_SCHEME}:$filename?page=0") != null && it.isFile }

const val EXTRA_REMOTE_PDF_LINK = "org.tbend.thoughts.REMOTE_PDF_LINK"
