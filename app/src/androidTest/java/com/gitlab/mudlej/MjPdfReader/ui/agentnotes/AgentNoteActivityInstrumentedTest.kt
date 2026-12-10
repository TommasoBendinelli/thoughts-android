// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.agentnotes

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.gitlab.mudlej.MjPdfReader.ui.reader.navigation.ReaderNoteHistory
import com.gitlab.mudlej.MjPdfReader.BuildConfig
import com.gitlab.mudlej.MjPdfReader.R
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNote
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNoteInboxPage
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNoteReply
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNotes
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNoteInbox
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNotesApi
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNotesReceiving
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentStudyListenerService
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AnnotationTool
import com.gitlab.mudlej.MjPdfReader.testing.TestRunIdentity
import com.google.gson.JsonParser
import java.io.ByteArrayOutputStream
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/**
 * Draws on an agent note with injected touches, undoes and redoes, and sends to a fake server
 * (AgentNotes.apiOverride). Run only through tools/run-isolated-tests.py on the sandbox app.
 */
class AgentNoteActivityInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context get() = instrumentation.targetContext
    private val noteId by lazy { "test-${TestRunIdentity.id}-note" }

    private class Posted(
        val noteId: String, val replyId: String, val image: ByteArray, val strokes: String?, val message: String?,
        val photo: com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNoteReplyPhotoUpload? = null,
    )

    private class FakeApi : AgentNotesApi {
        val posted = CopyOnWriteArrayList<Posted>()
        val receipts = CopyOnWriteArrayList<String>()
        val inboxCalls = java.util.concurrent.atomic.AtomicInteger()
        /** When set, a reply waits for it before it reaches the server: a slow upload. */
        @Volatile var hold: java.util.concurrent.CountDownLatch? = null
        override fun inbox(after: Long?, wait: Int, reviewCardId: String?, documentId: String?): AgentNoteInboxPage {
            inboxCalls.incrementAndGet()
            // A long-poll that finds nothing.
            Thread.sleep(500)
            return AgentNoteInboxPage(emptyList(), after ?: 0)
        }
        override fun list(documentId: String?, reviewCardId: String?, limit: Int) = emptyList<AgentNote>()
        override fun note(noteId: String) = AgentNote(noteId)
        override fun downloadImage(note: AgentNote) = throw java.io.IOException("not used")
        override fun downloadReplyImage(reply: AgentNoteReply) = throw java.io.IOException("not used")
        override fun receipt(noteId: String, state: String): AgentNote {
            receipts += state
            return AgentNote(noteId, title = "Receipt")
        }
        override fun postReply(noteId: String, replyId: String, imageBytes: ByteArray, mediaType: String, strokesJson: String?, message: String?): AgentNoteReply {
            hold?.await(20, java.util.concurrent.TimeUnit.SECONDS)
            posted += Posted(noteId, replyId, imageBytes, strokesJson, message)
            return AgentNoteReply(replyId = replyId, noteId = noteId, sequence = 1)
        }
        override fun postReply(
            noteId: String, replyId: String, imageBytes: ByteArray, mediaType: String, strokesJson: String?, message: String?,
            photo: com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNoteReplyPhotoUpload?,
        ): AgentNoteReply {
            hold?.await(20, java.util.concurrent.TimeUnit.SECONDS)
            posted += Posted(noteId, replyId, imageBytes, strokesJson, message, photo)
            return AgentNoteReply(replyId = replyId, noteId = noteId, sequence = 1)
        }
        /** What the server says it can do. */
        @Volatile var serverCapabilities: Set<String> = emptySet()
        override fun capabilities() = serverCapabilities
        /** The photos of each reply posted with several. */
        val photoLists = CopyOnWriteArrayList<Pair<String, List<com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNoteReplyPhotoUpload>>>()
        override fun postReplyWithPhotos(
            noteId: String, replyId: String, imageBytes: ByteArray, mediaType: String, strokesJson: String?, message: String?,
            photos: List<com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNoteReplyPhotoUpload>, sources: String?,
        ): AgentNoteReply {
            if (photos.size <= 1) return postReply(noteId, replyId, imageBytes, mediaType, strokesJson, message, photos.firstOrNull())
            photoLists += replyId to photos
            posted += Posted(noteId, replyId, imageBytes, strokesJson, message, photos.first())
            return AgentNoteReply(replyId = replyId, noteId = noteId, sequence = 1)
        }
        override fun delete(noteId: String) = Unit
        val created = CopyOnWriteArrayList<AgentNote>()
        override fun createNote(note: AgentNote, imageBytes: ByteArray, strokeCount: Int): AgentNote {
            created += note
            return note.copy(sequence = 2, imageUrl = "/v1/agent-notes/${note.noteId}/image")
        }
        override fun wakers() = com.google.gson.JsonParser.parseString(
            "{\"wakers\":[{\"machine\":\"server\",\"live\":true,\"sessions\":[{\"session_id\":\"0190a000-0000-7000-8000-0000000000bb\"," +
                "\"title\":\"Agent Study\",\"state\":\"idle\"}]}]}").asJsonObject
    }

    private val api = FakeApi()

    @Before fun setUp() {
        check(context.packageName == "org.tbend.thoughts.sandbox" && BuildConfig.IS_TEST_ENVIRONMENT)
        AgentNotes.apiOverride = api
        com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNoteServerCapabilities.shared.forget()
        val image = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888).apply {
            Canvas(this).drawColor(Color.WHITE)
        }
        val png = ByteArrayOutputStream().also { image.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        AgentNotes.store(context).saveNote(
            AgentNote(noteId = noteId, sequence = 1, title = "Test note ${TestRunIdentity.id}", message = "Circle the answer.",
                imageWidth = WIDTH, imageHeight = HEIGHT, mediaType = "image/png"),
            png,
        )
    }

    @After fun tearDown() {
        AgentNotesReceiving.set(context, true)
        AgentNotes.apiOverride = null
        com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNoteServerCapabilities.shared.forget()
        AgentNotes.store(context).deleteNote(noteId)
        context.stopService(Intent(context, AgentStudyListenerService::class.java))
    }

    @Test fun theNoteWindowIsTitledByTheNoteAndIsASelectedDocumentTab() {
        ActivityScenario.launch<AgentNoteActivity>(AgentNoteActivity.intent(context, noteId)).use { scenario ->
            val title = "Test note ${TestRunIdentity.id}"
            // The title is the selected tab's, as a document's is; the bar keeps Home, the notes pager,
            // Back and Forward and the menu, without the title.
            awaitCondition("the note's title is on the selected tab, not in the bar") {
                var shown = false
                scenario.onActivity { activity ->
                    val tabs = activity.findViewById<com.google.android.material.tabs.TabLayout>(R.id.agentNoteTabs)
                    val selected = tabs.getTabAt(tabs.selectedTabPosition)
                    val options = activity.supportActionBar?.displayOptions ?: 0
                    shown = options and androidx.appcompat.app.ActionBar.DISPLAY_SHOW_TITLE == 0 &&
                        tabs.visibility == View.VISIBLE && selected?.contentDescription == title &&
                        activity.findViewById<android.widget.TextView>(R.id.agentNotePosition).text.isNotBlank()
                }
                shown
            }
            // A picture of the bar for a look (/data/local/tmp/agent-note-bar.png), once the window settled.
            android.os.SystemClock.sleep(1500)
            InstrumentationRegistry.getInstrumentation().uiAutomation
                .executeShellCommand("screencap -p /data/local/tmp/agent-note-bar.png").close()
            scenario.onActivity { activity ->
                assertTrue("the notes window is its own task, not the launcher's", activity.isTaskRoot)
            }
        }
    }

    /**
     * A note always opens with the hand, also after a drawing tool was picked on it; the draft keeps the comment.
     * The tool in use is the checked one of the
     * group, drawn filled. Picture of the bar: /data/local/tmp/agent-note-tools.png.
     */
    @Test fun aNoteAlwaysOpensWithTheHandEvenAfterAToolWasPicked() {
        fun checkedTool(activity: AgentNoteActivity) =
            activity.findViewById<com.google.android.material.button.MaterialButtonToggleGroup>(R.id.agentNoteToolGroup).checkedButtonId
        ActivityScenario.launch<AgentNoteActivity>(AgentNoteActivity.intent(context, noteId)).use { scenario ->
            awaitCondition("the note opens with the hand") {
                var ready = false
                scenario.onActivity { activity ->
                    ready = activity.findViewById<View>(R.id.agentNoteTools).isShown && checkedTool(activity) == R.id.agentNoteScroll
                }
                ready
            }
            scenario.onActivity { activity ->
                activity.findViewById<View>(R.id.agentNotePen).performClick()
                assertEquals(R.id.agentNotePen, checkedTool(activity))
                activity.findViewById<android.widget.EditText>(R.id.agentNoteCommentField).setText("Kept for later.")
            }
        }
        ActivityScenario.launch<AgentNoteActivity>(AgentNoteActivity.intent(context, noteId)).use { scenario ->
            awaitCondition("reopened with the hand and the comment kept") {
                var ready = false
                scenario.onActivity { activity ->
                    ready = activity.findViewById<View>(R.id.agentNoteTools).isShown && checkedTool(activity) == R.id.agentNoteScroll &&
                        activity.findViewById<android.widget.EditText>(R.id.agentNoteCommentField).text.toString() == "Kept for later."
                }
                ready
            }
            scenario.onActivity { activity ->
                val hand = activity.findViewById<com.google.android.material.button.MaterialButton>(R.id.agentNoteScroll)
                val pen = activity.findViewById<com.google.android.material.button.MaterialButton>(R.id.agentNotePen)
                assertTrue(hand.isChecked)
                // The tool in use is filled, the others are not.
                val filled = hand.backgroundTintList!!.getColorForState(hand.drawableState, 0)
                val plain = pen.backgroundTintList!!.getColorForState(pen.drawableState, 0)
                assertTrue("the hand is filled", android.graphics.Color.alpha(filled) == 255)
                assertEquals("the pen is not", 0, android.graphics.Color.alpha(plain))
            }
            android.os.SystemClock.sleep(1500)
            InstrumentationRegistry.getInstrumentation().uiAutomation
                .executeShellCommand("screencap -p /data/local/tmp/agent-note-tools.png").close()
            android.os.SystemClock.sleep(1500)
        }
    }

    /**
     * A page from the reader is shown as every note: Send with picture and Answered by are there too. Answered by
     * starts at any agent; the session picked
     * gets the page (origin.conversation_id).
     */
    @Test fun aPageFromTheReaderHasTheCameraAndAnsweredBy() {
        val pageId = "test-${TestRunIdentity.id}-page"
        val image = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888).apply { Canvas(this).drawColor(Color.WHITE) }
        val png = ByteArrayOutputStream().also { image.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        AgentNotes.store(context).saveNote(
            AgentNote(noteId = pageId, title = "Paper · page 9", imageWidth = WIDTH, imageHeight = HEIGHT, mediaType = "image/png",
                origin = com.gitlab.mudlej.MjPdfReader.ui.agentnotes.StudyPages.origin(9, 12, "Paper")),
            png,
        )
        fun views(): List<View> = android.view.inspector.WindowInspector.getGlobalWindowViews()
        fun textShown(text: String): Boolean = views().any { root ->
            fun has(view: View): Boolean = (view is android.widget.TextView && view.text.toString() == text) ||
                (view is android.view.ViewGroup && (0 until view.childCount).any { has(view.getChildAt(it)) })
            has(root)
        }
        try {
            ActivityScenario.launch<AgentNoteActivity>(AgentNoteActivity.intent(context, pageId)).use { scenario ->
                awaitCondition("the page is shown with + and Answered by") {
                    var ready = false
                    scenario.onActivity { activity ->
                        ready = activity.findViewById<View>(R.id.agentNoteAdd).isShown &&
                            activity.findViewById<View>(R.id.agentNoteAnsweredByRow).isShown
                    }
                    ready
                }
                scenario.onActivity { activity ->
                    val chip = activity.findViewById<android.widget.TextView>(R.id.agentNoteAnsweredBy)
                    assertEquals("Any agent", chip.text.toString())
                    activity.findViewById<View>(R.id.agentNoteAnsweredByRow).performClick()
                }
                awaitCondition("the sessions are listed") {
                    var listed = false
                    scenario.onActivity { listed = textShown("Agent Study · Claude") }
                    listed
                }
                scenario.onActivity {
                    val list = views().firstNotNullOf { root ->
                        fun find(view: View): android.widget.ListView? = view as? android.widget.ListView
                            ?: (view as? android.view.ViewGroup)?.let { group -> (0 until group.childCount).firstNotNullOfOrNull { find(group.getChildAt(it)) } }
                        find(root)
                    }
                    // After Any agent and the new sessions (8 Dec 2026).
                    val index = (0 until list.count).first { i -> list.getItemAtPosition(i).toString() == "Agent Study · Claude" }
                    list.performItemClick(list.getChildAt(index), index, list.getItemIdAtPosition(index))
                }
                awaitCondition("Agent Study chosen") {
                    var chosen = false
                    scenario.onActivity { activity ->
                        chosen = activity.findViewById<android.widget.TextView>(R.id.agentNoteAnsweredBy).text.toString() ==
                            "Agent Study"
                    }
                    chosen
                }
                android.os.SystemClock.sleep(800)
                InstrumentationRegistry.getInstrumentation().uiAutomation
                    .executeShellCommand("screencap -p /data/local/tmp/agent-note-page.png").close()
                android.os.SystemClock.sleep(1_000)
                scenario.onActivity { activity -> activity.findViewById<View>(R.id.agentNoteSend).performClick() }
                awaitCondition("the page is sent to Agent Study") { api.created.isNotEmpty() }
                val sent = api.created.single()
                assertEquals("0190a000-0000-7000-8000-0000000000bb", sent.origin?.get("conversation_id")?.asString)
                assertEquals(AgentNote.PHONE_PAGE, sent.origin?.get("kind")?.asString)
            }
        } finally {
            AgentNotes.store(context).deleteNote(pageId)
            api.created.forEach { AgentNotes.store(context).deleteNote(it.noteId) }
        }
    }

    /**
     * A glasses picture that starts a session: its chip opens the choice. Another new session is kept with the
     * picture and sent with it;
     * a running session gets it as an ordinary page of that session, starting nothing. Screen:
     * /data/local/tmp/agent-note-session-choice.png.
     */
    @Test fun aSessionPictureCanStartAnotherSessionOrGoToARunningOne() {
        val image = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888).apply { Canvas(this).drawColor(Color.LTGRAY) }
        val jpeg = ByteArrayOutputStream().also { image.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
        fun picture() = StudySessionStart.preparePicture(context, jpeg, "Glasses picture · test ${TestRunIdentity.id}",
            StudySessionStart.CODEX, com.gitlab.mudlej.MjPdfReader.data.serveragent.ServerAgent.WHERE_COMPUTER)
        fun views(): List<View> = android.view.inspector.WindowInspector.getGlobalWindowViews()
        fun choiceList(): android.widget.ListView? = views().firstNotNullOfOrNull { root ->
            fun find(view: View): android.widget.ListView? = view as? android.widget.ListView
                ?: (view as? android.view.ViewGroup)?.let { group -> (0 until group.childCount).firstNotNullOfOrNull { find(group.getChildAt(it)) } }
            find(root)
        }
        fun ActivityScenario<AgentNoteActivity>.chip(): String {
            var text = ""
            onActivity { text = it.findViewById<TextView>(R.id.agentNoteAnsweredBy).text.toString() }
            return text
        }
        /** Opens the chip's choice and picks the entry that starts with [entry]. */
        fun ActivityScenario<AgentNoteActivity>.choose(entry: String, screen: String? = null) {
            onActivity { it.findViewById<View>(R.id.agentNoteAnsweredByRow).performClick() }
            awaitCondition("the choice lists $entry") {
                var listed = false
                onActivity {
                    val list = choiceList()
                    listed = list != null && (0 until list.count).any { i -> list.getItemAtPosition(i).toString().startsWith(entry) }
                }
                listed
            }
            if (screen != null) {
                SystemClock.sleep(800)
                InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("screencap -p $screen").close()
                SystemClock.sleep(1_000)
            }
            onActivity {
                val list = choiceList()!!
                val index = (0 until list.count).first { i -> list.getItemAtPosition(i).toString().startsWith(entry) }
                list.performItemClick(list.getChildAt(index), index, list.getItemIdAtPosition(index))
            }
        }
        val first = picture()
        val second = picture()
        try {
            // Another new session: Claude Code instead of Codex, kept with the picture, then sent with it.
            ActivityScenario.launch<AgentNoteActivity>(AgentNoteActivity.intent(context, first.noteId)).use { scenario ->
                awaitCondition("the picture is shown with its chip") { scenario.chip() == "A new Codex session" }
                scenario.onActivity { assertTrue(it.findViewById<View>(R.id.agentNoteAnsweredByRow).isEnabled) }
                scenario.choose("A new Claude Code session", screen = "/data/local/tmp/agent-note-session-choice.png")
                awaitCondition("Claude Code chosen") { scenario.chip() == "A new Claude Code session" }
                awaitCondition("the choice is kept with the picture") {
                    AgentNotes.store(context).note(first.noteId)?.origin?.get("agent")?.asString == StudySessionStart.CLAUDE
                }
                scenario.onActivity { it.findViewById<View>(R.id.agentNoteSend).performClick() }
                awaitCondition("the picture is sent") { api.created.any { it.noteId == first.noteId } }
                val sent = api.created.single { it.noteId == first.noteId }
                assertEquals(StudySessionStart.CLAUDE, sent.origin?.get("agent")?.asString)
                assertTrue(sent.origin!!.get("start_session").asBoolean)
                assertNull(sent.origin?.get("conversation_id"))
            }
            // A running session: an ordinary page of that session.
            ActivityScenario.launch<AgentNoteActivity>(AgentNoteActivity.intent(context, second.noteId)).use { scenario ->
                awaitCondition("the second picture is shown") { scenario.chip() == "A new Claude Code session" || scenario.chip() == "A new Codex session" }
                scenario.choose("Agent Study")
                awaitCondition("Agent Study chosen") { scenario.chip() == "Agent Study" }
                scenario.onActivity { it.findViewById<View>(R.id.agentNoteSend).performClick() }
                awaitCondition("the picture is sent to Agent Study") { api.created.any { it.noteId == second.noteId } }
                val sent = api.created.single { it.noteId == second.noteId }
                assertEquals("0190a000-0000-7000-8000-0000000000bb", sent.origin?.get("conversation_id")?.asString)
                assertNull(sent.origin?.get("start_session"))
                assertEquals(AgentNote.PHONE_PAGE, sent.origin?.get("kind")?.asString)
                assertEquals("image/jpeg", sent.mediaType)
            }
        } finally {
            AgentNotes.store(context).deleteNote(first.noteId)
            AgentNotes.store(context).deleteNote(second.noteId)
            api.created.forEach { AgentNotes.store(context).deleteNote(it.noteId) }
        }
    }

    /**
     * Hold Send: it offers the ways to send of before ("when we hold on
     * send we could show the buttons we had before and select which one": with a glasses picture, a phone photo, a
     * gallery picture) and Send to a new session…, where the New session choices open again; Start with this
     * note sends the note on screen, with the comment, as the first page of a new session of the agent chosen there.
     * The note itself gets no reply, and the new page does not name it. Screens: /data/local/tmp/agent-note-send-menu.png,
     * /data/local/tmp/agent-note-send-new-session.png.
     */
    @Test fun holdingSendStartsANewSessionWithTheNote() {
        StudySessionStart.setAgent(context, StudySessionStart.CLAUDE)
        StudySessionStart.setWhere(context, com.gitlab.mudlej.MjPdfReader.data.serveragent.ServerAgent.WHERE_COMPUTER)
        fun views(): List<View> = android.view.inspector.WindowInspector.getGlobalWindowViews()
        fun <T : View> find(type: Class<T>, match: (T) -> Boolean): T? = views().firstNotNullOfOrNull { root ->
            fun look(view: View): T? = view.takeIf { type.isInstance(it) && view.isShown && match(type.cast(it)!!) }?.let(type::cast)
                ?: (view as? android.view.ViewGroup)?.let { group -> (0 until group.childCount).firstNotNullOfOrNull { look(group.getChildAt(it)) } }
            look(root)
        }
        try {
            ActivityScenario.launch<AgentNoteActivity>(AgentNoteActivity.intent(context, noteId)).use { scenario ->
                awaitCondition("the note is shown") {
                    var ready = false
                    scenario.onActivity { ready = it.canvas().bitmap != null && it.findViewById<View>(R.id.agentNoteSend).isEnabled }
                    ready
                }
                scenario.onActivity {
                    it.findViewById<TextView>(R.id.agentNoteCommentField).text = "Start again from this one"
                    assertTrue(it.findViewById<View>(R.id.agentNoteSend).performLongClick())
                }
                fun menuList(): android.widget.ListView? = find(android.widget.ListView::class.java) { true }
                awaitCondition("hold Send lists the ways to send") {
                    var listed = false
                    scenario.onActivity { listed = menuList()?.let { list -> (0 until list.count).map { i -> list.getItemAtPosition(i).toString() } } ==
                        listOf("Send with a glasses picture", "Send with a phone photo", "Send with a gallery picture", "Send to a new session…") }
                    listed
                }
                SystemClock.sleep(800)
                InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(
                    "screencap -p /data/local/tmp/agent-note-send-menu.png").close()
                SystemClock.sleep(1_000)
                scenario.onActivity {
                    val list = menuList()!!
                    val index = (0 until list.count).first { i -> list.getItemAtPosition(i).toString() == "Send to a new session…" }
                    list.performItemClick(list.getChildAt(index), index, list.getItemIdAtPosition(index))
                }
                awaitCondition("the new session choices are shown") {
                    var shown = false
                    scenario.onActivity { shown = find(TextView::class.java) { v -> v.text.toString() == "Start with this note" } != null }
                    shown
                }
                scenario.onActivity {
                    // Glasses picture and Copy prompt belong to New session from Home, not to a note.
                    assertNull(find(View::class.java) { v -> v.id == R.id.newSessionPicture })
                    assertNull(find(View::class.java) { v -> v.id == R.id.newSessionCopyPrompt })
                    find(View::class.java) { v -> v.id == R.id.newSessionAgentRow }!!.performClick()
                }
                // Choose the agent again: Codex instead of Claude Code.
                awaitCondition("the agents are listed") {
                    var listed = false
                    scenario.onActivity { listed = find(android.widget.ListView::class.java) { true } != null }
                    listed
                }
                scenario.onActivity {
                    val list = find(android.widget.ListView::class.java) { true }!!
                    val index = (0 until list.count).first { i -> list.getItemAtPosition(i).toString() == "Codex" }
                    list.performItemClick(list.getChildAt(index), index, list.getItemIdAtPosition(index))
                }
                awaitCondition("Codex chosen") {
                    var chosen = false
                    scenario.onActivity { chosen = find(TextView::class.java) { v -> v.id == R.id.newSessionAgent && v.text.contains("Codex") } != null }
                    chosen
                }
                SystemClock.sleep(800)
                InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(
                    "screencap -p /data/local/tmp/agent-note-send-new-session.png").close()
                SystemClock.sleep(1_000)
                scenario.onActivity { find(TextView::class.java) { v -> v.text.toString() == "Start with this note" }!!.performClick() }
                awaitCondition("the note starts a new session") { api.created.isNotEmpty() }
                val page = api.created.single()
                assertNotEquals(noteId, page.noteId)
                assertEquals(StudySessionStart.CODEX, page.origin?.get("agent")?.asString)
                assertTrue(page.origin!!.get("start_session").asBoolean)
                assertNull(page.origin?.get("conversation_id"))
                assertEquals("Start again from this one", page.origin?.get("comment")?.asString)
                assertTrue(page.message!!.contains(page.noteId))
                assertTrue(page.message!!.contains("Circle the answer."))
                assertFalse(page.message!!.contains(noteId))
                awaitCondition("the page is kept on the phone") { AgentNotes.store(context).note(page.noteId) != null }
                // The note on screen stays, unanswered, with its comment field free.
                SystemClock.sleep(500)
                assertTrue(api.posted.none { it.noteId == noteId })
                assertFalse(AgentNotes.store(context).pendingReplies().any { it.noteId == noteId })
                scenario.onActivity {
                    assertEquals("", it.findViewById<TextView>(R.id.agentNoteCommentField).text.toString())
                    assertTrue(it.findViewById<View>(R.id.agentNoteSend).isEnabled)
                }
            }
        } finally {
            api.created.forEach { AgentNotes.store(context).deleteNote(it.noteId) }
        }
    }

    /**
     * The message box: + offers the glasses, the phone's camera
     * and the gallery; each picture shows over the comment, a tap shows it in the big area to draw on, x takes it
     * away; Send sends them with the reply, as one picture while the server takes one. Screens:
     * /data/local/tmp/agent-note-add-menu.png, /data/local/tmp/agent-note-composer.png.
     */
    @Test fun picturesAddedWithPlusAreDrawnOnAndSentWithTheReply() {
        fun views(): List<View> = android.view.inspector.WindowInspector.getGlobalWindowViews()
        fun menuList(): android.widget.ListView? = views().firstNotNullOfOrNull { root ->
            fun find(view: View): android.widget.ListView? = (view as? android.widget.ListView)?.takeIf { it.isShown }
                ?: (view as? android.view.ViewGroup)?.let { group -> (0 until group.childCount).firstNotNullOfOrNull { find(group.getChildAt(it)) } }
            find(root)
        }
        fun jpeg(width: Int, height: Int, color: Int): ByteArray {
            val image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { Canvas(this).drawColor(color) }
            return ByteArrayOutputStream().also { image.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
        }
        fun screen(name: String) {
            SystemClock.sleep(800)
            InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("screencap -p /data/local/tmp/$name.png").close()
            SystemClock.sleep(1_000)
        }
        ActivityScenario.launch<AgentNoteActivity>(AgentNoteActivity.intent(context, noteId)).use { scenario ->
            lateinit var model: AgentNoteViewModel
            awaitCondition("the note is shown with +") {
                var ready = false
                scenario.onActivity { ready = it.canvas().bitmap != null && it.findViewById<View>(R.id.agentNoteAdd).isShown }
                ready
            }
            scenario.onActivity { activity ->
                model = AgentNoteActivity::class.java.getDeclaredField("viewModel").apply { isAccessible = true }.get(activity) as AgentNoteViewModel
                assertFalse("no pictures, no strip", activity.findViewById<View>(R.id.agentNoteAttachmentsScroll).isShown)
                activity.findViewById<View>(R.id.agentNoteAdd).performClick()
            }
            awaitCondition("+ lists the sources") {
                var listed = false
                scenario.onActivity { listed = menuList()?.let { list -> (0 until list.count).map { i -> list.getItemAtPosition(i).toString() } } ==
                    listOf("Glasses picture", "Phone camera", "Gallery") }
                listed
            }
            screen("agent-note-add-menu")
            InstrumentationRegistry.getInstrumentation().uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
            awaitCondition("the menu is gone") {
                var gone = false
                scenario.onActivity { gone = menuList() == null }
                gone
            }

            // Three pictures, as the camera, the glasses and the gallery give them.
            assertTrue(model.addPicture(com.gitlab.mudlej.MjPdfReader.data.glasses.GlassesPhoto(jpeg(400, 300, Color.BLUE), "PHONE_test")))
            assertTrue(model.addPicture(com.gitlab.mudlej.MjPdfReader.data.glasses.GlassesPhoto(jpeg(300, 300, Color.GREEN), "IMG_test")))
            assertTrue(model.addPicture(com.gitlab.mudlej.MjPdfReader.data.glasses.GlassesPhoto(jpeg(300, 400, Color.RED), "GALLERY_test")))
            awaitCondition("the strip shows the note and three pictures") {
                var shown = false
                scenario.onActivity { shown = it.findViewById<android.view.ViewGroup>(R.id.agentNoteAttachments).childCount == 4 &&
                    it.findViewById<View>(R.id.agentNoteAttachmentsScroll).isShown }
                shown
            }
            scenario.onActivity { activity ->
                val strip = activity.findViewById<android.view.ViewGroup>(R.id.agentNoteAttachments)
                assertEquals(listOf("Note", "Picture 1", "Picture 2", "Picture 3"),
                    (0 until strip.childCount).map { strip.getChildAt(it).contentDescription.toString() })
                // The newest is in the big area; x takes the second away.
                assertEquals(model.attachments.value.last().id, model.shownAttachment.value)
                assertEquals(300, activity.canvas().bitmap!!.width)
                val remove = (strip.getChildAt(2) as android.view.ViewGroup).let { thumb ->
                    (0 until thumb.childCount).map(thumb::getChildAt).single { it.contentDescription == "Remove picture 2" }
                }
                remove.performClick()
            }
            awaitCondition("two pictures are left") {
                var left = false
                scenario.onActivity { left = it.findViewById<android.view.ViewGroup>(R.id.agentNoteAttachments).childCount == 3 }
                left
            }
            assertEquals(listOf("PHONE_test", "GALLERY_test"), model.attachments.value.map { it.photo.capture })
            scenario.onActivity { activity ->
                // Drawing goes on the picture in the big area, not on the note.
                val canvas = activity.canvas()
                activity.findViewById<View>(R.id.agentNotePen).performClick()
                drag(canvas, 0.2f, 0.4f, 0.8f, 0.45f)
                assertEquals(1, model.attachments.value[1].document.strokes.size)
                assertTrue(model.attachments.value[0].document.isEmpty)
                // Undo and redo act on it too.
                activity.findViewById<View>(R.id.agentNoteUndo).performClick()
                assertTrue(model.attachments.value[1].document.isEmpty)
                activity.findViewById<View>(R.id.agentNoteRedo).performClick()
                assertEquals(1, model.attachments.value[1].document.strokes.size)
                // The note again: its own picture, nothing drawn on it.
                activity.findViewById<android.view.ViewGroup>(R.id.agentNoteAttachments).getChildAt(0).performClick()
            }
            awaitCondition("the note is in the big area") {
                var back = false
                scenario.onActivity { back = model.shownAttachment.value == null && it.canvas().bitmap!!.width == WIDTH }
                back
            }
            scenario.onActivity { activity ->
                assertTrue(activity.canvas().document!!.isEmpty)
                activity.findViewById<EditText>(R.id.agentNoteCommentField).setText("Two pictures")
            }
            screen("agent-note-composer")
            scenario.onActivity { it.findViewById<View>(R.id.agentNoteSend).performClick() }
            awaitCondition("the reply is sent") { api.posted.isNotEmpty() }
            awaitCondition("the message box is empty again") {
                var empty = false
                scenario.onActivity { empty = !it.findViewById<View>(R.id.agentNoteAttachmentsScroll).isShown &&
                    it.findViewById<EditText>(R.id.agentNoteCommentField).text.isEmpty() }
                empty
            }
        }
        val posted = api.posted.first()
        assertEquals("Two pictures", posted.message)
        val photo = requireNotNull(posted.photo)
        assertEquals("image/jpeg", photo.mediaType)
        assertEquals("PHONE_test,GALLERY_test", photo.capture)
        // One under the other, as wide as the first: 300 + 16 + 400 × 400 / 300.
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(photo.bytes, 0, photo.bytes.size, bounds)
        assertEquals(400 to 849, bounds.outWidth to bounds.outHeight)
        val stacked = BitmapFactory.decodeByteArray(photo.bytes, 0, photo.bytes.size)
        assertTrue("blue on top", Color.blue(stacked.getPixel(200, 150)) > 200 && Color.red(stacked.getPixel(200, 150)) < 60)
        assertTrue("red below", Color.red(stacked.getPixel(20, 800)) > 200 && Color.blue(stacked.getPixel(20, 800)) < 60)

        // A gallery picture is read as a phone photo is: upright JPEG, named as from the gallery.
        val file = java.io.File(context.cacheDir, "gallery-test-${TestRunIdentity.id}.jpg")
        Bitmap.createBitmap(400, 300, Bitmap.Config.ARGB_8888).apply { Canvas(this).drawColor(Color.BLUE) }
            .compress(Bitmap.CompressFormat.JPEG, 90, file.outputStream())
        try {
            val gallery = PictureSource.galleryPhoto(context, android.net.Uri.fromFile(file))
            assertTrue(gallery.capture.startsWith(PictureSource.GALLERY_CAPTURE))
            val galleryBounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(gallery.bytes, 0, gallery.bytes.size, galleryBounds)
            assertEquals(400 to 300, galleryBounds.outWidth to galleryBounds.outHeight)
        } finally {
            file.delete()
        }
    }

    /**
     * Where the server takes several photos with a reply (agent_note_reply_photo_lists_v1; the agent
     * gets each picture apart), the pictures go apart, in order: one with nothing drawn on it as it came, one drawn on
     * as drawn on.
     */
    @Test fun picturesGoApartWhereTheServerTakesSeveral() {
        api.serverCapabilities = setOf(com.gitlab.mudlej.MjPdfReader.data.agentnotes.AGENT_NOTE_REPLY_PHOTO_LISTS_CAPABILITY)
        fun jpeg(width: Int, height: Int, color: Int): ByteArray {
            val image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { Canvas(this).drawColor(color) }
            return ByteArrayOutputStream().also { image.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
        }
        val blue = jpeg(400, 300, Color.BLUE)
        ActivityScenario.launch<AgentNoteActivity>(AgentNoteActivity.intent(context, noteId)).use { scenario ->
            lateinit var model: AgentNoteViewModel
            awaitCondition("the note is shown") {
                var ready = false
                scenario.onActivity { ready = it.canvas().bitmap != null }
                ready
            }
            scenario.onActivity { activity ->
                model = AgentNoteActivity::class.java.getDeclaredField("viewModel").apply { isAccessible = true }.get(activity) as AgentNoteViewModel
            }
            assertTrue(model.addPicture(com.gitlab.mudlej.MjPdfReader.data.glasses.GlassesPhoto(blue, "PHONE_a")))
            assertTrue(model.addPicture(com.gitlab.mudlej.MjPdfReader.data.glasses.GlassesPhoto(jpeg(300, 400, Color.RED), "GALLERY_b")))
            awaitCondition("the red picture is in the big area") {
                var shown = false
                scenario.onActivity { shown = it.canvas().bitmap?.width == 300 }
                shown
            }
            scenario.onActivity { activity ->
                activity.findViewById<View>(R.id.agentNotePen).performClick()
                drag(activity.canvas(), 0.2f, 0.4f, 0.8f, 0.45f)
                activity.findViewById<EditText>(R.id.agentNoteCommentField).setText("Two apart")
                activity.findViewById<View>(R.id.agentNoteSend).performClick()
            }
            awaitCondition("the reply is sent") { api.photoLists.isNotEmpty() }
        }
        val (_, photos) = api.photoLists.single()
        assertEquals(listOf("PHONE_a", "GALLERY_b"), photos.map { it.capture })
        assertTrue("the first as it came", photos[0].bytes.contentEquals(blue))
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(photos[1].bytes, 0, photos[1].bytes.size, bounds)
        assertEquals(300 to 400, bounds.outWidth to bounds.outHeight)
        assertEquals("image/jpeg", photos[1].mediaType)
        assertEquals("Two apart", api.posted.single().message)
    }

    /** One picture, nothing drawn on it, goes as it came; a page gets its pictures under it, named in its message. */
    @Test fun onePictureGoesAsItCameAndAPageGetsItsPicturesUnderIt() {
        val bytes = ByteArrayOutputStream().also {
            Bitmap.createBitmap(500, 200, Bitmap.Config.ARGB_8888).apply { Canvas(this).drawColor(Color.BLUE) }
                .compress(Bitmap.CompressFormat.JPEG, 90, it)
        }.toByteArray()
        ActivityScenario.launch<AgentNoteActivity>(AgentNoteActivity.intent(context, noteId)).use { scenario ->
            lateinit var model: AgentNoteViewModel
            awaitCondition("the note is shown") {
                var ready = false
                scenario.onActivity { ready = it.canvas().bitmap != null }
                ready
            }
            scenario.onActivity { activity ->
                model = AgentNoteActivity::class.java.getDeclaredField("viewModel").apply { isAccessible = true }.get(activity) as AgentNoteViewModel
            }
            assertTrue(model.addPicture(com.gitlab.mudlej.MjPdfReader.data.glasses.GlassesPhoto(bytes, "IMG_one")))
            awaitCondition("the picture is in the big area") {
                var shown = false
                scenario.onActivity { shown = it.canvas().bitmap?.width == 500 }
                shown
            }
            scenario.onActivity { it.findViewById<View>(R.id.agentNoteSend).performClick() }
            awaitCondition("the reply is sent") { api.posted.isNotEmpty() }
        }
        val photo = requireNotNull(api.posted.first().photo)
        assertEquals("IMG_one", photo.capture)
        assertTrue("the bytes as they came", photo.bytes.contentEquals(bytes))

        val pageId = "test-${TestRunIdentity.id}-pictures-page"
        val image = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888).apply { Canvas(this).drawColor(Color.WHITE) }
        val png = ByteArrayOutputStream().also { image.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        AgentNotes.store(context).saveNote(
            AgentNote(noteId = pageId, title = "Paper · page 3", imageWidth = WIDTH, imageHeight = HEIGHT, mediaType = "image/png",
                origin = StudyPages.origin(3, 12, "Paper")),
            png,
        )
        try {
            ActivityScenario.launch<AgentNoteActivity>(AgentNoteActivity.intent(context, pageId)).use { scenario ->
                lateinit var model: AgentNoteViewModel
                awaitCondition("the page is shown") {
                    var ready = false
                    scenario.onActivity { ready = it.canvas().bitmap != null }
                    ready
                }
                scenario.onActivity { activity ->
                    model = AgentNoteActivity::class.java.getDeclaredField("viewModel").apply { isAccessible = true }.get(activity) as AgentNoteViewModel
                }
                assertTrue(model.addPicture(com.gitlab.mudlej.MjPdfReader.data.glasses.GlassesPhoto(bytes, "PHONE_a")))
                assertTrue(model.addPicture(com.gitlab.mudlej.MjPdfReader.data.glasses.GlassesPhoto(bytes, "GALLERY_b")))
                awaitCondition("both pictures are in the strip") {
                    var shown = false
                    scenario.onActivity { shown = it.findViewById<android.view.ViewGroup>(R.id.agentNoteAttachments).childCount == 3 }
                    shown
                }
                scenario.onActivity { it.findViewById<View>(R.id.agentNoteSend).performClick() }
                awaitCondition("the page is sent") { api.created.isNotEmpty() }
            }
            val sent = api.created.single()
            assertEquals("image/jpeg", sent.mediaType)
            // The page, then the two pictures at its width: 500 × 200 each becomes WIDTH × WIDTH·2/5.
            assertEquals(WIDTH, sent.imageWidth)
            assertEquals(HEIGHT + 2 * (16 + WIDTH * 2 / 5), sent.imageHeight)
            assertEquals("Under the page, one under the other: a photo from my phone; a picture from my phone's gallery.", sent.message)
        } finally {
            AgentNotes.store(context).deleteNote(pageId)
            api.created.forEach { AgentNotes.store(context).deleteNote(it.noteId) }
        }
    }

    /**
     * Who answers a page from the reader can be a new session: Send starts it with the page, as the Mac's
     * New Session ▸ Antigravity does, and the chip goes back to any agent. Screen: /data/local/tmp/agent-note-new-sessions.png.
     */
    @Test fun aPageCanStartANewAntigravitySession() {
        val pageId = "test-${TestRunIdentity.id}-antigravity-page"
        val image = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888).apply { Canvas(this).drawColor(Color.WHITE) }
        val png = ByteArrayOutputStream().also { image.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        AgentNotes.store(context).saveNote(
            AgentNote(noteId = pageId, title = "Paper · page 3", imageWidth = WIDTH, imageHeight = HEIGHT, mediaType = "image/png",
                origin = StudyPages.origin(3, 12, "Paper")),
            png,
        )
        fun views(): List<View> = android.view.inspector.WindowInspector.getGlobalWindowViews()
        fun choiceList(): android.widget.ListView? = views().firstNotNullOfOrNull { root ->
            fun find(view: View): android.widget.ListView? = (view as? android.widget.ListView)?.takeIf { it.isShown }
                ?: (view as? android.view.ViewGroup)?.let { group -> (0 until group.childCount).firstNotNullOfOrNull { find(group.getChildAt(it)) } }
            find(root)
        }
        fun ActivityScenario<AgentNoteActivity>.chip(): String {
            var text = ""
            onActivity { text = it.findViewById<TextView>(R.id.agentNoteAnsweredBy).text.toString() }
            return text
        }
        try {
            ActivityScenario.launch<AgentNoteActivity>(AgentNoteActivity.intent(context, pageId)).use { scenario ->
                awaitCondition("the page is shown with Any agent") { scenario.chip() == "Any agent" }
                scenario.onActivity { it.findViewById<View>(R.id.agentNoteAnsweredByRow).performClick() }
                var entries = emptyList<String>()
                awaitCondition("the choices are listed") {
                    scenario.onActivity { entries = choiceList()?.let { list -> (0 until list.count).map { i -> list.getItemAtPosition(i).toString() } }.orEmpty() }
                    entries.isNotEmpty()
                }
                assertEquals(listOf("A new Claude Code session", "A new Codex session", "A new Antigravity session"), entries.subList(1, 4))
                assertTrue(entries.contains("Agent Study · Claude"))
                SystemClock.sleep(800)
                InstrumentationRegistry.getInstrumentation().uiAutomation
                    .executeShellCommand("screencap -p /data/local/tmp/agent-note-new-sessions.png").close()
                SystemClock.sleep(1_000)
                scenario.onActivity {
                    val list = choiceList()!!
                    val index = entries.indexOf("A new Antigravity session")
                    list.performItemClick(list.getChildAt(index), index, list.getItemIdAtPosition(index))
                }
                awaitCondition("Antigravity chosen") { scenario.chip() == "A new Antigravity session" }
                scenario.onActivity {
                    it.findViewById<TextView>(R.id.agentNoteCommentField).text = "What is this lemma for?"
                    it.findViewById<View>(R.id.agentNoteSend).performClick()
                }
                awaitCondition("the page starts a new session") { api.created.isNotEmpty() }
                val sent = api.created.single()
                assertNotEquals(pageId, sent.noteId)
                assertEquals(StudySessionStart.ANTIGRAVITY, sent.origin?.get("agent")?.asString)
                assertTrue(sent.origin!!.get("start_session").asBoolean)
                assertEquals("computer", sent.origin?.get("where")?.asString)
                assertNull(sent.origin?.get("conversation_id"))
                assertTrue(sent.message!!.contains("What is this lemma for?"))
                awaitCondition("the chip goes back to any agent") { scenario.chip() == "Any agent" }
            }
        } finally {
            StudySessionStart.setAgent(context, StudySessionStart.CLAUDE)
            AgentNotes.store(context).deleteNote(pageId)
            api.created.forEach { AgentNotes.store(context).deleteNote(it.noteId) }
        }
    }

    @Test fun drawUndoRedoAndSendTheComposite() {
        ActivityScenario.launch<AgentNoteActivity>(AgentNoteActivity.intent(context, noteId)).use { scenario ->
            awaitCondition("the note is shown") {
                var ready = false
                scenario.onActivity { ready = it.canvas().bitmap != null && it.canvas().width > 0 }
                ready
            }
            scenario.onActivity { activity ->
                val canvas = activity.canvas()
                // performClick ignores isEnabled, so check that Send is really tappable.
                assertTrue("Send is enabled", activity.findViewById<View>(R.id.agentNoteSend).isEnabled)
                // A new note opens in Scroll: one finger draws nothing.
                drag(canvas, 0.2f, 0.4f, 0.8f, 0.45f)
                val document = canvas.document!!
                assertTrue(document.isEmpty)

                activity.findViewById<View>(R.id.agentNotePen).performClick()
                drag(canvas, 0.2f, 0.4f, 0.8f, 0.45f)
                assertEquals(1, document.strokes.size)
                val stroke = document.strokes.single()
                assertEquals(AnnotationTool.PEN, stroke.tool)
                // Touches are mapped into image pixels.
                assertTrue(stroke.points.indices.step(2).all { stroke.points[it] in 0f..WIDTH.toFloat() })
                assertTrue(stroke.points[0] < stroke.points[stroke.points.size - 2])
                assertTrue(stroke.pointCount >= 2)

                activity.findViewById<View>(R.id.agentNoteUndo).performClick()
                assertTrue(document.isEmpty)
                activity.findViewById<View>(R.id.agentNoteRedo).performClick()
                assertEquals(1, document.strokes.size)

                activity.findViewById<View>(R.id.agentNoteHighlighter).performClick()
                drag(canvas, 0.2f, 0.6f, 0.7f, 0.6f)
                assertEquals(AnnotationTool.HIGHLIGHTER, document.strokes.last().tool)

                // The eraser removes the highlighter it crosses.
                activity.findViewById<View>(R.id.agentNoteEraser).performClick()
                drag(canvas, 0.5f, 0.55f, 0.5f, 0.65f)
                assertEquals(listOf(AnnotationTool.PEN), document.strokes.map { it.tool })

                activity.findViewById<View>(R.id.agentNoteSend).performClick()
            }
            awaitCondition("the reply is sent") { api.posted.isNotEmpty() }
            // The note stays open after sending, with the drawing, until the agent answers.
            awaitCondition("the note shows it was sent") {
                var state: CharSequence? = null
                scenario.onActivity { state = it.findViewById<android.widget.TextView>(R.id.agentNoteStateLine).text }
                state?.toString()?.startsWith("Sent") == true || state?.toString()?.startsWith("Saved") == true
            }
            assertEquals(Lifecycle.State.RESUMED, scenario.state)
            scenario.onActivity { assertEquals(1, it.canvas().document!!.strokes.size) }
        }
        // The live loop may send the queued reply too; the server dedupes by reply_id.
        assertEquals(1, api.posted.map { it.replyId }.toSet().size)
        val posted = api.posted.first()
        assertEquals(noteId, posted.noteId)
        val bitmap = BitmapFactory.decodeByteArray(posted.image, 0, posted.image.size)
        assertNotNull(bitmap)
        assertEquals(WIDTH, bitmap.width)
        assertEquals(HEIGHT, bitmap.height)
        // Something was drawn on the white page.
        var dark = 0
        for (x in 0 until WIDTH step 4) for (y in 0 until HEIGHT step 4) if (Color.red(bitmap.getPixel(x, y)) < 128) dark++
        assertTrue("dark pixels: $dark", dark > 10)
        val strokes = JsonParser.parseString(posted.strokes).asJsonObject
        assertEquals(1, strokes["schema_version"].asInt)
        assertEquals(WIDTH, strokes["image_width"].asInt)
        assertEquals(HEIGHT, strokes["source_height"].asInt)
        assertEquals(1, strokes.getAsJsonArray("strokes").size())
        val store = AgentNotes.store(context)
        val reply = store.replies(noteId).single()
        assertTrue(reply.sent)
        assertFalse(store.pendingReplies().any { it.noteId == noteId })
        assertTrue("opened" in api.receipts)
    }

    @Test fun theNoteStaysUsableWhileTheReplyIsOnItsWay() {
        val release = java.util.concurrent.CountDownLatch(1)
        api.hold = release
        ActivityScenario.launch<AgentNoteActivity>(AgentNoteActivity.intent(context, noteId)).use { scenario ->
            awaitCondition("the note is shown") {
                var ready = false
                scenario.onActivity { ready = it.canvas().bitmap != null && it.canvas().width > 0 }
                ready
            }
            scenario.onActivity { activity ->
                activity.findViewById<EditText>(R.id.agentNoteCommentField).setText("First reply")
                activity.findViewById<View>(R.id.agentNotePen).performClick()
                drag(activity.canvas(), 0.2f, 0.3f, 0.8f, 0.35f)
                activity.findViewById<View>(R.id.agentNoteSend).performClick()
                // The comment went with the reply: the field is free for the next one at once.
                assertEquals("", activity.findViewById<EditText>(R.id.agentNoteCommentField).text.toString())
            }
            awaitCondition("the reply is on its way") {
                var state: CharSequence? = null
                scenario.onActivity { state = it.findViewById<android.widget.TextView>(R.id.agentNoteStateLine).text }
                state?.toString()?.contains("Sending") == true
            }
            scenario.onActivity { activity ->
                // Only Send waits: no spinner over the note, the drawing and the comment stay usable.
                assertFalse("Send waits", activity.findViewById<View>(R.id.agentNoteSend).isEnabled)
                assertEquals(View.GONE, activity.findViewById<View>(R.id.agentNoteProgress).visibility)
                assertTrue("drawing", activity.canvas().isEnabled)
                val field = activity.findViewById<EditText>(R.id.agentNoteCommentField)
                assertTrue("comment", field.isEnabled)
                field.setText("Next one")
                drag(activity.canvas(), 0.2f, 0.7f, 0.8f, 0.75f)
            }
            release.countDown()
            awaitCondition("the reply is sent") { api.posted.isNotEmpty() }
            awaitCondition("Send is back") {
                var enabled = false
                scenario.onActivity { enabled = it.findViewById<View>(R.id.agentNoteSend).isEnabled }
                enabled
            }
            scenario.onActivity { activity ->
                // What was typed and drawn meanwhile stays for the next reply.
                assertEquals("Next one", activity.findViewById<EditText>(R.id.agentNoteCommentField).text.toString())
                assertEquals(2, activity.canvas().document!!.strokes.size)
            }
        }
        // The reply is what was there when Send was pressed: its comment and its one stroke.
        assertEquals(1, api.posted.map { it.replyId }.toSet().size)
        val posted = api.posted.first()
        assertEquals("First reply", posted.message)
        assertEquals(1, JsonParser.parseString(posted.strokes).asJsonObject.getAsJsonArray("strokes").size())
    }

    @Test fun backOnANoteNoReaderArrowShowedGoesBackToTheDocumentReadLast() {
        // A PDF open in a reader tab, then the note opened from elsewhere (the list, a notification):
        // Back brings the document to the front again.
        val pdf = java.io.File(com.gitlab.mudlej.MjPdfReader.data.render.PhoneRenderQueue.defaultCanonicalPdfDirectory(),
            "back-to-document-${TestRunIdentity.id}.pdf")
        try {
            val document = android.graphics.pdf.PdfDocument()
            try {
                val page = document.startPage(android.graphics.pdf.PdfDocument.PageInfo.Builder(600, 800, 1).create())
                page.canvas.drawText("The document read last", 45f, 65f, android.graphics.Paint().apply { textSize = 18f })
                document.finishPage(page)
                pdf.parentFile!!.mkdirs()
                pdf.outputStream().use(document::writeTo)
            } finally { document.close() }
            val readerIntent = Intent(context, com.gitlab.mudlej.MjPdfReader.ui.reader.MainActivity::class.java).apply {
                action = Intent.ACTION_VIEW
                setDataAndType(android.net.Uri.fromFile(pdf), "application/pdf")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            ActivityScenario.launch<com.gitlab.mudlej.MjPdfReader.ui.reader.MainActivity>(readerIntent).use { reader ->
                var readerTask = -1
                reader.onActivity { readerTask = it.taskId }
                awaitCondition("the reader tab is the document read last") { ReaderNoteHistory.lastReaderTaskId == readerTask }
                ActivityScenario.launch<AgentNoteActivity>(AgentNoteActivity.intent(context, noteId)).use { scenario ->
                    fun backItem(activity: AgentNoteActivity): android.view.MenuItem {
                        val menu = activity.findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.agentNoteToolbar).menu
                        return (0 until menu.size()).map { menu.getItem(it) }.single { it.title == activity.getString(R.string.nav_back) }
                    }
                    awaitCondition("Back is offered on the note") {
                        var enabled = false
                        scenario.onActivity { enabled = backItem(it).isEnabled }
                        enabled
                    }
                    scenario.onActivity { it.onOptionsItemSelected(backItem(it)) }
                    awaitCondition("the document is in front again") { reader.state == Lifecycle.State.RESUMED }
                }
            }
        } finally {
            pdf.delete()
        }
    }

    /**
     * A note opened from the list that the reader's Agent notes button opened: tapping the PDF's tab shows the PDF,
     * not the list left over it; Back from the note still leads to the list.
     */
    @Test fun thePdfsTabShowsThePdfNotTheListOpenedOverIt() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val stem = "tab-over-list-${TestRunIdentity.id}"
        val pdf = java.io.File(com.gitlab.mudlej.MjPdfReader.data.render.PhoneRenderQueue.defaultCanonicalPdfDirectory(), "$stem.pdf")
        fun resumed(): android.app.Activity? {
            var found: android.app.Activity? = null
            instrumentation.runOnMainSync {
                found = androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                    .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).firstOrNull()
            }
            return found
        }
        var note: AgentNoteActivity? = null
        try {
            val document = android.graphics.pdf.PdfDocument()
            try {
                val page = document.startPage(android.graphics.pdf.PdfDocument.PageInfo.Builder(600, 800, 1).create())
                page.canvas.drawText("Training experts separately", 45f, 65f, android.graphics.Paint().apply { textSize = 18f })
                document.finishPage(page)
                pdf.parentFile!!.mkdirs()
                pdf.outputStream().use(document::writeTo)
            } finally { document.close() }
            val readerIntent = Intent(context, com.gitlab.mudlej.MjPdfReader.ui.reader.MainActivity::class.java).apply {
                action = Intent.ACTION_VIEW
                setDataAndType(android.net.Uri.fromFile(pdf), "application/pdf")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            ActivityScenario.launch<com.gitlab.mudlej.MjPdfReader.ui.reader.MainActivity>(readerIntent).use { reader ->
                var readerTask = -1
                reader.onActivity { readerTask = it.taskId }
                awaitCondition("the PDF is shown") { ReaderNoteHistory.lastReaderTaskId == readerTask }
                reader.onActivity { assertTrue(it.findViewById<View>(R.id.actionbarAgentNotes).performClick()) }
                awaitCondition("the list opens over the PDF") { (resumed() as? AgentNotesListActivity)?.taskId == readerTask }
                val list = resumed() as AgentNotesListActivity
                fun openNoteFromTheList(): AgentNoteActivity {
                    instrumentation.runOnMainSync { list.startActivity(AgentNoteActivity.intent(list, noteId)) }
                    awaitCondition("the note opens") { resumed() is AgentNoteActivity }
                    return (resumed() as AgentNoteActivity).also { note = it }
                }
                assertNotEquals("the note is a tab of its own", readerTask, openNoteFromTheList().taskId)
                // Back from the note leads to the list, as before.
                instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
                awaitCondition("Back leads to the list") { resumed() === list }

                val shown = openNoteFromTheList()
                var pdfTab = -1
                awaitCondition("the PDF's tab is on the note") {
                    instrumentation.runOnMainSync {
                        val tabs = shown.findViewById<com.google.android.material.tabs.TabLayout>(R.id.agentNoteTabs)
                        pdfTab = (0 until tabs.tabCount).firstOrNull { index ->
                            tabs.getTabAt(index)?.let { "${it.contentDescription} ${it.text}".contains(stem) } == true
                        } ?: -1
                    }
                    pdfTab >= 0
                }
                instrumentation.runOnMainSync {
                    shown.findViewById<com.google.android.material.tabs.TabLayout>(R.id.agentNoteTabs).getTabAt(pdfTab)!!.select()
                }
                awaitCondition("the PDF is in front") { reader.state == Lifecycle.State.RESUMED }
                assertTrue("the list over the PDF closed", list.isFinishing || list.isDestroyed)
            }
        } finally {
            note?.let { shown -> instrumentation.runOnMainSync { if (!shown.isFinishing) shown.finish() } }
            pdf.delete()
        }
    }

    /**
     * A viewer with no document ("Pick File", as the viewer button opens when no reader is open) is no document to go
     * back to (Back on the note led to it, and there the person was stuck): Back stays dimmed.
     */
    @Test fun anEmptyViewerIsNoDocumentToGoBackTo() {
        ReaderNoteHistory.lastReaderTaskId?.let(ReaderNoteHistory::readerClosed)
        val empty = Intent(context, com.gitlab.mudlej.MjPdfReader.ui.reader.MainActivity::class.java)
            .putExtra(com.gitlab.mudlej.MjPdfReader.ui.reader.ReaderSessionNavigation.EXTRA_SHOW_EMPTY_VIEWER, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ActivityScenario.launch<com.gitlab.mudlej.MjPdfReader.ui.reader.MainActivity>(empty).use { viewer ->
            var viewerTask = -1
            viewer.onActivity { viewerTask = it.taskId }
            awaitCondition("the empty viewer is on screen") { viewer.state == Lifecycle.State.RESUMED }
            SystemClock.sleep(500)
            assertTrue("the empty viewer is not the document read last", ReaderNoteHistory.lastReaderTaskId != viewerTask)
            ActivityScenario.launch<AgentNoteActivity>(AgentNoteActivity.intent(context, noteId)).use { scenario ->
                awaitCondition("the note is shown") {
                    var ready = false
                    scenario.onActivity { ready = it.canvas().bitmap != null && it.canvas().width > 0 }
                    ready
                }
                scenario.onActivity { activity ->
                    val menu = activity.findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.agentNoteToolbar).menu
                    val back = (0 until menu.size()).map { menu.getItem(it) }.single { it.title == activity.getString(R.string.nav_back) }
                    assertFalse("Back has nowhere to go", back.isEnabled)
                    activity.onOptionsItemSelected(back)
                }
                SystemClock.sleep(1_000)
                assertEquals("the note stays in front", Lifecycle.State.RESUMED, scenario.state)
            }
        }
    }

    /** The viewer button with no reader open but a note tab: the note comes back, not an empty viewer (7 Dec 2026). */
    @Test fun theViewerButtonBringsBackANoteTabRatherThanAnEmptyViewer() {
        val tasks = { context.getSystemService(android.app.ActivityManager::class.java).appTasks }
        fun readers() = tasks().filter { it.taskInfo.baseActivity?.className == com.gitlab.mudlej.MjPdfReader.ui.reader.MainActivity::class.java.name }
        readers().forEach { runCatching { it.finishAndRemoveTask() } }
        awaitCondition("no reader is open") { readers().isEmpty() }
        ActivityScenario.launch<AgentNoteActivity>(AgentNoteActivity.intent(context, noteId)).use { note ->
            awaitCondition("the note is shown") { note.state == Lifecycle.State.RESUMED }
            ActivityScenario.launch(com.gitlab.mudlej.MjPdfReader.ui.home.HomeActivity::class.java).use { home ->
                awaitCondition("Home is in front") { home.state == Lifecycle.State.RESUMED && note.state != Lifecycle.State.RESUMED }
                home.onActivity { com.gitlab.mudlej.MjPdfReader.ui.reader.ReaderSessionNavigation.open(it) }
                awaitCondition("the note is in front again") { note.state == Lifecycle.State.RESUMED }
                SystemClock.sleep(500)
                assertTrue("no empty viewer was opened", readers().isEmpty())
            }
        }
    }

    @Test fun numberToolDropsNumberedMarkersThatAreSent() {
        // No document read before: Back has nowhere to go.
        ReaderNoteHistory.lastReaderTaskId?.let(ReaderNoteHistory::readerClosed)
        ActivityScenario.launch<AgentNoteActivity>(AgentNoteActivity.intent(context, noteId)).use { scenario ->
            awaitCondition("the note is shown") {
                var ready = false
                scenario.onActivity { ready = it.canvas().bitmap != null && it.canvas().width > 0 }
                ready
            }
            scenario.onActivity { activity ->
                val canvas = activity.canvas()
                val document = canvas.document!!
                val number = activity.findViewById<View>(R.id.agentNoteNumber)
                assertTrue("Number is enabled", number.isEnabled)
                number.performClick()
                assertEquals(AnnotationCanvasView.Mode.NUMBER, canvas.mode)
                // The comment field sits in the tools next to undo/redo.
                assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.agentNoteCommentField).visibility)
                // The bar keeps one shape: the notes pager, then Back and Forward (dimmed: no reader tab
                // showed this note and no document was read before), and Agent notes in the menu.
                val menu = activity.findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.agentNoteToolbar).menu
                val titles = (0 until menu.size()).map { menu.getItem(it) }
                listOf(activity.getString(R.string.nav_back), activity.getString(R.string.nav_forward)).forEach { arrow ->
                    val item = titles.single { it.title == arrow }
                    assertTrue("$arrow is in the bar", item.isVisible)
                    assertFalse("$arrow is dimmed", item.isEnabled)
                }
                assertTrue(titles.any { it.title == activity.getString(R.string.agent_notes) })
                assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.agentNotePrevious).visibility)
                assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.agentNoteNext).visibility)
                // Android 16 draws edge to edge whatever the theme says: the title bar starts below the status bar.
                val toolbar = activity.findViewById<View>(R.id.agentNoteToolbar)
                val barsTop = androidx.core.view.ViewCompat.getRootWindowInsets(toolbar)!!.getInsets(
                    androidx.core.view.WindowInsetsCompat.Type.systemBars() or androidx.core.view.WindowInsetsCompat.Type.displayCutout(),
                ).top
                val location = IntArray(2).also(toolbar::getLocationOnScreen)
                assertTrue("title bar top ${location[1]} under the status bar ($barsTop)", location[1] >= barsTop)

                tap(canvas, 0.3f, 0.3f)
                tap(canvas, 0.7f, 0.6f)
                assertEquals(listOf(1, 2), document.markers.map { it.number })
                assertTrue(document.markers.all { it.color == AgentNoteViewModel.INK })
                // Touches are mapped into image pixels.
                assertTrue(document.markers[0].x in 0f..WIDTH.toFloat() && document.markers[0].x < document.markers[1].x)
                assertTrue(document.markers[0].y < document.markers[1].y)
                assertTrue(document.strokes.isEmpty())

                // A drag pans instead of adding a marker.
                drag(canvas, 0.5f, 0.7f, 0.5f, 0.3f)
                assertEquals(2, document.markers.size)

                // Undo and redo cover the markers.
                activity.findViewById<View>(R.id.agentNoteUndo).performClick()
                assertEquals(listOf(1), document.markers.map { it.number })
                activity.findViewById<View>(R.id.agentNoteRedo).performClick()
                assertEquals(listOf(1, 2), document.markers.map { it.number })

                activity.findViewById<View>(R.id.agentNoteSend).performClick()
            }
            awaitCondition("the reply is sent") { api.posted.isNotEmpty() }
        }
        val posted = api.posted.first()
        val strokes = JsonParser.parseString(posted.strokes).asJsonObject
        val markers = strokes.getAsJsonArray("markers")
        assertEquals(2, markers.size())
        assertEquals(listOf(1, 2), markers.map { it.asJsonObject["number"].asInt })
        assertEquals("#000000", markers[0].asJsonObject["color"].asString)
        assertEquals(0, strokes.getAsJsonArray("strokes").size())
        // The composite shows the black markers around their positions.
        val bitmap = BitmapFactory.decodeByteArray(posted.image, 0, posted.image.size)
        assertEquals(WIDTH, bitmap.width)
        for (marker in markers) {
            val x = marker.asJsonObject["x"].asFloat.toInt()
            val y = marker.asJsonObject["y"].asFloat.toInt()
            var dark = 0
            for (dx in -10..10) for (dy in -10..10) {
                val pixel = bitmap.getPixel((x + dx).coerceIn(0, WIDTH - 1), (y + dy).coerceIn(0, HEIGHT - 1))
                if (Color.red(pixel) < 80 && Color.green(pixel) < 80 && Color.blue(pixel) < 80) dark++
            }
            assertTrue("dark pixels around marker at $x,$y: $dark", dark > 100)
        }
    }

    /** The hand only moves the note: a quick drag, and a drag after holding still, draw nothing. */
    @Test fun scrollModeNeverDrawsEvenAfterAHold() {
        ActivityScenario.launch<AgentNoteActivity>(AgentNoteActivity.intent(context, noteId)).use { scenario ->
            awaitCondition("the note is shown") {
                var ready = false
                scenario.onActivity { ready = it.canvas().bitmap != null && it.canvas().width > 0 }
                ready
            }
            lateinit var canvas: AnnotationCanvasView
            scenario.onActivity { activity ->
                canvas = activity.canvas()
                // A new note opens in Scroll; a quick drag only moves the view.
                assertEquals(AnnotationCanvasView.Mode.SCROLL, canvas.mode)
                drag(canvas, 0.3f, 0.6f, 0.7f, 0.4f)
                assertTrue(canvas.document!!.strokes.isEmpty())
            }
            // Pressing still for a moment, then dragging, still only moves the view.
            val down = SystemClock.uptimeMillis()
            fun event(action: Int, fx: Float, fy: Float) = scenario.onActivity {
                MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, fx * canvas.width, fy * canvas.height, 0).also { e ->
                    canvas.dispatchTouchEvent(e)
                    e.recycle()
                }
            }
            event(MotionEvent.ACTION_DOWN, 0.2f, 0.5f)
            Thread.sleep(600)
            for (i in 1..10) event(MotionEvent.ACTION_MOVE, 0.2f + 0.05f * i, 0.5f)
            event(MotionEvent.ACTION_UP, 0.7f, 0.5f)
            scenario.onActivity {
                assertTrue(canvas.document!!.strokes.isEmpty())
                assertEquals(AnnotationCanvasView.Mode.SCROLL, canvas.mode)
            }
        }
    }

    private fun screenRect(view: View): android.graphics.Rect {
        val at = IntArray(2).also(view::getLocationOnScreen)
        return android.graphics.Rect(at[0], at[1], at[0] + view.width, at[1] + view.height)
    }

    /** Pictures of the message box: /data/local/tmp/agent-note-composer-<shape>.png. */
    private fun composerPicture(shape: String) {
        SystemClock.sleep(800)
        InstrumentationRegistry.getInstrumentation().uiAutomation
            .executeShellCommand("screencap -p /data/local/tmp/agent-note-composer-$shape.png").close()
        SystemClock.sleep(800)
    }

    /** + · comment (one line) · Send on one row. */
    private fun composerFolded(activity: AgentNoteActivity): Boolean {
        val field = activity.findViewById<EditText>(R.id.agentNoteCommentField)
        val add = screenRect(activity.findViewById(R.id.agentNoteAdd))
        val send = screenRect(activity.findViewById(R.id.agentNoteSend))
        val comment = screenRect(field)
        return field.maxLines == 1 && field.minLines == 1 && !field.isLayoutRequested &&
            add.right <= comment.left && comment.right <= send.left &&
            kotlin.math.abs(send.centerY() - comment.centerY()) <= 2 && kotlin.math.abs(add.centerY() - comment.centerY()) <= 2
    }

    /** The comment across the whole box, two to five lines, + and Send under it. */
    private fun composerOpen(activity: AgentNoteActivity): Boolean {
        val field = activity.findViewById<EditText>(R.id.agentNoteCommentField)
        val box = activity.findViewById<View>(R.id.agentNoteComposer)
        val comment = screenRect(field)
        val inside = screenRect(box).apply { inset(box.paddingLeft, 0) }
        return field.minLines == 2 && field.maxLines == 5 && field.hasFocus() && !box.isLayoutRequested &&
            comment.left == inside.left && comment.right == inside.right &&
            listOf(R.id.agentNoteAdd, R.id.agentNoteSend).all { screenRect(activity.findViewById(it)).top >= comment.bottom }
    }

    @Test fun commentIsTypedInlineWhileDrawingAndSentAsTheMessage() {
        ActivityScenario.launch<AgentNoteActivity>(AgentNoteActivity.intent(context, noteId)).use { scenario ->
            awaitCondition("the note is shown") {
                var ready = false
                scenario.onActivity { ready = it.canvas().bitmap != null && it.canvas().width > 0 }
                ready
            }
            scenario.onActivity { activity ->
                val canvas = activity.canvas()
                val field = activity.findViewById<EditText>(R.id.agentNoteCommentField)
                // The field is part of the screen, under the note, not a dialog over it.
                assertEquals(View.VISIBLE, field.visibility)
                assertTrue(field.isShown)
                val canvasBottom = IntArray(2).also(canvas::getLocationOnScreen)[1] + canvas.height
                assertTrue("field below the note", IntArray(2).also(field::getLocationOnScreen)[1] >= canvasBottom)
                // As in Claude's app (10 Dec 2026): one line, + · comment · Send, until the comment is tapped.
                assertTrue("folded at first", composerFolded(activity))
            }
            composerPicture("folded")
            scenario.onActivity { activity ->
                activity.findViewById<EditText>(R.id.agentNoteCommentField).requestFocus()
            }
            // Tapped: the comment takes the whole width, two lines growing to five, + and Send under it.
            awaitCondition("the box opens while writing") {
                var open = false
                scenario.onActivity { open = composerOpen(it) }
                open
            }
            composerPicture("open")
            scenario.onActivity { activity ->
                val canvas = activity.canvas()
                val field = activity.findViewById<EditText>(R.id.agentNoteCommentField)
                field.setText("Line one\nline two")
                // Drawing and numbering while the comment is open keep the comment.
                activity.findViewById<View>(R.id.agentNotePen).performClick()
                drag(canvas, 0.2f, 0.4f, 0.8f, 0.45f)
                activity.findViewById<View>(R.id.agentNoteNumber).performClick()
                tap(canvas, 0.5f, 0.7f)
                activity.findViewById<View>(R.id.agentNoteScroll).performClick()
                assertEquals(1, canvas.document!!.strokes.size)
                assertEquals(1, canvas.document!!.markers.size)
                assertEquals("Line one\nline two", field.text.toString())

                // The keyboard pushes the tools up instead of covering them.
                val root = activity.findViewById<View>(android.R.id.content).let { (it as android.view.ViewGroup).getChildAt(0) }
                ViewCompat.dispatchApplyWindowInsets(
                    root,
                    WindowInsetsCompat.Builder()
                        .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, 700))
                        .setVisible(WindowInsetsCompat.Type.ime(), true)
                        .build(),
                )
                assertEquals(700, root.paddingBottom)
                assertTrue("still open with the keyboard", field.hasFocus() && field.maxLines == 5)
                ViewCompat.dispatchApplyWindowInsets(root, WindowInsetsCompat.Builder().build())
                assertEquals(0, root.paddingBottom)
            }
            // The keyboard went away: the box folds back to one line, the comment kept.
            awaitCondition("the box folds back to one line") {
                var folded = false
                scenario.onActivity { folded = composerFolded(it) }
                folded
            }
            scenario.onActivity { activity ->
                assertEquals("Line one\nline two", activity.findViewById<EditText>(R.id.agentNoteCommentField).text.toString())
                activity.findViewById<View>(R.id.agentNoteSend).performClick()
            }
            awaitCondition("the reply is sent") { api.posted.isNotEmpty() }
            // A successful Send empties the field for the next reply.
            awaitCondition("the comment field is cleared") {
                var text: String? = null
                scenario.onActivity { text = it.findViewById<EditText>(R.id.agentNoteCommentField).text.toString() }
                text == ""
            }
        }
        assertEquals("Line one\nline two", api.posted.first().message)
    }

    @Test fun aPhoneThatDoesNotReceiveNeverAsksTheInboxButStillOpensANote() {
        instrumentation.runOnMainSync { AgentNotesReceiving.set(context, false) }
        // A request already open when the switch went off may still finish.
        SystemClock.sleep(1_000)
        api.inboxCalls.set(0)
        ActivityScenario.launch<AgentNoteActivity>(AgentNoteActivity.intent(context, noteId)).use { scenario ->
            awaitCondition("the note is shown") {
                var ready = false
                scenario.onActivity { ready = it.canvas().bitmap != null && it.canvas().width > 0 }
                ready
            }
            // Opening the note would start the listener and the loop; off, neither runs.
            SystemClock.sleep(2_000)
            assertFalse("live loop off", AgentNoteInbox.running)
            assertFalse("study listener off", listenerRunning())
            assertEquals(0, api.inboxCalls.get())
            assertTrue("opened" in api.receipts)

            // Back on: the loop starts at once while the note is open.
            instrumentation.runOnMainSync { AgentNotesReceiving.set(context, true) }
            awaitCondition("the live loop runs again") { AgentNoteInbox.running }
        }
    }

    @Test fun aNewNoteWaitsBehindTheDotInsteadOfReplacingTheNoteOnScreen() {
        val firstId = UUID.randomUUID().toString()
        val secondId = UUID.randomUUID().toString()
        val store = AgentNotes.store(context)
        val png = store.imageFile(noteId)!!.readBytes()
        val first = AgentNote(noteId = firstId, sequence = 2, title = "First new ${TestRunIdentity.id}", imageWidth = WIDTH, imageHeight = HEIGHT, mediaType = "image/png")
        val second = AgentNote(noteId = secondId, sequence = 3, title = "Second new ${TestRunIdentity.id}", imageWidth = WIDTH, imageHeight = HEIGHT, mediaType = "image/png")
        store.saveNote(first, png)
        store.saveNote(second, png)
        try {
            ActivityScenario.launch<AgentNoteActivity>(AgentNoteActivity.intent(context, noteId)).use { scenario ->
                awaitCondition("the note is shown") {
                    var ready = false
                    scenario.onActivity { ready = it.canvas().bitmap != null && it.canvas().width > 0 }
                    ready
                }
                // No "New note" button: a dot on Agent notes, whose tap opens the note.
                val dot = { var visible = false; scenario.onActivity { visible = it.findViewById<View>(R.id.agentNoteAllNotesDot).isShown }; visible }
                val said = { var text = ""; scenario.onActivity { text = it.findViewById<View>(R.id.agentNoteAllNotes).contentDescription.toString() }; text }
                val tap = { scenario.onActivity { it.findViewById<View>(R.id.agentNoteAllNotes).performClick() } }
                val shown = { var id: String? = null; scenario.onActivity { id = it.shownNoteId }; id }
                assertFalse("nothing waits yet", dot())
                assertEquals("Agent notes", said())

                // Two notes arrive: the note being read stays, and the dot says so.
                instrumentation.runOnMainSync { AgentNoteInbox.deliver(context, listOf(first, second)) }
                awaitCondition("the dot shows both") { dot() && said() == "Agent notes: 2 new notes" }
                assertEquals(noteId, shown())
                scenario.onActivity { activity ->
                    val menu = activity.findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.agentNoteToolbar).menu
                    assertTrue("no New note in the bar", (0 until menu.size()).none { menu.getItem(it).title.toString().contains("new note", ignoreCase = true) })
                }
                SystemClock.sleep(800)
                instrumentation.uiAutomation.executeShellCommand("screencap -p /data/local/tmp/agent-note-dot.png").close()
                SystemClock.sleep(1_000)

                // A tap opens the oldest; the dot stays for the other.
                tap()
                awaitCondition("the first new note is on screen") { shown() == firstId }
                awaitCondition("one note still waits") { dot() && said() == "Agent notes: New note" }
                tap()
                awaitCondition("the second new note is on screen") { shown() == secondId }
                awaitCondition("nothing waits any more") { !dot() && said() == "Agent notes" }
                // Back to the note it started on: the scenario knows the activity by that intent.
                scenario.onActivity { it.startActivity(AgentNoteActivity.intent(it, noteId)) }
                awaitCondition("the first note is back") { shown() == noteId }
            }
        } finally {
            AgentNoteInbox.opened(firstId)
            AgentNoteInbox.opened(secondId)
            store.deleteNote(firstId)
            store.deleteNote(secondId)
        }
    }

    @Suppress("DEPRECATION")
    private fun listenerRunning(): Boolean =
        context.getSystemService(android.app.ActivityManager::class.java).getRunningServices(Int.MAX_VALUE)
            .any { it.service.className == AgentStudyListenerService::class.java.name && it.service.packageName == context.packageName }

    private fun AgentNoteActivity.canvas() = findViewById<AnnotationCanvasView>(R.id.agentNoteCanvas)

    private fun drag(view: View, fromX: Float, fromY: Float, toX: Float, toY: Float) {
        val down = SystemClock.uptimeMillis()
        fun event(action: Int, fx: Float, fy: Float, time: Long) =
            MotionEvent.obtain(down, time, action, fx * view.width, fy * view.height, 0).also {
                view.dispatchTouchEvent(it)
                it.recycle()
            }
        event(MotionEvent.ACTION_DOWN, fromX, fromY, down)
        val steps = 20
        for (i in 1..steps) {
            val t = i / steps.toFloat()
            event(MotionEvent.ACTION_MOVE, fromX + (toX - fromX) * t, fromY + (toY - fromY) * t, down + i * 10L)
        }
        event(MotionEvent.ACTION_UP, toX, toY, down + (steps + 1) * 10L)
    }

    private fun tap(view: View, x: Float, y: Float) {
        val down = SystemClock.uptimeMillis()
        for ((action, time) in listOf(MotionEvent.ACTION_DOWN to down, MotionEvent.ACTION_UP to down + 50)) {
            MotionEvent.obtain(down, time, action, x * view.width, y * view.height, 0).also {
                view.dispatchTouchEvent(it)
                it.recycle()
            }
        }
    }

    private fun awaitCondition(what: String, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 15_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return
            SystemClock.sleep(50)
        }
        fail("Timed out waiting until $what")
    }

    private companion object {
        const val WIDTH = 600
        const val HEIGHT = 900
    }
}
