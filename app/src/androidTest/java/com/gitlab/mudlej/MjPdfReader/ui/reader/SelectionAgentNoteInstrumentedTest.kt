// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.reader

import android.app.Activity
import android.app.UiAutomation
import android.content.Intent
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.SystemClock
import android.view.WindowManager
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNotes
import com.gitlab.mudlej.MjPdfReader.data.render.PhoneRenderQueue
import com.gitlab.mudlej.MjPdfReader.databinding.ActivityMainBinding
import com.gitlab.mudlej.MjPdfReader.ui.agentnotes.AgentNoteActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/**
 * A selection in the reader offers Open in Agent Notes where Question… was: its page opens as an agent note to draw on
 * and send. Screen: /data/local/tmp/selection-agent-note.png.
 */
@RunWith(AndroidJUnit4::class)
class SelectionAgentNoteInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test fun aSelectionOpensItsPageInAgentNotes() {
        instrumentation.uiAutomation.setRotation(UiAutomation.ROTATION_FREEZE_0)
        val paint = Paint().apply { textSize = 18f; isAntiAlias = true }
        val line = "The KL term keeps the policy close"
        val bytes = PdfDocument().run {
            try {
                repeat(2) { index ->
                    val page = startPage(PdfDocument.PageInfo.Builder(600, 800, index + 1).create())
                    page.canvas.drawText(if (index == 1) line else "First page", 45f, 165f, paint)
                    finishPage(page)
                }
                java.io.ByteArrayOutputStream().also(::writeTo).toByteArray()
            } finally { close() }
        }
        val library = PhoneRenderQueue.defaultCanonicalPdfDirectory().apply { mkdirs() }
        val file = File(library, "selection-agent-note-${UUID.randomUUID()}.pdf").apply { writeBytes(bytes) }
        var opened: Activity? = null
        try {
            val intent = Intent(context, MainActivity::class.java).apply {
                action = Intent.ACTION_VIEW
                setDataAndType(Uri.fromFile(file), "application/pdf")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            ActivityScenario.launch<MainActivity>(intent).use { scenario ->
                lateinit var binding: ActivityMainBinding
                scenario.onActivity { activity ->
                    activity.setShowWhenLocked(true)
                    activity.setTurnScreenOn(true)
                    activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    binding = ActivityMainBinding.bind(activity.findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0))
                }
                fun awaitUi(message: String, condition: () -> Boolean) {
                    val deadline = SystemClock.uptimeMillis() + 20_000
                    var matched = false
                    while (!matched && SystemClock.uptimeMillis() < deadline) {
                        scenario.onActivity { matched = condition() }
                        if (!matched) SystemClock.sleep(100)
                    }
                    if (!matched) fail(message)
                }
                awaitUi("the PDF is shown") { binding.pdfView.pageCount == 2 }
                // The line on the second page.
                scenario.onActivity { binding.pdfView.jumpTo(1) }
                SystemClock.sleep(1_000)
                val region = RectF(45f / 600, (165f + paint.ascent()) / 800, (45f + paint.measureText(line)) / 600, (165f + paint.descent()) / 800)
                scenario.onActivity { assertTrue(binding.pdfView.startTextSelectionCovering(listOf(1), listOf(region))) }
                awaitUi("Open in Agent Notes offered") { binding.textSelectionAgentNoteButton.isShown }
                SystemClock.sleep(800)
                instrumentation.uiAutomation.executeShellCommand("screencap -p /data/local/tmp/selection-agent-note.png").close()
                SystemClock.sleep(1_000)
                scenario.onActivity { assertTrue(binding.textSelectionAgentNoteButton.performClick()) }
                val deadline = SystemClock.uptimeMillis() + 20_000
                while (opened == null && SystemClock.uptimeMillis() < deadline) {
                    instrumentation.runOnMainSync {
                        opened = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                            .firstOrNull { it is AgentNoteActivity }
                    }
                    if (opened == null) SystemClock.sleep(100)
                }
                val note = opened?.intent?.getStringExtra(AgentNoteActivity.EXTRA_NOTE_ID)?.let { AgentNotes.store(context).note(it) }
                    ?: fail("no agent note opened").let { return }
                // The selection's page, as a page from this phone.
                assertTrue(note.isPhonePage)
                assertEquals(2, note.origin?.get("page")?.asInt)
            }
        } finally {
            opened?.let { activity ->
                activity.intent?.getStringExtra(AgentNoteActivity.EXTRA_NOTE_ID)?.let { AgentNotes.store(context).deleteNote(it) }
                instrumentation.runOnMainSync { activity.finish() }
            }
            file.delete()
        }
    }
}
