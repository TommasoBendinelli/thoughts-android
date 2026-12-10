// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.reader

import android.app.Dialog
import android.graphics.RectF
import android.text.InputFilter
import android.view.View
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.github.barteksc.pdfviewer.PDFView
import com.gitlab.mudlej.MjPdfReader.R
import com.gitlab.mudlej.MjPdfReader.core.ui.AppSnackbar
import com.gitlab.mudlej.MjPdfReader.data.review.DocumentFeedback
import com.gitlab.mudlej.MjPdfReader.data.review.ReviewCardFeedback
import com.gitlab.mudlej.MjPdfReader.data.review.ReviewCardFeedback.Feedback
import com.gitlab.mudlej.MjPdfReader.data.review.ReviewCardFeedback.Kind
import com.gitlab.mudlej.MjPdfReader.data.review.ReviewCardFeedback.Polarity
import com.gitlab.mudlej.MjPdfReader.data.review.ReviewCardFeedback.Region
import com.gitlab.mudlej.MjPdfReader.data.review.ReviewFeedbackAnchoring
import com.gitlab.mudlej.MjPdfReader.data.review.ReviewVersionStamp
import com.gitlab.mudlej.MjPdfReader.data.review.ReviewVersionStamper
import com.gitlab.mudlej.MjPdfReader.data.sync.ThoughtsSyncScheduler
import com.gitlab.mudlej.MjPdfReader.databinding.ActivityMainBinding
import com.gitlab.mudlej.MjPdfReader.databinding.DialogReviewFeedbackBinding
import com.gitlab.mudlej.MjPdfReader.databinding.ViewFeedbackPicturesBinding
import com.gitlab.mudlej.MjPdfReader.databinding.ViewFeedbackStarBinding
import com.gitlab.mudlej.MjPdfReader.ui.reader.annotation.ReviewFeedbackActions
import com.gitlab.mudlej.MjPdfReader.ui.review.DOCUMENT_FEEDBACK_PAGE_WINDOW
import com.gitlab.mudlej.MjPdfReader.ui.review.FeedbackAnswerText
import com.gitlab.mudlej.MjPdfReader.ui.review.FeedbackPlacement
import com.gitlab.mudlej.MjPdfReader.ui.review.ReviewAnswerTextLoader
import com.gitlab.mudlej.MjPdfReader.ui.review.placeDocumentFeedback
import com.gitlab.mudlej.MjPdfReader.ui.review.wholePages
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Document feedback in normal reading (thoughts-server protocol/document-feedback.md §5, §9): Like,
 * Dislike, Question… and Comment… on any text selection of a Library PDF with a known document id, saved as
 * `document_feedback` records tied to the document and the exact PDF that was displayed; the
 * liked and disliked passages drawn on every page; a tap on one opens the editor (Save, Delete
 * with Undo). Card feedback ([ReviewFeedbackController]) takes precedence on a selection that
 * qualifies for it, and during a review [PDFView] does not draw these highlights in the card's answer.
 *
 * A like or a dislike shows on the PDF it was made on, a question or another comment until it is
 * resolved; the rest is offered as "N from earlier versions" (§9). Records made on this PDF are drawn
 * from their own regions. Records made on another version are found again by their quote (spec §4) on demand: the page text is read off the main thread, only
 * for records whose anchor lies near the page being read, and each result is kept for the
 * displayed PDF.
 *
 * A drawing from the Mac (§10) is drawn as its strokes and a text box (§11) as its text, only on the
 * PDF it was made on, and neither is ever relocated; a tap shows one without the kinds or anything
 * to change.
 *
 * Change passage (the editor of a highlight drawn on this PDF) selects its passage with handles; Save
 * passage moves the highlight there with its kind and comment ([DocumentFeedback.replacePassage]).
 *
 * A comment can carry pictures (§12): Add picture in the editor, and in a text box's window, takes a
 * photo with the camera app or picks pictures with the system photo picker (no permission needed,
 * [FeedbackPictureSources]); each is made smaller and kept on this phone and saved with the comment
 * when the editor closes. Sync sends it once the server takes pictures.
 *
 * The editor of a like, a dislike or a question, and the window of a drawing or a text box, has a star
 * ([FeedbackStar]): "Use for the Mental Model". It is off for new feedback, never on a comment (kind
 * other), and saved with the rest when the window closes ([DocumentFeedback.edit],
 * [DocumentFeedback.setStarred] for a drawing or a text box from the Mac).
 */
