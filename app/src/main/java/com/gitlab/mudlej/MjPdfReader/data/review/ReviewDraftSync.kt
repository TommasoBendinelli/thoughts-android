// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.data.review

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.annotation.VisibleForTesting
import com.gitlab.mudlej.MjPdfReader.data.sync.ExplicitSyncOrigin
import com.gitlab.mudlej.MjPdfReader.data.sync.SyncCommandCoordinator
import com.gitlab.mudlej.MjPdfReader.data.sync.ThoughtsServerSecretStore
import java.time.Instant
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The before step of the card being answered, shared live with the user's other devices through
 * the server (protocol/review-drafts.md §4), for one review screen: picks are written at once, the
 * before note [ReviewDrafts.NOTE_DELAY_MILLIS] after its last keystroke; while a card is shown and
 * the screen is resumed one changes request waits on the server, and what other devices change is
 * shown at once ([Listener]) or kept for the cards not shown ([KeptSteps]). Only when the server
 * lists [ReviewDrafts.CAPABILITY]. Nothing here blocks the review: requests run on [io], failures are
 * logged and retried at the next change or poll, and offline the review is as before.
 *
 * The rules are [ReviewDraftLedger]'s; this class runs them. Call it on the main thread (its
 * [scope]'s); the scope outlives the screen so that writes in progress still go after [close].
 */
