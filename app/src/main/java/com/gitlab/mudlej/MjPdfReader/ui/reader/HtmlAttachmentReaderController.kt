// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.reader

import android.graphics.Typeface
import android.net.Uri
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.widget.AppCompatImageButton
import androidx.lifecycle.lifecycleScope
import com.gitlab.mudlej.MjPdfReader.R
import com.gitlab.mudlej.MjPdfReader.core.io.browserLinkIntent
import com.gitlab.mudlej.MjPdfReader.core.ui.AppSnackbar
import com.gitlab.mudlej.MjPdfReader.core.ui.copyToClipboard
import com.gitlab.mudlej.MjPdfReader.data.html.HtmlAttachmentCardStatus
import com.gitlab.mudlej.MjPdfReader.data.html.HtmlAttachmentCards
import com.gitlab.mudlej.MjPdfReader.data.html.HtmlAttachmentFile
import com.gitlab.mudlej.MjPdfReader.data.html.HtmlEditionStore
import com.gitlab.mudlej.MjPdfReader.data.html.HtmlReaderModel
import com.gitlab.mudlej.MjPdfReader.data.html.LivePageCaptures
import com.gitlab.mudlej.MjPdfReader.data.html.LivePageFeedbackAction
import com.gitlab.mudlej.MjPdfReader.data.html.LivePageFeedbackRequest
import com.gitlab.mudlej.MjPdfReader.data.html.LivePageFeedbackTarget
import com.gitlab.mudlej.MjPdfReader.data.html.LivePageSelection
import com.gitlab.mudlej.MjPdfReader.data.html.LivePageStub
import com.gitlab.mudlej.MjPdfReader.data.html.attachmentCardSupport
import com.gitlab.mudlej.MjPdfReader.data.html.setAttachmentCardSupport
import com.gitlab.mudlej.MjPdfReader.data.html.feedbackPictureSupport
import com.gitlab.mudlej.MjPdfReader.data.html.setFeedbackPictureSupport
import com.gitlab.mudlej.MjPdfReader.data.review.ReviewCard
import com.gitlab.mudlej.MjPdfReader.data.review.ReviewStore
import com.gitlab.mudlej.MjPdfReader.data.source.OfflineSourceBundleStore
import com.gitlab.mudlej.MjPdfReader.data.sync.FedoraRepository
import com.gitlab.mudlej.MjPdfReader.databinding.ActivityMainBinding
import com.gitlab.mudlej.MjPdfReader.ui.html.HtmlAttachmentActivity
import com.gitlab.mudlej.MjPdfReader.ui.html.HtmlAttachmentView
import com.gitlab.mudlej.MjPdfReader.ui.html.HtmlEditionView
import com.gitlab.mudlej.MjPdfReader.ui.html.LivePageActivity
import com.gitlab.mudlej.MjPdfReader.ui.html.LivePageFeedbackActivity
import com.gitlab.mudlej.MjPdfReader.ui.html.addSelectionAction
import com.gitlab.mudlej.MjPdfReader.ui.review.ReviewCardDetailsActivity
import com.google.android.material.button.MaterialButton
import com.google.android.material.color.MaterialColors
import com.google.android.material.snackbar.Snackbar
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * HTML attachment pages inside the reader (thoughts-html-attachment-cards-SPEC.md, "Android"):
 * a `thoughts-html:` link of the PDF (or of its HTML view) opens the page over the reader, full
 * size, with its own scripts, tabs and `#hash` navigation. The bar above it has Open in browser
 * (the old behaviour) and Close; Back closes it too.
 *
 * - The document shown is the **owner**: a selection becomes a card of that document
 *   (`created_in: "html_attachment"`, New review card, only when the server takes them), or text
 *   feedback of it (Like, Dislike, Question…, Comment…: document-feedback.md §8, view
 *   `html_attachment`, saved by [LivePageFeedbackActivity] as on a live page, with a picture of what
 *   the page showed when the server takes pictures), as on the Mac.
 * - Existing cards of the page are highlighted by their text quotes.
 * - Reviews: [ReviewSessionController] presents an attachment card through [reviewPresenter]: the
 *   page of the card opens, its stored `location.hash` is restored, the answer is masked once the
 *   page has settled; when the text is not in the page any more, the review panel says so and
 *   shows the stored answer on Reveal.
 */
