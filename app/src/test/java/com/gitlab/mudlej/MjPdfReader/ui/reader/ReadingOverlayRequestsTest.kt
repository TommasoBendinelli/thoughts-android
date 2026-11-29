// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Overlay tab's Copy request: four kinds, the same keys and texts as the desktop (part/readingoverlayrequests.h). */
class ReadingOverlayRequestsTest {
    private val document = ReadingOverlayRequestDocument(" Course notes ", "paper.pdf", "c1e62ecc-2dfb-4259-97cc-e319b1186848")

    @Test fun fourKindsWithTheDesktopsKeys() {
        assertEquals(listOf("mental_model", "document", "first_pass", "question"), ReadingOverlayRequests.Kind.entries.map { it.key })
        ReadingOverlayRequests.Kind.entries.forEach { assertEquals(it, ReadingOverlayRequests.fromKey(it.key)) }
        assertEquals(ReadingOverlayRequests.Kind.MENTAL_MODEL, ReadingOverlayRequests.fromKey(null))
        assertEquals(ReadingOverlayRequests.Kind.MENTAL_MODEL, ReadingOverlayRequests.fromKey("unknown"))
    }

    @Test fun theRequestNamesTheDocumentAndWhatToBaseTheMarksOn() {
        val mental = ReadingOverlayRequests.text(ReadingOverlayRequests.Kind.MENTAL_MODEL, document)!!
        assertEquals(
            "Make a reading overlay in Thoughts (add_reading_overlay) for \"Course notes\" (Library PDF paper.pdf, " +
                "document ID c1e62ecc-2dfb-4259-97cc-e319b1186848).\n" +
                "Base it on what I already know: read my Mental Model (mental_model) and call knowledge_profile for its topics. Mark what I should " +
                "read carefully, what I can skim, and what I can skip because I know it already, each with a short comment on why (for a skip, " +
                "what shows I know it). Add note marks where a term or step is new to me, explaining it in a line.\n" +
                "Mark sections and paragraphs, not single sentences, and quote the PDF's text exactly. When it is done, send me a short note " +
                "(send_note, attached to this document) that links the overlay with its open_url.\n",
            mental,
        )
        assertTrue(ReadingOverlayRequests.text(ReadingOverlayRequests.Kind.DOCUMENT, document)!!.contains("not on what I know"))
        assertTrue(ReadingOverlayRequests.text(ReadingOverlayRequests.Kind.FIRST_PASS, document)!!.contains("about ten minutes"))
        val question = ReadingOverlayRequests.text(ReadingOverlayRequests.Kind.QUESTION, document)!!
        assertTrue(question.contains("It is to answer this question: [write your question here]\n"))
        assertTrue(question.endsWith("with the answer, linking the overlay with its open_url.\n"))
    }

    @Test fun aDocumentWithoutNameOrIdStillNamesItsFile() {
        val bare = ReadingOverlayRequests.text(ReadingOverlayRequests.Kind.FIRST_PASS, ReadingOverlayRequestDocument("", "paper.pdf", ""))!!
        assertTrue(bare.startsWith("Make a reading overlay in Thoughts (add_reading_overlay) for \"paper.pdf\" (Library PDF paper.pdf).\n"))
        assertNull(ReadingOverlayRequests.text(ReadingOverlayRequests.Kind.FIRST_PASS, ReadingOverlayRequestDocument("Name", " ", "")))
    }
}
