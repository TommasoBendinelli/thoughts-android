// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DocumentQuestionsTest {
    @Test
    fun aQuestionNamesThePassageItsPageAndThePictures() {
        val composed = DocumentQuestions.compose("The KL term   keeps\nthe policy close", " Why does it stay close? ",
            page = 3, pages = 25, documentName = "Example Paper", pictures = 1)
        assertEquals("Question: “The KL term keeps the policy close” (p. 3)", composed.title)
        assertEquals(listOf(
            "My question on \"Example Paper\", page 3; the passage is marked in blue on the page.",
            "Passage: \"The KL term keeps the policy close\"",
            "My question: Why does it stay close?",
            "Under the page: the picture I added to the question.",
            "Answer with a note (send_note) attached to this document.",
        ), composed.message.lines())
        assertEquals("phone_page", composed.origin.get("kind").asString)
        assertEquals(3, composed.origin.get("page").asInt)
        assertEquals(25, composed.origin.get("pages").asInt)
        assertEquals("Example Paper", composed.origin.get("document_name").asString)
    }

    @Test
    fun longQuotesAndQuestionsAreCutToFit() {
        val quote = "word ".repeat(100)
        val composed = DocumentQuestions.compose(quote, "q".repeat(5000), page = 1, pages = 1, documentName = "D", pictures = 0)
        assertTrue(composed.title.endsWith("…” (p. 1)"))
        assertTrue(composed.message.length <= DocumentQuestions.MAX_MESSAGE_LENGTH)
        assertTrue(composed.message.endsWith("Answer with a note (send_note) attached to this document."))
        assertFalse(composed.message.contains("Under the page"))
    }
}
