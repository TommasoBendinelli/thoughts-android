// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.data.review

import com.gitlab.mudlej.MjPdfReader.data.review.ReviewDraftLedger.Effect
import com.gitlab.mudlej.MjPdfReader.data.review.ReviewDraftLedger.Incoming
import com.gitlab.mudlej.MjPdfReader.data.review.ReviewDraftLedger.Op
import com.gitlab.mudlej.MjPdfReader.data.review.ReviewDraftMarks.Mark
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * protocol/review-drafts.md §4 on the phone (22 Nov 2026: the Mac showed the card with an empty
 * before step while the phone had "Before: Unsure · OK · Glasses — <note>"): what is written when,
 * what another device's draft does to the card shown and to the others.
 */
class ReviewDraftLedgerTest {
    private var clock = 0L
    private val marks = MemoryReviewDraftMarks()
    private val ledger = ReviewDraftLedger(marks, { clock })
    private val card = "6f1c2d3e-0000-4000-8000-000000000001"
    private val other = "6f1c2d3e-0000-4000-8000-000000000002"
    private val answer = Instant.parse("2026-10-04T08:12:00Z")
    private val laterAnswer = Instant.parse("2026-11-22T19:00:00Z")
    private val glasses = ReviewDraftContent(listOf("Unsure", "OK", "Glasses"), "A rough idea of the high-level stuff")
    private var sequence = 100L

    private fun record(
        content: ReviewDraftContent,
        basedOn: Instant? = answer,
        cardId: String = card,
        fromThisDevice: Boolean = false,
        seq: Long = ++sequence,
    ) = ReviewDraftRecord(cardId, content, basedOn, 1, seq, "2026-11-22T19:12:03.512Z", fromThisDevice)

    private fun tombstone(reason: String, cardId: String = card, fromThisDevice: Boolean = false, seq: Long = ++sequence) =
        ReviewDraftRecord(cardId, ReviewDraftContent.EMPTY, null, 2, seq, null, fromThisDevice, deleted = true, reason = reason)

    private fun incoming(record: ReviewDraftRecord, known: Instant? = answer) =
        Incoming(record, if (record.cardId == other) other else record.cardId, known)

    private fun sends(effects: List<Effect>) = effects.filterIsInstance<Effect.Send>()

    private fun showCard(local: ReviewDraftContent = ReviewDraftContent.EMPTY, known: Instant? = answer) {
        assertEquals(listOf(Effect.Fetch(card)), ledger.show(card, known, local))
    }

    @Test fun aPickIsWrittenAtOnceWithTheAnswerTheStepBelongsTo() {
        showCard()
        val picked = ReviewDraftContent(listOf("Unsure"), "")
        ledger.localChanged(card, picked, noteEdit = false)
        assertEquals(Mark.UNSENT, marks.get(card))
        val sent = sends(ledger.due()).single()
        assertEquals(card, sent.cardId)
        val put = sent.op as Op.Put
        assertEquals(picked, put.content)
        assertEquals(answer, put.basedOn)
        ledger.sent(card, sent.op, record(picked, fromThisDevice = true))
        assertEquals(Mark.WRITTEN, marks.get(card))
        assertTrue(ledger.due().isEmpty())
    }

    @Test fun theNoteIsWrittenOnce600MillisecondsAfterTheLastKeystroke() {
        showCard()
        listOf("A", "A r", "A rough idea").forEachIndexed { index, text ->
            clock = index * 200L
            ledger.localChanged(card, ReviewDraftContent(emptyList(), text), noteEdit = true)
            assertTrue("Nothing while typing", ledger.due().isEmpty())
        }
        assertEquals(1_000L, ledger.nextDueAt())
        clock = 999
        assertTrue(ledger.due().isEmpty())
        clock = 1_000
        val sent = sends(ledger.due()).single()
        assertEquals("A rough idea", (sent.op as Op.Put).content.note)
        assertNull(ledger.nextDueAt())
    }

    @Test fun focusLossRevealAndNextSendTheNoteAtOnce() {
        showCard()
        ledger.localChanged(card, ReviewDraftContent(emptyList(), "typed"), noteEdit = true)
        clock = 100
        ledger.flush(card)
        assertEquals("typed", (sends(ledger.due()).single().op as Op.Put).content.note)
    }

