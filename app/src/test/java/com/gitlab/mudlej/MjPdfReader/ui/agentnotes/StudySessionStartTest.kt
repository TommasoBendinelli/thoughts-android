// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.agentnotes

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
}
