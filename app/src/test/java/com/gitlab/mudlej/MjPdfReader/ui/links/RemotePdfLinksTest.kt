// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.links

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RemotePdfLinksTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun parsesThePageAndOptionalPoint() {
        assertEquals(RemotePdfLink("concepts_sdpo.pdf", 2, 72f, 387.437f),
            parseRemotePdfLink("thoughts-pdf-link:concepts_sdpo.pdf?page=2&x=72.000&y=387.437"))
        val pageOnly = parseRemotePdfLink("thoughts-pdf-link:concepts_sdpo.pdf?page=0")!!
        assertEquals(0, pageOnly.pageIndex)
        assertTrue(pageOnly.x.isNaN() && pageOnly.y.isNaN())
        assertFalse(pageOnly.hasPlace)
        assertTrue(parseRemotePdfLink("thoughts-pdf-link:a.pdf?page=1&y=-3.5")!!.x.isNaN())
    }

    @Test fun parsesThePassageOfAPlace() {
        val link = parseRemotePdfLink("thoughts-pdf-link:web-article.pdf?page=1&x=40&y=5210.5&rect=40,5190.25,412,5212")!!
        assertEquals(RemotePdfLink("web-article.pdf", 1, 40f, 5210.5f, PdfPointRect(40f, 5190.25f, 412f, 5212f)), link)
        assertTrue(link.hasPlace)
        // Corners in either order, an encoded comma, the parameters in another order.
        assertEquals(PdfPointRect(40f, 5190f, 412f, 5212f),
            parseRemotePdfLink("thoughts-pdf-link:a.pdf?rect=412%2C5212%2C40%2C5190&y=5210&page=1&x=40")!!.rect)
        // A passage alone is a place too.
        assertTrue(parseRemotePdfLink("thoughts-pdf-link:a.pdf?page=0&rect=1,2,3,4")!!.hasPlace)
        // A parameter this phone does not know is ignored.
        assertEquals(RemotePdfLink("a.pdf", 3, 10f, 20f), parseRemotePdfLink("thoughts-pdf-link:a.pdf?page=3&zoom=2&x=10&y=20"))
    }

    @Test fun aPassageWithoutAreaIsNotHighlighted() {
        val link = parseRemotePdfLink("thoughts-pdf-link:a.pdf?page=0&x=10&y=20&rect=10,20,10,40")!!
        assertNull(link.rect)
        assertEquals(10f, link.x)
        assertEquals(20f, link.y)
    }

    @Test fun aMalformedPlaceOpensOnlyThePage() {
        for (href in listOf(
            "thoughts-pdf-link:a.pdf?page=4&x=ten&y=20",
            "thoughts-pdf-link:a.pdf?page=4&x=10&y=",
            "thoughts-pdf-link:a.pdf?page=4&x=10&y=20&rect=1,2,3",
            "thoughts-pdf-link:a.pdf?page=4&x=10&y=20&rect=1,2,3,4,5",
            "thoughts-pdf-link:a.pdf?page=4&x=10&y=20&rect=1,2,3,NaN",
            "thoughts-pdf-link:a.pdf?page=4&x=10&y=20&rect=1,,3,4",
            "thoughts-pdf-link:a.pdf?page=4&x=10&x=11&y=20",
            "thoughts-pdf-link:a.pdf?page=4&x=1e400&y=20",
            "thoughts-pdf-link:a.pdf?page=4&x=Infinity&y=20",
        )) {
            assertEquals(href, RemotePdfLink("a.pdf", 4, Float.NaN, Float.NaN), parseRemotePdfLink(href))
        }
    }

    @Test fun rejectsPathsOtherSchemesAndAMissingPage() {
        assertNull(parseRemotePdfLink("thoughts-pdf-link:../secret.pdf?page=0"))
        assertNull(parseRemotePdfLink("thoughts-pdf-link:dir/a.pdf?page=0"))
        assertNull(parseRemotePdfLink("thoughts-pdf-link:a.txt?page=0"))
        assertNull(parseRemotePdfLink("https://example.org/a.pdf?page=0"))
        assertNull(parseRemotePdfLink("thoughts-pdf-link:a.pdf?x=1&y=2"))
        assertNull(parseRemotePdfLink("thoughts-pdf-link:a.pdf?page=one"))
        assertNull(parseRemotePdfLink("thoughts-pdf-link:a.pdf?page=1&page=2"))
        assertNull(parseRemotePdfLink(null))
    }

    @Test fun pdfPointsBecomeFractionsOfThePageFromItsTopLeft() {
        // A page of 600 × 8000 points: y counts up from the bottom, the page on screen down from its top.
        val passage = pdfPointRectOnPage(PdfPointRect(60f, 5800f, 540f, 6000f), 600f, 8000f)!!
        assertEquals(0.1f, passage.left, 1e-6f)
        assertEquals(0.9f, passage.right, 1e-6f)
        assertEquals(0.25f, passage.top, 1e-6f)
        assertEquals(0.275f, passage.bottom, 1e-6f)
        // Kept on the page; nothing when none of it is on the page or the page has no size.
        assertEquals(PageFractionRect(0.5f, 0f, 1f, 0.5f), pdfPointRectOnPage(PdfPointRect(300f, 400f, 700f, 900f), 600f, 800f))
        assertNull(pdfPointRectOnPage(PdfPointRect(700f, 10f, 800f, 20f), 600f, 800f))
        assertNull(pdfPointRectOnPage(PdfPointRect(1f, 2f, 3f, 4f), 0f, 800f))
    }

    @Test fun thePlaceOnThePage() {
        val link = RemotePdfLink("a.pdf", 1, 60f, 6000f, PdfPointRect(60f, 5800f, 540f, 6000f))
        val place = link.placeOnPage(600f, 8000f)!!
        assertEquals(0.1f, place.x, 1e-6f)
        assertEquals(0.25f, place.y, 1e-6f)
        assertEquals(0.25f, place.passage!!.top, 1e-6f)
        // The passage alone: its top left corner is the point.
        val fromPassage = link.copy(x = Float.NaN, y = Float.NaN).placeOnPage(600f, 8000f)!!
        assertEquals(0.1f, fromPassage.x, 1e-6f)
        assertEquals(0.25f, fromPassage.y, 1e-6f)
        // Only a height: the view stays where it is across.
        val heightOnly = RemotePdfLink("a.pdf", 0, Float.NaN, 600f).placeOnPage(600f, 800f)!!
        assertTrue(heightOnly.x.isNaN())
        assertEquals(0.25f, heightOnly.y, 1e-6f)
        assertNull(heightOnly.passage)
        // Off the page: kept on it.
        assertEquals(0f, RemotePdfLink("a.pdf", 0, -5f, 900f).placeOnPage(600f, 800f)!!.y, 0f)
        // Only the page: no place.
        assertNull(RemotePdfLink("a.pdf", 0, Float.NaN, Float.NaN).placeOnPage(600f, 800f))
        assertNull(link.placeOnPage(0f, 0f))
    }

    @Test fun opensOnlyInstalledPlainFilenames() {
        val directory = temporary.newFolder("current-pdfs")
        java.io.File(directory, "concepts_sdpo.pdf").writeText("%PDF")
        assertEquals("concepts_sdpo.pdf", installedRemotePdf(directory, "concepts_sdpo.pdf")?.name)
        assertNull(installedRemotePdf(directory, "missing.pdf"))
        assertNull(installedRemotePdf(directory, "../concepts_sdpo.pdf"))
    }
}