internal class HtmlAttachmentReaderController(
    private val activity: MainActivity,
    private val binding: ActivityMainBinding,
    private val document: () -> DocumentState,
) {
    /** What is shown: the page and the document whose card it is (null: no cards can be made). */
    data class Shown(val attachment: HtmlAttachmentFile, val owner: HtmlAttachmentCards.Owner?)

    private var container: LinearLayout? = null
    private var view: HtmlAttachmentView? = null
    private var titleView: TextView? = null
    private var closeButton: View? = null
    var shown: Shown? = null
        private set
    private var ready = false
    private val whenReady = mutableListOf<() -> Unit>()
    private var cards: List<ReviewCard> = emptyList()
    private var placement = HtmlReaderModel.Placement.EMPTY
    private var lastSelection: HtmlReaderModel.Selection? = null
    private var itemsJob: Job? = null
    private var openJob: Job? = null
    private var review: ReviewState? = null

    /** The card presented, and what the page showed of it. */
    private class ReviewState(val card: ReviewCard, var inverted: Boolean, var revealed: Boolean) {
        var blocks = 0
        /** Null while the page is still settling; then whether the answer is in the page. */
        var found: Boolean? = null
        var attempts = 0
    }

    /** The review store cards are read from (tests use their own). */
    internal var reviewStore: () -> ReviewStore = { ReviewStore(activity.applicationContext) }

    /** Finds the attachment file: path, owner PDF filename, the card's version as a fallback (tests replace it). */
    internal var resolver: (String, String?, String?) -> HtmlAttachmentFile? = { path, pdf, fallback ->
        OfflineSourceBundleStore(activity.applicationContext).htmlAttachmentFile(path, pdf, fallback)
    }

    /** Opens a live page's address (tests replace it), with [liveFeedback] for its text feedback. */
    internal var openLive: (LivePageStub, String) -> Unit = { stub, path ->
        val feedback = liveFeedback?.takeIf { it.path == path }
        // The page is copied for a record only when the server takes pictures (unknown: it is copied, Thoughts decides).
        val noPictures = feedback != null && runCatching { HtmlEditionStore.default(activity).feedbackPictureSupport() == false }.getOrDefault(false)
        runCatching { activity.startActivity(LivePageActivity.intent(activity, stub, path, feedback, noPictures)) }
            .onFailure { Log.w(TAG, "live page not opened: ${it.message}") }
    }

    /**
     * The live page being opened and the document whose PDF linked it: the feedback made on it
     * belongs to that document (html-live-pages.md §2.1); null when it has none (a project reading).
     */
    private var liveFeedback: LivePageFeedbackTarget? = null

    /** Whether the reader's review session is showing a card (tests replace it). */
    internal var reviewSessionActive: () -> Boolean = { activity.reviewSessionActive }

    /** Whether the server takes cards made in attachments (`html_attachment_cards_v1`), as last seen. */
    internal var cardsSupported: () -> Boolean = { HtmlEditionStore.default(activity).attachmentCardSupport() }

    internal var status: HtmlAttachmentCardStatus = HtmlAttachmentCardStatus.of(activity)

    val isActive: Boolean get() = shown != null

    /** Tests: the page's WebView, whether the viewer is ready, and the last highlight report. */
    internal val webView: HtmlAttachmentView? get() = view
    internal val isReady: Boolean get() = ready
    internal val lastPlacement: HtmlReaderModel.Placement get() = placement
    /** Tests: the bar's close button. */
    internal val closeView: View? get() = closeButton
    /** Tests: the page and its bar over the reader, when built. */
    internal val pageContainer: View? get() = container
    /** Tests: the card under review was found in the page (null while settling). */
    internal val reviewFound: Boolean? get() = review?.found

    /** The document shown as the owner of cards made in its attachments; null in a project reading. */
    fun currentOwner(): HtmlAttachmentCards.Owner? {
        val doc = document()
        if (doc.projectReading != null) return null
        val sha = doc.annotationPdfSha256?.lowercase() ?: return null
        return HtmlAttachmentCards.Owner(doc.documentId.orEmpty(), doc.name, sha).takeIf { it.valid }
    }

    // ---- Opening and closing ------------------------------------------------------------------

    /**
     * A `thoughts-html:` link of the document shown: opens [path] in the reader, or, when the page
     * is a live page's stub (protocol/html-live-pages.md), its address in [LivePageActivity]
     * (no cards there: they need an embedded page; text feedback, §2.1, belongs to this document).
     */
    fun openLink(path: String) {
        val owner = currentOwner()
        val pdf = owner?.pdfFilename ?: document().name.takeIf { it.endsWith(".pdf", true) }
        open(path, owner, pdf, fallbackSha256 = null, live = true) { message ->
            AppSnackbar.make(binding.root, message, Snackbar.LENGTH_LONG).show()
        }
        refreshSupport()
    }

    private fun open(requested: String, owner: HtmlAttachmentCards.Owner?, pdfFilename: String?, fallbackSha256: String?,
                     then: (() -> Unit)? = null, live: Boolean = false, failed: (String) -> Unit) {
        // A link or card from before this phone moved its connected folders names the old folder.
        val path = com.gitlab.mudlej.MjPdfReader.data.source.SourceFolderNames.followLocal(requested)
        openJob?.cancel()
        openJob = activity.lifecycleScope.launch {
            val file = withContext(Dispatchers.IO) { runCatching { resolver(path, pdfFilename, fallbackSha256) }.getOrNull() }
            if (file == null) {
                failed(activity.getString(R.string.html_attachment_not_downloaded))
                return@launch
            }
            // A review shows the page sealed even when it is live now: its card needs the embedded text.
            val stub = if (!live) null else withContext(Dispatchers.IO) { runCatching { LivePageStub.read(file.file) }.getOrNull() }
            if (stub != null) {
                liveFeedback = LivePageFeedbackTarget.of(file.path, file.sha256, owner)
                openLive(stub, file.path)
                return@launch
            }
            show(Shown(file, owner))
            then?.invoke()
        }
    }

    private fun show(target: Shown) {
        val webView = ensureView()
        val same = shown?.attachment?.sha256 == target.attachment.sha256 && shown?.attachment?.path == target.attachment.path && ready
        shown = target
        titleView?.text = HtmlAttachmentCards.servedName(target.attachment.path)
        container?.visibility = View.VISIBLE
        closeButton?.visibility = if (review != null) View.GONE else View.VISIBLE
        activity.inlineAnnotationActionsHidden()
        if (same) {
            refreshItems()
            return
        }
        ready = false
        whenReady.clear()
        placement = HtmlReaderModel.Placement.EMPTY
        lastSelection = null
        webView.show(target.attachment, JsonObject().apply { addProperty("theme", "system") })
        refreshItems()
    }

    /** Close (bar button, Back): the reader shows its document again. */
    fun close() {
        if (closeDecision() == PageClose.CLOSE) hide()
    }

    /**
     * What closing the page does now: nothing is shown or opening, a review presents its card in
     * it (the review's own controls move on), or it closes. A review left over from a session that
     * ended never keeps the page: the tab cannot be stuck on it.
     */
    private fun closeDecision(): PageClose = attachmentPageClose(
        pageShownOrOpening = isActive || openJob?.isActive == true,
        reviewPresenting = review != null,
        reviewSessionActive = reviewSessionActive(),
    )

    private fun hide() {
        closeButton?.visibility = View.VISIBLE
        shown = null
        ready = false
        whenReady.clear()
        review = null
        itemsJob?.cancel()
        openJob?.cancel()
        hideNotFound()
        container?.visibility = View.GONE
        view?.clear()
    }

    /** Back: closes the page, except during its review (the review's own controls move on). */
    fun handleBack(): Boolean {
        if (closeDecision() != PageClose.CLOSE) return false
        val shownBefore = isActive
        hide()
        return shownBefore
    }

    fun onDocumentReset() {
        if (closeDecision() != PageClose.KEEP_FOR_REVIEW) hide()
    }

    /**
     * A document was opened in this tab (from the Library, a link, a card or search; the tab is
     * reused for its document): the tab shows the document, so a page shown over it, or still
     * opening, closes. Nothing reopens a page: an embedded or live page opens only from a link the
     * person follows ([openLink]). Only a review presenting an attachment card keeps its page.
     */
    fun onDocumentOpened() {
        if (closeDecision() == PageClose.CLOSE) hide()
    }

    fun openInBrowser() {
        val target = shown ?: return
        HtmlAttachmentActivity.openInBrowser(activity, target.attachment.path, target.owner?.pdfFilename)
    }

    private fun ensureView(): HtmlAttachmentView = view ?: run {
        val density = activity.resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()
        val surface = MaterialColors.getColor(binding.root, com.google.android.material.R.attr.colorSurface)
        val onSurface = MaterialColors.getColor(binding.root, com.google.android.material.R.attr.colorOnSurface)
        val layout = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(surface)
            isClickable = true
        }
        val bar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(2), dp(4), dp(2))
        }
        val title = TextView(activity).apply {
            setTextColor(onSurface)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
        }
        bar.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val browser = MaterialButton(activity, null, androidx.appcompat.R.attr.borderlessButtonStyle).apply {
            setText(R.string.html_attachment_open_in_browser)
            setOnClickListener { openInBrowser() }
        }
        bar.addView(browser, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val closeIcon = AppCompatImageButton(activity).apply {
            setImageResource(R.drawable.ic_close)
            contentDescription = activity.getString(R.string.close)
            background = null
            setColorFilter(onSurface)
            setOnClickListener { close() }
        }
        bar.addView(closeIcon, LinearLayout.LayoutParams(dp(44), dp(44)))
        val webView = HtmlAttachmentView(activity).apply {
            listener = HtmlAttachmentView.Listener(::onMessage)
            selectionMenu = this@HtmlAttachmentReaderController.selectionMenu
            onExternalLink = { uri -> openExternal(uri) }
        }
        layout.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        layout.addView(webView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        val parent = binding.pdfView.parent as ViewGroup
        parent.addView(layout, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        layout.visibility = View.GONE
        container = layout
        titleView = title
        closeButton = closeIcon
        view = webView
        webView
    }

    private fun openExternal(uri: Uri) {
        runCatching { activity.startActivity(browserLinkIntent(uri.toString())) }.onFailure {
            AppSnackbar.make(binding.root, R.string.no_app_to_open_link, Snackbar.LENGTH_LONG).show()
        }
    }

    private fun afterReady(action: () -> Unit) {
        if (ready) action() else whenReady += action
    }

    /**
     * Asks the server in the background whether it takes attachment cards (for the next selection),
     * and pictures on feedback (a live page's feedback carries a picture of the page only then).
     */
    private fun refreshSupport() {
        activity.lifecycleScope.launch(Dispatchers.IO) {
            runCatching {
                val remote = FedoraRepository(activity.applicationContext).htmlEditionRemote() ?: return@runCatching
                val capabilities = remote.capabilities()
                HtmlEditionStore.default(activity).setAttachmentCardSupport(HtmlAttachmentCards.CAPABILITY in capabilities)
                HtmlEditionStore.default(activity).setFeedbackPictureSupport(
                    com.gitlab.mudlej.MjPdfReader.data.review.DocumentFeedback.PICTURES_CAPABILITY in capabilities)
            }.onFailure { Log.i(TAG, "capabilities not refreshed: ${it.message}") }
        }
    }

    // ---- Highlights ---------------------------------------------------------------------------

    fun refreshItems() {
        val target = shown ?: return
        itemsJob?.cancel()
        itemsJob = activity.lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                runCatching {
                    reviewStore().browserCards().map { it.card }.filter { card ->
                        card.approved && card.schedule?.deleted != true && card.htmlAttachment?.path == target.attachment.path
                    }
                }.getOrDefault(emptyList())
            }
            if (shown !== target) return@launch
            cards = loaded
            afterReady(::pushItems)
        }
    }

    private fun pushItems(then: (() -> Unit)? = null) {
        val webView = view ?: return
        val reviewed = review?.card
        val items = JsonArray().apply {
            cards.forEach { card ->
                val quote = card.htmlAttachment?.quote ?: return@forEach
                add(HtmlReaderModel.viewerCard(card.id, emptyList(), quote, selected = card.id == reviewed?.id, style = "card"))
            }
            if (reviewed != null && cards.none { it.id == reviewed.id }) reviewed.htmlAttachment?.quote?.let { quote ->
                add(HtmlReaderModel.viewerCard(reviewed.id, emptyList(), quote, selected = true, style = "card"))
            }
        }
        webView.call("setItems", JsonArray().apply {
            add(items); add(JsonArray()); add(JsonArray())
            add(JsonObject().apply { addProperty("show_feedback", "never") })
        }) { result ->
            placement = HtmlReaderModel.Placement.parse(result.getOrNull())
            then?.invoke()
        }
    }

    // ---- Reviews ------------------------------------------------------------------------------

    /** The review controller learns here that the presented card's page could not be opened. */
    var onReviewUnavailable: ((ReviewCard, String) -> Unit)? = null
    /** The answer's block count changed (‹ ›). */
    var onReviewBlocks: ((Int) -> Unit)? = null

    val reviewPresenter: ReviewMaskPresenter = object : ReviewMaskPresenter {
        override fun present(card: ReviewCard, inverted: Boolean, revealed: Boolean): Boolean {
            val anchor = card.htmlAttachment ?: return false
            val previous = review
            val state = ReviewState(card, inverted, revealed)
            review = state
            hideNotFound()
            // The review's own controls (Next, Done) leave the page.
            closeButton?.visibility = View.GONE
            val owner = HtmlAttachmentCards.Owner(card.documentId, "${card.pdfStem}.pdf", card.pdfSha256.lowercase())
            val showing = shown
            if (showing != null && showing.attachment.path == anchor.path && ready && previous?.card?.id == card.id) {
                // Hide again on the same card: the page stays; mask the answer again, or keep
                // "Answer not found" (the page did not change since).
                if (previous.found == false) {
                    state.found = false
                    showNotFound(state)
                    return true
                }
                afterReady { presentInPage(state) }
                return true
            }
            open(anchor.path, owner.takeIf { it.valid }, owner.pdfFilename, anchor.sha256, then = {
                if (review === state) afterReady { restoreAndPresent(state) }
            }) { message ->
                if (review !== state) return@open
                review = null
                hide()
                onReviewUnavailable?.invoke(card, message)
            }
            return true
        }

        override fun setInverted(inverted: Boolean) {
            val state = review ?: return
            state.inverted = inverted
            afterReady { if (review === state && state.found == true) view?.callWith("setReviewInverted", inverted) }
        }

        override fun setRevealed(revealed: Boolean) {
            val state = review ?: return
            if (state.revealed == revealed) return
            state.revealed = revealed
            if (state.found == false) {
                showNotFound(state)
                return
            }
            if (revealed) afterReady { if (review === state) view?.call("reveal") }
            else present(state.card, state.inverted, false)
        }

        override fun clear() {
            if (review == null && !isActive) return
            val wasReviewing = review != null
            review = null
            hideNotFound()
            if (wasReviewing) {
                // The session moved on (another card, Done): the page closes with its review.
                hide()
            }
        }

        override fun blockCount(): Int = review?.takeIf { it.found == true }?.blocks ?: 0

        override fun focusBlock(index: Int, visibleBottom: Float) {
            view?.callWith("focusReviewMaskBlock", index)
        }

        override fun focusAnswer(card: ReviewCard, visibleBottom: Float) {
            view?.callWith("focusReviewMaskBlock", 0)
        }

        override fun captureView(): Any? = null

        override fun restoreView(state: Any?) {
            afterReady { view?.callWith("focusReviewMaskBlock", 0) }
        }
    }

    /** Puts the page in the card's state (`location.hash`), then masks the answer once it is there. */
    private fun restoreAndPresent(state: ReviewState) {
        if (review !== state) return
        val hash = state.card.htmlAttachment?.pageHash.orEmpty()
        view?.call("setPageState", JsonArray().apply { add(JsonObject().apply { addProperty("hash", hash) }) }) { result ->
            if (review !== state) return@call
            if (result.isFailure) {
                // A viewer without setPageState: set the hash in the page; its hashchange re-renders.
                view?.evaluateJavascript("(function(){var h=${com.google.gson.JsonPrimitive(hash)};" +
                    "if(location.hash!==h&&!(h===''&&location.hash==='')){location.hash=h;}})()") {
                    binding.root.postDelayed({ presentInPage(state) }, OLD_VIEWER_SETTLE_MS)
                }
            } else presentInPage(state)
        }
    }

    private fun presentInPage(state: ReviewState) {
        if (review !== state) return
        pushItems {
            if (review !== state) return@pushItems
            val options = JsonObject().apply {
                addProperty("inverted", state.inverted && !state.revealed)
                addProperty("scroll", true)
                state.card.htmlAttachment?.quote?.let { add("text_quote", it.toJson()) }
            }
            view?.call("presentReview", JsonArray().apply { add(state.card.id); add(options) }) { result ->
                if (review !== state) return@call
                result.onSuccess { value ->
                    val json = value.takeIf { it.isJsonObject }?.asJsonObject
                    val blocks = json?.get("blocks")?.takeIf { it.isJsonPrimitive }?.asInt ?: 0
                    // `pending`: not in the page yet; the viewer retries after each reindex and reports `reviewMask`.
                    if (blocks > 0 && json?.get("pending")?.takeIf { it.isJsonPrimitive }?.asBoolean != true) found(state, blocks)
                }.onFailure {
                    // Not placed yet (the page is still rendering), or a viewer that does not retry.
                    if (++state.attempts * RETRY_MS >= NOT_FOUND_AFTER_MS) notFound(state)
                    else binding.root.postDelayed({ presentInPage(state) }, RETRY_MS)
                }
            }
        }
    }

    private fun found(state: ReviewState, blocks: Int) {
        state.blocks = blocks
        if (state.found != true) {
            state.found = true
            hideNotFound()
            shown?.attachment?.sha256?.let { status.record(state.card.id, it, found = true) }
        }
        if (state.revealed) view?.call("reveal")
        onReviewBlocks?.invoke(blocks)
    }

    private fun notFound(state: ReviewState) {
        if (state.found == false) return
        state.found = false
        state.blocks = 0
        view?.call("clearReview")
        shown?.attachment?.sha256?.let { status.record(state.card.id, it, found = false) }
        Log.i(TAG, "review card=${state.card.id} answer not found in ${shown?.attachment?.path}")
        showNotFound(state)
        onReviewBlocks?.invoke(0)
    }

    /** "Answer not found in the current page", and on Reveal the answer saved with the card. */
    private fun showNotFound(state: ReviewState) {
        if (review !== state) return
        val text = activity.getString(R.string.html_attachment_answer_not_found_review)
        binding.reviewRelatedContext.text = if (!state.revealed) text else
            text + "\n\n" + activity.getString(R.string.html_attachment_stored_answer,
                HtmlAttachmentCards.storedAnswer(state.card.htmlAttachment, ""))
        binding.reviewRelatedContext.visibility = View.VISIBLE
        notFoundShown = true
    }

    private var notFoundShown = false

    private fun hideNotFound() {
        if (!notFoundShown) return
        notFoundShown = false
        binding.reviewRelatedContext.visibility = View.GONE
    }

    /** Tests and the review panel: the text shown instead of a mask, or null. */
    internal val notFoundText: String? get() = binding.reviewRelatedContext.text?.toString()?.takeIf { notFoundShown }

    // ---- Viewer messages ----------------------------------------------------------------------

    private fun onMessage(type: String, message: JsonObject) {
        when (type) {
            "ready" -> {
                ready = true
                val pending = whenReady.toList()
                whenReady.clear()
                pushItems()
                pending.forEach { it() }
            }
            "selection" -> lastSelection = HtmlReaderModel.Selection.parse(message)
            "reviewMask" -> {
                val state = review ?: return
                if (message.get("card_id")?.takeIf { it.isJsonPrimitive }?.asString != state.card.id) return
                val blocks = message.get("blocks")?.takeIf { it.isJsonPrimitive }?.asInt ?: 0
                val maskState = message.get("state")?.takeIf { it.isJsonPrimitive }?.asString
                val inPage = message.get("found")?.takeIf { it.isJsonPrimitive }?.asBoolean
                when {
                    // The page settled without the answer (viewer 0.2.0 ends its review then).
                    maskState == "not_found" -> notFound(state)
                    blocks > 0 && inPage != false -> found(state, blocks)
                    // Pending, or a found answer that left the screen (another tab): the mask comes back with it.
                    state.found == true -> {
                        state.blocks = blocks
                        onReviewBlocks?.invoke(blocks)
                    }
                }
            }
            "placement" -> placement = HtmlReaderModel.Placement.parse(message)
            "itemTapped" -> {
                val id = message.get("id")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
                // Only one of this page's cards opens its details (the message is a hint from the page).
                if (review == null && cards.any { it.id == id }) {
                    activity.startActivity(ReviewCardDetailsActivity.intent(activity, id))
                }
            }
            "error" -> Log.w(TAG, "viewer error ${message.get("where")}: ${message.get("message")}")
        }
    }

    // ---- Selection actions --------------------------------------------------------------------

    /** Whether New review card is offered: an owner document, a server that takes them, no review. */
    fun canMakeCards(): Boolean = review == null && shown?.owner?.valid == true && cardsSupported()

    /** The page shown and the document its text feedback belongs to; null when it has none. */
    private fun feedbackTarget(): LivePageFeedbackTarget? =
        shown?.let { LivePageFeedbackTarget.of(it.attachment.path, it.attachment.sha256, it.owner) }?.takeIf { it.valid }

    /** Whether Like, Dislike, Question… and Comment… are offered: the page belongs to a document, no review shows. */
    fun canGiveFeedback(): Boolean = review == null && feedbackTarget() != null

    private val selectionMenu = object : HtmlEditionView.SelectionMenu {
        override fun populate(menu: Menu) {
            // The PDF's selection row: the feedback icons and Copy, New review card under More.
            var order = 0
            if (canGiveFeedback()) {
                menu.addSelectionAction(activity, ITEM_FEEDBACK, order++, R.string.review_feedback_title, R.drawable.ic_feedback_thumbs,
                    ownColours = true)
                menu.addSelectionAction(activity, ITEM_QUESTION, order++, R.string.review_feedback_question, R.drawable.ic_feedback_question)
                menu.addSelectionAction(activity, ITEM_COMMENT, order++, R.string.review_feedback_comment, R.drawable.ic_feedback_comment)
            }
            menu.addSelectionAction(activity, ITEM_COPY, order++, R.string.copy, R.drawable.ic_copy)
            if (canMakeCards()) {
                menu.addSelectionAction(activity, ITEM_CARD, order, R.string.html_attachment_new_review_card, R.drawable.ic_review_add,
                    more = true)
            }
        }

        override fun onItem(item: MenuItem): Boolean {
            when (item.itemId) {
                ITEM_COPY -> copySelection()
                ITEM_CARD -> withSelection(::startCard)
                ITEM_FEEDBACK -> giveFeedback(LivePageFeedbackAction.FEEDBACK)
                ITEM_QUESTION -> giveFeedback(LivePageFeedbackAction.QUESTION)
                ITEM_COMMENT -> giveFeedback(LivePageFeedbackAction.COMMENT)
                else -> return false
            }
            return true
        }
    }

    /**
     * Like, Dislike, Question… or Comment… on the selection: the selection is read and, while it
     * still shows, what the page shows is copied (when the server takes pictures); then Thoughts
     * saves the record as for a live page ([LivePageFeedbackActivity]: Like and Dislike at once, the
     * feedback editor for Question… and Comment…) and [MainActivity] says what was saved.
     */
    internal fun giveFeedback(action: LivePageFeedbackAction) {
        val webView = view ?: return
        val target = feedbackTarget() ?: return
        webView.call("getSelection") { result ->
            val selection = result.getOrNull()?.takeIf { it.isJsonObject }?.asJsonObject
                ?.let(HtmlReaderModel.Selection::parse) ?: lastSelection
            val marked = selection?.let(::feedbackSelection)
            if (marked == null) {
                webView.call("clearSelection")
                AppSnackbar.make(binding.root, R.string.live_page_feedback_unreadable, Snackbar.LENGTH_LONG).show()
                return@call
            }
            val noPictures = runCatching { HtmlEditionStore.default(activity).feedbackPictureSupport() == false }.getOrDefault(false)
            val copyPage: ((android.graphics.Bitmap?) -> Unit) -> Unit = if (noPictures) { done -> done(null) } else webView::capture
            copyPage { bitmap ->
                webView.call("clearSelection")
                activity.lifecycleScope.launch {
                    val captureName = bitmap?.let {
                        withContext(Dispatchers.IO) {
                            runCatching { LivePageCaptures.write(activity.cacheDir, it) }
                                .onFailure { error -> Log.w(TAG, "the picture of the page was not kept: ${error.message}") }
                                .getOrNull().also { _ -> it.recycle() }
                        }
                    }
                    val request = LivePageFeedbackRequest(action, target, marked.quote, captureName)
                    runCatching { activity.launchPageFeedback(LivePageFeedbackActivity.intent(activity, request)) }.onFailure {
                        Log.w(TAG, "feedback not handed to Thoughts: ${it.message}")
                        captureName?.let { name -> LivePageCaptures.named(activity.cacheDir, name)?.delete() }
                    }
                }
            }
        }
    }

    /** The viewer's current selection (asked now, after the person's tap), then clears it. */
    fun withSelection(action: (HtmlReaderModel.Selection) -> Unit) {
        val webView = view ?: return
        webView.call("getSelection") { result ->
            val selection = result.getOrNull()?.takeIf { it.isJsonObject }?.asJsonObject
                ?.let(HtmlReaderModel.Selection::parse) ?: lastSelection
            if (selection == null || selection.text.isBlank()) return@call
            webView.call("clearSelection")
            action(selection)
        }
    }

    private fun copySelection() {
        view?.call("copySelection") { result ->
            val text = result.getOrNull()?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
            if (text.isNotBlank()) copyToClipboard(activity, activity.getString(R.string.selected_text), text)
            view?.call("clearSelection")
        }
    }

    /** The attachment fields of a card made from [selection] in the page shown, or null. */
    fun selectionFields(selection: HtmlReaderModel.Selection): JsonObject? {
        val target = shown ?: return null
        if (selection.quote == null) return null
        return runCatching { HtmlAttachmentCards.fields(target.attachment.path, target.attachment.sha256, selection) }.getOrNull()
    }

    private fun startCard(selection: HtmlReaderModel.Selection) {
        if (!canMakeCards()) return
        val owner = shown?.owner ?: return
        val fields = selectionFields(selection) ?: return
        activity.startAttachmentReviewCard(fields, owner, selection.quote!!.exact)
    }

    fun destroy() {
        view?.destroy()
        container?.let { (it.parent as? ViewGroup)?.removeView(it) }
        container = null
        view = null
    }

    companion object {
        private const val TAG = "ThoughtsHtmlAttachment"
        private const val ITEM_COPY = 201
        private const val ITEM_CARD = 202
        private const val ITEM_FEEDBACK = 203
        private const val ITEM_QUESTION = 205
        private const val ITEM_COMMENT = 206
        private const val RETRY_MS = 300L
        /** How long a page may take to render the answer before it counts as not found. */
        private const val NOT_FOUND_AFTER_MS = 3_600L
        private const val OLD_VIEWER_SETTLE_MS = 250L
    }
}

/** What closing an HTML attachment page over the reader does. */
internal enum class PageClose { NOTHING, KEEP_FOR_REVIEW, CLOSE }

/**
 * Close, Back, a document opened in the tab, or reset: the page closes unless a review session that
 * is still on presents its card in it; with nothing shown or opening there is nothing to do. A
 * review left over from a session that ended closes too, so the tab is never stuck on the page.
 */
internal fun attachmentPageClose(pageShownOrOpening: Boolean, reviewPresenting: Boolean, reviewSessionActive: Boolean): PageClose = when {
    reviewPresenting && reviewSessionActive -> PageClose.KEEP_FOR_REVIEW
    pageShownOrOpening || reviewPresenting -> PageClose.CLOSE
    else -> PageClose.NOTHING
}

/**
 * The quote of text feedback on [selection] of an embedded page, as a live page's is recorded
 * ([LivePageSelection.of]: whitespace collapsed, cut to the record's limits, the page's `location.hash`
 * as its state); null without a quote.
 */
internal fun feedbackSelection(selection: HtmlReaderModel.Selection): LivePageSelection? {
    val quote = selection.quote ?: return null
    return LivePageSelection.of(quote.exact, quote.prefix, quote.suffix, selection.pageHash)
}
