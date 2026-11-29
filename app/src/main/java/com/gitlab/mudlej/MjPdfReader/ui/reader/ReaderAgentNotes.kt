// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.reader

import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNote
import com.gitlab.mudlej.MjPdfReader.ui.links.ReadingOverlayLink
import com.gitlab.mudlej.MjPdfReader.ui.links.RemotePdfLink
import com.gitlab.mudlej.MjPdfReader.ui.links.parseReadingOverlayLink
import com.gitlab.mudlej.MjPdfReader.ui.links.parseRemotePdfLink
import java.time.Instant
import java.time.OffsetDateTime

/** The open PDF as the Agent notes sheet finds its notes: its Library document id and file name (either may be blank). */
data class ReaderAgentNotesDocument(val documentId: String, val filename: String)

/** A note about the open PDF and the pages of it its links open (1-based, ascending, each once). */
internal data class ReaderAgentNote(val note: AgentNote, val pages: List<Int>)

/** The Agent notes sheet's two groups, each newest first. */
internal data class ReaderAgentNotes(val thisPage: List<ReaderAgentNote>, val thisDocument: List<ReaderAgentNote>) {
    val isEmpty: Boolean get() = thisPage.isEmpty() && thisDocument.isEmpty()
}

/**
 * Which of the phone's agent notes the reader's Agent notes sheet lists for the open PDF, and how:
 * a note belongs when it is attached to the document (`document_id`) or one of its links opens this
 * PDF, a page (`thoughts-pdf-link:<Library filename>?page=…`, the file name in any case) or a reading
 * overlay of the document (`thoughts://open/document?document_id=…&overlay=…`). Pages the user sent,
 * reading overlay mark notes (opened from their marks) and deleted notes are left out. Notes whose
 * links open the page on screen come first ("This page"), then the others ("This document").
 */
internal object ReaderAgentNoteSelection {
    /** Pages a row names; more end in "…". */
    const val MAX_PAGES_SHOWN = 4

    /** [notes] about [document]; [currentPage] is the 0-based page on screen, null when pages do not count. */
    fun select(notes: Collection<AgentNote>, document: ReaderAgentNotesDocument, currentPage: Int?): ReaderAgentNotes {
        val documentId = document.documentId.trim()
        val filename = libraryFilename(document.filename)
        if (documentId.isEmpty() && filename.isEmpty()) return ReaderAgentNotes(emptyList(), emptyList())
        val rows = notes.filter { !it.deleted && !it.isPhonePage && !it.isOverlayMark }.mapNotNull { note ->
            var linked = false
            val pages = sortedSetOf<Int>()
            note.links.forEach { link ->
                parseRemotePdfLink(link.href)?.takeIf { filename.isNotEmpty() && it.filename.equals(filename, ignoreCase = true) }?.let {
                    linked = true
                    pages += it.pageIndex
                }
                parseReadingOverlayLink(link.href)?.takeIf { documentId.isNotEmpty() && it.documentId.equals(documentId, ignoreCase = true) }
                    ?.let { linked = true }
            }
            val attached = documentId.isNotEmpty() && note.documentId?.trim().equals(documentId, ignoreCase = true)
            if (!attached && !linked) return@mapNotNull null
            ReaderAgentNote(note, pages.map { it + 1 }) to (currentPage != null && currentPage in pages)
        }.sortedWith(compareByDescending<Pair<ReaderAgentNote, Boolean>> { instant(it.first.note.createdAt) }
            .thenByDescending { it.first.note.sequence }
            .thenBy { it.first.note.noteId })
        val (onPage, others) = rows.partition { it.second }
        return ReaderAgentNotes(onPage.map { it.first }, others.map { it.first })
    }

    /** "p. 3", "p. 3, 7", up to [MAX_PAGES_SHOWN] pages then "…"; null without pages. */
    fun pagesLabel(pages: List<Int>): String? {
        if (pages.isEmpty()) return null
        val shown = pages.take(MAX_PAGES_SHOWN).joinToString(", ")
        return "p. $shown" + if (pages.size > MAX_PAGES_SHOWN) ", …" else ""
    }

