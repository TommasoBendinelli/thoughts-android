// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.reader

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.RectF
import android.net.Uri
import android.os.Bundle
import android.os.Parcelable
import android.text.format.DateUtils
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.appcompat.widget.TooltipCompat
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.view.ViewCompat
import androidx.core.view.doOnLayout
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.gitlab.mudlej.MjPdfReader.R
import com.gitlab.mudlej.MjPdfReader.core.ui.AppSnackbar
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNote
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNoteInbox
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNoteLink
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNoteNotifier
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNoteUnseen
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNotes
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AnnotationDocument
import com.gitlab.mudlej.MjPdfReader.data.sync.ThoughtsLocalStore
import com.gitlab.mudlej.MjPdfReader.databinding.ActivityMainBinding
import com.gitlab.mudlej.MjPdfReader.databinding.PdfAgentNotesSheetBinding
import com.gitlab.mudlej.MjPdfReader.databinding.RowReaderAgentNoteBinding
import com.gitlab.mudlej.MjPdfReader.ui.agentnotes.AgentNoteActivity
import com.gitlab.mudlej.MjPdfReader.ui.agentnotes.AgentNoteViewModel
import com.gitlab.mudlej.MjPdfReader.ui.agentnotes.AnnotationCanvasView
import com.gitlab.mudlej.MjPdfReader.ui.links.EXTRA_READING_OVERLAY_ID
import com.gitlab.mudlej.MjPdfReader.ui.links.EXTRA_REMOTE_PDF_LINK
import com.gitlab.mudlej.MjPdfReader.ui.links.installedRemotePdf
import com.gitlab.mudlej.MjPdfReader.ui.links.readingOverlayDocument
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.snackbar.Snackbar
import java.io.IOException
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A row of the Agent notes sheet: a group's heading or one note. */
internal sealed class ReaderAgentNoteRow {
    abstract val key: String

    data class Heading(val textRes: Int) : ReaderAgentNoteRow() {
        override val key: String get() = "heading:$textRes"
    }

    data class Note(val row: ReaderAgentNote, val detail: String) : ReaderAgentNoteRow() {
        override val key: String get() = "note:${row.note.noteId}"
    }
}

private class ReaderAgentNotesAdapter(
    private val onNote: (AgentNote) -> Unit,
) : ListAdapter<ReaderAgentNoteRow, RecyclerView.ViewHolder>(object : DiffUtil.ItemCallback<ReaderAgentNoteRow>() {
    override fun areItemsTheSame(old: ReaderAgentNoteRow, new: ReaderAgentNoteRow) = old.key == new.key
    override fun areContentsTheSame(old: ReaderAgentNoteRow, new: ReaderAgentNoteRow) = old == new
}) {
    class NoteHolder(val row: RowReaderAgentNoteBinding) : RecyclerView.ViewHolder(row.root)
    class HeadingHolder(view: View) : RecyclerView.ViewHolder(view)

    override fun getItemViewType(position: Int): Int = if (getItem(position) is ReaderAgentNoteRow.Heading) 0 else 1

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == 0) {
            HeadingHolder(inflater.inflate(R.layout.row_reader_agent_notes_heading, parent, false).also {
                ViewCompat.setAccessibilityHeading(it, true)
            })
        } else {
            NoteHolder(RowReaderAgentNoteBinding.inflate(inflater, parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val item = getItem(position)) {
            is ReaderAgentNoteRow.Heading -> (holder.itemView as TextView).setText(item.textRes)
            is ReaderAgentNoteRow.Note -> {
                val row = (holder as NoteHolder).row
                val note = item.row.note
                row.readerAgentNoteTitle.text = note.title.ifBlank { row.root.context.getString(R.string.agent_note) }
                row.readerAgentNoteDetail.text = item.detail
                row.readerAgentNoteDetail.visibility = if (item.detail.isBlank()) View.GONE else View.VISIBLE
                row.root.setOnClickListener { onNote(note) }
            }
        }
    }
}

