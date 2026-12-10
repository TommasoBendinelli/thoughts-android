// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.reader

import android.app.UiAutomation
import android.content.Intent
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.SystemClock
import android.view.WindowManager
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gitlab.mudlej.MjPdfReader.R
import com.gitlab.mudlej.MjPdfReader.data.render.PhoneRenderQueue
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest
import java.util.UUID

/**
 * A Sync brings a newer version of the Library PDF on screen (as the Mac, a blue dot and Reload new
 * version): the tab keeps the version shown, from a kept copy of its bytes, with Reload new version in the toolbar;
 * Reload new version shows the newest version. The Sync is played as FedoraRepository switches the Library: the
 * Library folder becomes the rollback folder and a new one holds the newer file. Screen:
 * /data/local/tmp/newer-version.png.
 */
@RunWith(AndroidJUnit4::class)
class NewerPdfVersionInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun pdf(text: String): ByteArray {
        val document = PdfDocument()
        try {
            val page = document.startPage(PdfDocument.PageInfo.Builder(600, 800, 1).create())
            page.canvas.drawText(text, 45f, 165f, Paint().apply { textSize = 24f })
            document.finishPage(page)
            return java.io.ByteArrayOutputStream().also(document::writeTo).toByteArray()
        } finally { document.close() }
    }

    /**
     * A link of an agent note opened this tab, and then a newer version of its PDF is shown (the
     * first time after a note arrived, ← in the reader was dimmed and did not go back to the note; the agent had
     * changed the document with the note, and the reload of the newer version wiped the tab's history). Whether the
     * tab reloads at once (the shown version cannot be kept) or on Reload new version, ← still leads to the note.
     */
    @Test fun aReloadedNewerVersionKeepsTheWayBackToTheNote() {
        instrumentation.uiAutomation.setRotation(UiAutomation.ROTATION_FREEZE_0)
        val library = PhoneRenderQueue.defaultCanonicalPdfDirectory()
        val stem = "newer-version-note-${UUID.randomUUID()}"
        val one = pdf("Version one")
        val two = pdf("Version two, with more")
        library.mkdirs()
        val file = File(library, "$stem.pdf").apply { writeBytes(one) }
        val note = com.gitlab.mudlej.MjPdfReader.ui.reader.navigation.AgentNotePlace("test-note-${UUID.randomUUID()}", title = "A note")
        try {
            val intent = Intent(context, MainActivity::class.java).apply {
                action = Intent.ACTION_VIEW
                setDataAndType(Uri.fromFile(file), "application/pdf")
                putExtra(com.gitlab.mudlej.MjPdfReader.ui.reader.navigation.EXTRA_AGENT_NOTE_PLACE, note.toJson())
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            ActivityScenario.launch<MainActivity>(intent).use { scenario ->
                lateinit var reader: ReaderComposition
                lateinit var doc: () -> DocumentState
                scenario.onActivity { activity ->
                    activity.setShowWhenLocked(true)
                    activity.setTurnScreenOn(true)
                    activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    reader = MainActivity::class.java.getDeclaredField("reader").apply { isAccessible = true }.get(activity) as ReaderComposition
                    val getter = MainActivity::class.java.getDeclaredMethod("getPdf").apply { isAccessible = true }
                    doc = { getter.invoke(activity) as DocumentState }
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
                fun backLeadsToTheNote(): Boolean =
                    reader.readerHistory.canGoBack() && reader.readerHistory.backEntries().last().note?.noteId == note.noteId
                awaitUi("version one shown") { doc().annotationPdfSha256 == sha(one) }
                scenario.onActivity { assertTrue("Back leads to the note", backLeadsToTheNote()) }

                // The newer version arrives: the tab reloads at once, or on Reload new version.
                file.writeBytes(two)
                scenario.onActivity {
                    ReaderComposition::class.java.getDeclaredMethod("offerNewerVersion").apply { isAccessible = true }.invoke(reader)
                }
                SystemClock.sleep(1_000)
                scenario.onActivity { if (reader.newerVersionReady) reader.showNewestVersion() }
                awaitUi("version two shown") { doc().annotationPdfSha256 == sha(two) }
                scenario.onActivity { assertTrue("Back still leads to the note", backLeadsToTheNote()) }
            }
        } finally {
            file.delete()
        }
    }

    @Test fun aNewerVersionWaitsBehindReloadNewVersion() {
        instrumentation.uiAutomation.setRotation(UiAutomation.ROTATION_FREEZE_0)
        val library = PhoneRenderQueue.defaultCanonicalPdfDirectory()
        val previous = File(library.parentFile, NewerPdfVersion.PREVIOUS_FOLDER)
        val savedPrevious = File(library.parentFile, ".test-saved-previous-${UUID.randomUUID()}")
        val stem = "newer-version-${UUID.randomUUID()}"
        val one = pdf("Version one")
        val two = pdf("Version two, with more")
        library.mkdirs()
        val file = File(library, "$stem.pdf").apply { writeBytes(one) }
        var switched = false
        try {
            val intent = Intent(context, MainActivity::class.java).apply {
                action = Intent.ACTION_VIEW
                setDataAndType(Uri.fromFile(file), "application/pdf")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            ActivityScenario.launch<MainActivity>(intent).use { scenario ->
                lateinit var reader: ReaderComposition
                lateinit var doc: () -> DocumentState
                scenario.onActivity { activity ->
                    activity.setShowWhenLocked(true)
                    activity.setTurnScreenOn(true)
                    activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    reader = MainActivity::class.java.getDeclaredField("reader").apply { isAccessible = true }.get(activity) as ReaderComposition
                    val getter = MainActivity::class.java.getDeclaredMethod("getPdf").apply { isAccessible = true }
                    doc = { getter.invoke(activity) as DocumentState }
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
                fun menuItemShown(): Boolean {
                    var shown = false
                    scenario.onActivity { activity ->
                        val menu = MainActivity::class.java.getDeclaredField("actionBarMenu").apply { isAccessible = true }.get(activity) as android.view.Menu
                        shown = menu.findItem(R.id.newerVersionOption)?.isVisible == true
                    }
                    return shown
                }
                awaitUi("version one shown") { doc().annotationPdfSha256 == sha(one) }
                assertTrue(!menuItemShown())

                // The Sync: the Library folder becomes the rollback folder, a new one holds the newer version.
                if (previous.exists()) check(previous.renameTo(savedPrevious))
                check(library.renameTo(previous))
                switched = true
                library.mkdirs()
                File(library, "$stem.pdf").writeBytes(two)
                scenario.onActivity {
                    ReaderComposition::class.java.getDeclaredMethod("offerNewerVersion").apply { isAccessible = true }.invoke(reader)
                }
                awaitUi("Reload new version offered") { reader.newerVersionReady }
                assertTrue(menuItemShown())
                // The tab shows version one still, from a kept copy of its bytes.
                assertEquals(sha(one), doc().annotationPdfSha256)
                val kept = File(doc().renderUri!!.path!!)
                assertNotEquals(File(library, "$stem.pdf").absolutePath, kept.absolutePath)
                assertArrayEquals(one, kept.readBytes())
                instrumentation.waitForIdleSync()
                SystemClock.sleep(800)
                instrumentation.uiAutomation.executeShellCommand("screencap -p /data/local/tmp/newer-version.png").close()
                SystemClock.sleep(1_000)

                scenario.onActivity { reader.showNewestVersion() }
                awaitUi("version two shown") { doc().annotationPdfSha256 == sha(two) && !reader.newerVersionReady }
                assertTrue(!menuItemShown())
            }
        } finally {
            if (switched) {
                library.deleteRecursively()
                check(previous.renameTo(library))
                if (savedPrevious.exists()) check(savedPrevious.renameTo(previous))
            }
            File(library, "$stem.pdf").delete()
        }
    }
}
