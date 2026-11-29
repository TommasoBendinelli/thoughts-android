// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.reader

import com.gitlab.mudlej.MjPdfReader.data.html.HtmlReaderModel
import com.gitlab.mudlej.MjPdfReader.data.html.LivePageFeedback
import com.gitlab.mudlej.MjPdfReader.data.html.LivePageFeedbackAction
import com.gitlab.mudlej.MjPdfReader.data.html.LivePageFeedbackRequest
import com.gitlab.mudlej.MjPdfReader.data.html.LivePageFeedbackTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Like, Dislike, Question… and Comment… on an embedded HTML page of a folder (26 Nov 2026: the phone
 * offered only Copy and New review card there): the selection becomes the quote of a record made in
 * the page, as the Mac makes it (document-feedback.md §8, view html_attachment).
 */
class HtmlPageFeedbackTest {
    private val page = "docs-concepts-0a1b2c/tex/support/html/simulation.html"
    private val pageSha = "a".repeat(64)
    private val target = LivePageFeedbackTarget(page, pageSha, "0f8fad5b-d9cb-469f-a165-70867728950e", "b".repeat(64),
        "concepts-0a1b2c_course_notes.pdf")

    private fun selection(exact: String, prefix: String, suffix: String, hash: String?) = HtmlReaderModel.Selection(
        text = exact, quote = HtmlReaderModel.TextQuote(exact, prefix, suffix), sourceRange = null, sourceLines = null,
        answerCardId = null, answerQuote = null, bounds = emptyList(), pageHash = hash,
    )

    @Test
    fun theSelectionIsQuotedAsAPageQuote() {
        val marked = feedbackSelection(selection("each  agent\nalso gets its own   factor-1 step",
            "Left: one ability per agent, with the networks' steps reused (your assumption). Right:", " fitted from its own runs.", "#sim"))
        assertNotNull(marked)
        val quote = marked!!.quote
        assertEquals("each agent also gets its own factor-1 step", quote.exact)
        // The context is cut to the record's length, the end of what comes before, the start of what follows.
        assertEquals(LivePageFeedback.CONTEXT_LENGTH, quote.prefix.codePointCount(0, quote.prefix.length))
        assertTrue(quote.prefix, quote.prefix.endsWith("(your assumption). Right:"))
        // The space between the passage and what follows stays: the quote is found as the page has it.
        assertEquals(" fitted from its own runs.", quote.suffix)
        assertEquals("#sim", quote.hash)
    }

    @Test
    fun aPageStateThatCannotBeStoredIsTheFirstState() {
        assertEquals("", feedbackSelection(selection("steps", "", "", null))!!.quote.hash)
        assertEquals("", feedbackSelection(selection("steps", "", "", "no-hash-sign"))!!.quote.hash)
    }

    @Test
    fun noQuoteNoFeedback() {
        assertNull(feedbackSelection(HtmlReaderModel.Selection("text", null, null, null, null, null, emptyList())))
        assertNull(feedbackSelection(selection("   ", "a", "b", "#x")))
    }

    @Test
    fun theRequestCrossesToTheSaveScreenAndAnchorsInThePage() {
        val quote = feedbackSelection(selection("the networks' steps", "with ", " reused", "#sim"))!!.quote
        val request = LivePageFeedbackRequest(LivePageFeedbackAction.QUESTION, target, quote, captureName = null)
        val extras = request.extras()
        assertEquals(request, LivePageFeedbackRequest.fromExtras { extras[it] })
        val anchor = LivePageFeedback.anchor(target, quote)
        assertEquals(page, anchor.htmlAttachment!!.path)
        assertEquals(pageSha, anchor.htmlAttachment!!.sha256)
        assertEquals("#sim", anchor.htmlAttachment!!.hash)
        // An embedded page has no live load, and the passage is never drawn on the PDF.
        assertNull(anchor.htmlAttachment!!.live)
        assertTrue(anchor.regions.isEmpty())
    }
}
