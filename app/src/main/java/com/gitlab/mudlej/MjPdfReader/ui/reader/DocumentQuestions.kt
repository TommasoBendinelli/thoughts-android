// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.reader

import com.gitlab.mudlej.MjPdfReader.ui.agentnotes.StudyPages
import com.google.gson.JsonObject

/**
 * A question asked on a passage of a PDF (Question…) goes to the agent too: a page note as Send Page sends it, with
 * the passage marked on the page and the
 * question's pictures under it, which the agent answers with a note. Its title and message are English, for
 * the agent; the question stays saved on the passage as well (document_feedback).
 */
internal object DocumentQuestions {
    /** Characters of the quote in the title; a longer quote is cut and ends in "…". */
    const val TITLE_QUOTE_LENGTH = 60
    /** Characters of the quote in the message, at most. */
    const val MESSAGE_QUOTE_LENGTH = 300
    /** A page note's message holds at most this many characters (agent-notes.md); the question is cut to fit. */
    const val MAX_MESSAGE_LENGTH = 4000

    data class Composed(val title: String, val message: String, val origin: JsonObject)

    /**
     * The note for [question] on the passage [quote] of 1-based [page] of [pages] of the document the reader
     * calls [documentName]; [pictures] is how many pictures are drawn under the page. Its origin is Send Page's.
     */
    fun compose(quote: String, question: String, page: Int, pages: Int, documentName: String, pictures: Int): Composed {
        val folded = quote.replace(Regex("\\s+"), " ").trim()
        val titleQuote = cut(folded, TITLE_QUOTE_LENGTH).let { if (it.length < folded.length) "$it…" else it }
        val title = "Question: “$titleQuote” (p. $page)"
        val head = listOf(
            "My question on \"${documentName.trim()}\", page $page; the passage is marked in blue on the page.",
            "Passage: \"${cut(folded, MESSAGE_QUOTE_LENGTH)}\"",
        )
        val tail = listOfNotNull(
            when {
                pictures == 1 -> "Under the page: the picture I added to the question."
                pictures > 1 -> "Under the page: the $pictures pictures I added to the question."
                else -> null
            },
            "Answer with a note (send_note) attached to this document.",
        )
        val prefix = "My question: "
        val room = MAX_MESSAGE_LENGTH - (head + tail).sumOf { it.length + 1 } - prefix.length
        val message = (head + (prefix + cut(question.trim(), room.coerceAtLeast(0))) + tail).joinToString("\n")
        return Composed(title, message, StudyPages.origin(page, pages, documentName))
    }

    /** [text] cut to [length] code points, without trailing space. */
    private fun cut(text: String, length: Int): String {
        if (text.codePointCount(0, text.length) <= length) return text
        return text.substring(0, text.offsetByCodePoints(0, length)).trimEnd()
    }
}
