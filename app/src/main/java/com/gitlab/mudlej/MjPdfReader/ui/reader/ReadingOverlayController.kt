// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.reader

import android.app.Dialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import android.widget.Toast
import androidx.appcompat.widget.TooltipCompat
import androidx.lifecycle.lifecycleScope
import com.github.barteksc.pdfviewer.PDFView
import com.gitlab.mudlej.MjPdfReader.R
import com.gitlab.mudlej.MjPdfReader.core.ui.AppSnackbar
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNote
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNotes
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentStudyListenerService
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.agentNoteSampleSize
import com.gitlab.mudlej.MjPdfReader.data.agents.AgentConversations
import com.gitlab.mudlej.MjPdfReader.data.review.ReadingOverlays
import com.gitlab.mudlej.MjPdfReader.data.review.ReadingOverlays.Kind
import com.gitlab.mudlej.MjPdfReader.data.review.ReadingOverlays.Mark
import com.gitlab.mudlej.MjPdfReader.data.review.ReadingOverlays.Overlay
import com.gitlab.mudlej.MjPdfReader.data.review.ReviewCardFeedback
import com.gitlab.mudlej.MjPdfReader.data.review.ReviewCardFeedback.Region
import com.gitlab.mudlej.MjPdfReader.data.sync.ThoughtsSyncScheduler
import com.gitlab.mudlej.MjPdfReader.databinding.ActivityMainBinding
import com.gitlab.mudlej.MjPdfReader.databinding.DialogReadingOverlayMarkBinding
import com.gitlab.mudlej.MjPdfReader.ui.agentnotes.AgentNoteActivity
import com.gitlab.mudlej.MjPdfReader.ui.agentnotes.StudyPage
import com.gitlab.mudlej.MjPdfReader.ui.agentnotes.StudyPages
import com.gitlab.mudlej.MjPdfReader.ui.agents.AgentConversationLinks
import com.gitlab.mudlej.MjPdfReader.ui.review.FeedbackAnswerText
import com.gitlab.mudlej.MjPdfReader.ui.review.ReviewAnswerTextLoader
import com.gitlab.mudlej.MjPdfReader.ui.review.placeQuote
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

/** A mark of an overlay where the PDF on screen has it: its lines, or none when it is not in this version. */
internal data class ReadingOverlayPlacedMark(val mark: Mark, val regions: List<Region>) {
    val inThisVersion: Boolean get() = regions.isNotEmpty()
}

/**
 * [overlay]'s marks as the Overlay tab lists them (spec §4): those found in the PDF on screen in page
 * order (page, then top, then left of their first line), then those not in this version, in the
 * record's order. [placement] is where a mark was found (empty: not in this version), null while it
 * is still being searched; then the whole list is null.
 */
internal fun readingOverlayMarksInPageOrder(overlay: Overlay, placement: (Mark) -> List<Region>?): List<ReadingOverlayPlacedMark>? {
    val placed = overlay.marks.map { mark -> ReadingOverlayPlacedMark(mark, placement(mark) ?: return null) }
    val (found, missing) = placed.partition { it.inThisVersion }
    return found.sortedWith(compareBy({ it.regions.first().page }, { it.regions.first().top }, { it.regions.first().left })) + missing
}

/** One overlay of the open document as the Overlay tab lists it. */
internal data class ReadingOverlayEntry(
    val overlay: Overlay,
    /** Shown on the page (its eye, kept on this phone). */
    val shown: Boolean,
    /** Placed marks in page order, then those not in this version; empty while they are being found. */
    val marks: List<ReadingOverlayPlacedMark>,
    /** Its marks were found in the PDF on screen (only a search on another PDF version takes time). */
    val placed: Boolean,
)

/**
 * Agents' reading overlays on the open PDF (thoughts-server protocol/reading-overlays.md §4): the
 * washes of the shown overlays drawn under the user's own markup, read green, skim yellow, skip grey
 * and a note's blue line, with a comment marker just right of a mark's passage, by its first line. Only
 * a tap on a marker opens the mark's popup: its comment, quote and byline, and Ask About This, which
 * sends the mark's page to the session that made the overlay ([ReadingOverlayQuestions]). The
 * Overlay tab ([ReadingOverlaysSheetController]) lists [entries]; Delete Mark (a long press on a
 * mark's row there) and Delete Overlay are revisions queued for Sync ([ReadingOverlays]).
 *
 * Marks placed on the PDF on screen are drawn from their regions; on another version of the
 * document their quote is searched near their pages as document feedback does (document-feedback.md
 * §4), off the main thread, once per PDF; what is not found is "Not in this version". Nothing found
 * is written back.
 */
