// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.data.review

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/**
 * A project card's progress and diary, as the desktop shows them
 * (ReviewProgress in its reviewstore.h): what each answer recorded in the number rows (Completion),
 * the free-text rows (Goal, Feedback from people, What I think now) and its two notes, read with the
 * card's current tag groups. Once a project card's answer is shown, the tag sheet opens with them:
 * the [progressLine] (how the numbers moved since the last answer, and whether a text row asked
 * before the answer changed) over the [diaryDays] (every earlier answer still in effect, newest
 * first). Nothing here is synced; the words come from [Strings], so the rules can be tested alone.
 */
object ReviewProgress {
    /** A number row's value in one entry: Completion 57 with unit "%". */
    data class Number(val groupId: String, val name: String, val value: Int, val unit: String) {
        val text: String get() = "$value$unit"
    }

    /** A free-text row's note in one entry; [before]: the row is asked before the answer (the Goal). */
    data class Text(val groupId: String, val name: String, val note: String, val before: Boolean)

    /**
     * What one answer says in the number and text rows (each in the groups' order), with its before
     * note ([ReviewGroupNotes.BEFORE_NOTE_KEY]) and its note ([ReviewGroupNotes.ANSWER_NOTE_KEY]).
     * [at]: when it was answered; null for the step being answered now.
     */
    data class Entry(
        val at: Instant? = null,
        val numbers: List<Number> = emptyList(),
        val texts: List<Text> = emptyList(),
        val beforeNote: String = "",
        val note: String = "",
    ) {
        fun number(groupId: String): Number? = numbers.firstOrNull { it.groupId == groupId }
        /** The text row's note, "" when the entry has none. */
        fun text(groupId: String): String = texts.firstOrNull { it.groupId == groupId }?.note.orEmpty()
        val isEmpty: Boolean get() = numbers.isEmpty() && texts.isEmpty() && beforeNote.isEmpty() && note.isEmpty()
    }

    /** The words the progress line and the diary use; the app reads them from its resources. */
    enum class Key {
        /** No earlier answer: "The first review of this project: its diary starts with this answer." */
        FIRST_REVIEW,
        /** "Since earlier today" */
        SINCE_TODAY,
        /** "Since yesterday (%1$s)": the day. */
        SINCE_YESTERDAY,
        /** "Since %2$s (%1$d days ago)": the days, the day. */
        SINCE_DAYS,
        /** "%1$s: %2$s.": since …, then the parts joined with "; ". */
        LINE,
        /** "%1$s.": since …, when nothing is to be said. */
        LINE_UNCHANGED,
        /** "%1$s %2$s → %3$s (%4$s)": name, from, to, the difference ("+17"). */
        NUMBER_CHANGED,
        /** "%1$s %2$s (no change)" */
        NUMBER_SAME,
        /** "%1$s %2$s (first time)" */
        NUMBER_FIRST,
        /** "%1$s not given today (was %2$s)" */
        NUMBER_MISSING,
        /** "%1$s changed" */
        TEXT_CHANGED,
        /** "%1$s written for the first time" */
        TEXT_FIRST,
        /** A diary entry's number row: "%1$s %2$s" (Completion 40%). */
        NUMBER,
        /** A diary entry's number row that moved since the entry before: "%1$s %2$s (%3$s)" (Completion 40% (+30)). */
        NUMBER_STEP,
        /** "Before the answer": the label of an entry's before note. */
        BEFORE_NOTE,
        /** "Note": the label of an entry's note. */
        NOTE,
        /** "Reviewed; nothing written": an entry with no number, text or note. */
        NOTHING_WRITTEN,
    }

    /** Gives the words of [Key] with [args] filled in, as `Context.getString(id, args)` does. */
    fun interface Strings {
        fun text(key: Key, vararg args: Any): String
    }

    /** One line of a diary entry: [label] in bold, when there is one ("Goal", "Note"), then [text]. */
    data class DiaryLine(val label: String?, val text: String)

    /** A diary entry as shown: its day ("Fri 4 Dec 2026") and its lines. */
    data class DiaryDay(val day: String, val lines: List<DiaryLine>)

    /** What [tags] and [notes] (review_group_notes) say in the number and text rows of [groups]. */
    fun entryOf(tags: List<String>, notes: Map<String, String>, groups: List<ReviewTagGroups.Group>, at: Instant? = null): Entry {
        val numbers = mutableListOf<Number>()
        val texts = mutableListOf<Text>()
        groups.forEach { group ->
            when {
                group.isRange -> tags.firstNotNullOfOrNull { ReviewTagGroups.rangeValue(group, it) }?.let { value ->
                    numbers += Number(group.id, group.name, value, group.range?.unit.orEmpty())
                }
                group.isText -> notes[ReviewGroupNotes.keyOf(group)]?.trim()?.takeIf { it.isNotEmpty() }?.let { note ->
                    texts += Text(group.id, group.name, note, group.askedBefore)
                }
            }
        }
        return Entry(
            at, numbers, texts,
            beforeNote = notes[ReviewGroupNotes.BEFORE_NOTE_KEY]?.trim().orEmpty(),
            note = notes[ReviewGroupNotes.ANSWER_NOTE_KEY]?.trim().orEmpty(),
        )
    }

    /**
     * The step being answered now: the before step's tags and the after step's ([beforeTags],
     * [afterTags]) and the notes typed so far (the before step's text rows among them).
     */
    fun currentEntry(
        beforeTags: List<String>,
        afterTags: List<String>,
        notes: Map<String, String>,
        groups: List<ReviewTagGroups.Group>,
    ): Entry = entryOf(beforeTags + afterTags, notes, groups)

