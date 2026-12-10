// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.reader

import android.annotation.SuppressLint
import android.view.MotionEvent
import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.gitlab.mudlej.MjPdfReader.databinding.DialogReviewFeedbackBinding

/**
 * A feedback editor while its comment is typed (with the keyboard up the editor was cut under its
 * title): it keeps the kinds, the comment (at most [TYPING_LINES] lines, so both fit over the keyboard) and Done,
 * and leaves out the rest (the quote or sentence, the star, Resolve, the pictures, the dates and the actions) until
 * the keyboard goes. A long comment scrolls inside its field with a bar, as in WhatsApp, and the field, not the
 * editor, takes the finger then.
 */
@SuppressLint("ClickableViewAccessibility")
internal fun compactFeedbackEditorWhileTyping(editor: DialogReviewFeedbackBinding) {
    val extras = listOf(
        editor.reviewFeedbackQuote, editor.reviewFeedbackSharedFrom, editor.reviewFeedbackStar.root,
        editor.reviewFeedbackResolve, editor.reviewFeedbackPictures.root, editor.reviewFeedbackDates, editor.reviewFeedbackActions,
    )
    val hidden = HashMap<View, Int>()
    val field = editor.reviewFeedbackComment
    val lines = field.maxLines
    var typing = false
    val root = editor.root
    root.viewTreeObserver.addOnGlobalLayoutListener {
        val keyboard = ViewCompat.getRootWindowInsets(root)?.isVisible(WindowInsetsCompat.Type.ime()) == true
        if (keyboard == typing) return@addOnGlobalLayoutListener
        typing = keyboard
        if (keyboard) {
            extras.filter { it.visibility != View.GONE }.forEach { view ->
                hidden[view] = view.visibility
                view.visibility = View.GONE
            }
            field.maxLines = TYPING_LINES
            // Then the field gets the room left over the keyboard, so the kinds stay in view over it (the editor
            // had scrolled to the field while it was taller), and the editor goes back to its top.
            root.post {
                val scroller = root.parent as? View ?: return@post
                val room = scroller.height - (root.height - field.height)
                // Whole lines only, at least two: no line cut in half at the field's foot.
                val fit = (room - field.compoundPaddingTop - field.compoundPaddingBottom) / field.lineHeight.coerceAtLeast(1)
                if (fit < TYPING_LINES) field.maxLines = fit.coerceAtLeast(2)
                root.post { scroller.scrollTo(0, 0) }
            }
        } else {
            hidden.forEach { (view, visibility) -> view.visibility = visibility }
            hidden.clear()
            field.maxLines = lines
        }
    }
    field.setOnTouchListener { view, event ->
        val scrolls = view.canScrollVertically(1) || view.canScrollVertically(-1)
        if (scrolls) {
            val ends = event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL
            view.parent.requestDisallowInterceptTouchEvent(!ends)
        }
        false
    }
}

/** The comment's lines while the keyboard is up; more scroll inside the field. */
private const val TYPING_LINES = 4