/**
 * The reader's Agent notes sheet, in the sheet host the Overlay tab and Comments use: the agent
 * notes about the open PDF from the phone's own store (no server call), those whose links open the
 * page on screen first ([ReaderAgentNoteSelection]). Half the screen high; its button makes it full
 * height and back, and it is not dragged.
 *
 * A row shows its note in the sheet, at the sheet's size: the title in the header with ← back to the
 * list (as Back does) and Open full screen (the note screen, to draw and reply), the message, then the
 * picture fitted to the width (one finger scrolls, two zoom). Its links ([ReaderAgentNoteLinks]): a
 * place of this PDF moves the reader above the sheet there and highlights it, an overlay of this
 * document opens the Overlay tab on it, another PDF or a web page opens as from the note screen.
 * Showing a note counts as opening it, as the note screen's does (receipt, notification, dot).
 */
internal class ReaderAgentNotesSheetController(
    private val activity: Activity,
    private val binding: ActivityMainBinding,
    private val scope: CoroutineScope,
    private val beforeShow: () -> Unit,
    /** The open PDF's document id and Library file name; null when it has none. */
    private val document: () -> ReaderAgentNotesDocument?,
    /** The 0-based page on screen; null when pages do not count (a Project read as one PDF). */
    private val currentPage: () -> Int?,
) {
    private val adapter = ReaderAgentNotesAdapter(::openNote)
    private var sheet: PdfAgentNotesSheetBinding? = null
    private var container: FrameLayout? = null
    private var behavior: BottomSheetBehavior<FrameLayout>? = null
    private var settledState = BottomSheetBehavior.STATE_HALF_EXPANDED
    private var reopenAfterLoad = false
    private var syncPosted = false
    private var loadJob: Job? = null
    /** The store's notes as read when the sheet opened; regrouped when the page changes. */
    private var notes: List<AgentNote>? = null
    private var shownPage: Int? = null
    /** The note shown in the sheet instead of the list; null while the list shows. */
    private var shownNoteId: String? = null
    /** A note shown when the reader was recreated: shown again once the sheet reopens. */
    private var restoredNoteId: String? = null
    private var noteJob: Job? = null
    /** Where the list was scrolled when a note took its place. */
    private var listState: Parcelable? = null
    private var messageExpanded = false
    private val host get() = binding.commentSheetHost

    val isShowing: Boolean get() = sheet != null

    fun show() {
        if (sheet != null) {
            load()
            return
        }
        if (activity.isFinishing || activity.isDestroyed) return
        beforeShow()
        reopenAfterLoad = false
        val content = PdfAgentNotesSheetBinding.inflate(activity.layoutInflater, host, false)
        val frame = FrameLayout(activity).apply {
            isClickable = true
            elevation = dp(8).toFloat()
            addView(content.root, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        val bottomSheet = BottomSheetBehavior<FrameLayout>().apply {
            isFitToContents = false
            isHideable = false
            // Only the explicit size button may resize the panel.
            isDraggable = false
            halfExpandedRatio = 0.5f
            skipCollapsed = false
            state = settledState
        }
        sheet = content
        container = frame
        behavior = bottomSheet
        host.visibility = View.VISIBLE
        host.addView(frame, CoordinatorLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            .apply { behavior = bottomSheet })
        content.readerAgentNotesList.layoutManager = LinearLayoutManager(activity)
        content.readerAgentNotesList.adapter = adapter
        content.readerAgentNotesClose.setOnClickListener { dismiss() }
        content.readerAgentNotesBack.setOnClickListener { showList() }
        TooltipCompat.setTooltipText(content.readerAgentNotesBack, activity.getString(R.string.reader_agent_notes_back))
        TooltipCompat.setTooltipText(content.readerAgentNotesOpenFull, activity.getString(R.string.reader_agent_notes_open_full_hint))
        content.readerAgentNotesOpenFull.setOnClickListener { shownNoteId?.let(::openFullScreen) }
        content.readerAgentNoteMessage.setOnClickListener {
            messageExpanded = !messageExpanded
            content.readerAgentNoteMessage.maxLines = if (messageExpanded) Int.MAX_VALUE else MESSAGE_LINES
        }
        content.readerAgentNoteCanvas.readOnly = true
        content.readerAgentNoteCanvas.listener = object : AnnotationCanvasView.Listener {
            override fun onDocumentChanged() = Unit
            override fun onLimitReached() = Unit
            override fun onLinkTapped(link: AgentNoteLink) = followLink(link)
        }
        content.readerAgentNotesResize.setOnClickListener {
            bottomSheet.state = if (bottomSheet.state == BottomSheetBehavior.STATE_EXPANDED) BottomSheetBehavior.STATE_HALF_EXPANDED
                else BottomSheetBehavior.STATE_EXPANDED
        }
        updateResizeButton()
        bottomSheet.addBottomSheetCallback(object : BottomSheetBehavior.BottomSheetCallback() {
            override fun onStateChanged(bottomSheet: View, newState: Int) {
                if (container !== frame) return
                if (newState in listOf(BottomSheetBehavior.STATE_COLLAPSED, BottomSheetBehavior.STATE_HALF_EXPANDED,
                        BottomSheetBehavior.STATE_EXPANDED)) {
                    settledState = newState
                    updateResizeButton()
                }
                scheduleVisibleAreaSync()
            }

            override fun onSlide(bottomSheet: View, slideOffset: Float) = scheduleVisibleAreaSync()
        })
        frame.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> scheduleVisibleAreaSync() }
        host.addOnLayoutChangeListener(hostLayoutListener)
        host.doOnLayout {
            if (container !== frame) return@doOnLayout
            configureSize()
            scheduleVisibleAreaSync()
        }
        load()
        restoredNoteId?.let { noteId ->
            restoredNoteId = null
            showNote(noteId)
        }
    }

    /** Reads the phone's notes off the main thread, then lists those of the open PDF. */
    private fun load() {
        val content = sheet ?: return
        loadJob?.cancel()
        loadJob = scope.launch {
            val stored = withContext(Dispatchers.IO) {
                runCatching { AgentNotes.store(activity).notes() }
                    .onFailure { Log.w(AgentNotes.TAG, "agent notes of the PDF not read: ${it.javaClass.simpleName}") }
                    .getOrDefault(emptyList())
            }
            if (sheet !== content) return@launch
            notes = stored
            render()
        }
    }

    private fun render() {
        val content = sheet ?: return
        val stored = notes ?: return
        val page = currentPage()
        shownPage = page
        val selected = document()?.let { ReaderAgentNoteSelection.select(stored, it, page) } ?: ReaderAgentNotes(emptyList(), emptyList())
        val rows = buildList {
            if (selected.thisPage.isNotEmpty()) {
                add(ReaderAgentNoteRow.Heading(R.string.reader_agent_notes_this_page))
                selected.thisPage.forEach { add(ReaderAgentNoteRow.Note(it, detail(it))) }
            }
            if (selected.thisDocument.isNotEmpty()) {
                add(ReaderAgentNoteRow.Heading(R.string.reader_agent_notes_this_document))
                selected.thisDocument.forEach { add(ReaderAgentNoteRow.Note(it, detail(it))) }
            }
        }
        content.readerAgentNotesMessage.visibility = if (selected.isEmpty && shownNoteId == null) View.VISIBLE else View.GONE
        adapter.submitList(rows)
    }

    private fun detail(row: ReaderAgentNote): String {
        val time = runCatching { Instant.parse(row.note.createdAt).toEpochMilli() }.getOrNull()
        val relative = time?.let {
            DateUtils.getRelativeTimeSpanString(it, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString()
        }.orEmpty()
        return ReaderAgentNoteSelection.detail(row, relative)
    }

    /** A row: its note in the sheet, in place of the list. */
    private fun openNote(note: AgentNote) = showNote(note.noteId)

    private fun showNote(noteId: String) {
        val content = sheet ?: return
        if (shownNoteId == null) listState = content.readerAgentNotesList.layoutManager?.onSaveInstanceState()
        shownNoteId = noteId
        messageExpanded = false
        val known = notes?.firstOrNull { it.noteId == noteId }
        content.readerAgentNotesList.visibility = View.GONE
        content.readerAgentNotesMessage.visibility = View.GONE
        content.readerAgentNoteView.visibility = View.VISIBLE
        content.readerAgentNotesBack.visibility = View.VISIBLE
        content.readerAgentNotesOpenFull.visibility = View.VISIBLE
        bindNoteText(content, known)
        content.readerAgentNoteCanvas.visibility = View.INVISIBLE
        content.readerAgentNoteFailed.visibility = View.GONE
        content.readerAgentNoteLoading.visibility = View.VISIBLE
        val app = activity.applicationContext
        noteJob?.cancel()
        noteJob = scope.launch {
            val loaded = withContext(Dispatchers.IO) { runCatching { loadNote(app, noteId) } }
            if (sheet !== content || shownNoteId != noteId) return@launch
            content.readerAgentNoteLoading.visibility = View.GONE
            loaded.onSuccess { (note, decoded) ->
                bindNoteText(content, note)
                val canvas = content.readerAgentNoteCanvas
                canvas.setContent(decoded.bitmap, AnnotationDocument(decoded.bitmap.width, decoded.bitmap.height,
                    decoded.sourceWidth, decoded.sourceHeight))
                // Links are fractions of the picture: they hold at any decoded size, while its shape is the note's.
                canvas.links = note.links.takeIf {
                    note.imageWidth <= 0 || note.imageHeight <= 0 || decoded.bitmap.width <= 0 ||
                        kotlin.math.abs(decoded.bitmap.height.toFloat() / decoded.bitmap.width -
                            note.imageHeight.toFloat() / note.imageWidth) < 0.01f
                }.orEmpty()
                canvas.visibility = View.VISIBLE
                markOpened(app, note)
            }.onFailure { error ->
                Log.w(AgentNotes.TAG, "agent note not shown in the sheet: ${error.javaClass.simpleName}")
                content.readerAgentNoteFailed.setText(
                    if (error is IOException) R.string.agent_note_load_failed_offline else R.string.agent_note_load_failed)
                content.readerAgentNoteFailed.visibility = View.VISIBLE
            }
        }
    }

    private fun bindNoteText(content: PdfAgentNotesSheetBinding, note: AgentNote?) {
        content.readerAgentNotesTitle.text = note?.title?.takeIf(String::isNotBlank) ?: activity.getString(R.string.agent_note)
        val message = note?.message?.trim().orEmpty()
        content.readerAgentNoteMessage.text = message
        content.readerAgentNoteMessage.maxLines = if (messageExpanded) Int.MAX_VALUE else MESSAGE_LINES
        content.readerAgentNoteMessage.visibility = if (message.isEmpty()) View.GONE else View.VISIBLE
    }

    /** ← or Back on a note: the list again, scrolled where it was. */
    private fun showList() {
        val content = sheet ?: return
        if (shownNoteId == null) return
        noteJob?.cancel()
        noteJob = null
        shownNoteId = null
        content.readerAgentNoteView.visibility = View.GONE
        content.readerAgentNotesBack.visibility = View.GONE
        content.readerAgentNotesOpenFull.visibility = View.GONE
        content.readerAgentNotesTitle.setText(R.string.agent_notes)
        content.readerAgentNotesList.visibility = View.VISIBLE
        render()
        listState?.let { state -> content.readerAgentNotesList.layoutManager?.onRestoreInstanceState(state) }
        listState = null
    }

    /** Open full screen: the note screen, to draw and reply; the reader stays under it. */
    private fun openFullScreen(noteId: String) {
        try {
            activity.startActivity(AgentNoteActivity.intent(activity, noteId))
        } catch (error: RuntimeException) {
            Log.w(AgentNotes.TAG, "agent note not opened: ${error.javaClass.simpleName}")
        }
    }

    /** A tap on a link of the note shown ([ReaderAgentNoteLinks.route]). */
    private fun followLink(link: AgentNoteLink) {
        val reader = activity as? MainActivity
        when (val route = ReaderAgentNoteLinks.route(link.href, document(), placesOnScreen = currentPage() != null)) {
            is ReaderAgentNoteLinkRoute.ThisPdf -> reader?.showAgentNoteLinkPlace(route.link)
            is ReaderAgentNoteLinkRoute.ThisDocumentOverlay -> reader?.showReadingOverlayFromAgentNote(route.overlayId)
            is ReaderAgentNoteLinkRoute.OtherPdf -> {
                val file = installedRemotePdf(ThoughtsLocalStore.currentPdfs(), route.link.filename)
                    ?: return snackbar(R.string.remote_pdf_link_unavailable)
                startReader(Uri.fromFile(file)) { putExtra(EXTRA_REMOTE_PDF_LINK, route.href) }
            }
            is ReaderAgentNoteLinkRoute.OtherDocumentOverlay -> {
                val file = readingOverlayDocument(route.link.documentId) ?: return snackbar(R.string.reading_overlay_link_document_missing)
                startReader(Uri.fromFile(file)) { putExtra(EXTRA_READING_OVERLAY_ID, route.link.overlayId) }
            }
            is ReaderAgentNoteLinkRoute.Web -> {
                // In Thoughts' own page view, at the passage; the browser only when the phone cannot show it.
                val inThoughts = com.gitlab.mudlej.MjPdfReader.ui.html.LivePageActivity.linkIntent(activity, route.url, link.label)
                try {
                    activity.startActivity(inThoughts ?: Intent(Intent.ACTION_VIEW, Uri.parse(route.url)).addCategory(Intent.CATEGORY_BROWSABLE))
                } catch (_: ActivityNotFoundException) {
                    snackbar(R.string.agent_note_link_no_app)
                }
            }
            ReaderAgentNoteLinkRoute.None -> Unit
        }
    }

    /** Another document, opened as the note screen opens a link's document. */
    private fun startReader(uri: Uri, extras: Intent.() -> Unit) {
        try {
            activity.startActivity(Intent(activity, MainActivity::class.java).apply {
                action = Intent.ACTION_VIEW
                data = uri
                extras()
            })
        } catch (error: RuntimeException) {
            Log.w(AgentNotes.TAG, "agent note link not opened: ${error.javaClass.simpleName}")
        }
    }

    private fun snackbar(text: Int) {
        AppSnackbar.make(binding.root, text, Snackbar.LENGTH_LONG).show()
    }

    /** The page on screen changed: notes that link to it move to "This page". */
    fun onPageChanged() {
        if (sheet == null || currentPage() == shownPage) return
        render()
    }

    private val hostLayoutListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
        configureSize()
        scheduleVisibleAreaSync()
    }

    private fun configureSize() {
        val current = behavior ?: return
        if (host.height <= 0) return
        val hostLocation = IntArray(2)
        val pdfLocation = IntArray(2)
        host.getLocationOnScreen(hostLocation)
        binding.pdfView.getLocationOnScreen(pdfLocation)
        val pdfTop = (pdfLocation[1] - hostLocation[1]).coerceAtLeast(0)
        val expandedOffset = minOf(pdfTop, host.height / 3)
        if (current.expandedOffset != expandedOffset) current.expandedOffset = expandedOffset
        val peekHeight = maxOf((host.height * .30f).toInt(), dp(200)).coerceAtMost((host.height * .45f).toInt())
        if (current.peekHeight != peekHeight) current.peekHeight = peekHeight
    }

    private fun updateResizeButton() {
        val button = sheet?.readerAgentNotesResize ?: return
        val expanded = settledState == BottomSheetBehavior.STATE_EXPANDED
        button.setImageResource(if (expanded) R.drawable.ic_contents_collapse else R.drawable.ic_fullscreen_grey)
        val label = activity.getString(if (expanded) R.string.contents_collapse_panel else R.string.contents_expand_panel)
        button.contentDescription = label
        TooltipCompat.setTooltipText(button, label)
    }

    private fun scheduleVisibleAreaSync() {
        val frame = container ?: return
        if (syncPosted) return
        syncPosted = true
        // CoordinatorLayout positions its child after the child's layout callback.
        frame.postOnAnimation {
            if (container === frame) {
                syncPosted = false
                syncVisibleArea()
            }
        }
    }

    private fun syncVisibleArea() {
        val frame = container ?: return
        val content = sheet ?: return
        val height = (host.height - frame.top).coerceIn(0, frame.height)
        // The list must end at the screen edge even when the sheet is only half open.
        if (height > 0 && content.root.layoutParams.height != height) {
            content.root.layoutParams = content.root.layoutParams.apply { this.height = height }
        }
        val frameLocation = IntArray(2)
        val pdfLocation = IntArray(2)
        frame.getLocationOnScreen(frameLocation)
        binding.pdfView.getLocationOnScreen(pdfLocation)
        val bottom = (frameLocation[1] - pdfLocation[1]).coerceIn(0, binding.pdfView.height)
        if (bottom > 0 && binding.pdfView.width > 0) {
            binding.pdfView.setContentViewport(RectF(0f, 0f, binding.pdfView.width.toFloat(), bottom.toFloat()))
        }
    }

    /** Back: from a note to the list, from the list away. */
    fun handleBack(): Boolean {
        if (shownNoteId != null) {
            showList()
            return true
        }
        return dismiss()
    }

    fun dismiss(): Boolean {
        val frame = container ?: return false
        loadJob?.cancel()
        loadJob = null
        noteJob?.cancel()
        noteJob = null
        notes = null
        shownPage = null
        shownNoteId = null
        listState = null
        sheet?.readerAgentNotesList?.adapter = null
        sheet = null
        container = null
        syncPosted = false
        behavior = null
        host.removeOnLayoutChangeListener(hostLayoutListener)
        host.removeView(frame)
        if (host.childCount == 0) host.visibility = View.GONE
        binding.pdfView.clearContentViewport()
        return true
    }

    fun saveState(bundle: Bundle) {
        bundle.putBoolean("reader_agent_notes_sheet_open", sheet != null || reopenAfterLoad)
        bundle.putInt("reader_agent_notes_sheet_position", settledState)
        bundle.putString("reader_agent_notes_sheet_note", shownNoteId ?: restoredNoteId)
    }

    fun restoreState(bundle: Bundle) {
        settledState = if (bundle.getInt("reader_agent_notes_sheet_position") == BottomSheetBehavior.STATE_EXPANDED) {
            BottomSheetBehavior.STATE_EXPANDED
        } else {
            BottomSheetBehavior.STATE_HALF_EXPANDED
        }
        reopenAfterLoad = bundle.getBoolean("reader_agent_notes_sheet_open")
        restoredNoteId = bundle.getString("reader_agent_notes_sheet_note")?.takeIf { reopenAfterLoad }
    }

    /** A document finished loading: the sheet reopens after a restart, or lists the new document's notes. */
    fun onDocumentLoaded() {
        when {
            reopenAfterLoad -> show()
            sheet != null -> load()
        }
    }

    private fun dp(value: Int): Int = (value * activity.resources.displayMetrics.density).toInt()

    companion object {
        /** Lines of a note's message shown until it is tapped. */
        private const val MESSAGE_LINES = 2

        /**
         * Off the main thread: the note from the phone's store with its picture, as the note screen
         * reads it; fetched by id when the record or the picture is not on the phone.
         */
        private fun loadNote(context: Context, noteId: String): Pair<AgentNote, AgentNoteViewModel.Decoded> {
            val store = AgentNotes.store(context)
            val note = store.note(noteId)?.takeIf { store.imageFile(noteId) != null } ?: AgentNotes.api(context).let { api ->
                api.note(noteId).also { store.saveNote(it, api.downloadImage(it)) }
            }
            val file = checkNotNull(store.imageFile(noteId)) { "The note has no picture" }
            return note to AgentNoteViewModel.decodeBounded(file)
        }

        /** As the note screen when it shows a note: its notification and dot go, and the server hears it was opened. */
        private fun markOpened(context: Context, note: AgentNote) {
            AgentNoteNotifier.cancel(context, note.noteId)
            AgentNoteInbox.opened(note.noteId)
            AgentNoteUnseen.opened(context, note.noteId)
            if (note.openedAt != null || note.isPhonePage) return
            AgentNotes.ioScope.launch {
                runCatching { AgentNotes.api(context).receipt(note.noteId, "opened") }
                    .onSuccess { AgentNotes.store(context).updateNote(it) }
                    .onFailure { Log.i(AgentNotes.TAG, "opened receipt failed: ${it.javaClass.simpleName}") }
            }
        }
    }
}
