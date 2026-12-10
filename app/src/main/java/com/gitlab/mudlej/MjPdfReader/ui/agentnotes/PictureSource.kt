// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.agentnotes

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import com.gitlab.mudlej.MjPdfReader.R
import com.gitlab.mudlej.MjPdfReader.data.glasses.GlassesPhoto
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * Where an agent note's pictures come from: the glasses' camera or this phone's camera app. One choice for Send with
 * picture and for starting a session from a picture; holding either button changes it. The phone's gallery too,
 * through Android's photo picker; the button's icon shows the source chosen.
 */
internal object PictureSource {
    const val GLASSES = "glasses"
    const val PHONE = "phone"
    const val GALLERY = "gallery"
    private val SOURCES = listOf(GLASSES, PHONE, GALLERY)

    /** A phone photo's longer side at most, as the glasses' high tier (3264×2448): sharp, and a note keeps it whole. */
    const val MAX_SIDE = 3264
    private const val JPEG_QUALITY = 92
    private const val PREFERENCES = "agent_note_pictures"
    private const val KEY = "source"

    fun get(context: Context): String =
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).getString(KEY, GLASSES).takeIf { it in SOURCES } ?: GLASSES

    fun set(context: Context, source: String) {
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).edit()
            .putString(KEY, source.takeIf { it in SOURCES } ?: GLASSES).apply()
    }

    /** The choice a hold on a picture button opens; [changed] gets the new source. */
    fun choose(activity: Activity, changed: (String) -> Unit) {
        val names = arrayOf<CharSequence>(activity.getString(R.string.agent_note_picture_source_glasses),
            activity.getString(R.string.agent_note_picture_source_phone), activity.getString(R.string.agent_note_picture_source_gallery))
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.agent_note_picture_source_title)
            .setSingleChoiceItems(names, SOURCES.indexOf(get(activity))) { dialog, index ->
                dialog.dismiss()
                set(activity, SOURCES[index])
                changed(SOURCES[index])
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** Where the camera app writes the photo (the FileProvider's feedback-camera path). */
    fun cameraFile(context: Context): File =
        File(context.cacheDir, "feedback-camera").apply { mkdirs() }.let { File(it, "agent-note-${UUID.randomUUID()}.jpg") }

    /** The camera app's [file] as a picture for a note: upright, at most [MAX_SIDE] on its longer side, JPEG. */
    fun phonePhoto(file: File): GlassesPhoto {
        val capture = "PHONE_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        return GlassesPhoto(uprightJpeg(file), capture)
    }

    /**
     * The picture chosen in the gallery ([uri], from the photo picker) as a picture for a note, as a phone photo is:
     * copied first, so its EXIF orientation can be read, then upright, at most [MAX_SIDE], JPEG.
     */
    fun galleryPhoto(context: Context, uri: Uri): GlassesPhoto {
        val copy = cameraFile(context)
        try {
            context.contentResolver.openInputStream(uri)?.use { input -> copy.outputStream().use { input.copyTo(it) } }
                ?: throw IOException("The picture could not be opened")
            val capture = GALLERY_CAPTURE + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            return GlassesPhoto(uprightJpeg(copy), capture)
        } finally {
            copy.delete()
        }
    }

    /** The start of a gallery picture's capture name (a phone photo's is "PHONE_"), so a page can say where it is from. */
    const val GALLERY_CAPTURE = "GALLERY_"

    /**
     * The size a photo of [width]×[height] stored with EXIF [orientation] has once turned upright and fitted into
     * [maxSide]: (width, height) as shown.
     */
    fun uprightSize(width: Int, height: Int, orientation: Int, maxSide: Int = MAX_SIDE): Pair<Int, Int> {
        val sideways = orientation in SIDEWAYS
        val shownWidth = if (sideways) height else width
        val shownHeight = if (sideways) width else height
        val scale = minOf(1.0, maxSide.toDouble() / maxOf(shownWidth, shownHeight))
        return maxOf(1, Math.round(shownWidth * scale).toInt()) to maxOf(1, Math.round(shownHeight * scale).toInt())
    }

    private val SIDEWAYS = setOf(ExifInterface.ORIENTATION_TRANSPOSE, ExifInterface.ORIENTATION_ROTATE_90,
        ExifInterface.ORIENTATION_TRANSVERSE, ExifInterface.ORIENTATION_ROTATE_270)

    private fun uprightJpeg(file: File): ByteArray {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw IOException("The photo could not be read")
        val orientation = runCatching {
            ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        val (shownWidth, shownHeight) = uprightSize(bounds.outWidth, bounds.outHeight, orientation)
        val sideways = orientation in SIDEWAYS
        val storedWidth = if (sideways) shownHeight else shownWidth
        val storedHeight = if (sideways) shownWidth else shownHeight
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= storedWidth && bounds.outHeight / (sample * 2) >= storedHeight) sample *= 2
        val decoded = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: throw IOException("The photo could not be read")
        val matrix = Matrix().apply {
            postScale(storedWidth / decoded.width.toFloat(), storedHeight / decoded.height.toFloat())
            when (orientation) {
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> postScale(-1f, 1f)
                ExifInterface.ORIENTATION_ROTATE_180 -> postRotate(180f)
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> { postRotate(180f); postScale(-1f, 1f) }
                ExifInterface.ORIENTATION_TRANSPOSE -> { postRotate(90f); postScale(-1f, 1f) }
                ExifInterface.ORIENTATION_ROTATE_90 -> postRotate(90f)
                ExifInterface.ORIENTATION_TRANSVERSE -> { postRotate(-90f); postScale(-1f, 1f) }
                ExifInterface.ORIENTATION_ROTATE_270 -> postRotate(-90f)
            }
        }
        val upright = if (matrix.isIdentity) decoded else
            Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true).also { if (it !== decoded) decoded.recycle() }
        return ByteArrayOutputStream().use { output ->
            upright.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, output)
            upright.recycle()
            output.toByteArray()
        }
    }
}
