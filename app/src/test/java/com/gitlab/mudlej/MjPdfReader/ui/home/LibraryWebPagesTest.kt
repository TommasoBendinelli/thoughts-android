// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.home

import com.gitlab.mudlej.MjPdfReader.data.html.HtmlAttachmentFile
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LibraryWebPagesTest {
    @get:Rule val folder = TemporaryFolder()

    private val id = "a".repeat(64)
    private val project = JsonParser.parseString("""{"id":"p","project_configuration":{"source_folders":[
        {"folder_id":"f1","path":".thoughts/projects/$id/default"},{"folder_id":"f2","path":"docs-notes-abc123"}]}}""").asJsonObject

    private fun page(path: String) = LibraryWebPage(path, path.substringAfterLast('/'), null, 1)

    @Test fun aProjectListsThePagesOfItsFoldersAlphabeticallyByTitle() {
        val pages = listOf(
            page("docs-notes-abc123/tex/support/html/b.html"),
            page("docs-notes-abc123/tex/support/html/a.html"),
            page(".thoughts/projects/$id/default/tex/support/html/z.html"),
            page("docs-other-def456/tex/support/html/c.html"),
            page("docs-notes-abc123/tex/support/html/nested/d.html"),
            page("docs-notes-abc123/tex/source/e.html"),
            LibraryWebPage("docs-notes-abc123/tex/support/html/x.html", "Map of results", null, 1),
        )
        // Across the Project's folders, by the titles the rows show, as on the desktop.
        assertEquals(listOf("docs-notes-abc123/tex/support/html/a.html", "docs-notes-abc123/tex/support/html/b.html",
            "docs-notes-abc123/tex/support/html/x.html", ".thoughts/projects/$id/default/tex/support/html/z.html"),
            libraryWebPagesOf(project, pages).map { it.path })
    }

    @Test fun theDefaultFolderMatchesInItsOldSpelling() {
        val old = page(".thoughts/projects/$id/documents/tex/support/html/old.html")
        assertEquals(listOf(old), libraryWebPagesOf(project, listOf(old)))
    }

    @Test fun aProjectWithoutFoldersHasNoPages() {
        val bare = JsonParser.parseString("""{"id":"p"}""").asJsonObject
        assertEquals(emptyList<LibraryWebPage>(), libraryWebPagesOf(bare, listOf(page("docs-notes-abc123/tex/support/html/a.html"))))
    }

    @Test fun theTitleIsTheFirstTitleElementSimplified() {
        assertEquals("Prompt page & more", libraryWebPageTitle("<html><head><TITLE lang=en>\n  Prompt page\n &amp; more </title></head>"))
        assertNull(libraryWebPageTitle("<html><head></head><body>No title</body></html>"))
        assertNull(libraryWebPageTitle("<title>   </title>"))
    }

    @Test fun anEmbeddedPageIsNamedByItsTitleOrItsFile() {
        val titled = folder.newFile("titled.html").apply { writeText("<html><head><title>Course prompts</title></head><body></body></html>") }
        val untitled = folder.newFile("plot-middle.html").apply { writeText("<html><body>plot</body></html>") }
        val one = libraryWebPage(HtmlAttachmentFile("docs-notes-abc123/tex/support/html/titled.html", titled, "0".repeat(64)))
        assertEquals("Course prompts", one.title)
        assertFalse(one.live)
        assertEquals("plot-middle", libraryWebPage(HtmlAttachmentFile("docs-notes-abc123/tex/support/html/plot-middle.html", untitled, "1".repeat(64))).title)
    }

    @Test fun aLivePageIsNamedByItsTitleOrItsHost() {
        val stub = { title: String -> """<!doctype html><html><head><meta charset="utf-8"><title>$title</title>
<meta name="thoughts-live-page" content="https://journal.example.org/article/10.1000/x"></head><body></body></html>""" }
        val titled = folder.newFile("article.html").apply { writeText(stub("A journal article")) }
        val bare = folder.newFile("bare.html").apply { writeText(stub("")) }
        val one = libraryWebPage(HtmlAttachmentFile("docs-notes-abc123/tex/support/html/article.html", titled, "2".repeat(64)))
        assertTrue(one.live)
        assertEquals("A journal article", one.title)
        assertEquals("https://journal.example.org/article/10.1000/x", one.address)
        assertEquals("journal.example.org", libraryWebPage(HtmlAttachmentFile("docs-notes-abc123/tex/support/html/bare.html", bare, "3".repeat(64))).title)
    }
}