    @Test fun aPickWhileTheNoteWaitsGoesAtOnceWithTheNote() {
        showCard()
        ledger.localChanged(card, ReviewDraftContent(emptyList(), "typed"), noteEdit = true)
        clock = 50
        ledger.localChanged(card, ReviewDraftContent(listOf("Sure"), "typed"), noteEdit = false)
        // More typing does not hold the pick back.
        clock = 60
        ledger.localChanged(card, ReviewDraftContent(listOf("Sure"), "typed more"), noteEdit = true)
        assertEquals(ReviewDraftContent(listOf("Sure"), "typed more"), (sends(ledger.due()).single().op as Op.Put).content)
    }

    @Test fun oneWritePerCardAtATimeAndTheNewestContentAfterIt() {
        showCard()
        ledger.localChanged(card, ReviewDraftContent(listOf("Unsure"), ""), noteEdit = false)
        val first = sends(ledger.due()).single()
        ledger.localChanged(card, ReviewDraftContent(listOf("Unsure", "OK"), ""), noteEdit = false)
        ledger.localChanged(card, ReviewDraftContent(listOf("Unsure", "OK", "Glasses"), ""), noteEdit = false)
        assertTrue("Nothing while the first is in flight", ledger.due().isEmpty())
        ledger.sent(card, first.op, record(ReviewDraftContent(listOf("Unsure"), ""), fromThisDevice = true))
        assertEquals("Still changed since that write", Mark.UNSENT, marks.get(card))
        val second = sends(ledger.due()).single()
        assertEquals(listOf("Unsure", "OK", "Glasses"), (second.op as Op.Put).content.tags)
    }

    @Test fun theEchoOfThisDevicesWriteChangesNothing() {
        showCard(glasses)
        ledger.localChanged(card, glasses, noteEdit = false)
        val write = sends(ledger.due()).single()
        val echo = record(glasses.copy(note = "an older text"), fromThisDevice = true)
        assertTrue(ledger.received(listOf(incoming(echo))).isEmpty())
        ledger.sent(card, write.op, record(glasses, fromThisDevice = true))
        assertTrue(ledger.received(listOf(incoming(record(glasses.copy(tags = listOf("Sure")), fromThisDevice = true)))).isEmpty())
    }

    @Test fun anotherDevicesPickOfTheCardShownMovesTheSlidersAndReplacesTheNote() {
        showCard(ReviewDraftContent(listOf("Unsure"), "mine"))
        val effects = ledger.received(listOf(incoming(record(glasses))))
        assertEquals(listOf(Effect.ApplyShown(card, glasses, noteReplaced = true)), effects)
        assertEquals(Mark.WRITTEN, marks.get(card))
        // The same again (another feed answer, a slow GET) does nothing.
        assertTrue(ledger.received(listOf(incoming(record(glasses)))).isEmpty())
        assertTrue(ledger.due().isEmpty())
    }

    @Test fun whileANoteEditIsNotWrittenThePicksMoveAndTheTypedNoteStays() {
        showCard()
        ledger.localChanged(card, ReviewDraftContent(listOf("Unsure"), "I am typing"), noteEdit = true)
        val effects = ledger.received(listOf(incoming(record(ReviewDraftContent(listOf("Sure", "OK"), "the Mac's note")))))
        assertEquals(listOf(Effect.ApplyShown(card, ReviewDraftContent(listOf("Sure", "OK"), "I am typing"), noteReplaced = false)), effects)
        // Then the edit is written with the new picks: the last write wins.
        clock = 600
        val sent = sends(ledger.due()).single().op as Op.Put
        assertEquals(ReviewDraftContent(listOf("Sure", "OK"), "I am typing"), sent.content)
    }

    @Test fun aChangeThatCameWhileAWriteWasInFlightIsOvertakenByIt() {
        showCard()
        ledger.localChanged(card, ReviewDraftContent(listOf("Unsure"), ""), noteEdit = false)
        val write = sends(ledger.due()).single()
        assertTrue(ledger.received(listOf(incoming(record(glasses, seq = 5)))).isEmpty())
        // The server stored this write after that change.
        assertTrue(ledger.sent(card, write.op, record(ReviewDraftContent(listOf("Unsure"), ""), fromThisDevice = true, seq = 6)).isEmpty())
    }

    @Test fun aChangeMadeAfterTheWriteInFlightIsAppliedWhenItIsAnswered() {
        showCard()
        ledger.localChanged(card, ReviewDraftContent(listOf("Unsure"), ""), noteEdit = false)
        val write = sends(ledger.due()).single()
        assertTrue(ledger.received(listOf(incoming(record(glasses, seq = 7)))).isEmpty())
        val effects = ledger.sent(card, write.op, record(ReviewDraftContent(listOf("Unsure"), ""), fromThisDevice = true, seq = 6))
        assertEquals(listOf(Effect.ApplyShown(card, glasses, noteReplaced = true)), effects)
    }

