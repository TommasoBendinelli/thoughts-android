// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.data.agentnotes

import com.google.gson.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentNoteSelectionTest {
    private fun note(id: String, sequence: Long, document: String = "doc-1", origin: JsonObject? = null) =
        AgentNote(noteId = id, sequence = sequence, createdAt = "2026-10-15T12:00:0${sequence}Z", title = id,
            documentId = document, origin = origin)

    private fun listed(notes: List<AgentNote>, filter: AgentNoteFilter = AgentNoteFilter()) =
        mergeAgentNotes(notes, null, emptyMap(), filter)

    @Test fun markAllClearsOnlyTheListedNotesWithADot() {
        val notes = listOf(note("a", 1), note("b", 2), note("c", 3), note("elsewhere", 4, document = "doc-2"))
        val unseen = setOf("a", "c", "elsewhere", "not-stored")
        // The whole list: every listed note with a dot, not the IDs no note has.
        assertEquals(setOf("a", "c", "elsewhere"), unseenListedNotes(listed(notes), unseen))
        // A list opened for one document: the other document's note keeps its dot.
        assertEquals(setOf("a", "c"), unseenListedNotes(listed(notes, AgentNoteFilter(documentId = "doc-1")), unseen))
        // Nothing listed has a dot: Mark All as Read is not offered.
        assertTrue(unseenListedNotes(listed(notes, AgentNoteFilter(documentId = "doc-1")), setOf("elsewhere")).isEmpty())
    }

    @Test fun tapsPickAndUnpickAndSelectAllTakesTheListedNotes() {
        val entries = listed(listOf(note("a", 1), note("b", 2), note("c", 3)))
        val selection = AgentNoteSelection()
        assertTrue(selection.toggle("b"))
        assertTrue(selection.toggle("a"))
        assertEquals(listOf("b", "a"), selection.ids)
        // In list order (newest first).
        assertEquals(listOf("b", "a"), selection.of(entries).map { it.note.noteId })
        assertFalse(selection.toggle("b"))
        assertEquals(listOf("a"), selection.ids)
        assertFalse(selection.toggle("a"))
        assertTrue(selection.isEmpty())

        selection.toggle("b")
        selection.selectAll(entries)
        assertEquals(3, selection.size)
        assertEquals(listOf("c", "b", "a"), selection.of(entries).map { it.note.noteId })
    }

    @Test fun aRefreshDropsPickedNotesNoLongerListed() {
        val selection = AgentNoteSelection(listOf("a", "b", "c"))
        // b was deleted elsewhere.
        assertTrue(selection.keepListed(listed(listOf(note("a", 1), note("c", 3), note("d", 4)))))
        assertEquals(listOf("a", "c"), selection.ids)
        // Nothing changed: nothing to redraw.
        assertFalse(selection.keepListed(listed(listOf(note("a", 1), note("c", 3)))))
        // All gone: the selection is empty (selection mode ends).
        assertTrue(selection.keepListed(emptyList()))
        assertTrue(selection.isEmpty())
    }

    @Test fun theConversationIsOfferedForOnePickedNoteThatNamesIt() {
        val linked = JsonObject().apply {
            addProperty("conversation_id", "conv-1")
        }
        val entries = listed(listOf(note("a", 1, origin = linked), note("b", 2, origin = linked), note("plain", 3)))
        assertEquals("a", AgentNoteSelection(listOf("a")).conversationNote(entries)?.noteId)
        // Several picked, or one that names no conversation: not offered.
        assertNull(AgentNoteSelection(listOf("a", "b")).conversationNote(entries))
        assertNull(AgentNoteSelection(listOf("plain")).conversationNote(entries))
        assertNull(AgentNoteSelection().conversationNote(entries))
        // A picked note no longer listed: not offered either.
        assertNull(AgentNoteSelection(listOf("gone")).conversationNote(entries))
    }
}
