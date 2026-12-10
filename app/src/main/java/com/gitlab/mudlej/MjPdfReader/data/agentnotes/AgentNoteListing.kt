// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.data.agentnotes

/** Whether the user has answered a note. */
enum class AgentNoteAnswerState { ANSWERED, NOT_ANSWERED, NOT_SENT_YET }

/** One reply as the list shows it: the phone's own copy when it has one, else the server's record. */
data class AgentNoteReplyEntry(
    val replyId: String,
    val createdAtMillis: Long?,
    val createdAt: String,
    val message: String?,
    /** Waiting in the outbox. */
    val pending: Boolean,
    /** The server has it. */
    val sent: Boolean,
    /** What the answering agent was allowed to use; null when the reply does not say. */
    val sources: AgentNoteReplySources? = null,
)

/** A note in the list with its replies (oldest first). */
data class AgentNoteEntry(
    val note: AgentNote,
    val replies: List<AgentNoteReplyEntry>,
    val state: AgentNoteAnswerState,
    /** Known only from the server: its image is not on the phone yet. */
    val serverOnly: Boolean,
)

/** Which notes a list shows: those of a review card, of a document, or all. */
data class AgentNoteFilter(val reviewCardId: String? = null, val documentId: String? = null) {
    fun matches(note: AgentNote): Boolean = when {
        !reviewCardId.isNullOrBlank() -> note.reviewCardId == reviewCardId
        !documentId.isNullOrBlank() -> note.documentId == documentId
        else -> true
    }
}

/**
 * Merges the server's list (null when unreachable) with the phone's cache: every note of either,
 * the server's record winning for metadata (receipts, replies), deleted notes dropped; newest first.
 * Reading overlay mark notes are opened from their marks and never listed, nor are pages of Copy for agent's text
 * ([AgentNote.isCopyForAgentPage]): those are for an agent.
 * A cached note the server no longer lists was deleted elsewhere and is dropped too, unless a reply to it still
 * waits to be sent ([agentNotesDeletedElsewhere]).
 */
fun mergeAgentNotes(
    local: List<AgentNote>,
    server: List<AgentNote>?,
    localReplies: Map<String, List<LocalAgentNoteReply>>,
    filter: AgentNoteFilter,
    serverComplete: Boolean = false,
): List<AgentNoteEntry> {
    val localIds = local.map { it.noteId }.toSet()
    val gone = server?.let { agentNotesDeletedElsewhere(local, it, localReplies, filter, serverComplete).toSet() }.orEmpty()
    val byId = LinkedHashMap<String, AgentNote>()
    local.filter { filter.matches(it) && !it.isOverlayMark && !it.isCopyForAgentPage && it.noteId !in gone }
        .forEach { byId[it.noteId] = it }
    server?.filter { filter.matches(it) && !it.isOverlayMark && !it.isCopyForAgentPage }?.forEach { note ->
        if (note.deleted) byId.remove(note.noteId) else byId[note.noteId] = note
    }
    return byId.values.map { note ->
        val mine = localReplies[note.noteId].orEmpty()
        val mineIds = mine.map { it.replyId }.toSet()
        val replies = mine.map {
            AgentNoteReplyEntry(it.replyId, it.createdAtMillis, it.server?.createdAt.orEmpty(), it.message, it.pending, it.sent,
                it.sourcesChoice)
        } + note.replies.filter { it.replyId !in mineIds }.map {
            AgentNoteReplyEntry(it.replyId, null, it.createdAt, it.message, pending = false, sent = true, sources = it.sourcesChoice)
        }
        val state = when {
            replies.any { it.sent } -> AgentNoteAnswerState.ANSWERED
            mine.any { it.pending } -> AgentNoteAnswerState.NOT_SENT_YET
            else -> AgentNoteAnswerState.NOT_ANSWERED
        }
        AgentNoteEntry(note, replies, state, serverOnly = note.noteId !in localIds)
    }.sortedWith(compareByDescending<AgentNoteEntry> { it.note.createdAt }.thenByDescending { it.note.sequence })
}

/** The power-of-two sample size that keeps a decoded image at or under [maxPixels]. */
fun agentNoteSampleSize(width: Int, height: Int, maxPixels: Long): Int {
    var sample = 1
    while ((width.toLong() / sample) * (height.toLong() / sample) > maxPixels) sample *= 2
    return sample
}

/**
 * The notes the note screen's arrows step through: every note on the phone, whichever chat sent it,
 * in the order they were sent (oldest first, so › goes to the next one sent), deleted ones left out.
 */
