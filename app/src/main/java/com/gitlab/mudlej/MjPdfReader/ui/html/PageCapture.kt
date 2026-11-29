// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.html

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.PixelCopy
import android.view.View
import com.gitlab.mudlej.MjPdfReader.data.review.FeedbackPictures

/**
 * What a page's view shows now, at most [FeedbackPictures.MAX_SIDE] pixels on its longer side, for
 * the picture of a feedback record made on the page (a live page, html-live-pages.md §2.1, or an
 * embedded HTML page of a folder); [done] gets null when it cannot be copied. It is copied from the
 * window (PixelCopy has what WebView draws in hardware) and drawn in software when that fails. The
 * selection's toolbar and handles are windows of their own and are not in it.
 */
internal fun capturePage(view: View, done: (Bitmap?) -> Unit) {
    val window = activityOf(view.context)?.window
    if (view.width <= 0 || view.height <= 0 || window == null || !view.isAttachedToWindow) return done(null)
    val (targetWidth, targetHeight) = FeedbackPictures.scaledSize(view.width, view.height)
    val bitmap = runCatching { Bitmap.createBitmap(targetWidth, targetHeight, Bitmap.Config.ARGB_8888) }.getOrNull()
        ?: return done(null)
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return done(drawn(view, bitmap))
    val location = IntArray(2)
    view.getLocationInWindow(location)
    val source = Rect(location[0], location[1], location[0] + view.width, location[1] + view.height)
    try {
        PixelCopy.request(window, source, bitmap, { result ->
            if (result == PixelCopy.SUCCESS) done(bitmap) else done(drawn(view, bitmap))
        }, Handler(Looper.getMainLooper()))
    } catch (error: IllegalArgumentException) {
        Log.i(TAG, "the page could not be copied: ${error.message}")
        done(drawn(view, bitmap))
    }
}

/** [view] drawn into [bitmap] in software (when the window could not be copied), or null. */
private fun drawn(view: View, bitmap: Bitmap): Bitmap? = runCatching {
    bitmap.eraseColor(android.graphics.Color.WHITE)
    val canvas = Canvas(bitmap)
    canvas.scale(bitmap.width / view.width.toFloat(), bitmap.height / view.height.toFloat())
    canvas.translate(-view.scrollX.toFloat(), -view.scrollY.toFloat())
    view.draw(canvas)
    bitmap
}.getOrElse {
    Log.i(TAG, "the page could not be drawn: ${it.message}")
    bitmap.recycle()
    null
}

private tailrec fun activityOf(context: Context?): Activity? = when (context) {
    is Activity -> context
    is ContextWrapper -> activityOf(context.baseContext)
    else -> null
}

private const val TAG = "ThoughtsPageCapture"
