// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.reader

import android.view.View
import androidx.appcompat.widget.TooltipCompat
import com.gitlab.mudlej.MjPdfReader.R
import com.gitlab.mudlej.MjPdfReader.data.review.DocumentFeedback
import com.gitlab.mudlej.MjPdfReader.data.review.ReviewCardFeedback.Kind
import com.google.android.material.button.MaterialButton

/**
 * The star of document feedback in its editor and windows (layout `view_feedback_star`): an outline
 * star (☆) when off, a filled one (★) when on, "Use for the Mental Model", the page an agent writes
 * about what the user knows from starred feedback alone ([DocumentFeedback.canStar]). A tap only
 * turns the button on or off: the window saves it with the rest when it closes. New feedback starts
 * without a star; a comment (kind other) never shows one.
 */
internal class FeedbackStar(private val button: MaterialButton, starred: Boolean) {
    init {
        TooltipCompat.setTooltipText(button, button.context.getString(R.string.feedback_star_description))
        button.isChecked = starred
        showIcon()
        button.addOnCheckedChangeListener { _, _ -> showIcon() }
        button.setOnClickListener { touched = true }
    }

    /** The person tapped the star: [follow] leaves it as they set it. */
    private var touched = false

    /**
     * New Like or Dislike feedback: the star is on for a like, off for a dislike, until the person taps it.
     */
    fun follow(liked: Boolean) {
        if (!touched) button.isChecked = liked
    }

    /** Whether the star is on, as the button shows it (also while hidden for a comment). */
    val starred: Boolean get() = button.isChecked

    /** Whether feedback of [kind] is saved starred: the star is on and [kind] is no comment. */
    fun starredFor(kind: Kind?): Boolean = starred && DocumentFeedback.canStar(kind)

    /** Shows the star for feedback of [kind], hides it for a comment. */
    fun showFor(kind: Kind?) {
        button.visibility = if (DocumentFeedback.canStar(kind)) View.VISIBLE else View.GONE
    }

    private fun showIcon() {
        button.setIconResource(if (button.isChecked) R.drawable.ic_feedback_star else R.drawable.ic_feedback_star_outline)
    }
}
