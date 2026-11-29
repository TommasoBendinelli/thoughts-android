// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.data.agentnotes

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Test

class AgentNoteUnseenTest {
    @Test fun notesArriveAndLeaveWhenOpenedOrGone() {
        val arrived = unseenAfter(emptySet()) { it + listOf("a", "b", "") }
        // A blank ID never gets a dot.
        assertEquals(setOf("a", "b"), arrived)
        assertEquals(setOf("b"), unseenAfter(arrived) { it - "a" })
        // Only notes still stored keep their dot.
        assertEquals(setOf("b"), unseenAfter(arrived) { it intersect setOf("b", "c") })
    }

    @Test fun theStoredSetIsANewOne() {
        val before = setOf("a")
        val after = unseenAfter(before) { it }
        assertEquals(before, after)
        assertNotSame(before, after)
    }

    @Test fun markReadClearsTheGivenDotsOnlyAndKeepsTheChange() {
        val preferences = MemoryPreferences(mapOf("note_ids" to setOf("a", "b", "c")))
        val set = UnseenNoteSet()
        assertEquals(setOf("a", "b", "c"), set.load(preferences))

        // Several at once; an ID without a dot changes nothing.
        set.markRead(preferences, listOf("b", "c", "not-unseen"))
        assertEquals(setOf("a"), set.ids.value)
        assertEquals(setOf("a"), preferences.getStringSet("note_ids", null))
        assertEquals(1, preferences.writes)

        // Nothing to mark: nothing is written.
        set.markRead(preferences, emptyList())
        set.markRead(preferences, listOf("b"))
        assertEquals(1, preferences.writes)

        // Kept across restarts: a new set reads what is stored.
        assertEquals(setOf("a"), UnseenNoteSet().load(preferences))
    }

    private class MemoryPreferences(initial: Map<String, Set<String>>) : SharedPreferences {
        private val values = initial.toMutableMap()
        var writes = 0

        override fun getAll(): Map<String, *> = values.toMap()
        override fun getString(key: String?, defValue: String?) = defValue
        override fun getStringSet(key: String?, defValues: Set<String>?): Set<String>? = values[key] ?: defValues
        override fun getInt(key: String?, defValue: Int) = defValue
        override fun getLong(key: String?, defValue: Long) = defValue
        override fun getFloat(key: String?, defValue: Float) = defValue
        override fun getBoolean(key: String?, defValue: Boolean) = defValue
        override fun contains(key: String?) = values.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val sets = mutableMapOf<String, Set<String>>()
            override fun putStringSet(key: String?, values: Set<String>?) = apply { if (key != null && values != null) sets[key] = values.toSet() }
            override fun putString(key: String?, value: String?) = this
            override fun putInt(key: String?, value: Int) = this
            override fun putLong(key: String?, value: Long) = this
            override fun putFloat(key: String?, value: Float) = this
            override fun putBoolean(key: String?, value: Boolean) = this
            override fun remove(key: String?) = this
            override fun clear() = this
            override fun commit(): Boolean {
                apply()
                return true
            }
            override fun apply() {
                values.putAll(sets)
                writes++
            }
        }
    }
}
