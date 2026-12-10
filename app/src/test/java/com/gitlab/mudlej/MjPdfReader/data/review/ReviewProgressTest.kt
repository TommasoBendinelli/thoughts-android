// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.data.review

import com.gitlab.mudlej.MjPdfReader.data.review.ReviewProgress.Key
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A project card's progress and diary:
 * which answers the diary lists and in what order, what each entry shows, and the line since the last
 * answer. The words are the app's own resources, read from strings.xml.
 */
class ReviewProgressTest {
    private val zone = ZoneId.of("Europe/Zurich")
    private val now = Instant.parse("2026-12-07T15:00:00Z")

    private val goal = ReviewTagGroups.Group("goal", "Goal", emptyList(), phase = ReviewTagGroups.PHASE_BEFORE, cardKind = ReviewKinds.PROJECT)
    private val completion = ReviewTagGroups.Group("done", "Completion", emptyList(), phase = ReviewTagGroups.PHASE_BEFORE,
        cardKind = ReviewKinds.PROJECT, range = ReviewTagGroups.Range(0, 100, "%"))
    private val people = ReviewTagGroups.Group("people", "Feedback from people", emptyList(), phase = ReviewTagGroups.PHASE_BEFORE,
        cardKind = ReviewKinds.PROJECT)
    private val feeling = ReviewTagGroups.Group("feel", "Feeling", listOf("Meh", "Good"), scale = listOf("Meh", "Good"),
        phase = ReviewTagGroups.PHASE_BEFORE)
    private val thoughts = ReviewTagGroups.Group("now", "What I think now", emptyList(), cardKind = ReviewKinds.PROJECT)
    private val groups = listOf(goal, completion, people, feeling, thoughts)

    private val resources: Map<String, String> by lazy {
        val document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main/res/values/strings.xml"))
        val nodes = document.getElementsByTagName("string")
        (0 until nodes.length).associate { index ->
            val node = nodes.item(index)
            node.attributes.getNamedItem("name").nodeValue to node.textContent
        }
    }

    /** As the app's resolver: each key's resource, filled in. */
    private val strings = ReviewProgress.Strings { key, args ->
        val name = when (key) {
            Key.FIRST_REVIEW -> "review_progress_first"
            Key.SINCE_TODAY -> "review_progress_since_today"
            Key.SINCE_YESTERDAY -> "review_progress_since_yesterday"
            Key.SINCE_DAYS -> "review_progress_since_days"
            Key.LINE -> "review_progress_line"
            Key.LINE_UNCHANGED -> "review_progress_line_unchanged"
            Key.NUMBER_CHANGED -> "review_progress_number_changed"
            Key.NUMBER_SAME -> "review_progress_number_same"
            Key.NUMBER_FIRST -> "review_progress_number_first"
            Key.NUMBER_MISSING -> "review_progress_number_missing"
            Key.TEXT_CHANGED -> "review_progress_text_changed"
            Key.TEXT_FIRST -> "review_progress_text_first"
            Key.NUMBER -> "review_progress_number"
            Key.NUMBER_STEP -> "review_progress_number_step"
            Key.BEFORE_NOTE -> "review_progress_before_note"
            Key.NOTE -> "review_progress_note"
            Key.NOTHING_WRITTEN -> "review_progress_nothing_written"
        }
        String.format(Locale.ENGLISH, checkNotNull(resources[name]) { name }, *args)
    }

    private fun answer(
        id: String,
        at: String,
        tags: List<String> = emptyList(),
        notes: Map<String, String> = emptyMap(),
        retracted: Boolean = false,
        retractedEventId: String? = null,
        queueAction: String? = null,
    ): ReviewHistoryEntry {
        val time = Instant.parse(at)
        return ReviewHistoryEntry(id, if (queueAction == null) "custom_interval" else null, time, "phone", 1, time, retractedEventId, retracted,
            true, false, null, queueAction = queueAction, reviewTags = tags, reviewTagsRecorded = true, groupNotes = notes)
    }

    private fun line(history: List<ReviewHistoryEntry>, now: ReviewProgress.Entry, at: Instant = this.now) =
        ReviewProgress.progressLine(ReviewProgress.diary(history, groups), now, at, zone, Locale.ENGLISH, strings)

    private fun diary(history: List<ReviewHistoryEntry>) =
        ReviewProgress.diaryText(ReviewProgress.diaryDays(ReviewProgress.diary(history, groups), zone, Locale.ENGLISH, strings))

    private fun today(tags: List<String> = emptyList(), notes: Map<String, String> = emptyMap(), after: List<String> = emptyList()) =
        ReviewProgress.currentEntry(tags, after, notes, groups)

