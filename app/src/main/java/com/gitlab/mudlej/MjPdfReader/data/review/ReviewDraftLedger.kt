// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.data.review

import java.time.Instant

/**
 * What this device knows, per card, of the card's draft on the server, kept across restarts: a
 * before step changed here and not written yet ([Mark.UNSENT]: on a card shown again it stays and
 * is written, §4.2), or one the server had from this device or gave it ([Mark.WRITTEN]: gone from
 * the server later, it was deleted on another device). Keys are [ReviewDrafts.key]s.
 */
interface ReviewDraftMarks {
    enum class Mark { UNSENT, WRITTEN }

    fun get(key: String): Mark?
    fun set(key: String, mark: Mark?)
}

class MemoryReviewDraftMarks : ReviewDraftMarks {
    val marks = linkedMapOf<String, ReviewDraftMarks.Mark>()
    override fun get(key: String): ReviewDraftMarks.Mark? = marks[key]
    override fun set(key: String, mark: ReviewDraftMarks.Mark?) {
        if (mark == null) marks.remove(key) else marks[key] = mark
    }
}

/**
 * The rules of protocol/review-drafts.md §4 for one review, without threads, network or views: it
 * is told what happens (a card shown, a pick, a keystroke in the before note, a server answer) and
 * answers what to do ([Effect]s: requests to send, changes to show). Writes per card go one at a
 * time with the newest content (§4.1); a before note waits [noteDelayMillis] after its last
 * keystroke. [keepTags] keeps the tags that are steps of the groups asked before the answer here.
 * Call it from one thread.
 */
