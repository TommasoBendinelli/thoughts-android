// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.reader

import android.app.Dialog
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.gitlab.mudlej.MjPdfReader.R
import com.gitlab.mudlej.MjPdfReader.data.review.DocumentFeedback
import com.gitlab.mudlej.MjPdfReader.data.review.DocumentFeedback.Picture
import com.gitlab.mudlej.MjPdfReader.data.review.FeedbackPictures
import com.gitlab.mudlej.MjPdfReader.data.sync.FedoraRepository
import com.gitlab.mudlej.MjPdfReader.databinding.ViewFeedbackPicturesBinding
import com.google.android.material.color.MaterialColors
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * A comment's pictures in its editor (document-feedback.md §12): a thumbnail each, oldest first; a tap
 * opens it full screen and the cross removes it. Add picture asks [onAddPicture] (the camera or the
 * gallery) and Glasses [onGlassesPicture] (the smart glasses' camera), which hand the new pictures to
 * [adding] and [added]; at most [DocumentFeedback.MAX_PICTURES].
 * A picture made on another device is fetched from Fedora when it is shown and is a placeholder until
 * it is here.
 */
internal class FeedbackPictureStrip(
    private val activity: AppCompatActivity,
    private val binding: ViewFeedbackPicturesBinding,
    initial: List<Picture>,
    /** Add and remove: false shows the pictures only. */
    private val editable: Boolean,
    private val onAddPicture: (FeedbackPictureStrip) -> Unit,
    /** Glasses: a picture taken with the smart glasses; null hides the button (their camera is not set up). */
    private val onGlassesPicture: ((FeedbackPictureStrip) -> Unit)? = null,
) {
    private val list = initial.toMutableList()
    /** The pictures as they stand in the editor, oldest first. */
    val pictures: List<Picture> get() = list.toList()
    /** Pictures being made (decoded, made smaller and kept) after the camera or the gallery answered. */
    private var inProgress = 0
    /** The editor was closed: pictures made after that are not added. */
    var closed = false
    /** Pictures that could not be fetched: their placeholder fetches them again when tapped. */
    private val unavailable = hashSetOf<String>()
    private val fetching = hashSetOf<String>()

    /** How many more pictures fit. */
    val room: Int get() = DocumentFeedback.MAX_PICTURES - list.size - inProgress

    fun show() {
        binding.root.visibility = View.VISIBLE
        binding.feedbackAddPicture.setOnClickListener {
            if (room <= 0) {
                toast(activity.getString(R.string.feedback_picture_full, DocumentFeedback.MAX_PICTURES))
                return@setOnClickListener
            }
            onAddPicture(this)
        }
        binding.feedbackGlassesPicture.setOnClickListener {
            if (room <= 0) {
                toast(activity.getString(R.string.feedback_picture_full, DocumentFeedback.MAX_PICTURES))
                return@setOnClickListener
            }
            onGlassesPicture?.invoke(this)
        }
        render()
    }

    /** [count] pictures are being made: they hold their place until [added]. */
    fun adding(count: Int) {
        inProgress += count
        render()
    }

    /** One picture [adding] announced is made ([picture]), or failed (null). */
    fun added(picture: Picture?) {
        inProgress = (inProgress - 1).coerceAtLeast(0)
        // The same picture twice is one picture.
        if (picture != null && list.none { it.objectSha256 == picture.objectSha256 } && list.size < DocumentFeedback.MAX_PICTURES) list += picture
        render()
    }

    private fun render() {
        val row = binding.feedbackPictureRow
        row.removeAllViews()
        binding.feedbackPictureScroll.visibility = if (list.isEmpty() && inProgress == 0) View.GONE else View.VISIBLE
        binding.feedbackAddPicture.visibility = if (editable) View.VISIBLE else View.GONE
        binding.feedbackAddPicture.isEnabled = room > 0
        binding.feedbackAddPicture.setText(if (inProgress > 0) R.string.feedback_picture_adding else R.string.feedback_picture_add)
        binding.feedbackGlassesPicture.visibility = if (editable && onGlassesPicture != null) View.VISIBLE else View.GONE
        binding.feedbackGlassesPicture.isEnabled = room > 0 && inProgress == 0
        val density = activity.resources.displayMetrics.density
        val size = (THUMBNAIL_DP * density).toInt()
        list.forEachIndexed { index, picture -> row.addView(thumbnail(picture, index, size, density)) }
        repeat(inProgress) {
            row.addView(FrameLayout(activity).apply {
                layoutParams = cell(size, density)
                setBackgroundColor(placeholderColor())
                addView(ProgressBar(activity), FrameLayout.LayoutParams(size / 2, size / 2, Gravity.CENTER))
            })
        }
    }

    private fun cell(size: Int, density: Float) = LinearLayout.LayoutParams(size, size).apply {
        marginEnd = (8 * density).toInt()
        topMargin = (4 * density).toInt()
        bottomMargin = (4 * density).toInt()
    }

    private fun placeholderColor(): Int =
        MaterialColors.getColor(binding.root, com.google.android.material.R.attr.colorSurfaceVariant, Color.LTGRAY)

    private fun thumbnail(picture: Picture, index: Int, size: Int, density: Float): View {
        val cell = FrameLayout(activity).apply { layoutParams = cell(size, density) }
        val image = ImageView(activity).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            contentDescription = activity.getString(R.string.feedback_picture_open, index + 1)
            setBackgroundColor(placeholderColor())
        }
        cell.addView(image, FrameLayout.LayoutParams(size, size))
        val cached = thumbnails.get(picture.objectSha256)
        if (cached != null) image.setImageBitmap(cached) else {
            // Not here yet, or not decoded yet: a placeholder until it is.
            image.scaleType = ImageView.ScaleType.CENTER
            image.setImageResource(R.drawable.ic_feedback_picture)
            image.imageTintList = android.content.res.ColorStateList.valueOf(
                MaterialColors.getColor(binding.root, com.google.android.material.R.attr.colorOnSurfaceVariant, Color.DKGRAY))
            if (picture.objectSha256 !in unavailable) load(picture, size)
        }
        image.setOnClickListener {
            val file = FeedbackPictures.file(picture.objectSha256)
            if (file != null) showFeedbackPicture(activity, file, image.contentDescription) else {
                unavailable -= picture.objectSha256
                load(picture, size, explain = true)
            }
        }
        if (editable) {
            cell.addView(ImageButton(activity).apply {
                setImageResource(R.drawable.ic_close)
                contentDescription = activity.getString(R.string.feedback_picture_remove)
                setBackgroundColor(0x99000000.toInt())
                imageTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
                val padding = (2 * density).toInt()
                setPadding(padding, padding, padding, padding)
                scaleType = ImageView.ScaleType.FIT_CENTER
                setOnClickListener {
                    list.removeAll { it.objectSha256 == picture.objectSha256 }
                    render()
                }
            }, FrameLayout.LayoutParams((24 * density).toInt(), (24 * density).toInt(), Gravity.TOP or Gravity.END))
        }
        return cell
    }

    /** Decodes the thumbnail, fetching the picture from Fedora first when it is not here. */
    private fun load(picture: Picture, size: Int, explain: Boolean = false) {
        val sha = picture.objectSha256
        if (!fetching.add(sha)) return
        val context = activity.applicationContext
        activity.lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val file = FeedbackPictures.file(sha) ?: FedoraRepository(context).downloadFeedbackPicture(sha)
                    checkNotNull(decodeSampled(file, size)) { "it cannot be shown" }
                }
            }
            fetching -= sha
            result.onSuccess { thumbnails.put(sha, it) }.onFailure { error ->
                unavailable += sha
                android.util.Log.w(TAG, "Could not show picture $sha", error)
                if (explain) toast(activity.getString(R.string.feedback_picture_not_here, error.message ?: error.javaClass.simpleName))
            }
            if (!closed) render()
        }
    }

    private fun toast(text: String) = Toast.makeText(activity, text, Toast.LENGTH_LONG).show()

    companion object {
        private const val TAG = "ThoughtsFeedbackPicture"
        private const val THUMBNAIL_DP = 72
        /** Thumbnails decoded once per process, by SHA-256. */
        private val thumbnails = object : LruCache<String, Bitmap>(8 * 1024 * 1024) {
            override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
        }
    }
}