    /**
     * The card's answers still in effect ([isAnswerInEffect]: no skip, nothing taken back), newest
     * first, each read with [groups]; tags under their merged names ([mapping]).
     */
    fun diary(history: List<ReviewHistoryEntry>, groups: List<ReviewTagGroups.Group>, mapping: Map<String, String> = emptyMap()): List<Entry> =
        history.filter { it.isAnswerInEffect() }
            .sortedWith(compareByDescending<ReviewHistoryEntry> { it.reviewedAt }.thenByDescending { it.eventId })
            .map { entryOf(it.effectiveTags(mapping), it.groupNotes, groups, it.reviewedAt) }

    /**
     * The line over the diary, compared with the newest earlier answer: "Since 4 Dec (3 days ago):
     * Completion 40% → 57% (+17); Goal changed." Each number row moved, stayed, is new or was left out
     * today; a text row asked before the answer is named when it changed or is new. [at]: now; days
     * count in [zone].
     */
    fun progressLine(diary: List<Entry>, now: Entry, at: Instant, zone: ZoneId, locale: Locale, strings: Strings): String {
        val last = diary.firstOrNull() ?: return strings.text(Key.FIRST_REVIEW)
        val since = last.at?.let { then ->
            val day = then.atZone(zone).toLocalDate()
            val days = ChronoUnit.DAYS.between(day, at.atZone(zone).toLocalDate())
            when {
                days <= 0 -> strings.text(Key.SINCE_TODAY)
                days == 1L -> strings.text(Key.SINCE_YESTERDAY, shortDay(day, locale))
                else -> strings.text(Key.SINCE_DAYS, days.toInt(), shortDay(day, locale))
            }
        } ?: strings.text(Key.SINCE_TODAY)
        val parts = mutableListOf<String>()
        now.numbers.forEach { number ->
            val before = last.number(number.groupId)
            parts += when {
                before == null -> strings.text(Key.NUMBER_FIRST, number.name, number.text)
                before.value == number.value -> strings.text(Key.NUMBER_SAME, number.name, number.text)
                else -> strings.text(Key.NUMBER_CHANGED, number.name, before.text, number.text, difference(number.value - before.value))
            }
        }
        last.numbers.filter { now.number(it.groupId) == null }.forEach { number ->
            parts += strings.text(Key.NUMBER_MISSING, number.name, number.text)
        }
        now.texts.filter { it.before }.forEach { text ->
            val before = last.text(text.groupId)
            when {
                before.isEmpty() -> parts += strings.text(Key.TEXT_FIRST, text.name)
                before != text.note -> parts += strings.text(Key.TEXT_CHANGED, text.name)
            }
        }
        return if (parts.isEmpty()) strings.text(Key.LINE_UNCHANGED, since) else strings.text(Key.LINE, since, parts.joinToString("; "))
    }

    /**
     * [diary] as shown, newest first: each entry's day, its number rows on one line (with the step
     * from the entry before it, the older one), each text row whose note differs from the older
     * entry's (so a Goal shows only when it changed, every new feedback or thought shows), its before
     * note and its note; "Reviewed; nothing written" when it has none of these.
     */
    fun diaryDays(diary: List<Entry>, zone: ZoneId, locale: Locale, strings: Strings): List<DiaryDay> =
        diary.mapIndexed { index, entry ->
            val older = diary.getOrNull(index + 1) ?: Entry()
            val lines = mutableListOf<DiaryLine>()
            entry.numbers.map { number ->
                val before = older.number(number.groupId)
                if (before == null || before.value == number.value) strings.text(Key.NUMBER, number.name, number.text)
                else strings.text(Key.NUMBER_STEP, number.name, number.text, difference(number.value - before.value))
            }.takeIf { it.isNotEmpty() }?.let { lines += DiaryLine(null, it.joinToString(" · ")) }
            entry.texts.filter { it.note != older.text(it.groupId) }.forEach { lines += DiaryLine(it.name, it.note) }
            if (entry.beforeNote.isNotEmpty()) lines += DiaryLine(strings.text(Key.BEFORE_NOTE), entry.beforeNote)
            if (entry.note.isNotEmpty()) lines += DiaryLine(strings.text(Key.NOTE), entry.note)
            if (lines.isEmpty()) lines += DiaryLine(null, strings.text(Key.NOTHING_WRITTEN))
            DiaryDay(entry.at?.let { longDay(it.atZone(zone).toLocalDate(), locale) }.orEmpty(), lines)
        }

    /** The diary as plain text: the day, then "<label>: <text>" lines; entries apart by a blank line. */
    fun diaryText(days: List<DiaryDay>): String = days.joinToString("\n\n") { day ->
        (listOf(day.day) + day.lines.map { line -> line.label?.let { "$it: ${line.text}" } ?: line.text })
            .filter { it.isNotEmpty() }.joinToString("\n")
    }

    /** "+17", "-5", "0". */
    internal fun difference(delta: Int): String = if (delta > 0) "+$delta" else delta.toString()

    /** "4 Dec": the day the progress line counts from. */
    fun shortDay(date: LocalDate, locale: Locale): String = DateTimeFormatter.ofPattern("d MMM", locale).format(date)

    /** "Fri 4 Dec 2026": a diary entry's day. */
    fun longDay(date: LocalDate, locale: Locale): String = DateTimeFormatter.ofPattern("EEE d MMM yyyy", locale).format(date)
}
