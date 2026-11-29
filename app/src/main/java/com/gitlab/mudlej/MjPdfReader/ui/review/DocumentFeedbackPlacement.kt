// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.review

import com.gitlab.mudlej.MjPdfReader.data.review.ReviewCardFeedback
import com.gitlab.mudlej.MjPdfReader.data.review.ReviewCardFeedback.Region
import com.gitlab.mudlej.MjPdfReader.data.review.ReviewFeedbackAnchoring

/** How far around the anchor's pages a relocated quote is searched (protocol/document-feedback.md §4). */
internal const val DOCUMENT_FEEDBACK_PAGE_WINDOW = 3

/**
 * Page furniture (a page number, a running head): a line within this fraction of the page's height
 * from its foot or head ([FeedbackAnswerText.withoutPageFurniture]; the server's FURNITURE_BAND).
 */
internal const val FURNITURE_BAND = 0.08f

/** Page furniture is set apart from the rest of the page's text by more than this many times its own height. */
internal const val FURNITURE_GAP = 1.5f

/**
 * The pages of the displayed PDF searched for a document feedback quote (spec §4.2), 1-based and
 * ascending: the anchor's own pages, or, when [widened], those plus up to
 * [DOCUMENT_FEEDBACK_PAGE_WINDOW] pages before and after each. Pages outside [pageCount] are left out.
 */
internal fun documentFeedbackSearchPages(anchorPages: Collection<Int>, pageCount: Int, widened: Boolean): List<Int> {
    val window = if (widened) DOCUMENT_FEEDBACK_PAGE_WINDOW else 0
    return anchorPages.flatMap { page -> (page - window)..(page + window) }
        .filter { it in 1..pageCount }.distinct().sorted()
}

/**
 * Where one document feedback record is drawn on the displayed PDF (spec §4): its own regions
 * when it was made on these PDF bytes ([displayedPdfSha256]); otherwise its quote searched (card
 * feedback's skeleton match, hyphen retry and context scoring) in the text of its anchor's pages,
 * then of the pages around them. [pageText] gives the text of whole pages, in order, joined with
 * line breaks ([FeedbackAnswerText.build] over full-page regions); it is only called when a search
 * is needed. Not found is [ReviewFeedbackAnchoring.State.ORPHANED], with no regions, and so is a
 * drawing or a text box on another PDF: it has no passage to find (spec §10, §11).
 */
internal fun placeDocumentFeedback(
    feedback: ReviewCardFeedback.Feedback,
    displayedPdfSha256: String,
    pageCount: Int,
    pageText: (List<Int>) -> FeedbackAnswerText?,
): FeedbackPlacement {
    if (feedback.isPageMark && !feedback.pdfSha256.equals(displayedPdfSha256, ignoreCase = true)) {
        return FeedbackPlacement(feedback, ReviewFeedbackAnchoring.State.ORPHANED, emptyList(), null)
    }
    val placed = placeQuote(feedback.pdfSha256, feedback.regions, feedback.exact, feedback.prefix, feedback.suffix,
        displayedPdfSha256, pageCount, pageText)
    return FeedbackPlacement(feedback, placed.state, placed.regions, placed.position)
}

/** Where a quoted passage is drawn on the displayed PDF, and how it was found ([placeQuote]). */
internal data class QuotePlacement(
    val state: ReviewFeedbackAnchoring.State,
    val regions: List<Region>,
    /** Where the passage starts in the searched text; null when it was not searched or not found. */
    val position: Int?,
)

/**
 * Where a passage anchored as document feedback is (document-feedback.md §4), for document feedback
 * and for the marks of a reading overlay (reading-overlays.md §4): the [anchorRegions] as they are
 * when the anchor's PDF ([anchorPdfSha256]) is the one displayed; otherwise [exact] (with its
 * [prefix] and [suffix]) searched in the text of the anchor's pages, then of the pages around them,
 * each time once more without the page furniture between the pages when it is not found as is.
 * The result is never written back.
 */
internal fun placeQuote(
    anchorPdfSha256: String,
    anchorRegions: List<Region>,
    exact: String,
    prefix: String,
    suffix: String,
    displayedPdfSha256: String,
    pageCount: Int,
    pageText: (List<Int>) -> FeedbackAnswerText?,
): QuotePlacement {
    if (displayedPdfSha256.isNotEmpty() && anchorPdfSha256.equals(displayedPdfSha256, ignoreCase = true)) {
        return QuotePlacement(ReviewFeedbackAnchoring.State.EXACT, anchorRegions, null)
    }
    val anchorPages = anchorRegions.map { it.page }.toSet()
    var searched = emptyList<Int>()
    for (widened in listOf(false, true)) {
        val pages = documentFeedbackSearchPages(anchorPages, pageCount, widened)
        if (pages.isEmpty() || pages == searched) continue
        searched = pages
        val text = pageText(pages) ?: continue
        var searchedText = text
        var resolution = ReviewFeedbackAnchoring.resolve(text.text, exact, prefix, suffix)
        // A passage that runs on across a page break: its quote leaves out the page number and the
        // running head between the pages, so the search does too.
        if (resolution.state != ReviewFeedbackAnchoring.State.RELOCATED && pages.size > 1) {
            val bare = text.withoutPageFurniture()
            if (bare.text.length < text.text.length) {
                searchedText = bare
                resolution = ReviewFeedbackAnchoring.resolve(bare.text, exact, prefix, suffix)
            }
        }
        val start = resolution.start
        val end = resolution.end
        if (resolution.state != ReviewFeedbackAnchoring.State.RELOCATED || start == null || end == null) continue
        val regions = searchedText.lineRegions(start, end)
        if (regions.isNotEmpty()) return QuotePlacement(ReviewFeedbackAnchoring.State.RELOCATED, regions, start)
    }
    return QuotePlacement(ReviewFeedbackAnchoring.State.ORPHANED, emptyList(), null)
}

/** Full-page regions of [pages], for building the text of whole pages with [FeedbackAnswerText.build]. */
internal fun wholePages(pages: List<Int>): List<Region> = pages.map { Region(it, 0.0, 0.0, 1.0, 1.0) }
