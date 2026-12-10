// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.reader

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.Toast
import androidx.appcompat.widget.PopupMenu
import androidx.appcompat.widget.TooltipCompat
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.doOnLayout
import androidx.core.widget.doAfterTextChanged
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.github.barteksc.pdfviewer.PDFView
import com.gitlab.mudlej.MjPdfReader.R
import com.gitlab.mudlej.MjPdfReader.data.review.ReadingOverlays.Kind
import com.gitlab.mudlej.MjPdfReader.databinding.ActivityMainBinding
import com.gitlab.mudlej.MjPdfReader.databinding.PdfReadingOverlaysSheetBinding
import com.gitlab.mudlej.MjPdfReader.databinding.RowReadingOverlayHeaderBinding
import com.gitlab.mudlej.MjPdfReader.databinding.RowReadingOverlayMarkBinding
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.color.MaterialColors

/** A row of the Overlay tab: an overlay's head, one of its marks, or the "Not in this version" heading. */
internal sealed class ReadingOverlayRow {
    abstract val key: String

    data class Head(val entry: ReadingOverlayEntry) : ReadingOverlayRow() {
        override val key: String get() = "head:${entry.overlay.id}"
    }

    data class MarkRow(val overlayId: String, val placed: ReadingOverlayPlacedMark, val overlayShown: Boolean) : ReadingOverlayRow() {
        override val key: String get() = "mark:$overlayId:${placed.mark.id}"
    }

    data class Heading(val overlayId: String, val textRes: Int) : ReadingOverlayRow() {
        override val key: String get() = "heading:$overlayId:$textRes"
    }
}

/**
 * The rows of the Overlay tab (reading-overlays.md §4): each overlay, newest first, with its title,
 * agent, date, eye and menu, its summary, then its marks in page order and last, under "Not in this
 * version", those the PDF on screen lacks.
 */
internal fun readingOverlayRows(entries: List<ReadingOverlayEntry>): List<ReadingOverlayRow> = entries.flatMap { entry ->
    val rows = mutableListOf<ReadingOverlayRow>(ReadingOverlayRow.Head(entry))
    if (!entry.placed) {
        rows += ReadingOverlayRow.Heading(entry.overlay.id, R.string.reading_overlays_loading)
        return@flatMap rows
    }
    var missingHeading = false
    entry.marks.forEach { placed ->
        if (!placed.inThisVersion && !missingHeading) {
            missingHeading = true
            rows += ReadingOverlayRow.Heading(entry.overlay.id, R.string.reading_overlays_not_in_version)
        }
        rows += ReadingOverlayRow.MarkRow(entry.overlay.id, placed, entry.shown)
    }
    rows
}