internal class ReviewDraftSync(
    private val api: ReviewDraftsApi,
    private val cards: CardLookup,
    private val kept: KeptSteps,
    marks: ReviewDraftMarks,
    keepTags: (List<String>) -> List<String>,
    private val scope: CoroutineScope,
    private val io: CoroutineContext,
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
    private val log: (String) -> Unit = {},
    noteDelayMillis: Long = ReviewDrafts.NOTE_DELAY_MILLIS,
    private val waitSeconds: Int = ReviewDrafts.WAIT_SECONDS,
    private val sleep: suspend (Long) -> Unit = { delay(it) },
    /** A card hidden keeps the changes request open this long, so going to the next card does not drop it. */
    private val stopDelayMillis: Long = 3_000L,
) {
    /** The card shown: its before step follows the other devices' changes. */
    interface Listener {
        /** The sliders and the summary line take [content]; the note text too when [noteReplaced]. */
        fun applyShown(cardId: String, content: ReviewDraftContent, noteReplaced: Boolean)
        /** The step belongs to the later answer [basedOn] (another device recorded one this device has not synced). */
        fun raiseBasedOn(cardId: String, basedOn: Instant)
        /** The step is cleared; [answered]: the card was answered on another device. */
        fun forgetShown(cardId: String, answered: Boolean)
    }

    /** What this device has of a card the server names (IDs compare case-insensitively). Called on [io]. */
    fun interface CardLookup {
        /** This device's ID of the card and its last answer; null when the card is not here. */
        fun resolve(serverCardId: String): Pair<String, Instant?>?
    }

    /** The kept before steps of the cards not shown (ReviewBeforeDrafts). Called on the main thread. */
    interface KeptSteps {
        fun keep(cardId: String, content: ReviewDraftContent, basedOn: Instant?)
        fun forget(cardId: String)
    }

    var listener: Listener? = null

    internal val ledger = ReviewDraftLedger(marks, now, noteDelayMillis, keepTags)

    /** Whether the server lists the capability; null until it answered. */
    var enabled: Boolean? = null
        private set
    private var capabilityJob: Job? = null
    /** When asking for the capabilities last failed: a write waiting asks again only after [CAPABILITY_RETRY_MILLIS]. */
    private var capabilityFailedAt: Long? = null
    private var pollJob: Job? = null
    private var timerJob: Job? = null
    private var stopJob: Job? = null
    private var resumed = false
    private var reviewOpen = false
    private var closed = false
    private var cursor: Long? = null
    /** Cards to `GET` once the capability is known. */
    private val fetchWaiting = linkedSetOf<String>()

    val polling: Boolean get() = pollJob?.isActive == true

    /**
     * [cardId] is shown; with [hasBeforeStep] its draft is asked for and its step shared. [knownAnswer]:
     * its last answer as this device knows it; [content]: its before step here.
     */
    fun cardShown(cardId: String, knownAnswer: Instant?, content: ReviewDraftContent, hasBeforeStep: Boolean) {
        if (closed) return
        stopJob?.cancel()
        stopJob = null
        reviewOpen = true
        if (hasBeforeStep && ReviewDrafts.validCardId(cardId)) execute(ledger.show(cardId, knownAnswer, content))
        else ledger.hide()
        updatePoll()
        pump()
    }

    /** No card is shown (the review ended, or moves to the next card). */
    fun cardHidden() {
        ledger.hide()
        stopJob?.cancel()
        stopJob = scope.launch {
            delay(stopDelayMillis)
            stopJob = null
            reviewOpen = false
            updatePoll()
        }
        pump()
    }

    /** A pick ([noteEdit] false) or a keystroke in the before note of the card shown. */
    fun localChanged(cardId: String, content: ReviewDraftContent, noteEdit: Boolean) {
        if (!ReviewDrafts.validCardId(cardId)) return
        ledger.localChanged(cardId, content, noteEdit)
        pump()
    }

    /** The before note lost focus, Reveal, Next: the waiting write goes now. */
    fun flush(cardId: String) {
        ledger.flush(cardId)
        pump()
    }

    /** Next recorded [cardId]'s answer. */
    fun answered(cardId: String) {
        if (!ReviewDrafts.validCardId(cardId)) return
        ledger.answered(cardId)
        pump()
    }

    /** [cardId] was deleted. */
    fun cleared(cardId: String) {
        if (!ReviewDrafts.validCardId(cardId)) return
        ledger.cleared(cardId)
        pump()
    }

    /** The screen is resumed: the changes request opens again if a card is shown. */
    fun resume() {
        if (closed) return
        resumed = true
        updatePoll()
        pump()
    }

    /** The screen stopped: the changes request is cancelled; what waits is written now. */
    fun pause() {
        resumed = false
        updatePoll()
        ledger.flushAll()
        pump()
    }

    /** The screen is gone: no more polls or changes shown; the writes waiting go now. */
    fun close() {
        if (closed) return
        closed = true
        listener = null
        ledger.hide()
        stopJob?.cancel()
        updatePoll()
        ledger.flushAll()
        pump()
    }

    private fun wantPoll(): Boolean = !closed && resumed && reviewOpen && enabled != false

    private fun updatePoll() {
        if (wantPoll()) {
            if (pollJob?.isActive != true) pollJob = scope.launch { pollLoop() }
        } else if (pollJob != null) {
            pollJob?.cancel()
            pollJob = null
            // The request in flight is blocking: end it so the loop stops at once.
            scope.launch(io) { runCatching { api.abortChanges() } }
        }
    }

    /** Sends what is due and sets the timer for what waits (a note being typed). */
    private fun pump() {
        if (enabled != true) {
            if (enabled == null && (ledger.hasPending || fetchWaiting.isNotEmpty())) checkCapability()
            return
        }
        execute(ledger.due())
        timerJob?.cancel()
        timerJob = null
        val at = ledger.nextDueAt() ?: return
        timerJob = scope.launch {
            delay((at - now()).coerceAtLeast(0))
            timerJob = null
            pump()
        }
    }

    private fun checkCapability() {
        if (closed || capabilityJob?.isActive == true) return
        // Offline, every keystroke would ask again; the poll asks on its own, with its back-off.
        capabilityFailedAt?.let { if (now() - it < CAPABILITY_RETRY_MILLIS) return }
        capabilityJob = scope.launch {
            withContext(io) { runCatching { api.capabilities() } }
                .onSuccess { capabilitiesKnown(ReviewDrafts.CAPABILITY in it) }
                .onFailure { error ->
                    if (error is ReviewDraftsNotConfiguredException) capabilitiesKnown(false)
                    else {
                        capabilityFailedAt = now()
                        log("review-drafts capabilities unavailable: ${error.javaClass.simpleName}")
                    }
                }
        }
    }

    private fun capabilitiesKnown(on: Boolean) {
        capabilityFailedAt = null
        if (enabled == on) return
        enabled = on
        log(if (on) "review-drafts on" else "review-drafts off: the server does not list ${ReviewDrafts.CAPABILITY}")
        val waiting = fetchWaiting.toList()
        fetchWaiting.clear()
        if (on) waiting.forEach(::fetch)
        updatePoll()
        pump()
    }

    private suspend fun pollLoop() {
        var backoff = 0L
        while (wantPoll()) {
            try {
                if (enabled == null) {
                    val capabilities = withContext(io) { api.capabilities() }
                    capabilitiesKnown(ReviewDrafts.CAPABILITY in capabilities)
                    if (enabled != true) break
                }
                ledger.retryFailed()
                pump()
                val started = now()
                val after = cursor
                val page = withContext(io) { api.changes(after, waitSeconds) }
                val incoming = withContext(io) {
                    page.changes.map { record ->
                        val here = runCatching { cards.resolve(record.cardId) }.getOrNull()
                        ReviewDraftLedger.Incoming(record, here?.first, here?.second)
                    }
                }
                if (after != null && page.cursor < after) {
                    // A server restored from an older copy, or a cursor older than its tombstones:
                    // this answer lists the current drafts again, under lower sequences.
                    log("review-drafts cursor went back from $after to ${page.cursor}")
                    ledger.resetSequences()
                }
                cursor = page.cursor
                execute(ledger.received(incoming))
                pump()
                backoff = 0L
                if (page.more) continue
                if (page.changes.isEmpty() && now() - started < MIN_EMPTY_CYCLE_MILLIS && wantPoll()) {
                    // A server that does not hold the request must not turn the loop into a busy poll.
                    sleep(MIN_EMPTY_CYCLE_MILLIS)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: ReviewDraftsNotConfiguredException) {
                capabilitiesKnown(false)
                break
            } catch (error: Exception) {
                if (!wantPoll()) break
                backoff = if (backoff <= 0) 2_000L else minOf(backoff * 2, 60_000L)
                log("review-drafts changes error ${error.javaClass.simpleName}; retry in ${backoff / 1000} s")
                sleep(backoff)
            }
        }
    }

    private fun fetch(cardId: String) {
        if (enabled != true) {
            if (enabled == null) {
                fetchWaiting += cardId
                checkCapability()
            }
            return
        }
        scope.launch {
            withContext(io) { runCatching { api.get(cardId) } }
                .onSuccess { record ->
                    execute(ledger.fetched(cardId, record))
                    pump()
                }
                .onFailure { log("review-drafts get failed: ${it.javaClass.simpleName}") }
        }
    }

    private fun send(cardId: String, op: ReviewDraftLedger.Op) {
        scope.launch {
            val result = withContext(io) {
                runCatching {
                    when (op) {
                        is ReviewDraftLedger.Op.Put -> api.put(cardId, op.content, op.basedOn)
                        is ReviewDraftLedger.Op.Delete -> api.delete(cardId, op.reason)
                    }
                }
            }
            result.onSuccess { record -> execute(ledger.sent(cardId, op, record)) }
                .onFailure { error ->
                    val permanent = (error as? ReviewDraftsHttpException)?.permanent == true
                    log("review-drafts write failed ${error.javaClass.simpleName}" + if (permanent) " (refused)" else "; retried later")
                    execute(ledger.failed(cardId, op, permanent))
                }
            pump()
        }
    }

    private fun execute(effects: List<ReviewDraftLedger.Effect>) {
        effects.forEach { effect ->
            when (effect) {
                is ReviewDraftLedger.Effect.Send -> send(effect.cardId, effect.op)
                is ReviewDraftLedger.Effect.Fetch -> fetch(effect.cardId)
                is ReviewDraftLedger.Effect.ApplyShown -> listener?.applyShown(effect.cardId, effect.content, effect.noteReplaced)
                is ReviewDraftLedger.Effect.RaiseBasedOn -> listener?.raiseBasedOn(effect.cardId, effect.basedOn)
                is ReviewDraftLedger.Effect.ForgetShown -> listener?.forgetShown(effect.cardId, effect.answered)
                    ?: kept.forget(effect.cardId)
                is ReviewDraftLedger.Effect.KeepOther -> kept.keep(effect.cardId, effect.content, effect.basedOn)
                is ReviewDraftLedger.Effect.ForgetOther -> kept.forget(effect.cardId)
            }
        }
    }

    companion object {
        const val TAG = "ThoughtsReviewDrafts"
        private const val MIN_EMPTY_CYCLE_MILLIS = 1_000L
        private const val CAPABILITY_RETRY_MILLIS = 30_000L
        private const val MARKS_PREFERENCES = "review_draft_sync"

        /** Replaces the server client in instrumented tests. */
        @VisibleForTesting
        @Volatile
        var apiOverride: ReviewDraftsApi? = null

        /** Work that outlives a screen: the Sync after an answer given on another device. */
        private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        private var syncJob: Job? = null

        fun create(
            context: Context,
            cards: CardLookup,
            kept: KeptSteps,
            keepTags: (List<String>) -> List<String>,
        ): ReviewDraftSync {
            val app = context.applicationContext
            val secrets = ThoughtsServerSecretStore(app)
            val api = apiOverride ?: ReviewDraftsClient({ secrets.config() }, log = { Log.i(TAG, it) })
            return ReviewDraftSync(
                api, cards, kept,
                PreferenceReviewDraftMarks(app.getSharedPreferences(MARKS_PREFERENCES, Context.MODE_PRIVATE)),
                keepTags,
                scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
                io = Dispatchers.IO,
                log = { Log.i(TAG, it) },
            )
        }

        /**
         * Starts a Sync [ReviewDrafts.SYNC_AFTER_ANSWERED_MILLIS] from now, so the answer another
         * device records reaches the server first (§4.2); one Sync for answers heard meanwhile.
         */
        fun startSyncSoon(context: Context) {
            val app = context.applicationContext
            if (syncJob?.isActive == true) return
            syncJob = appScope.launch {
                delay(ReviewDrafts.SYNC_AFTER_ANSWERED_MILLIS)
                withContext(Dispatchers.IO) {
                    runCatching { SyncCommandCoordinator(app).start(target = null, origin = ExplicitSyncOrigin.BACKGROUND_COMMAND) }
                }.onSuccess { Log.i(TAG, "Sync after an answer on another device: accepted=${it.accepted} reused=${it.reused} ${it.errorCode.orEmpty()}") }
                    .onFailure { Log.w(TAG, "Sync after an answer on another device was not started: ${it.javaClass.simpleName}") }
            }
        }
    }
}

/**
 * [ReviewDraftMarks] in [preferences], kept across restarts; at most [limit] cards (the oldest
 * marks go first: a card whose before step was left for good).
 */
internal class PreferenceReviewDraftMarks(
    private val preferences: SharedPreferences,
    private val limit: Int = 500,
    private val clock: () -> Long = System::currentTimeMillis,
) : ReviewDraftMarks {
    override fun get(key: String): ReviewDraftMarks.Mark? {
        val name = preferences.getString(key, null)?.substringBefore(':') ?: return null
        return ReviewDraftMarks.Mark.entries.firstOrNull { it.name.lowercase() == name }
    }

    override fun set(key: String, mark: ReviewDraftMarks.Mark?) {
        if (mark == null) {
            if (preferences.contains(key)) preferences.edit().remove(key).apply()
            return
        }
        // A keystroke marks the card again: nothing to write when it is marked so already.
        if (get(key) == mark) return
        val editor = preferences.edit().putString(key, "${mark.name.lowercase()}:${clock()}")
        val all = preferences.all
        if (!all.containsKey(key) && all.size >= limit) {
            all.entries.sortedBy { (it.value as? String)?.substringAfter(':')?.toLongOrNull() ?: 0L }
                .take(all.size - limit + 1)
                .forEach { editor.remove(it.key) }
        }
        editor.apply()
    }
}
