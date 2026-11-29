// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.html

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.view.ActionMode
import android.view.Gravity
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.PopupWindow
import androidx.annotation.ColorRes
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.appcompat.widget.TooltipCompat
import androidx.core.content.ContextCompat
import androidx.core.view.MenuItemCompat
import com.gitlab.mudlej.MjPdfReader.R
import com.gitlab.mudlej.MjPdfReader.data.html.LivePageFeedback
import com.gitlab.mudlej.MjPdfReader.databinding.ItemPageSelectionActionBinding
import com.gitlab.mudlej.MjPdfReader.databinding.ViewPageSelectionBarBinding
import com.google.android.material.button.MaterialButton

/*
 * A selection in an HTML page (a folder's embedded page, a live page, the HTML view of a PDF) shows
 * the reader's actions as a selection in a PDF does: a row of icon buttons next to the selection
 * (Feedback, Question, Comment, Copy, and More for the rest), not Android's floating text
 * toolbar, which has room for about three words and hides the rest, Copy included, behind ⋮.
 */

/** The group of the actions More shows ([addSelectionAction] with `more`). */
internal const val SELECTION_GROUP_MORE = 1

/**
 * Adds an action of a page's selection bar: [title] (its tooltip and what accessibility reads), its
 * [icon] tinted [tint] (the icon's own colour, the PDF's, when null), and under More when [more].
 */
internal fun Menu.addSelectionAction(
    context: Context,
    id: Int,
    order: Int,
    @StringRes title: Int,
    @DrawableRes icon: Int,
    @ColorRes tint: Int? = null,
    more: Boolean = false,
    /** The icon keeps its own colours (Feedback's green and red thumbs): marked by the tint mode DST, which draws no tint. */
    ownColours: Boolean = false,
): MenuItem = add(if (more) SELECTION_GROUP_MORE else Menu.NONE, id, order, title).also { item ->
    item.setIcon(icon)
    tint?.let { MenuItemCompat.setIconTintList(item, ContextCompat.getColorStateList(context, it)) }
    if (ownColours) MenuItemCompat.setIconTintMode(item, android.graphics.PorterDuff.Mode.DST)
    item.setShowAsAction(if (more) MenuItem.SHOW_AS_ACTION_NEVER else MenuItem.SHOW_AS_ACTION_IF_ROOM)
}

/** One action as the bar shows it (read from its menu item while the menu still holds it). */
internal data class PageSelectionAction(
    val item: MenuItem,
    val title: CharSequence,
    val icon: Drawable?,
    val tint: ColorStateList?,
    val more: Boolean,
    val ownColours: Boolean = false,
) {
    companion object {
        fun of(item: MenuItem) = PageSelectionAction(item, item.title ?: "", item.icon,
            MenuItemCompat.getIconTintList(item), item.groupId == SELECTION_GROUP_MORE,
            MenuItemCompat.getIconTintMode(item) == android.graphics.PorterDuff.Mode.DST)
    }
}

/**
 * The WebView's own text selection action mode with the reader's actions in [PageSelectionBar]:
 * for a selection of the page's text the WebView's menu is emptied (Android then shows no toolbar)
 * and the bar shows the actions [populate] adds, at the selection; an editable field or an insertion
 * point (its menu has Cut or Paste) keeps the WebView's toolbar. A tap on an action is [onItem]'s
 * (true when it handled it; it finishes the mode once it has what it needs from the selection).
 */
