// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.agentnotes

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.gitlab.mudlej.MjPdfReader.BuildConfig
import com.gitlab.mudlej.MjPdfReader.R
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNote
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNoteInboxPage
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNoteReply
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNoteUnseen
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNotes
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNotesApi
import com.gitlab.mudlej.MjPdfReader.testing.TestRunIdentity
import com.google.android.material.appbar.MaterialToolbar
import com.google.gson.JsonObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/**
 * The agent notes list of one document: long-press picks notes, Mark as Read and Mark All as Read
 * clear dots on this phone only, Delete asks first. A fake server (AgentNotes.apiOverride).
 * Run only through tools/run-isolated-tests.py on the sandbox app.
 */
class AgentNotesListInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context get() = instrumentation.targetContext
    private val run by lazy { TestRunIdentity.id }
    private val documentId by lazy { "test-$run-document" }
    private val otherDocumentId by lazy { "test-$run-other-document" }
    private val first by lazy { "test-$run-first" }
    private val second by lazy { "test-$run-second" }
    private val third by lazy { "test-$run-third" }
    private val elsewhere by lazy { "test-$run-elsewhere" }
    private val notes by lazy {
        val linked = JsonObject().apply {
            addProperty("conversation_id", "conversation-$run")
            addProperty("conversation_url", "https://claude.ai/code/session_TestSession01")
        }
        listOf(
            note(first, 3, "First note", documentId).copy(origin = linked),
            note(second, 2, "Second note", documentId),
            // Answered: its reply is a row under it.
            note(third, 1, "Third note", documentId).copy(
                replies = listOf(AgentNoteReply(replyId = "test-$run-reply", noteId = third, sequence = 1, createdAt = "2026-10-15T12:10:00Z")),
            ),
            note(elsewhere, 4, "Note of another document", otherDocumentId),
        )
    }

    private inner class FakeApi : AgentNotesApi {
        val deleted = CopyOnWriteArrayList<String>()
        val receipts = CopyOnWriteArrayList<String>()
        override fun inbox(after: Long?, wait: Int, reviewCardId: String?, documentId: String?): AgentNoteInboxPage {
            Thread.sleep(500)
            return AgentNoteInboxPage(emptyList(), after ?: 0)
        }
        override fun list(documentId: String?, reviewCardId: String?, limit: Int) =
            notes.filter { it.documentId == documentId && it.noteId !in deleted }
        override fun note(noteId: String) = notes.first { it.noteId == noteId }
        override fun downloadImage(note: AgentNote) = throw java.io.IOException("not used")
        override fun downloadReplyImage(reply: AgentNoteReply) = throw java.io.IOException("not used")
        override fun receipt(noteId: String, state: String): AgentNote {
            receipts += "$noteId:$state"
            return note(noteId)
        }
        override fun postReply(noteId: String, replyId: String, imageBytes: ByteArray, mediaType: String, strokesJson: String?, message: String?) =
            throw java.io.IOException("not used")
        override fun delete(noteId: String) {
            deleted += noteId
        }
    }

    private val api = FakeApi()

    private fun note(id: String, minute: Int, title: String, document: String) = AgentNote(
        noteId = id, sequence = minute.toLong(), createdAt = "2026-10-15T12:0$minute:00Z", title = title,
        documentId = document, imageWidth = 60, imageHeight = 90, mediaType = "image/png",
        imageUrl = "/v1/agent-notes/$id/image",
    )

    @Before fun setUp() {
        check(context.packageName == "org.tbend.thoughts.sandbox" && BuildConfig.IS_TEST_ENVIRONMENT)
        AgentNotes.apiOverride = api
        val image = Bitmap.createBitmap(60, 90, Bitmap.Config.ARGB_8888).apply { Canvas(this).drawColor(Color.WHITE) }
        val png = ByteArrayOutputStream().also { image.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        val store = AgentNotes.store(context)
        notes.forEach { store.saveNote(it.copy(replies = emptyList()), png) }
        AgentNoteUnseen.arrived(context, notes.map { it.noteId })
    }

    @After fun tearDown() {
        AgentNotes.apiOverride = null
        val store = AgentNotes.store(context)
        notes.forEach { store.deleteNote(it.noteId) }
        AgentNoteUnseen.markRead(context, notes.map { it.noteId })
    }

    @Test fun longPressPicksNotesAndMarkAsReadClearsOnlyTheirDots() {
        val opened = instrumentation.addMonitor(AgentNoteActivity::class.java.name, null, true)
        try {
            launch().use { scenario ->
                scenario.onActivity { activity ->
                    assertNull(activity.selectionMode)
                    assertTrue(activity.row("First note").performLongClick())
                    val mode = activity.selectionMode
                    assertNotNull(mode)
                    assertEquals("1 selected", mode!!.title)
                    // One picked note that names its conversation: what its long-press offered before.
                    assertTrue(mode.menu.findItem(R.id.agentNotesSelectionOpenConversation).isVisible)
                    assertTrue(mode.menu.findItem(R.id.agentNotesSelectionCopyLink).isVisible)
                }
                scenario.await("the long-pressed note is checked") {
                    val row = it.row("First note")
                    row.isActivated && row.isSelected && row.check().visibility == View.VISIBLE && !it.row("Second note").isActivated
                }
                scenario.onActivity { activity ->
                    // A tap picks another note instead of opening it.
                    activity.row("Second note").performClick()
                    val mode = activity.selectionMode!!
                    assertEquals("2 selected", mode.title)
                    assertFalse(mode.menu.findItem(R.id.agentNotesSelectionOpenConversation).isVisible)
                    assertFalse(mode.menu.findItem(R.id.agentNotesSelectionCopyLink).isVisible)
                }
                scenario.await("the tapped note is checked too; the reply cannot be") {
                    it.row("Second note").isActivated && !it.row("Your reply").isClickable
                }
                scenario.onActivity { activity ->
                    // A reply is never picked, and a tap on it opens nothing.
                    activity.row("Your reply").performClick()
                    assertEquals("2 selected", activity.selectionMode!!.title)
                    assertTrue(activity.selectionMode!!.menu.performIdentifierAction(R.id.agentNotesSelectionMarkRead, 0))
                    assertNull("Mark as Read ends selection mode", activity.selectionMode)
                }
                val unseen = AgentNoteUnseen.ids.value
                assertFalse(first in unseen)
                assertFalse(second in unseen)
                assertTrue("not picked: keeps its dot", third in unseen)
                assertTrue("another document's note keeps its dot", elsewhere in unseen)
                scenario.await("the dots are redrawn and nothing is checked") {
                    it.row("First note").dot().visibility == View.GONE && it.row("Second note").dot().visibility == View.GONE &&
                        it.row("Third note").dot().visibility == View.VISIBLE &&
                        !it.row("First note").isActivated && it.row("First note").check().visibility == View.GONE &&
                        it.row("Your reply").isClickable
                }
            }
            assertEquals(0, opened.hits)
        } finally {
            instrumentation.removeMonitor(opened)
        }
        // On this phone only: the server is never told the notes were opened.
        assertTrue(api.receipts.toString(), api.receipts.isEmpty())
    }

    @Test fun markAllAsReadClearsTheDotsOfTheListedNotesOnly() {
        launch().use { scenario ->
            awaitCondition("Mark All as Read is offered") { scenario.markAllItem()?.isVisible == true }
            scenario.onActivity { activity ->
                val item = activity.toolbar().menu.findItem(R.id.agentNotesMarkAllRead)
                assertEquals("Mark All as Read", item.title)
                assertEquals("Mark All as Read", item.contentDescription)
                assertTrue(activity.toolbar().menu.performIdentifierAction(R.id.agentNotesMarkAllRead, 0))
            }
            val unseen = AgentNoteUnseen.ids.value
            assertFalse(first in unseen || second in unseen || third in unseen)
            assertTrue("the list shows one document: the other's note keeps its dot", elsewhere in unseen)
            // No listed note has a dot any more: the action goes.
            awaitCondition("Mark All as Read is hidden") { scenario.markAllItem()?.isVisible == false }
            scenario.await("no dot is left in the list") { activity ->
                listOf("First note", "Second note", "Third note").all { activity.row(it).dot().visibility == View.GONE }
            }
            // A new note arrives: it is offered again.
            instrumentation.runOnMainSync { AgentNoteUnseen.arrived(context, listOf(second)) }
            awaitCondition("Mark All as Read is back") { scenario.markAllItem()?.isVisible == true }
        }
        assertTrue(api.receipts.toString(), api.receipts.isEmpty())
    }

    @Test fun deleteAsksFirstThenDeletesEveryPickedNote() {
        launch().use { scenario ->
            scenario.onActivity { activity ->
                activity.row("First note").performLongClick()
                activity.row("Second note").performClick()
                assertTrue(activity.selectionMode!!.menu.performIdentifierAction(R.id.agentNotesSelectionDelete, 0))
                val question = activity.deleteQuestion
                assertNotNull(question)
                assertTrue(question!!.isShowing)
                assertEquals("Delete 2 notes?", question.findViewById<TextView>(androidx.appcompat.R.id.alertTitle)?.text?.toString())
                // Nothing is deleted before the answer; the notes stay picked.
                assertTrue(api.deleted.isEmpty())
                assertNotNull(activity.selectionMode)
                question.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
            }
            scenario.await("Cancel closes the question") { it.deleteQuestion == null }
            scenario.onActivity { activity ->
                // Cancel keeps both notes and the selection.
                assertTrue(api.deleted.isEmpty())
                assertEquals("2 selected", activity.selectionMode?.title)
                assertTrue(activity.selectionMode!!.menu.performIdentifierAction(R.id.agentNotesSelectionDelete, 0))
                activity.deleteQuestion!!.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            }
            scenario.await("Delete ends selection mode") { it.selectionMode == null && it.deleteQuestion == null }
            awaitCondition("both notes are deleted on the server") { api.deleted.toSet() == setOf(first, second) }
            scenario.await("the list shows the one left") { it.titles() == listOf("Third note", "Your reply") }
        }
        val store = AgentNotes.store(context)
        assertFalse(store.hasNote(first) || store.hasNote(second))
        assertTrue(store.hasNote(third))
        val unseen = AgentNoteUnseen.ids.value
        assertFalse("a deleted note's dot goes", first in unseen || second in unseen)
        assertTrue(third in unseen)
    }

    @Test fun selectAllAndBackLeaveSelectionMode() {
        launch().use { scenario ->
            scenario.onActivity { activity ->
                activity.row("Second note").performLongClick()
                val mode = activity.selectionMode!!
                assertTrue(mode.menu.performIdentifierAction(R.id.agentNotesSelectionSelectAll, 0))
                assertEquals("3 selected", mode.title)
            }
            scenario.await("every note is checked, not the reply") { activity ->
                listOf("First note", "Second note", "Third note").all { activity.row(it).isActivated } &&
                    !activity.row("Your reply").isActivated
            }
            scenario.onActivity { activity ->
                // Unpicking every note ends selection mode.
                activity.row("First note").performClick()
                activity.row("Second note").performClick()
                assertEquals("1 selected", activity.selectionMode!!.title)
                activity.row("Third note").performLongClick()
                assertNull(activity.selectionMode)
                activity.row("First note").performLongClick()
                assertNotNull(activity.selectionMode)
            }
            scenario.await("the long-pressed note is checked") { it.row("First note").isActivated }
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            scenario.await("Back leaves selection mode") { it.selectionMode == null && !it.row("First note").isActivated }
            scenario.onActivity { assertFalse("Back did not close the list", it.isFinishing) }
        }
    }

    private fun launch(): ActivityScenario<AgentNotesListActivity> {
        val scenario = ActivityScenario.launch<AgentNotesListActivity>(
            AgentNotesListActivity.intent(context, documentId = documentId, subtitle = "Test document"),
        )
        // The server's list is in once the reply under the third note shows.
        awaitCondition("the list is shown") {
            var titles: List<String> = emptyList()
            scenario.onActivity { titles = it.titles() }
            titles == listOf("First note", "Second note", "Third note", "Your reply")
        }
        return scenario
    }

    private fun ActivityScenario<AgentNotesListActivity>.markAllItem(): android.view.MenuItem? {
        var item: android.view.MenuItem? = null
        onActivity { item = it.toolbar().menu.findItem(R.id.agentNotesMarkAllRead) }
        return item
    }

    /** Waits until [condition] holds on the main thread (a row not drawn yet counts as not yet). */
    private fun ActivityScenario<AgentNotesListActivity>.await(what: String, condition: (AgentNotesListActivity) -> Boolean) =
        awaitCondition(what) {
            var holds = false
            onActivity { holds = runCatching { condition(it) }.getOrDefault(false) }
            holds
        }

    private fun AgentNotesListActivity.toolbar() = findViewById<MaterialToolbar>(R.id.agentNotesToolbar)

    private fun AgentNotesListActivity.list() = findViewById<RecyclerView>(R.id.agentNotesList)

    private fun AgentNotesListActivity.rows(): List<View> {
        val list = list()
        return (0 until list.childCount).map(list::getChildAt)
    }

    private fun AgentNotesListActivity.titles(): List<String> =
        rows().map { it.findViewById<TextView>(R.id.agentNoteTitle).text.toString() }

    private fun AgentNotesListActivity.row(title: String): View =
        rows().firstOrNull { it.findViewById<TextView>(R.id.agentNoteTitle).text.toString() == title }
            ?: throw AssertionError("no row \"$title\" in ${titles()}")

    private fun View.dot(): View = findViewById(R.id.agentNoteUnseenDot)

    private fun View.check(): View = findViewById(R.id.agentNoteSelectedCheck)

    private fun awaitCondition(what: String, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 15_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return
            SystemClock.sleep(50)
        }
        fail("Timed out waiting until $what")
    }
}
