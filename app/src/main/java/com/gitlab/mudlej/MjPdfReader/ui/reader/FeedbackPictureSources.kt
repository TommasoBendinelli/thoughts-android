// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.reader

import android.graphics.Bitmap
import android.widget.Toast
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceManager
import com.gitlab.mudlej.MjPdfReader.R
import com.gitlab.mudlej.MjPdfReader.data.Preferences
import com.gitlab.mudlej.MjPdfReader.data.glasses.GlassesCamera
import com.gitlab.mudlej.MjPdfReader.data.glasses.GlassesCameraException
import com.gitlab.mudlej.MjPdfReader.data.glasses.GlassesCameraProblem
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
 * on this phone by [FeedbackPictureImport] and added to the editor's [FeedbackPictureStrip]. Glasses
 * takes the picture with the smart glasses' camera, as an agent note's Send with picture does (shown
 * when Settings has the glasses camera address). Current page, where the editor knows its page,
 * adds a picture of that page of the PDF.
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

    /** The page a comment is on, for Add picture's Current page: its 1-based [number], drawn by [render] off the main thread. */
    class CurrentPage(val number: Int, val render: () -> Bitmap)

    /**
     * The pictures strip of [binding], shown with [pictures]; Add picture goes to the camera or the gallery,
     * and to [page] when there is one.
     */
    fun strip(binding: ViewFeedbackPicturesBinding, pictures: List<DocumentFeedback.Picture>, editable: Boolean = true,
              page: CurrentPage? = null) =
        FeedbackPictureStrip(activity, binding, pictures, editable, { strip -> askForPicture(strip, page) },
            ::takeGlassesPicture.takeIf { glassesCameraUrl() != null }).also { it.show() }

    private fun glassesCameraUrl(): String? =
        Preferences(PreferenceManager.getDefaultSharedPreferences(activity)).getGlassesCameraUrl()?.takeIf { it.isNotBlank() }

    /** Glasses: the glasses take a picture (up to about 20 s), which is added as a camera photo is. */
    private fun takeGlassesPicture(strip: FeedbackPictureStrip) {
        val camera = GlassesCamera(baseUrl = ::glassesCameraUrl, log = { android.util.Log.i(TAG, it) })
        val cache = activity.cacheDir
        Toast.makeText(activity, R.string.feedback_picture_glasses_taking, Toast.LENGTH_SHORT).show()
        val photo: () -> DocumentFeedback.Picture = {
            val shot = try {
                camera.takePhoto()
            } catch (error: GlassesCameraException) {
                throw java.io.IOException(activity.getString(glassesProblemText(error.problem)), error)
            }
            val file = File(cache, "feedback-glasses").apply { mkdirs() }.let { File(it, "glasses-${java.util.UUID.randomUUID()}.jpg") }
            try {
                file.writeBytes(shot.bytes)
                FeedbackPictureImport.import(file)
            } finally {
                file.delete()
            }
        }
        addPictures(strip, listOf(photo))
    }

    /** Add picture: [page] (Current page) when there is one, the camera or the gallery. */
    private fun askForPicture(strip: FeedbackPictureStrip, page: CurrentPage?) {
        val choices = listOfNotNull<Pair<String, () -> Unit>>(
            page?.let { activity.getString(R.string.feedback_picture_current_page, it.number) to { addPage(strip, it) } },
            activity.getString(R.string.feedback_picture_camera) to {
                pictureTarget = strip
                takePhoto()
            },
            activity.getString(R.string.feedback_picture_gallery) to {
                pictureTarget = strip
                galleryLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            },
        )
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.feedback_picture_add)
            .setItems(choices.map { it.first }.toTypedArray()) { _, which -> choices[which].second() }
            .show()
    }

    /** Current page: [page] drawn as a PNG and added as a picture is (made at most [FeedbackPictures.MAX_SIDE] pixels). */
    private fun addPage(strip: FeedbackPictureStrip, page: CurrentPage) {
        val cache = activity.cacheDir
        val picture: () -> DocumentFeedback.Picture = {
            val bitmap = page.render()
            val file = File(cache, "feedback-page").apply { mkdirs() }.let { File(it, "page-${java.util.UUID.randomUUID()}.png") }
            try {
                file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                FeedbackPictureImport.import(file)
            } finally {
                bitmap.recycle()
                file.delete()
            }
        }
        addPictures(strip, listOf(picture))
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

        fun glassesProblemText(problem: GlassesCameraProblem): Int = when (problem) {
            GlassesCameraProblem.NOT_SET_UP -> R.string.feedback_picture_glasses_not_set_up
            GlassesCameraProblem.NOT_CONNECTED -> R.string.feedback_picture_glasses_not_connected
            GlassesCameraProblem.NOT_ALLOWED -> R.string.feedback_picture_glasses_not_allowed
            GlassesCameraProblem.CAMERA_BUSY -> R.string.feedback_picture_glasses_busy
            GlassesCameraProblem.NO_PHOTO -> R.string.feedback_picture_glasses_no_photo
        }
    }
}