internal class PageSelectionCallback(
    private val host: View,
    private val original: ActionMode.Callback,
    private val populate: (Menu) -> Unit,
    private val onItem: (ActionMode, MenuItem) -> Boolean,
) : ActionMode.Callback2() {
    /** Whether the bar shows the reader's actions now (decided again whenever the WebView rebuilds its menu). */
    var replaced = false
        private set
    private var mode: ActionMode? = null
    private val bar = PageSelectionBar(host) { item -> mode?.let { onItem(it, item) } }

    /** Tests: whether the bar is on screen, and its views. */
    val barShowing: Boolean get() = bar.isShowing
    val barContent: View get() = bar.content

    private fun choose(items: Menu) {
        val present = (0 until items.size()).map { items.getItem(it).let { item -> item.itemId to item.title } }
        replaced = !LivePageFeedback.keepsPlatformMenu(present, EDIT_IDS,
            setOf(host.context.getString(android.R.string.cut), host.context.getString(android.R.string.paste)))
        if (!replaced) {
            bar.dismiss()
            return
        }
        items.clear()
        populate(items)
        bar.actions = (0 until items.size()).map(items::getItem).filter { it.isVisible }.map(PageSelectionAction::of)
        items.clear()
    }

    override fun onCreateActionMode(mode: ActionMode, items: Menu): Boolean {
        this.mode = mode
        bar.reset()
        val shown = original.onCreateActionMode(mode, items)
        choose(items)
        return shown || replaced
    }

    override fun onPrepareActionMode(mode: ActionMode, items: Menu): Boolean {
        original.onPrepareActionMode(mode, items)
        choose(items)
        return true
    }

    override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean =
        if (replaced && onItem(mode, item)) true else original.onActionItemClicked(mode, item)

    override fun onDestroyActionMode(mode: ActionMode) {
        bar.dismiss()
        if (this.mode === mode) this.mode = null
        original.onDestroyActionMode(mode)
    }

    override fun onGetContentRect(mode: ActionMode, view: View, outRect: Rect) {
        if (original is ActionMode.Callback2) original.onGetContentRect(mode, view, outRect)
        else super.onGetContentRect(mode, view, outRect)
        if (replaced && this.mode === mode) bar.place(outRect)
    }

    /** A finger on the page: the bar steps aside until it is lifted, as Android's toolbar does. */
    fun onHostTouch(event: MotionEvent) {
        if (mode != null) bar.onHostTouch(event)
    }

    /** The page scrolled: the bar comes back at the selection's new place. */
    fun onHostScrolled() = bar.hideUntilPlaced()

    companion object {
        /** Cut and Paste: their menu is an editable field's or an insertion point's, kept as it is. */
        val EDIT_IDS = setOf(android.R.id.cut, android.R.id.paste, android.R.id.pasteAsPlainText)
    }
}

/**
 * The bar: a window of its own over the page that never takes focus (the page keeps its selection),
 * the PDF selection card's 40 dp icon buttons in one row, More's below it once More is tapped. It
 * sits above the selection, below it (past the handles) when there is no room above, inside the page.
 */
internal class PageSelectionBar(private val host: View, private val clicked: (MenuItem) -> Unit) {
    private val context: Context = host.context
    private val density = context.resources.displayMetrics.density
    private val binding = ViewPageSelectionBarBinding.inflate(LayoutInflater.from(context))
    private val popup = PopupWindow(binding.root, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, false).apply {
        isTouchable = true
        isOutsideTouchable = false
        setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        inputMethodMode = PopupWindow.INPUT_METHOD_NOT_NEEDED
    }
    private var expanded = false
    private var touching = false
    private var lastRect: Rect? = null

    var actions: List<PageSelectionAction> = emptyList()
        set(value) {
            val changed = value.map { it.item.itemId to it.title.toString() } != field.map { it.item.itemId to it.title.toString() }
            field = value
            if (changed) rebuild()
        }

    val isShowing: Boolean get() = popup.isShowing
    val content: View get() = binding.root

    /** A new selection starts with one row. */
    fun reset() {
        expanded = false
        binding.pageSelectionMoreRow.visibility = View.GONE
    }

