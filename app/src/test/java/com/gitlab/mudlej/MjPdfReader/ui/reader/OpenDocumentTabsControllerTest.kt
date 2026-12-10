// Written by Mudlej. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenDocumentTabsControllerTest {

    private val readerClass = "com.gitlab.mudlej.MjPdfReader.ui.reader.MainActivity"

    @Test
    fun keepsOnlyLiveReaderTasksInNewestFirstOpeningOrder() {
        val tabs = buildOpenDocumentTabs(
            snapshots = listOf(
                task(29, readerClass, "file:///documents/ideas.pdf"),
                task(
                    25,
                    "com.gitlab.mudlej.MjPdfReader.ui.home.HomeActivity",
                    null,
                    topActivityClassName = "com.gitlab.mudlej.MjPdfReader.ui.home.HomeActivity",
                ),
                task(28, readerClass, "file:///documents/clips.pdf"),
                task(
                    27,
                    readerClass,
                    "file:///documents/template.pdf",
                    topActivityClassName =
                        "com.gitlab.mudlej.MjPdfReader.ui.text_mode.TextModeActivity",
                ),
                task(15, null, "file:///documents/old-snapshot.pdf"),
            ),
            currentTaskId = 29,
            readerActivityClassName = readerClass,
        )

        assertEquals(listOf(29, 28, 27), tabs.map { it.taskId })
        assertEquals(listOf("ideas.pdf", "clips.pdf", "template.pdf"), tabs.map { it.title })
        assertTrue(tabs[0].isCurrent)
        assertFalse(tabs[1].isCurrent)
        assertFalse(tabs[2].isCurrent)
    }

    @Test
    fun removesDuplicateTaskSnapshots() {
        val tabs = buildOpenDocumentTabs(
            snapshots = listOf(
                task(28, readerClass, "file:///documents/clips.pdf"),
                task(28, readerClass, "file:///documents/clips.pdf"),
            ),
            currentTaskId = 28,
            readerActivityClassName = readerClass,
        )

        assertEquals(1, tabs.size)
    }

    @Test
    fun decodesFilenameWithoutTreatingPlusAsSpace() {
        assertEquals(
            "ideas and math+clip.pdf",
            documentTabTitle("content://documents/ideas%20and%20math+clip.pdf?version=2"),
        )
    }

    @Test
    fun currentTabFollowsInPlaceDocumentSwap() {
        // Review can advance from the stochastic-distillation card to a card in another PDF
        // without launching a new task, so baseIntent.data still names the first document.
        val tabs = buildOpenDocumentTabs(
            snapshots = listOf(
                task(
                    29,
                    readerClass,
                    "file:///documents/course-notes.pdf",
                    taskLabel = "course-notes.pdf",
                ),
            ),
            currentTaskId = 29,
            readerActivityClassName = readerClass,
            currentDocument = CurrentDocumentSnapshot(
                uri = "file:///documents/nvidia-academic-grant.pdf",
                title = "nvidia-academic-grant.pdf",
            ),
        )

        assertEquals(1, tabs.size)
        assertEquals("nvidia-academic-grant.pdf", tabs[0].title)
        assertEquals("file:///documents/nvidia-academic-grant.pdf", tabs[0].documentUri)
        assertTrue(tabs[0].isCurrent)
    }

    @Test
    fun liveCurrentDocumentWinsOverStaleTaskLabel() {
        val tabs = buildOpenDocumentTabs(
            snapshots = listOf(
                task(29, readerClass, "file:///documents/old.pdf", taskLabel = "old.pdf"),
            ),
            currentTaskId = 29,
            readerActivityClassName = readerClass,
            currentDocument = CurrentDocumentSnapshot(
                uri = "file:///documents/new.pdf",
                title = "new.pdf",
            ),
        )

        assertEquals("new.pdf", tabs.single().title)
    }

    @Test
    fun backgroundTabUsesUpdatedTaskLabelAfterInPlaceSwap() {
        val tabs = buildOpenDocumentTabs(
            snapshots = listOf(
                task(29, readerClass, "file:///documents/current.pdf"),
                task(
                    28,
                    readerClass,
                    "file:///documents/original.pdf",
                    taskLabel = "swapped-in.pdf",
                ),
            ),
            currentTaskId = 29,
            readerActivityClassName = readerClass,
            currentDocument = CurrentDocumentSnapshot(
                uri = "file:///documents/current.pdf",
                title = "current.pdf",
            ),
        )

        assertEquals(listOf(29, 28), tabs.map { it.taskId })
        assertEquals(listOf("current.pdf", "swapped-in.pdf"), tabs.map { it.title })
    }

    @Test
    fun fallsBackToLaunchUriWhenNoLiveTitleIsKnown() {
        val tabs = buildOpenDocumentTabs(
            snapshots = listOf(
                task(29, readerClass, "file:///documents/legacy.pdf", taskLabel = "  "),
            ),
            currentTaskId = 29,
            readerActivityClassName = readerClass,
            currentDocument = CurrentDocumentSnapshot(uri = null, title = "  "),
        )

        assertEquals("legacy.pdf", tabs.single().title)
    }

    @Test
    fun doesNotInventTabForTaskWithoutLaunchUri() {
        // The live document only retitles an existing tab; it never adds a task that
        // was opened without a document intent.
        val tabs = buildOpenDocumentTabs(
            snapshots = listOf(task(29, readerClass, null)),
            currentTaskId = 29,
            readerActivityClassName = readerClass,
            currentDocument = CurrentDocumentSnapshot(
                uri = "file:///documents/picked.pdf",
                title = "picked.pdf",
            ),
        )

        assertTrue(tabs.isEmpty())
    }

    @Test
    fun fallsBackToWholeUriWhenItHasNoFilename() {
        assertEquals("content://documents", documentTabTitle("content://documents"))
    }

    @Test
    fun closingOnlyCurrentTabReturnsToLibrary() {
        val current = openTab(29, isCurrent = true)

        assertTrue(shouldReturnToLibraryAfterClosing(listOf(current), current))
    }

    @Test
    fun closingCurrentTabWithAnotherDocumentDoesNotReturnToLibrary() {
        val other = openTab(28, isCurrent = false)
        val current = openTab(29, isCurrent = true)

        assertFalse(shouldReturnToLibraryAfterClosing(listOf(other, current), current))
    }

    @Test
    fun closingBackgroundTabDoesNotReturnToLibrary() {
        val other = openTab(28, isCurrent = false)
        val current = openTab(29, isCurrent = true)

        assertFalse(shouldReturnToLibraryAfterClosing(listOf(other, current), other))
    }

    @Test
    fun closingOlderCurrentTabRevealsPreviousTab() {
        val current = openTab(28, isCurrent = true)
        val newer = openTab(29, isCurrent = false)

        assertEquals(newer, replacementTabAfterClosing(listOf(newer, current), current))
    }

    @Test
    fun closingNewestCurrentTabRevealsNextTab() {
        val older = openTab(28, isCurrent = false)
        val current = openTab(29, isCurrent = true)

        assertEquals(older, replacementTabAfterClosing(listOf(current, older), current))
    }

    @Test
    fun closingOnlyOrBackgroundTabHasNoReplacement() {
        val background = openTab(28, isCurrent = false)
        val current = openTab(29, isCurrent = true)

        assertEquals(null, replacementTabAfterClosing(listOf(current), current))
        assertEquals(null, replacementTabAfterClosing(listOf(background, current), background))
    }

    @Test
    fun switchingTabsDismissesCurrentUiBeforeMovingTargetTaskToFront() {
        val operations = mutableListOf<String>()

        switchOpenDocumentTask(
            dismissCurrentDocumentUi = { operations += "dismiss" },
            moveTargetTaskToFront = { operations += "move" },
        )

        assertEquals(listOf("dismiss", "move"), operations)
    }

    @Test
    fun sideActionsUseDisplayedOrderAndNeverCloseAnchor() {
        val tabs = listOf(openTab(29, false), openTab(28, true), openTab(27, false))
        assertEquals(listOf(tabs[0]), tabsOnSide(tabs, tabs[1], left = true))
        assertEquals(listOf(tabs[2]), tabsOnSide(tabs, tabs[1], left = false))
        assertTrue(tabsOnSide(tabs, tabs.first(), left = true).isEmpty())
        assertTrue(tabsOnSide(tabs, tabs.last(), left = false).isEmpty())
        assertTrue(tabsOnSide(tabs, openTab(99, false), left = true).isEmpty())
    }

    @Test
    fun copiedPathDecodesLocalFilesAndPreservesProviderUris() {
        assertEquals("/documents/a b+c.pdf", documentTabPath("file:///documents/a%20b+c.pdf"))
        val provider = "content://documents/tree/primary%3Adocs/document/primary%3Adocs%2Fa.pdf"
        assertEquals(provider, documentTabPath(provider))
    }

    private fun openTab(taskId: Int, isCurrent: Boolean) = OpenDocumentTab(
        taskId = taskId,
        documentUri = "file:///documents/$taskId.pdf",
        title = "$taskId.pdf",
        isCurrent = isCurrent,
    )

    @Test
    fun agentNotesAreTabsNextToTheDocumentsTitledByTheirTaskLabel() {
        val noteClass = "com.gitlab.mudlej.MjPdfReader.ui.agentnotes.AgentNoteActivity"
        val tabs = buildOpenDocumentTabs(
            snapshots = listOf(
                task(31, noteClass, "thoughts-agent-note://note/n-1", taskLabel = "Your drill example"),
                task(30, readerClass, "file:///documents/MiMo.pdf"),
                task(29, noteClass, null),
            ),
            currentTaskId = 31,
            readerActivityClassName = readerClass,
            noteActivityClassName = noteClass,
        )

        assertEquals(listOf(31, 30), tabs.map { it.taskId })
        assertEquals(listOf("Your drill example", "MiMo.pdf"), tabs.map { it.title })
        assertTrue(tabs[0].isCurrent)
        assertTrue(isAgentNoteTab(tabs[0].documentUri))
        assertFalse(isAgentNoteTab(tabs[1].documentUri))
    }

    @Test
    fun htmlPagesAreTabsNextToTheDocumentsTitledByTheirTaskLabel() {
        val pageClass = "com.gitlab.mudlej.MjPdfReader.ui.html.HtmlAttachmentActivity"
        val tabs = buildOpenDocumentTabs(
            snapshots = listOf(
                task(33, pageClass, "thoughts-html-page:docs-example-a1b2c3/tex/support/html/demo.html", taskLabel = "demo.html"),
                task(32, readerClass, "file:///documents/MiMo.pdf"),
                // Opened in the browser: no page of its own, no tab.
                task(31, pageClass, null),
                // Home's task, with a page shown over it the old way: no tab.
                task(30, "com.gitlab.mudlej.MjPdfReader.ui.home.HomeActivity", null, topActivityClassName = pageClass),
            ),
            currentTaskId = 32,
            readerActivityClassName = readerClass,
            pageActivityClassName = pageClass,
        )

        assertEquals(listOf(33, 32), tabs.map { it.taskId })
        assertEquals(listOf("demo.html", "MiMo.pdf"), tabs.map { it.title })
        assertTrue(tabs[1].isCurrent)
        assertTrue(isHtmlPageTab(tabs[0].documentUri))
        assertFalse(isHtmlPageTab(tabs[1].documentUri))
        assertFalse(isAgentNoteTab(tabs[0].documentUri))
    }

    @Test
    fun livePagesAreTabsTitledByTheirPageOrTheirHost() {
        val liveClass = "com.gitlab.mudlej.MjPdfReader.ui.html.LivePageActivity"
        val snapshots = listOf(
            task(44, liveClass, livePageTabUri("https://example.org/notes/curves?run=7#:~:text=loss"), taskLabel = "Training curves"),
            // No title reported yet: the host.
            task(43, liveClass, livePageTabUri("http://127.0.0.1:8770/"), taskLabel = ""),
            task(42, readerClass, "file:///documents/MiMo.pdf"),
            // Opened without an address of its own (an older build's window): no tab.
            task(41, liveClass, null),
        )
        val tabs = buildOpenDocumentTabs(
            snapshots = snapshots,
            currentTaskId = 42,
            readerActivityClassName = readerClass,
            livePageActivityClassName = liveClass,
        )

        assertEquals(listOf(44, 43, 42), tabs.map { it.taskId })
        assertEquals(listOf("Training curves", "127.0.0.1", "MiMo.pdf"), tabs.map { it.title })
        assertEquals("thoughts-live-page:https://example.org/notes/curves?run=7", tabs[0].documentUri)
        assertTrue(tabs[2].isCurrent)
        assertTrue(isLivePageTab(tabs[0].documentUri))
        assertTrue(isWebPageTab(tabs[1].documentUri))
        assertFalse(isHtmlPageTab(tabs[0].documentUri))
        assertFalse(isAgentNoteTab(tabs[0].documentUri))
        assertFalse(isLivePageTab(tabs[2].documentUri))
        // A screen that does not list live pages leaves them out.
        assertEquals(listOf(42), buildOpenDocumentTabs(snapshots, 42, readerClass).map { it.taskId })
    }

    @Test
    fun aLivePageTabIsItsAddressWithoutTheTextDirective() {
        assertEquals("thoughts-live-page:https://example.org/a#intro", livePageTabUri("https://example.org/a#intro"))
        // Another passage of the same page is the same tab.
        assertEquals(livePageTabUri("https://example.org/a"), livePageTabUri("https://example.org/a#:~:text=loss"))
        assertEquals("https://example.org/a?x=1", livePageTabAddress(livePageTabUri("https://example.org/a?x=1#:~:text=loss")))
        assertNull(livePageTabAddress("thoughts-html-page:docs-example-a1b2c3/tex/support/html/demo.html"))
        assertNull(livePageTabAddress(null))
        assertEquals("example.org", documentTabTitle(livePageTabUri("https://example.org/notes/curves")))
    }

    @Test
    fun webPagesAndNotesHaveNoPdfItemsInTheirTabMenu() {
        assertTrue(tabMenuHasPdfItems("file:///documents/MiMo.pdf"))
        assertFalse(tabMenuHasPdfItems(livePageTabUri("https://example.org/")))
        assertFalse(tabMenuHasPdfItems("thoughts-html-page:docs-example-a1b2c3/tex/support/html/demo.html"))
        assertFalse(tabMenuHasPdfItems("thoughts-agent-note:note-1"))
    }

    @Test
    fun aLivePageIsTitledByItsOwnTitleNeverByItsAddress() {
        assertEquals("Training curves", livePageTitle(" Training curves ", "http://127.0.0.1:8770/"))
        // A WebView reports the address while the page has no <title>.
        assertNull(livePageTitle("127.0.0.1:8770/", "http://127.0.0.1:8770/"))
        assertNull(livePageTitle("127.0.0.1:8770", "http://127.0.0.1:8770/"))
        assertNull(livePageTitle("http://127.0.0.1:8770/", "http://127.0.0.1:8770/"))
        assertNull(livePageTitle("https://example.org/other", null))
        assertNull(livePageTitle("about:blank", "https://example.org/"))
        assertNull(livePageTitle("  ", "https://example.org/"))
        assertNull(livePageTitle(null, "https://example.org/"))
    }

    private fun task(
        taskId: Int,
        baseActivityClassName: String?,
        documentUri: String?,
        topActivityClassName: String? = baseActivityClassName,
        taskLabel: String? = null,
    ) = DocumentTaskSnapshot(taskId, baseActivityClassName, topActivityClassName, documentUri, taskLabel)
}
