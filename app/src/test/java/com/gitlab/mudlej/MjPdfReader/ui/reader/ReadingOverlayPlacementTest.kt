// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.reader

import com.gitlab.mudlej.MjPdfReader.R
import com.gitlab.mudlej.MjPdfReader.data.review.ReadingOverlays
import com.gitlab.mudlej.MjPdfReader.data.review.ReviewCardFeedback.Region
import com.gitlab.mudlej.MjPdfReader.data.review.ReviewFeedbackAnchoring.State
import com.gitlab.mudlej.MjPdfReader.pdf.PageCharMetrics
import com.gitlab.mudlej.MjPdfReader.ui.review.FeedbackAnswerText
import com.gitlab.mudlej.MjPdfReader.ui.review.FeedbackPageText
import com.gitlab.mudlej.MjPdfReader.ui.review.placeQuote
import com.gitlab.mudlej.MjPdfReader.ui.review.wholePages
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * reading-overlays.md §4 on the phone: a mark on the PDF on screen is drawn from its regions; on
 * another version its quote is searched near its pages as document feedback's is (document-feedback.md
 * §4); not found is "Not in this version". The Overlay tab lists found marks in page order, then the
 * others under their heading. Synthetic 200 × 100 pt pages with one line of text each.
 */
class ReadingOverlayPlacementTest {
    private val documentId = "c1e62ecc-2dfb-4259-97cc-e319b1186848"
    private val displayedSha = "b".repeat(64)
    private val otherSha = "a".repeat(64)

    private fun metrics(text: String): PageCharMetrics {
        val values = DoubleArray(text.length * 9)
        var x = 10.0
        text.forEachIndexed { index, character ->
            val base = index * 9
            val width = if (character == ' ') 2.0 else 4.0
            values[base] = x
            values[base + 1] = 76.0
            values[base + 2] = x + width
            values[base + 3] = 84.0
            values[base + 4] = 8.0
            values[base + 6] = character.code.toDouble()
            x += width + 1.0
        }
        return PageCharMetrics.fromRaw(values)!!
    }

    /** Ten pages: page 2 says the method, page 9 the passage moved there, the others filler. */
    private val pages = (1..10).associateWith { page ->
        FeedbackPageText(metrics(when (page) {
            2 -> "the method in short"
            9 -> "the quiet passage here"
            else -> "filler page $page"
        }), 200f, 100f)
    }

    private fun overlay(sha: String, vararg marks: Triple<String, String, Int>): ReadingOverlays.Overlay = ReadingOverlays.parse(JsonObject().apply {
        addProperty("schema_version", 1)
        addProperty("overlay_id", "5b0c1f6e-2a47-4d1e-9c3b-7e8f2a6d4c10")
        addProperty("title", "What to read")
        add("document", JsonObject().apply {
            addProperty("document_id", documentId); addProperty("pdf_sha256", sha); addProperty("filename", "paper.pdf")
        })
        add("author", JsonObject().apply { addProperty("agent", "claude") })
        add("marks", JsonArray().apply {
            marks.forEachIndexed { index, (kind, exact, page) ->
                add(JsonObject().apply {
                    addProperty("mark_id", "m${index + 1}")
                    addProperty("kind", kind)
                    addProperty("comment", "")
                    add("anchor", JsonObject().apply {
                        addProperty("version", 1)
                        add("quote", JsonObject().apply { addProperty("exact", exact); addProperty("prefix", ""); addProperty("suffix", "") })
                        add("pdf", JsonObject().apply {
                            addProperty("document_id", documentId)
                            addProperty("pdf_sha256", sha)
                            add("regions", JsonArray().apply {
                                add(JsonObject().apply {
                                    addProperty("page", page)
                                    add("rect", JsonArray().apply { listOf(0.1, 0.15 + index * 0.01, 0.6, 0.25).forEach(::add) })
                                })
                            })
                        })
                    })
                })
            }
        })
        addProperty("revision", 1)
        addProperty("created_at", "2026-11-19T17:30:00.000Z")
        addProperty("updated_at", "2026-11-19T17:30:00.000Z")
        addProperty("created_origin_id", "server-connector")
        addProperty("origin_id", "server-connector")
        addProperty("deleted", false)
    })!!

