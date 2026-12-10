// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.reader

import android.content.Context
import android.graphics.Typeface
import android.util.TypedValue
import android.view.LayoutInflater
import android.text.InputType
import android.view.Gravity
import android.view.Menu
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.widget.PopupMenu
import androidx.appcompat.widget.TooltipCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.core.widget.doAfterTextChanged
import com.gitlab.mudlej.MjPdfReader.R
import com.gitlab.mudlej.MjPdfReader.data.review.ReviewAgentPrediction
import com.gitlab.mudlej.MjPdfReader.data.review.ReviewAnswerPhases
import com.gitlab.mudlej.MjPdfReader.data.review.ReviewGroupNotes
import com.gitlab.mudlej.MjPdfReader.data.review.ReviewTagGroups
import com.gitlab.mudlej.MjPdfReader.data.review.ReviewTagMerges
import com.gitlab.mudlej.MjPdfReader.data.review.ReviewTagScales
import com.gitlab.mudlej.MjPdfReader.databinding.ActivityMainBinding
import com.gitlab.mudlej.MjPdfReader.databinding.ItemReviewBeforeScaleBinding
import com.google.android.material.color.MaterialColors
import com.google.android.material.slider.Slider

/** Where the agent's recall prediction for a card is: asked, arrived, or not to be had. */
internal sealed interface ReviewRecallPredictionState {
    data object Pending : ReviewRecallPredictionState
    data class Ready(val prediction: ReviewAgentPrediction) : ReviewRecallPredictionState
    data object Failed : ReviewRecallPredictionState
}

/**
 * The line the agent's prediction shows once the answer is shown: "Agent predicted: Partly recalled —
 * <reason>", "Agent: predicting…" while it is asked; null (nothing) when it failed or was never asked.
 */
internal fun reviewRecallPredictionText(context: Context, state: ReviewRecallPredictionState?): String? = when (state) {
    ReviewRecallPredictionState.Pending -> context.getString(R.string.review_agent_predicting)
    is ReviewRecallPredictionState.Ready -> state.prediction.let { prediction ->
        val tag = reviewTagLabel(context, prediction.tag)
        if (prediction.reason.isBlank()) context.getString(R.string.review_agent_predicted, tag)
        else context.getString(R.string.review_agent_predicted_reason, tag, prediction.reason)
    }
    ReviewRecallPredictionState.Failed, null -> null
}

/**
 * Whether the before step on screen must be drawn again: a Sync (or a card shown again) found other
 * before groups than those drawn for this answer, or another answer is up. Unchanged groups keep the
 * panel as it is, so a Sync never disturbs a note being typed.
 */
internal fun reviewBeforeStepNeedsRedraw(
    drawn: List<ReviewTagGroups.Group>?,
    current: List<ReviewTagGroups.Group>,
    sameAnswer: Boolean,
): Boolean = !sameAnswer || drawn != current

/**
 * The before panel of a review in two steps, in the review card under the question while the answer
 * is hidden: one slider per group asked before the answer ([ReviewAnswerPhases.beforeGroups]; as in
 * the tag sheet, only sliders), nothing picked, then a "Before note". Picks and note live in the
 * answer's [ReviewAnswerDraft] (the note under [ReviewGroupNotes.BEFORE_NOTE_KEY]). Once the answer is
 * shown the panel is locked: one line names what was picked ("Before: Meh · Partly recalled — note"),
 * then the agent's prediction ([showPrediction]); "Back to before step" opens it again until the
 * answer is shown again. A slider's menu sets when the group is asked
 * ("Ask: …", as in the tag sheet); [onLayoutChanged] follows such an edit. Without a group to ask
 * before the answer the panel is hidden and the review is as before.
 */