internal class ReviewDraftLedger(
    private val marks: ReviewDraftMarks,
    private val now: () -> Long,
    private val noteDelayMillis: Long = ReviewDrafts.NOTE_DELAY_MILLIS,
    private val keepTags: (List<String>) -> List<String> = { it },
) {
    sealed interface Op {
        /** [noteEdit]: it carries a before-note edit; [pick]: it carries a pick (sent at once). */
        data class Put(
            val content: ReviewDraftContent,
            val basedOn: Instant?,
            val noteEdit: Boolean = false,
            val pick: Boolean = true,
        ) : Op

        data class Delete(val reason: String) : Op
    }

    sealed interface Effect {
        /** Send [op] for [cardId]; answer with [sent] or [failed]. */
        data class Send(val cardId: String, val op: Op) : Effect
        /** `GET` the card's draft; answer with [fetched]. */
        data class Fetch(val cardId: String) : Effect
        /** The card shown takes [content]: sliders and summary; the note text only when [noteReplaced]. */
        data class ApplyShown(val cardId: String, val content: ReviewDraftContent, val noteReplaced: Boolean) : Effect
        /** The card shown's step belongs to the later answer [basedOn] another device knows of. */
        data class RaiseBasedOn(val cardId: String, val basedOn: Instant) : Effect
        /** The card shown loses its before step; [answered]: on another device, so a Sync follows. */
        data class ForgetShown(val cardId: String, val answered: Boolean) : Effect
        /** Another card's kept before step becomes [content], for the answer after [basedOn]. */
        data class KeepOther(val cardId: String, val content: ReviewDraftContent, val basedOn: Instant?) : Effect
        /** Another card's kept before step is gone. */
        data class ForgetOther(val cardId: String) : Effect
    }

    /**
     * A change from the server with what this device knows of its card: its own ID for it (null:
     * the card is not on this device yet) and the card's last answer.
     */
    data class Incoming(val record: ReviewDraftRecord, val phoneCardId: String?, val knownAnswer: Instant?)

    /**
     * [basedOn]: the card's last answer as this device knows it, raised to a later one when a draft
     * of another device shows that one (§4.3): the step written and the answer drafts are compared to.
     */
    private class Shown(val cardId: String, val known: Instant?, var basedOn: Instant?, var local: ReviewDraftContent) {
        val key = ReviewDrafts.key(cardId)
    }

    private class Outbox(val cardId: String) {
        var pending: Op? = null
        /** When [pending] goes; [NEVER] for a failed write, retried at the next change or poll. */
        var dueAt: Long = NEVER
        var inFlight: Op? = null
        /** A change of the card from another device that came while a write was in flight. */
        var held: Incoming? = null
        val idle: Boolean get() = pending == null && inFlight == null && held == null
    }

    private var shown: Shown? = null
    private val outboxes = HashMap<String, Outbox>()
    /** The highest sequence seen per card: an older answer (a slow GET) never undoes a newer one. */
    private val sequences = HashMap<String, Long>()

    val shownCardId: String? get() = shown?.cardId

    /**
     * [cardId] is shown with a before step: [knownAnswer] is its last answer as this device knows
     * it, [local] its before step here. Asks for its draft (§4.2), unless it was shown already.
     */
    fun show(cardId: String, knownAnswer: Instant?, local: ReviewDraftContent): List<Effect> {
        val current = shown
        if (current != null && current.key == ReviewDrafts.key(cardId)) {
            current.local = local
            return emptyList()
        }
        shown = Shown(cardId, knownAnswer, knownAnswer, local)
        return listOf(Effect.Fetch(cardId))
    }

    /** No card with a before step is shown: changes only update kept steps. Writes in progress go on. */
    fun hide() {
        shown = null
    }

    /**
     * The before step of the card shown changed here: a pick goes at once, a note edit
     * [noteDelayMillis] after the last keystroke; either way with the newest content (§4.1).
     */
    fun localChanged(cardId: String, content: ReviewDraftContent, noteEdit: Boolean) {
        val s = shown?.takeIf { it.key == ReviewDrafts.key(cardId) } ?: return
        s.local = content
        val box = outbox(s.cardId)
        val previous = box.pending as? Op.Put
        val pick = !noteEdit || previous?.pick == true
        box.pending = Op.Put(content, s.basedOn, noteEdit = noteEdit || previous?.noteEdit == true, pick = pick)
        box.dueAt = if (pick) minOf(box.dueAt, now()) else now() + noteDelayMillis
        marks.set(s.key, ReviewDraftMarks.Mark.UNSENT)
    }

    /** The note lost focus, Reveal, Next, the screen left: what waits for [cardId] goes now. */
    fun flush(cardId: String) {
        val box = outboxes[ReviewDrafts.key(cardId)] ?: return
        if (box.pending != null) box.dueAt = minOf(box.dueAt, now())
    }

    fun flushAll() {
        val t = now()
        outboxes.values.forEach { if (it.pending != null) it.dueAt = minOf(it.dueAt, t) }
    }

    /** Next recorded the card's answer: its draft is deleted with reason "answered" (§4.1). */
    fun answered(cardId: String) = delete(cardId, ReviewDrafts.REASON_ANSWERED)

    /** The card was deleted: its draft goes, "cleared". */
    fun cleared(cardId: String) = delete(cardId, ReviewDrafts.REASON_CLEARED)

    private fun delete(cardId: String, reason: String) {
        val key = ReviewDrafts.key(cardId)
        val box = outbox(cardId)
        box.pending = Op.Delete(reason)
        box.dueAt = now()
        box.held = null
        marks.set(key, null)
        if (shown?.key == key) shown = null
    }

    /** The writes due now, one per card and none for a card with one in flight; each is in flight from now on. */
    fun due(): List<Effect> {
        val t = now()
        return outboxes.values.filter { it.pending != null && it.inFlight == null && it.dueAt <= t }.map { box ->
            val op = checkNotNull(box.pending)
            box.inFlight = op
            box.pending = null
            box.dueAt = NEVER
            Effect.Send(box.cardId, op)
        }
    }

    /** When the next write is due (for a timer); null when none waits for a time. */
    fun nextDueAt(): Long? =
        outboxes.values.filter { it.pending != null && it.inFlight == null && it.dueAt != NEVER }.minOfOrNull { it.dueAt }

    val hasPending: Boolean get() = outboxes.values.any { it.pending != null }

    /** A poll came round: failed writes are tried again (§4: "retried at the next change or poll"). */
    fun retryFailed() {
        val t = now()
        outboxes.values.forEach { if (it.pending != null && it.dueAt == NEVER) it.dueAt = t }
    }

    /** The server's IDs restarted lower (a server restored from an older copy): forget the sequences seen. */
    fun resetSequences() = sequences.clear()

    /** The server stored [op] for [cardId] and answered [record]. */
    fun sent(cardId: String, op: Op, record: ReviewDraftRecord): List<Effect> {
        val key = ReviewDrafts.key(cardId)
        val box = outboxes[key] ?: return emptyList()
        box.inFlight = null
        sequences[key] = maxOf(sequences[key] ?: 0L, record.sequence)
        if (box.pending == null) {
            val written = op is Op.Put && !op.content.empty && !record.deleted
            marks.set(key, if (written) ReviewDraftMarks.Mark.WRITTEN else null)
        }
        val effects = mutableListOf<Effect>()
        box.held?.let { held ->
            box.held = null
            if (held.record.sequence > record.sequence) effects += receive(held)
            else if (held.record.answered && op is Op.Put) {
                // The last write wins, but not over an answer: the step is done with, and the draft
                // this write brought back goes again.
                box.pending = Op.Delete(ReviewDrafts.REASON_ANSWERED)
                box.dueAt = now()
                effects += dispatch(held)
            }
            // Otherwise a change made before this write is overtaken by it.
        }
        if (box.idle) outboxes.remove(key)
        return effects
    }

    /** [op] for [cardId] failed; [permanent]: the server refused it, a retry cannot succeed. */
    fun failed(cardId: String, op: Op, permanent: Boolean): List<Effect> {
        val key = ReviewDrafts.key(cardId)
        val box = outboxes[key] ?: return emptyList()
        box.inFlight = null
        if (!permanent && box.pending == null) {
            box.pending = op
            box.dueAt = NEVER
        }
        val effects = mutableListOf<Effect>()
        box.held?.let { held ->
            box.held = null
            effects += receive(held)
        }
        if (box.idle) outboxes.remove(key)
        return effects
    }

    /** The draft of [cardId] as `GET` answered it, null for none (§4.2: adopted or not when the card is shown). */
    fun fetched(cardId: String, record: ReviewDraftRecord?): List<Effect> {
        val s = shown?.takeIf { it.key == ReviewDrafts.key(cardId) } ?: return emptyList()
        val box = outboxes[s.key]
        if (record != null && record.sequence <= (sequences[s.key] ?: 0L)) return emptyList()
        if (box?.inFlight != null) {
            if (record != null && !record.fromThisDevice) hold(box, Incoming(record, s.cardId, s.known))
            return emptyList()
        }
        record?.let { sequences[s.key] = it.sequence }
        val unsent = box?.pending != null || marks.get(s.key) == ReviewDraftMarks.Mark.UNSENT
        if (record == null || record.deleted) {
            if (s.local.empty) {
                if (!unsent) marks.set(s.key, null)
                return emptyList()
            }
            if (!unsent && marks.get(s.key) == ReviewDraftMarks.Mark.WRITTEN) {
                // The server had it and has it no longer: it was cleared or answered on another device.
                marks.set(s.key, null)
                s.local = ReviewDraftContent.EMPTY
                return listOf(Effect.ForgetShown(s.cardId, answered = false))
            }
            // Never written (begun offline, or before drafts were shared): the other devices get it now.
            writeOwnOrDelete(s)
            return emptyList()
        }
        if (record.fromThisDevice) {
            if (record.content.sameAs(s.local)) {
                if (!unsent) marks.set(s.key, ReviewDraftMarks.Mark.WRITTEN)
            } else writeOwnOrDelete(s)
            return emptyList()
        }
        val basis = ReviewDrafts.basis(record.basedOnAnswerAt, s.basedOn)
        // §4.3: a draft of an answer already given is ignored and deleted (or replaced by this step).
        if (basis == ReviewDrafts.Basis.EARLIER) {
            writeOwnOrDelete(s)
            return emptyList()
        }
        val remote = ReviewDraftContent(keepTags(record.content.tags), record.content.note)
        if (remote.empty) {
            if (unsent && !s.local.empty) writeOwnOrDelete(s)
            return emptyList()
        }
        if (basis == ReviewDrafts.Basis.SAME) {
            if (remote.sameAs(s.local)) {
                if (!unsent) marks.set(s.key, ReviewDraftMarks.Mark.WRITTEN)
                return emptyList()
            }
            // Changed here since its last write: this device's newer step stays and is written.
            if (unsent) {
                writeOwnOrDelete(s)
                return emptyList()
            }
        }
        // A step this device does not have yet; based on a later answer, it replaces even an unsent one
        // (that one belongs to the answer given since).
        return applyRemote(s, record, remote)
    }

    /** Changes from the feed, oldest first (§4.2). */
    fun received(changes: List<Incoming>): List<Effect> = changes.flatMap(::receive)

    private fun receive(incoming: Incoming): List<Effect> {
        val record = incoming.record
        val key = record.cardId
        if (record.sequence <= (sequences[key] ?: 0L)) return emptyList()
        val box = outboxes[key]
        if (box?.inFlight != null && !record.fromThisDevice) {
            hold(box, incoming)
            return emptyList()
        }
        sequences[key] = record.sequence
        // Echo suppression: this device's own write, already applied here.
        if (record.fromThisDevice) return emptyList()
        return dispatch(incoming)
    }

    private fun dispatch(incoming: Incoming): List<Effect> {
        val s = shown?.takeIf { it.key == incoming.record.cardId }
        return if (s != null) receiveShown(s, incoming.record) else receiveOther(incoming)
    }

    private fun receiveShown(s: Shown, record: ReviewDraftRecord): List<Effect> {
        val box = outboxes[s.key]
        if (record.answered) {
            // Answered on another device: this step is done with; the Sync brings the answer.
            if (box?.pending is Op.Put) cancelPending(box)
            marks.set(s.key, null)
            s.local = ReviewDraftContent.EMPTY
            if (box?.idle == true) outboxes.remove(s.key)
            return listOf(Effect.ForgetShown(s.cardId, answered = true))
        }
        val basis = if (record.deleted) ReviewDrafts.Basis.SAME else ReviewDrafts.basis(record.basedOnAnswerAt, s.basedOn)
        if (basis == ReviewDrafts.Basis.EARLIER) {
            writeOwnOrDelete(s)
            return emptyList()
        }
        // A tombstone "cleared" clears the step: an empty draft.
        return applyRemote(s, record, ReviewDraftContent(keepTags(record.content.tags), record.content.note))
    }

    /**
     * The card shown takes [remote]: the sliders move; the note is replaced unless a note edit made
     * here is not written yet, which keeps its text and is then written with the new picks (the last
     * write wins).
     */
    private fun applyRemote(s: Shown, record: ReviewDraftRecord, remote: ReviewDraftContent): List<Effect> {
        val effects = mutableListOf<Effect>()
        val box = outboxes[s.key]
        val typing = (box?.pending as? Op.Put)?.noteEdit == true
        val content = if (typing) remote.copy(note = s.local.note) else remote
        if (!content.sameAs(s.local)) effects += Effect.ApplyShown(s.cardId, content, noteReplaced = !typing)
        s.local = content
        val basedOn = record.basedOnAnswerAt
        if (!record.deleted && basedOn != null && ReviewDrafts.basis(basedOn, s.basedOn) == ReviewDrafts.Basis.LATER) {
            s.basedOn = basedOn
            effects += Effect.RaiseBasedOn(s.cardId, basedOn)
        }
        if (typing) {
            val waiting = checkNotNull(box)
            waiting.pending = (waiting.pending as Op.Put).copy(content = content, basedOn = s.basedOn)
        } else {
            if (box?.pending is Op.Put) cancelPending(box)
            marks.set(s.key, if (content.empty) null else ReviewDraftMarks.Mark.WRITTEN)
            if (box?.idle == true) outboxes.remove(s.key)
        }
        return effects
    }

    private fun receiveOther(incoming: Incoming): List<Effect> {
        val record = incoming.record
        val cardId = incoming.phoneCardId ?: return emptyList()
        val key = record.cardId
        val box = outboxes[key]
        val unsent = box?.pending != null || marks.get(key) == ReviewDraftMarks.Mark.UNSENT
        if (record.deleted) {
            // Answered elsewhere: the kept step is done with. Cleared: so here, unless this device
            // changed it since (then it is written when the card is shown again).
            if (!record.answered && unsent) return emptyList()
            if (box?.pending is Op.Put) cancelPending(box)
            marks.set(key, null)
            if (box?.idle == true) outboxes.remove(key)
            return listOf(Effect.ForgetOther(cardId))
        }
        if (unsent) return emptyList()
        val basis = ReviewDrafts.basis(record.basedOnAnswerAt, incoming.knownAnswer)
        if (basis == ReviewDrafts.Basis.EARLIER) {
            outbox(cardId).apply {
                pending = Op.Delete(ReviewDrafts.REASON_CLEARED)
                dueAt = now()
            }
            return emptyList()
        }
        val content = ReviewDraftContent(keepTags(record.content.tags), record.content.note)
        if (content.empty) return emptyList()
        marks.set(key, ReviewDraftMarks.Mark.WRITTEN)
        val basedOn = if (basis == ReviewDrafts.Basis.SAME) incoming.knownAnswer else record.basedOnAnswerAt
        return listOf(Effect.KeepOther(cardId, content, basedOn))
    }

    /** This device's step of the card shown goes to the server (replacing a draft it overrules), or is deleted there when empty. */
    private fun writeOwnOrDelete(s: Shown) {
        val box = outbox(s.cardId)
        // A write already waiting carries this step.
        if (box.pending is Op.Put) {
            box.dueAt = minOf(box.dueAt, now())
            return
        }
        if (s.local.empty) {
            box.pending = Op.Delete(ReviewDrafts.REASON_CLEARED)
            marks.set(s.key, null)
        } else {
            box.pending = Op.Put(s.local, s.basedOn)
            marks.set(s.key, ReviewDraftMarks.Mark.UNSENT)
        }
        box.dueAt = now()
    }

    private fun hold(box: Outbox, incoming: Incoming) {
        val held = box.held
        if (held == null || held.record.sequence < incoming.record.sequence) box.held = incoming
    }

    private fun cancelPending(box: Outbox) {
        box.pending = null
        box.dueAt = NEVER
    }

    private fun outbox(cardId: String): Outbox = outboxes.getOrPut(ReviewDrafts.key(cardId)) { Outbox(cardId) }

    private companion object {
        const val NEVER = Long.MAX_VALUE
    }
}