class ReadingOverlayController internal constructor(
    private val activity: MainActivity,
    private val binding: ActivityMainBinding,
    private val document: () -> DocumentState,
    private val originId: () -> String,
    /** The "Reading overlays" Visible markup option, and turning it on. */
    private val markupShown: () -> Boolean,
    private val showMarkup: () -> Unit,
    /** The page with 0-based index on screen as Send Page sends it, or null before the PDF has loaded. */
    private val studyPage: (Int) -> StudyPage? = { null },
    /** The comment typed in the reader's agent bar, Ask About This's question; null while the bar is folded or hidden. */
    private val agentBarComment: () -> String? = { null },
    /** Empties the agent bar's comment once Ask About This sent it, as Send does. */
    private val clearAgentBarComment: () -> Unit = {},
    /** An earlier version opened from History: its Library document and its own PDF version. */
    private val historyVersion: () -> Pair<String, String>? = { null },
) {
    /** The open document's overlays in effect, newest first. */
    private var overlays: List<Overlay> = emptyList()
    /** Where each mark is on the displayed PDF, by overlay id, mark id and the anchor it was found from. */
    private val placements = HashMap<String, List<Region>>()
    private var placementsFor: String? = null
    private var generation = 0
    private var loadJob: Job? = null
    private var placeJob: Job? = null
    private var dialog: Dialog? = null
    private val hidden: MutableSet<String> by lazy { loadHidden(activity).toMutableSet() }

    /** An overlay= link waiting for its overlay: shown once Sync brings it. */
    var requestedOverlayId: String? = null
        private set
    /** The PDF whose overlays were read at least once ([Displayed.key]). */
    private var loadedFor: String? = null

    /** An overlay= link names an overlay this phone does not have (yet): the tab says so until Sync brings it. */
    val waitingForRequested: Boolean get() = requestedOverlayId != null && loadedFor != null && loadedFor == placementsFor

    /** Told when [entries] change; the Overlay tab sets it while it is open. */
    var onChanged: (() -> Unit)? = null

    // ---- What there is ---------------------------------------------------------------------------

    /** The open document's overlays, newest first, with their marks where the PDF on screen has them. */
    internal fun entries(): List<ReadingOverlayEntry> = overlays.map { overlay ->
        val marks = readingOverlayMarksInPageOrder(overlay) { placements[placementKey(overlay, it)] }
        ReadingOverlayEntry(overlay, overlay.id !in hidden, marks.orEmpty(), marks != null)
    }

    /** How many of the document's overlays are shown on the page (the tab's title shows it when not 0). */
    fun shownCount(): Int = overlays.count { it.id !in hidden }

    fun overlay(overlayId: String): Overlay? = overlays.firstOrNull { it.id == overlayId }

    // ---- Following the document ------------------------------------------------------------------

    fun onDocumentLoaded() = refresh()

    fun onDocumentReset() = clear()

    /** A document finished loading, a Sync finished, or an overlay changed: read the overlays again. */
    fun refresh() {
        val displayed = displayed()
        if (displayed == null) {
            clear()
            return
        }
        if (placementsFor != displayed.key) {
            placements.clear()
            placementsFor = displayed.key
        }
        val token = ++generation
        loadJob?.cancel()
        loadJob = activity.lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                runCatching { ReadingOverlays.forDocument(displayed.documentId) }
                    .onFailure { android.util.Log.w(TAG, "Could not read the reading overlays", it) }
                    .getOrDefault(emptyList())
            }
            if (token != generation) return@launch
            overlays = loaded
            loadedFor = displayed.key
            // Marks placed on this PDF: their regions as they are (document-feedback.md §4.1).
            loaded.forEach { overlay ->
                if (!overlay.pdfSha256.equals(displayed.sha256, ignoreCase = true)) return@forEach
                overlay.marks.forEach { mark ->
                    placements.getOrPut(placementKey(overlay, mark)) {
                        if (mark.pdfSha256.equals(displayed.sha256, ignoreCase = true)) mark.regions else emptyList()
                    }
                }
            }
            requestedOverlayId?.let { requested -> if (loaded.any { it.id == requested }) reveal(requested) }
            push()
            placeOtherVersions(displayed)
        }
    }

    /**
     * Off the main thread: the quotes of marks placed on another PDF version, searched near their
     * pages. One search at a time; what a refresh brought meanwhile is searched after it.
     */
    private fun placeOtherVersions(displayed: Displayed) {
        if (placeJob?.isActive == true) return
        val pending = overlays.flatMap { overlay -> overlay.marks.filter { placementKey(overlay, it) !in placements }.map { overlay to it } }
        if (pending.isEmpty()) return
        placeJob = activity.lifecycleScope.launch {
            val placed = withContext(Dispatchers.IO) {
                runCatching {
                    val pdf = displayed.pdf ?: return@runCatching null
                    ReviewAnswerTextLoader(activity.applicationContext).withPages(pdf) { pageCount, pageText ->
                        // Marks near each other search the same pages: their text is built once.
                        val texts = HashMap<List<Int>, FeedbackAnswerText?>()
                        pending.associate { (overlay, mark) ->
                            placementKey(overlay, mark) to placeQuote(mark.pdfSha256, mark.regions, mark.exact, mark.prefix, mark.suffix,
                                displayed.sha256, pageCount) { pages ->
                                texts.getOrPut(pages) { FeedbackAnswerText.build(wholePages(pages), pageText) }
                            }.regions
                        }
                    }
                }.onFailure { android.util.Log.w(TAG, "Could not find the reading overlay marks", it) }.getOrNull()
                    ?: pending.associate { (overlay, mark) -> placementKey(overlay, mark) to emptyList() }
            }
            // A placement holds for its anchor on this PDF whatever was read since.
            if (placementsFor != displayed.key) return@launch
            placements.putAll(placed)
            placeJob = null
            push()
            placeOtherVersions(displayed)
        }
    }

    private fun clear() {
        generation++
        loadJob?.cancel()
        placeJob?.cancel()
        loadJob = null
        placeJob = null
        overlays = emptyList()
        placements.clear()
        placementsFor = null
        loadedFor = null
        requestedOverlayId = null
        binding.pdfView.clearReadingOverlayMarks()
        dialog?.dismiss()
        dialog = null
        onChanged?.invoke()
    }

    /** Draws the shown overlays' placed marks, the oldest overlay first so the newest is on top. */
    private fun push() {
        onChanged?.invoke()
        if (!markupShown()) {
            binding.pdfView.clearReadingOverlayMarks()
            return
        }
        val marks = entries().asReversed().filter { it.shown }.flatMap { entry ->
            entry.marks.filter { it.inThisVersion }.map { placed ->
                // A mark's note opens from its popup too: a mark with only a note has a marker as well.
                PDFView.ReadingOverlayMark(entry.overlay.id, placed.mark.id, pdfKind(placed.mark.kind),
                    placed.mark.comment.isNotBlank() || placed.mark.noteId != null,
                    placed.regions.map { it.page - 1 },
                    placed.regions.map { RectF(it.left.toFloat(), it.top.toFloat(), it.right.toFloat(), it.bottom.toFloat()) })
            }
        }
        if (marks.isEmpty()) binding.pdfView.clearReadingOverlayMarks() else binding.pdfView.setReadingOverlayMarks(marks)
    }

    /** The Visible markup option changed. */
    fun onMarkupChanged() = push()

    // ---- The user's choices ----------------------------------------------------------------------

    /** The eye of an overlay: shown or hidden on the page, kept on this phone (a new overlay is shown). */
    fun setShown(overlayId: String, shown: Boolean) {
        val changed = if (shown) hidden.remove(overlayId) else hidden.add(overlayId)
        if (!changed) return
        saveHidden(activity, hidden)
        if (shown) showMarkup()
        push()
    }

    /** Opening the tab, a mark or an overlay= link turns the Reading overlays markup on (spec §4). */
    fun onTabOpened() {
        if (!markupShown()) showMarkup()
    }

    /** An overlay= link: that overlay is shown; until Sync brings it the tab says it is not here yet. */
    fun requestOverlay(overlayId: String) {
        requestedOverlayId = overlayId
        if (overlays.any { it.id == overlayId }) reveal(overlayId)
        if (!markupShown()) showMarkup()
        push()
    }

    private fun reveal(overlayId: String) {
        requestedOverlayId = null
        if (hidden.remove(overlayId)) saveHidden(activity, hidden)
        revealed = overlayId
    }

    /** The overlay a link asked for, once it is here: the tab scrolls to it once. */
    var revealed: String? = null

    /** Scrolls to a mark and flashes it (a tap on it in the tab); false when this version lacks it. */
    fun focusMark(overlayId: String, markId: String): Boolean {
        val entry = entries().firstOrNull { it.overlay.id == overlayId } ?: return false
        val placed = entry.marks.firstOrNull { it.mark.id == markId }?.takeIf { it.inThisVersion } ?: return false
        if (!markupShown()) showMarkup()
        if (!entry.shown) setShown(overlayId, true)
        val page = placed.regions.first().page
        val lines = placed.regions.filter { it.page == page }
        val passage = RectF(lines.minOf { it.left }.toFloat(), lines.minOf { it.top }.toFloat(),
            lines.maxOf { it.right }.toFloat(), lines.maxOf { it.bottom }.toFloat())
        if (!binding.pdfView.focusOnPagePlace(page - 1, passage.left, passage.top, passage)) binding.pdfView.jumpTo(page - 1)
        return true
    }

    /**
     * A tap on a comment marker shows that mark, after the user's own markup had its turn; a tap on a
     * wash is the page's (spec §4, "Asking about a mark").
     */
    fun handleTap(event: MotionEvent): Boolean {
        val hit = binding.pdfView.findReadingOverlayMarkerAt(event.x, event.y) ?: return false
        showMark(hit.overlayId, hit.markId)
        return true
    }

    /**
     * The popup of a mark (spec §4, "Asking about a mark"): its kind as the title, the comment (or the
     * picture of the mark's note in its place, "Mark notes"), the start of the quote, the byline
     * (agent · overlay; a tap shows the overlay in the Overlay tab) and Ask About This, which asks
     * the comment typed in the reader's agent bar under the popup. No buttons besides: a tap
     * outside closes it.
     */
    fun showMark(overlayId: String, markId: String) {
        val overlay = overlay(overlayId) ?: return
        val mark = overlay.mark(markId) ?: return
        val view = DialogReadingOverlayMarkBinding.inflate(activity.layoutInflater)
        view.readingOverlayMarkComment.text = mark.comment.trim()
        view.readingOverlayMarkComment.visibility = if (mark.comment.isBlank()) View.GONE else View.VISIBLE
        view.readingOverlayMarkQuote.text = activity.getString(R.string.reading_overlay_quote, mark.quoteStart())
        val byline = activity.getString(R.string.reading_overlay_byline, overlay.authorLabel.ifEmpty { overlay.agent }, overlay.title)
        view.readingOverlayMarkByline.text = byline
        view.readingOverlayMarkByline.contentDescription = activity.getString(R.string.reading_overlay_show_in_tab) + ": " + byline
        TooltipCompat.setTooltipText(view.readingOverlayMarkByline, activity.getString(R.string.reading_overlay_show_in_tab))
        val created = MaterialAlertDialogBuilder(activity)
            .setTitle(kindName(activity, mark.kind))
            .setView(view.root)
            .create()
        created.setCanceledOnTouchOutside(true)
        view.readingOverlayMarkByline.setOnClickListener {
            created.dismiss()
            activity.showReadingOverlays(overlayId)
        }
        // The agent bar's comment goes with it while the bar shows its field.
        val askLabel = activity.getString(
            if (agentBarComment() != null) R.string.reading_overlay_ask_with_comment else R.string.reading_overlay_ask_plain)
        view.readingOverlayMarkAsk.contentDescription = askLabel
        TooltipCompat.setTooltipText(view.readingOverlayMarkAsk, askLabel)
        view.readingOverlayMarkAsk.setOnClickListener { ask(overlayId, markId, view, created) }
        dialog?.dismiss()
        dialog = created
        created.setOnDismissListener { if (dialog === created) dialog = null }
        created.show()
        mark.noteId?.let { showMarkNote(it, view, created) }
    }

    /**
     * The mark's note in the popup in place of the comment (spec §4, "Mark notes"): fetched by id
     * into the phone's notes when it is not there yet (the server lists no mark note), so the note
     * screen opens it at once; its picture fitted to the popup's width, scrolling when taller than
     * about 60% of the screen. A tap opens the note to zoom, draw and reply. Until it is here, or
     * when it cannot be fetched, the comment shows.
     */
    private fun showMarkNote(noteId: String, view: DialogReadingOverlayMarkBinding, popup: Dialog) {
        val metrics = activity.resources.displayMetrics
        view.readingOverlayMarkNoteScroll.maxHeightPx = (metrics.heightPixels * MARK_NOTE_SCREEN_FRACTION).toInt()
        view.readingOverlayMarkNoteLoading.visibility = View.VISIBLE
        val app = activity.applicationContext
        activity.lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                runCatching { loadMarkNote(app, noteId, metrics.widthPixels) }
                    .onFailure { android.util.Log.w(TAG, "The mark's note could not be shown: ${it.javaClass.simpleName}") }
                    .getOrNull()
            }
            if (!popup.isShowing) return@launch
            view.readingOverlayMarkNoteLoading.visibility = View.GONE
            val (note, picture) = loaded ?: return@launch
            val label = activity.getString(R.string.reading_overlay_mark_note_open, note.title.ifBlank { activity.getString(R.string.agent_note) })
            view.readingOverlayMarkNote.setImageBitmap(picture)
            view.readingOverlayMarkNote.contentDescription = label
            TooltipCompat.setTooltipText(view.readingOverlayMarkNote, activity.getString(R.string.reading_overlay_mark_note_hint))
            view.readingOverlayMarkNote.setOnClickListener { openMarkNote(noteId) }
            view.readingOverlayMarkNoteScroll.visibility = View.VISIBLE
            view.readingOverlayMarkComment.visibility = View.GONE
        }
    }

    /** The note screen on the mark's note (stored by [showMarkNote]); the popup stays for when Back comes here. */
    private fun openMarkNote(noteId: String) {
        try {
            activity.startActivity(AgentNoteActivity.intent(activity, noteId))
        } catch (error: RuntimeException) {
            android.util.Log.w(TAG, "The mark's note could not be opened", error)
        }
    }

    /**
     * Ask About This: the mark's page (the page of its first line on the PDF on screen), rendered as
     * Send Page renders it with the mark's lines on it washed and outlined in its kind's colour, sent
     * to the session that made the overlay; then Send Page's confirmation and answer listening.
     * The question is the comment typed in the reader's agent bar ([ReadingOverlayQuestions.question]),
     * emptied once the page is sent, as Send empties it; with the bar folded or hidden, the default
     * question. The popup closes once the page is sent and stays, the comment kept, when it could not be.
     */
    private fun ask(overlayId: String, markId: String, view: DialogReadingOverlayMarkBinding, popup: Dialog) {
        if (asking) return
        val overlay = overlay(overlayId) ?: return
        val placed = entries().firstOrNull { it.overlay.id == overlayId }?.marks?.firstOrNull { it.mark.id == markId }
        val page = placed?.regions?.firstOrNull()?.page
        val target = page?.let { studyPage(it - 1) }
        if (placed == null || page == null || target == null) {
            Toast.makeText(activity, R.string.reading_overlay_ask_unavailable, Toast.LENGTH_LONG).show()
            return
        }
        val fromBar = agentBarComment()
        val composed = ReadingOverlayQuestions.compose(overlay, placed.mark, page, target.pages, target.documentName,
            ReadingOverlayQuestions.question(fromBar))
        val colour = PDFView.readingOverlayKindColour(pdfKind(placed.mark.kind))
        val passages = placed.regions.filter { it.page == page }.map { StudyPages.Passage(it.left, it.top, it.right, it.bottom, colour) }
        // A question about an overlay's mark is not about the review card on screen.
        val sentPage = target.copy(reviewCardId = null)
        asking = true
        view.readingOverlayMarkAsk.isEnabled = false
        activity.lifecycleScope.launch {
            val sent = withContext(Dispatchers.IO) {
                StudyPages.send(activity, sentPage, composed.message, composed.title, composed.origin, passages)
            }
            asking = false
            view.readingOverlayMarkAsk.isEnabled = true
            if (sent) {
                if (!fromBar.isNullOrBlank()) clearAgentBarComment()
                popup.dismiss()
                // Listens for the answer for 30 minutes, unless push delivers it anyway.
                AgentStudyListenerService.start(activity)
            }
            Toast.makeText(activity, if (sent) R.string.agent_note_sent else R.string.agent_note_page_send_failed, Toast.LENGTH_SHORT).show()
        }
    }

    /** An Ask About This is on its way. */
    private var asking = false

    /** Delete Mark (spec §2): at once, with Undo; the overlay's tombstone when it was its last mark. */
    fun deleteMark(overlayId: String, markId: String) {
        val before = ReadingOverlays.find(overlayId) ?: return
        write(R.string.reading_overlay_mark_deleted, before) { ReadingOverlays.removeMark(overlayId, markId, originId()) }
    }

    /** Delete Overlay (spec §2): at once, with Undo. */
    fun deleteOverlay(overlayId: String) {
        val before = ReadingOverlays.find(overlayId) ?: return
        write(R.string.reading_overlay_deleted, before) { ReadingOverlays.remove(overlayId, originId()) }
    }

    /** Open Conversation: a Claude Code conversation opens; a Codex thread is on the Mac. */
    fun openConversation(overlay: Overlay) {
        val url = overlay.conversationUrl
        when {
            url.startsWith(AgentConversations.CLAUDE_URL_PREFIX) -> AgentConversationLinks.open(activity, url)
            url.isNotEmpty() -> Toast.makeText(activity, R.string.agent_conversation_codex_only_mac, Toast.LENGTH_SHORT).show()
            else -> Toast.makeText(activity, R.string.agent_conversation_no_link, Toast.LENGTH_SHORT).show()
        }
    }

    /** Runs a store write off the main thread, offers Undo, then reads the overlays again. */
    private fun write(done: Int, before: Overlay, change: () -> Overlay?) {
        activity.lifecycleScope.launch {
            val result = runCatching { withContext(Dispatchers.IO) { change() } }
            result.onSuccess { written ->
                if (written == null) return@onSuccess
                ThoughtsSyncScheduler.enqueueBackground(activity.applicationContext)
                AppSnackbar.make(binding.root, done, UNDO_DURATION_MS)
                    .setAction(R.string.reading_overlay_undo) {
                        activity.lifecycleScope.launch {
                            runCatching { withContext(Dispatchers.IO) { ReadingOverlays.restore(written, before, originId()) } }
                                .onFailure { showFailure(it) }
                            refresh()
                        }
                    }
                    .show()
            }.onFailure(::showFailure)
            refresh()
        }
    }

    private fun showFailure(error: Throwable) {
        android.util.Log.w(TAG, "Could not change the reading overlay", error)
        AppSnackbar.make(binding.root, activity.getString(R.string.reading_overlay_write_failed, error.message.orEmpty()),
            Snackbar.LENGTH_LONG).show()
    }

    // ---- The displayed PDF -----------------------------------------------------------------------

    /** The displayed Library PDF: its permanent document id, SHA-256 and file (the bytes that SHA-256 names). */
    private class Displayed(val documentId: String, val sha256: String, val pdf: File?) {
        val key: String get() = "$documentId\u0000$sha256\u0000${pdf?.path}"
    }

    private fun displayed(): Displayed? {
        val state = document()
        // A project read as one PDF numbers its pages across documents; an overlay marks one document's PDF.
        if (state.projectReading != null) return null
        val version = historyVersion()
        val documentId = (state.documentId ?: version?.first)?.lowercase()?.takeIf(ReviewCardFeedback::validUuid4) ?: return null
        val sha = (version?.second ?: state.annotationPdfSha256)?.lowercase()?.takeIf { it.matches(SHA256) && it != UNKNOWN_SHA256 } ?: return null
        val pdf = (state.renderUri ?: state.uri)?.takeIf { it.scheme == "file" }?.path?.let(::File)
        return Displayed(documentId, sha, pdf)
    }

    companion object {
        private const val TAG = "ThoughtsReadingOverlays"
        /** A mark's note taller than this part of the screen scrolls in its popup. */
        private const val MARK_NOTE_SCREEN_FRACTION = 0.6f
        /** Pixels of a mark note's picture decoded at most. */
        private const val MARK_NOTE_MAX_PIXELS = 6_000_000L

        /**
         * Off the main thread: the mark's note and its picture, decoded about [widthPx] wide. Fetched
         * into the phone's notes when it lacks the record or the image; a deleted note is not shown.
         */
        private fun loadMarkNote(context: Context, noteId: String, widthPx: Int): Pair<AgentNote, Bitmap> {
            val store = AgentNotes.store(context)
            val stored = store.note(noteId)?.takeIf { store.imageFile(noteId) != null }
            val note = stored ?: AgentNotes.api(context).let { api ->
                api.note(noteId).also { fetched ->
                    check(!fetched.deleted) { "The mark's note was deleted" }
                    store.saveNote(fetched, api.downloadImage(fetched))
                }
            }
            check(!note.deleted) { "The mark's note was deleted" }
            val file = checkNotNull(store.imageFile(noteId)) { "The mark's note has no picture" }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, bounds)
            check(bounds.outWidth > 0 && bounds.outHeight > 0) { "The mark's note's picture cannot be read" }
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= widthPx) sample *= 2
            sample = maxOf(sample, agentNoteSampleSize(bounds.outWidth, bounds.outHeight, MARK_NOTE_MAX_PIXELS))
            val picture = checkNotNull(BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })) {
                "The mark's note's picture cannot be read"
            }
            return note to picture
        }
        private const val UNDO_DURATION_MS = 5_000
        private const val PREFERENCES = "reading_overlays"
        private const val HIDDEN = "hidden"
        private const val MAX_HIDDEN = 1000
        private val SHA256 = Regex("[0-9a-f]{64}")
        private val UNKNOWN_SHA256 = "0".repeat(64)

        /** A mark's place is found again when its anchor changes (an agent's replacement keeps ids like m1). */
        private fun placementKey(overlay: Overlay, mark: Mark): String =
            "${overlay.id}\u0000${mark.id}\u0000${mark.pdfSha256}\u0000${mark.exact.hashCode()}\u0000${mark.regions.hashCode()}"

        fun pdfKind(kind: Kind): Int = when (kind) {
            Kind.READ -> PDFView.ReadingOverlayMark.READ
            Kind.SKIM -> PDFView.ReadingOverlayMark.SKIM
            Kind.SKIP -> PDFView.ReadingOverlayMark.SKIP
            Kind.NOTE -> PDFView.ReadingOverlayMark.NOTE
        }

        fun kindName(context: Context, kind: Kind): String = context.getString(when (kind) {
            Kind.READ -> R.string.reading_overlay_kind_read
            Kind.SKIM -> R.string.reading_overlay_kind_skim
            Kind.SKIP -> R.string.reading_overlay_kind_skip
            Kind.NOTE -> R.string.reading_overlay_kind_note
        })

        /** "19 Nov 2026, 18:30" in the phone's language and zone; the value as it is when it is not a time. */
        fun date(value: String): String = runCatching {
            DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
                .withZone(ZoneId.systemDefault()).format(Instant.parse(value))
        }.getOrDefault(value)

        /** The overlays hidden with their eye on this phone (spec §4: kept per device). */
        fun loadHidden(context: Context): Set<String> =
            context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).getStringSet(HIDDEN, emptySet()).orEmpty().toSet()

        private fun saveHidden(context: Context, hidden: Set<String>) {
            context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).edit()
                .putStringSet(HIDDEN, hidden.take(MAX_HIDDEN).toSet()).apply()
        }
    }
}
