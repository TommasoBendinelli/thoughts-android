// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.html

import android.view.View
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gitlab.mudlej.MjPdfReader.R
import com.gitlab.mudlej.MjPdfReader.data.html.HtmlAttachmentFile
import com.google.android.material.tabs.TabLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest
import java.util.UUID

/**
 * An HTML page of the Library opened in the app is a tab, shaped as the reader:
 * the open-document tabs show it titled by its name, the bar has the reader's menu button, and the
 * menu grid offers Open in browser, Agent notes, Study session, Reload page and Close. Opening the
 * same page again shows the same window. Screens are saved to /data/local/tmp/html-page-tab-*.png.
 */
@RunWith(AndroidJUnit4::class)
class HtmlPageTabInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun waitFor(what: String, timeoutMs: Long = 15_000, check: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            var ok = false
            instrumentation.runOnMainSync { ok = check() }
            if (ok) return
            Thread.sleep(100)
        }
        throw AssertionError("Timed out waiting for $what")
    }

    private fun screen(name: String) {
        instrumentation.waitForIdleSync()
        Thread.sleep(500)
        instrumentation.uiAutomation.executeShellCommand("screencap -p /data/local/tmp/html-page-tab-$name.png").close()
    }

    @Test fun aPageIsATabWithTheReadersMenu() {
        val root = File(context.cacheDir, "html-page-tab-${UUID.randomUUID()}").apply { mkdirs() }
        val path = "docs-example-a1b2c3/tex/support/html/demo-page.html"
        val bytes = ("<!doctype html><html><head><meta name=viewport content='width=device-width'></head>" +
            "<body><h1>Demo page</h1><p>An embedded page of the Library.</p></body></html>").toByteArray()
        val file = File(root, "demo-page.html").apply { writeBytes(bytes) }
        HtmlAttachmentActivity.resolveForTest = { requested, _ ->
            if (requested == path) HtmlAttachmentFile(path, file, sha256(bytes)) else null
        }
        val monitor = instrumentation.addMonitor(HtmlAttachmentActivity::class.java.name, null, false)
        var activity: HtmlAttachmentActivity? = null
        try {
            HtmlAttachmentActivity.openSource(context, path)
            activity = instrumentation.waitForMonitorWithTimeout(monitor, 15_000) as? HtmlAttachmentActivity
            assertNotNull("the page window opens", activity)
            val page = activity!!
            waitFor("the page's tab") {
                val tabs = page.findViewById<TabLayout>(R.id.htmlPageTabs)
                tabs?.visibility == View.VISIBLE && (0 until tabs.tabCount).any { index ->
                    tabs.getTabAt(index)?.customView?.findViewById<TextView>(R.id.openDocumentTabTitle)?.text == "demo-page.html"
                }
            }
            instrumentation.runOnMainSync {
                val tabs = page.findViewById<TabLayout>(R.id.htmlPageTabs)
                val selected = tabs.getTabAt(tabs.selectedTabPosition)?.customView
                    ?.findViewById<TextView>(R.id.openDocumentTabTitle)?.text
                assertEquals("the page's own tab is selected", "demo-page.html", selected)
            }
            screen("page")

            instrumentation.runOnMainSync { page.showActions() }
            val labels = listOf("Open in browser", "Agent notes", "Study session", "Reload page", "Close")
            waitFor("the menu grid") {
                val shown = mutableSetOf<String>()
                fun collect(view: View) {
                    if (view is TextView && view.isShown) shown += view.text.toString()
                    if (view is android.view.ViewGroup) for (i in 0 until view.childCount) collect(view.getChildAt(i))
                }
                // The dialog has its own window: walk every root the window manager knows.
                rootViews().forEach(::collect)
                labels.all { it in shown }
            }
            screen("menu")
        } finally {
            HtmlAttachmentActivity.resolveForTest = null
            instrumentation.removeMonitor(monitor)
            activity?.let { page -> instrumentation.runOnMainSync { page.finishAndRemoveTask() } }
            root.deleteRecursively()
        }
    }

    /** Every window root of this process (the activity and its dialogs). */
    @Suppress("UNCHECKED_CAST")
    private fun rootViews(): List<View> = runCatching {
        val global = Class.forName("android.view.WindowManagerGlobal")
        val instance = global.getMethod("getInstance").invoke(null)
        val field = global.getDeclaredField("mViews").apply { isAccessible = true }
        (field.get(instance) as List<View>).toList()
    }.getOrDefault(emptyList())
}