internal class ReviewBeforePanel(
    private val context: Context,
    private val binding: ActivityMainBinding,
    private val originId: () -> String,
    /** The summary line ("Before: …") was tapped: open the before step again on its picks. */
    private val onSummaryTapped: () -> Unit = {},
    /**
     * A pick or ([noteEdit]) the note changed: the draft is kept until the card's answer is recorded
     * ([ReviewBeforeDrafts]) and shared with the other devices.
     */
    private val onDraftChanged: (noteEdit: Boolean) -> Unit = {},
    /** The before note lost focus: an edit not shared yet goes now. */
    private val onNoteFocusLost: () -> Unit = {},
    private val onLayoutChanged: () -> Unit,
) {
    private var draft: ReviewAnswerDraft? = null
    private var filling = false
    /** The sliders on screen, with their steps. */
    private val sliders = mutableListOf<Pair<ItemReviewBeforeScaleBinding, List<String>>>()
    private var mapping: Map<String, String> = emptyMap()
    private var prediction: String? = null
    /** The number rows on screen (Completion 0-100%): slider, value label, group. */
    private val ranges = mutableListOf<Triple<Slider, TextView, ReviewTagGroups.Group>>()
    /** The free-text rows on screen (the project card's Goal): box and group. */
    private val texts = mutableListOf<Pair<EditText, ReviewTagGroups.Group>>()
    /** The before groups [show] last drew, for [showIfChanged]. */
    private var drawnGroups: List<ReviewTagGroups.Group>? = null

    init {
        binding.reviewBeforeNote.doAfterTextChanged { text ->
            if (filling) return@doAfterTextChanged
            val draft = draft?.takeUnless { it.beforeLocked } ?: return@doAfterTextChanged
            draft.setNote(ReviewGroupNotes.BEFORE_NOTE_KEY, text?.toString().orEmpty())
            onDraftChanged(true)
        }
        binding.reviewBeforeNote.setOnFocusChangeListener { _, hasFocus -> if (!hasFocus) onNoteFocusLost() }
        // Once the answer was shown the picks fold into one line; tapping it reopens them, as
        // "Back to before step" in the card menu does.
        binding.reviewBeforeSummary.setOnClickListener { onSummaryTapped() }
    }

    /** Shows [draft]'s before step: to pick in while the answer is hidden, else its summary line. */
    fun show(draft: ReviewAnswerDraft, cardKind: String) {
        this.draft = draft
        mapping = ReviewTagMerges.mapping()
        val groups = currentGroups(cardKind, mapping)
        drawnGroups = groups
        binding.reviewBeforeGroups.removeAllViews()
        sliders.clear()
        ranges.clear()
        texts.clear()
        if (!draft.beforeLocked && groups.isNotEmpty()) draft.beforeShown = true
        if (!draft.beforeShown) {
            hide()
            return
        }
        binding.reviewBeforePanel.isVisible = true
        val locked = draft.beforeLocked
        binding.reviewBeforeGroups.isVisible = !locked
        binding.reviewBeforeNoteLayout.isVisible = !locked
        binding.reviewBeforeSummary.isVisible = locked
        if (locked) {
            binding.reviewBeforeSummary.text = summary(draft, groups)
        } else {
            groups.forEach { group ->
                when {
                    group.isRange -> addRange(group)
                    group.isText -> addText(group)
                    else -> addSlider(group)
                }
            }
            filling = true
            binding.reviewBeforeNote.setText(draft.note(ReviewGroupNotes.BEFORE_NOTE_KEY))
            filling = false
            refresh()
        }
        showPrediction(prediction)
    }

    /**
     * [draft]'s picks, and its note when [replaceNote], changed on another device: the sliders move,
     * the note text is replaced and, once the answer was shown, the summary line names them. Nothing
     * else is drawn again; a draft not drawn here is left to the next [show].
     */
    fun showContent(draft: ReviewAnswerDraft, replaceNote: Boolean) {
        if (draft !== this.draft || !draft.beforeShown) return
        if (draft.beforeLocked) {
            binding.reviewBeforeSummary.text = summary(draft, drawnGroups.orEmpty())
            return
        }
        refresh()
        val note = draft.note(ReviewGroupNotes.BEFORE_NOTE_KEY)
        if (replaceNote && binding.reviewBeforeNote.text?.toString() != note) {
            filling = true
            try {
                binding.reviewBeforeNote.setText(note)
                runCatching { binding.reviewBeforeNote.setSelection(binding.reviewBeforeNote.length()) }
            } finally {
                filling = false
            }
        }
    }

    /**
     * [show]s [draft] again when the layout's before groups changed since it was drawn (a Sync brought
     * another layout); false, touching nothing, when they did not.
     */
    fun showIfChanged(draft: ReviewAnswerDraft, cardKind: String): Boolean {
        val groups = currentGroups(cardKind, ReviewTagMerges.mapping())
        if (!reviewBeforeStepNeedsRedraw(drawnGroups, groups, draft === this.draft)) return false
        show(draft, cardKind)
        return true
    }

    private fun currentGroups(cardKind: String, mapping: Map<String, String>): List<ReviewTagGroups.Group> =
        ReviewAnswerPhases.beforeGroups(ReviewTagGroups.resolved(ReviewTagGroups.groupsAsked(cardKind), mapping))
            .filter { it.isScale || it.isRange || it.isText }

    fun hide() {
        texts.forEach { (box, _) -> if (box.hasFocus()) box.clearFocus() }
        if (binding.reviewBeforeNote.hasFocus()) binding.reviewBeforeNote.clearFocus()
        binding.reviewBeforePanel.isVisible = false
    }

    /** The agent's line ([reviewRecallPredictionText]), shown only once the panel is locked. */
    fun showPrediction(text: String?) {
        prediction = text
        val shown = text?.takeIf { draft?.beforeLocked == true && draft?.beforeShown == true }
        binding.reviewAgentPrediction.text = shown
        binding.reviewAgentPrediction.isVisible = shown != null
    }

    /** "Before: Meh · Partly recalled — note", the picks in group order. */
    private fun summary(draft: ReviewAnswerDraft, groups: List<ReviewTagGroups.Group>): String {
        val tags = ReviewTagScales.summaryTags(draft.beforeTags, groups, mapping)
            .joinToString(" · ") { tag ->
                // A number names its row: "Completion 57%".
                groups.firstOrNull { ReviewTagGroups.rangeValue(it, tag) != null }
                    ?.let { context.getString(R.string.review_tag_scale_value, it.name, tag) } ?: reviewTagLabel(context, tag)
            }
            .ifEmpty { context.getString(R.string.review_before_nothing) }
        val note = draft.note(ReviewGroupNotes.BEFORE_NOTE_KEY).trim()
        return if (note.isEmpty()) context.getString(R.string.review_before_summary, tags)
            else context.getString(R.string.review_before_summary_note, tags, note)
    }

    private fun addSlider(group: ReviewTagGroups.Group) {
        val steps = group.scale.orEmpty()
        val item = ItemReviewBeforeScaleBinding.inflate(LayoutInflater.from(context), binding.reviewBeforeGroups, false)
        item.reviewBeforeScaleName.text = group.name
        item.reviewBeforeScaleMenu.contentDescription = context.getString(R.string.review_tag_groups_options, group.name)
        TooltipCompat.setTooltipText(item.reviewBeforeScaleMenu, item.reviewBeforeScaleMenu.contentDescription)
        item.reviewBeforeScaleMenu.setOnClickListener { anchor -> showMenu(anchor, group) }
        item.reviewBeforeScaleTrack.steps = steps.size
        item.reviewBeforeScaleTrack.isVisible = steps.isNotEmpty()
        item.reviewBeforeScaleTrack.onTap = { index -> pick(steps, steps[index], toggle = true) }
        item.reviewBeforeScaleTrack.onDrag = { index -> pick(steps, steps[index], toggle = false) }
        steps.forEach { step ->
            item.reviewBeforeScaleLabels.addView(reviewScaleStepLabel(context, reviewTagLabel(context, step)) {
                pick(steps, step, toggle = true)
            }.apply {
                // The cells share a row with the group's name, so the page stays in view.
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                updatePadding(left = 0, top = 0, right = 0)
            })
        }
        binding.reviewBeforeGroups.addView(item.root)
        sliders += item to steps
    }

    /** A row of the panel without the steps' track: name, then [content], then the group's menu. */
    private fun addRow(group: ReviewTagGroups.Group, content: View): ItemReviewBeforeScaleBinding {
        val item = ItemReviewBeforeScaleBinding.inflate(LayoutInflater.from(context), binding.reviewBeforeGroups, false)
        item.reviewBeforeScaleName.text = group.name
        item.reviewBeforeScaleMenu.contentDescription = context.getString(R.string.review_tag_groups_options, group.name)
        TooltipCompat.setTooltipText(item.reviewBeforeScaleMenu, item.reviewBeforeScaleMenu.contentDescription)
        item.reviewBeforeScaleMenu.setOnClickListener { anchor -> showMenu(anchor, group) }
        item.reviewBeforeScaleTrack.isVisible = false
        item.reviewBeforeScaleLabels.isVisible = false
        (item.reviewBeforeScaleTrack.parent as LinearLayout).addView(content)
        binding.reviewBeforeGroups.addView(item.root)
        return item
    }

    /**
     * A number row (4 Dec 2026): a slider over every whole number of the group's range and the value
     * picked ("57%", "Not set"); the value replaces the row's other value in the before tags.
     */
    private fun addRange(group: ReviewTagGroups.Group) {
        val range = group.range ?: return
        val dp = context.resources.displayMetrics.density
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val slider = Slider(context).apply {
            valueFrom = range.min.toFloat()
            valueTo = range.max.toFloat()
            stepSize = 1f
            value = range.min.toFloat()
            setLabelFormatter { "${it.toInt()}${range.unit}" }
            // The value shows next to the slider; a floating label would be cut off by the card.
            labelBehavior = com.google.android.material.slider.LabelFormatter.LABEL_GONE
            contentDescription = group.name
        }
        val label = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            minWidth = (56 * dp).toInt()
        }
        row.addView(slider, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(label, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        addRow(group, row).reviewBeforeScaleName.layoutParams.height = (40 * dp).toInt()
        slider.addOnChangeListener { _, value, fromUser -> if (fromUser) pickNumber(group, value.toInt()) }
        // Letting go also sets the value the slider already showed (a tap on the unset row's start).
        slider.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) = Unit
            override fun onStopTrackingTouch(slider: Slider) = pickNumber(group, slider.value.toInt())
        })
        ranges += Triple(slider, label, group)
    }

    /** Sets the number row [group] to [value] (null clears it). */
    private fun pickNumber(group: ReviewTagGroups.Group, value: Int?) {
        val draft = draft?.takeUnless { it.beforeLocked } ?: return
        val tag = value?.let { ReviewTagGroups.rangeTag(group, it) }
        val kept = draft.beforeTags.filter { ReviewTagGroups.rangeValue(group, it) == null }
        val next = if (tag == null) kept else kept + tag
        if (next == draft.beforeTags) return
        draft.beforeTags = next
        refresh()
        onDraftChanged(false)
    }

    /** A free-text row (the project card's Goal): its text is the group's note of the answer. */
    private fun addText(group: ReviewTagGroups.Group) {
        val key = ReviewGroupNotes.keyOf(group)
        val box = EditText(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            maxLines = 4
            hint = context.getString(R.string.review_before_text_hint, group.name)
            contentDescription = group.name
            filling = true
            setText(draft?.note(key).orEmpty())
            filling = false
        }
        box.doAfterTextChanged { text ->
            if (filling) return@doAfterTextChanged
            val draft = draft?.takeUnless { it.beforeLocked } ?: return@doAfterTextChanged
            draft.setNote(key, text?.toString().orEmpty())
            onDraftChanged(true)
        }
        box.setOnFocusChangeListener { _, hasFocus -> if (!hasFocus) onNoteFocusLost() }
        addRow(group, box)
        texts += box to group
    }

    /** Picks [step] of a slider (replacing its other step); [toggle] clears it when it is the picked one. */
    private fun pick(steps: List<String>, step: String, toggle: Boolean) {
        val draft = draft?.takeUnless { it.beforeLocked } ?: return
        draft.beforeTags = if (toggle) ReviewTagScales.toggle(draft.beforeTags, steps, step, mapping)
            else ReviewTagScales.select(draft.beforeTags, steps, step, mapping)
        refresh()
        onDraftChanged(false)
    }

    private fun refresh() {
        val chosen = draft?.beforeTags.orEmpty()
        ranges.forEach { (slider, label, group) ->
            val value = chosen.firstNotNullOfOrNull { ReviewTagGroups.rangeValue(group, it) }
            if (value != null && slider.value.toInt() != value) slider.value = value.toFloat()
            label.text = value?.let { ReviewTagGroups.rangeTag(group, it) } ?: context.getString(R.string.review_range_unset)
            label.setTypeface(null, if (value != null) Typeface.BOLD else Typeface.NORMAL)
            slider.alpha = if (value != null) 1f else 0.6f
            androidx.core.view.ViewCompat.setStateDescription(slider, label.text)
        }
        sliders.forEach { (item, steps) ->
            val step = ReviewTagScales.selectedStep(steps, chosen, mapping)
            item.reviewBeforeScaleTrack.selected = step?.let(steps::indexOf)
            val name = item.reviewBeforeScaleName.text
            item.reviewBeforeScaleTrack.contentDescription = if (step == null) context.getString(R.string.review_tag_scale_unset, name)
                else context.getString(R.string.review_tag_scale_value, name, reviewTagLabel(context, step))
            for (index in 0 until item.reviewBeforeScaleLabels.childCount) {
                val text = item.reviewBeforeScaleLabels.getChildAt(index) as TextView
                val on = steps.getOrNull(index) == step
                text.setTypeface(null, if (on) Typeface.BOLD else Typeface.NORMAL)
                text.setTextColor(MaterialColors.getColor(text,
                    if (on) com.google.android.material.R.attr.colorOnSurface else com.google.android.material.R.attr.colorOnSurfaceVariant))
                text.isSelected = on
            }
        }
    }

    /** The slider's menu: "Ask" (the group's other options are in the tag sheet); a number row also "Clear". */
    private fun showMenu(anchor: android.view.View, group: ReviewTagGroups.Group) {
        val popup = PopupMenu(context, anchor)
        addReviewTagPhaseMenu(popup.menu, group, Menu.NONE)
        if (group.isRange && draft?.beforeTags.orEmpty().any { ReviewTagGroups.rangeValue(group, it) != null })
            popup.menu.add(Menu.NONE, R.id.review_before_range_clear, Menu.NONE, R.string.review_range_clear)
        popup.setOnMenuItemClickListener { item ->
            if (item.itemId == R.id.review_before_range_clear) {
                pickNumber(group, null)
                return@setOnMenuItemClickListener true
            }
            if (item.itemId !in REVIEW_TAG_PHASE_ITEMS) return@setOnMenuItemClickListener false
            try {
                ReviewTagGroups.edit(ReviewTagGroups.Edit.SetPhase(group.id, reviewTagPhaseOf(item.itemId)), originId())
                onLayoutChanged()
            } catch (refused: ReviewTagGroups.EditRefused) {
                Toast.makeText(context, reviewTagGroupProblem(context, refused.problem), Toast.LENGTH_LONG).show()
            } catch (error: Exception) {
                Toast.makeText(context, R.string.review_tag_groups_failed, Toast.LENGTH_LONG).show()
            }
            true
        }
        popup.show()
    }
}
