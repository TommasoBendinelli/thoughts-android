// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.html

import android.app.Activity
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.text.TextUtils
import android.util.Log
import android.util.TypedValue
import android.view.ActionMode
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.VisibleForTesting
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.Toolbar
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.gitlab.mudlej.MjPdfReader.R
import com.gitlab.mudlej.MjPdfReader.core.io.browserLinkIntent
import com.gitlab.mudlej.MjPdfReader.core.ui.AppSnackbar
import com.gitlab.mudlej.MjPdfReader.core.ui.copyToClipboard
import com.gitlab.mudlej.MjPdfReader.data.html.LivePageAddress
import com.gitlab.mudlej.MjPdfReader.data.html.LivePageCaptures
import com.gitlab.mudlej.MjPdfReader.data.html.LivePageConsent
import com.gitlab.mudlej.MjPdfReader.data.html.LivePageFeedback
import com.gitlab.mudlej.MjPdfReader.data.html.LivePageFeedbackAction
import com.gitlab.mudlej.MjPdfReader.data.html.LivePageFeedbackRequest
import com.gitlab.mudlej.MjPdfReader.data.html.LivePageFeedbackTarget
import com.gitlab.mudlej.MjPdfReader.data.html.LivePageStub
import com.gitlab.mudlej.MjPdfReader.data.html.TextFragment
import com.gitlab.mudlej.MjPdfReader.databinding.ActivityHtmlPageBinding
import com.gitlab.mudlej.MjPdfReader.ui.home.HomeActivity
import com.gitlab.mudlej.MjPdfReader.ui.reader.CurrentDocumentSnapshot
import com.gitlab.mudlej.MjPdfReader.ui.reader.DocumentTabsHost
import com.gitlab.mudlej.MjPdfReader.ui.reader.OpenDocumentTabsController
import com.gitlab.mudlej.MjPdfReader.ui.reader.actions.ReaderAction
import com.gitlab.mudlej.MjPdfReader.ui.reader.actions.ReaderMenuContent
import com.gitlab.mudlej.MjPdfReader.ui.reader.actions.ReaderMenuSection
import com.gitlab.mudlej.MjPdfReader.ui.reader.actions.showReaderActionsDialog
import com.gitlab.mudlej.MjPdfReader.ui.reader.isLivePageTab
import com.gitlab.mudlej.MjPdfReader.ui.reader.livePageTabUri
import com.gitlab.mudlej.MjPdfReader.ui.reader.livePageTitle
import com.google.android.material.button.MaterialButton
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * A live HTML page (protocol/html-live-pages.md §2): a `thoughts-html:` page whose HTML is a live
 * stub opens here instead of the sealed viewer, in the live page process ([LivePageProcess]).
 *
 * - **Ask once per origin.** "This page loads <origin> from the network. Open it?" (Open / Cancel);
 *   Open is remembered for the origin on this device ([LivePageConsent]); Cancel closes the page.
 * - **The page** in a [LivePageView]: network and scripts, no Thoughts bridge, its own store that
 *   is emptied when the last live page closes. No review cards: those need an embedded page (a
 *   snapshot, taken on the Mac).
 * - **Text feedback** (§2.1), when the page was opened from a document's link ([LivePageFeedbackTarget]):
 *   the selection's toolbar offers Like, Dislike, Question…, Comment… and Copy. The reader reads the selection
 *   with its own read-only script ([LivePageView.readSelection]) and copies what the page shows
 *   ([LivePageView.capture]); [LivePageFeedbackActivity], in Thoughts' own process, saves the record
 *   (and shows the comment editor): this process has none of Thoughts' stores. The record belongs to
 *   the load of the page shown ([LivePageView.loadedAt], `anchor.live`): each load is a version of the
 *   page, so after a Reload its likes, dislikes and questions are from an earlier version. The quote
 *   is never marked on the page (the page's scripts could read any mark).
 * - **Unreachable.** "This live page is at <address>, which this device cannot reach." with Retry
 *   (for localhost: the phone itself).
 * - **Bar.** "Live · <address>" with Reload (no Take Snapshot on the phone), shaped as the reader's
 *   (live websites as tabs, as the Library's HTML pages): Home, and the reader's menu
 *   grid with Open in browser, Reload and Close.
 * - **A tab.** Each page is a task of its own (data `thoughts-live-page:<address>`, NEW_DOCUMENT), so
 *   it is one of the open-document tabs next to the PDFs, with the web page icon, titled by the page's
 *   own title (its task's label: the tabs of Thoughts' process read it from the task, never from this
 *   process); opening the same address again shows its tab. Its tabs are read from the tasks alone
 *   ([OpenDocumentTabsController] without library titles): this process reads none of Thoughts' stores.
 * - Cleartext `http` is loaded only from local and private hosts; another http address says so
 *   instead of loading ([LivePageAddress.loadsOnThisPhone]).
 * - **A web link of a note** ([linkIntent]) opens here too, in Thoughts rather than the browser: the tap
 *   is the person's choice, so nothing is asked first; the bar shows the address with Reload and Open
 *   in browser, and a text fragment (`#:~:text=…`) is found and scrolled to once the page has loaded
 *   ([TextFragment]).
 */
class LivePageActivity : AppCompatActivity(), LivePageView.Events, DocumentTabsHost {
    private lateinit var address: LivePageAddress
    private lateinit var frame: FrameLayout
    private lateinit var messagePanel: LinearLayout
    private lateinit var messageText: TextView
    private lateinit var messageButton: MaterialButton
    /** Reload can load the page (not while the page cannot be loaded at all). */
    private var reloadEnabled = true
    /** The open-document tabs, when this page was opened as a tab of its own. */
    private var tabs: OpenDocumentTabsController? = null
    /** The tab's name: the page's own title, else the one it was opened with, else its host. */
    internal var tabTitle: String = ""
        private set
    private var page: LivePageView? = null
    private var consentDialog: AlertDialog? = null
    private var counted = false
    /** Whether a page of the origin is on screen (a later stopped navigation is only a note). */
    private var pageShown = false
    /** The URL Retry opens: the address, or the page of its origin that could not be loaded. */
    private var retryUrl: String? = null
    /** The page and the document its text feedback belongs to; null: the WebView's own toolbar (§2.1). */
    private var feedback: LivePageFeedbackTarget? = null
    /** A selection action is reading the selection or copying the page: one at a time. */
    private var marking = false
    /** The server does not take pictures on feedback (as last seen): the page is not copied for it. */
    private var noPictures = false
    /** Opened from a note's web link: the person chose it, nothing is asked ([linkIntent]). */
    private var fromLink = false
    /** The passage the link names, found once after the first load. */
    private var textFragment: TextFragment? = null

    /** Thoughts saved the feedback (or did not): what it says, under the page. */
    private val saved = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val text = result.data?.getStringExtra(LivePageFeedbackActivity.EXTRA_MESSAGE)?.takeIf(String::isNotBlank)
            ?: return@registerForActivityResult
        if (::frame.isInitialized) AppSnackbar.make(frame, text, Snackbar.LENGTH_LONG).show()
    }

    /** Tests: the message shown instead of the page, or null. */
    internal val message: String? get() = messageText.text?.toString()?.takeIf { messagePanel.visibility == View.VISIBLE }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val parsed = LivePageAddress.parse(intent.getStringExtra(EXTRA_ADDRESS))
        // Only in its own process: its store must never be the one Thoughts' own views use.
        if (parsed == null || !LivePageProcess.isCurrent()) {
            finish()
            return
        }
        address = parsed
        feedback = LivePageFeedbackTarget.fromExtras { intent.getStringExtra(it) }
        noPictures = intent.getBooleanExtra(EXTRA_NO_PICTURES, false)
        fromLink = intent.getBooleanExtra(EXTRA_FROM_LINK, false)
        textFragment = TextFragment.of(address.url)
        counted = true
        openPages++
        val givenTitle = intent.getStringExtra(EXTRA_TITLE)?.trim()?.takeIf { it.isNotEmpty() }
        val pageTitle = givenTitle ?: address.url
        title = pageTitle
        setContentView(buildLayout())
        showTabTitle(givenTitle ?: address.host)
        onBackPressedDispatcher.addCallback(this) {
            val view = page
            if (view != null && pageShown && view.canGoBack()) view.goBack() else finish()
        }
        when {
            !LivePageProcess.supported -> showMessage(getString(R.string.live_page_needs_android_9))
            !address.loadsOnThisPhone -> showMessage(getString(R.string.live_page_http_refused, address.url))
            fromLink || LivePageConsent.of(this).allowed(address) -> load()
            else -> askConsent(pageTitle)
        }
    }

    private fun askConsent(pageTitle: String) {
        consentDialog = MaterialAlertDialogBuilder(this)
            .setTitle(pageTitle)
            .setMessage(getString(R.string.live_page_consent, address.origin))
            .setPositiveButton(R.string.live_page_open) { _, _ ->
                LivePageConsent.of(this).allow(address)
                load()
            }
            .setNegativeButton(android.R.string.cancel) { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .show()
    }

    /**
     * The same address opened again (its tab, NEW_DOCUMENT): the feedback target of the document that
     * opened it now, and the passage a link names, on the page shown.
     */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (!::address.isInitialized) return
        setIntent(intent)
        LivePageFeedbackTarget.fromExtras { intent.getStringExtra(it) }?.let { target ->
            feedback = target
            noPictures = intent.getBooleanExtra(EXTRA_NO_PICTURES, false)
            page?.selectionActions = selectionActions
        }
        val fragment = LivePageAddress.parse(intent.getStringExtra(EXTRA_ADDRESS))?.let { TextFragment.of(it.url) } ?: return
        if (pageShown && page != null) findPassage(fragment, FIND_ATTEMPTS) else textFragment = fragment
    }

    /** The tab's name, as Thoughts' tabs read it: this task's label. */
    private fun showTabTitle(name: String) {
        if (name == tabTitle) return
        tabTitle = name
        @Suppress("DEPRECATION")
        setTaskDescription(ActivityManager.TaskDescription(name))
        tabs?.refresh(isFullscreen = false)
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        if (!::address.isInitialized) return false
        menu.add(0, ITEM_RELOAD, 0, R.string.live_page_reload).setIcon(R.drawable.ic_refresh).apply {
            setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
            isEnabled = reloadEnabled
        }
        // One menu button, as the reader's: every action of the page is in its grid.
        menu.add(0, ITEM_ACTIONS, 1, R.string.actions).setIcon(R.drawable.ic_burger_menu)
            .setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            ITEM_RELOAD -> reload()
            ITEM_ACTIONS -> showActions()
            // The Library, in Thoughts' own process.
            android.R.id.home -> startActivity(Intent(this, HomeActivity::class.java))
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }

    /** The reader's menu grid with what applies to a live page: nothing of a PDF, nothing of Thoughts' stores. */
    @VisibleForTesting
    internal fun showActions() {
        showReaderActionsDialog(this, ReaderMenuContent(listOf(ReaderMenuSection(listOf(
            ReaderAction(R.string.html_attachment_open_in_browser, R.drawable.ic_open_in_new) {
                openExternal(Uri.parse(page?.url ?: address.url))
            },
            ReaderAction(R.string.live_page_reload, R.drawable.ic_refresh, enabled = reloadEnabled) { reload() },
            ReaderAction(R.string.close, R.drawable.ic_close) { finish() },
        )))))
    }

    override fun onResume() {
        super.onResume()
        tabs?.refresh(isFullscreen = false)
    }

    private val canLoad: Boolean
        get() = LivePageProcess.supported && address.loadsOnThisPhone && (fromLink || LivePageConsent.of(this).allowed(address))

    private fun load(url: String = address.url) {
        if (!canLoad) return
        hideMessage()
        pageShown = false
        val view = page ?: LivePageView(this, address, this).also {
            page = it
            it.followsRedirects = fromLink
            if (feedback != null) it.selectionActions = selectionActions
            frame.addView(it, 0, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        view.visibility = View.VISIBLE
        view.open(url)
    }

    private fun reload() {
        if (!canLoad) return
        val view = page
        if (view == null || messagePanel.visibility == View.VISIBLE) load(retryUrl ?: address.url) else view.reload()
    }

    // ---- What the page did ---------------------------------------------------------------------

    override fun onUnreachable(url: String) {
        val uri = Uri.parse(url)
        retryUrl = url.takeIf { address.sameOrigin(uri.scheme, uri.host, uri.port) } ?: address.url
        val text = getString(R.string.live_page_unreachable, address.url) +
            if (address.isLoopback) "\n\n" + getString(R.string.live_page_unreachable_loopback, address.host) else ""
        showMessage(text, getString(R.string.live_page_retry)) { load(retryUrl ?: address.url) }
    }

    override fun onCertificateRefused(url: String) {
        retryUrl = address.url
        showMessage(getString(R.string.live_page_certificate, address.url), getString(R.string.live_page_retry)) { load() }
    }

    override fun onLeftOrigin(url: Uri) {
        val text = getString(R.string.live_page_left_origin, url.toString(), address.origin)
        if (pageShown) {
            AppSnackbar.make(frame, text, Snackbar.LENGTH_LONG)
                .setAction(R.string.html_attachment_open_in_browser) { openExternal(url) }.show()
            return
        }
        retryUrl = address.url
        showMessage(text, getString(R.string.html_attachment_open_in_browser)) { openExternal(url) }
    }

    override fun onExternalLink(url: Uri) = openExternal(url)

    override fun onStopped() {
        page?.let { frame.removeView(it); it.destroy() }
        page = null
        retryUrl = address.url
        showMessage(getString(R.string.live_page_stopped, address.url), getString(R.string.live_page_retry)) { load() }
    }

    override fun onDownloadRefused() {
        AppSnackbar.make(frame, R.string.live_page_no_downloads, Snackbar.LENGTH_LONG).show()
    }

    override fun onTitle(title: String?) {
        livePageTitle(title, page?.url)?.let(::showTabTitle)
    }

    override fun onPageLoaded(url: String) {
        if (messagePanel.visibility != View.VISIBLE) pageShown = true
        val fragment = textFragment ?: return
        textFragment = null
        findPassage(fragment, FIND_ATTEMPTS)
    }

    /** Selects and scrolls to the link's passage; a page that builds its text late gets more tries. */
    private fun findPassage(fragment: TextFragment, attempts: Int) {
        val view = page ?: return
        view.evaluateJavascript(fragment.script()) { found ->
            if (found != "true" && attempts > 1 && page === view) {
                view.postDelayed({ findPassage(fragment, attempts - 1) }, FIND_RETRY_MS)
            }
        }
    }

    // ---- Text feedback (§2.1) ---------------------------------------------------------------------

    private val selectionActions = object : LivePageView.SelectionActions {
        override fun populate(menu: Menu) {
            val context = this@LivePageActivity
            menu.addSelectionAction(context, ITEM_FEEDBACK, 0, R.string.review_feedback_title, R.drawable.ic_feedback_thumbs,
                ownColours = true)
            // No Question… (, as on the Mac): agent notes ask the agent now.
            menu.addSelectionAction(context, ITEM_COMMENT, 3, R.string.review_feedback_comment, R.drawable.ic_feedback_comment)
            menu.addSelectionAction(context, ITEM_COPY, 4, R.string.copy, R.drawable.ic_copy)
        }

        override fun onItem(mode: ActionMode, item: MenuItem): Boolean {
            val action = when (item.itemId) {
                ITEM_FEEDBACK -> LivePageFeedbackAction.FEEDBACK
                ITEM_COMMENT -> LivePageFeedbackAction.COMMENT
                ITEM_COPY -> null
                else -> return false
            }
            mark(mode, action)
            return true
        }
    }

    /**
     * The selection is read, and for feedback what the page shows is copied, before the toolbar
     * closes (closing it clears the selection); then Thoughts saves it ([LivePageFeedbackActivity])
     * with the load of the page it was marked on. [action] null is Copy.
     */
    private fun mark(mode: ActionMode, action: LivePageFeedbackAction?) {
        val view = page ?: return mode.finish()
        if (marking) return
        marking = true
        // The load shown when the passage was marked (none before the first load finished).
        val load = view.loadedAt?.let { LivePageFeedback.load(address, it) }
        view.readSelection { selection ->
            if (selection == null) {
                marking = false
                mode.finish()
                AppSnackbar.make(frame, R.string.live_page_feedback_unreadable, Snackbar.LENGTH_LONG).show()
                return@readSelection
            }
            if (action == null) {
                marking = false
                mode.finish()
                copyToClipboard(this, getString(R.string.selected_text), selection.text)
                return@readSelection
            }
            val target = feedback
            if (target == null) {
                marking = false
                mode.finish()
                return@readSelection
            }
            // The picture of the page while the selection still shows (none when the server takes no pictures).
            val copyPage: ((Bitmap?) -> Unit) -> Unit = if (noPictures) { done -> done(null) } else view::capture
            copyPage { bitmap ->
                mode.finish()
                lifecycleScope.launch {
                    val captureName = bitmap?.let { withContext(Dispatchers.IO) { writeCapture(it) } }
                    marking = false
                    val request = LivePageFeedbackRequest(action, target, selection.quote, captureName, load)
                    runCatching { saved.launch(LivePageFeedbackActivity.intent(this@LivePageActivity, request)) }.onFailure {
                        Log.w(TAG, "feedback not handed to Thoughts: ${it.message}")
                        captureName?.let { name -> LivePageCaptures.named(cacheDir, name)?.delete() }
                    }
                }
            }
        }
    }

    /** Writes the copy of the page as a JPEG for Thoughts ([LivePageCaptures]); its name, or null. */
    private fun writeCapture(bitmap: Bitmap): String? = runCatching {
        LivePageCaptures.write(cacheDir, bitmap)
    }.onFailure { Log.w(TAG, "the picture of the page was not kept: ${it.message}") }.getOrNull().also { bitmap.recycle() }

    private fun openExternal(url: Uri) {
        runCatching { startActivity(browserLinkIntent(url.toString())) }.onFailure {
            AppSnackbar.make(frame, R.string.no_app_to_open_link, Snackbar.LENGTH_LONG).show()
        }
    }

    // ---- Layout --------------------------------------------------------------------------------

    private fun showMessage(text: String, action: String? = null, onAction: (() -> Unit)? = null) {
        pageShown = false
        page?.visibility = View.INVISIBLE
        messageText.text = text
        messageButton.text = action.orEmpty()
        messageButton.visibility = if (action != null && onAction != null) View.VISIBLE else View.GONE
        messageButton.setOnClickListener { onAction?.invoke() }
        messagePanel.visibility = View.VISIBLE
        setReloadEnabled(canLoad)
    }

    private fun hideMessage() {
        messagePanel.visibility = View.GONE
        setReloadEnabled(true)
    }

    private fun setReloadEnabled(enabled: Boolean) {
        if (reloadEnabled == enabled) return
        reloadEnabled = enabled
        invalidateOptionsMenu()
    }

    private fun buildLayout(): View {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val density = resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()
        // The Library HTML page's window: the bar, the open-document tabs under it, then the page.
        val binding = ActivityHtmlPageBinding.inflate(layoutInflater)
        val root = binding.root
        val surface = MaterialColors.getColor(this, com.google.android.material.R.attr.colorSurface, 0)
        val onSurface = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurface, 0)
        root.setBackgroundColor(surface)
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        setSupportActionBar(binding.htmlPageToolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.setHomeAsUpIndicator(R.drawable.ic_home)
        supportActionBar?.setHomeActionContentDescription(R.string.home_tab_library)
        // The page's name is its tab's; the bar says where the page is.
        supportActionBar?.setDisplayShowTitleEnabled(false)
        val label = TextView(this).apply {
            text = if (fromLink) TextFragment.withoutDirective(address.url) else getString(R.string.live_page_bar, address.url)
            setTextColor(onSurface)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.MIDDLE
        }
        binding.htmlPageToolbar.addView(label, Toolbar.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.START or Gravity.CENTER_VERTICAL))
        if (isLivePageTab(intent.data?.toString())) {
            tabs = OpenDocumentTabsController(this, this, binding.htmlPageTabs, libraryTitles = false) {
                CurrentDocumentSnapshot(uri = intent.data?.toString(), title = tabTitle.takeIf(String::isNotBlank))
            }
        }

        frame = binding.htmlPageContent
        messagePanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(28), dp(24), dp(28), dp(24))
            visibility = View.GONE
        }
        messageText = TextView(this).apply {
            setTextColor(onSurface)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            gravity = Gravity.CENTER
            setTextIsSelectable(true)
            typeface = Typeface.DEFAULT
        }
        messagePanel.addView(messageText, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        messageButton = MaterialButton(this).apply { visibility = View.GONE }
        messagePanel.addView(messageButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(20)
        })
        frame.addView(messagePanel, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        return root
    }

    override fun onDestroy() {
        tabs?.release()
        tabs = null
        consentDialog?.dismiss()
        consentDialog = null
        page?.let { view ->
            (view.parent as? ViewGroup)?.removeView(view)
            view.destroy()
        }
        page = null
        if (counted) {
            counted = false
            openPages--
            // The last live page closed: nothing it kept stays (the next process start deletes the rest).
            if (openPages == 0 && isFinishing) LivePageProcess.clearStorage(applicationContext)
        }
        super.onDestroy()
    }

    companion object {
        private const val TAG = "ThoughtsLivePage"
        private const val EXTRA_ADDRESS = "live_page_address"
        private const val EXTRA_TITLE = "live_page_title"
        private const val EXTRA_NO_PICTURES = "live_page_no_pictures"
        private const val EXTRA_FROM_LINK = "live_page_from_link"
        /** Finding a link's passage: tries, and the wait between them (pages that build their text late). */
        private const val FIND_ATTEMPTS = 3
        private const val FIND_RETRY_MS = 1_200L
        private const val ITEM_FEEDBACK = 401
        private const val ITEM_COMMENT = 403
        private const val ITEM_COPY = 404
        private const val ITEM_RELOAD = 406
        private const val ITEM_ACTIONS = 407
        /** Live pages open in this process (their store is emptied when the last one closes). */
        private var openPages = 0

        /**
         * Opens the live page of [stub], the HTML page at [path]; with [feedback] (the page and the
         * document whose link opened it) a selection offers text feedback (§2.1). [noPictures]: the
         * server was seen not to take pictures on feedback, so the page is not copied for a record.
         */
        fun intent(context: Context, stub: LivePageStub, path: String?, feedback: LivePageFeedbackTarget? = null,
                   noPictures: Boolean = false): Intent =
            pageTab(context, stub.address.url)
                .putExtra(EXTRA_ADDRESS, stub.address.url)
                .putExtra(EXTRA_TITLE, stub.title ?: path?.substringAfterLast('/'))
                .putExtra(EXTRA_NO_PICTURES, noPictures)
                .apply { feedback?.takeIf { it.valid }?.extras()?.forEach { (key, value) -> putExtra(key, value) } }

        /**
         * Opens a note's web link [url] in Thoughts (titled [title]), or null when the phone opens it in
         * the browser instead: not a web address, cleartext http from the internet, or Android before 9.
         */
        fun linkIntent(context: Context, url: String, title: String?): Intent? {
            val address = LivePageAddress.parse(url)?.takeIf { it.loadsOnThisPhone && LivePageProcess.supported } ?: return null
            return pageTab(context, address.url)
                .putExtra(EXTRA_ADDRESS, address.url)
                .putExtra(EXTRA_TITLE, title?.trim()?.takeIf { it.isNotEmpty() })
                .putExtra(EXTRA_FROM_LINK, true)
        }

        /**
         * A live page as a tab of its own: a task per address (its data names it, without a text
         * directive), so opening it again shows its tab ([onNewIntent]); the task goes with its window
         * (autoRemoveFromRecents).
         */
        private fun pageTab(context: Context, url: String): Intent =
            Intent(context, LivePageActivity::class.java)
                .setData(Uri.parse(livePageTabUri(url)))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT)
                .apply { if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
    }
}
