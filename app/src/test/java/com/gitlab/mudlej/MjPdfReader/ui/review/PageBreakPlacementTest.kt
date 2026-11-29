// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.review

import com.gitlab.mudlej.MjPdfReader.data.review.ReviewCardFeedback.Region
import com.gitlab.mudlej.MjPdfReader.data.review.ReviewFeedbackAnchoring.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * A passage that runs on across a page break is quoted without the page number and running head
 * between the pages (reading-overlays.md, as the server places marks), so another version of the
 * PDF is searched without them too ([FeedbackAnswerText.withoutPageFurniture]).
 */
class PageBreakPlacementTest {
    private val displayedSha = "b".repeat(64)
    private val otherSha = "a".repeat(64)

    /** A line of [words] on [page] at ([left], [top]): each character 0.01 wide and 0.02 tall. */
    private data class Line(val page: Int, val words: String, val left: Float, val top: Float)

    /** Whole pages joined with "\n", each line ending with "\n", as [FeedbackAnswerText.build] gives them. */
    private fun answer(vararg pages: List<Line>): FeedbackAnswerText {
        val text = StringBuilder()
        val pageOf = ArrayList<Int>()
        val boxes = ArrayList<FloatArray?>()
        pages.forEachIndexed { index, lines ->
            if (index > 0) { text.append('\n'); pageOf += 0; boxes += null }
            for (line in lines) {
                line.words.forEachIndexed { at, character ->
                    text.append(character)
                    pageOf += line.page
                    val x = line.left + at * 0.01f
                    boxes += floatArrayOf(x, line.top, x + 0.01f, line.top + 0.02f)
                }
                text.append('\n'); pageOf += 0; boxes += null
            }
        }
        return FeedbackAnswerText(text.toString(), pageOf.toIntArray(), boxes)
    }

    private val page5 = listOf(Line(5, "Paper Title", 0.4f, 0.03f), Line(5, "body of page 5", 0.1f, 0.3f),
        Line(5, "the passage runs", 0.1f, 0.85f), Line(5, "5", 0.5f, 0.95f))
    private val page6 = listOf(Line(6, "Paper Title", 0.4f, 0.03f), Line(6, "on to the next page", 0.1f, 0.10f),
        Line(6, "body of page 6", 0.1f, 0.3f), Line(6, "6", 0.5f, 0.95f))
    private val anchor = listOf(Region(5, 0.1, 0.85, 0.3, 0.87), Region(6, 0.1, 0.1, 0.3, 0.12))

    private fun place(exact: String) = placeQuote(otherSha, anchor, exact, "", "", displayedSha, 10) { searched ->
        answer(*searched.map { mapOf(5 to page5, 6 to page6)[it].orEmpty() }.toTypedArray())
    }

    private fun near(expected: Double, actual: Double) = assertEquals(expected, actual, 1e-6)

    @Test fun aPassageAcrossAPageBreakIsFoundWithoutThePageNumberAndRunningHead() {
        val placed = place("the passage runs on to the next page")
        assertEquals(State.RELOCATED, placed.state)
        assertEquals(listOf(5, 6), placed.regions.map { it.page })
        near(0.85, placed.regions[0].top)
        near(0.10, placed.regions[1].top)
        near(0.29, placed.regions[1].right)
    }

    @Test fun aQuoteWithThemStillMatchesTheTextAsItIs() {
        val placed = place("the passage runs 5 Paper Title on to the next page")
        assertEquals(State.RELOCATED, placed.state)
        assertEquals(listOf(5, 5, 6, 6), placed.regions.map { it.page })
    }

    @Test fun onlyTheFurnitureBetweenThePagesIsLeftOut() {
        val bare = answer(page5, page6).withoutPageFurniture()
        assertEquals("Paper Title body of page 5 the passage runs on to the next page body of page 6 6",
            bare.text.split(Regex("\\s+")).filter(String::isNotEmpty).joinToString(" "))
        // The kept units keep their boxes: the page 6 line found in the bare text is drawn where it is.
        val start = bare.text.indexOf("on to")
        assertEquals(listOf(6), bare.lineRegions(start, start + 5).map { it.page })
        // One page alone: nothing between pages.
        val alone = answer(page5)
        assertSame(alone, alone.withoutPageFurniture())
    }

    @Test fun textCloseToTheFootAndAPageOfOneLineAreNotFurniture() {
        val page7 = listOf(Line(7, "body of page 7", 0.1f, 0.90f), Line(7, "ends near the foot", 0.1f, 0.925f))
        val page8 = listOf(Line(8, "Paper Title", 0.4f, 0.03f))
        val text = answer(page7, page8)
        assertSame(text, text.withoutPageFurniture())
    }
}
