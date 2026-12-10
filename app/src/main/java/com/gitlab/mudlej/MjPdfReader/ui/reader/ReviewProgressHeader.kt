// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.reader

import android.content.Context
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.StyleSpan
import android.util.AttributeSet
import android.view.MotionEvent
import android.widget.ScrollView
import com.gitlab.mudlej.MjPdfReader.R
import com.gitlab.mudlej.MjPdfReader.data.review.ReviewHistoryEntry
import com.gitlab.mudlej.MjPdfReader.data.review.ReviewProgress
import com.gitlab.mudlej.MjPdfReader.data.review.ReviewTagGroups
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

/**
 * The Progress header of a project card's tag sheet: the progress line since the card's
 * last answer and its diary, every earlier answer newest first ([ReviewProgress]). [diary] is null
 * for the card's first review.
 */
internal data class ReviewProgressHeader(val line: CharSequence, val diary: CharSequence?)

/**
 * The header for a project card: [history] is the card's whole history, [groups] the tag groups
 * asked on it (merged names resolved, [mapping]), [beforeTags], [afterTags] and [notes] the answer
 * being given now (its before step's Completion and Goal among them).
 */
internal fun reviewProgressHeader(
    context: Context,
    history: List<ReviewHistoryEntry>,
    groups: List<ReviewTagGroups.Group>,
    mapping: Map<String, String>,
    beforeTags: List<String>,
    afterTags: List<String>,
    notes: Map<String, String>,
    now: Instant = Instant.now(),
    zone: ZoneId = ZoneId.systemDefault(),
    locale: Locale = Locale.getDefault(),
): ReviewProgressHeader {
    val strings = reviewProgressStrings(context)
    val diary = ReviewProgress.diary(history, groups, mapping)
    val current = ReviewProgress.currentEntry(beforeTags, afterTags, notes, groups)
    val line = ReviewProgress.progressLine(diary, current, now, zone, locale, strings)
    val days = ReviewProgress.diaryDays(diary, zone, locale, strings)
    return ReviewProgressHeader(line, days.takeIf { it.isNotEmpty() }?.let(::reviewDiaryText))
}

/** [ReviewProgress]'s words, from the app's resources. */
internal fun reviewProgressStrings(context: Context): ReviewProgress.Strings = ReviewProgress.Strings { key, args ->
    context.getString(when (key) {
        ReviewProgress.Key.FIRST_REVIEW -> R.string.review_progress_first
        ReviewProgress.Key.SINCE_TODAY -> R.string.review_progress_since_today
        ReviewProgress.Key.SINCE_YESTERDAY -> R.string.review_progress_since_yesterday
        ReviewProgress.Key.SINCE_DAYS -> R.string.review_progress_since_days
        ReviewProgress.Key.LINE -> R.string.review_progress_line
        ReviewProgress.Key.LINE_UNCHANGED -> R.string.review_progress_line_unchanged
        ReviewProgress.Key.NUMBER_CHANGED -> R.string.review_progress_number_changed
        ReviewProgress.Key.NUMBER_SAME -> R.string.review_progress_number_same
        ReviewProgress.Key.NUMBER_FIRST -> R.string.review_progress_number_first
        ReviewProgress.Key.NUMBER_MISSING -> R.string.review_progress_number_missing
        ReviewProgress.Key.TEXT_CHANGED -> R.string.review_progress_text_changed
        ReviewProgress.Key.TEXT_FIRST -> R.string.review_progress_text_first
        ReviewProgress.Key.NUMBER -> R.string.review_progress_number
        ReviewProgress.Key.NUMBER_STEP -> R.string.review_progress_number_step
        ReviewProgress.Key.BEFORE_NOTE -> R.string.review_progress_before_note
        ReviewProgress.Key.NOTE -> R.string.review_progress_note
        ReviewProgress.Key.NOTHING_WRITTEN -> R.string.review_progress_nothing_written
    }, *args)
}

/** The diary with each day and each label ("Goal:", "Note:") in bold; entries apart by a blank line. */
internal fun reviewDiaryText(days: List<ReviewProgress.DiaryDay>): CharSequence = SpannableStringBuilder().apply {
    fun bold(text: String) {
        val start = length
        append(text)
        setSpan(StyleSpan(Typeface.BOLD), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
    days.forEachIndexed { index, day ->
        if (index > 0) append("\n\n")
        bold(day.day)
        day.lines.forEach { line ->
            if (isNotEmpty()) append('\n')
            line.label?.let { bold("$it: ") }
            append(line.text)
        }
    }
}

/**
 * The diary's box in the tag sheet: at most [maxHeight] tall, so a long diary scrolls inside it
 * and the rows under it stay near. While it can scroll, a touch on it is its own: neither the sheet's
 * list nor the sheet itself takes the drag. It does not take part in nested scrolling, so the
 * bottom sheet keeps dragging and scrolling as before everywhere else.
 */
internal class ReviewDiaryScrollView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : ScrollView(context, attrs) {
    var maxHeight: Int = 0
        set(value) {
            field = value
            requestLayout()
        }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val limit = maxHeight
        val spec = if (limit <= 0) heightMeasureSpec else when (MeasureSpec.getMode(heightMeasureSpec)) {
            MeasureSpec.UNSPECIFIED -> MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST)
            else -> MeasureSpec.makeMeasureSpec(minOf(limit, MeasureSpec.getSize(heightMeasureSpec)), MeasureSpec.AT_MOST)
        }
        super.onMeasure(widthMeasureSpec, spec)
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN && (canScrollVertically(1) || canScrollVertically(-1)))
            parent?.requestDisallowInterceptTouchEvent(true)
        return super.onInterceptTouchEvent(event)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN && (canScrollVertically(1) || canScrollVertically(-1)))
            parent?.requestDisallowInterceptTouchEvent(true)
        return super.onTouchEvent(event)
    }
}
