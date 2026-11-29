// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.agentnotes

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.core.app.ActivityScenario
import com.gitlab.mudlej.MjPdfReader.BuildConfig
import com.gitlab.mudlej.MjPdfReader.R
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNote
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNoteInboxPage
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNoteLink
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNoteReply
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNotes
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNotesApi
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentStudyListenerService
import com.gitlab.mudlej.MjPdfReader.data.sync.ThoughtsLocalStore
import com.gitlab.mudlej.MjPdfReader.testing.TestRunIdentity
import com.gitlab.mudlej.MjPdfReader.ui.reader.MainActivity
import com.github.barteksc.pdfviewer.PDFView
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/**
 * A note's link to a place of a Library PDF (protocol/agent-notes.md "Links to a place in a PDF"):
 * tapping it opens the PDF at the link's page with the point near the top of the view and the
 * passage highlighted, until a tap or a few seconds. The PDF has two very tall pages, as a web
 * article saved as a PDF. Screens are saved to /data/local/tmp/note-place-*.png.
 */
class AgentNotePlaceLinkInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context get() = instrumentation.targetContext
    private val noteId by lazy { "test-${TestRunIdentity.id}-place-note" }
    private val stem = "note-place-${UUID.randomUUID()}"
    private val pdf by lazy { File(ThoughtsLocalStore.currentPdfs(), "$stem.pdf") }

    private class FakeApi : AgentNotesApi {
        override fun inbox(after: Long?, wait: Int, reviewCardId: String?, documentId: String?): AgentNoteInboxPage {
            Thread.sleep(500)
            return AgentNoteInboxPage(emptyList(), after ?: 0)
        }
        override fun list(documentId: String?, reviewCardId: String?, limit: Int) = emptyList<AgentNote>()
        override fun note(noteId: String) = AgentNote(noteId)
        override fun downloadImage(note: AgentNote) = throw java.io.IOException("not used")
        override fun downloadReplyImage(reply: AgentNoteReply) = throw java.io.IOException("not used")
        override fun receipt(noteId: String, state: String) = AgentNote(noteId, title = "Receipt")
        override fun postReply(noteId: String, replyId: String, imageBytes: ByteArray, mediaType: String, strokesJson: String?, message: String?) =
            throw java.io.IOException("not used")
        override fun delete(noteId: String) = Unit
    }

    @Before fun setUp() {
        check(context.packageName == "org.tbend.thoughts.sandbox" && BuildConfig.IS_TEST_ENVIRONMENT)
        AgentNotes.apiOverride = FakeApi()
        writeTallPdf()
        val image = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888).apply { Canvas(this).drawColor(Color.WHITE) }
        val png = ByteArrayOutputStream().also { image.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        // The passage: page 2 (index 1), 4200 points from its top; in PDF points y counts from the bottom.
        val href = "thoughts-pdf-link:$stem.pdf?page=1&x=$PASSAGE_LEFT&y=${PAGE_HEIGHT - PASSAGE_TOP}" +
            "&rect=$PASSAGE_LEFT,${PAGE_HEIGHT - PASSAGE_BOTTOM},$PASSAGE_RIGHT,${PAGE_HEIGHT - PASSAGE_TOP}"
        AgentNotes.store(context).saveNote(
            AgentNote(noteId = noteId, sequence = 1, title = "Place link ${TestRunIdentity.id}", message = "See the passage.",
                imageWidth = WIDTH, imageHeight = HEIGHT, mediaType = "image/png",
                links = listOf(AgentNoteLink(0f, 0f, 1f, 1f, href, "p. 2"))),
            png,
        )
    }

    @After fun tearDown() {
        instrumentation.runOnMainSync {
            ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                .plus(ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.PAUSED))
                .plus(ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.STOPPED))
                .filterIsInstance<MainActivity>().forEach(Activity::finishAndRemoveTask)
        }
        AgentNotes.apiOverride = null
        AgentNotes.store(context).deleteNote(noteId)
        context.stopService(Intent(context, AgentStudyListenerService::class.java))
        pdf.delete()
    }

    /** Two pages 600 × 6000 points, the passage's text on the second one. */
    private fun writeTallPdf() {
        val document = PdfDocument()
        try {
            for (number in 1..2) {
                val page = document.startPage(PdfDocument.PageInfo.Builder(PAGE_WIDTH, PAGE_HEIGHT, number).create())
                val paint = Paint().apply { textSize = 24f }
                page.canvas.drawText("Neutral page $number", 50f, 80f, paint)
                if (number == 2) page.canvas.drawText("The neutral passage the note points to.", PASSAGE_LEFT + 4f, PASSAGE_BOTTOM - 8f, paint)
                document.finishPage(page)
            }
            pdf.parentFile!!.mkdirs()
            pdf.outputStream().use(document::writeTo)
        } finally {
            document.close()
        }
    }

    /** Taps the note's link and waits for the reader to show the place. */
    private fun followTheLink(): MainActivity {
        ActivityScenario.launch<AgentNoteActivity>(AgentNoteActivity.intent(context, noteId)).use { scenario ->
            awaitCondition("the note is shown") {
                var ready = false
                scenario.onActivity { ready = it.findViewById<AnnotationCanvasView>(R.id.agentNoteCanvas).let { c -> c.bitmap != null && c.width > 0 } }
                ready
            }
            scenario.onActivity { activity -> tap(activity.findViewById(R.id.agentNoteCanvas), 0.5f, 0.5f) }
            var reader: MainActivity? = null
            awaitCondition("the reader shows the passage highlighted") {
                reader = resumedReader()
                var shown = false
                reader?.let { activity ->
                    instrumentation.runOnMainSync {
                        activity.setShowWhenLocked(true)
                        activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        shown = activity.pdfView().pageCount == 2 && activity.pdfView().placeHighlightOnScreen != null
                    }
                }
                shown
            }
            return reader!!
        }
    }

    @Test fun aNoteLinkOpensThePdfAtItsPlaceWithThePassageHighlighted() {
        val reader = followTheLink()
        screenshot("1-place")
        instrumentation.runOnMainSync {
            val view = reader.pdfView()
            assertEquals("the link's page", 1, view.currentPage)
            val passage = view.placeHighlightOnScreen
            assertNotNull(passage)
            assertPassageNearTheTop(view, passage!!)
            // The highlight is where the passage is: its width is the passage's share of the page.
            val pageWidth = view.getPageSize(1).width * view.zoom
            assertEquals((PASSAGE_RIGHT - PASSAGE_LEFT) / PAGE_WIDTH, passage.width() / pageWidth, 0.02f)
        }
        // The next tap ends the highlight.
        instrumentation.runOnMainSync { tap(reader.pdfView(), 0.5f, 0.7f) }
        awaitCondition("a tap ended the highlight") {
            var gone = false
            instrumentation.runOnMainSync { gone = reader.pdfView().placeHighlightOnScreen == null }
            gone
        }
        screenshot("2-after-tap")
    }

    @Test fun theHighlightEndsByItselfAfterAFewSeconds() {
        val reader = followTheLink()
        val shownAt = SystemClock.uptimeMillis()
        SystemClock.sleep(3_000)
        instrumentation.runOnMainSync { assertNotNull("still highlighted after 3 s", reader.pdfView().placeHighlightOnScreen) }
        awaitCondition("the highlight ended by itself", timeoutMs = 6_000) {
            var gone = false
            instrumentation.runOnMainSync { gone = reader.pdfView().placeHighlightOnScreen == null }
            gone
        }
        val lasted = SystemClock.uptimeMillis() - shownAt
        assertTrue("the highlight lasted about six seconds: $lasted ms", lasted in 4_500..8_000)
    }

    private fun assertPassageNearTheTop(view: PDFView, passage: RectF) {
        val height = view.height.toFloat()
        assertTrue("the passage is near the top of the view: $passage in a view $height high",
            passage.top >= 0f && passage.top <= height * 0.3f)
        assertTrue("the passage is in view across: $passage", passage.left >= 0f && passage.right <= view.width.toFloat())
    }

    private fun MainActivity.pdfView(): PDFView = findViewById(R.id.pdfView)

    private fun resumedReader(): MainActivity? {
        var found: MainActivity? = null
        instrumentation.runOnMainSync {
            found = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                .filterIsInstance<MainActivity>().firstOrNull()
        }
        return found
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

    private fun screenshot(name: String) {
        instrumentation.waitForIdleSync()
        SystemClock.sleep(500)
        instrumentation.uiAutomation.executeShellCommand("screencap -p /data/local/tmp/note-place-$name.png").close()
        SystemClock.sleep(500)
    }

    private fun awaitCondition(what: String, timeoutMs: Long = 20_000, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return
            SystemClock.sleep(100)
        }
        fail("Timed out waiting until $what")
    }

    private companion object {
        const val WIDTH = 600
        const val HEIGHT = 900
        const val PAGE_WIDTH = 600
        const val PAGE_HEIGHT = 6000
        const val PASSAGE_LEFT = 50f
        const val PASSAGE_RIGHT = 450f
        /** Points from the top of the page. */
        const val PASSAGE_TOP = 4200f
        const val PASSAGE_BOTTOM = 4240f
    }
}
