// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.html

import android.app.Activity
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.VisibleForTesting
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceManager
import com.gitlab.mudlej.MjPdfReader.R
import com.gitlab.mudlej.MjPdfReader.core.io.browserLinkIntent
import com.gitlab.mudlej.MjPdfReader.core.ui.copyToClipboard
import com.gitlab.mudlej.MjPdfReader.data.Preferences
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNotesPush
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentStudyMode
import com.gitlab.mudlej.MjPdfReader.data.html.HtmlAttachmentCards
import com.gitlab.mudlej.MjPdfReader.data.html.HtmlAttachmentFile
import com.gitlab.mudlej.MjPdfReader.data.html.HtmlReaderModel
import com.gitlab.mudlej.MjPdfReader.data.html.LivePageStub
import com.gitlab.mudlej.MjPdfReader.data.review.ReviewStore
import com.gitlab.mudlej.MjPdfReader.data.source.OfflineSourceBundleStore
import com.gitlab.mudlej.MjPdfReader.databinding.ActivityHtmlPageBinding
import com.gitlab.mudlej.MjPdfReader.ui.agentnotes.AgentNotesListActivity
import com.gitlab.mudlej.MjPdfReader.ui.agentnotes.StudyModeControls
import com.gitlab.mudlej.MjPdfReader.ui.home.HomeActivity
import com.gitlab.mudlej.MjPdfReader.ui.links.HtmlAttachmentLink
import com.gitlab.mudlej.MjPdfReader.ui.reader.CurrentDocumentSnapshot
import com.gitlab.mudlej.MjPdfReader.ui.reader.DocumentTabsHost
import com.gitlab.mudlej.MjPdfReader.ui.reader.HTML_PAGE_TAB_SCHEME
import com.gitlab.mudlej.MjPdfReader.ui.reader.OpenDocumentTabsController
import com.gitlab.mudlej.MjPdfReader.ui.reader.actions.ReaderAction
import com.gitlab.mudlej.MjPdfReader.ui.reader.actions.ReaderMenuContent
import com.gitlab.mudlej.MjPdfReader.ui.reader.actions.ReaderMenuSection
import com.gitlab.mudlej.MjPdfReader.ui.reader.actions.showReaderActionsDialog
import com.gitlab.mudlej.MjPdfReader.ui.reader.isHtmlPageTab
import com.gitlab.mudlej.MjPdfReader.ui.review.ReviewCardDetailsActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * HTML attachment pages opened outside the reader (the Library's source list), and the
 * **Open in browser** path for every page.
 *
 * In-app (the default): the page with its own scripts and its review cards highlighted, in a window
 * shaped as the reader's: one of the open-document
 * tabs (its own task, data `thoughts-html-page:<path>`, so opening it again shows that tab), Home
 * in the bar, and the reader's menu grid with Open in browser, Agent notes, Study session, Reload
 * and Close. Cards are made from the reader
 * ([com.gitlab.mudlej.MjPdfReader.ui.reader.HtmlAttachmentReaderController]), where the document
 * whose link opened the page owns them.
 *
 * In the browser (`browser` extra, and desktop file links with a local copy): the old loopback
 * server ([OfflineHtmlService]) and the external browser.
 *
 * A live page (its HTML is a live stub, protocol/html-live-pages.md) opens in [LivePageActivity]
 * instead; in the browser it shows its stub, which links its address.
 */
class HtmlAttachmentActivity : AppCompatActivity(), DocumentTabsHost {
    private val link get() = intent.getStringExtra("link").orEmpty()
    private val filename get() = intent.getStringExtra("pdf").orEmpty()
    private val inBrowser get() = intent.getBooleanExtra("browser", false)
    private val localCopies get() = LocalHtmlAttachments(File(filesDir, "local-html-attachments"))
    private var choosingFile = false
    private var page: HtmlAttachmentView? = null
    private var shown: HtmlAttachmentFile? = null
    private var ready = false
    private var pageTitle: String? = null
    /** The reader's tabs; this window is one of them when it was opened as a page tab. */
    private var tabs: OpenDocumentTabsController? = null
    private val chooseHtml = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) finish() else lifecycleScope.launch {
            try {
                val html = withContext(Dispatchers.IO) {
                    requireNotNull(contentResolver.openInputStream(uri)).use { localCopies.save(filename, link, it) }
                }
                openBrowser(html)
            } catch (error: Exception) { fail(error) }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        choosingFile = savedInstanceState?.getBoolean("choosingFile") ?: false
        if (choosingFile) return
        lifecycleScope.launch {
            try {
                if (LocalHtmlAttachments.handles(link)) {
                    val html = withContext(Dispatchers.IO) { localCopies.get(filename, link) }
                    if (html != null) openBrowser(html) else promptForCopy()
                    return@launch
                }
                val path = HtmlAttachmentLink.parse(link) ?: error("This HTML attachment link is invalid.")
                val pdf = filename.takeUnless { intent.getBooleanExtra("from_sources", false) || it.isBlank() }
                val attachment = withContext(Dispatchers.IO) {
                    resolveForTest?.invoke(path, pdf) ?: OfflineSourceBundleStore(this@HtmlAttachmentActivity).htmlAttachmentFile(path, pdf)
                } ?: error(getString(R.string.html_attachment_not_downloaded))
                // A live page's stub (protocol/html-live-pages.md): its address opens in the live page view.
                val live = if (inBrowser) null else withContext(Dispatchers.IO) { LivePageStub.read(attachment.file) }
                if (live != null) {
                    startActivity(LivePageActivity.intent(this@HtmlAttachmentActivity, live, attachment.path))
                    finish()
                    return@launch
                }
                if (inBrowser) openBrowser(attachment.file) else showInApp(attachment)
            } catch (error: Exception) { fail(error) }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("choosingFile", choosingFile)
        super.onSaveInstanceState(outState)
    }

    // ---- In the app ---------------------------------------------------------------------------

    private fun showInApp(attachment: HtmlAttachmentFile) {
        shown = attachment
        // The theme has no action bar (the browser path shows nothing): the reader's bar and tabs of its own.
        val binding = ActivityHtmlPageBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setSupportActionBar(binding.htmlPageToolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.setHomeAsUpIndicator(R.drawable.ic_home)
        // The page's name is its tab's, as a document's is.
        supportActionBar?.setDisplayShowTitleEnabled(false)
        val name = HtmlAttachmentCards.servedName(attachment.path)
        pageTitle = name
        title = name
        @Suppress("DEPRECATION")
        setTaskDescription(ActivityManager.TaskDescription(name))
        if (isHtmlPageTab(intent.data?.toString())) {
            tabs = OpenDocumentTabsController(this, this, binding.htmlPageTabs) {
                CurrentDocumentSnapshot(uri = intent.data?.toString(), title = pageTitle)
            }
            tabs?.refresh(isFullscreen = false)
        }
        val view = HtmlAttachmentView(this).apply {
            listener = HtmlAttachmentView.Listener { type, message -> onViewerMessage(type, message) }
            onExternalLink = { uri -> runCatching { startActivity(browserLinkIntent(uri.toString())) } }
            selectionMenu = object : HtmlEditionView.SelectionMenu {
                override fun populate(menu: Menu) {
                    menu.addSelectionAction(this@HtmlAttachmentActivity, ITEM_COPY, 0, R.string.copy, R.drawable.ic_copy)
                }
                override fun onItem(item: MenuItem): Boolean {
                    if (item.itemId != ITEM_COPY) return false
                    page?.call("copySelection") { result ->
                        val text = result.getOrNull()?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
                        if (text.isNotBlank()) copyToClipboard(this@HtmlAttachmentActivity, getString(R.string.selected_text), text)
                        page?.call("clearSelection")
                    }
                    return true
                }
            }
        }
        page = view
        binding.htmlPageContent.addView(view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        view.show(attachment, JsonObject().apply { addProperty("theme", "system") })
        invalidateOptionsMenu()
    }

    private fun onViewerMessage(type: String, message: JsonObject) {
        when (type) {
            "ready" -> {
                ready = true
                highlightCards()
            }
            "itemTapped" -> {
                val id = message.get("id")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
                if (id in highlighted) startActivity(ReviewCardDetailsActivity.intent(this, id))
            }
        }
    }

    private var highlighted: Set<String> = emptySet()

    /** The page's review cards, by their text quotes. */
    private fun highlightCards() {
        val attachment = shown ?: return
        lifecycleScope.launch {
            val cards = withContext(Dispatchers.IO) {
                runCatching {
                    ReviewStore(applicationContext).browserCards().map { it.card }.filter { card ->
                        card.approved && card.schedule?.deleted != true && card.htmlAttachment?.path == attachment.path
                    }
                }.getOrDefault(emptyList())
            }
            if (shown !== attachment || !ready) return@launch
            highlighted = cards.map { it.id }.toSet()
            page?.call("setItems", JsonArray().apply {
                add(JsonArray().apply {
                    cards.forEach { card -> add(HtmlReaderModel.viewerCard(card.id, emptyList(), card.htmlAttachment!!.quote, style = "card")) }
                })
                add(JsonArray()); add(JsonArray())
            })
        }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        if (shown == null) return false
        // One menu button, as the reader's: every action of the page is in its grid.
        menu.add(0, ITEM_ACTIONS, 0, R.string.actions).setIcon(R.drawable.ic_burger_menu)
            .setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            ITEM_ACTIONS -> showActions()
            android.R.id.home -> startActivity(Intent(this, HomeActivity::class.java))
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }

    /** The reader's menu grid with what applies to a page; Study session shows as it does in the reader. */
    @VisibleForTesting
    internal fun showActions() {
        val attachment = shown ?: return
        val instant = AgentNotesPush.isActive(this) || AgentStudyMode.isOn(this)
        showReaderActionsDialog(this, ReaderMenuContent(listOf(ReaderMenuSection(listOf(
            ReaderAction(R.string.html_attachment_open_in_browser, R.drawable.ic_open_in_new) {
                lifecycleScope.launch {
                    runCatching { openBrowser(attachment.file, finish = false) }.onFailure { fail(Exception(it.message, it)) }
                }
            },
            ReaderAction(R.string.agent_notes, R.drawable.ic_agent_note_outline) {
                startActivity(AgentNotesListActivity.intent(this))
            },
            ReaderAction(R.string.agent_notes_study_session,
                if (instant) R.drawable.ic_agent_note else R.drawable.ic_agent_note_outline) {
                StudyModeControls.showPanel(this, Preferences(PreferenceManager.getDefaultSharedPreferences(this)))
            },
            ReaderAction(R.string.html_attachment_reload, R.drawable.ic_refresh) { reload() },
            ReaderAction(R.string.close, R.drawable.ic_close) { finish() },
        )))))
    }

    /** Reload: the page as the phone has it now (a Sync may have brought a newer version). */
    private fun reload() {
        val current = shown ?: return
        lifecycleScope.launch {
            val pdf = filename.takeUnless { intent.getBooleanExtra("from_sources", false) || it.isBlank() }
            val fresh = withContext(Dispatchers.IO) {
                runCatching { OfflineSourceBundleStore(this@HtmlAttachmentActivity).htmlAttachmentFile(current.path, pdf) }.getOrNull()
            } ?: current
            shown = fresh
            ready = false
            highlighted = emptySet()
            page?.show(fresh, JsonObject().apply { addProperty("theme", "system") })
        }
    }

    override fun onResume() {
        super.onResume()
        tabs?.refresh(isFullscreen = false)
    }

    override fun onDestroy() {
        tabs?.release()
        tabs = null
        page?.destroy()
        page = null
        super.onDestroy()
    }

    // ---- In the browser -----------------------------------------------------------------------

    private fun promptForCopy() {
        MaterialAlertDialogBuilder(this)
            .setTitle("Choose a local HTML copy")
            .setMessage("This PDF links to an HTML file on another computer. Choose a copy saved on this phone. Thoughts will remember it for this PDF and open it offline in your browser.")
            .setPositiveButton("Choose HTML") { _, _ ->
                choosingFile = true
                chooseHtml.launch(arrayOf("text/html", "application/xhtml+xml", "application/octet-stream"))
            }
            .setNegativeButton(android.R.string.cancel) { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .show()
    }

    private suspend fun openBrowser(html: File, finish: Boolean = true) {
        val url = withContext(Dispatchers.IO) { OfflineHtmlService.serve(html) }
        ContextCompat.startForegroundService(this, Intent(this, OfflineHtmlService::class.java))
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE))
        if (finish) finish()
    }

    private fun fail(error: Exception) {
        Toast.makeText(this, error.message ?: "Could not open the HTML attachment.", Toast.LENGTH_LONG).show()
        if (shown == null) finish()
    }

    companion object {
        private const val ITEM_COPY = 301
        private const val ITEM_ACTIONS = 302

        /** Instrumented tests: the page file for a path, instead of the Library's source bundle. */
        @VisibleForTesting
        internal var resolveForTest: ((path: String, pdf: String?) -> HtmlAttachmentFile?)? = null

        /**
         * A page in the app, as a tab of its own: a task per page (its data names the page), so
         * opening the page again shows its tab. The window's last step removes the task
         * (autoRemoveFromRecents), also when a live page's view takes its place.
         */
        private fun pageTab(context: Context, path: String): Intent =
            Intent(context, HtmlAttachmentActivity::class.java)
                .setData(Uri.parse("$HTML_PAGE_TAB_SCHEME:$path"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT)
                .apply { if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
                .putExtra("link", "thoughts-html:$path")

        /** A page of the Library's source list: in the app. */
        fun openSource(context: Context, path: String) {
            if (!HtmlAttachmentLink.isPath(path)) return
            context.startActivity(pageTab(context, path).putExtra("from_sources", true))
        }

        /** Open in browser: the page through the loopback server in the external browser (the old path). */
        fun openInBrowser(context: Context, path: String, pdfFilename: String?) {
            if (!HtmlAttachmentLink.isPath(path)) return
            context.startActivity(Intent(context, HtmlAttachmentActivity::class.java)
                .putExtra("link", "thoughts-html:$path").putExtra("browser", true)
                .apply { if (pdfFilename.isNullOrBlank()) putExtra("from_sources", true) else putExtra("pdf", pdfFilename) })
        }

        /**
         * A link of [pdfFilename] outside the reader: a `thoughts-html:` page in the app, a desktop
         * file link through its local copy in the browser. False when [link] is neither.
         */
        fun open(context: Context, link: String?, pdfFilename: String): Boolean {
            if (link == null || (!link.startsWith("thoughts-html:", true) && !LocalHtmlAttachments.handles(link))) return false
            val path = HtmlAttachmentLink.parse(link)
            val intent = if (path != null) pageTab(context, path).putExtra("link", link)
                else Intent(context, HtmlAttachmentActivity::class.java).putExtra("link", link)
            context.startActivity(intent.putExtra("pdf", pdfFilename))
            return true
        }
    }
}