/** [file] decoded at about [side] pixels on its shorter side, or null when it is not a picture. */
internal fun decodeSampled(file: File, side: Int): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    val sample = FeedbackPictures.sampleSize(bounds.outWidth, bounds.outHeight, side.coerceAtLeast(1), side.coerceAtLeast(1))
    return BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
}

/** A picture full screen, on black; a tap closes it. */
internal fun showFeedbackPicture(activity: AppCompatActivity, file: File, description: CharSequence?) {
    val view = ImageView(activity).apply {
        scaleType = ImageView.ScaleType.FIT_CENTER
        setBackgroundColor(Color.BLACK)
        contentDescription = description
    }
    val dialog = Dialog(activity, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
    dialog.setContentView(view)
    view.setOnClickListener { dialog.dismiss() }
    dialog.show()
    val metrics = activity.resources.displayMetrics
    val side = minOf(metrics.widthPixels, metrics.heightPixels).coerceAtLeast(1)
    activity.lifecycleScope.launch {
        val bitmap = withContext(Dispatchers.IO) { runCatching { decodeSampled(file, side) }.getOrNull() }
        if (bitmap != null) view.setImageBitmap(bitmap)
        else view.setImageDrawable(ContextCompat.getDrawable(activity, R.drawable.ic_feedback_picture))
    }
}