private class ReadingOverlaysAdapter(
    private val onEye: (String, Boolean) -> Unit,
    private val onMenu: (View, ReadingOverlayEntry) -> Unit,
    private val onMark: (String, ReadingOverlayPlacedMark) -> Unit,
    /** A long press on a mark's row: its menu, with Delete Mark. */
    private val onMarkMenu: (View, String, ReadingOverlayPlacedMark) -> Unit,
) : ListAdapter<ReadingOverlayRow, RecyclerView.ViewHolder>(object : DiffUtil.ItemCallback<ReadingOverlayRow>() {
    override fun areItemsTheSame(old: ReadingOverlayRow, new: ReadingOverlayRow) = old.key == new.key
    override fun areContentsTheSame(old: ReadingOverlayRow, new: ReadingOverlayRow) = old == new
}) {
    class HeadHolder(val row: RowReadingOverlayHeaderBinding) : RecyclerView.ViewHolder(row.root)
    class MarkHolder(val row: RowReadingOverlayMarkBinding) : RecyclerView.ViewHolder(row.root)
    class HeadingHolder(view: View) : RecyclerView.ViewHolder(view)

    override fun getItemViewType(position: Int): Int = when (getItem(position)) {
        is ReadingOverlayRow.Head -> 0
        is ReadingOverlayRow.MarkRow -> 1
        is ReadingOverlayRow.Heading -> 2
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            0 -> HeadHolder(RowReadingOverlayHeaderBinding.inflate(inflater, parent, false))
            1 -> MarkHolder(RowReadingOverlayMarkBinding.inflate(inflater, parent, false))
            else -> HeadingHolder(inflater.inflate(R.layout.row_reading_overlay_heading, parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val item = getItem(position)) {
            is ReadingOverlayRow.Head -> bindHead(holder as HeadHolder, item.entry)
            is ReadingOverlayRow.MarkRow -> bindMark(holder as MarkHolder, item)
            is ReadingOverlayRow.Heading -> (holder.itemView as android.widget.TextView).setText(item.textRes)
        }
    }

    private fun bindHead(holder: HeadHolder, entry: ReadingOverlayEntry) {
        val context = holder.row.root.context
        val overlay = entry.overlay
        holder.row.readingOverlayTitle.text = overlay.title
        holder.row.readingOverlayTitle.alpha = if (entry.shown) 1f else HIDDEN_ALPHA
        val label = overlay.authorLabel
        val date = ReadingOverlayController.date(overlay.createdAt)
        holder.row.readingOverlayByline.text = if (label.isEmpty()) date else context.getString(R.string.reading_overlay_byline, label, date)
        holder.row.readingOverlaySummary.text = overlay.summary.trim()
        holder.row.readingOverlaySummary.visibility = if (overlay.summary.isBlank()) View.GONE else View.VISIBLE
        holder.row.readingOverlayEye.setImageResource(if (entry.shown) R.drawable.ic_visibility else R.drawable.ic_visibility_off)
        val eyeLabel = context.getString(if (entry.shown) R.string.reading_overlay_shown else R.string.reading_overlay_hidden)
        holder.row.readingOverlayEye.contentDescription = eyeLabel
        TooltipCompat.setTooltipText(holder.row.readingOverlayEye, eyeLabel)
        holder.row.readingOverlayEye.setOnClickListener { onEye(overlay.id, !entry.shown) }
        holder.row.readingOverlayMenu.setOnClickListener { onMenu(it, entry) }
    }

    private fun bindMark(holder: MarkHolder, item: ReadingOverlayRow.MarkRow) {
        val context = holder.row.root.context
        val mark = item.placed.mark
        holder.row.readingOverlayMarkQuote.text = context.getString(R.string.reading_overlay_quote, mark.quoteStart())
        holder.row.readingOverlayMarkComment.text = mark.comment.trim()
        holder.row.readingOverlayMarkComment.visibility = if (mark.comment.isBlank()) View.GONE else View.VISIBLE
        // The kind's colour as the page shows it: a wash, or the line under a note.
        val density = context.resources.displayMetrics.density
        holder.row.readingOverlayMarkColour.background = GradientDrawable().apply {
            setColor(PDFView.readingOverlayKindColour(ReadingOverlayController.pdfKind(mark.kind)))
            cornerRadius = 2f * density
        }
        holder.row.readingOverlayMarkColour.layoutParams = holder.row.readingOverlayMarkColour.layoutParams.apply {
            height = ((if (mark.kind == Kind.NOTE) 3f else 12f) * density).toInt()
        }
        (holder.row.readingOverlayMarkColour.layoutParams as? ViewGroup.MarginLayoutParams)?.topMargin =
            ((if (mark.kind == Kind.NOTE) 10f else 4f) * density).toInt()
        val found = item.placed.inThisVersion
        holder.row.readingOverlayMarkQuote.alpha = if (found) 1f else HIDDEN_ALPHA
        holder.row.root.alpha = if (item.overlayShown) 1f else 0.75f
        holder.row.root.contentDescription = listOf(ReadingOverlayController.kindName(context, mark.kind),
            holder.row.readingOverlayMarkQuote.text, mark.comment).filter { it.isNotBlank() }.joinToString(". ")
        holder.row.root.setOnClickListener { onMark(item.overlayId, item.placed) }
        holder.row.root.setOnLongClickListener { view ->
            onMarkMenu(view, item.overlayId, item.placed)
            true
        }
        // TalkBack names the long press after what it offers.
        ViewCompat.replaceAccessibilityAction(holder.row.root, AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_LONG_CLICK,
            context.getString(R.string.reading_overlay_delete_mark), null)
    }

    companion object {
        private const val HIDDEN_ALPHA = 0.55f
    }
}

/**
 * The Overlay tab of the reader (reading-overlays.md §4), in the sheet host the other lists use:
 * the open document's overlays from [overlays]. A mark's row scrolls to it and flashes it, a long
 * press on it offers Delete Mark; the eye shows or hides an overlay on this phone; the menu has Open
 * Conversation and Delete Overlay.
 */
internal class ReadingOverlaysSheetController(
    private val activity: Activity,
    private val binding: ActivityMainBinding,
    private val beforeShow: () -> Unit,
    private val overlays: () -> ReadingOverlayController?,
    /** The document Copy request names; null when an agent cannot mark it. */
    private val requestDocument: () -> ReadingOverlayRequestDocument? = { null },
) {
    private val adapter = ReadingOverlaysAdapter(::onEye, ::onMenu, ::onMark, ::onMarkMenu)
    private var sheet: PdfReadingOverlaysSheetBinding? = null
    private var container: FrameLayout? = null
    private var behavior: BottomSheetBehavior<FrameLayout>? = null
    private var settledState = BottomSheetBehavior.STATE_HALF_EXPANDED
    private var reopenAfterLoad = false
    private var syncPosted = false
    /** What the user wrote into the request's box, kept while the tab is closed, and the document it was written on. */
    private var requirement = ""
    private var requirementDocument: Pair<String, String>? = null
    private val host get() = binding.commentSheetHost

    val isShowing: Boolean get() = sheet != null

    /** Opens the tab; with [overlayId] (an overlay= link or a tap on a mark popup's byline) on that overlay. */
    fun show(overlayId: String? = null) {
        val controller = overlays() ?: return
        if (overlayId != null) controller.revealed = overlayId
        controller.onTabOpened()
        if (sheet != null) {
            render()
            return
        }
        if (activity.isFinishing || activity.isDestroyed) return
        beforeShow()
        reopenAfterLoad = false
        val content = PdfReadingOverlaysSheetBinding.inflate(activity.layoutInflater, host, false)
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
        content.readingOverlaysList.layoutManager = LinearLayoutManager(activity)
        content.readingOverlaysList.adapter = adapter
        content.readingOverlaysClose.setOnClickListener { dismiss() }
        bindRequirement(content)
        bindRequest(content)
        content.readingOverlaysResize.setOnClickListener {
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
        controller.onChanged = ::render
        render()
    }

    /** The list as the controller has it now; scrolls once to an overlay a link asked for. */
    private fun render() {
        val content = sheet ?: return
        val controller = overlays() ?: return
        val entries = controller.entries()
        val shown = controller.shownCount()
        content.readingOverlaysTitle.text = if (shown > 0) activity.getString(R.string.reading_overlays_title_shown, shown)
            else activity.getString(R.string.reading_overlays_title)
        val waiting = controller.waitingForRequested
        content.readingOverlaysWaiting.visibility = if (waiting) View.VISIBLE else View.GONE
        content.readingOverlaysMessage.visibility = if (entries.isEmpty() && !waiting) View.VISIBLE else View.GONE
        val rows = readingOverlayRows(entries)
        val target = controller.revealed?.takeIf { id -> entries.any { it.overlay.id == id } }
        adapter.submitList(rows) {
            if (target == null || sheet !== content) return@submitList
            controller.revealed = null
            val index = rows.indexOfFirst { it is ReadingOverlayRow.Head && it.entry.overlay.id == target }
            if (index >= 0) (content.readingOverlaysList.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(index, 0)
        }
    }

    private val preferences get() = activity.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

    /** The kind of request picked last (remembered on this phone). */
    private fun requestKind(): ReadingOverlayRequests.Kind = ReadingOverlayRequests.fromKey(preferences.getString(REQUEST_KIND, null))

    /** The box under the request row, with what was written on this document before (another document's text goes). */
    private fun bindRequirement(content: PdfReadingOverlaysSheetBinding) {
        val document = requestDocument()?.let { it.filename to it.documentId }
        if (document != requirementDocument) {
            if (requirementDocument != null) requirement = ""
            requirementDocument = document
        }
        content.readingOverlaysRequestRequirement.setText(requirement)
        content.readingOverlaysRequestRequirement.doAfterTextChanged { requirement = it?.toString().orEmpty() }
    }

    /** The request row: the kind it is for (a drop-down of four) and Copy request; the box's hint follows the kind. */
    private fun bindRequest(content: PdfReadingOverlaysSheetBinding) {
        val kind = requestKind()
        val label = activity.getString(kind.label)
        content.readingOverlaysRequestRequirement.setHint(
            if (kind == ReadingOverlayRequests.Kind.QUESTION) R.string.reading_overlay_request_question_placeholder
            else R.string.reading_overlay_request_requirement_placeholder,
        )
        content.readingOverlaysRequestKind.text = label
        content.readingOverlaysRequestKind.contentDescription = activity.getString(R.string.reading_overlay_request_kind_title) + ": " + label
        TooltipCompat.setTooltipText(content.readingOverlaysRequestKind, activity.getString(kind.description))
        content.readingOverlaysRequestKind.setOnClickListener { anchor ->
            PopupMenu(activity, anchor).apply {
                ReadingOverlayRequests.Kind.entries.forEachIndexed { index, option ->
                    menu.add(0, index, index, activity.getString(option.label)).isChecked = option == requestKind()
                }
                menu.setGroupCheckable(0, true, true)
                setOnMenuItemClickListener { item ->
                    val chosen = ReadingOverlayRequests.Kind.entries.getOrNull(item.itemId) ?: return@setOnMenuItemClickListener false
                    preferences.edit().putString(REQUEST_KIND, chosen.key).apply()
                    sheet?.let(::bindRequest)
                    true
                }
            }.show()
        }
        content.readingOverlaysRequestCopy.setOnClickListener { copyRequest() }
    }

    /** Puts the request of the kind picked, for the open document, with what the box says, on the clipboard. */
    private fun copyRequest() {
        val text = requestDocument()?.let { ReadingOverlayRequests.text(requestKind(), it, requirement) }
        if (text == null) {
            Toast.makeText(activity, R.string.reading_overlay_request_unavailable, Toast.LENGTH_LONG).show()
            return
        }
        activity.getSystemService(ClipboardManager::class.java)
            .setPrimaryClip(ClipData.newPlainText(activity.getString(R.string.reading_overlay_request_copy), text))
        Toast.makeText(activity, R.string.reading_overlay_request_copied, Toast.LENGTH_LONG).show()
    }

    private fun onEye(overlayId: String, shown: Boolean) {
        overlays()?.setShown(overlayId, shown)
        render()
    }

    private fun onMenu(anchor: View, entry: ReadingOverlayEntry) {
        val controller = overlays() ?: return
        val menu = PopupMenu(activity, anchor)
        if (entry.overlay.conversationUrl.isNotEmpty()) {
            menu.menu.add(0, MENU_CONVERSATION, 0, R.string.reading_overlay_open_conversation)
        }
        menu.menu.add(0, MENU_DELETE, 1, R.string.reading_overlay_delete)
        menu.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                MENU_CONVERSATION -> controller.openConversation(entry.overlay)
                MENU_DELETE -> controller.deleteOverlay(entry.overlay.id)
            }
            true
        }
        menu.show()
    }

    private fun onMark(overlayId: String, placed: ReadingOverlayPlacedMark) {
        val controller = overlays() ?: return
        if (!placed.inThisVersion) {
            Toast.makeText(activity, R.string.reading_overlays_not_in_version_hint, Toast.LENGTH_SHORT).show()
            return
        }
        syncVisibleArea()
        // Focus after the bottom sheet has established the unobscured PDF viewport.
        sheet?.root?.post { controller.focusMark(overlayId, placed.mark.id) }
    }

    /** A long press on a mark's row (spec §4, "Asking about a mark"): Delete Mark, at once with Undo. */
    private fun onMarkMenu(anchor: View, overlayId: String, placed: ReadingOverlayPlacedMark) {
        val controller = overlays() ?: return
        val menu = PopupMenu(activity, anchor)
        menu.menu.add(0, MENU_DELETE_MARK, 0, R.string.reading_overlay_delete_mark)
        menu.setOnMenuItemClickListener { item ->
            if (item.itemId == MENU_DELETE_MARK) controller.deleteMark(overlayId, placed.mark.id)
            true
        }
        menu.show()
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
        val button = sheet?.readingOverlaysResize ?: return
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

    fun handleBack(): Boolean = dismiss()

    fun dismiss(): Boolean {
        val frame = container ?: return false
        // Closed while writing into the box: the keyboard goes with it.
        sheet?.readingOverlaysRequestRequirement?.takeIf { it.hasFocus() }?.let { box ->
            activity.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(box.windowToken, 0)
        }
        overlays()?.let { if (it.onChanged != null) it.onChanged = null }
        sheet?.readingOverlaysList?.adapter = null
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
        bundle.putBoolean("reading_overlays_sheet_open", sheet != null || reopenAfterLoad)
        bundle.putInt("reading_overlays_sheet_position", settledState)
        bundle.putString("reading_overlays_request_requirement", requirement)
    }

    fun restoreState(bundle: Bundle) {
        settledState = if (bundle.getInt("reading_overlays_sheet_position") == BottomSheetBehavior.STATE_EXPANDED) {
            BottomSheetBehavior.STATE_EXPANDED
        } else {
            BottomSheetBehavior.STATE_HALF_EXPANDED
        }
        reopenAfterLoad = bundle.getBoolean("reading_overlays_sheet_open")
        requirement = bundle.getString("reading_overlays_request_requirement").orEmpty()
        requirementDocument = null
    }

    fun onDocumentLoaded() {
        if (reopenAfterLoad) show()
    }

    private fun dp(value: Int): Int = (value * activity.resources.displayMetrics.density).toInt()

    companion object {
        private const val MENU_CONVERSATION = 1
        private const val MENU_DELETE = 2
        private const val MENU_DELETE_MARK = 3
        // The reading overlays' preferences on this phone (ReadingOverlayController keeps hidden overlays there).
        private const val PREFERENCES = "reading_overlays"
        private const val REQUEST_KIND = "request_kind"
    }
}
