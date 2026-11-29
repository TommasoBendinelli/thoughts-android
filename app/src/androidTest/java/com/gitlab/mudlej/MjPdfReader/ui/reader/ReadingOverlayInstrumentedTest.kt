// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.reader

import android.app.UiAutomation
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inspector.WindowInspector
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.github.barteksc.pdfviewer.PDFView
import com.gitlab.mudlej.MjPdfReader.R
import com.gitlab.mudlej.MjPdfReader.data.render.PhoneRenderQueue
import com.gitlab.mudlej.MjPdfReader.data.review.ReadingOverlays
import com.gitlab.mudlej.MjPdfReader.data.sync.DocumentIdentityStore
import com.gitlab.mudlej.MjPdfReader.databinding.ActivityMainBinding
import com.gitlab.mudlej.MjPdfReader.ui.links.EXTRA_READING_OVERLAY_ID
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Reading overlays on the phone (thoughts-server protocol/reading-overlays.md §4, Android
 * conformance): overlays as Sync installs them are drawn as washes in the §4 colours (read green,
 * skim yellow, skip grey, a note's blue line) with a comment marker beside a commented mark, one
 * made on another PDF version found by its quote; the Overlay tab lists them newest first with their
 * marks in page order and "Not in this version"; a mark's row scrolls to it and flashes it; only a
 * marker opens a mark's popup (comment, byline to the tab, Ask About This); a long press on its row
 * offers Delete Mark, which writes revision + 1 (Undo another); the eye and the
 * Visible markup option hide them; Delete Overlay writes the tombstone; an overlay= link opens the
 * tab on its overlay and waits for Sync when it is not on the phone yet. Screens are saved to
 * /data/local/tmp/reading-overlay-*.png.
 */
@RunWith(AndroidJUnit4::class)
class ReadingOverlayInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val paint = Paint().apply { textSize = 18f; isAntiAlias = true }
    /** Four lines of a 600 × 800 pt page, at these baselines. */
    private val lines = listOf(
        "Section one repeats what you know" to 65f,
        "Read this method closely" to 165f,
        "Skim the related work" to 265f,
        "The loss you asked about" to 365f,
    )

    /** A line's region: from its start to well right of its text, so a wash shows on white there. */
    private fun region(baseline: Float) = JsonObject().apply {
        addProperty("page", 1)
        add("rect", JsonArray().apply {
            listOf(45.0 / 600, (baseline + paint.ascent()) / 800.0, 0.92, (baseline + paint.descent()) / 800.0).forEach(::add)
        })
    }

    private fun mark(id: String, kind: String, exact: String, baseline: Float, comment: String, documentId: String, sha: String) = JsonObject().apply {
        addProperty("mark_id", id)
        addProperty("kind", kind)
        addProperty("comment", comment)
        add("anchor", JsonObject().apply {
            addProperty("version", 1)
            add("quote", JsonObject().apply { addProperty("exact", exact); addProperty("prefix", ""); addProperty("suffix", "") })
            add("pdf", JsonObject().apply {
                addProperty("document_id", documentId)
                addProperty("pdf_sha256", sha)
                add("regions", JsonArray().apply { add(region(baseline)) })
            })
        })
    }

    private fun overlay(id: String, title: String, createdAt: String, documentId: String, sha: String, marks: List<JsonObject>) = JsonObject().apply {
        addProperty("schema_version", 1)
        addProperty("overlay_id", id)
        addProperty("title", title)
        addProperty("summary", "Read the method; you know the rest.")
        add("document", JsonObject().apply {
            addProperty("document_id", documentId); addProperty("pdf_sha256", sha); addProperty("filename", "guide.pdf")
        })
        add("author", JsonObject().apply {
            addProperty("agent", "claude"); addProperty("label", "Agent Study")
            addProperty("conversation_url", "https://claude.ai/code/session_01ReadingOverlayTest")
        })
        add("marks", JsonArray().apply { marks.forEach(::add) })
        addProperty("revision", 1)
        addProperty("created_at", createdAt)
        addProperty("updated_at", createdAt)
        addProperty("created_origin_id", "server-connector")
        addProperty("origin_id", "server-connector")
        addProperty("deleted", false)
        addProperty("agent_extra", "kept")
    }

    /** The PDF in the Library's folder with a document identity; its SHA-256 and document id. */
    private fun writePdf(pdf: File): Pair<String, String> {
        val document = PdfDocument()
        try {
            val page = document.startPage(PdfDocument.PageInfo.Builder(600, 800, 1).create())
            lines.forEach { (text, baseline) -> page.canvas.drawText(text, 45f, baseline, paint) }
            document.finishPage(page)
            pdf.parentFile!!.mkdirs()
            pdf.outputStream().use(document::writeTo)
        } finally { document.close() }
        val hash = MessageDigest.getInstance("SHA-256").digest(pdf.readBytes()).joinToString("") { "%02x".format(it) }
        return hash to DocumentIdentityStore().registerImport(pdf.name, hash, pdf)
    }

    private fun resetPreferences() {
        context.getSharedPreferences("reading_overlays", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("pdf_highlights", Context.MODE_PRIVATE).edit().remove(READING_OVERLAYS_MARKUP).commit()
    }

    private class Ui(val scenario: ActivityScenario<MainActivity>) {
        lateinit var binding: ActivityMainBinding
        lateinit var activity: MainActivity

        init {
            scenario.onActivity { activity ->
                this.activity = activity
                activity.setShowWhenLocked(true)
                activity.setTurnScreenOn(true)
                activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                binding = ActivityMainBinding.bind(activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0))
            }
        }

        val controller: ReadingOverlayController get() = activity.readingOverlayControllerOrNull!!

        fun await(message: String, condition: () -> Boolean) {
            val deadline = SystemClock.uptimeMillis() + 15_000
            var matched = false
            while (!matched && SystemClock.uptimeMillis() < deadline) {
                scenario.onActivity { matched = runCatching(condition).getOrDefault(false) }
                if (!matched) SystemClock.sleep(50)
            }
            if (!matched) fail(message)
        }

        fun drawn(): Set<String> {
            var value = emptySet<String>()
            scenario.onActivity { value = binding.pdfView.visibleReadingOverlayMarks.map { "${it.overlayId}/${it.markId}" }.toSet() }
            return value
        }

        fun texts(view: View): List<String> = when (view) {
            is TextView -> if (view.isShown) listOf(view.text.toString()) else emptyList()
            is ViewGroup -> (0 until view.childCount).flatMap { texts(view.getChildAt(it)) }
            else -> emptyList()
        }

        fun windowTexts(): List<String> {
            var value = emptyList<String>()
            scenario.onActivity { value = WindowInspector.getGlobalWindowViews().flatMap(::texts) }
            return value
        }

        /** Clicks the clickable view that holds a shown text [text] (a button, or a row around it). */
        fun click(text: String): Boolean {
            fun find(view: View): TextView? = when {
                view is TextView && view.isShown && view.text.toString() == text -> view
                view is ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { find(view.getChildAt(it)) }
                else -> null
            }
            var clicked = false
            scenario.onActivity {
                val found = WindowInspector.getGlobalWindowViews().asReversed().firstNotNullOfOrNull(::find) ?: return@onActivity
                var target: View? = found
                while (target != null && !target.isClickable) target = target.parent as? View
                clicked = target?.performClick() == true
            }
            return clicked
        }

        /** Long-presses the clickable view that holds a shown text [text] (a row around it). */
        fun longClick(text: String): Boolean {
            fun find(view: View): TextView? = when {
                view is TextView && view.isShown && view.text.toString() == text -> view
                view is ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { find(view.getChildAt(it)) }
                else -> null
            }
            var clicked = false
            scenario.onActivity {
                val found = WindowInspector.getGlobalWindowViews().asReversed().firstNotNullOfOrNull(::find) ?: return@onActivity
                var target: View? = found
                while (target != null && !target.isLongClickable) target = target.parent as? View
                clicked = target?.performLongClick() == true
            }
            return clicked
        }

        /** The colour drawn at (x, y) of the PDF view. */
        fun pixel(x: Float, y: Float): Int {
            var colour = 0
            scenario.onActivity {
                val view = binding.pdfView
                val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                view.draw(Canvas(bitmap))
                colour = bitmap.getPixel(x.toInt().coerceIn(0, view.width - 1), y.toInt().coerceIn(0, view.height - 1))
                bitmap.recycle()
            }
            return colour
        }

        /** The colour of a mark's wash, right of its text. */
        fun wash(overlayId: String, markId: String): Int {
            var rect: android.graphics.RectF? = null
            scenario.onActivity { rect = binding.pdfView.getReadingOverlayLineOnScreen(overlayId, markId, 0) }
            val line = checkNotNull(rect) { "$overlayId/$markId is not drawn" }
            return pixel(line.right - line.width() * 0.04f, line.centerY())
        }
    }

    private fun screenshot(name: String) {
        instrumentation.waitForIdleSync()
        SystemClock.sleep(500)
        instrumentation.uiAutomation.executeShellCommand("screencap -p /data/local/tmp/reading-overlay-$name.png").close()
        SystemClock.sleep(700)
    }

    @Test fun aSyncedOverlayDrawsItsWashesAndTheTabListsIt() {
        instrumentation.uiAutomation.setRotation(UiAutomation.ROTATION_FREEZE_0)
        val stem = "reading-overlay-${UUID.randomUUID()}"
        val root = File(context.cacheDir, stem).apply { mkdirs() }
        val pdf = File(PhoneRenderQueue.defaultCanonicalPdfDirectory(), "$stem.pdf")
        val previousFile = ReadingOverlays.file
        ReadingOverlays.file = { File(root, "reading-overlays.json") }
        resetPreferences()
        try {
            val (hash, documentId) = writePdf(pdf)
            val older = "0".repeat(63) + "1"
            val guideId = UUID.randomUUID().toString()
            val earlierId = UUID.randomUUID().toString()
            // The agent's guide on this PDF: one mark of each kind; the skip and the note commented.
            val guide = overlay(guideId, "What to read, from your mental model", "2026-11-19T17:30:00.000Z", documentId, hash, listOf(
                mark("m1", "skip", lines[0].first, lines[0].second, "You know this from 6 cards.", documentId, hash),
                mark("m2", "read", lines[1].first, lines[1].second, "", documentId, hash),
                mark("m3", "skim", lines[2].first, lines[2].second, "", documentId, hash),
                mark("m4", "note", lines[3].first, lines[3].second, "This is the loss you asked about.", documentId, hash),
            ))
            // An older guide placed on an earlier version: one passage found again, one no longer there.
            val earlier = overlay(earlierId, "Earlier guide", "2026-11-18T09:00:00.000Z", documentId, older, listOf(
                mark("m1", "read", "related work", lines[2].second, "", documentId, older),
                mark("m2", "skip", "A paragraph the new version dropped", 500f, "", documentId, older),
            ))
            // As Sync installs them from /v1/changes.
            ReadingOverlays.installServer(listOf(guide, earlier))

            val intent = Intent(context, MainActivity::class.java).apply {
                action = Intent.ACTION_VIEW
                setDataAndType(Uri.fromFile(pdf), "application/pdf")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            ActivityScenario.launch<MainActivity>(intent).use { scenario ->
                val ui = Ui(scenario)
                ui.await("PDF loaded") { ui.binding.pdfView.pageCount > 0 }
                val all = setOf("$guideId/m1", "$guideId/m2", "$guideId/m3", "$guideId/m4", "$earlierId/m1")
                ui.await("Washes drawn") { ui.drawn() == all }
                var marks = emptyList<PDFView.ReadingOverlayMark>()
                scenario.onActivity { marks = ui.binding.pdfView.visibleReadingOverlayMarks }
                val byId = marks.associateBy { "${it.overlayId}/${it.markId}" }
                assertEquals(PDFView.ReadingOverlayMark.SKIP, byId.getValue("$guideId/m1").kind)
                assertTrue(byId.getValue("$guideId/m1").hasComment)
                assertEquals(PDFView.ReadingOverlayMark.NOTE, byId.getValue("$guideId/m4").kind)
                assertFalse(byId.getValue("$guideId/m2").hasComment)
                // The older guide's mark was found by its quote on this version's line.
                val relocated = byId.getValue("$earlierId/m1")
                assertEquals(listOf(0), relocated.pages)
                assertTrue(relocated.rects.single().right < 0.9f)
                // The newest overlay is drawn last (on top).
                assertEquals(earlierId, marks.first().overlayId)

                // The §4 colours, over the white page right of the text.
                val read = ui.wash(guideId, "m2")
                assertTrue("read is green: ${Integer.toHexString(read)}", Color.green(read) > Color.red(read) + 10 && Color.green(read) > Color.blue(read) + 8)
                val skim = ui.wash(guideId, "m3")
                assertTrue("skim is yellow: ${Integer.toHexString(skim)}", Color.red(skim) > Color.blue(skim) + 25 && Color.green(skim) > Color.blue(skim) + 25)
                val skip = ui.wash(guideId, "m1")
                assertTrue("skip is grey: ${Integer.toHexString(skip)}",
                    Color.red(skip) < 245 && kotlin.math.abs(Color.red(skip) - Color.blue(skip)) < 8 && kotlin.math.abs(Color.green(skip) - Color.blue(skip)) < 8)
                val note = ui.wash(guideId, "m4")
                assertTrue("a note has no wash: ${Integer.toHexString(note)}", Color.red(note) > 245 && Color.green(note) > 245 && Color.blue(note) > 245)
                // Comment markers beside the skip and the note, not beside the uncommented read.
                scenario.onActivity {
                    assertNotNull(ui.binding.pdfView.getReadingOverlayMarkerOnScreen(guideId, "m1"))
                    assertNotNull(ui.binding.pdfView.getReadingOverlayMarkerOnScreen(guideId, "m4"))
                    assertNull(ui.binding.pdfView.getReadingOverlayMarkerOnScreen(guideId, "m2"))
                }
                screenshot("1-washes")

                // The Overlay tab: newest first, title, agent, summary, marks in page order, then not in this version.
                scenario.onActivity { ui.activity.showReadingOverlays() }
                ui.await("Tab shown") { ui.activity.findViewById<View>(R.id.readingOverlaysList)?.isShown == true }
                scenario.onActivity { ui.activity.findViewById<View>(R.id.readingOverlaysResize).performClick() }
                ui.await("Tab lists the guide") {
                    ui.windowTexts().containsAll(listOf("What to read, from your mental model",
                        context.getString(R.string.reading_overlays_title_shown, 2),
                        "“Read this method closely”", "You know this from 6 cards.", "Read the method; you know the rest."))
                }
                assertTrue(ui.windowTexts().any { it.startsWith("Agent Study · ") })
                var rows = emptyList<String>()
                ui.await("Rows in order") {
                    rows = readingOverlayRows(ui.controller.entries()).map { row ->
                        when (row) {
                            is ReadingOverlayRow.Head -> row.entry.overlay.title
                            is ReadingOverlayRow.MarkRow -> row.placed.mark.quoteStart()
                            is ReadingOverlayRow.Heading -> context.getString(row.textRes)
                        }
                    }
                    rows.size == 9
                }
                assertEquals(listOf("What to read, from your mental model", lines[0].first, lines[1].first, lines[2].first, lines[3].first,
                    "Earlier guide", "related work", context.getString(R.string.reading_overlays_not_in_version),
                    "A paragraph the new version dropped"), rows)
                screenshot("2-tab")
                scenario.onActivity {
                    val list = ui.activity.findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.readingOverlaysList)
                    list.scrollToPosition(list.adapter!!.itemCount - 1)
                }
                ui.await("The end of the list: the older guide and what this version lacks") {
                    ui.windowTexts().containsAll(listOf("Earlier guide", context.getString(R.string.reading_overlays_not_in_version),
                        "“A paragraph the new version dropped”"))
                }
                screenshot("2b-tab-end")
                scenario.onActivity { ui.activity.findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.readingOverlaysList).scrollToPosition(0) }
                ui.await("Back at the top") { ui.windowTexts().contains("“Skim the related work”") }

                // A mark's row scrolls to it and flashes it.
                assertTrue(ui.click("“Skim the related work”"))
                ui.await("Mark flashed") { ui.binding.pdfView.placeHighlightOnScreen != null }
                screenshot("3-flash")

                // The eye hides an overlay on this phone; the title counts the shown ones.
                scenario.onActivity { ui.controller.setShown(earlierId, false) }
                ui.await("Earlier guide hidden") { "$earlierId/m1" !in ui.drawn() }
                ui.await("Count follows") { ui.windowTexts().contains(context.getString(R.string.reading_overlays_title_shown, 1)) }
                assertTrue(ReadingOverlayController.loadHidden(context).contains(earlierId))
                scenario.onActivity { ui.controller.setShown(earlierId, true) }
                ui.await("Shown again") { ui.drawn() == all }

                // Visible markup: off hides every overlay; opening the tab turns it on again.
                context.getSharedPreferences("pdf_highlights", Context.MODE_PRIVATE).edit().putBoolean(READING_OVERLAYS_MARKUP, false).commit()
                scenario.onActivity { ui.controller.onMarkupChanged() }
                ui.await("Markup off") { ui.drawn().isEmpty() }
                scenario.onActivity { ui.activity.showReadingOverlays() }
                ui.await("Markup on again") { ui.drawn() == all }

                // A tap on a wash is the page's: no popup.
                var line: android.graphics.RectF? = null
                scenario.onActivity { line = ui.binding.pdfView.getReadingOverlayLineOnScreen(guideId, "m2", 0) }
                scenario.onActivity {
                    val event = MotionEvent.obtain(SystemClock.uptimeMillis(), SystemClock.uptimeMillis(), MotionEvent.ACTION_UP,
                        line!!.centerX(), line!!.centerY(), 0)
                    assertFalse(ui.activity.handleReadingOverlayTap(event))
                    event.recycle()
                }
                // A tap on the skip's comment marker: the comment, the byline and Ask About This, no other buttons.
                var marker: android.graphics.RectF? = null
                ui.await("Marker on screen") {
                    marker = ui.binding.pdfView.getReadingOverlayMarkerOnScreen(guideId, "m1")
                    marker != null
                }
                scenario.onActivity {
                    val event = MotionEvent.obtain(SystemClock.uptimeMillis(), SystemClock.uptimeMillis(), MotionEvent.ACTION_UP,
                        marker!!.centerX(), marker!!.centerY(), 0)
                    assertTrue(ui.activity.handleReadingOverlayTap(event))
                    event.recycle()
                }
                ui.await("Mark popup") {
                    val shown = ui.windowTexts()
                    shown.contains("You know this from 6 cards.") && shown.contains("Agent Study · What to read, from your mental model") &&
                        shown.contains(context.getString(R.string.reading_overlay_ask))
                }
                assertFalse(ui.windowTexts().contains(context.getString(R.string.reading_overlay_delete_mark)))
                assertFalse(ui.windowTexts().contains(context.getString(R.string.reading_overlay_show_in_tab)))
                screenshot("4-mark")
                // The byline closes the popup and shows the overlay in the tab; a long press on the mark's row offers Delete Mark.
                assertTrue(ui.click("Agent Study · What to read, from your mental model"))
                ui.await("Popup closed") { !ui.windowTexts().contains(context.getString(R.string.reading_overlay_ask)) }
                ui.await("Tab shows the mark") { ui.windowTexts().contains("You know this from 6 cards.") }
                assertTrue(ui.longClick("You know this from 6 cards."))
                ui.await("Mark menu") { ui.windowTexts().contains(context.getString(R.string.reading_overlay_delete_mark)) }
                screenshot("4-mark-menu")
                // The menu's item runs the controller's Delete Mark (a popup menu's rows take no performClick).
                instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
                ui.await("Menu closed") { !ui.windowTexts().contains(context.getString(R.string.reading_overlay_delete_mark)) }
                scenario.onActivity { ui.controller.deleteMark(guideId, "m1") }
                // Revision + 1 without the mark, queued for Sync; everything else kept.
                ui.await("Mark deleted") { ReadingOverlays.find(guideId)?.revision == 2L && "$guideId/m1" !in ui.drawn() }
                val written = ReadingOverlays.find(guideId)!!
                assertEquals(listOf("m2", "m3", "m4"), written.marks.map { it.id })
                assertEquals("kept", written.payload.get("agent_extra").asString)
                val upload = ReadingOverlays.pendingUploads().single()
                assertEquals(1L, upload.baseRevision)
                assertEquals(guideId, upload.entityId)
                ui.await("Undo offered") { ui.windowTexts().contains(context.getString(R.string.reading_overlay_undo)) }
                assertTrue(ui.click(context.getString(R.string.reading_overlay_undo)))
                ui.await("Mark back") { ReadingOverlays.find(guideId)?.revision == 3L && ui.drawn() == all }
                assertEquals(listOf("m1", "m2", "m3", "m4"), ReadingOverlays.find(guideId)!!.marks.map { it.id })

                // Delete Overlay: the tombstone, revision + 1, and the tab no longer lists it.
                scenario.onActivity { ui.controller.deleteOverlay(earlierId) }
                ui.await("Overlay deleted") { ReadingOverlays.find(earlierId)?.deleted == true && "$earlierId/m1" !in ui.drawn() }
                assertEquals(2L, ReadingOverlays.find(earlierId)!!.revision)
                assertEquals(setOf(guideId, earlierId), ReadingOverlays.pendingUploads().map { it.entityId }.toSet())
                scenario.onActivity { ui.activity.showReadingOverlays() }
                ui.await("Tab without it") {
                    val shown = ui.windowTexts()
                    shown.contains("What to read, from your mental model") && !shown.contains("Earlier guide")
                }
                screenshot("5-deleted")
            }
        } finally {
            ReadingOverlays.file = previousFile
            resetPreferences()
            pdf.delete()
            root.deleteRecursively()
        }
    }

    @Test fun anOverlayLinkOpensTheTabAndWaitsForSync() {
        instrumentation.uiAutomation.setRotation(UiAutomation.ROTATION_FREEZE_0)
        val stem = "reading-overlay-link-${UUID.randomUUID()}"
        val root = File(context.cacheDir, stem).apply { mkdirs() }
        val pdf = File(PhoneRenderQueue.defaultCanonicalPdfDirectory(), "$stem.pdf")
        val previousFile = ReadingOverlays.file
        ReadingOverlays.file = { File(root, "reading-overlays.json") }
        resetPreferences()
        try {
            val (hash, documentId) = writePdf(pdf)
            val overlayId = UUID.randomUUID().toString()
            // Hidden earlier on this phone: the link shows it again.
            context.getSharedPreferences("reading_overlays", Context.MODE_PRIVATE).edit().putStringSet("hidden", setOf(overlayId)).commit()
            context.getSharedPreferences("pdf_highlights", Context.MODE_PRIVATE).edit().putBoolean(READING_OVERLAYS_MARKUP, false).commit()
            val intent = Intent(context, MainActivity::class.java).apply {
                action = Intent.ACTION_VIEW
                setDataAndType(Uri.fromFile(pdf), "application/pdf")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                putExtra(EXTRA_READING_OVERLAY_ID, overlayId)
            }
            ActivityScenario.launch<MainActivity>(intent).use { scenario ->
                val ui = Ui(scenario)
                // Not on this phone yet: the tab opens and says so.
                ui.await("Waiting for the overlay") { ui.activity.findViewById<View>(R.id.readingOverlaysWaiting)?.isShown == true }
                screenshot("6-link-waiting")
                // Sync brings it.
                ReadingOverlays.installServer(listOf(overlay(overlayId, "Linked guide", "2026-11-19T18:00:00.000Z", documentId, hash, listOf(
                    mark("m1", "read", lines[1].first, lines[1].second, "Start here.", documentId, hash)))))
                scenario.onActivity { ui.controller.refresh() }
                ui.await("Shown once synced") {
                    ui.activity.findViewById<View>(R.id.readingOverlaysWaiting)?.isShown == false &&
                        ui.windowTexts().contains("Linked guide") && ui.drawn() == setOf("$overlayId/m1")
                }
                // The link turned the markup on and showed the overlay.
                assertTrue(context.getSharedPreferences("pdf_highlights", Context.MODE_PRIVATE).getBoolean(READING_OVERLAYS_MARKUP, false))
                assertFalse(ReadingOverlayController.loadHidden(context).contains(overlayId))
                screenshot("7-link-shown")
            }
        } finally {
            ReadingOverlays.file = previousFile
            resetPreferences()
            pdf.delete()
            root.deleteRecursively()
        }
    }
}
