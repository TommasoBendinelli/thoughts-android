// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.data.review

import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [ReviewDraftSync] with a fake server: requests go in the background, the changes request is open
 * while a card is shown and the screen resumed, other devices' changes reach the screen.
 */
class ReviewDraftSyncTest {
    private val card = "6f1c2d3e-0000-4000-8000-000000000001"
    private val answer = Instant.parse("2026-10-04T08:12:00Z")
    private val glasses = ReviewDraftContent(listOf("Unsure", "OK", "Glasses"), "A rough idea")

    private class FakeApi(val capabilities: Set<String> = setOf(ReviewDrafts.CAPABILITY)) : ReviewDraftsApi {
        val calls = CopyOnWriteArrayList<String>()
        val puts = CopyOnWriteArrayList<ReviewDraftContent>()
        val feed = LinkedBlockingQueue<ReviewDraftChanges>()
        private val sequence = AtomicLong(1_000)

        override fun capabilities(): Set<String> = capabilities.also { calls += "health" }

        override fun put(cardId: String, content: ReviewDraftContent, basedOnAnswerAt: Instant?): ReviewDraftRecord {
            calls += "put"
            puts += content
            return ReviewDraftRecord(cardId.lowercase(), content, basedOnAnswerAt, 1, sequence.incrementAndGet(), null, true)
        }

        override fun delete(cardId: String, reason: String): ReviewDraftRecord {
            calls += "delete:$reason"
            return ReviewDraftRecord(cardId.lowercase(), ReviewDraftContent.EMPTY, null, 2, sequence.incrementAndGet(), null, true,
                deleted = true, reason = reason)
        }

        override fun get(cardId: String): ReviewDraftRecord? = null.also { calls += "get" }

        override fun changes(after: Long?, wait: Int): ReviewDraftChanges {
            calls += "changes"
            return feed.poll(100, TimeUnit.MILLISECONDS) ?: ReviewDraftChanges(emptyList(), after ?: 0L, false)
        }
    }

    private class Screen : ReviewDraftSync.Listener {
        val applied = CopyOnWriteArrayList<ReviewDraftContent>()
        val forgotten = CopyOnWriteArrayList<Pair<String, Boolean>>()
        override fun applyShown(cardId: String, content: ReviewDraftContent, noteReplaced: Boolean) {
            applied += content
        }
        override fun raiseBasedOn(cardId: String, basedOn: Instant) = Unit
        override fun forgetShown(cardId: String, answered: Boolean) {
            forgotten += cardId to answered
        }
    }

    private val executor = Executors.newSingleThreadScheduledExecutor()
    private val main = executor.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + main)

    @After fun stop() {
        scope.cancel()
        executor.shutdownNow()
    }

    private fun sync(api: FakeApi, noteDelayMillis: Long = ReviewDrafts.NOTE_DELAY_MILLIS) = ReviewDraftSync(
        api,
        cards = { id -> id to answer },
        kept = object : ReviewDraftSync.KeptSteps {
            override fun keep(cardId: String, content: ReviewDraftContent, basedOn: Instant?) = Unit
            override fun forget(cardId: String) = Unit
        },
        marks = MemoryReviewDraftMarks(),
        keepTags = { it },
        scope = scope,
        io = Dispatchers.IO,
        noteDelayMillis = noteDelayMillis,
        sleep = { delay(5) },
        stopDelayMillis = 0,
    )

    private fun <T> onMain(block: () -> T): T = runBlocking(main) { block() }

    private fun await(what: String, condition: () -> Boolean) {
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!condition()) {
            if (System.nanoTime() > until) throw AssertionError("Timed out waiting for $what")
            Thread.sleep(10)
        }
    }

    private fun fromMac(content: ReviewDraftContent, sequence: Long, fromThisDevice: Boolean = false) =
        ReviewDraftChanges(listOf(ReviewDraftRecord(card, content, answer, 1, sequence, null, fromThisDevice)), sequence, false)

    @Test fun aPickReachesTheServerAndAPickOnTheMacReachesTheScreen() {
        val api = FakeApi()
        val screen = Screen()
        val sync = sync(api)
        onMain {
            sync.listener = screen
            sync.resume()
            sync.cardShown(card, answer, ReviewDraftContent.EMPTY, hasBeforeStep = true)
        }
        await("the card's draft is asked for") { "get" in api.calls }
        await("the changes request") { "changes" in api.calls }
        onMain { sync.localChanged(card, ReviewDraftContent(listOf("Unsure"), ""), noteEdit = false) }
        await("the pick is written") { api.puts.isNotEmpty() }
        assertEquals(ReviewDraftContent(listOf("Unsure"), ""), api.puts.single())

        // The echo of a write of this phone is not shown again; the Mac's pick is.
        api.feed.offer(fromMac(ReviewDraftContent(listOf("Sure"), ""), 5_000, fromThisDevice = true))
        api.feed.offer(fromMac(glasses, 5_001))
        await("the Mac's pick is shown") { screen.applied.isNotEmpty() }
        assertEquals(listOf(glasses), screen.applied)

        // The screen stops: no changes request stays open.
        onMain { sync.pause() }
        assertFalse(onMain { sync.polling })
        val before = api.calls.count { it == "changes" }
        Thread.sleep(300)
        assertTrue(api.calls.count { it == "changes" } <= before + 1)
    }

    @Test fun theNoteGoesOnceTheTypingStops() {
        val api = FakeApi()
        val sync = sync(api, noteDelayMillis = 300)
        onMain {
            sync.resume()
            sync.cardShown(card, answer, ReviewDraftContent.EMPTY, hasBeforeStep = true)
        }
        await("drafts are on") { onMain { sync.enabled } == true }
        onMain { listOf("S", "So", "So I", "So I think").forEach { sync.localChanged(card, ReviewDraftContent(emptyList(), it), noteEdit = true) } }
        await("the note is written") { api.puts.isNotEmpty() }
        Thread.sleep(500)
        assertEquals(listOf(ReviewDraftContent(emptyList(), "So I think")), api.puts.toList())
    }

    @Test fun anAnswerOnTheMacForgetsTheStepAndNextHereDeletesAsAnswered() {
        val api = FakeApi()
        val screen = Screen()
        val sync = sync(api)
        onMain {
            sync.listener = screen
            sync.resume()
            sync.cardShown(card, answer, glasses, hasBeforeStep = true)
        }
        await("the changes request") { "changes" in api.calls }
        api.feed.offer(ReviewDraftChanges(listOf(ReviewDraftRecord(card, ReviewDraftContent.EMPTY, null, 2, 6_000, null, false,
            deleted = true, reason = ReviewDrafts.REASON_ANSWERED)), 6_000, false))
        await("the step is forgotten") { screen.forgotten.isNotEmpty() }
        assertEquals(listOf(card to true), screen.forgotten.toList())

        onMain { sync.answered(card) }
        await("the delete") { "delete:answered" in api.calls }
    }

    @Test fun withoutTheCapabilityNothingIsSent() {
        val api = FakeApi(capabilities = setOf("agent_notes_v1"))
        val sync = sync(api)
        onMain {
            sync.resume()
            sync.cardShown(card, answer, ReviewDraftContent.EMPTY, hasBeforeStep = true)
            sync.localChanged(card, ReviewDraftContent(listOf("Sure"), ""), noteEdit = false)
        }
        await("the capabilities are asked for") { onMain { sync.enabled } == false }
        Thread.sleep(200)
        assertEquals(api.calls.toSet(), setOf("health"))
        assertFalse(onMain { sync.polling })
    }
}
