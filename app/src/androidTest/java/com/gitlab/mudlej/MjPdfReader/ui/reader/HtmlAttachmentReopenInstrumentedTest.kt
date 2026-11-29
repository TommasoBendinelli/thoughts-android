// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.reader

import android.content.Context
import android.content.Intent
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gitlab.mudlej.MjPdfReader.data.html.HtmlAttachmentFile
import com.gitlab.mudlej.MjPdfReader.data.render.PhoneRenderQueue
import com.gitlab.mudlej.MjPdfReader.databinding.ActivityMainBinding
import com.gitlab.mudlej.MjPdfReader.ui.home.HomeActivity
import com.gitlab.mudlej.MjPdfReader.ui.review.ReviewCardReaderContract
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A document's tab is reused when the document is opened again (documentLaunchMode intoExisting):
 * opening it from the Library shows its PDF, never an HTML page left open over it (or still
 * opening), and never launches a live page by itself; the page bar's X and Back return to the PDF.
 * Screens are saved to /data/local/tmp/reopen-*.png.
 */
@RunWith(AndroidJUnit4::class)
class HtmlAttachmentReopenInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context get() = instrumentation.targetContext

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private class Reader(
        val scenario: ActivityScenario<MainActivity>,
        val binding: ActivityMainBinding,
        val attachments: HtmlAttachmentReaderController,
        val uri: Uri,
    )

    /** A one-page PDF in its own reader tab, with [resolver] for its thoughts-html: pages. */
    private fun withReader(resolver: (String) -> HtmlAttachmentFile?, test: Reader.() -> Unit) {
        val stem = "reopen-${UUID.randomUUID()}"
        val pdf = File(PhoneRenderQueue.defaultCanonicalPdfDirectory(), "$stem.pdf")
        try {
            val document = PdfDocument()
            try {
                val page = document.startPage(PdfDocument.PageInfo.Builder(600, 800, 1).create())
                page.canvas.drawText("Neutral notes", 45f, 65f, Paint().apply { textSize = 18f })
                document.finishPage(page)
                pdf.parentFile!!.mkdirs()
                pdf.outputStream().use(document::writeTo)
            } finally { document.close() }
            val uri = Uri.fromFile(pdf)
            val launch = Intent(context, MainActivity::class.java).apply {
                action = Intent.ACTION_VIEW
                setDataAndType(uri, "application/pdf")
                putExtra(HomeActivity.EXTRA_FROM_HOME, true)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            ActivityScenario.launch<MainActivity>(launch).use { scenario ->
                lateinit var binding: ActivityMainBinding
                lateinit var attachments: HtmlAttachmentReaderController
                scenario.onActivity { activity ->
                    activity.setShowWhenLocked(true)
                    activity.setTurnScreenOn(true)
                    activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    binding = ActivityMainBinding.bind(activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0))
                    attachments = activity.attachmentReader
                    attachments.cardsSupported = { false }
                    attachments.resolver = { requested, _, _ -> resolver(requested) }
                }
                val reader = Reader(scenario, binding, attachments, uri)
                reader.awaitUi("PDF loaded") { binding.pdfView.pageCount > 0 }
                reader.test()
            }
        } finally {
            pdf.delete()
        }
    }

    private fun Reader.awaitUi(message: String, timeoutMs: Long = 20_000, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        var matched = false
        while (!matched && SystemClock.uptimeMillis() < deadline) {
            scenario.onActivity { matched = condition() }
            if (!matched) SystemClock.sleep(100)
        }
        if (!matched) fail(message)
    }

    private fun Reader.openPage(path: String) {
        scenario.onActivity { attachments.openLink(path) }
        awaitUi("page $path shown over the PDF") { attachments.isActive && attachments.isReady }
        scenario.onActivity { assertEquals(View.VISIBLE, attachments.pageContainer!!.visibility) }
    }

    /** The PDF is what the tab shows: no page over it. */
    private fun Reader.assertPdfShown() {
        scenario.onActivity { activity ->
            assertFalse(attachments.isActive)
            assertTrue(attachments.pageContainer == null || attachments.pageContainer!!.visibility == View.GONE)
            assertTrue(binding.pdfView.isShown)
            assertFalse(activity.isFinishing)
        }
    }

    /**
     * Opens the document again as the Library does ([projectDocument]: Library › Project ›
     * Documents, with its page; otherwise the plain open), which reaches this same tab (its task is
     * found by the component and the document's URI). Action and type are the launch's own, so that
     * ActivityScenario still recognizes the tab after the reader takes the new intent.
     */
    private fun Reader.openFromLibrary(projectDocument: Boolean) {
        val probe = UUID.randomUUID().toString()
        context.startActivity(Intent(context, MainActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            setDataAndType(uri, "application/pdf")
            putExtra(HomeActivity.EXTRA_FROM_HOME, true)
            if (projectDocument) putExtra(ReviewCardReaderContract.EXTRA_PAGE_INDEX, 0)
            putExtra(PROBE, probe)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        })
        awaitActivity("the document's own tab received the open") { activity -> activity.intent.getStringExtra(PROBE) == probe }
    }

    private fun Reader.awaitActivity(message: String, condition: (MainActivity) -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 20_000
        var matched = false
        while (!matched && SystemClock.uptimeMillis() < deadline) {
            scenario.onActivity { matched = condition(it) }
            if (!matched) SystemClock.sleep(100)
        }
        if (!matched) fail(message)
    }

    private fun screenshot(name: String) {
        instrumentation.waitForIdleSync()
        SystemClock.sleep(700)
        instrumentation.uiAutomation.executeShellCommand("screencap -p /data/local/tmp/reopen-$name.png").close()
        SystemClock.sleep(500)
    }

    private fun page(dir: File, name: String, html: String): HtmlAttachmentFile {
        val bytes = html.toByteArray()
        return HtmlAttachmentFile("docs-neutral/tex/support/html/$name", File(dir, name).apply { writeBytes(bytes) }, sha256(bytes))
    }

    @Test fun openingTheDocumentFromTheLibraryShowsItsPdf() {
        val dir = File(context.cacheDir, "reopen-${UUID.randomUUID()}").apply { mkdirs() }
        val curves = page(dir, "curves.html", "<!doctype html><html><body><h1>Neutral curves</h1><p>Loss 0.42</p></body></html>")
        val slowPath = "docs-neutral/tex/support/html/slow.html"
        try {
            withReader({ requested ->
                when (requested) {
                    curves.path -> curves
                    slowPath -> { SystemClock.sleep(1_500); curves.copy(path = slowPath) }
                    else -> null
                }
            }) {
                openPage(curves.path)
                screenshot("1-page-over-pdf")
                // Library › Project › Documents: the same tab, showing the PDF.
                openFromLibrary(projectDocument = true)
                awaitUi("the page closed when the document opened") { !attachments.isActive }
                assertPdfShown()
                screenshot("2-reopened-pdf")

                // The plain open (Library list, search) too.
                openPage(curves.path)
                openFromLibrary(projectDocument = false)
                awaitUi("the page closed when the document opened") { !attachments.isActive }
                assertPdfShown()

                // A page still opening when the document is opened again does not appear afterwards.
                scenario.onActivity { attachments.openLink(slowPath) }
                openFromLibrary(projectDocument = true)
                SystemClock.sleep(2_500)
                assertPdfShown()
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun closeAndBackReturnToThePdf() {
        val dir = File(context.cacheDir, "reopen-${UUID.randomUUID()}").apply { mkdirs() }
        val curves = page(dir, "curves.html", "<!doctype html><html><body><h1>Neutral curves</h1></body></html>")
        try {
            withReader({ requested -> curves.takeIf { requested == it.path } }) {
                openPage(curves.path)
                scenario.onActivity {
                    val close = attachments.closeView!!
                    assertEquals(View.VISIBLE, close.visibility)
                    assertTrue(close.performClick())
                }
                awaitUi("X closed the page") { !attachments.isActive }
                assertPdfShown()

                openPage(curves.path)
                scenario.onActivity { activity -> activity.onBackPressedDispatcher.onBackPressed() }
                awaitUi("Back closed the page") { !attachments.isActive }
                assertPdfShown()

                // A review session showing a card of the PDF does not keep a page the person opened.
                openPage(curves.path)
                scenario.onActivity {
                    attachments.reviewSessionActive = { true }
                }
                scenario.onActivity { assertTrue(attachments.handleBack()) }
                awaitUi("Back closed the page during a review of a PDF card") { !attachments.isActive }
                assertPdfShown()
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun aPageThatBecameLiveIsNotLaunchedWhenTheDocumentOpens() {
        val dir = File(context.cacheDir, "reopen-${UUID.randomUUID()}").apply { mkdirs() }
        val embedded = page(dir, "curves.html", "<!doctype html><html><body><h1>Neutral curves</h1></body></html>")
        val live = page(dir, "curves-live.html", """<!doctype html>
<html lang="en"><head><meta charset="utf-8">
<meta name="thoughts-live-page" content="http://localhost:18770/">
<title>Neutral curves</title></head><body><p>Live page: <a href="http://localhost:18770/">http://localhost:18770/</a>.</p></body></html>
""").copy(path = embedded.path)
        val current = java.util.concurrent.atomic.AtomicReference(embedded)
        val launched = CopyOnWriteArrayList<String>()
        try {
            withReader({ requested -> current.get().takeIf { requested == it.path } }) {
                scenario.onActivity { attachments.openLive = { stub, path -> launched += "${stub.address.url} $path" } }
                openPage(embedded.path)
                // Sync turned the page into a live page while it was open over the PDF.
                current.set(live)
                openFromLibrary(projectDocument = true)
                awaitUi("the page closed when the document opened") { !attachments.isActive }
                SystemClock.sleep(2_000)
                assertPdfShown()
                assertTrue("no live page launched by opening the document: $launched", launched.isEmpty())
                openFromLibrary(projectDocument = false)
                SystemClock.sleep(2_000)
                assertPdfShown()
                assertTrue("no live page launched by opening the document: $launched", launched.isEmpty())

                // Only the person's link opens it.
                scenario.onActivity { attachments.openLink(embedded.path) }
                awaitUi("the link opened the live page") { launched.isNotEmpty() }
                assertEquals(listOf("http://localhost:18770/ ${embedded.path}"), launched.toList())
                assertPdfShown()
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    private companion object {
        const val PROBE = "reopen_test_probe"
    }
}
