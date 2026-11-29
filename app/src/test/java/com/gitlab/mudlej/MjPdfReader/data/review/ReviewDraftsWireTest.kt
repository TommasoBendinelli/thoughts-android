// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.data.review

import com.google.gson.JsonParser
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** protocol/review-drafts.md §1–§2: request bodies, records, tombstones and the changes feed. */
class ReviewDraftsWireTest {
    private val note = "So I think I know, I mean, I have like a rough idea of the high-level stuff"

    @Test fun aPutCarriesThePicksTheNoteAndTheAnswerItIsBasedOn() {
        val body = JsonParser.parseString(ReviewDrafts.putBody(
            ReviewDraftContent(listOf("Unsure", "OK", "Glasses"), note),
            Instant.parse("2026-10-04T08:12:00.123456Z"),
        )).asJsonObject
        assertEquals(listOf("Unsure", "OK", "Glasses"), body.getAsJsonArray("before_tags").map { it.asString })
        assertEquals(note, body.get("before_note").asString)
        // RFC 3339 UTC, to the millisecond.
        assertEquals("2026-10-04T08:12:00.123Z", body.get("based_on_answer_at").asString)
        assertEquals(setOf("before_tags", "before_note", "based_on_answer_at"), body.keySet())
    }

    @Test fun aCardNeverAnsweredSendsNullAndAnEmptyStepSendsNothingToKeep() {
        val body = JsonParser.parseString(ReviewDrafts.putBody(ReviewDraftContent.EMPTY, null)).asJsonObject
        assertTrue(body.get("based_on_answer_at").isJsonNull)
        assertEquals(0, body.getAsJsonArray("before_tags").size())
        assertEquals("", body.get("before_note").asString)
    }

    @Test fun tagsTheServerRefusesAreLeftOutAndTheNoteIsBounded() {
        val tags = listOf("Sure", " ", "Sure", "x".repeat(201), "y".repeat(200)) + (1..80).map { "t$it" }
        val body = JsonParser.parseString(ReviewDrafts.putBody(ReviewDraftContent(tags, "n".repeat(20_005)), null)).asJsonObject
        val sent = body.getAsJsonArray("before_tags").map { it.asString }
        assertEquals(ReviewDrafts.MAX_TAGS, sent.size)
        assertEquals(listOf("Sure", "y".repeat(200), "t1"), sent.take(3))
        assertEquals(sent.distinct(), sent)
        assertEquals(20_000, body.get("before_note").asString.length)
    }

    @Test fun aDeleteNamesItsReason() {
        assertEquals("""{"reason":"answered"}""", ReviewDrafts.deleteBody(ReviewDrafts.REASON_ANSWERED))
        assertEquals("""{"reason":"cleared"}""", ReviewDrafts.deleteBody(ReviewDrafts.REASON_CLEARED))
        assertTrue(runCatching { ReviewDrafts.deleteBody("finished") }.isFailure)
    }

    @Test fun pathsOfACardAndOfTheChanges() {
        assertEquals("/v1/review-drafts/6f1c2d3e-0000-4000-8000-000000000001",
            ReviewDrafts.cardPath("6f1c2d3e-0000-4000-8000-000000000001"))
        assertTrue(runCatching { ReviewDrafts.cardPath("../health") }.isFailure)
        assertEquals("/v1/review-drafts/changes?after=1042&wait=25", ReviewDrafts.changesPath(1042, 25))
        assertEquals("/v1/review-drafts/changes?wait=25", ReviewDrafts.changesPath(null, 99))
        assertEquals("/v1/review-drafts/changes?wait=0", ReviewDrafts.changesPath(0, -1))
    }

    @Test fun cardIdsAsTheServerTakesThem() {
        assertTrue(ReviewDrafts.validCardId("6F1C2D3E-0000-4000-8000-000000000001"))
        assertTrue(ReviewDrafts.validCardId("a".repeat(128)))
        assertFalse(ReviewDrafts.validCardId("a".repeat(129)))
        assertFalse(ReviewDrafts.validCardId(""))
        assertFalse(ReviewDrafts.validCardId("card/1"))
        assertFalse(ReviewDrafts.validCardId("card 1"))
    }

    @Test fun theSpecRecordIsRead() {
        val record = ReviewDrafts.parseRecord(JsonParser.parseString("""
            {"card_id": "6F1C2D3E-0000-4000-8000-000000000001",
             "before_tags": ["Unsure", "OK", "Glasses"],
             "before_note": "$note",
             "based_on_answer_at": "2026-10-04T08:12:00Z",
             "revision": 3, "sequence": 1042, "updated_at": "2026-11-22T19:12:03.512Z",
             "from_this_device": false}
        """).asJsonObject)!!
        // Stored lowercase, compared case-insensitively.
        assertEquals("6f1c2d3e-0000-4000-8000-000000000001", record.cardId)
        assertEquals(ReviewDraftContent(listOf("Unsure", "OK", "Glasses"), note), record.content)
        assertEquals(Instant.parse("2026-10-04T08:12:00Z"), record.basedOnAnswerAt)
        assertEquals(3L, record.revision)
        assertEquals(1042L, record.sequence)
        assertEquals("2026-11-22T19:12:03.512Z", record.updatedAt)
        assertFalse(record.fromThisDevice)
        assertFalse(record.deleted)
        assertNull(record.reason)
    }

