// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.data.agentnotes

import com.google.gson.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentNoteListingTest {
    private fun note(id: String, sequence: Long, card: String? = "card-1", document: String? = "doc-1", replies: List<AgentNoteReply> = emptyList()) =
        AgentNote(noteId = id, sequence = sequence, createdAt = "2026-10-15T12:00:0${sequence}Z", title = id,
            reviewCardId = card, documentId = document, replies = replies)

    private fun local(id: String, noteId: String, sent: Boolean, rejected: Boolean = false) = LocalAgentNoteReply(
        replyId = id, noteId = noteId, createdAtMillis = 1, mediaType = "image/png", imageWidth = 1, imageHeight = 1,
        strokeCount = 1, message = null, sent = sent, rejected = rejected,
    )

    private fun from(conversation: String?, url: String? = null) = JsonObject().apply {
        conversation?.let { addProperty("conversation_id", it) }
        url?.let { addProperty("conversation_url", it) }
    }

    @Test fun theArrowsStepThroughEveryNoteInSendingOrder() {
        val study = from("conv-1")
        val notes = listOf(
            note("c", 4).copy(origin = study),
            note("other", 5).copy(origin = from("conv-2")),
            note("a", 2).copy(origin = study),
            note("gone", 3).copy(origin = study, deleted = true),
            note("b", 3).copy(origin = study),
            note("none", 6),
            note("none-earlier", 1),
        )
        // Whichever chat sent them, and from whichever note: one order, oldest first, deleted ones left out.
        val all = listOf("none-earlier", "a", "b", "c", "other", "none")
        assertEquals(all, arrowNotes(notes, notes.first { it.noteId == "b" }).map { it.noteId })
        assertEquals(all, arrowNotes(notes, notes.first { it.noteId == "none" }).map { it.noteId })
        // A note not stored yet still counts, in its place.
        assertEquals(all + "new", arrowNotes(notes, note("new", 9).copy(origin = study)).map { it.noteId })
    }

    @Test fun mergesServerAndCacheNewestFirst() {
        val cached = listOf(note("a", 1), note("b", 2))
        val server = listOf(note("b", 2, replies = listOf(AgentNoteReply("r-mac", "b"))), note("c", 3))
        val merged = mergeAgentNotes(cached, server, emptyMap(), AgentNoteFilter())
        assertEquals(listOf("c", "b", "a"), merged.map { it.note.noteId })
        assertTrue(merged.first { it.note.noteId == "c" }.serverOnly)
        assertFalse(merged.first { it.note.noteId == "a" }.serverOnly)
        // The server's record wins: b has its reply now.
        assertEquals(AgentNoteAnswerState.ANSWERED, merged.first { it.note.noteId == "b" }.state)
        assertEquals(AgentNoteAnswerState.NOT_ANSWERED, merged.first { it.note.noteId == "a" }.state)
    }

    @Test fun statesFollowTheOutbox() {
        val notes = listOf(note("a", 1), note("b", 2), note("c", 3))
        val replies = mapOf(
            "a" to listOf(local("r1", "a", sent = false)),
            "b" to listOf(local("r2", "b", sent = true), local("r3", "b", sent = false)),
            "c" to listOf(local("r4", "c", sent = false, rejected = true)),
        )
        val merged = mergeAgentNotes(notes, null, replies, AgentNoteFilter()).associateBy { it.note.noteId }
        assertEquals(AgentNoteAnswerState.NOT_SENT_YET, merged.getValue("a").state)
        assertEquals(AgentNoteAnswerState.ANSWERED, merged.getValue("b").state)
        assertEquals(AgentNoteAnswerState.NOT_ANSWERED, merged.getValue("c").state)
        // The phone's replies are listed once even when the server has them too.
        val withServer = mergeAgentNotes(listOf(note("b", 2, replies = listOf(AgentNoteReply("r2", "b")))), null, replies, AgentNoteFilter())
        assertEquals(listOf("r2", "r3"), withServer.single().replies.map { it.replyId })
    }

    @Test fun theListSaysWhatEachReplyLetTheAgentUse() {
        val replies = mapOf("a" to listOf(local("r1", "a", sent = false).copy(sources = "linked_pdf"), local("r2", "a", sent = true)))
        val fromServer = listOf(AgentNoteReply("r3", "a", sources = "none"), AgentNoteReply("r4", "a"))
        val entry = mergeAgentNotes(listOf(note("a", 1, replies = fromServer)), null, replies, AgentNoteFilter()).single()
        assertEquals(
            listOf("r1" to AgentNoteReplySources.LINKED_PDF, "r2" to null, "r3" to AgentNoteReplySources.NONE, "r4" to null),
            entry.replies.map { it.replyId to it.sources },
        )
    }

    @Test fun filtersByCardOrDocument() {
        val notes = listOf(note("a", 1, card = "card-1"), note("b", 2, card = "card-2"), note("c", 3, card = null, document = "doc-2"))
        assertEquals(listOf("a"), mergeAgentNotes(notes, null, emptyMap(), AgentNoteFilter(reviewCardId = "card-1")).map { it.note.noteId })
        assertEquals(listOf("b", "a"), mergeAgentNotes(notes, null, emptyMap(), AgentNoteFilter(documentId = "doc-1")).map { it.note.noteId })
        assertEquals(3, mergeAgentNotes(notes, null, emptyMap(), AgentNoteFilter()).size)
    }

    @Test fun notesDeletedElsewhereDisappearWhenTheServerListIsComplete() {
        val cached = listOf(note("a", 1), note("b", 2), note("c", 3))
        val replies = mapOf("c" to listOf(local("r", "c", sent = false)))
        val server = listOf(note("a", 1))
        // Newer than the newest listed note yet not listed: deleted, also when the list is not complete.
        assertEquals(listOf("c", "a"), mergeAgentNotes(cached, server, replies, AgentNoteFilter()).map { it.note.noteId })
        // c keeps its unsent reply.
        assertEquals(listOf("c", "a"), mergeAgentNotes(cached, server, replies, AgentNoteFilter(), serverComplete = true).map { it.note.noteId })
        assertEquals(emptyList<String>(),
            mergeAgentNotes(listOf(note("a", 1)), listOf(note("a", 1).copy(deleted = true)), emptyMap(), AgentNoteFilter()).map { it.note.noteId })
    }

    /** The server lists its newest notes only: a cached note within them that it does not list was deleted (4 Dec 2026). */
    @Test fun notesDeletedWithinTheListedNotesDisappearToo() {
        val cached = listOf(note("a", 1), note("b", 2), note("c", 3), note("d", 4), note("e", 5))
        val server = listOf(note("e", 5), note("d", 4), note("b", 2))   // a full page: older notes are not listed
        assertEquals(listOf("c"), agentNotesDeletedElsewhere(cached, server, emptyMap(), AgentNoteFilter(), serverComplete = false))
        assertEquals(listOf("e", "d", "b", "a"),
            mergeAgentNotes(cached, server, emptyMap(), AgentNoteFilter()).map { it.note.noteId })
        // A reply still to be sent keeps it; a page not yet on the server (sequence 0) stays.
        val replies = mapOf("c" to listOf(local("r", "c", sent = false)))
        assertEquals(emptyList<String>(), agentNotesDeletedElsewhere(cached, server, replies, AgentNoteFilter(), false))
        assertEquals(emptyList<String>(),
            agentNotesDeletedElsewhere(listOf(note("p", 0)), server, emptyMap(), AgentNoteFilter(), serverComplete = true))
        // Complete: every cached note it does not list.
        assertEquals(listOf("a", "c"), agentNotesDeletedElsewhere(cached, server, emptyMap(), AgentNoteFilter(), true))
        // An empty answer deletes nothing unless complete.
        assertEquals(emptyList<String>(), agentNotesDeletedElsewhere(cached, emptyList(), emptyMap(), AgentNoteFilter(), false))
    }

    /** What an agent's note answers (6 Dec 2026): the newest reply or page of the user's to its conversation before it. */
    @Test fun aNoteAnswersTheNewestReplyOrPageOfItsConversationBeforeIt() {
        fun agentNote(id: String, at: String, conversation: String?, replies: List<AgentNoteReply> = emptyList(), origin: JsonObject? = null) =
            AgentNote(noteId = id, sequence = 1, createdAt = at, title = id, replies = replies,
                origin = origin ?: JsonObject().apply { conversation?.let { addProperty("conversation_id", it) } })
        fun reply(id: String, noteId: String, at: String) = AgentNoteReply(replyId = id, noteId = noteId, createdAt = at)
        val first = agentNote("n1", "2026-12-06T14:00:00Z", "c1", listOf(reply("r1", "n1", "2026-12-06T14:02:00.5Z")))
        val answer = agentNote("n2", "2026-12-06T14:03:00Z", "c1")
        val later = agentNote("n3", "2026-12-06T14:10:00Z", "c1", listOf(reply("r9", "n3", "2026-12-06T14:20:00Z")))
        val other = agentNote("x1", "2026-12-06T14:01:00Z", "c2", listOf(reply("r2", "x1", "2026-12-06T14:02:30Z")))
        val notes = listOf(first, answer, later, other)
        assertEquals(AgentNoteAnswered.Reply("n1", "r1"), agentNoteAnswered(answer, notes, emptyMap()))
        // A reply sent after the note, or to another conversation, is not what it answers.
        assertEquals(null, agentNoteAnswered(first, notes, emptyMap()))
        assertEquals(null, agentNoteAnswered(agentNote("n0", "2026-12-06T14:03:00Z", null), notes, emptyMap()))
        // A reply only this phone knows of yet (sent, the server's record not listed back).
        val local = mapOf("n3" to listOf(local("r3", "n3", sent = true).copy(createdAtMillis = java.time.Instant.parse("2026-12-06T14:11:00Z").toEpochMilli())))
        val next = agentNote("n4", "2026-12-06T14:12:00Z", "c1")
        assertEquals(AgentNoteAnswered.Reply("n3", "r3"), agentNoteAnswered(next, notes + next, local))
        // A page sent to the session, and a picture that started one (the waker's note names it).
        val page = agentNote("p1", "2026-12-06T14:05:00Z", null, origin = JsonObject().apply {
            addProperty("kind", AgentNote.PHONE_PAGE); addProperty("conversation_id", "c1") })
        val afterPage = agentNote("n5", "2026-12-06T14:06:00Z", "c1")
        assertEquals(AgentNoteAnswered.Page("p1"), agentNoteAnswered(afterPage, notes + page + afterPage, emptyMap()))
        val picture = agentNote("p2", "2026-12-06T15:00:00Z", null, origin = JsonObject().apply {
            addProperty("kind", AgentNote.PHONE_PAGE); addProperty("start_session", true); addProperty("copy_for_agent", true)
            addProperty("session_picture", true) })
        val started = agentNote("s1", "2026-12-06T15:00:05Z", "c9", origin = JsonObject().apply {
            addProperty("kind", "session_started"); addProperty("item_id", "p2"); addProperty("conversation_id", "c9") })
        val firstAnswer = agentNote("n6", "2026-12-06T15:01:00Z", "c9")
        assertEquals(AgentNoteAnswered.Page("p2"), agentNoteAnswered(firstAnswer, listOf(picture, started, firstAnswer), emptyMap()))
        // The user's own page answers nothing.
        assertEquals(null, agentNoteAnswered(page, notes + page, emptyMap()))
    }

    /** Pages of Copy for agent's text (the Mac's Send to Agent, Ask Agent) are for the agent: never listed or stepped onto. */
    @Test fun copyForAgentPagesAreNeitherListedNorSteppedOnto() {
        val copy = JsonObject().apply { addProperty("kind", AgentNote.PHONE_PAGE); addProperty("copy_for_agent", true); addProperty("device", "mac") }
        val studyPage = JsonObject().apply { addProperty("kind", AgentNote.PHONE_PAGE) }
        val cached = listOf(note("a", 1), note("copy", 2).copy(origin = copy), note("page", 3).copy(origin = studyPage), note("b", 4))
        assertTrue(cached[1].isCopyForAgentPage)
        assertFalse(cached[2].isCopyForAgentPage)
        assertFalse(cached[0].isCopyForAgentPage)
        assertEquals(listOf("b", "page", "a"), mergeAgentNotes(cached, null, emptyMap(), AgentNoteFilter()).map { it.note.noteId })
        assertEquals(listOf("b", "page", "a"), mergeAgentNotes(emptyList(), cached, emptyMap(), AgentNoteFilter(), serverComplete = true).map { it.note.noteId })
        assertEquals(listOf("a", "page", "b"), arrowNotes(cached, cached[0]).map { it.noteId })
        // Opened on purpose (a link), it is shown in its place.
        assertEquals(listOf("a", "copy", "page", "b"), arrowNotes(cached, cached[1]).map { it.noteId })
    }

    /** agent-notes.md "Mark notes": a reading overlay mark's note is opened from its mark, never listed. */
    @Test fun markNotesAreNeitherListedNorSteppedOnto() {
        val mark = JsonObject().apply { addProperty("kind", AgentNote.OVERLAY_MARK); addProperty("conversation_id", "conv-1") }
        val cached = listOf(note("a", 1), note("m", 2).copy(origin = mark), note("b", 3))
        assertTrue(cached[1].isOverlayMark)
        assertFalse(cached[0].isOverlayMark)
        assertEquals(listOf("b", "a"), mergeAgentNotes(cached, null, emptyMap(), AgentNoteFilter()).map { it.note.noteId })
        assertEquals(listOf("b", "a"), mergeAgentNotes(cached, null, emptyMap(), AgentNoteFilter(documentId = "doc-1")).map { it.note.noteId })
        // Not from a server that lists one either, even with a reply waiting.
        val replies = mapOf("m" to listOf(local("r", "m", sent = false)))
        assertEquals(listOf("b", "a"), mergeAgentNotes(cached, listOf(note("a", 1), note("m", 2).copy(origin = mark), note("b", 3)), replies,
            AgentNoteFilter(), serverComplete = true).map { it.note.noteId })
        // The arrows skip it, unless it is the note on screen.
        assertEquals(listOf("a", "b"), arrowNotes(cached, cached[0]).map { it.noteId })
        assertEquals(listOf("a", "m", "b"), arrowNotes(cached, cached[1]).map { it.noteId })
    }

    @Test fun sampleSizeKeepsDecodedImagesUnderTheLimit() {
        assertEquals(1, agentNoteSampleSize(1200, 8192, 12_000_000))
        assertEquals(2, agentNoteSampleSize(8192, 4883, 12_000_000))
        assertEquals(2, agentNoteSampleSize(6000, 6000, 12_000_000))
        assertEquals(4, agentNoteSampleSize(8192, 8192, 4_200_000))
        assertEquals(8, agentNoteSampleSize(8192, 8192, 4_000_000))
        assertEquals(1, agentNoteSampleSize(1, 1, 1))
    }

    @Test
    fun anOpenListLoadsAgainOnlyForANoteThatArrivedAndIsNotListed() {
        val listed = setOf("note-a", "note-b")
        // The started-session note arrives while the list is open: load again.
        assertTrue(agentNoteListMissesArrival(setOf("note-a"), setOf("note-a", "note-new"), listed))
        // A dot on a note the list already shows (or a dot that went): nothing to load.
        assertFalse(agentNoteListMissesArrival(setOf("note-a"), setOf("note-a", "note-b"), listed))
        assertFalse(agentNoteListMissesArrival(setOf("note-a", "note-b"), setOf("note-b"), listed))
        assertFalse(agentNoteListMissesArrival(setOf("note-a"), setOf("note-a"), listed))
    }
}