    /** The session that sent the note as the user knows it (`origin.conversation_title`), or null. */
    fun agentLabel(note: AgentNote): String? =
        note.origin?.get("conversation_title")?.takeIf { it.isJsonPrimitive }?.asString?.trim()?.takeIf(String::isNotEmpty)

    /** A row's line under its title: when it came, the agent when known, the pages. */
    fun detail(row: ReaderAgentNote, relativeTime: String): String =
        listOfNotNull(relativeTime.takeIf(String::isNotBlank), agentLabel(row.note), pagesLabel(row.pages)).joinToString(" · ")

    /** The bare Library file name ([filename] may carry its folder), with ".pdf". */
    internal fun libraryFilename(filename: String): String {
        val bare = filename.trim().substringAfterLast('/')
        if (bare.isEmpty()) return ""
        return if (bare.endsWith(".pdf", ignoreCase = true)) bare else "$bare.pdf"
    }

    private fun instant(value: String): Instant = runCatching { Instant.parse(value) }.getOrNull()
        ?: runCatching { OffsetDateTime.parse(value).toInstant() }.getOrNull() ?: Instant.EPOCH
}

/** Where a link of a note shown in the Agent notes sheet goes. */
internal sealed interface ReaderAgentNoteLinkRoute {
    /** A place of the PDF on screen: the reader above the sheet moves there and highlights it. */
    data class ThisPdf(val link: RemotePdfLink) : ReaderAgentNoteLinkRoute
    /** Another Library PDF: it opens, as from the note screen. */
    data class OtherPdf(val href: String, val link: RemotePdfLink) : ReaderAgentNoteLinkRoute
    /** A reading overlay of the open document: the Overlay tab on it. */
    data class ThisDocumentOverlay(val overlayId: String) : ReaderAgentNoteLinkRoute
    /** A reading overlay of another document: that document opens on it, as from the note screen. */
    data class OtherDocumentOverlay(val link: ReadingOverlayLink) : ReaderAgentNoteLinkRoute
    /** A web page: the browser. */
    data class Web(val url: String) : ReaderAgentNoteLinkRoute
    /** Nothing this phone opens. */
    object None : ReaderAgentNoteLinkRoute
}

internal object ReaderAgentNoteLinks {
    /**
     * Where [href] goes from the sheet over [document]: a reading overlay link first (as the note
     * screen reads links), then a Library PDF page, then a web address. A page of the PDF on screen
     * (its Library file name, in any case) stays in this reader when [placesOnScreen], i.e. unless
     * the reader numbers pages across a Project's documents; otherwise it opens as another PDF does.
     */
    fun route(href: String, document: ReaderAgentNotesDocument?, placesOnScreen: Boolean): ReaderAgentNoteLinkRoute {
        val trimmed = href.trim()
        parseReadingOverlayLink(trimmed)?.let { overlay ->
            val documentId = document?.documentId?.trim().orEmpty()
            return if (documentId.isNotEmpty() && overlay.documentId.equals(documentId, ignoreCase = true)) {
                ReaderAgentNoteLinkRoute.ThisDocumentOverlay(overlay.overlayId)
            } else {
                ReaderAgentNoteLinkRoute.OtherDocumentOverlay(overlay)
            }
        }
        parseRemotePdfLink(trimmed)?.let { link ->
            val filename = document?.filename?.let(ReaderAgentNoteSelection::libraryFilename).orEmpty()
            return if (placesOnScreen && filename.isNotEmpty() && link.filename.equals(filename, ignoreCase = true)) {
                ReaderAgentNoteLinkRoute.ThisPdf(link)
            } else {
                ReaderAgentNoteLinkRoute.OtherPdf(trimmed, link)
            }
        }
        if (trimmed.startsWith("https://", ignoreCase = true) || trimmed.startsWith("http://", ignoreCase = true)) {
            return ReaderAgentNoteLinkRoute.Web(trimmed)
        }
        return ReaderAgentNoteLinkRoute.None
    }
}
