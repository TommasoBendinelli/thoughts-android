// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.reader

import com.gitlab.mudlej.MjPdfReader.R

/** The open document as a reading overlay request names it: its name, Library PDF file name and document ID. */
data class ReadingOverlayRequestDocument(val name: String, val filename: String, val documentId: String)

/**
 * What the Overlay tab's Copy request puts on the clipboard: a request to paste to an agent with the
 * Thoughts tools (the Claude app with the Thoughts connector, an Agent Study session on the Mac),
 * which makes a reading overlay of the open document (reading-overlays.md). Four kinds, and what the
 * user writes into the box under them: the question of To answer a question, else a requirement of
 * their own that comes before the kind's instructions. The request is in English for the agent. The
 * desktop has the same kinds, keys, texts and box (part/readingoverlayrequests.h): change both together.
 */
internal object ReadingOverlayRequests {
    enum class Kind(val key: String, val label: Int, val description: Int) {
        MENTAL_MODEL("mental_model", R.string.reading_overlay_request_mental_model, R.string.reading_overlay_request_mental_model_hint),
        DOCUMENT("document", R.string.reading_overlay_request_document, R.string.reading_overlay_request_document_hint),
        FIRST_PASS("first_pass", R.string.reading_overlay_request_first_pass, R.string.reading_overlay_request_first_pass_hint),
        QUESTION("question", R.string.reading_overlay_request_question, R.string.reading_overlay_request_question_hint),
    }

    fun fromKey(key: String?): Kind = Kind.entries.firstOrNull { it.key == key } ?: Kind.MENTAL_MODEL

    /**
     * The request for [kind] on [document], with what the user wrote, [requirement]: the question for
     * [Kind.QUESTION], else what the overlay must do above all (nothing when blank). Null when it names
     * neither a Library file nor a document ID.
     */
    fun text(kind: Kind, document: ReadingOverlayRequestDocument, requirement: String = ""): String? {
        val written = requirement.trim()
        val filename = document.filename.trim()
        val documentId = document.documentId.trim()
        if (filename.isEmpty() && documentId.isEmpty()) return null
        val identity = buildList {
            if (filename.isNotEmpty()) add("Library PDF $filename")
            if (documentId.isNotEmpty()) add("document ID $documentId")
        }
        val shown = document.name.trim().ifEmpty { filename }
        val request = StringBuilder("Make a reading overlay in Thoughts (add_reading_overlay) for \"$shown\"")
        if (identity.isNotEmpty()) request.append(" (").append(identity.joinToString(", ")).append(")")
        request.append(".\n")
        request.append(
            when (kind) {
                Kind.MENTAL_MODEL ->
                    "Base it on what I already know: read my Mental Model (mental_model) and call knowledge_profile for its topics. Mark what I should " +
                        "read carefully, what I can skim, and what I can skip because I know it already, each with a short comment on why (for a skip, " +
                        "what shows I know it). Add note marks where a term or step is new to me, explaining it in a line.\n"
                Kind.DOCUMENT ->
                    "Base it on the document alone, not on what I know: mark the passages that carry its main ideas and results as read, the " +
                        "supporting detail as skim, and what a first reading can skip as skip, each with a short comment on what it contributes.\n"
                Kind.FIRST_PASS ->
                    "It is for a quick first pass of about ten minutes: mark only the few passages that give the gist as read, and the rest of each " +
                        "section as skim or skip, each with a one-line comment. Take what I already know into account (mental_model, knowledge_profile).\n"
                Kind.QUESTION ->
                    "It is to answer this question: ${written.ifEmpty { "[write your question here]" }}\n" +
                        "Mark the passages that answer it as read and those that help as skim, with comments saying how each passage answers it; leave " +
                        "the rest unmarked.\n"
            },
        )
        if (kind != Kind.QUESTION && written.isNotEmpty()) {
            request.append("My specific requirement, which comes before everything above: ").append(written).append("\n")
        }
        request.append("Mark sections and paragraphs, not single sentences, and quote the PDF's text exactly. ")
        request.append(
            if (kind == Kind.QUESTION) {
                "When it is done, send me a note (send_note, attached to this document) with the answer, linking the overlay with its open_url.\n"
            } else {
                "When it is done, send me a short note (send_note, attached to this document) that links the overlay with its open_url.\n"
            },
        )
        return request.toString()
    }
}
