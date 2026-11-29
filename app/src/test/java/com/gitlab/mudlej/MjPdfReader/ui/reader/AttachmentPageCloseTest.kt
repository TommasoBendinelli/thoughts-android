// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.reader

import org.junit.Assert.assertEquals
import org.junit.Test

/** When an HTML attachment page over the reader closes (X, Back, a document opened in its tab, a reset). */
class AttachmentPageCloseTest {
    @Test fun aShownOrOpeningPageCloses() {
        assertEquals(PageClose.CLOSE, attachmentPageClose(pageShownOrOpening = true, reviewPresenting = false, reviewSessionActive = false))
        // A review session showing a card made in the PDF does not keep a page the person opened.
        assertEquals(PageClose.CLOSE, attachmentPageClose(pageShownOrOpening = true, reviewPresenting = false, reviewSessionActive = true))
    }

    @Test fun nothingShownIsNothingToDo() {
        assertEquals(PageClose.NOTHING, attachmentPageClose(pageShownOrOpening = false, reviewPresenting = false, reviewSessionActive = false))
        assertEquals(PageClose.NOTHING, attachmentPageClose(pageShownOrOpening = false, reviewPresenting = false, reviewSessionActive = true))
    }

    @Test fun aReviewInTheCardsPageKeepsIt() {
        assertEquals(PageClose.KEEP_FOR_REVIEW, attachmentPageClose(pageShownOrOpening = true, reviewPresenting = true, reviewSessionActive = true))
        // Still opening the card's page.
        assertEquals(PageClose.KEEP_FOR_REVIEW, attachmentPageClose(pageShownOrOpening = false, reviewPresenting = true, reviewSessionActive = true))
    }

    @Test fun aReviewLeftFromAnEndedSessionNeverKeepsThePage() {
        assertEquals(PageClose.CLOSE, attachmentPageClose(pageShownOrOpening = true, reviewPresenting = true, reviewSessionActive = false))
        assertEquals(PageClose.CLOSE, attachmentPageClose(pageShownOrOpening = false, reviewPresenting = true, reviewSessionActive = false))
    }
}