    @Test fun anOlderAnswerNeverUndoesANewerOne() {
        showCard()
        ledger.received(listOf(incoming(record(glasses, seq = 7))))
        assertTrue(ledger.fetched(card, record(ReviewDraftContent(listOf("Sure"), ""), seq = 5)).isEmpty())
    }

    @Test fun aShownCardTakesADraftItDoesNotHave() {
        showCard()
        val effects = ledger.fetched(card, record(glasses))
        assertEquals(listOf(Effect.ApplyShown(card, glasses, noteReplaced = true)), effects)
        assertEquals(Mark.WRITTEN, marks.get(card))
        assertTrue(ledger.due().isEmpty())
    }

    @Test fun aStepChangedHereSinceItsLastWriteStaysAndIsWritten() {
        // Picked offline in an earlier review: marked, the content kept by ReviewBeforeDrafts.
        marks.set(card, Mark.UNSENT)
        val mine = ReviewDraftContent(listOf("Sure"), "offline")
        showCard(mine)
        assertTrue(ledger.fetched(card, record(glasses)).isEmpty())
        val sent = sends(ledger.due()).single().op as Op.Put
        assertEquals(mine, sent.content)
        assertEquals(answer, sent.basedOn)
    }

    @Test fun aDraftOfALaterAnswerIsAppliedAndTheStepBelongsToThatAnswerFromThen() {
        marks.set(card, Mark.UNSENT)
        showCard(ReviewDraftContent(listOf("Sure"), "for the answer given since"))
        val effects = ledger.fetched(card, record(glasses, basedOn = laterAnswer))
        assertEquals(listOf(Effect.ApplyShown(card, glasses, noteReplaced = true), Effect.RaiseBasedOn(card, laterAnswer)), effects)
        assertTrue(ledger.due().isEmpty())
        ledger.localChanged(card, glasses.copy(tags = listOf("Sure")), noteEdit = false)
        assertEquals(laterAnswer, (sends(ledger.due()).single().op as Op.Put).basedOn)
    }

    @Test fun aDraftOfAnAnswerAlreadyGivenIsIgnoredAndDeleted() {
        showCard(known = laterAnswer)
        assertTrue(ledger.fetched(card, record(glasses, basedOn = answer)).isEmpty())
        assertEquals(Op.Delete(ReviewDrafts.REASON_CLEARED), sends(ledger.due()).single().op)
    }

    @Test fun aStaleDraftIsReplacedByTheStepOfTheShownCard() {
        val mine = ReviewDraftContent(listOf("Sure"), "")
        showCard(mine, known = laterAnswer)
        assertTrue(ledger.received(listOf(incoming(record(glasses, basedOn = answer), known = laterAnswer))).isEmpty())
        val sent = sends(ledger.due()).single().op as Op.Put
        assertEquals(mine, sent.content)
        assertEquals(laterAnswer, sent.basedOn)
    }

    @Test fun aStepNeverWrittenIsWrittenWhenTheServerHasNone() {
        val mine = ReviewDraftContent(listOf("Sure"), "")
        showCard(mine)
        assertTrue(ledger.fetched(card, null).isEmpty())
        assertEquals(mine, (sends(ledger.due()).single().op as Op.Put).content)
    }

    @Test fun aStepWrittenBeforeAndGoneFromTheServerWasClearedElsewhere() {
        marks.set(card, Mark.WRITTEN)
        showCard(glasses)
        assertEquals(listOf(Effect.ForgetShown(card, answered = false)), ledger.fetched(card, null))
        assertNull(marks.get(card))
        assertTrue(ledger.due().isEmpty())
    }

    @Test fun anAnswerOnAnotherDeviceForgetsTheStepOfTheCardShown() {
        showCard(glasses)
        ledger.localChanged(card, glasses.copy(note = "still typing"), noteEdit = true)
        assertEquals(listOf(Effect.ForgetShown(card, answered = true)),
            ledger.received(listOf(incoming(tombstone(ReviewDrafts.REASON_ANSWERED)))))
        clock = 10_000
        assertTrue("The note edit is not written after the answer", ledger.due().isEmpty())
        assertNull(marks.get(card))
    }

    @Test fun aStepClearedOnAnotherDeviceIsClearedHere() {
        showCard(glasses)
        assertEquals(listOf(Effect.ApplyShown(card, ReviewDraftContent.EMPTY, noteReplaced = true)),
            ledger.received(listOf(incoming(tombstone(ReviewDrafts.REASON_CLEARED)))))
        assertNull(marks.get(card))
    }

