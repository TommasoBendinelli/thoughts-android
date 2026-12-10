// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.agentnotes

import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNote
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNoteFilter
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.mergeAgentNotes
import com.gitlab.mudlej.MjPdfReader.data.serveragent.ServerAgent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StudySessionStartTest {
    @Test fun thePageAsksForANewSessionAndMayHoldALongPrompt() {
        val origin = StudySessionStart.origin()
        assertEquals("phone_page", origin["kind"].asString)
        assertTrue(origin["start_session"].asBoolean)
        // The server keeps 60000 characters for such a page instead of 4000.
        assertTrue(origin["copy_for_agent"].asBoolean)
        // No conversation: the waker that starts sessions takes it, not an existing session.
        assertTrue(!origin.has("conversation_id"))
        // Claude Code on a computer unless Codex is chosen; anything else is Claude.
        assertEquals("claude", origin["agent"].asString)
        assertEquals("computer", origin["where"].asString)
        assertEquals("codex", StudySessionStart.origin(StudySessionStart.CODEX)["agent"].asString)
        assertEquals("claude", StudySessionStart.origin("gpt")["agent"].asString)
    }

    @Test fun aSessionOnTheServerSaysWhereAndNamesNoAgent() {
        val origin = StudySessionStart.origin(StudySessionStart.CODEX, ServerAgent.WHERE_SERVER)
        assertEquals("phone_page", origin["kind"].asString)
        assertTrue(origin["start_session"].asBoolean)
        assertTrue(origin["copy_for_agent"].asBoolean)
        assertEquals("server", origin["where"].asString)
        // The server runs Claude itself: the computer's agent choice does not go with it.
        assertFalse(origin.has("agent"))
        assertFalse(origin.has("conversation_id"))
        // Anything but "server" stays on a computer.
        assertEquals("computer", StudySessionStart.origin(StudySessionStart.CLAUDE, "cloud")["where"].asString)
    }

    /** Start from a glasses picture (6 Dec 2026): the picture is the session's first note, listed and drawn on. */
    @Test fun aSessionPictureCanStartAnotherSessionAndKeepsTheRest() {
        val codex = StudySessionStart.pictureOrigin(StudySessionStart.CODEX).apply {
            addProperty("card", true)
            addProperty("comment", "what is it")
        }
        assertEquals(StudySessionStart.Start(StudySessionStart.CODEX, ServerAgent.WHERE_COMPUTER), StudySessionStart.startOf(codex))

        val claude = StudySessionStart.withStart(codex, StudySessionStart.Start(StudySessionStart.CLAUDE, ServerAgent.WHERE_COMPUTER))
        assertEquals("claude", claude.get("agent").asString)
        assertEquals(ServerAgent.WHERE_COMPUTER, claude.get("where").asString)
        assertTrue(claude.get("session_picture").asBoolean)
        assertTrue(claude.get("start_session").asBoolean)
        assertTrue(claude.get("card").asBoolean)
        assertEquals("what is it", claude.get("comment").asString)
        // The picture's own origin is not changed.
        assertEquals("codex", codex.get("agent").asString)

        val server = StudySessionStart.withStart(codex, StudySessionStart.Start(StudySessionStart.CLAUDE, ServerAgent.WHERE_SERVER))
        assertEquals(ServerAgent.WHERE_SERVER, server.get("where").asString)
        assertFalse(server.has("agent"))
        assertTrue(StudySessionStart.startOf(server).onServer)
        assertEquals(StudySessionStart.Start(StudySessionStart.CLAUDE, ServerAgent.WHERE_COMPUTER), StudySessionStart.startOf(null))
    }

    @Test fun aGlassesPictureStartsTheSessionAndShowsTheUsersComment() {
        val origin = StudySessionStart.pictureOrigin(StudySessionStart.CODEX)
        assertTrue(origin["start_session"].asBoolean)
        assertTrue(origin["copy_for_agent"].asBoolean)
        assertTrue(origin["session_picture"].asBoolean)
        assertEquals("codex", origin["agent"].asString)
        val message = StudySessionStart.pictureMessage("Watch my captures.\n", "n-1", "  why is this wrong?  ")
        assertEquals(
            "Watch my captures.\n- This session starts from my glasses picture: page n-1, with what I drew on it. " +
                "Call get_note(note_id=\"n-1\") to see it, and answer it first with a note on that picture.\n" +
                "- My comment on the picture: why is this wrong?\n",
            message,
        )
        assertFalse(StudySessionStart.pictureMessage("P", "n-1", " ").contains("My comment"))
        // Start without a picture: a blank page of the user's, written or drawn on (6 Dec 2026).
        assertEquals(
            "P\n- This session starts from my page n-2, with what I wrote or drew on it. " +
                "Call get_note(note_id=\"n-2\") to see it, and answer it first with a note.\n",
            StudySessionStart.pictureMessage("P", "n-2", null, card = true),
        )
        val card = AgentNote(noteId = "n-2", title = "New agent note session",
            origin = StudySessionStart.pictureOrigin().apply { addProperty("card", true) })
        assertTrue(card.isSessionCard)
        assertTrue(card.isUnsentPhonePage)
        // Sent: listed (unlike other start pages), and shown with the comment, not the prompt.
        val sent = AgentNote(noteId = "n-1", sequence = 5, title = "Glasses picture · 13:39", message = message,
            origin = origin.deepCopy().apply { addProperty("comment", "why is this wrong?") })
        assertTrue(sent.isSessionPicture)
        assertFalse(sent.isSessionCard)
        assertFalse(sent.isCopyForAgentPage)
        assertEquals("why is this wrong?", sent.shownMessage)
        val start = AgentNote(noteId = "s-1", sequence = 6, title = "Start", message = "P", origin = StudySessionStart.origin())
        assertTrue(start.isCopyForAgentPage)
        assertEquals("P", start.shownMessage)
        assertEquals(listOf("n-1"), mergeAgentNotes(listOf(sent, start), null, emptyMap(), AgentNoteFilter()).map { it.note.noteId })
    }
}