fun arrowNotes(notes: List<AgentNote>, current: AgentNote): List<AgentNote> {
    // A mark's note is reached from its mark, and Copy for agent's text is for the agent: the arrows step onto neither.
    val kept = notes.filter { !it.deleted && ((!it.isOverlayMark && !it.isCopyForAgentPage) || it.noteId == current.noteId) }
        .let { found -> if (found.any { it.noteId == current.noteId }) found else found + current }
    return kept.sortedWith(compareBy<AgentNote> { it.createdAt }.thenBy { it.sequence })
}

/**
 * Whether the open notes list must load again: a note got its unseen dot since [before] (it arrived while the
 * list was open, as the note saying a new study session runs) and the list does not show it ([listed]).
 */
internal fun agentNoteListMissesArrival(before: Set<String>, now: Set<String>, listed: Set<String>): Boolean =
    (now - before).any { it !in listed }

/**
 * The cached notes (matching [filter]) that the server deleted. The server lists its newest notes, highest
 * sequence first: a cached note it does not list was deleted when the list is complete ([serverComplete], fewer
 * notes than asked for), or when its sequence is within the listed ones (at least the lowest listed), as the Mac's
 * Agent Notes window decides. A note a reply to which still waits to be sent stays, and so do reading overlay
 * mark notes (never listed) and pages not yet on the server (sequence 0).
 */
fun agentNotesDeletedElsewhere(
    local: List<AgentNote>,
    server: List<AgentNote>,
    localReplies: Map<String, List<LocalAgentNoteReply>>,
    filter: AgentNoteFilter,
    serverComplete: Boolean,
): List<String> {
    val listed = server.map { it.noteId }.toSet()
    val lowest = server.minOfOrNull { it.sequence } ?: Long.MAX_VALUE
    return local.filter { note ->
        filter.matches(note) && !note.isOverlayMark && note.noteId !in listed && note.sequence > 0L &&
            (serverComplete || note.sequence >= lowest) && localReplies[note.noteId].orEmpty().none { it.pending }
    }.map { it.noteId }
}

/** What an agent's note answers: one of the user's replies (to note [noteId]) or a page the user sent ([noteId]). */
sealed class AgentNoteAnswered {
    data class Reply(val noteId: String, val replyId: String) : AgentNoteAnswered()
    data class Page(val noteId: String) : AgentNoteAnswered()
}

/**
 * What an agent's [note] answers (a way to see the picture or the text a reply
 * answers): the newest reply or page the user sent to the note's conversation before the note came. A reply
 * belongs to the conversation of the note it answers; a page to the session it was sent to (`origin.conversation_id`)
 * or, for a page that started a session, to the session its waker's "started" note names (`origin.item_id`). Null
 * for a page of the user's own, a note without a conversation, or when nothing of the user's came before it.
 */
fun agentNoteAnswered(
    note: AgentNote,
    notes: List<AgentNote>,
    localReplies: Map<String, List<LocalAgentNoteReply>>,
): AgentNoteAnswered? {
    if (note.isPhonePage) return null
    val conversation = note.conversationKey ?: return null
    val arrived = instantOf(note.createdAt) ?: return null
    val started = notes.mapNotNull { started ->
        val origin = started.origin ?: return@mapNotNull null
        val item = origin.string("item_id")?.takeIf(String::isNotBlank) ?: return@mapNotNull null
        val session = origin.string("conversation_id")?.takeIf(String::isNotBlank) ?: return@mapNotNull null
        item to session
    }.toMap()
    val candidates = mutableMapOf<String, Pair<java.time.Instant, AgentNoteAnswered>>()
    for (answered in notes) {
        if (answered.isPhonePage) {
            if (answered.isUnsentPhonePage || answered.isCopyForAgentPage) continue
            val session = answered.origin?.string("conversation_id")?.takeIf(String::isNotBlank) ?: started[answered.noteId]
            if (session != conversation) continue
            instantOf(answered.createdAt)?.let { candidates[answered.noteId] = it to AgentNoteAnswered.Page(answered.noteId) }
            continue
        }
        if (answered.conversationKey != conversation) continue
        for (reply in answered.replies) {
            instantOf(reply.createdAt)?.let { candidates[reply.replyId] = it to AgentNoteAnswered.Reply(answered.noteId, reply.replyId) }
        }
        for (reply in localReplies[answered.noteId].orEmpty()) {
            if (!reply.sent || reply.replyId in candidates) continue
            val sentAt = instantOf(reply.server?.createdAt) ?: java.time.Instant.ofEpochMilli(reply.createdAtMillis)
            candidates[reply.replyId] = sentAt to AgentNoteAnswered.Reply(answered.noteId, reply.replyId)
        }
    }
    return candidates.values.filter { it.first < arrived }.maxByOrNull { it.first }?.second
}

private fun instantOf(text: String?): java.time.Instant? =
    text?.takeIf(String::isNotBlank)?.let { runCatching { java.time.Instant.parse(it) }.getOrNull() }
