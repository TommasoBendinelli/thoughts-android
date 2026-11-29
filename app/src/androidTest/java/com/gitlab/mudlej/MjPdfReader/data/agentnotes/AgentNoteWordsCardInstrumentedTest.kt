// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.data.agentnotes

import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The card a note of words alone shows (agent_note_text_pages_v1): a PNG with its words drawn. */
@RunWith(AndroidJUnit4::class)
class AgentNoteWordsCardInstrumentedTest {
    @Test fun theWordsAreDrawnOnAWhiteCardAsWideAsAPage() {
        val png = AgentNoteWordsCard.png("A question", "Why does the reward drop after step 200?\nOn the GRPO run, with the judge.")
        val bitmap = BitmapFactory.decodeByteArray(png, 0, png.size)
        assertEquals(1200, bitmap.width)
        assertTrue(bitmap.height >= 600)
        assertEquals(Color.WHITE, bitmap.getPixel(5, 5))
        var dark = 0
        for (y in 0 until minOf(bitmap.height, 400) step 2) for (x in 0 until bitmap.width step 2) {
            if (Color.red(bitmap.getPixel(x, y)) < 100) dark++
        }
        assertTrue("the title and words are drawn ($dark dark pixels)", dark > 500)
        // Long words grow the card, up to its limit.
        val long = AgentNoteWordsCard.png("", "word ".repeat(4000))
        val tall = BitmapFactory.decodeByteArray(long, 0, long.size)
        assertTrue(tall.height in 1500..6000)
    }
}
