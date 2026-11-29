// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.data.agentnotes

/**
 * The notes of a list that carry a dot: what Mark All as Read clears. [entries] are the notes the list
 * shows, so a list opened for one document or review card clears only those and the others keep theirs.
 */
fun unseenListedNotes(entries: List<AgentNoteEntry>, unseen: Set<String>): Set<String> =
    entries.mapNotNullTo(LinkedHashSet()) { entry -> entry.note.noteId.takeIf { it in unseen } }

/**
 * The notes picked in the notes list (a long-press, then taps), by note ID in the order picked.
 * Only notes are picked, never their replies. Main thread only.
 */
class AgentNoteSelection(picked: Collection<String> = emptyList()) {
    private val picked = LinkedHashSet(picked)

    val ids: List<String> get() = picked.toList()
    val size: Int get() = picked.size

    fun isEmpty(): Boolean = picked.isEmpty()

    operator fun contains(noteId: String): Boolean = noteId in picked

    /** Picks the note, or unpicks it when it was picked; whether it is picked now. */
    fun toggle(noteId: String): Boolean = if (picked.remove(noteId)) false else picked.add(noteId)

    /** Select All: every note the list shows. */
    fun selectAll(entries: List<AgentNoteEntry>) {
        entries.forEach { picked.add(it.note.noteId) }
    }

    /** After the list was refreshed: notes it no longer shows (deleted here or elsewhere) leave the selection. Whether any left. */
    fun keepListed(entries: List<AgentNoteEntry>): Boolean {
        val listed = entries.mapTo(HashSet()) { it.note.noteId }
        return picked.retainAll(listed)
    }

    fun clear() = picked.clear()

    /** The picked notes the list shows, in its order. */
    fun of(entries: List<AgentNoteEntry>): List<AgentNoteEntry> = entries.filter { it.note.noteId in picked }

    /**
     * The picked note when it is the only one and names the conversation that sent it: Open conversation
     * and Copy link are offered for it, as the long-press offered before there was a selection.
     */
    fun conversationNote(entries: List<AgentNoteEntry>): AgentNote? =
        if (picked.size != 1) null else of(entries).singleOrNull()?.note?.takeIf { it.hasConversation }
}
