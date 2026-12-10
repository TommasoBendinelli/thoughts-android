// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.html

import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.os.Bundle
import android.text.InputFilter
import android.util.Log
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.gitlab.mudlej.MjPdfReader.R
import com.gitlab.mudlej.MjPdfReader.data.html.HtmlEditionStore
import com.gitlab.mudlej.MjPdfReader.data.html.LivePageCaptures
import com.gitlab.mudlej.MjPdfReader.data.html.LivePageFeedback
import com.gitlab.mudlej.MjPdfReader.data.html.LivePageFeedbackAction
import com.gitlab.mudlej.MjPdfReader.data.html.LivePageFeedbackRequest
import com.gitlab.mudlej.MjPdfReader.data.html.feedbackPictureSupport
import com.gitlab.mudlej.MjPdfReader.data.html.setFeedbackPictureSupport
import com.gitlab.mudlej.MjPdfReader.data.review.DocumentFeedback
import com.gitlab.mudlej.MjPdfReader.data.review.ReviewCardFeedback
import com.gitlab.mudlej.MjPdfReader.data.review.ReviewCardFeedback.Feedback
import com.gitlab.mudlej.MjPdfReader.data.review.ReviewCardFeedback.Kind
import com.gitlab.mudlej.MjPdfReader.data.review.ReviewCardFeedback.Polarity
import com.gitlab.mudlej.MjPdfReader.data.review.ReviewStore
import com.gitlab.mudlej.MjPdfReader.data.review.ReviewVersionStamper
import com.gitlab.mudlej.MjPdfReader.data.sync.FedoraRepository
import com.gitlab.mudlej.MjPdfReader.data.sync.ThoughtsSyncScheduler
import com.gitlab.mudlej.MjPdfReader.databinding.DialogReviewFeedbackBinding
import com.gitlab.mudlej.MjPdfReader.ui.reader.FeedbackPictureSources
import com.gitlab.mudlej.MjPdfReader.ui.reader.FeedbackStar
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Saves text feedback made on a live page (thoughts-server protocol/html-live-pages.md §2.1) in
 * Thoughts' own process: the live page process ([LivePageProcess]) has none of Thoughts' stores.
 * [LivePageActivity] starts it (it is not exported) with a [LivePageFeedbackRequest]; it shows over
 * the page and finishes once the feedback is saved. The reader starts it the same way for an
 * embedded HTML page of a folder (HtmlAttachmentReaderController), without a load of the page.
 *
 * - Like and Dislike are saved at once, without a star. Feedback, Question… and Comment… open the
 *   feedback editor as on the PDF: the kinds of document-feedback.md §9, the comment, its pictures
 *   and the star (use for the Mental Model; off at first, never on a comment); there is no Save or
 *   Cancel, closing it saves it, and closing an empty one saves nothing.
 * - The record belongs to the load of the live page it was marked on ([LivePageFeedbackRequest.load],
 *   `anchor.live`, html-live-pages.md §2.1).
 * - The picture of the page the live page copied is the record's picture (§12) when the server takes
 *   pictures (`document_feedback_pictures_v1`, as last seen when the page was opened, asked now when
 *   never seen) and is dropped otherwise. In the editor it is the first picture and can be removed.
 * - What was saved, or why not, goes back to the live page ([EXTRA_MESSAGE]).
 */