    private fun rebuild() {
        val primary = binding.pageSelectionPrimaryRow
        val more = binding.pageSelectionMoreRow
        primary.removeAllViews()
        more.removeAllViews()
        val (under, first) = actions.partition(PageSelectionAction::more)
        first.forEach { primary.addView(button(primary, it.title, it.icon, it.tint, it.ownColours) { clicked(it.item) }) }
        if (under.isNotEmpty()) {
            primary.addView(button(primary, context.getString(R.string.text_selection_more_actions),
                ContextCompat.getDrawable(context, R.drawable.ic_more_horizontal), null, false) {
                expanded = !expanded
                more.visibility = if (expanded) View.VISIBLE else View.GONE
                lastRect?.let(::place)
            })
            under.forEach { more.addView(button(more, it.title, it.icon, it.tint, it.ownColours) { clicked(it.item) }) }
        }
        more.visibility = if (expanded && under.isNotEmpty()) View.VISIBLE else View.GONE
    }

    private fun button(row: LinearLayout, title: CharSequence, icon: Drawable?, tint: ColorStateList?, ownColours: Boolean,
                       click: () -> Unit): MaterialButton =
        ItemPageSelectionActionBinding.inflate(LayoutInflater.from(context), row, false).root.apply {
            this.icon = icon?.constantState?.newDrawable()?.mutate() ?: icon
            if (ownColours) iconTint = null else tint?.let { iconTint = it }
            contentDescription = title
            TooltipCompat.setTooltipText(this, title)
            setOnClickListener { click() }
        }

    /** Shows the bar at the selection [rect] (in the page view's coordinates), or moves it there. */
    fun place(rect: Rect) {
        lastRect = Rect(rect)
        if (touching || actions.isEmpty() || !host.isAttachedToWindow || host.windowToken == null) return
        val content = binding.root
        content.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        val origin = IntArray(2).also(host::getLocationInWindow)
        val (x, y) = selectionBarPosition(
            barWidth = content.measuredWidth, barHeight = content.measuredHeight,
            pageLeft = origin[0], pageTop = origin[1], pageWidth = host.width, pageHeight = host.height,
            selectionTop = rect.top, selectionBottom = rect.bottom, selectionCenterX = rect.centerX(),
            handles = (HANDLE_DP * density).toInt(),
        )
        runCatching {
            if (popup.isShowing) popup.update(x, y, -1, -1)
            else popup.showAtLocation(host, Gravity.NO_GRAVITY, x, y)
        }
    }

    fun onHostTouch(event: MotionEvent) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touching = true
                popup.dismiss()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                touching = false
                // A tap that clears the selection ends the mode first; a drag of a handle or a scroll
                // moves the selection, and the next place() follows it.
                host.postDelayed({ if (!touching && !popup.isShowing) lastRect?.let(::place) }, SHOW_AFTER_TOUCH_MS)
            }
        }
    }

    fun hideUntilPlaced() {
        if (popup.isShowing) popup.dismiss()
    }

    fun dismiss() {
        lastRect = null
        touching = false
        popup.dismiss()
    }

    private companion object {
        /** Room below the selection for its handles. */
        const val HANDLE_DP = 32
        const val SHOW_AFTER_TOUCH_MS = 250L
    }
}

/**
 * Where the bar ([barWidth] × [barHeight], window pixels) goes for a selection in the page view
 * ([selectionTop], [selectionBottom], [selectionCenterX] in its own coordinates) at [pageLeft],
 * [pageTop] in the window: centred on the selection above it; below it, past its [handles], when
 * there is no room above; inside the page either way.
 */
internal fun selectionBarPosition(
    barWidth: Int, barHeight: Int,
    pageLeft: Int, pageTop: Int, pageWidth: Int, pageHeight: Int,
    selectionTop: Int, selectionBottom: Int, selectionCenterX: Int, handles: Int,
): Pair<Int, Int> {
    val pageBottom = pageTop + pageHeight
    var y = pageTop + selectionTop - barHeight
    if (y < pageTop) y = pageTop + selectionBottom + handles
    if (y + barHeight > pageBottom) y = pageBottom - barHeight
    y = y.coerceAtLeast(pageTop)
    val x = (pageLeft + selectionCenterX - barWidth / 2).coerceIn(pageLeft, (pageLeft + pageWidth - barWidth).coerceAtLeast(pageLeft))
    return x to y
}