    @Test fun anEntryReadsTheNumberAndTextRowsInTheGroupsOrderWithItsNotes() {
        val entry = ReviewProgress.entryOf(listOf("Good", "57%"),
            mapOf("now" to " Close ", "goal" to "Ship it", "note" to "fine", "before_note" to "hm", "feel" to "tired"), groups)
        assertEquals(listOf(ReviewProgress.Number("done", "Completion", 57, "%")), entry.numbers)
        assertEquals(listOf(ReviewProgress.Text("goal", "Goal", "Ship it", true), ReviewProgress.Text("now", "What I think now", "Close", false)),
            entry.texts)
        assertEquals("hm", entry.beforeNote)
        assertEquals("fine", entry.note)
        assertNull(entry.at)
        // An old answer from the fixed steps (10%, 20% …) reads as a number too; one outside the range does not.
        assertEquals(10, ReviewProgress.entryOf(listOf("10%"), emptyMap(), groups).number("done")?.value)
        assertTrue(ReviewProgress.entryOf(listOf("140%", "Halfway"), emptyMap(), groups).isEmpty)
    }

    @Test fun theDiaryListsTheAnswersInEffectNewestFirst() {
        val history = listOf(
            answer("a", "2026-11-20T09:00:00Z", listOf("10%")),
            answer("c", "2026-12-04T10:00:00Z", listOf("40%")),
            answer("b", "2026-11-27T10:00:00Z", listOf("25%")),
            // Same moment: the later event id first, as stored order would not say.
            answer("d", "2026-12-04T10:00:00Z", listOf("45%")),
        )
        val entries = ReviewProgress.diary(history, groups)
        assertEquals(listOf(45, 40, 25, 10), entries.map { it.number("done")?.value })
        assertEquals(Instant.parse("2026-12-04T10:00:00Z"), entries.first().at)
    }

    @Test fun skippedAndTakenBackAnswersAreLeftOut() {
        val history = listOf(
            answer("a", "2026-11-20T09:00:00Z", listOf("10%"), mapOf("goal" to "First goal")),
            answer("skip", "2026-11-25T09:00:00Z", queueAction = "skip"),
            answer("oldskip", "2026-11-26T09:00:00Z", listOf("skip")),
            answer("undone", "2026-11-28T09:00:00Z", listOf("90%"), retracted = true),
            answer("undo", "2026-11-28T09:05:00Z", retractedEventId = "undone"),
            answer("b", "2026-12-04T10:00:00Z", listOf("40%"), mapOf("goal" to "First goal")),
        )
        val entries = ReviewProgress.diary(history, groups)
        assertEquals(listOf(Instant.parse("2026-12-04T10:00:00Z"), Instant.parse("2026-11-20T09:00:00Z")), entries.map { it.at })
        // Compared with the last answer in effect, not the one taken back.
        assertEquals("Since 4 Dec (3 days ago): Completion 40% → 57% (+17).", line(history, today(listOf("57%"), mapOf("goal" to "First goal"))))
    }

    @Test fun theDiaryShowsATextRowOnlyWhereItChangedAndEveryNote() {
        val history = listOf(
            answer("a", "2026-11-20T09:00:00Z", listOf("10%"), mapOf("goal" to "Write the paper", "before_note" to "slow start")),
            answer("b", "2026-11-27T10:00:00Z", listOf("40%", "Good"),
                mapOf("goal" to "Write the paper", "people" to "Anna: tighten section 2", "now" to "On track")),
            answer("c", "2026-12-04T10:00:00Z", listOf("40%"),
                mapOf("goal" to "Submit the paper", "people" to "Anna: tighten section 2", "now" to "Behind", "note" to "busy week")),
            answer("d", "2026-12-05T10:00:00Z"),
        )
        assertEquals(
            listOf(
                "Sat 5 Dec 2026",
                "Reviewed; nothing written",
                "",
                "Fri 4 Dec 2026",
                "Completion 40%",
                "Goal: Submit the paper",
                "What I think now: Behind",
                "Note: busy week",
                "",
                "Fri 27 Nov 2026",
                "Completion 40% (+30)",
                "Feedback from people: Anna: tighten section 2",
                "What I think now: On track",
                "",
                "Fri 20 Nov 2026",
                "Completion 10%",
                "Goal: Write the paper",
                "Before the answer: slow start",
            ).joinToString("\n"),
            diary(history),
        )
        // Labels are apart from their text, so the screen can show them in bold.
        val days = ReviewProgress.diaryDays(ReviewProgress.diary(history, groups), zone, Locale.ENGLISH, strings)
        assertEquals(ReviewProgress.DiaryLine("Goal", "Submit the paper"), days[1].lines[1])
        assertEquals(ReviewProgress.DiaryLine(null, "Completion 40%"), days[1].lines[0])
        // A number that went down shows its step too.
        assertEquals("Completion 30% (-10)", ReviewProgress.diaryDays(ReviewProgress.diary(listOf(
            answer("x", "2026-12-01T10:00:00Z", listOf("40%")), answer("y", "2026-12-02T10:00:00Z", listOf("30%"))), groups),
            zone, Locale.ENGLISH, strings).first().lines.single().text)
    }