class LivePageFeedbackActivity : AppCompatActivity() {
    /** Add picture in the editor (registered while the activity is created). */
    private val pictureSources = FeedbackPictureSources(this)
    private var dialog: Dialog? = null
    private var finished = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val request = LivePageFeedbackRequest.fromExtras { intent.getStringExtra(it) }
        // Thoughts' stores live in its own process only.
        if (request == null || LivePageProcess.isCurrent()) {
            Log.w(TAG, "no usable feedback request")
            finishWith(null)
            return
        }
        lifecycleScope.launch {
            val capture = withContext(Dispatchers.IO) { capture(request) }
            when (request.action) {
                LivePageFeedbackAction.LIKE -> save(request, Polarity.POSITIVE, null, "", listOfNotNull(capture))
                LivePageFeedbackAction.DISLIKE -> save(request, Polarity.NEGATIVE, null, "", listOfNotNull(capture))
                LivePageFeedbackAction.FEEDBACK -> showEditor(request, capture, null)
                LivePageFeedbackAction.QUESTION -> showEditor(request, capture, Kind.QUESTION)
                LivePageFeedbackAction.COMMENT -> showEditor(request, capture, Kind.OTHER)
            }
        }
    }

    /**
     * The picture of the page kept as a feedback picture when the server takes pictures; null when it
     * does not, or there is none. The live page's file is removed either way.
     */
    private suspend fun capture(request: LivePageFeedbackRequest): DocumentFeedback.Picture? {
        val file = LivePageCaptures.named(cacheDir, request.captureName) ?: return null
        return try {
            val takesPictures = serverTakesPictures()
            val kept = if (!takesPictures) null else {
                val bytes = file.readBytes()
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                LivePageCaptures.keep(bytes, bounds.outWidth, bounds.outHeight)
            }
            LivePageFeedback.pictures(takesPictures, kept).firstOrNull()
        } catch (error: Exception) {
            Log.w(TAG, "the picture of the page was not kept: ${error.message}")
            null
        } finally {
            file.delete()
        }
    }

    /** `document_feedback_pictures_v1` as last seen; asked now (briefly) when never seen. */
    private suspend fun serverTakesPictures(): Boolean {
        val store = HtmlEditionStore.default(this)
        store.feedbackPictureSupport()?.let { return it }
        val context = applicationContext
        val asked = lifecycleScope.async(Dispatchers.IO) {
            runCatching {
                val remote = FedoraRepository(context).htmlEditionRemote() ?: return@runCatching null
                (DocumentFeedback.PICTURES_CAPABILITY in remote.capabilities()).also(store::setFeedbackPictureSupport)
            }.getOrNull()
        }
        return withTimeoutOrNull(PICTURE_SUPPORT_WAIT_MS) { asked.await() } ?: false
    }

    /** Saves the record off the main thread (starred: use it for the Mental Model), then tells the live page and finishes. */
    private fun save(request: LivePageFeedbackRequest, polarity: Polarity, kind: Kind?, comment: String,
                     pictures: List<DocumentFeedback.Picture>, starred: Boolean = false) {
        val context = applicationContext
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val target = request.target
                    val version = runCatching {
                        ReviewVersionStamper.library().stampDocument(target.documentId, target.pdfFilename.removeSuffix(".pdf"),
                            viewedSha256 = target.pdfSha256)
                    }.getOrNull()
                    LivePageFeedback.create(target, request.quote, polarity, kind, comment, pictures,
                        ReviewStore(context).originIdentity(), version, load = request.load, starred = starred)
                }
            }
            result.onSuccess { saved ->
                ThoughtsSyncScheduler.enqueueBackground(context)
                finishWith(savedMessage(saved))
            }.onFailure { error ->
                Log.w(TAG, "Could not save the feedback", error)
                finishWith(getString(R.string.review_feedback_failed, error.message.orEmpty()))
            }
        }
    }

    private fun savedMessage(saved: Feedback): String {
        val what = getString(when {
            saved.kind == Kind.QUESTION -> R.string.live_page_feedback_question_saved
            saved.kind == Kind.OTHER -> R.string.live_page_feedback_comment_saved
            saved.polarity == Polarity.NEGATIVE -> R.string.review_feedback_disliked
            else -> R.string.review_feedback_liked
        })
        return if (saved.pictures.isEmpty()) what else getString(R.string.live_page_feedback_with_picture, what)
    }

    /**
     * The feedback editor for a new comment on the passage (DocumentFeedbackController's, for a new
     * record): the four kinds, [kind] chosen, none for Feedback (then Like or Dislike is saved with or
     * without text), or for Question… and Comment… that kind only; [capture] is its first picture.
     */
    private fun showEditor(request: LivePageFeedbackRequest, capture: DocumentFeedback.Picture?, kind: Kind?) {
        val editor = DialogReviewFeedbackBinding.inflate(layoutInflater)
        editor.reviewFeedbackQuote.text = getString(R.string.review_feedback_quote, request.quote.exact)
        editor.reviewFeedbackLike.backgroundTintList =
            ContextCompat.getColorStateList(this, R.color.review_feedback_positive_toggle_background)
        editor.reviewFeedbackDislike.backgroundTintList =
            ContextCompat.getColorStateList(this, R.color.review_feedback_negative_toggle_background)
        // Four kinds fill the row: they share it, without icons.
        val choices = listOf(editor.reviewFeedbackLike, editor.reviewFeedbackDislike, editor.reviewFeedbackQuestion, editor.reviewFeedbackOther)
        editor.reviewFeedbackPolarity.layoutParams = editor.reviewFeedbackPolarity.layoutParams.apply { width = android.view.ViewGroup.LayoutParams.MATCH_PARENT }
        choices.forEach { button ->
            button.visibility = View.VISIBLE
            button.icon = null
            button.setPadding(0, button.paddingTop, 0, button.paddingBottom)
            button.layoutParams = android.widget.LinearLayout.LayoutParams(0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            button.maxLines = 1
            androidx.core.widget.TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(
                button, 10, 16, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
        }
        when (kind) {
            Kind.QUESTION -> editor.reviewFeedbackPolarity.check(R.id.reviewFeedbackQuestion)
            Kind.OTHER -> editor.reviewFeedbackPolarity.check(R.id.reviewFeedbackOther)
            else -> Unit
        }
        /** The kind the editor has chosen: null for Like, Dislike, or nothing chosen yet. */
        fun checkedKind(): Kind? = when (editor.reviewFeedbackPolarity.checkedButtonId) {
            R.id.reviewFeedbackQuestion -> Kind.QUESTION
            R.id.reviewFeedbackOther -> Kind.OTHER
            else -> null
        }
        // Off for new feedback; never shown on a comment.
        val star = FeedbackStar(editor.reviewFeedbackStar.root, starred = false).apply { showFor(checkedKind()) }
        editor.reviewFeedbackPolarity.addOnButtonCheckedListener { _, _, isChecked ->
            if (isChecked) editor.reviewFeedbackCommentLayout.error = null
            star.showFor(checkedKind())
        }
        val chooseFirst = kind == null
        fun likedOrDisliked() = editor.reviewFeedbackPolarity.checkedButtonId.let {
            it == R.id.reviewFeedbackLike || it == R.id.reviewFeedbackDislike
        }
        editor.reviewFeedbackCommentLayout.hint = getString(R.string.review_feedback_comment_hint_any)
        // Feedback: Like or Dislike only, no quote but where the feedback goes; the star follows Like.
        if (kind == null) {
            editor.reviewFeedbackQuestion.visibility = View.GONE
            editor.reviewFeedbackOther.visibility = View.GONE
            editor.reviewFeedbackQuote.text = getString(R.string.review_feedback_goes_to_agents)
            editor.reviewFeedbackQuote.setTypeface(null, android.graphics.Typeface.NORMAL)
            editor.reviewFeedbackPolarity.addOnButtonCheckedListener { _, checkedId, isChecked ->
                if (isChecked) star.follow(checkedId == R.id.reviewFeedbackLike)
            }
        }
        // Question… or Comment…: that kind only, without the four kinds.
        if (kind != null) {
            editor.reviewFeedbackPolarity.visibility = View.GONE
            if (kind == Kind.QUESTION) editor.reviewFeedbackCommentLayout.hint = getString(R.string.review_feedback_question_hint)
        }
        editor.reviewFeedbackComment.filters = arrayOf(InputFilter.LengthFilter(ReviewCardFeedback.MAX_COMMENT_LENGTH))
        val pictures = pictureSources.strip(editor.reviewFeedbackPictures, listOfNotNull(capture))
        com.gitlab.mudlej.MjPdfReader.ui.reader.compactFeedbackEditorWhileTyping(editor)
        editor.reviewFeedbackChangePassage.visibility = View.GONE
        editor.reviewFeedbackActions.visibility = View.GONE
        val builder = MaterialAlertDialogBuilder(this)
            .setTitle(when (kind) {
                Kind.QUESTION -> R.string.review_feedback_question_title
                Kind.OTHER -> R.string.review_feedback_comment_title
                else -> R.string.review_feedback_title
            })
            .setView(editor.root)
        // Feedback asks for a kind: Done keeps the editor open with text but no choice, and says so.
        if (chooseFirst) builder.setPositiveButton(R.string.review_feedback_done, null)
        val created = builder.create()
        if (chooseFirst) {
            created.setOnShowListener {
                created.getButton(android.content.DialogInterface.BUTTON_POSITIVE)?.setOnClickListener {
                    val text = editor.reviewFeedbackComment.text?.toString().orEmpty()
                    if (editor.reviewFeedbackPolarity.checkedButtonId == View.NO_ID && text.isNotBlank()) {
                        editor.reviewFeedbackCommentLayout.error = getString(R.string.review_feedback_choose_kind)
                    } else {
                        created.dismiss()
                    }
                }
            }
        }
        dialog = created
        // There is no Save or Cancel: closing the editor saves it.
        created.setOnDismissListener {
            if (dialog === created) dialog = null
            pictures.closed = true
            val comment = editor.reviewFeedbackComment.text?.toString().orEmpty()
            // A new comment is kept once it has text or a picture the person added (the page's own does not count),
            // a like or dislike from Feedback once chosen.
            if (comment.isBlank() && pictures.pictures.none { it != capture } && !(chooseFirst && likedOrDisliked())) {
                return@setOnDismissListener finishWith(null)
            }
            val checked = editor.reviewFeedbackPolarity.checkedButtonId
            if (checked == View.NO_ID) return@setOnDismissListener finishWith(getString(R.string.review_feedback_not_saved_choose_kind))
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
            // A question or a comment is its text.
            if (chosen != null && comment.isBlank()) {
                return@setOnDismissListener finishWith(getString(R.string.review_feedback_not_saved_needs_text))
            }
            save(request, polarity, chosen, comment, pictures.pictures, star.starredFor(chosen))
        }
        created.show()
    }

    /** Tells the live page [message] (null: nothing was saved, nothing to say) and finishes. */
    private fun finishWith(message: String?) {
        if (finished) return
        finished = true
        setResult(if (message != null) RESULT_OK else RESULT_CANCELED, Intent().putExtra(EXTRA_MESSAGE, message))
        finish()
    }

    override fun onDestroy() {
        // Gone without being closed (the system took it away): nothing is saved half-way.
        dialog?.setOnDismissListener(null)
        dialog?.dismiss()
        dialog = null
        super.onDestroy()
    }

    companion object {
        private const val TAG = "ThoughtsLivePageFeedback"
        /** What the live page says under the page afterwards: what was saved, or why not. */
        const val EXTRA_MESSAGE = "live_feedback_message"
        /** How long a Like waits to learn whether the server takes pictures, when it was never asked. */
        private const val PICTURE_SUPPORT_WAIT_MS = 3_000L

        fun intent(context: Context, request: LivePageFeedbackRequest): Intent =
            Intent(context, LivePageFeedbackActivity::class.java).apply {
                request.extras().forEach { (key, value) -> putExtra(key, value) }
            }
    }
}
