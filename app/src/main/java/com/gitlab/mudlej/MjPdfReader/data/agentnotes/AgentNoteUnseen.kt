// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.data.agentnotes

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Agent notes that arrived and were not opened yet: the dot on the Agent notes icon (the reader's
 * title bar, Home's menu) and next to each such note in the list. While Thoughts is open a new note
 * shows only this dot, never a system notification ([agentNoteArrival]). Kept across restarts; a
 * note leaves the set when it is opened, marked as read in the list, or no longer in the store.
 */
object AgentNoteUnseen {
    private const val PREFERENCES = "agent_notes_unseen"

    private val set = UnseenNoteSet()

    /** The unseen notes' IDs; read [load] once (any screen's onCreate) before relying on it. */
    val ids: StateFlow<Set<String>> = set.ids

    fun load(context: Context): Set<String> = set.load(preferences(context))

    /** Notes that just arrived. */
    fun arrived(context: Context, noteIds: Collection<String>) = set.change(preferences(context)) { it + noteIds }

    /** The note was opened (its screen showed it). */
    fun opened(context: Context, noteId: String) = set.change(preferences(context)) { it - noteId }

    /**
     * Mark as Read in the notes list: the notes lose their dot without being opened. Only this
     * phone's dots change: the server is not told, so agents do not take the notes as seen.
     */
    fun markRead(context: Context, noteIds: Collection<String>) = set.markRead(preferences(context), noteIds)

    /** Forgets notes that are gone (deleted, or no longer stored). */
    fun keepOnly(context: Context, existing: Set<String>) = set.change(preferences(context)) { it intersect existing }

    private fun preferences(context: Context) =
        context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
}

/** The IDs behind [AgentNoteUnseen] and their copy in preferences; a class of its own so tests can give it theirs. */
internal class UnseenNoteSet {
    private val state = MutableStateFlow<Set<String>>(emptySet())
    @Volatile private var loaded = false

    val ids: StateFlow<Set<String>> = state.asStateFlow()

    fun load(preferences: SharedPreferences): Set<String> {
        if (!loaded) synchronized(this) {
            if (!loaded) {
                state.value = preferences.getStringSet(KEY, emptySet()).orEmpty().toSet()
                loaded = true
            }
        }
        return state.value
    }

    fun markRead(preferences: SharedPreferences, noteIds: Collection<String>) {
        if (noteIds.isEmpty()) return
        val read = noteIds.toSet()
        change(preferences) { it - read }
    }

    fun change(preferences: SharedPreferences, transform: (Set<String>) -> Set<String>) = synchronized(this) {
        val before = load(preferences)
        val after = unseenAfter(before, transform)
        if (after != before) {
            state.value = after
            preferences.edit().putStringSet(KEY, after).apply()
        }
    }

    private companion object {
        const val KEY = "note_ids"
    }
}

/** The set after a change, as a new immutable set (SharedPreferences must not see it change later). */
internal fun unseenAfter(before: Set<String>, transform: (Set<String>) -> Set<String>): Set<String> =
    transform(before).filterTo(LinkedHashSet()) { it.isNotBlank() }.toSet()