    @Test fun aTombstoneIsRead() {
        val answered = ReviewDrafts.parseRecord(JsonParser.parseString(
            """{"card_id":"card-1","deleted":true,"reason":"answered","revision":4,"sequence":1043,
               "updated_at":"2026-11-22T19:13:00.000Z","from_this_device":true}""").asJsonObject)!!
        assertTrue(answered.deleted)
        assertTrue(answered.answered)
        assertTrue(answered.fromThisDevice)
        assertTrue(answered.content.empty)
        assertNull(answered.basedOnAnswerAt)
        // Without a reason, as the default of DELETE.
        val cleared = ReviewDrafts.parseRecord(JsonParser.parseString(
            """{"card_id":"card-1","deleted":true,"revision":5,"sequence":1044}""").asJsonObject)!!
        assertEquals(ReviewDrafts.REASON_CLEARED, cleared.reason)
        assertFalse(cleared.answered)
    }

    @Test fun whatIsNotARecordIsLeftOut() {
        assertNull(ReviewDrafts.parseRecord(JsonParser.parseString("""{"sequence":1}""").asJsonObject))
        assertNull(ReviewDrafts.parseRecord(JsonParser.parseString("""{"card_id":"a b","sequence":1}""").asJsonObject))
        assertNull(ReviewDrafts.parseRecord(JsonParser.parseString("""{"card_id":"card"}""").asJsonObject))
        // A time with an offset is still a time; a tag that is not a string is not a tag.
        val record = ReviewDrafts.parseRecord(JsonParser.parseString(
            """{"card_id":"card","sequence":2,"before_tags":["Sure",3,null],"based_on_answer_at":"2026-10-04T10:12:00+02:00"}""")
            .asJsonObject)!!
        assertEquals(listOf("Sure"), record.content.tags)
        assertEquals("", record.content.note)
        assertEquals(Instant.parse("2026-10-04T08:12:00Z"), record.basedOnAnswerAt)
    }

    @Test fun theChangesFeedIsReadOldestFirst() {
        val page = ReviewDrafts.parseChanges(JsonParser.parseString("""
            {"changes": [
                {"card_id":"b","deleted":true,"reason":"answered","revision":2,"sequence":12,"from_this_device":false},
                "not a record",
                {"card_id":"a","before_tags":["Sure"],"before_note":"","based_on_answer_at":null,"revision":1,"sequence":11}
             ], "cursor": 12, "more": true}
        """).asJsonObject, after = 10)
        assertEquals(listOf(11L, 12L), page.changes.map { it.sequence })
        assertEquals(12L, page.cursor)
        assertTrue(page.more)
        // Nothing new: the cursor stays where it was.
        val empty = ReviewDrafts.parseChanges(JsonParser.parseString("""{"changes":[],"more":false}""").asJsonObject, after = 12)
        assertTrue(empty.changes.isEmpty())
        assertEquals(12L, empty.cursor)
        assertFalse(empty.more)
    }

    @Test fun aDraftIsComparedToTheCardsLastAnswerToTheSecond() {
        val answer = Instant.parse("2026-10-04T08:12:00.400Z")
        // The same answer written with another precision.
        assertEquals(ReviewDrafts.Basis.SAME, ReviewDrafts.basis(Instant.parse("2026-10-04T08:12:00Z"), answer))
        assertEquals(ReviewDrafts.Basis.SAME, ReviewDrafts.basis(null, null))
        assertEquals(ReviewDrafts.Basis.EARLIER, ReviewDrafts.basis(Instant.parse("2026-10-01T08:00:00Z"), answer))
        // Begun before the card's first answer.
        assertEquals(ReviewDrafts.Basis.EARLIER, ReviewDrafts.basis(null, answer))
        // Another device recorded an answer this one has not synced yet.
        assertEquals(ReviewDrafts.Basis.LATER, ReviewDrafts.basis(Instant.parse("2026-11-22T19:00:00Z"), answer))
        assertEquals(ReviewDrafts.Basis.LATER, ReviewDrafts.basis(answer, null))
    }

    @Test fun twoStepsAreTheSameWhateverTheOrderOfTheirPicks() {
        assertTrue(ReviewDraftContent(listOf("A", "B"), "n").sameAs(ReviewDraftContent(listOf("B", "A"), "n")))
        assertFalse(ReviewDraftContent(listOf("A"), "n").sameAs(ReviewDraftContent(listOf("A"), "n ")))
        assertTrue(ReviewDraftContent(emptyList(), "  ").sameAs(ReviewDraftContent.EMPTY))
        assertFalse(ReviewDraftContent.EMPTY.sameAs(null))
    }
}
