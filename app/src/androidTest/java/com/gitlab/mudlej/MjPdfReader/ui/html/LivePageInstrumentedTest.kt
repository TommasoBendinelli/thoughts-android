// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.html

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.ActivityManager
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.PowerManager
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gitlab.mudlej.MjPdfReader.BuildConfig
import com.gitlab.mudlej.MjPdfReader.R
import com.gitlab.mudlej.MjPdfReader.data.html.HtmlAttachmentFile
import com.gitlab.mudlej.MjPdfReader.data.html.LivePageStub
import com.gitlab.mudlej.MjPdfReader.data.render.PhoneRenderQueue
import com.gitlab.mudlej.MjPdfReader.data.source.OfflineSourceBundleStore
import com.gitlab.mudlej.MjPdfReader.databinding.ActivityMainBinding
import com.gitlab.mudlej.MjPdfReader.testing.TestRunIdentity
import com.gitlab.mudlej.MjPdfReader.ui.reader.HtmlAttachmentReaderController
import com.gitlab.mudlej.MjPdfReader.ui.reader.MainActivity
import com.gitlab.mudlej.MjPdfReader.ui.reader.isLivePageTab
import com.gitlab.mudlej.MjPdfReader.ui.reader.livePageTabUri
import com.google.android.material.tabs.TabLayout
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.UUID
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
import org.junit.runner.RunWith

/**
 * Live HTML pages on a real WebView (protocol/html-live-pages.md §2). The page opens in its own
 * process (`:livepage`), so the test reads and taps the screen through UiAutomation, and a small
 * HTTP server on this phone's loopback plays the live page:
 *
 * - a page of the Library whose HTML is a live stub opens its address, after "This page loads
 *   <origin> from the network. Open it?" (asked once per origin);
 * - an address nothing answers says so ("which this device cannot reach", localhost being the
 *   phone itself) with Retry, which loads the page once the server is up;
 * - the page's scripts run without a Thoughts bridge, its cookie and localStorage live while it is
 *   open (Reload) and are gone when it opens again;
 * - an http address outside the local and private networks is not loaded;
 * - from the reader, a snapshot (an embedded page) opens in the sealed viewer, a stub in the live
 *   page view, whose Cancel closes it;
 * - a live page is a tab next to the reader's documents: titled by the page, with
 *   the web page icon and no PDF items, listed by the reader from the task alone; tapping it brings
 *   the page back as it was, the same address opens the same tab, and closing it removes its task.
 *
 * Screens are saved to /data/local/tmp/live-page-*.png.
 */
