// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.data.review

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException

/**
 * Makes a feedback picture (document-feedback.md §12) from a photo the camera took or a picture
 * from the gallery: turned upright as the camera meant it, at most [FeedbackPictures.MAX_SIDE]
 * pixels on its longer side, JPEG unless it came as a PNG, and kept by [FeedbackPictures]. Runs off
 * the main thread.
 */
object FeedbackPictureImport {
    /** What is read of one source file: a phone photo is far below it. */
    private const val MAX_SOURCE_BYTES = 80L * 1024 * 1024

    /** The picture at [uri] (the camera's file or the photo picker's answer). */
    fun import(context: Context, uri: Uri): DocumentFeedback.Picture {
        val source = File.createTempFile("picture-", ".source", context.cacheDir)
        try {
            val input = context.contentResolver.openInputStream(uri) ?: throw IOException("The picture could not be read.")
            input.use { stream ->
                source.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val read = stream.read(buffer)
                        if (read < 0) break
                        total += read
                        if (total > MAX_SOURCE_BYTES) throw IOException("The picture is too large.")
                        output.write(buffer, 0, read)
                    }
                }
            }
            return import(source)
        } finally {
            source.delete()
        }
    }

    /** The picture in [source], a file on this phone. */
    fun import(source: File): DocumentFeedback.Picture {
        val header = ByteArray(8)
        val headerLength = source.inputStream().use { input ->
            var count = 0
            while (count < header.size) {
                val read = input.read(header, count, header.size - count)
                if (read < 0) break
                count += read
            }
            count
        }
        val mediaType = FeedbackPictures.mediaTypeFor(header.copyOf(headerLength))
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(source.path, bounds)
        val width = bounds.outWidth
        val height = bounds.outHeight
        if (width <= 0 || height <= 0) throw IOException("This is not a picture Thoughts can read.")
        // Cameras often store the photo sideways and say in its EXIF how to turn it.
        val orientation = runCatching {
            ExifInterface(source.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        val sideways = orientation in setOf(ExifInterface.ORIENTATION_TRANSPOSE, ExifInterface.ORIENTATION_ROTATE_90,
            ExifInterface.ORIENTATION_TRANSVERSE, ExifInterface.ORIENTATION_ROTATE_270)
        val (uprightWidth, uprightHeight) = FeedbackPictures.scaledSize(if (sideways) height else width, if (sideways) width else height)
        // The same size before it is turned.
        val storedWidth = if (sideways) uprightHeight else uprightWidth
        val storedHeight = if (sideways) uprightWidth else uprightHeight
        val decoded = BitmapFactory.decodeFile(source.path, BitmapFactory.Options().apply {
            inSampleSize = FeedbackPictures.sampleSize(width, height, storedWidth, storedHeight)
        }) ?: throw IOException("This is not a picture Thoughts can read.")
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
        var picture = if (matrix.isIdentity) decoded else Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
        val png = mediaType == DocumentFeedback.MEDIA_PNG
        // A JPEG has no transparency: what was transparent shows white, not black.
        if (!png && picture.hasAlpha()) {
            val opaque = Bitmap.createBitmap(picture.width, picture.height, Bitmap.Config.ARGB_8888)
            Canvas(opaque).apply {
                drawColor(Color.WHITE)
                drawBitmap(picture, 0f, 0f, null)
            }
            picture = opaque
        }
        val bytes = ByteArrayOutputStream().use { output ->
            check(picture.compress(if (png) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG,
                if (png) 100 else FeedbackPictures.JPEG_QUALITY, output)) { "The picture could not be saved." }
            output.toByteArray()
        }
        return DocumentFeedback.Picture(FeedbackPictures.put(bytes), mediaType, picture.width, picture.height)
    }
}
