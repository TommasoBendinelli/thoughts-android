// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.data.agentnotes

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import java.io.ByteArrayOutputStream

/**
 * The picture of a note of words alone (the desktop's New Note with no document open, server
 * agent_note_text_pages_v1, 29 Nov 2026): its title in bold over its words, black on white, as wide
 * as a page the phone sends. The note screen draws on it and shows it in the list like any picture.
 */
object AgentNoteWordsCard {
    private const val WIDTH = 1200
    private const val MARGIN = 72
    private const val MAX_HEIGHT = 6000

    fun png(title: String, words: String): ByteArray {
        val textWidth = WIDTH - 2 * MARGIN
        val titlePaint = TextPaint(TextPaint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = 54f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val wordsPaint = TextPaint(TextPaint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(0x22, 0x22, 0x22)
            textSize = 44f
        }
        val titleLayout = title.trim().takeIf { it.isNotEmpty() }?.let { layout(it, titlePaint, textWidth) }
        val wordsLayout = words.trim().takeIf { it.isNotEmpty() }?.let { layout(it, wordsPaint, textWidth) }
        val gap = if (titleLayout != null && wordsLayout != null) 36 else 0
        val content = (titleLayout?.height ?: 0) + gap + (wordsLayout?.height ?: 0)
        val height = (content + 2 * MARGIN).coerceIn(WIDTH / 2, MAX_HEIGHT)
        val bitmap = Bitmap.createBitmap(WIDTH, height, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.WHITE)
            canvas.translate(MARGIN.toFloat(), MARGIN.toFloat())
            titleLayout?.let {
                it.draw(canvas)
                canvas.translate(0f, (it.height + gap).toFloat())
            }
            wordsLayout?.draw(canvas)
            return ByteArrayOutputStream().use { output ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
                output.toByteArray()
            }
        } finally {
            bitmap.recycle()
        }
    }

    private fun layout(text: String, paint: TextPaint, width: Int): StaticLayout =
        StaticLayout.Builder.obtain(text, 0, text.length, paint, width)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(0f, 1.25f)
            .build()
}