    @Test fun theProgressLineSaysHowEachRowMoved() {
        val history = listOf(answer("a", "2026-12-04T10:00:00Z", listOf("40%"), mapOf("goal" to "Write the paper", "people" to "Anna: ok")))
        assertEquals("Since 4 Dec (3 days ago): Completion 40% → 57% (+17).",
            line(history, today(listOf("57%"), mapOf("goal" to "Write the paper", "people" to "Anna: ok"))))
        assertEquals("Since 4 Dec (3 days ago): Completion 40% → 25% (-15).",
            line(history, today(listOf("25%"), mapOf("goal" to "Write the paper", "people" to "Anna: ok"))))
        assertEquals("Since 4 Dec (3 days ago): Completion 40% (no change); Goal changed.",
            line(history, today(listOf("40%"), mapOf("goal" to "Submit the paper", "people" to "Anna: ok"))))
        assertEquals("Since 4 Dec (3 days ago): Completion not given today (was 40%).",
            line(history, today(emptyList(), mapOf("goal" to "Write the paper", "people" to "Anna: ok"))))
        // A row left empty today is not "changed"; what is typed after the answer is not in the line.
        assertEquals("Since 4 Dec (3 days ago): Completion 40% (no change).",
            line(history, today(listOf("40%"), mapOf("goal" to "Write the paper", "now" to "Fine"))))
        // Nothing to compare: the time since alone.
        val bare = listOf(answer("a", "2026-12-04T10:00:00Z"))
        assertEquals("Since 4 Dec (3 days ago).", line(bare, today()))
        // First values and first texts.
        assertEquals("Since 4 Dec (3 days ago): Completion 20% (first time); Goal written for the first time.",
            line(bare, today(listOf("20%"), mapOf("goal" to "Write the paper"))))
        // An after step's number counts too (a row asked after the answer).
        assertEquals("Since 4 Dec (3 days ago): Completion 40% (no change).", line(history,
            today(after = listOf("40%"), notes = mapOf("goal" to "Write the paper", "people" to "Anna: ok"))))
    }

    @Test fun theProgressLineCountsDaysWhereTheUserIs() {
        // 23:30 in Zurich on 6 Dec is 22:30 UTC: yesterday, seen from 7 Dec.
        val yesterday = listOf(answer("a", "2026-12-06T22:30:00Z", listOf("40%")))
        assertEquals("Since yesterday (6 Dec): Completion 40% (no change).", line(yesterday, today(listOf("40%"))))
        val earlier = listOf(answer("a", "2026-12-07T06:00:00Z", listOf("40%")))
        assertEquals("Since earlier today: Completion 40% → 41% (+1).", line(earlier, today(listOf("41%"))))
        // An answer stamped a little after now (another device's clock) is still today.
        val ahead = listOf(answer("a", "2026-12-07T15:05:00Z", listOf("40%")))
        assertEquals("Since earlier today: Completion 40% (no change).", line(ahead, today(listOf("40%"))))
        val longAgo = listOf(answer("a", "2026-10-31T12:00:00Z"))
        assertEquals("Since 31 Oct (37 days ago).", line(longAgo, today()))
    }

    @Test fun theFirstReviewStartsTheDiary() {
        val first = "The first review of this project: its diary starts with this answer."
        assertEquals(first, line(emptyList(), today(listOf("57%"), mapOf("goal" to "Write the paper"))))
        // Only skips and answers taken back before: still the first.
        assertEquals(first, line(listOf(answer("s", "2026-12-01T09:00:00Z", queueAction = "skip"),
            answer("u", "2026-12-02T09:00:00Z", listOf("30%"), retracted = true)), today()))
        assertEquals("", diary(emptyList()))
        assertTrue(ReviewProgress.diaryDays(emptyList(), zone, Locale.ENGLISH, strings).isEmpty())
    }

    @Test fun mergedTagsReadUnderTheirNewName() {
        // A tag renamed by a merge still gives the number it now stands for.
        val entries = ReviewProgress.diary(listOf(answer("a", "2026-12-04T10:00:00Z", listOf("forty"))), groups, mapOf("forty" to "40%"))
        assertEquals(40, entries.single().number("done")?.value)
    }
}
