// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.agentnotes

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SendToAgentTest {
    private val wakers = JsonParser.parseString("""
        {"wakers": [
          {"machine": "laptop", "live": false, "sessions": [
            {"session_id": "0190a000-0000-7000-8000-00000000000a", "title": "Old work", "state": "idle", "kind": "codex", "last_active_at": "2026-12-03T10:00:00Z"}]},
          {"machine": "server", "live": true, "sessions": [
            {"session_id": "0190a000-0000-7000-8000-00000000000b", "title": "Study  session", "state": "closed", "kind": "terminal", "last_active_at": "2026-12-04T09:00:00Z"},
            {"session_id": "0190a000-0000-7000-8000-00000000000c", "title": "", "state": "busy", "kind": "antigravity", "last_active_at": "2026-12-04T08:00:00Z"},
            {"session_id": "0190a000-0000-7000-8000-00000000000d", "title": "Agent Study", "state": "idle", "kind": "remote_control", "last_active_at": "2026-12-04T07:00:00Z"},
            {"session_id": "0190a000-0000-7000-8000-00000000000e", "title": "Not wakeable", "state": "idle", "wakeable": false},
            {"session_id": "0190a000-0000-7000-8000-00000000000a", "title": "Old work", "state": "idle", "kind": "codex"}]}
        ]}
    """.trimIndent()).asJsonObject

    @Test
    fun liveWakersFirstThenOpenThenRecentOneRowEach() {
        val sessions = SendToAgent.recipients(wakers)
        assertEquals(
            listOf(
                // The agent, not the computer (6 Dec 2026).
                "Session 0190a000 · Antigravity · busy",
                "Agent Study · Claude",
                "Old work · Codex",
                "Study session · Claude · closed",
            ),
            sessions.map { it.choiceText },
        )
        assertTrue(sessions.none { it.title == "Not wakeable" })
    }

    @Test
    fun theSessionSentToLastComesFirst() {
        val sessions = SendToAgent.recipients(wakers, last = "0190a000-0000-7000-8000-00000000000b")
        assertEquals("0190a000-0000-7000-8000-00000000000b", sessions.first().sessionId)
        assertEquals(4, sessions.size)
    }

    @Test
    fun theOriginNamesTheSessionAndHoldsCopyForAgentText() {
        val origin = SendToAgent.origin(3, 12, "Example Paper", "0190a000-0000-7000-8000-00000000000d")
        assertEquals("phone_page", origin.get("kind").asString)
        assertEquals(true, origin.get("copy_for_agent").asBoolean)
        assertEquals("0190a000-0000-7000-8000-00000000000d", origin.get("conversation_id").asString)
        assertEquals(3, origin.get("page").asInt)
        assertEquals("Copy for agent: Example Paper · page 3", SendToAgent.title("Example Paper", 3))
    }
}
