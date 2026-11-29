// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.reader

import com.gitlab.mudlej.MjPdfReader.data.review.ReadingOverlays
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * Ask About This (reading-overlays.md §4, "Asking about a mark"): the page note's title, message and
 * origin, word for word as the spec has them, for the session that made the overlay
 * (agent-notes.md, "Pages sent to one session").
 */
class ReadingOverlayQuestionsTest {
    private val overlayId = "5b0c1f6e-2a47-4d1e-9c3b-7e8f2a6d4c10"
    private val documentId = "c1e62ecc-2dfb-4259-97cc-e319b1186848"
    private val sha = "b".repeat(64)

    private fun overlay(kind: String, exact: String, comment: String, conversationId: String? = "conv-1234"): ReadingOverlays.Overlay =
        ReadingOverlays.parse(JsonObject().apply {
            addProperty("schema_version", 1)
            addProperty("overlay_id", overlayId)
            addProperty("title", " What to read ")
            add("document", JsonObject().apply {
                addProperty("document_id", documentId); addProperty("pdf_sha256", sha); addProperty("filename", "paper.pdf")
            })
            add("author", JsonObject().apply {
                addProperty("agent", "claude")
                addProperty("label", "Agent Study")
                conversationId?.let { addProperty("conversation_id", it) }
            })
            add("marks", JsonArray().apply {
                add(JsonObject().apply {
                    addProperty("mark_id", "m3")
                    addProperty("kind", kind)
                    addProperty("comment", comment)
                    add("anchor", JsonObject().apply {
                        addProperty("version", 1)
                        add("quote", JsonObject().apply { addProperty("exact", exact); addProperty("prefix", ""); addProperty("suffix", "") })
                        add("pdf", JsonObject().apply {
                            addProperty("document_id", documentId)
                            addProperty("pdf_sha256", sha)
                            add("regions", JsonArray().apply {
                                add(JsonObject().apply {
                                    addProperty("page", 4)
                                    add("rect", JsonArray().apply { listOf(0.1, 0.2, 0.6, 0.25).forEach(::add) })
                                })
                            })
                        })
                    })
                })
            })
            addProperty("revision", 1)
            addProperty("created_at", "2026-11-19T17:30:00.000Z")
            addProperty("updated_at", "2026-11-19T17:30:00.000Z")
            addProperty("origin_id", "server-connector")
            addProperty("deleted", false)
        })!!

    private fun ask(overlay: ReadingOverlays.Overlay, question: String?) =
        ReadingOverlayQuestions.compose(overlay, overlay.marks.single(), 4, 12, "Course notes", question)

    @Test fun theNoteSaysWhichMarkAndAsksTheQuestion() {
        val overlay = overlay("skip", "The KL term keeps\nthe policy close.", " You know this from 6 cards. ")
        val asked = ask(overlay, "  Why is the KL term needed here?  ")
        assertEquals("About “The KL term keeps the policy close.” (p. 4)", asked.title)
        assertEquals(
            "Question about a mark of your reading overlay \"What to read\" on \"Course notes\", page 4.\n" +
                "Mark (skip): \"The KL term keeps the policy close.\"\n" +
                "Your comment: You know this from 6 cards.\n" +
                "My question: Why is the KL term needed here?\n" +
                "Answer with a note (send_note) attached to this document.",
            asked.message,
        )
        assertEquals(
            JsonParser.parseString(
                """{"kind":"phone_page","page":4,"pages":12,"document_name":"Course notes","conversation_id":"conv-1234",
                   "reading_overlay":{"overlay_id":"$overlayId","mark_id":"m3","kind":"skip"}}""",
            ),
            asked.origin,
        )
    }

    @Test fun withoutAQuestionOrCommentTheDefaultsAreSent() {
        listOf(null, "", "   \n ").forEach { question ->
            val asked = ask(overlay("read", "Short.", "  "), question)
            assertEquals(
                "Question about a mark of your reading overlay \"What to read\" on \"Course notes\", page 4.\n" +
                    "Mark (read): \"Short.\"\n" +
                    "Your comment: (none)\n" +
                    "My question: Tell me more about this passage.\n" +
                    "Answer with a note (send_note) attached to this document.",
                asked.message,
            )
        }
    }

    @Test fun theTitleCutsTheQuoteAtSixtyCharactersWithAnEllipsis() {
        val sixty = "a".repeat(60)
        assertEquals("About “$sixty” (p. 4)", ask(overlay("skim", sixty, ""), null).title)
        val longer = "b".repeat(59) + "cd and more"
        assertEquals("About “${"b".repeat(59)}c…” (p. 4)", ask(overlay("skim", longer, ""), null).title)
        // Code points, not UTF-16 units: an emoji counts once and is never split.
        val wide = "😀".repeat(61)
        assertEquals("About “${"😀".repeat(60)}…” (p. 4)", ask(overlay("skim", wide, ""), null).title)
    }

    @Test fun theMessageHasAtMostThreeHundredCharactersOfTheQuote() {
        val exact = "x".repeat(300) + "y".repeat(50)
        val asked = ask(overlay("note", exact, "Defines the term."), null)
        val line = asked.message.lines()[1]
        assertEquals("Mark (note): \"${"x".repeat(300)}\"", line)
        assertEquals("x".repeat(300), ReadingOverlayQuestions.messageQuote(exact))
        assertEquals("x".repeat(300), ReadingOverlayQuestions.messageQuote("x".repeat(300)))
    }

    @Test fun anOverlayWithoutConversationLeavesItOut() {
        val asked = ask(overlay("read", "Short.", "", conversationId = null), null)
        assertFalse(asked.origin.has("conversation_id"))
        assertEquals("read", asked.origin.getAsJsonObject("reading_overlay").get("kind").asString)
        val blank = ask(overlay("read", "Short.", "", conversationId = "  "), null)
        assertFalse(blank.origin.has("conversation_id"))
    }

    @Test fun aKindThisPhoneDoesNotKnowIsAskedAboutAsANote() {
        val asked = ask(overlay("highlight", "Short.", ""), null)
        assertEquals("Mark (note): \"Short.\"", asked.message.lines()[1])
        assertEquals("note", asked.origin.getAsJsonObject("reading_overlay").get("kind").asString)
    }

    /** The question is the comment typed in the reader's agent bar, as Send would send it. */
    @Test fun theQuestionIsTheAgentBarsComment() {
        assertEquals("Why the reverse KL?", ReadingOverlayQuestions.question("  Why the reverse KL?\n"))
        assertEquals("Line one\nline two", ReadingOverlayQuestions.question("Line one\nline two"))
        // An empty field, or no field to see (the bar folded or hidden): the default question.
        assertEquals(ReadingOverlayQuestions.DEFAULT_QUESTION, ReadingOverlayQuestions.question(""))
        assertEquals(ReadingOverlayQuestions.DEFAULT_QUESTION, ReadingOverlayQuestions.question(" \n\t "))
        assertEquals(ReadingOverlayQuestions.DEFAULT_QUESTION, ReadingOverlayQuestions.question(null))
        assertEquals("Tell me more about this passage.", ReadingOverlayQuestions.DEFAULT_QUESTION)
        // It reaches the message's question line as it is.
        val overlay = overlay("read", "Short.", "")
        assertEquals("My question: Why the reverse KL?",
            ask(overlay, ReadingOverlayQuestions.question(" Why the reverse KL? ")).message.lines()[3])
        assertEquals("My question: Tell me more about this passage.",
            ask(overlay, ReadingOverlayQuestions.question(null)).message.lines()[3])
    }
}