internal class DocumentFeedbackController(
    private val activity: MainActivity,
    private val binding: ActivityMainBinding,
    private val document: () -> DocumentState,
    private val originId: () -> String,
    /**
     * An earlier version opened from History: its Library document and its own PDF version, since
     * its cached file is not the Library's. Its feedback, and its cards' answer feedback (read
     * only), are drawn from their regions; nothing from other versions is offered.
     */
    /** The page with 0-based index as Send Page sends it, for a new question to the agent; null before the PDF loaded. */
    private val studyPage: (Int) -> com.gitlab.mudlej.MjPdfReader.ui.agentnotes.StudyPage? = { null },
    private val historyVersion: () -> Pair<String, String>? = { null },
) : ReviewFeedbackActions {
    /** The displayed document's records in effect (not deleted), oldest first. */
    private var records: List<Feedback> = emptyList()
    /** Where each record is drawn on the displayed PDF, by feedback id (the anchor never changes). */
    private val placements = HashMap<String, FeedbackPlacement>()
    /** The reader asked for what section 9 hides, for this PDF. */
    private var showEarlier = false
    private var offeredEarlierFor: String? = null
    /** The PDF the placements belong to: document id, SHA-256 and path. */
    private var placementsFor: String? = null
    private var generation = 0
    private var loadJob: Job? = null
    private var relocateJob: Job? = null
    private var dialog: Dialog? = null
    private var currentPage = 0

    /** What the editor holds: the polarity, kind, comment, pictures and star to save (a comment is never starred). */
    private data class Choice(
        val polarity: Polarity,
        val kind: Kind?,
        val comment: String,
        val pictures: List<DocumentFeedback.Picture>,
        val starred: Boolean,
    )

    /** The highlight whose passage is being changed, with what it keeps. */
    private class PassageChange(val feedback: Feedback, val choice: Choice)
    private var passageChange: PassageChange? = null

    // ---- Pictures (spec §12) --------------------------------------------------------------------

    /** Add picture: the camera or the gallery (registered while the reader is created). */
    private val pictureSources = FeedbackPictureSources(activity)

    /** The pictures strip of [binding], shown with [pictures]; Add picture goes to [page], the camera or the gallery. */
    private fun pictureStrip(binding: ViewFeedbackPicturesBinding, pictures: List<DocumentFeedback.Picture>, editable: Boolean = true,
                             page: FeedbackPictureSources.CurrentPage? = null) =
        pictureSources.strip(binding, pictures, editable, page)

    /**
     * Add picture's Current page: the page the comment is on, the first page of its passage
     * [regions] (else the page shown), with the passage marked as Open in Agent Notes marks a selection.
     */
    private fun currentPagePicture(regions: List<Region>): FeedbackPictureSources.CurrentPage? {
        val first = regions.minWithOrNull(compareBy<Region>({ it.page }, { it.top }))
        val page = studyPage(first?.let { it.page - 1 } ?: currentPage) ?: return null
        val passages = regions.filter { it.page == page.index + 1 }.map {
            com.gitlab.mudlej.MjPdfReader.ui.agentnotes.StudyPages.Passage(it.left, it.top, it.right, it.bottom, PAGE_PASSAGE_COLOUR)
        }
        return FeedbackPictureSources.CurrentPage(page.index + 1) {
            com.gitlab.mudlej.MjPdfReader.ui.agentnotes.StudyPages.render(activity, page, passages)
        }
    }

    /** A document finished loading, a Sync finished, or a record changed: read the records again. */
    fun refresh() {
        val displayed = displayed()
        if (displayed == null) {
            clear()
            return
        }
        if (placementsFor != displayed.key) {
            placements.clear()
            placementsFor = displayed.key
            showEarlier = false
        }
        val token = ++generation
        loadJob?.cancel()
        relocateJob?.cancel()
        relocateJob = null
        loadJob = activity.lifecycleScope.launch {
            val inHistory = historyVersion() != null
            val loaded = withContext(Dispatchers.IO) {
                runCatching {
                    // Feedback made in an HTML attachment page is listed (History), never drawn on the PDF (spec §8).
                    DocumentFeedback.forDocument(displayed.documentId).filterNot { it.isInHtmlAttachment } + if (!inHistory) emptyList() else
                        ReviewCardFeedback.all().filter { record ->
                            !record.deleted && record.cardId.isNotEmpty() &&
                                record.pdfDocumentId.equals(displayed.documentId, ignoreCase = true) &&
                                record.pdfSha256.equals(displayed.sha256, ignoreCase = true)
                        }
                }
                    .onFailure { android.util.Log.w(TAG, "Could not read the document's feedback", it) }
                    .getOrDefault(emptyList())
            }
            if (token != generation) return@launch
            records = loaded
            // Same PDF: the stored regions as they are (spec §4.1), no text needed.
            loaded.filter { it.id !in placements && it.pdfSha256.equals(displayed.sha256, ignoreCase = true) }.forEach {
                placements[it.id] = placeDocumentFeedback(it, displayed.sha256, Int.MAX_VALUE) { null }
            }
            push()
            relocateNearCurrentPage()
            offerEarlier(displayed)
        }
    }

    /** What shows on [displayed]: everything once the reader asked for the earlier ones. */
    private fun shown(displayed: Displayed): List<Feedback> = records.filter {
        DocumentFeedback.shownOn(it, displayed.sha256) || (showEarlier && DocumentFeedback.offeredAsEarlier(it, displayed.sha256))
    }

    /** Offers what section 9 hides, once per PDF opened. */
    private fun offerEarlier(displayed: Displayed) {
        // An earlier version opened from History shows its own feedback only.
        if (offeredEarlierFor == displayed.key || showEarlier || historyVersion() != null) return
        val hidden = records.count { DocumentFeedback.offeredAsEarlier(it, displayed.sha256) }
        if (hidden == 0) return
        offeredEarlierFor = displayed.key
        AppSnackbar.make(binding.root, activity.resources.getQuantityString(R.plurals.review_feedback_earlier, hidden, hidden), Snackbar.LENGTH_LONG)
            .setAction(R.string.review_feedback_show) {
                showEarlier = true
                push()
                relocateNearCurrentPage()
            }
            .show()
    }

    fun onDocumentLoaded() {
        currentPage = document().pageNumber
        refresh()
    }

    /** The reader moved to [pageIndex] (zero-based): find nearby records made on another PDF version. */
    fun onPageChanged(pageIndex: Int) {
        currentPage = pageIndex
        relocateNearCurrentPage()
    }

    /** The document is being replaced: nothing of it is drawn or kept. */
    fun onDocumentReset() = clear()

    private fun clear() {
        if (passageChange != null) {
            passageChange = null
            binding.pdfView.clearTextSelection()
        }
        generation++
        loadJob?.cancel()
        relocateJob?.cancel()
        loadJob = null
        relocateJob = null
        records = emptyList()
        placements.clear()
        placementsFor = null
        binding.pdfView.clearDocumentFeedback()
        dialog?.dismiss()
        dialog = null
    }

    /**
     * Off the main thread, for records made on another PDF version whose anchor lies within a few
     * pages of the page being read: searches their quote (spec §4.2), then redraws.
     */
    private fun relocateNearCurrentPage() {
        if (relocateJob?.isActive == true) return
        val displayed = displayed() ?: return
        if (placementsFor != displayed.key) return
        val page = currentPage + 1
        val reach = DOCUMENT_FEEDBACK_PAGE_WINDOW + RELOCATE_LOOKAHEAD
        val pending = shown(displayed).filter { record ->
            record.id !in placements && record.regions.any { kotlin.math.abs(it.page - page) <= reach }
        }
        if (pending.isEmpty()) return
        val pdf = displayed.pdf
        val token = generation
        relocateJob = activity.lifecycleScope.launch {
            val placed = withContext(Dispatchers.IO) {
                runCatching {
                    if (pdf == null) return@runCatching pending.associate { it.id to orphaned(it) }
                    ReviewAnswerTextLoader(activity.applicationContext).withPages(pdf) { pageCount, pageText ->
                        pending.associate { record ->
                            record.id to placeDocumentFeedback(record, displayed.sha256, pageCount) { pages ->
                                FeedbackAnswerText.build(wholePages(pages), pageText)
                            }
                        }
                    } ?: pending.associate { it.id to orphaned(it) }
                }.onFailure { android.util.Log.w(TAG, "Could not find the document's feedback", it) }
                    .getOrDefault(pending.associate { it.id to orphaned(it) })
            }
            if (token != generation || placementsFor != displayed.key) return@launch
            placements.putAll(placed)
            push()
            // The reader may have moved on meanwhile.
            relocateJob = null
            relocateNearCurrentPage()
        }
    }

    private fun orphaned(record: Feedback) = FeedbackPlacement(record, ReviewFeedbackAnchoring.State.ORPHANED, emptyList(), null)

    /** Draws the placed records, oldest first so the newest is on top; orphaned ones are not drawn (spec §5.2). */
    private fun push() {
        val displayed = displayed() ?: return
        // The highlight whose passage is being changed gives way to the selection.
        val changing = passageChange?.feedback?.id
        val highlights = shown(displayed).filter { it.id != changing }.mapNotNull { record ->
            val placement = placements[record.id]
                ?.takeIf { it.state != ReviewFeedbackAnchoring.State.ORPHANED && it.regions.isNotEmpty() } ?: return@mapNotNull null
            // The strokes say where a drawing is; its region only names the page.
            if (record.isDrawing) {
                return@mapNotNull PDFView.ReviewFeedbackHighlight(record.id, record.comment.isNotEmpty(), placement.regions.first().page - 1, record.strokes)
            }
            // A text box's region only names the page too: its text box says where the text is.
            if (record.isTextBox) {
                val box = record.textBox ?: return@mapNotNull null
                return@mapNotNull PDFView.ReviewFeedbackHighlight(record.id, placement.regions.first().page - 1,
                    RectF(box.left, box.top, box.right, box.bottom), record.comment, box.fontSize)
            }
            PDFView.ReviewFeedbackHighlight(
                record.id,
                record.polarity == Polarity.POSITIVE,
                record.kind != null,
                record.comment.isNotEmpty(),
                placement.regions.map { it.page - 1 },
                placement.regions.map { region ->
                    RectF().apply {
                        left = region.left.toFloat()
                        top = region.top.toFloat()
                        right = region.right.toFloat()
                        bottom = region.bottom.toFloat()
                    }
                },
            )
        }
        if (highlights.isEmpty()) binding.pdfView.clearDocumentFeedback() else binding.pdfView.setDocumentFeedback(highlights)
    }

    /** The displayed Library PDF: its permanent document id, SHA-256 and file (the bytes that SHA-256 names). */
    private class Displayed(val documentId: String, val sha256: String, val pdf: File?, val name: String) {
        val key: String get() = "$documentId\u0000$sha256\u0000${pdf?.path}"
    }

    private fun displayed(): Displayed? {
        val state = document()
        // A project read as one PDF numbers its pages across documents; v1 anchors one document's PDF.
        if (state.projectReading != null) return null
        val version = historyVersion()
        val documentId = (state.documentId ?: version?.first)?.lowercase()?.takeIf(ReviewCardFeedback::validUuid4) ?: return null
        val sha = (version?.second ?: state.annotationPdfSha256)?.lowercase()?.takeIf { it.matches(SHA256) && it != UNKNOWN_SHA256 } ?: return null
        // The PDF whose bytes annotationPdfSha256 names (DocumentLoader).
        val pdf = (state.renderUri ?: state.uri)?.takeIf { it.scheme == "file" }?.path?.let(::File)
        return Displayed(documentId, sha, pdf, state.name)
    }

    // ---- Creating (selection actions) ----------------------------------------------------------

    private fun selectionRegions(request: PDFView.HighlightRequest): List<Region> =
        reviewSelectionRegions(request) { binding.pdfView.getPagePointSize(it) }.map {
            Region(it.page, it.rect.left.toDouble(), it.rect.top.toDouble(), it.rect.right.toDouble(), it.rect.bottom.toDouble())
        }

    override val offersQuestion: Boolean get() = true

    /** Any non-empty selection of a Library PDF with a known document id and PDF version (spec §5.1). */
    override fun qualifies(request: PDFView.HighlightRequest): Boolean {
        if (displayed() == null || request.selectedText.isBlank()) return false
        val regions = selectionRegions(request)
        return regions.isNotEmpty() && regions.size <= 200
    }

    override fun give(request: PDFView.HighlightRequest, action: ReviewFeedbackActions.Action) {
        val displayed = displayed() ?: return
        val selection = selectionRegions(request)
        val exact = request.selectedText.trim()
        if (selection.isEmpty() || exact.isEmpty()) return
        val anchor = anchorFor(displayed, selection, exact)
        when (action) {
            ReviewFeedbackActions.Action.LIKE -> save {
                DocumentFeedback.create(Polarity.POSITIVE, "", anchor(), originId(), version = versionOf(displayed))
            }
            ReviewFeedbackActions.Action.DISLIKE -> save {
                DocumentFeedback.create(Polarity.NEGATIVE, "", anchor(), originId(), version = versionOf(displayed))
            }
            ReviewFeedbackActions.Action.FEEDBACK, ReviewFeedbackActions.Action.QUESTION, ReviewFeedbackActions.Action.COMMENT -> {
                val kind = when (action) {
                    ReviewFeedbackActions.Action.QUESTION -> Kind.QUESTION
                    ReviewFeedbackActions.Action.COMMENT -> Kind.OTHER
                    else -> null
                }
                showEditor(null, exact, kind, chooseFirst = action == ReviewFeedbackActions.Action.FEEDBACK,
                    page = currentPagePicture(selection),
                    onlyKind = when (action) {
                        ReviewFeedbackActions.Action.QUESTION -> Kind.QUESTION
                        ReviewFeedbackActions.Action.COMMENT -> Kind.OTHER
                        else -> null
                    }) { choice ->
                    // A new question goes to the agent too, once it is saved.
                    val ask: (Feedback?) -> Unit = { saved ->
                        if (saved != null && choice.kind == Kind.QUESTION) askAgent(choice.comment, choice.pictures, selection, exact)
                    }
                    save(onSaved = ask) {
                        DocumentFeedback.create(choice.polarity, choice.comment, anchor(), originId(), version = versionOf(displayed),
                            kind = choice.kind, pictures = choice.pictures, starred = choice.starred)
                    }
                }
            }
        }
    }

    /**
     * A new question to the agent: the page of the passage's first line, as Send Page sends
     * it, with the passage marked in the question colour and the question's pictures under it; the answer comes
     * as a note (the listener runs as after Send). The question stays saved on the passage either way.
     */
    private fun askAgent(question: String, pictures: List<DocumentFeedback.Picture>, selection: List<Region>, exact: String) {
        val first = selection.minWithOrNull(compareBy<Region>({ it.page }, { it.top })) ?: return
        val page = studyPage(first.page - 1) ?: return
        val colour = ContextCompat.getColor(activity, R.color.review_feedback_question) and 0xFFFFFF
        val passages = selection.filter { it.page == first.page }
            .map { com.gitlab.mudlej.MjPdfReader.ui.agentnotes.StudyPages.Passage(it.left, it.top, it.right, it.bottom, colour) }
        val composed = DocumentQuestions.compose(exact, question, first.page, page.pages, page.documentName, pictures.size)
        val app = activity.applicationContext
        activity.lifecycleScope.launch {
            val sent = withContext(Dispatchers.IO) {
                val below = pictures.mapNotNull { picture ->
                    runCatching {
                        (com.gitlab.mudlej.MjPdfReader.data.review.FeedbackPictures.file(picture.objectSha256)
                            ?: com.gitlab.mudlej.MjPdfReader.data.sync.FedoraRepository(app).downloadFeedbackPicture(picture.objectSha256))
                            .let { decodeSampled(it, com.gitlab.mudlej.MjPdfReader.ui.agentnotes.StudyPages.WIDTH_PX) }
                    }.getOrNull()
                }
                try {
                    com.gitlab.mudlej.MjPdfReader.ui.agentnotes.StudyPages.send(activity, page.copy(reviewCardId = null),
                        composed.message, composed.title, composed.origin, passages, below)
                } finally {
                    below.forEach { it.recycle() }
                }
            }
            // Listens for the answer for 30 minutes, unless push delivers it anyway.
            if (sent) com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentStudyListenerService.start(activity)
            AppSnackbar.make(binding.root, if (sent) R.string.document_question_sent else R.string.document_question_not_sent,
                Snackbar.LENGTH_LONG).show()
        }
    }

    /** What a selection on [displayed] records about its passage; made off the main thread on save. */
    private fun anchorFor(displayed: Displayed, selection: List<Region>, exact: String): suspend () -> ReviewCardFeedback.NewAnchor = {
        withContext(Dispatchers.IO) {
            // The quote's context comes from the text of the selected pages (card feedback §3, page text for §4).
            val (prefix, suffix) = displayed.pdf?.let { pdf ->
                runCatching {
                    ReviewAnswerTextLoader(activity.applicationContext).withPages(pdf) { _, pageText ->
                        FeedbackAnswerText.build(wholePages(selection.map { it.page }.distinct().sorted()), pageText).context(selection)
                    }
                }.getOrNull()
            } ?: ("" to "")
            ReviewCardFeedback.NewAnchor(exact.take(ReviewCardFeedback.MAX_QUOTE_LENGTH), prefix, suffix,
                displayed.documentId, displayed.sha256, selection)
        }
    }

    private val versionStamper by lazy { runCatching { ReviewVersionStamper.library() }.getOrNull() }

    /** The version of the displayed PDF (review_version), off the main thread; null when unknown. */
    private fun versionOf(displayed: Displayed): ReviewVersionStamp? =
        versionStamper?.stampDocument(displayed.documentId, displayed.name.removeSuffix(".pdf"), viewedSha256 = displayed.sha256)

    /** Runs a store write off the main thread, then redraws and schedules Sync (which waits for server support). */
    private fun save(onSaved: (Feedback?) -> Unit = {}, write: suspend () -> Feedback?) {
        activity.lifecycleScope.launch {
            val result = runCatching { withContext(Dispatchers.IO) { write() } }
            result.onSuccess { saved ->
                onSaved(saved)
                if (saved != null) ThoughtsSyncScheduler.enqueueBackground(activity.applicationContext)
            }.onFailure { error ->
                android.util.Log.w(TAG, "Could not save the feedback", error)
                AppSnackbar.make(binding.root, activity.getString(R.string.review_feedback_failed, error.message.orEmpty()),
                    Snackbar.LENGTH_LONG).show()
            }
            refresh()
        }
    }

    // ---- Opening, editing, deleting ------------------------------------------------------------

    override fun open(feedbackId: String) {
        val record = records.firstOrNull { it.id == feedbackId } ?: return
        if (record.isPageMark) {
            showPageMark(record)
            return
        }
        // A card's answer feedback shown in an earlier version: read only, it is changed during a review.
        if (record.cardId.isNotEmpty()) {
            showCardAnswerFeedback(record)
            return
        }
        val placement = placements[record.id]?.takeIf { it.state != ReviewFeedbackAnchoring.State.ORPHANED && it.regions.isNotEmpty() }
        val changePassage: ((Choice) -> Unit)? = placement?.let { placed -> { choice -> startPassageChange(record, placed, choice) } }
        showEditor(record, record.exact, record.kind, changePassage,
            page = currentPagePicture(placement?.regions.orEmpty())) { choice ->
            // Only a changed polarity, kind, comment, pictures or star writes a new revision.
            val displayed = displayed()
            save {
                DocumentFeedback.edit(record.id, choice.polarity, choice.comment, originId(), version = displayed?.let(::versionOf),
                    kind = choice.kind, pictures = choice.pictures, starred = choice.starred)
            }
        }
    }

    /** A card's answer feedback in an earlier version: what it says, read only. */
    private fun showCardAnswerFeedback(record: Feedback) {
        val label = activity.getString(if (record.polarity == Polarity.NEGATIVE) R.string.review_feedback_disliked else R.string.review_feedback_liked)
        val quote = activity.getString(R.string.review_feedback_quote, record.exact.replace(Regex("\\s+"), " ").trim())
        val created = MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.document_history_card_feedback)
            .setMessage(listOf("$label · $quote", record.comment, dates(record)).filter(String::isNotEmpty).joinToString("\n\n"))
            .setPositiveButton(android.R.string.ok, null)
            .create()
        dialog?.dismiss()
        dialog = created
        created.setOnDismissListener { if (dialog === created) dialog = null }
        created.show()
    }

    /**
     * A drawing or a text box: its comment (a text box's text) and dates, changed on the Mac, and its
     * star. A text box also shows its pictures, and pictures can be added and removed here: closing
     * saves them (§12) and the star.
     */
    private fun showPageMark(record: Feedback) {
        val message = listOf(record.comment, dates(record)).filter(String::isNotEmpty).joinToString("\n\n")
        val builder = MaterialAlertDialogBuilder(activity)
            .setTitle(if (record.isTextBox) R.string.review_feedback_text_box else R.string.review_feedback_drawing)
            .setPositiveButton(android.R.string.ok, null)
        val content = android.widget.LinearLayout(activity).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            val padding = (24 * activity.resources.displayMetrics.density).toInt()
            setPadding(padding, (8 * activity.resources.displayMetrics.density).toInt(), padding, 0)
        }
        content.addView(android.widget.TextView(activity).apply {
            text = message
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyMedium)
            setTextIsSelectable(true)
        })
        // Only the star is changed here for a drawing or a text box from the Mac (setStarred), as for any other feedback.
        val starButton = ViewFeedbackStarBinding.inflate(activity.layoutInflater, content, false).root
        content.addView(starButton)
        val star = FeedbackStar(starButton, record.starred).apply { showFor(record.kind) }
        var strip: FeedbackPictureStrip? = null
        if (record.isTextBox) {
            val pictures = ViewFeedbackPicturesBinding.inflate(activity.layoutInflater, content, false)
            content.addView(pictures.root)
            strip = pictureStrip(pictures, record.pictures)
        }
        builder.setView(android.widget.ScrollView(activity).apply { addView(content) })
        val created = builder.create()
        dialog?.dismiss()
        dialog = created
        created.setOnDismissListener {
            if (dialog === created) dialog = null
            strip?.closed = true
            val pictures = strip?.pictures?.takeIf { it != record.pictures }
            val starred = star.starred.takeIf { it != record.starred && DocumentFeedback.canStar(record) }
            if (pictures == null && starred == null) return@setOnDismissListener
            save {
                val pictured = pictures?.let { DocumentFeedback.editPictures(record.id, it, originId()) }
                starred?.let { DocumentFeedback.setStarred(record.id, it, originId()) } ?: pictured
            }
        }
        created.show()
    }

    /**
     * The RCF §6.3 editor with the four kinds of §9, for [existing], or for a new record saved by [onSave]
     * once it has text. Closing it saves it; Delete and Change passage are at its foot.
     */
    private fun showEditor(
        existing: Feedback?,
        quote: String,
        kind: Kind?,
        /** Change passage, with the choices as they stand in the editor; null hides it. */
        onChangePassage: ((Choice) -> Unit)? = null,
        /** Feedback: no kind is chosen yet; Like or Dislike is saved with or without text, a question or comment with its text. */
        chooseFirst: Boolean = false,
        /**
         * Question… or Comment…: a new question or comment only, titled so, without the four kinds (user, 2 and 3
         * Dec 2026); null shows them.
         */
        onlyKind: Kind? = null,
        /** Add picture's Current page; null leaves it out. */
        page: FeedbackPictureSources.CurrentPage? = null,
        onSave: (Choice) -> Unit,
    ) {
        val editor = DialogReviewFeedbackBinding.inflate(activity.layoutInflater)
        editor.reviewFeedbackQuote.text = activity.getString(R.string.review_feedback_quote, quote.replace(Regex("\\s+"), " ").trim())
        editor.reviewFeedbackLike.backgroundTintList =
            ContextCompat.getColorStateList(activity, R.color.review_feedback_positive_toggle_background)
        editor.reviewFeedbackDislike.backgroundTintList =
            ContextCompat.getColorStateList(activity, R.color.review_feedback_negative_toggle_background)
        // Four kinds fill the row: they share it, without icons.
        val choices = listOf(editor.reviewFeedbackLike, editor.reviewFeedbackDislike, editor.reviewFeedbackQuestion, editor.reviewFeedbackOther)
        editor.reviewFeedbackPolarity.layoutParams = editor.reviewFeedbackPolarity.layoutParams.apply { width = android.view.ViewGroup.LayoutParams.MATCH_PARENT }
        choices.forEach { button ->
            button.visibility = View.VISIBLE
            button.icon = null
            button.setPadding(0, button.paddingTop, 0, button.paddingBottom)
            button.layoutParams = android.widget.LinearLayout.LayoutParams(0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            // "Question" and "Comment" fit their quarter of the row: the label shrinks rather than being cut.
            button.maxLines = 1
            androidx.core.widget.TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(
                button, 10, 16, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
        }
        if (!chooseFirst || existing != null) {
            editor.reviewFeedbackPolarity.check(when {
                kind == Kind.QUESTION -> R.id.reviewFeedbackQuestion
                kind == Kind.OTHER -> R.id.reviewFeedbackOther
                existing?.polarity == Polarity.NEGATIVE -> R.id.reviewFeedbackDislike
                else -> R.id.reviewFeedbackLike
            })
        }
        /** The kind the editor has chosen: null for Like, Dislike, or nothing chosen yet. */
        fun checkedKind(): Kind? = when (editor.reviewFeedbackPolarity.checkedButtonId) {
            R.id.reviewFeedbackQuestion -> Kind.QUESTION
            R.id.reviewFeedbackOther -> Kind.OTHER
            else -> null
        }
        // Off for new feedback; never shown on a comment.
        val star = FeedbackStar(editor.reviewFeedbackStar.root, existing?.starred == true).apply { showFor(checkedKind()) }
        editor.reviewFeedbackPolarity.addOnButtonCheckedListener { _, _, isChecked ->
            if (isChecked) editor.reviewFeedbackCommentLayout.error = null
            star.showFor(checkedKind())
        }
        editor.reviewFeedbackCommentLayout.hint = activity.getString(R.string.review_feedback_comment_hint_any)
        // Feedback: Like or Dislike only (Question… and Comment… have their own buttons), no quote of the passage
        // (it is marked on the page) but where the feedback goes; the star follows Like. A like or
        // dislike opened again is shown the same way.
        if ((chooseFirst && existing == null) || (existing != null && existing.kind == null)) {
            editor.reviewFeedbackQuestion.visibility = View.GONE
            editor.reviewFeedbackOther.visibility = View.GONE
            editor.reviewFeedbackQuote.text = activity.getString(R.string.review_feedback_goes_to_agents)
            editor.reviewFeedbackQuote.setTypeface(null, android.graphics.Typeface.NORMAL)
            if (existing == null) editor.reviewFeedbackPolarity.addOnButtonCheckedListener { _, checkedId, isChecked ->
                if (isChecked) star.follow(checkedId == R.id.reviewFeedbackLike)
            }
        }
        /** A new question or comment (Question…, Comment…); it is sent once saved when it is a question. */
        val only = onlyKind?.takeIf { existing == null }
        /** The one kind the editor shows: a new question or comment, or one opened again. */
        val single = only ?: existing?.kind
        if (single != null) {
            editor.reviewFeedbackPolarity.check(if (single == Kind.QUESTION) R.id.reviewFeedbackQuestion else R.id.reviewFeedbackOther)
            editor.reviewFeedbackPolarity.visibility = View.GONE
            if (single == Kind.QUESTION) editor.reviewFeedbackCommentLayout.hint = activity.getString(R.string.review_feedback_question_hint)
            star.showFor(single)
        }
        if (existing?.kind != null) {
            editor.reviewFeedbackResolve.visibility = View.VISIBLE
            editor.reviewFeedbackResolve.setText(if (existing.resolvedAt == null) R.string.review_feedback_resolve else R.string.review_feedback_reopen)
        }
        editor.reviewFeedbackComment.filters = arrayOf(InputFilter.LengthFilter(ReviewCardFeedback.MAX_COMMENT_LENGTH))
        editor.reviewFeedbackComment.setText(existing?.comment.orEmpty())
        val pictures = pictureStrip(editor.reviewFeedbackPictures, existing?.pictures.orEmpty(), page = page)
        compactFeedbackEditorWhileTyping(editor)
        editor.reviewFeedbackChangePassage.visibility = if (onChangePassage != null) View.VISIBLE else View.GONE
        existing?.let {
            editor.reviewFeedbackDates.text = dates(it)
            editor.reviewFeedbackDates.visibility = View.VISIBLE
        }
        editor.reviewFeedbackActions.visibility = if (existing != null) View.VISIBLE else View.GONE
        // The editor scrolls above the keyboard instead of being cut off by it (25 Nov 2026).
        val created = MaterialAlertDialogBuilder(activity)
            .setTitle(when (single) {
                Kind.QUESTION -> R.string.review_feedback_question_title
                Kind.OTHER -> R.string.review_feedback_comment_title
                else -> R.string.review_feedback_title
            })
            .setView(androidx.core.widget.NestedScrollView(activity).apply { addView(editor.root) })
            // A new question goes to the agent once saved: its button says so.
            .setPositiveButton(if (only == Kind.QUESTION) R.string.document_question_send else R.string.review_feedback_done, null)
            .create()
        created.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        dialog?.dismiss()
        dialog = created
        /** Like or Dislike is chosen: saved even without text (Feedback, 28 Nov 2026). */
        fun likedOrDisliked() = editor.reviewFeedbackPolarity.checkedButtonId.let {
            it == R.id.reviewFeedbackLike || it == R.id.reviewFeedbackDislike
        }
        /** What the editor holds; null (with the reason shown unless [quiet]) when not valid. */
        fun choices(quiet: Boolean = false): Choice? {
            val checked = editor.reviewFeedbackPolarity.checkedButtonId
            if (checked == View.NO_ID) {
                if (!quiet) editor.reviewFeedbackCommentLayout.error = activity.getString(R.string.review_feedback_choose_kind)
                return null
            }
            val chosen = when (checked) {
                R.id.reviewFeedbackQuestion -> Kind.QUESTION
                R.id.reviewFeedbackOther -> Kind.OTHER
                else -> null
            }
            val polarity = when {
                chosen != null -> Polarity.NEUTRAL
                checked == R.id.reviewFeedbackDislike -> Polarity.NEGATIVE
                else -> Polarity.POSITIVE
            }
            val comment = editor.reviewFeedbackComment.text?.toString().orEmpty()
            // A question or a comment is its text.
            if (chosen != null && comment.isBlank()) {
                if (!quiet) editor.reviewFeedbackCommentLayout.error = activity.getString(R.string.review_feedback_needs_text)
                return null
            }
            return Choice(polarity, chosen, comment, pictures.pictures, star.starredFor(chosen))
        }
        // Done, or closing the editor, saves it, unless Delete, Resolve or Change passage took over. Done keeps a
        // question or comment without text open and says so; closing it then tells that it was not saved.
        var handled = false
        created.setOnShowListener {
            created.getButton(android.content.DialogInterface.BUTTON_POSITIVE)?.setOnClickListener {
                val empty = existing == null && editor.reviewFeedbackComment.text.isNullOrBlank() && pictures.pictures.isEmpty()
                if ((empty && !likedOrDisliked()) || choices() != null) created.dismiss()
            }
        }
        created.setOnDismissListener {
            if (dialog === created) dialog = null
            // A picture still being made after this is not added.
            pictures.closed = true
            if (handled) return@setOnDismissListener
            handled = true
            // A new comment is kept once it has text or a picture, a like or dislike once chosen; closing an empty one saves nothing.
            if (existing == null && editor.reviewFeedbackComment.text.isNullOrBlank() && pictures.pictures.isEmpty() &&
                !(chooseFirst && likedOrDisliked())) return@setOnDismissListener
            val choice = choices(quiet = true) ?: run {
                val reason = if (editor.reviewFeedbackPolarity.checkedButtonId == View.NO_ID) R.string.review_feedback_not_saved_choose_kind
                    else R.string.review_feedback_not_saved_needs_text
                AppSnackbar.make(binding.root, reason, Snackbar.LENGTH_LONG).show()
                return@setOnDismissListener
            }
            if (existing != null && choice.polarity == existing.polarity && choice.kind == existing.kind &&
                ReviewCardFeedback.cleanComment(choice.comment) == existing.comment && choice.pictures == existing.pictures &&
                choice.starred == existing.starred) return@setOnDismissListener
            onSave(choice)
        }
        editor.reviewFeedbackChangePassage.setOnClickListener {
            val choice = choices() ?: return@setOnClickListener
            handled = true
            created.dismiss()
            onChangePassage?.invoke(choice)
        }
        // Resolve (or Reopen) keeps the editor's changes, then closes the question or comment.
        editor.reviewFeedbackResolve.setOnClickListener {
            val record = existing ?: return@setOnClickListener
            val choice = choices() ?: return@setOnClickListener
            handled = true
            created.dismiss()
            val displayed = displayed()
            save {
                val edited = DocumentFeedback.edit(record.id, choice.polarity, choice.comment, originId(),
                    version = displayed?.let(::versionOf), kind = choice.kind, pictures = choice.pictures, starred = choice.starred)
                if (choice.kind != null) DocumentFeedback.resolve(record.id, record.resolvedAt == null, originId()) ?: edited else edited
            }
        }
        editor.reviewFeedbackDelete.setOnClickListener {
            val record = existing ?: return@setOnClickListener
            handled = true
            created.dismiss()
            delete(record)
        }
        created.show()
    }

    // ---- Changing a highlight's passage --------------------------------------------------------

    /** Selects [placement]'s passage with handles; the selection actions become Save passage and Cancel. */
    private fun startPassageChange(record: Feedback, placement: FeedbackPlacement, choice: Choice) {
        if (displayed() == null) return
        binding.pdfView.clearTextSelection()
        val pages = placement.regions.map { it.page - 1 }
        val rects = placement.regions.map { region ->
            RectF(region.left.toFloat(), region.top.toFloat(), region.right.toFloat(), region.bottom.toFloat())
        }
        if (!binding.pdfView.isReviewRegionOnScreen(pages.first(), rects.first())) {
            binding.pdfView.focusOnReviewRegion(pages.first(), rects.first(), binding.pdfView.height.toFloat())
        }
        passageChange = PassageChange(record, choice)
        if (!binding.pdfView.startTextSelectionCovering(pages, rects)) {
            passageChange = null
            AppSnackbar.make(binding.root, R.string.review_feedback_passage_unavailable, Snackbar.LENGTH_LONG).show()
            return
        }
        push()
        AppSnackbar.make(binding.root, R.string.review_feedback_change_passage_hint, Snackbar.LENGTH_LONG).show()
    }

    override fun isChangingPassage(): Boolean = passageChange != null

    override fun savePassage(request: PDFView.HighlightRequest) {
        val change = passageChange ?: return
        val displayed = displayed() ?: return cancelPassageChange()
        if (!qualifies(request)) {
            AppSnackbar.make(binding.root, R.string.review_feedback_passage_unavailable, Snackbar.LENGTH_LONG).show()
            return
        }
        val selection = selectionRegions(request)
        val exact = request.selectedText.trim()
        if (selection.isEmpty() || exact.isEmpty()) return
        passageChange = null
        val old = change.feedback
        val choice = change.choice
        if (exact == old.exact && displayed.sha256.equals(old.pdfSha256, ignoreCase = true)) {
            // The same passage: only an edited polarity, kind, comment, pictures or star is saved.
            save {
                DocumentFeedback.edit(old.id, choice.polarity, choice.comment, originId(), version = versionOf(displayed),
                    kind = choice.kind, pictures = choice.pictures, starred = choice.starred)
            }
            return
        }
        val anchor = anchorFor(displayed, selection, exact)
        var replacement: ReviewCardFeedback.Replacement? = null
        save(onSaved = {
            val done = replacement ?: return@save
            AppSnackbar.make(binding.root, R.string.review_feedback_passage_changed, UNDO_DURATION_MS)
                .setAction(R.string.review_feedback_undo) { save { DocumentFeedback.undoReplacement(done, originId()) } }
                .show()
        }) {
            DocumentFeedback.replacePassage(old.id, choice.polarity, choice.comment, anchor(), originId(),
                version = versionOf(displayed), kind = choice.kind, pictures = choice.pictures, starred = choice.starred)
                .also { replacement = it }.created
        }
    }

    override fun cancelPassageChange() {
        if (passageChange == null) return
        passageChange = null
        push()
    }

    /** Deletes at once, without confirmation; "Feedback deleted · Undo" for 5 s. */
    private fun delete(feedback: Feedback) {
        save(onSaved = { tombstone ->
            if (tombstone != null) {
                AppSnackbar.make(binding.root, R.string.review_feedback_deleted, UNDO_DURATION_MS)
                    .setAction(R.string.review_feedback_undo) { save { DocumentFeedback.undo(tombstone, originId()) } }
                    .show()
            }
        }) { DocumentFeedback.remove(feedback.id, originId()) }
    }

    private fun dates(record: Feedback): String {
        val createdText = formatTime(record.createdAt)
        val editedText = formatTime(record.updatedAt)
        val dates = if (record.updatedAt != record.createdAt && editedText != createdText)
            activity.getString(R.string.review_feedback_created_edited, createdText, editedText)
        else activity.getString(R.string.review_feedback_created, createdText)
        // The other person of a shared Project wrote it (the server's shared_author): "By alex · Created …".
        return record.sharedAuthor?.let { activity.getString(R.string.review_feedback_by_dates, it, dates) } ?: dates
    }

    private fun formatTime(value: String): String = runCatching {
        DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
            .withZone(ZoneId.systemDefault()).format(Instant.parse(value))
    }.getOrDefault(value)

    companion object {
        private const val TAG = "ThoughtsDocumentFeedback"
        private const val UNDO_DURATION_MS = 5_000
        /** Pages beyond the search window whose records are found ahead of the reader. */
        private const val RELOCATE_LOOKAHEAD = 2
        private val SHA256 = Regex("[0-9a-f]{64}")
        private val UNKNOWN_SHA256 = "0".repeat(64)
        /** A comment's passage on Current page's picture: amber, as Open in Agent Notes marks a selection. */
        private const val PAGE_PASSAGE_COLOUR = 0xFFC107
    }
}
