// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.reader

import android.app.UiAutomation
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.SystemClock
import android.view.ViewGroup
import android.view.WindowManager
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gitlab.mudlej.MjPdfReader.data.render.PhoneRenderQueue
import com.gitlab.mudlej.MjPdfReader.databinding.ActivityMainBinding
import java.io.File
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/** The selection's copy button: a tap copies for agent, holding copies the text alone. */
@RunWith(AndroidJUnit4::class)
class SelectionCopyInstrumentedTest {
    @Test fun tapCopiesForAgentAndHoldingCopiesTheTextAlone() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        instrumentation.uiAutomation.setRotation(UiAutomation.ROTATION_FREEZE_0)
        val stem = "selection-copy-${UUID.randomUUID()}"
        val pdf = File(PhoneRenderQueue.defaultCanonicalPdfDirectory(), "$stem.pdf")
        val paint = Paint().apply { textSize = 18f; isAntiAlias = true }
        val line = "The KL term keeps the policy close"
        try {
            val document = PdfDocument()
            try {
                val page = document.startPage(PdfDocument.PageInfo.Builder(600, 800, 1).create())
                page.canvas.drawText(line, 45f, 165f, paint)
                document.finishPage(page)
                pdf.parentFile!!.mkdirs()
                pdf.outputStream().use(document::writeTo)
            } finally { document.close() }
            val intent = Intent(context, MainActivity::class.java).apply {
                action = Intent.ACTION_VIEW
                setDataAndType(Uri.fromFile(pdf), "application/pdf")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            ActivityScenario.launch<MainActivity>(intent).use { scenario ->
                lateinit var binding: ActivityMainBinding
                scenario.onActivity { activity ->
                    activity.setShowWhenLocked(true)
                    activity.setTurnScreenOn(true)
                    activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    binding = ActivityMainBinding.bind(activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0))
                }
                fun awaitUi(message: String, timeoutMs: Long = 15_000, condition: () -> Boolean) {
                    val deadline = SystemClock.uptimeMillis() + timeoutMs
                    var matched = false
                    while (!matched && SystemClock.uptimeMillis() < deadline) {
                        scenario.onActivity { matched = condition() }
                        if (!matched) SystemClock.sleep(50)
                    }
                    if (!matched) fail(message)
                }
                fun clipboard(): String {
                    var text = ""
                    scenario.onActivity {
                        text = it.getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.coerceToText(it)?.toString().orEmpty()
                    }
                    return text
                }
                fun select() {
                    scenario.onActivity {
                        it.getSystemService(ClipboardManager::class.java)
                            .setPrimaryClip(android.content.ClipData.newPlainText("test", "sentinel"))
                    }
                    val region = RectF(45f / 600, (165f + paint.ascent()) / 800, (45f + paint.measureText(line)) / 600,
                        (165f + paint.descent()) / 800)
                    scenario.onActivity { assertTrue(binding.pdfView.startTextSelectionCovering(listOf(0), listOf(region))) }
                    awaitUi("Selection menu") { binding.textSelectionActionCard.isShown && binding.textSelectionCopyButton.isShown }
                }

                awaitUi("PDF loaded") { binding.pdfView.pageCount > 0 }
                select()
                scenario.onActivity {
                    assertEquals(context.getString(com.gitlab.mudlej.MjPdfReader.R.string.copy_document_for_agent),
                        binding.textSelectionCopyButton.contentDescription)
                    assertTrue(binding.textSelectionCopyButton.performClick())
                }
                awaitUi("A tap copies for agent") { clipboard() != "sentinel" }
                val agent = clipboard()
                assertTrue(agent, agent.startsWith("Thoughts document: "))
                assertTrue(agent, agent.contains("Selected text: \"$line\""))

                select()
                scenario.onActivity { assertTrue(binding.textSelectionCopyButton.performLongClick()) }
                awaitUi("Holding copies the text") { clipboard() != "sentinel" }
                assertEquals(line, clipboard().trim())
                awaitUi("No menu: the selection closes") { !binding.textSelectionActionCard.isShown }
            }
        } finally {
            pdf.delete()
        }
    }
}
