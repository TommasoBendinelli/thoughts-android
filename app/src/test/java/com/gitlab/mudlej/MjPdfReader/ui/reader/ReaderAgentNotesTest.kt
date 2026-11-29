// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.reader

import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNote
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNoteLink
import com.google.gson.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The reader's Agent notes sheet: which of the phone's notes are about the open PDF (attached to it,
 * or linking to its pages or to one of its reading overlays), those linking to the page on screen
 * first, each group newest first, and the line under each title.
 */
class ReaderAgentNotesTest {
    private val documentId = "c1e62ecc-2dfb-4259-97cc-e319b1186848"
    private val otherDocument = "5b0c1f6e-2a47-4d1e-9c3b-7e8f2a6d4c10"
    private val overlayId = "0d9f3c2a-6b1e-4f7a-9c8d-2e5b7a1c3f40"
    private val document = ReaderAgentNotesDocument(documentId, "paper.pdf")

    private fun note(
        id: String,
        createdAt: String,
        documentId: String? = null,
        hrefs: List<String> = emptyList(),
        origin: JsonObject? = null,
        deleted: Boolean = false,
        sequence: Long = 0,
    ) = AgentNote(
        noteId = id, sequence = sequence, createdAt = createdAt, title = "Note $id", documentId = documentId, origin = origin, deleted = deleted,
        links = hrefs.map { AgentNoteLink(0.1f, 0.1f, 0.2f, 0.05f, it) },
    )

    private fun page(index: Int, filename: String = "paper.pdf") = "thoughts-pdf-link:$filename?page=$index"

    private fun ids(rows: List<ReaderAgentNote>) = rows.map { it.note.noteId }

    @Test fun attachedOrLinkedNotesBelongAndOthersDoNot() {
        val notes = listOf(
            note("attached", "2026-11-20T08:00:00Z", documentId = documentId.uppercase()),
            note("page link", "2026-11-20T07:00:00Z", hrefs = listOf(page(9, "Paper.pdf"))),
            note("overlay link", "2026-11-20T06:00:00Z",
                hrefs = listOf("thoughts://open/document?document_id=$documentId&overlay=$overlayId")),
            note("other document", "2026-11-20T09:00:00Z", documentId = otherDocument, hrefs = listOf(page(1, "other.pdf"),
                "thoughts://open/document?document_id=$otherDocument&overlay=$overlayId", "https://example.com/paper.pdf")),
            note("deleted", "2026-11-20T10:00:00Z", documentId = documentId, deleted = true),
            note("phone page", "2026-11-20T11:00:00Z", documentId = documentId,
                origin = JsonObject().apply { addProperty("kind", AgentNote.PHONE_PAGE); addProperty("page", 3) }),
            // A reading overlay mark's note: opened from its mark only.
            note("mark note", "2026-11-20T12:00:00Z", documentId = documentId, hrefs = listOf(page(0)),
                origin = JsonObject().apply { addProperty("kind", AgentNote.OVERLAY_MARK) }),
        )
        val selected = ReaderAgentNoteSelection.select(notes, document, currentPage = 0)
        assertEquals(emptyList<String>(), ids(selected.thisPage))
        assertEquals(listOf("attached", "page link", "overlay link"), ids(selected.thisDocument))
        // The Library file name may carry its folder; the document id alone or the file name alone is enough.
        assertEquals(listOf("page link"), ids(ReaderAgentNoteSelection.select(notes,
            ReaderAgentNotesDocument("", "docs-papers/paper.pdf"), null).thisDocument))
        assertEquals(listOf("attached", "overlay link"), ids(ReaderAgentNoteSelection.select(notes,
            ReaderAgentNotesDocument(documentId, " "), null).thisDocument))
        assertTrue(ReaderAgentNoteSelection.select(notes, ReaderAgentNotesDocument("", ""), 0).isEmpty)
    }

    @Test fun notesLinkingToThePageOnScreenComeFirstEachGroupNewestFirst() {
        val notes = listOf(
            note("old on page", "2026-11-18T09:00:00Z", hrefs = listOf(page(4))),
            note("new on page", "2026-11-20T09:00:00.250Z", documentId = documentId, hrefs = listOf(page(12), page(4))),
            note("same time, later sequence", "2026-11-19T09:00:00Z", documentId = documentId, sequence = 8),
            note("same time", "2026-11-19T11:00:00+02:00", documentId = documentId, sequence = 7),
            note("elsewhere", "2026-11-20T10:00:00Z", hrefs = listOf(page(5))),
        )
        val selected = ReaderAgentNoteSelection.select(notes, document, currentPage = 4)
        assertEquals(listOf("new on page", "old on page"), ids(selected.thisPage))
        assertEquals(listOf("elsewhere", "same time, later sequence", "same time"), ids(selected.thisDocument))
        // Page numbers count from 1, once each, in order.
        assertEquals(listOf(5, 13), selected.thisPage.first().pages)
        // Pages do not count (a Project read as one PDF): one group.
        val unpaged = ReaderAgentNoteSelection.select(notes, document, currentPage = null)
        assertEquals(emptyList<String>(), ids(unpaged.thisPage))
        assertEquals(5, unpaged.thisDocument.size)
    }