@RunWith(AndroidJUnit4::class)
class LivePageInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context get() = instrumentation.targetContext
    private val automation get() = instrumentation.uiAutomation
    private var wake: PowerManager.WakeLock? = null
    private var server: PageServer? = null

    @Before fun setUp() {
        assertTrue(BuildConfig.IS_TEST_ENVIRONMENT)
        assertFalse("Unlock the test device before running the live page check",
            context.getSystemService(KeyguardManager::class.java).isKeyguardLocked)
        automation.serviceInfo = automation.serviceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
                AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        }
        @Suppress("DEPRECATION")
        wake = (context.getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK, "ThoughtsTest:LivePage").apply { acquire(180_000) }
    }

    @After fun tearDown() {
        server?.close()
        closeLivePage()
        wake?.let { if (it.isHeld) it.release() }
    }

    // ---- A page of the Library ----------------------------------------------------------------

    @Test fun libraryStubAsksOnceThenShowsUnreachableThenLoadsWithoutBridgeOrKeptStore() {
        val port = freePort()
        val address = "http://127.0.0.1:$port/"
        val origin = "http://127.0.0.1:$port"
        val path = "docs-neutral/tex/support/html/curves.html"
        seedLibraryPage(path, stub(address, "Neutral curves").toByteArray())

        openFromLibrary(path)
        // Asked once for the origin (the reader has not loaded anything yet).
        awaitText("This page loads $origin from the network. Open it?")
        assertNotNull(findText("Neutral curves"))
        assertTrue("the live page runs in its own process", livePageProcessRunning())
        screenshot("1-consent")
        clickButton("Open")

        // Nothing listens on the port yet.
        awaitText("This live page is at $address, which this device cannot reach.")
        awaitText("On this phone, 127.0.0.1 is the phone itself, not the computer that runs the page.")
        awaitText("Live · $address")
        screenshot("2-unreachable")

        // The page comes up: Retry loads it; its script runs, without any Thoughts bridge.
        val pages = PageServer(port).also { server = it }
        clickButton("Retry")
        val first = pages.awaitReport(1)
        assertEquals("no cookie on the first visit", "", pages.pageRequests[0].cookie)
        assertEquals("null", first["stored"])
        assertEquals("undefined", first["bridge"])
        assertEquals("undefined", first["viewer"])
        awaitText("Live · $address")
        assertNull(findText("which this device cannot reach"))
        screenshot("3-loaded")

        // While it is open, its cookie and localStorage stay (Reload).
        clickDescription("Reload")
        val second = pages.awaitReport(2)
        assertTrue("cookie kept while open: ${pages.pageRequests.map { it.cookie }}", pages.pageRequests.last().cookie.contains("visit=seen"))
        assertEquals("kept", second["stored"])

        // Closed and opened again: no question (Open is remembered), and nothing was kept.
        closeFromMenu()
        awaitGone("Live · $address")
        // onDestroy of the last live page empties its store.
        SystemClock.sleep(2_500)
        openFromLibrary(path)
        val third = pages.awaitReport(3)
        assertNull("asked only once per origin", findText("from the network. Open it?"))
        assertEquals("cookie not kept after closing", "", pages.pageRequests.last().cookie)
        assertEquals("localStorage not kept after closing", "null", third["stored"])
        closeFromMenu()
        awaitGone("Live · $address")
    }

    @Test fun httpOutsideLocalAndPrivateNetworksIsNotLoaded() {
        val address = "http://example.org:${freePort()}/"
        context.startActivity(LivePageActivity.intent(context, LivePageStub.parse(stub(address, "Public").toByteArray())!!, null)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        awaitText("This page uses http, which the phone does not load from $address")
        // Nothing to agree to: nothing is loaded.
        assertNull(findText("from the network. Open it?"))
        screenshot("4-http-refused")
        closeFromMenu()
        awaitGone("Live · $address")
    }

    // ---- From the reader ----------------------------------------------------------------------

    @Test fun readerShowsSnapshotsSealedAndOpensStubsLive() {
        val stem = "live-page-${UUID.randomUUID()}"
        val root = File(context.cacheDir, stem).apply { mkdirs() }
        val pdf = File(PhoneRenderQueue.defaultCanonicalPdfDirectory(), "$stem.pdf")
        val port = freePort()
        val address = "http://127.0.0.1:$port/"
        val livePath = "docs-neutral/tex/support/html/live.html"
        val snapshotPath = "docs-neutral/tex/support/html/snapshot.html"
        val liveBytes = stub(address, "Neutral live").toByteArray()
        val snapshotBytes = """<!doctype html><html><head><meta charset="utf-8">
<meta name="thoughts-live-source" content="$address"><meta name="thoughts-snapshot-at" content="2026-11-19T10:00:00Z">
<title>Neutral live</title></head><body><p>Snapshot of $address, 19 Nov 2026 11:00</p><p>Loss 0.42</p></body></html>""".toByteArray()
        val liveFile = File(root, "live.html").apply { writeBytes(liveBytes) }
        val snapshotFile = File(root, "snapshot.html").apply { writeBytes(snapshotBytes) }
        try {
            writeNeutralPdf(pdf)
            ActivityScenario.launch<MainActivity>(readerIntent(pdf)).use { scenario ->
                lateinit var binding: ActivityMainBinding
                lateinit var attachments: HtmlAttachmentReaderController
                val opened = CopyOnWriteArrayList<Pair<String, String>>()
                scenario.onActivity { activity ->
                    binding = ActivityMainBinding.bind(activity.findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0))
                    attachments = activity.attachmentReader
                    attachments.cardsSupported = { false }
                    attachments.resolver = { requested, _, _ ->
                        when (requested) {
                            livePath -> HtmlAttachmentFile(requested, liveFile, sha256(liveBytes))
                            snapshotPath -> HtmlAttachmentFile(requested, snapshotFile, sha256(snapshotBytes))
                            else -> null
                        }
                    }
                    val live = attachments.openLive
                    attachments.openLive = { stub, path -> opened += stub.address.url to path; live(stub, path) }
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
                awaitUi("PDF loaded") { binding.pdfView.pageCount > 0 }

                // A snapshot is an embedded page: the sealed viewer over the reader.
                scenario.onActivity { attachments.openLink(snapshotPath) }
                awaitUi("snapshot shown sealed") { attachments.isActive && attachments.isReady }
                scenario.onActivity {
                    assertEquals(snapshotPath, attachments.shown!!.attachment.path)
                    assertTrue(opened.isEmpty())
                    attachments.close()
                }

                // A stub opens its address in the live page view, never in the sealed viewer.
                scenario.onActivity { attachments.openLink(livePath) }
                awaitText("This page loads http://127.0.0.1:$port from the network. Open it?")
                scenario.onActivity { assertFalse(attachments.isActive) }
                assertEquals(listOf(address to livePath), opened.toList())
                screenshot("5-reader-consent")
                // Cancel: the live page closes and nothing is remembered for the origin.
                clickButton("Cancel")
                awaitGone("from the network. Open it?")
                awaitGone("Live · $address")
                scenario.onActivity { assertFalse(attachments.isActive) }
            }
        } finally {
            pdf.delete()
            root.deleteRecursively()
        }
    }

    // ---- As a tab ----------------------------------------------------------------------------------

    @Test fun aLivePageIsATabNextToTheReadersDocuments() {
        val stem = "live-tab-${UUID.randomUUID()}"
        val pdf = File(PhoneRenderQueue.defaultCanonicalPdfDirectory(), "$stem.pdf")
        val port = freePort()
        val address = "http://127.0.0.1:$port/"
        val tabUri = livePageTabUri(address)
        val pages = PageServer(port).also { server = it }
        try {
            writeNeutralPdf(pdf)
            ActivityScenario.launch<MainActivity>(readerIntent(pdf)).use { scenario ->
                lateinit var tabs: TabLayout
                scenario.onActivity { activity -> tabs = activity.findViewById(R.id.openDocumentTabs) }
                fun awaitReader(message: String, condition: () -> Boolean) {
                    val deadline = SystemClock.uptimeMillis() + 20_000
                    var matched = false
                    while (!matched && SystemClock.uptimeMillis() < deadline) {
                        scenario.onActivity { matched = condition() }
                        if (!matched) SystemClock.sleep(150)
                    }
                    if (!matched) fail(message)
                }
                fun readerTabTitles(): List<String> = (0 until tabs.tabCount).mapNotNull { index ->
                    tabs.getTabAt(index)?.customView?.findViewById<android.widget.TextView>(R.id.openDocumentTabTitle)?.text?.toString()
                }
                // The PDF's tab is named after its file (the reader may name it with or without ".pdf").
                awaitReader("the reader's tab") { readerTabTitles().any { stem in it } }
                fun liveTab(): TabLayout.Tab = tabs.getTabAt(readerTabTitles().indexOf("Neutral curves"))!!

                // A note's web link, titled by the link until the page reports its own title.
                scenario.onActivity { activity ->
                    activity.startActivity(requireNotNull(LivePageActivity.linkIntent(activity, address, "Neutral link")))
                }
                pages.awaitReport(1)
                awaitText(address)
                assertTrue("the live page runs in its own process", livePageProcessRunning())
                // Its own window has the tabs: the PDF's and its own, titled by the page.
                awaitTabTitles("the live page's tabs") { titles -> titles.any { stem in it } && "Neutral curves" in titles }
                val pdfTab = tabTitles().first { stem in it }
                // Thoughts' process sees the page's task: its address and the page's title, no bridge.
                val task = awaitLiveTasks(tabUri) { it.size == 1 }.single()
                assertEquals(LivePageActivity::class.java.name, task.baseActivity?.className)
                assertEquals("Neutral curves", task.taskDescription?.label)
                screenshot("6-tab")

                // The reader's menu grid: Open in browser, Reload, Close; nothing of a PDF.
                clickDescription(context.getString(R.string.actions))
                awaitText(context.getString(R.string.html_attachment_open_in_browser))
                awaitText(context.getString(R.string.close))
                assertNotNull(nodes().firstOrNull { it.text?.toString() == context.getString(R.string.live_page_reload) })
                assertNull(findText(context.getString(R.string.copy_document_for_agent)))
                screenshot("7-tab-menu")
                automation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
                awaitGone(context.getString(R.string.html_attachment_open_in_browser))

                // The PDF's tab: the reader, whose tabs list the page, with the web page icon.
                clickTabTitled(pdfTab)
                awaitReader("the reader lists the live page") { "Neutral curves" in readerTabTitles() }
                scenario.onActivity {
                    val title = liveTab().customView!!.findViewById<android.widget.TextView>(R.id.openDocumentTabTitle)
                    assertNotNull("the web page icon", title.compoundDrawablesRelative[0])
                    assertTrue("the reader's own tab is selected", stem in readerTabTitles()[tabs.selectedTabPosition])
                }
                screenshot("8-reader-tabs")
                // Its tab menu has no PDF items.
                scenario.onActivity { liveTab().view.performLongClick() }
                awaitText(context.getString(R.string.copy_document_tab_name))
                assertNull(findText(context.getString(R.string.copy_document_for_agent)))
                automation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
                awaitGone(context.getString(R.string.copy_document_tab_name))

                // Tapping its tab brings the page back as it was (not loaded again).
                scenario.onActivity { liveTab().select() }
                awaitText(address)
                awaitTabTitles("the live page in front") { "Neutral curves" in it }
                // The same address again (another passage): the same tab, the page not loaded again.
                context.startActivity(requireNotNull(LivePageActivity.linkIntent(context, "$address#:~:text=Loss", "Neutral link")))
                SystemClock.sleep(1_500)
                assertEquals(1, awaitLiveTasks(tabUri) { true }.size)
                assertEquals("brought back, not loaded again", 1, pages.pageRequests.size)

                // Closing its tab removes its task; the reader's tab is shown and lists it no more.
                clickDescription(context.getString(R.string.close_document_tab_named, "Neutral curves"))
                awaitLiveTasks(tabUri) { it.isEmpty() }
                awaitReader("the reader without the page") { readerTabTitles().let { "Neutral curves" !in it && it.any { title -> stem in title } } }
            }
        } finally {
            pdf.delete()
        }
    }

    // ---- Helpers ------------------------------------------------------------------------------

    private fun writeNeutralPdf(pdf: File) {
        val document = PdfDocument()
        try {
            val page = document.startPage(PdfDocument.PageInfo.Builder(600, 800, 1).create())
            page.canvas.drawText("Neutral notes", 45f, 65f, Paint().apply { textSize = 18f })
            document.finishPage(page)
            pdf.parentFile!!.mkdirs()
            pdf.outputStream().use(document::writeTo)
        } finally { document.close() }
    }

    private fun readerIntent(pdf: File) = Intent(context, MainActivity::class.java).apply {
        action = Intent.ACTION_VIEW
        setDataAndType(Uri.fromFile(pdf), "application/pdf")
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    /** The app's tasks of the live page at [tabUri], as Thoughts' tabs read them, once [until] holds. */
    private fun awaitLiveTasks(tabUri: String, until: (List<ActivityManager.RecentTaskInfo>) -> Boolean): List<ActivityManager.RecentTaskInfo> {
        val deadline = SystemClock.uptimeMillis() + 15_000
        while (true) {
            val tasks = context.getSystemService(ActivityManager::class.java).appTasks
                .mapNotNull { runCatching { it.taskInfo }.getOrNull() }.filter { it.baseIntent.data?.toString() == tabUri }
            if (until(tasks)) return tasks
            if (SystemClock.uptimeMillis() > deadline) fail("live page tasks: $tasks")
            SystemClock.sleep(150)
        }
    }

    /** The titles of the open-document tabs on screen (any window of the app). */
    private fun tabTitles(): List<String> = nodes()
        .filter { it.viewIdResourceName?.endsWith(":id/openDocumentTabTitle") == true }
        .mapNotNull { it.text?.toString() }

    private fun awaitTabTitles(message: String, until: (List<String>) -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 20_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (until(tabTitles())) return
            SystemClock.sleep(150)
        }
        fail("$message: tabs on screen ${tabTitles()}")
    }

    private fun clickTabTitled(title: String) {
        val node = nodes().firstOrNull { it.viewIdResourceName?.endsWith(":id/openDocumentTabTitle") == true && it.text?.toString() == title }
        click(requireNotNull(node) { "no tab \"$title\": ${tabTitles()}" })
    }

    /** Close, in the live page's menu grid. */
    private fun closeFromMenu() {
        clickDescription(context.getString(R.string.actions))
        clickButton(context.getString(R.string.close))
    }


    private fun stub(address: String, title: String) = """<!doctype html>
<html lang="en"><head><meta charset="utf-8">
<meta name="thoughts-live-page" content="$address">
<title>$title</title></head>
<body><p>Live page: <a href="$address">$address</a>.
It opens in Thoughts, on a device that can reach this address.</p></body></html>
"""

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    /** The Library's source list has [path] with [html] (as OfflineHtmlInstrumentedTest seeds it). */
    private fun seedLibraryPage(path: String, html: ByteArray) {
        val name = "live-page-${TestRunIdentity.id}.pdf"
        val staging = File(context.filesDir, "source-editor/bundle-staging")
        val objects = File(staging, "objects").apply { mkdirs() }
        fun store(raw: ByteArray): String = sha256(raw).also { File(objects, it).writeBytes(raw) }
        val objectId = store(html)
        val pdf = JsonObject().apply {
            addProperty("filename", name); addProperty("pdf_sha256", "b".repeat(64)); addProperty("page_count", 1)
            add("segments", JsonArray().apply { add(JsonObject().apply {
                addProperty("start_page", 1); addProperty("page_count", 1); addProperty("source_available", false)
            }) })
        }
        val manifest = JsonObject().apply {
            addProperty("schema_version", 3); add("sources", JsonArray()); add("pdfs", JsonArray().apply { add(pdf) })
            add("resources", JsonArray().apply { add(JsonObject().apply {
                addProperty("kind", "html_attachment"); addProperty("path", path); addProperty("sha256", objectId)
                addProperty("object", objectId); addProperty("bytes", html.size)
                add("pdf_filenames", JsonArray().apply { add(name) })
            }) })
        }
        val id = store(manifest.toString().toByteArray())
        File(staging, "index.json").writeText("{\"schema_version\":3,\"bundle_id\":\"$id\",\"manifest_object\":\"$id\"}")
        assertNotNull(OfflineSourceBundleStore(context).importLatest())
        staging.deleteRecursively()
        assertNotNull(OfflineSourceBundleStore(context).htmlAttachmentFile(path, null))
    }

    /** What the Library's source list does for a page ([HtmlAttachmentActivity.openSource]), from outside an activity. */
    private fun openFromLibrary(path: String) {
        context.startActivity(Intent(context, HtmlAttachmentActivity::class.java)
            .putExtra("link", "thoughts-html:$path").putExtra("from_sources", true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun freePort(): Int = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }

    private fun livePageProcessRunning(): Boolean {
        val manager = context.getSystemService(ActivityManager::class.java)
        return manager.runningAppProcesses.orEmpty().any { it.processName == "${context.packageName}:${LivePageProcess.NAME}" }
    }

    private fun nodes(): List<AccessibilityNodeInfo> {
        val roots = automation.windows.mapNotNull { it.root } + listOfNotNull(automation.rootInActiveWindow)
        val all = mutableListOf<AccessibilityNodeInfo>()
        fun walk(node: AccessibilityNodeInfo?) {
            if (node == null) return
            all += node
            for (index in 0 until node.childCount) walk(node.getChild(index))
        }
        roots.forEach(::walk)
        return all
    }

    private fun findText(text: String): AccessibilityNodeInfo? =
        nodes().firstOrNull { it.text?.toString()?.contains(text) == true }

    private fun awaitText(text: String, timeoutMs: Long = 25_000): AccessibilityNodeInfo {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            findText(text)?.let { return it }
            SystemClock.sleep(150)
        }
        fail("not shown: \"$text\"; on screen: ${nodes().mapNotNull { it.text?.toString() }.filter { it.isNotBlank() }}")
        error("unreachable")
    }

    private fun awaitGone(text: String, timeoutMs: Long = 15_000) {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            if (findText(text) == null) return
            SystemClock.sleep(150)
        }
        fail("still shown: \"$text\"")
    }

    private fun click(node: AccessibilityNodeInfo) {
        var target: AccessibilityNodeInfo? = node
        while (target != null && !target.isClickable) target = target.parent
        assertTrue("clicked", requireNotNull(target) { "nothing clickable" }.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        instrumentation.waitForIdleSync()
    }

    private fun clickButton(label: String, timeoutMs: Long = 20_000) {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            nodes().firstOrNull { it.text?.toString().equals(label, ignoreCase = true) && it.isEnabled }?.let { return click(it) }
            SystemClock.sleep(150)
        }
        fail("no button \"$label\"")
    }

    private fun clickDescription(description: String) {
        val deadline = SystemClock.uptimeMillis() + 15_000
        while (SystemClock.uptimeMillis() < deadline) {
            nodes().firstOrNull { it.contentDescription?.toString() == description && it.isClickable && it.packageName == context.packageName }
                ?.let { return click(it) }
            SystemClock.sleep(150)
        }
        fail("nothing described \"$description\"")
    }

    /** Leaves no live page open for the next test: each is a task of its own. */
    private fun closeLivePage() {
        context.getSystemService(ActivityManager::class.java).appTasks
            .filter { task -> runCatching { isLivePageTab(task.taskInfo.baseIntent.data?.toString()) }.getOrDefault(false) }
            .forEach { runCatching { it.finishAndRemoveTask() } }
        SystemClock.sleep(800)
    }

    private fun screenshot(name: String) {
        instrumentation.waitForIdleSync()
        SystemClock.sleep(700)
        automation.executeShellCommand("screencap -p /data/local/tmp/live-page-$name.png").close()
        SystemClock.sleep(500)
    }

    /**
     * The live page: `/` sets a cookie and its script reports what it sees to `/report`
     * (the cookie it was sent, localStorage from an earlier visit, any Thoughts bridge).
     */
    private class PageServer(port: Int) : AutoCloseable {
        data class Request(val path: String, val cookie: String)

        val pageRequests = CopyOnWriteArrayList<Request>()
        val reports = CopyOnWriteArrayList<Map<String, String>>()
        private val socket = ServerSocket().apply {
            reuseAddress = true
            bind(java.net.InetSocketAddress(InetAddress.getByName("127.0.0.1"), port))
        }
        private val thread = Thread({
            while (!socket.isClosed) {
                val client = runCatching { socket.accept() }.getOrNull() ?: break
                runCatching { answer(client) }
            }
        }, "live-page-test-server").apply { isDaemon = true; start() }

        private fun answer(client: Socket): Unit = client.use {
            val input = client.getInputStream().bufferedReader(Charsets.ISO_8859_1)
            val requestLine = input.readLine() ?: return@use
            val headers = generateSequence { input.readLine()?.takeIf { it.isNotEmpty() } }.toList()
            val cookie = headers.firstOrNull { it.startsWith("Cookie:", ignoreCase = true) }?.substringAfter(':')?.trim().orEmpty()
            val target = requestLine.split(' ').getOrElse(1) { "/" }
            val path = target.substringBefore('?')
            val (status, type, body, extra) = when (path) {
                "/" -> {
                    pageRequests += Request(target, cookie)
                    Quad("200 OK", "text/html; charset=utf-8", PAGE, "Set-Cookie: visit=seen; Path=/\r\n")
                }
                "/report" -> {
                    reports += target.substringAfter('?', "").split('&').filter { '=' in it }.associate {
                        URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8")
                    }
                    Quad("200 OK", "text/plain; charset=utf-8", "ok", "")
                }
                else -> Quad("404 Not Found", "text/plain; charset=utf-8", "not found", "")
            }
            val bytes = body.toByteArray()
            client.getOutputStream().apply {
                write(("HTTP/1.1 $status\r\nContent-Type: $type\r\nContent-Length: ${bytes.size}\r\nCache-Control: no-store\r\n" +
                    extra + "Connection: close\r\n\r\n").toByteArray(Charsets.ISO_8859_1))
                write(bytes)
                flush()
            }
        }

        private data class Quad(val status: String, val type: String, val body: String, val extra: String)

        fun awaitReport(count: Int, timeoutMs: Long = 25_000): Map<String, String> {
            val deadline = SystemClock.uptimeMillis() + timeoutMs
            while (SystemClock.uptimeMillis() < deadline) {
                if (reports.size >= count) return reports[count - 1]
                SystemClock.sleep(100)
            }
            fail("report $count not received; pages ${pageRequests.toList()}, reports ${reports.toList()}")
            error("unreachable")
        }

        override fun close() {
            runCatching { socket.close() }
            thread.join(2_000)
        }

        companion object {
            const val PAGE = """<!doctype html><html><head><meta name="viewport" content="width=device-width">
<title>Neutral curves</title></head><body><h1 id="state">Neutral curves</h1><p>Loss 0.42 at step 1000.</p>
<script>
var before = null;
try { before = localStorage.getItem('k'); localStorage.setItem('k', 'kept'); } catch (e) { before = 'error ' + e; }
var q = 'stored=' + encodeURIComponent(String(before)) +
  '&bridge=' + (typeof window.ThoughtsViewerBridge) + '&viewer=' + (typeof window.ThoughtsViewer);
fetch('/report?' + q).then(function () { document.getElementById('state').textContent = 'Neutral curves reported'; });
</script></body></html>"""
        }
    }
}
