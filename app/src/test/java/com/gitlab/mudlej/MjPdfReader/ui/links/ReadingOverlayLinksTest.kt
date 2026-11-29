// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.links

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** reading-overlays.md §3.1 `open_url` and §4: a link opens the document on the Overlay tab, on one overlay. */
class ReadingOverlayLinksTest {
    private val document = "c1e62ecc-2dfb-4259-97cc-e319b1186848"
    private val overlay = "5b0c1f6e-2a47-4d1e-9c3b-7e8f2a6d4c10"
    private val expected = ReadingOverlayLink(document, overlay)

    @Test fun theServersOpenUrlIsAccepted() {
        assertEquals(expected, parseReadingOverlayLink("thoughts://open/document?document_id=$document&overlay=$overlay"))
        assertEquals(expected, parseReadingOverlayLink("thoughts://open/document?overlay=$overlay&document_id=$document"))
        assertEquals(expected, parseReadingOverlayLink(" thoughts://open/document?document_id=${document.uppercase()}&overlay=$overlay "))
    }

    @Test fun theDocumentLinkFormWithTheIdInThePathIsAcceptedToo() {
        assertEquals(expected, parseReadingOverlayLink("thoughts://open/document/$document?overlay=$overlay"))
        // A page link with an overlay: the page and version are not needed.
        assertEquals(expected, parseReadingOverlayLink("thoughts://open/document/$document?page=2&first=1&version=${"a".repeat(64)}&overlay=$overlay"))
        assertEquals(expected, parseReadingOverlayLink("https://thoughts.example.org/open/document/$document?overlay=$overlay", setOf("thoughts.example.org")))
    }

    @Test fun otherLinksAreNotOverlayLinks() {
        // No overlay: a document or page link, handled as before.
        assertNull(parseReadingOverlayLink("thoughts://open/document/$document?page=2&first=1&version=${"a".repeat(64)}"))
        assertNull(parseReadingOverlayLink("thoughts://open/document?document_id=$document"))
        // No document, ids that are not UUIDs, a parameter twice, two documents that differ.
        assertNull(parseReadingOverlayLink("thoughts://open/document?overlay=$overlay"))
        assertNull(parseReadingOverlayLink("thoughts://open/document?document_id=$document&overlay=m1"))
        assertNull(parseReadingOverlayLink("thoughts://open/document?document_id=x&overlay=$overlay"))
        assertNull(parseReadingOverlayLink("thoughts://open/document?document_id=$document&overlay=$overlay&overlay=$overlay"))
        assertNull(parseReadingOverlayLink("thoughts://open/document/$document?document_id=0b5c4c4e-7a8e-4d7b-9a51-1f1f2f3f4f5f&overlay=$overlay"))
        // Other hosts, schemes and paths.
        assertNull(parseReadingOverlayLink("https://thoughts.example.org/open/document/$document?overlay=$overlay"))
        assertNull(parseReadingOverlayLink("https://example.com/open/document/$document?overlay=$overlay", setOf("thoughts.example.org")))
        assertNull(parseReadingOverlayLink("thoughts://connect/document?document_id=$document&overlay=$overlay"))
        assertNull(parseReadingOverlayLink("thoughts://open/agent-notes?document_id=$document&overlay=$overlay"))
        assertNull(parseReadingOverlayLink("thoughts-pdf-link:paper.pdf?page=2"))
        assertNull(parseReadingOverlayLink(null))
        assertNull(parseReadingOverlayLink("not a link"))
    }
}