    @Test fun anAnswerThatAWriteHereOvertookStillEndsTheStep() {
        showCard()
        ledger.localChanged(card, glasses, noteEdit = false)
        val write = sends(ledger.due()).single()
        ledger.received(listOf(incoming(tombstone(ReviewDrafts.REASON_ANSWERED, seq = 5))))
        val effects = ledger.sent(card, write.op, record(glasses, fromThisDevice = true, seq = 6))
        assertEquals(listOf(Effect.ForgetShown(card, answered = true)), effects)
        // The draft this write brought back goes again.
        assertEquals(Op.Delete(ReviewDrafts.REASON_ANSWERED), sends(ledger.due()).single().op)
    }

    @Test fun changesOfOtherCardsUpdateTheirKeptSteps() {
        showCard()
        val effects = ledger.received(listOf(
            incoming(record(glasses, cardId = other)),
            incoming(record(glasses, cardId = other, basedOn = laterAnswer)),
        ))
        assertEquals(listOf(
            // The same answer as this device knows: kept for that answer, exactly as it knows it.
            Effect.KeepOther(other, glasses, answer),
            Effect.KeepOther(other, glasses, laterAnswer),
        ), effects)
        assertEquals(listOf(Effect.ForgetOther(other)),
            ledger.received(listOf(incoming(tombstone(ReviewDrafts.REASON_ANSWERED, cardId = other)))))
        // A card this device does not have yet: its GET brings the draft when it is shown.
        assertTrue(ledger.received(listOf(Incoming(record(glasses, cardId = "unknown-card"), null, null))).isEmpty())
    }

    @Test fun anotherCardChangedHereAndNotWrittenKeepsItsStep() {
        marks.set(other, Mark.UNSENT)
        assertTrue(ledger.received(listOf(incoming(record(glasses, cardId = other)))).isEmpty())
        assertTrue(ledger.received(listOf(incoming(tombstone(ReviewDrafts.REASON_CLEARED, cardId = other)))).isEmpty())
        // An answer ends it all the same.
        assertEquals(listOf(Effect.ForgetOther(other)),
            ledger.received(listOf(incoming(tombstone(ReviewDrafts.REASON_ANSWERED, cardId = other)))))
    }

    @Test fun aStaleDraftOfAnotherCardIsDeleted() {
        assertTrue(ledger.received(listOf(incoming(record(glasses, cardId = other, basedOn = answer), known = laterAnswer))).isEmpty())
        val sent = sends(ledger.due()).single()
        assertEquals(other, sent.cardId)
        assertEquals(Op.Delete(ReviewDrafts.REASON_CLEARED), sent.op)
    }

    @Test fun nextDeletesTheDraftAsAnsweredInsteadOfTheNoteWaiting() {
        showCard()
        ledger.localChanged(card, glasses, noteEdit = true)
        ledger.answered(card)
        val sent = sends(ledger.due()).single()
        assertEquals(Op.Delete(ReviewDrafts.REASON_ANSWERED), sent.op)
        assertNull(ledger.shownCardId)
        ledger.sent(card, sent.op, tombstone(ReviewDrafts.REASON_ANSWERED, fromThisDevice = true))
        assertNull(marks.get(card))
    }

    @Test fun aFailedWriteIsTriedAgainAtTheNextPollOrChange() {
        showCard()
        ledger.localChanged(card, glasses, noteEdit = false)
        val write = sends(ledger.due()).single()
        ledger.failed(card, write.op, permanent = false)
        assertTrue("Offline: not again at once", ledger.due().isEmpty())
        assertNull(ledger.nextDueAt())
        ledger.retryFailed()
        assertEquals(write.op, sends(ledger.due()).single().op)
        ledger.failed(card, write.op, permanent = true)
        ledger.retryFailed()
        assertTrue("Refused: dropped", ledger.due().isEmpty())
    }

    @Test fun onlyTheStepsOfTheGroupsAskedBeforeAreKept() {
        val filtered = ReviewDraftLedger(marks, { clock }, keepTags = { tags -> tags.filter { it != "Glasses" } })
        filtered.show(card, answer, ReviewDraftContent.EMPTY)
        assertEquals(listOf(Effect.ApplyShown(card, glasses.copy(tags = listOf("Unsure", "OK")), noteReplaced = true)),
            filtered.fetched(card, record(glasses)))
    }
}