    @Test fun pagesAreNamedUpToFourThenAnEllipsis() {
        assertNull(ReaderAgentNoteSelection.pagesLabel(emptyList()))
        assertEquals("p. 3", ReaderAgentNoteSelection.pagesLabel(listOf(3)))
        assertEquals("p. 1, 2, 7, 40", ReaderAgentNoteSelection.pagesLabel(listOf(1, 2, 7, 40)))
        assertEquals("p. 1, 2, 7, 40, …", ReaderAgentNoteSelection.pagesLabel(listOf(1, 2, 7, 40, 41)))
        val linked = ReaderAgentNoteSelection.select(listOf(note("many", "2026-11-20T09:00:00Z",
            hrefs = listOf(page(9), page(0), page(9), page(2), page(30), page(4), page(1, "other.pdf")))), document, null).thisDocument.single()
        assertEquals(listOf(1, 3, 5, 10, 31), linked.pages)
        assertEquals("p. 1, 3, 5, 10, …", ReaderAgentNoteSelection.pagesLabel(linked.pages))
    }

    @Test fun theLineUnderTheTitleHasTheTimeTheAgentAndThePages() {
        val origin = JsonObject().apply { addProperty("agent", "claude"); addProperty("conversation_title", " Study GRPO ") }
        val row = ReaderAgentNote(note("n", "2026-11-20T09:00:00Z", origin = origin), listOf(2, 6))
        assertEquals("2 hours ago · Study GRPO · p. 2, 6", ReaderAgentNoteSelection.detail(row, "2 hours ago"))
        val plain = ReaderAgentNote(note("n", "2026-11-20T09:00:00Z", origin = JsonObject().apply { addProperty("agent", "connector") }), emptyList())
        assertNull(ReaderAgentNoteSelection.agentLabel(plain.note))
        assertEquals("2 hours ago", ReaderAgentNoteSelection.detail(plain, "2 hours ago"))
        assertEquals("p. 2, 6", ReaderAgentNoteSelection.detail(row.copy(note = plain.note), ""))
    }

    /** A tapped link of a note shown in the sheet: this PDF stays in the reader, the rest opens as from the note screen. */
    @Test fun linksOfANoteInTheSheetAreRouted() {
        val here = page(4, "Paper.pdf") + "&x=72&y=400&rect=70,380,300,410"
        val thisPdf = ReaderAgentNoteLinks.route(" $here ", document, placesOnScreen = true)
        assertTrue(thisPdf is ReaderAgentNoteLinkRoute.ThisPdf)
        thisPdf as ReaderAgentNoteLinkRoute.ThisPdf
        assertEquals(4, thisPdf.link.pageIndex)
        assertEquals(72f, thisPdf.link.x)
        assertTrue(thisPdf.link.rect != null)
        // The Library file name may carry its folder.
        assertTrue(ReaderAgentNoteLinks.route(here, ReaderAgentNotesDocument(documentId, "docs-papers/paper.pdf"), true)
            is ReaderAgentNoteLinkRoute.ThisPdf)
        // A Project read as one PDF numbers its pages across documents: the page opens as another PDF's.
        assertEquals(ReaderAgentNoteLinkRoute.OtherPdf(here, thisPdf.link), ReaderAgentNoteLinks.route(here, document, placesOnScreen = false))
        val other = page(2, "other.pdf")
        val otherPdf = ReaderAgentNoteLinks.route(other, document, true)
        assertEquals(ReaderAgentNoteLinkRoute.OtherPdf(other, (otherPdf as ReaderAgentNoteLinkRoute.OtherPdf).link), otherPdf)
        assertEquals("other.pdf", otherPdf.link.filename)
        assertTrue(ReaderAgentNoteLinks.route(here, null, true) is ReaderAgentNoteLinkRoute.OtherPdf)

        val overlayHere = "thoughts://open/document?document_id=${documentId.uppercase()}&overlay=$overlayId"
        assertEquals(ReaderAgentNoteLinkRoute.ThisDocumentOverlay(overlayId), ReaderAgentNoteLinks.route(overlayHere, document, false))
        val overlayThere = ReaderAgentNoteLinks.route("thoughts://open/document?document_id=$otherDocument&overlay=$overlayId", document, true)
        assertTrue(overlayThere is ReaderAgentNoteLinkRoute.OtherDocumentOverlay)
        assertEquals(otherDocument, (overlayThere as ReaderAgentNoteLinkRoute.OtherDocumentOverlay).link.documentId)

        assertEquals(ReaderAgentNoteLinkRoute.Web("https://arxiv.org/abs/2401.1"), ReaderAgentNoteLinks.route("https://arxiv.org/abs/2401.1", document, true))
        assertEquals(ReaderAgentNoteLinkRoute.Web("HTTP://example.com"), ReaderAgentNoteLinks.route("HTTP://example.com", document, true))
        assertEquals(ReaderAgentNoteLinkRoute.None, ReaderAgentNoteLinks.route("mailto:a@b.c", document, true))
        assertEquals(ReaderAgentNoteLinkRoute.None, ReaderAgentNoteLinks.route("thoughts-pdf-link:paper.pdf", document, true))
    }
}
