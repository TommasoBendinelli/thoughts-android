// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.reader

import com.gitlab.mudlej.MjPdfReader.data.review.ReadingOverlays.Mark
import com.gitlab.mudlej.MjPdfReader.data.review.ReadingOverlays.Overlay
import com.gitlab.mudlej.MjPdfReader.ui.agentnotes.StudyPages
import com.google.gson.JsonObject

/**
 * Ask About This in a mark's popup (reading-overlays.md §4, "Asking about a mark"): the page note it
 * sends to the session that made the overlay (agent-notes.md, "Pages sent to one session"). Its
 * title, message (English, for the agent) and origin are fixed by the spec: change them with the
 * spec and the Mac.
 */
internal object ReadingOverlayQuestions {
    /** Characters of the quote in the title; a longer quote is cut and ends in "…". */
    const val TITLE_QUOTE_LENGTH = 60
    /** Characters of the quote in the message, at most. */
    const val MESSAGE_QUOTE_LENGTH = 300
    /** The comment line of a mark without a comment. */
    const val NO_COMMENT = "(none)"
    /** The question when the user typed none. */
    const val DEFAULT_QUESTION = "Tell me more about this passage."

    /**
     * The question Ask About This asks: the comment typed in the reader's agent bar (the text Send
     * would send), trimmed; [DEFAULT_QUESTION] when it is blank or the bar shows no field (null).
     */
    fun question(agentBarComment: String?): String = agentBarComment?.trim().orEmpty().ifEmpty { DEFAULT_QUESTION }

    /** The page note's own fields; `document_id` and `document_filename` are Send Page's. */
    data class Question(val title: String, val message: String, val origin: JsonObject)

    /**
     * The note asking about [mark] of [overlay] on 1-based [page] of [pages] of the document the
     * reader calls [documentName], with the user's [question] (blank: the default one). Its origin is
     * Send Page's, plus `conversation_id` (the overlay's session; left out when it names none) and
     * `reading_overlay`.
     */
    fun compose(overlay: Overlay, mark: Mark, page: Int, pages: Int, documentName: String, question: String?): Question {
        val kind = mark.kind.wire
        val title = "About “${mark.quoteStart(TITLE_QUOTE_LENGTH)}” (p. $page)"
        val message = listOf(
            "Question about a mark of your reading overlay \"${overlay.title.trim()}\" on \"${documentName.trim()}\", page $page.",
            "Mark ($kind): \"${messageQuote(mark.exact)}\"",
            "Your comment: ${mark.comment.trim().ifEmpty { NO_COMMENT }}",
            "My question: ${question?.trim().orEmpty().ifEmpty { DEFAULT_QUESTION }}",
            "Answer with a note (send_note) attached to this document.",
        ).joinToString("\n")
        val origin = StudyPages.origin(page, pages, documentName).apply {
            overlay.conversationId.trim().takeIf(String::isNotEmpty)?.let { addProperty("conversation_id", it) }
            add("reading_overlay", JsonObject().apply {
                addProperty("overlay_id", overlay.id)
                addProperty("mark_id", mark.id)
                addProperty("kind", kind)
            })
        }
        return Question(title, message, origin)
    }

    /** The quote with its whitespace folded (one line of the message), cut to [MESSAGE_QUOTE_LENGTH] code points. */
    internal fun messageQuote(exact: String): String {
        val folded = exact.replace(Regex("\\s+"), " ").trim()
        if (folded.codePointCount(0, folded.length) <= MESSAGE_QUOTE_LENGTH) return folded
        return folded.substring(0, folded.offsetByCodePoints(0, MESSAGE_QUOTE_LENGTH)).trimEnd()
    }
}
