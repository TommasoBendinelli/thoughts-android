// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.reader

import android.widget.Toast
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.gitlab.mudlej.MjPdfReader.R
import com.gitlab.mudlej.MjPdfReader.data.review.DocumentFeedback
import com.gitlab.mudlej.MjPdfReader.data.review.FeedbackPictureImport
import com.gitlab.mudlej.MjPdfReader.databinding.ViewFeedbackPicturesBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Add picture in a feedback editor (document-feedback.md §12): takes a photo with the camera app or
 * picks pictures with the system photo picker (no permission needed); each is made smaller and kept
 * on this phone by [FeedbackPictureImport] and added to the editor's [FeedbackPictureStrip].
 *
 * Registers its activity results, so it is made while [activity] is being created.
 */
internal class FeedbackPictureSources(private val activity: AppCompatActivity) {
    /** The editor whose Add picture asked the camera or the gallery. */
    private var pictureTarget: FeedbackPictureStrip? = null
    /** Where the camera app saves the photo it is taking. */
    private var cameraFile: File? = null

    private val cameraLauncher = activity.registerForActivityResult(ActivityResultContracts.TakePicture()) { taken ->
        val file = cameraFile ?: return@registerForActivityResult
        cameraFile = null
        val strip = pictureTarget
        if (!taken || strip == null || strip.closed || !file.isFile || file.length() == 0L) {
            file.delete()
            return@registerForActivityResult
        }
        val photo: () -> DocumentFeedback.Picture = { FeedbackPictureImport.import(file) }
        addPictures(strip, listOf(photo)) { file.delete() }
    }

    private val galleryLauncher = activity.registerForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(DocumentFeedback.MAX_PICTURES),
    ) { uris ->
        val strip = pictureTarget ?: return@registerForActivityResult
        if (uris.isEmpty() || strip.closed) return@registerForActivityResult
        val context = activity.applicationContext
        addPictures(strip, uris.map { uri -> { FeedbackPictureImport.import(context, uri) } })
    }

    /** The pictures strip of [binding], shown with [pictures]; Add picture goes to the camera or the gallery. */
    fun strip(binding: ViewFeedbackPicturesBinding, pictures: List<DocumentFeedback.Picture>, editable: Boolean = true) =
        FeedbackPictureStrip(activity, binding, pictures, editable, ::askForPicture).also { it.show() }

    /** Add picture: the camera or the gallery. */
    private fun askForPicture(strip: FeedbackPictureStrip) {
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.feedback_picture_add)
            .setItems(arrayOf(activity.getString(R.string.feedback_picture_camera), activity.getString(R.string.feedback_picture_gallery))) { _, which ->
                pictureTarget = strip
                if (which == 0) takePhoto() else galleryLauncher.launch(
                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            }
            .show()
    }

    private fun takePhoto() {
        val file = runCatching {
            File(activity.cacheDir, "feedback-camera").apply { mkdirs() }.let { File(it, "photo-${java.util.UUID.randomUUID()}.jpg") }
        }.getOrNull() ?: return
        val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", file)
        cameraFile = file
        try {
            cameraLauncher.launch(uri)
        } catch (_: android.content.ActivityNotFoundException) {
            cameraFile = null
            pictureTarget = null
            Toast.makeText(activity, R.string.feedback_picture_no_camera, Toast.LENGTH_LONG).show()
        }
    }

    /** Makes each picture off the main thread (as many as fit) and adds it to [strip]. */
    private fun addPictures(strip: FeedbackPictureStrip, sources: List<() -> DocumentFeedback.Picture>, cleanup: () -> Unit = {}) {
        val taken = sources.take(strip.room.coerceAtLeast(0))
        if (taken.size < sources.size) {
            Toast.makeText(activity, activity.getString(R.string.feedback_picture_full, DocumentFeedback.MAX_PICTURES), Toast.LENGTH_LONG).show()
        }
        if (taken.isEmpty()) {
            cleanup()
            return
        }
        strip.adding(taken.size)
        activity.lifecycleScope.launch {
            try {
                for (source in taken) {
                    val result = withContext(Dispatchers.IO) { runCatching(source) }
                    result.onFailure { error ->
                        android.util.Log.w(TAG, "Could not add the picture", error)
                        Toast.makeText(activity, activity.getString(R.string.feedback_picture_failed,
                            error.message ?: error.javaClass.simpleName), Toast.LENGTH_LONG).show()
                    }
                    strip.added(result.getOrNull())
                }
            } finally {
                withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) { cleanup() }
            }
        }
    }

    private companion object {
        const val TAG = "ThoughtsDocumentFeedback"
    }
}