    private val searches = mutableListOf<List<Int>>()

    private fun place(mark: ReadingOverlays.Mark) = placeQuote(mark.pdfSha256, mark.regions, mark.exact, mark.prefix, mark.suffix,
        displayedSha, pages.size) { searched ->
        searches += searched
        FeedbackAnswerText.build(wholePages(searched)) { pages[it] }
    }

    @Test fun aMarkOnThePdfOnScreenIsDrawnFromItsRegions() {
        val mark = overlay(displayedSha, Triple("read", "anything at all", 4)).marks.single()
        val placed = place(mark)
        assertEquals(State.EXACT, placed.state)
        assertEquals(mark.regions, placed.regions)
        assertEquals(emptyList<List<Int>>(), searches) // no page text is read
    }

    @Test fun onAnotherVersionTheQuoteIsFoundNearItsPages() {
        val mark = overlay(otherSha, Triple("skim", "quiet passage", 7)).marks.single()
        val placed = place(mark)
        assertEquals(State.RELOCATED, placed.state)
        assertEquals(listOf(listOf(7), (4..10).toList()), searches) // its page, then three around it
        val line = placed.regions.single()
        assertEquals(9, line.page)
        assertTrue(line.top > 0.15 && line.bottom < 0.25)
    }

    @Test fun aQuoteNotFoundIsNotInThisVersion() {
        val far = overlay(otherSha, Triple("skip", "quiet passage", 2)).marks.single() // page 9 is 7 pages away
        assertEquals(State.ORPHANED, place(far).state)
        assertEquals(emptyList<Region>(), place(far).regions)
        val gone = overlay(otherSha, Triple("note", "a sentence the new version dropped", 9)).marks.single()
        assertEquals(State.ORPHANED, place(gone).state)
    }

    @Test fun theTabListsFoundMarksInPageOrderThenTheOthers() {
        val overlay = overlay(otherSha, Triple("read", "quiet passage", 9), Triple("skip", "dropped", 5),
            Triple("skim", "the method", 2), Triple("note", "filler page 4", 4))
        val placed = overlay.marks.associate { it.id to place(it).regions }
        val ordered = readingOverlayMarksInPageOrder(overlay) { placed[it.id] }!!
        assertEquals(listOf("m3", "m4", "m1", "m2"), ordered.map { it.mark.id })
        assertEquals(listOf(true, true, true, false), ordered.map { it.inThisVersion })
        // While a mark is still being searched there is no list yet.
        assertNull(readingOverlayMarksInPageOrder(overlay) { if (it.id == "m2") null else placed[it.id] })

        val entry = ReadingOverlayEntry(overlay, shown = true, marks = ordered, placed = true)
        val rows = readingOverlayRows(listOf(entry))
        assertEquals(listOf("head", "m3", "m4", "m1", "heading", "m2"), rows.map { row ->
            when (row) {
                is ReadingOverlayRow.Head -> "head"
                is ReadingOverlayRow.MarkRow -> row.placed.mark.id
                is ReadingOverlayRow.Heading -> "heading"
            }
        })
        assertEquals(R.string.reading_overlays_not_in_version, (rows[4] as ReadingOverlayRow.Heading).textRes)
        // Being searched: the head and a note that it is.
        val searching = readingOverlayRows(listOf(entry.copy(marks = emptyList(), placed = false)))
        assertEquals(2, searching.size)
        assertEquals(R.string.reading_overlays_loading, (searching[1] as ReadingOverlayRow.Heading).textRes)
        // All found: no heading.
        assertTrue(readingOverlayRows(listOf(entry.copy(marks = ordered.take(3)))).none { it is ReadingOverlayRow.Heading })
    }
}
