// Written by Mudlej. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.reader

import android.app.ActivityManager
import android.content.ClipData
import android.content.ClipboardManager
import androidx.appcompat.widget.PopupMenu
import android.content.Intent
import android.os.Build
import android.util.Log
import android.view.View
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.TextViewCompat
import com.gitlab.mudlej.MjPdfReader.R
import com.gitlab.mudlej.MjPdfReader.ui.home.HomeActivity
import com.google.android.material.tabs.TabLayout
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.gitlab.mudlej.MjPdfReader.data.render.SourceLinkedPdfIndex
import com.gitlab.mudlej.MjPdfReader.data.render.PhoneRenderQueue
import com.gitlab.mudlej.MjPdfReader.data.sync.LibraryProjectStore
import com.gitlab.mudlej.MjPdfReader.data.sync.PendingChangesSignal
import com.google.gson.JsonArray
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class DocumentTaskSnapshot(
    val taskId: Int,
    val baseActivityClassName: String?,
    val topActivityClassName: String?,
    val documentUri: String?,
    val taskLabel: String? = null,
    val titleTarget: ReaderTitleTarget = ReaderTitleTarget(),
)

internal data class OpenDocumentTab(
    val taskId: Int,
    val documentUri: String,
    val title: String,
    val isCurrent: Boolean,
)

/**
 * The document currently displayed by this activity. A reader task can swap documents in place
 * (for example while reviewing cards), which leaves the task's original launch intent behind.
 */
internal data class CurrentDocumentSnapshot(
    val uri: String?,
    val title: String?,
    val titleTarget: ReaderTitleTarget = ReaderTitleTarget(),
    val pdfDocumentId: String? = null,
    /** The reader's 1-based page and page count, 0 when unknown; kept for "Copy for agent" from other tabs. */
    val page: Int = 0,
    val pages: Int = 0,
)

/** The data URI of an agent note in the notes window, which is one tab next to the reader's documents. */
internal const val AGENT_NOTE_TAB_SCHEME = "thoughts-agent-note"

internal fun isAgentNoteTab(uri: String?): Boolean = uri?.startsWith("$AGENT_NOTE_TAB_SCHEME:") == true

/** The data URI of an HTML page of the Library in its own window, which is one tab as a PDF is. */
internal const val HTML_PAGE_TAB_SCHEME = "thoughts-html-page"

internal fun isHtmlPageTab(uri: String?): Boolean = uri?.startsWith("$HTML_PAGE_TAB_SCHEME:") == true

/**
 * The data URI of a live web page in its own window (a live page of the Library or a note's web link,
 * protocol/html-live-pages.md), which is one tab as a PDF is: the address without a text directive,
 * so a link to another passage of an open page shows its tab.
 */
internal const val LIVE_PAGE_TAB_SCHEME = "thoughts-live-page"

internal fun isLivePageTab(uri: String?): Boolean = uri?.startsWith("$LIVE_PAGE_TAB_SCHEME:") == true

internal fun livePageTabUri(url: String): String =
    "$LIVE_PAGE_TAB_SCHEME:" + com.gitlab.mudlej.MjPdfReader.data.html.TextFragment.withoutDirective(url)

/** The address a live page tab shows, or null for another tab. */
internal fun livePageTabAddress(uri: String?): String? = uri?.takeIf(::isLivePageTab)?.removePrefix("$LIVE_PAGE_TAB_SCHEME:")

/** A web page, of the Library or live: not a PDF, so no PDF items in its tab menu. */
internal fun isWebPageTab(uri: String?): Boolean = isHtmlPageTab(uri) || isLivePageTab(uri)

/** Whether a tab's menu offers the PDF items (Copy for agent, the document's agent notes). */
internal fun tabMenuHasPdfItems(uri: String?): Boolean = !isAgentNoteTab(uri) && !isWebPageTab(uri)

/**
 * The tab title of a live page from the title its page reports, or null when it reports none (a
 * WebView reports the address itself while a page has no `<title>`).
 */
internal fun livePageTitle(reported: String?, url: String?): String? {
    val title = reported?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if (title.startsWith("http://", true) || title.startsWith("https://", true) || title.startsWith("about:", true)) return null
    val address = url?.substringAfter("://")?.trimEnd('/')
    if (address != null && title.trimEnd('/').equals(address, ignoreCase = true)) return null
    return title
}

/** What the tabs need from the screen showing them: a reader, or an agent note (which keeps the defaults). */
internal interface DocumentTabsHost {
    fun dismissPdfCommentSheet() = Unit
    fun applyReaderDisplayTitle(title: String?) = Unit
    fun runAfterDirtyAnnotationPrompt(discardAction: () -> Unit) = discardAction()
}

internal fun buildOpenDocumentTabs(
    snapshots: List<DocumentTaskSnapshot>,
    currentTaskId: Int,
    readerActivityClassName: String,
    currentDocument: CurrentDocumentSnapshot? = null,
    displayTitles: Map<Int, String> = emptyMap(),
    noteActivityClassName: String? = null,
    pageActivityClassName: String? = null,
    livePageActivityClassName: String? = null,
): List<OpenDocumentTab> {
    return snapshots
        .asSequence()
        .filter {
            (it.baseActivityClassName == readerActivityClassName ||
                (noteActivityClassName != null && it.baseActivityClassName == noteActivityClassName) ||
                (pageActivityClassName != null && it.baseActivityClassName == pageActivityClassName) ||
                (livePageActivityClassName != null && it.baseActivityClassName == livePageActivityClassName)) &&
                    it.topActivityClassName != null
        }
        .mapNotNull { snapshot ->
            val isCurrent = snapshot.taskId == currentTaskId
            val launchUri = snapshot.documentUri?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            val liveUri = currentDocument?.uri?.takeIf { isCurrent && it.isNotBlank() }
            val uri = liveUri ?: launchUri
            val liveTitle = currentDocument?.title?.takeIf { isCurrent && it.isNotBlank() }
            OpenDocumentTab(
                taskId = snapshot.taskId,
                documentUri = uri,
                // The recents task label tracks in-place document swaps, while baseIntent.data does not.
                title = displayTitles[snapshot.taskId]
                    ?: liveTitle
                    ?: snapshot.taskLabel?.takeIf { it.isNotBlank() }
                    ?: documentTabTitle(uri),
                isCurrent = isCurrent,
            )
        }
        .distinctBy { it.taskId }
        .sortedByDescending { it.taskId }
        .toList()
}

internal fun documentTabTitle(documentUri: String): String {
    // A live page before it reported a title: its host.
    livePageTabAddress(documentUri)?.let { address ->
        return runCatching { URI(address).host }.getOrNull()?.takeIf { it.isNotBlank() } ?: address
    }
    val rawPath = runCatching { URI(documentUri).rawPath }.getOrNull()
        ?: documentUri.substringBefore('?').substringBefore('#')
    val rawName = rawPath
        .trimEnd('/')
        .substringAfterLast('/')
        .takeIf { it.isNotBlank() }
        ?: return documentUri
    return runCatching {
        URLDecoder.decode(rawName.replace("+", "%2B"), StandardCharsets.UTF_8.name())
    }.getOrDefault(rawName)
}

internal fun tabsOnSide(
    tabs: List<OpenDocumentTab>,
    anchor: OpenDocumentTab,
    left: Boolean,
): List<OpenDocumentTab> {
    val index = tabs.indexOfFirst { it.taskId == anchor.taskId }
    if (index < 0) return emptyList()
    return if (left) tabs.take(index) else tabs.drop(index + 1)
}

internal fun documentTabPath(uri: String): String {
    val parsed = runCatching { URI(uri) }.getOrNull()
    return if (parsed?.scheme == "file" && parsed.authority.isNullOrEmpty()) {
        parsed.path ?: uri
    } else uri
}

/** Puts a "Copy for agent" text on the clipboard. */
internal fun copyAgentText(context: android.content.Context, text: String) {
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(
        ClipData.newPlainText(context.getString(R.string.copy_document_for_agent), text),
    )
    // Android 13 and later confirm every copy themselves.
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
        Toast.makeText(context, R.string.copied, Toast.LENGTH_SHORT).show()
    }
}

internal fun shouldReturnToLibraryAfterClosing(
    tabs: List<OpenDocumentTab>,
    closingTab: OpenDocumentTab,
): Boolean = closingTab.isCurrent && tabs.size == 1

internal fun replacementTabAfterClosing(
    tabs: List<OpenDocumentTab>,
    closingTab: OpenDocumentTab,
): OpenDocumentTab? {
    if (!closingTab.isCurrent || tabs.size <= 1) return null
    val closingIndex = tabs.indexOfFirst { it.taskId == closingTab.taskId }
    if (closingIndex < 0) return null
    return tabs.getOrNull(closingIndex + 1) ?: tabs.getOrNull(closingIndex - 1)
}

internal fun switchOpenDocumentTask(
    dismissCurrentDocumentUi: () -> Unit,
    moveTargetTaskToFront: () -> Unit,
) {
    dismissCurrentDocumentUi()
    moveTargetTaskToFront()
}

internal class OpenDocumentTabsController(
    private val activity: AppCompatActivity,
    private val host: DocumentTabsHost,
    private val tabLayout: TabLayout,
    /**
     * Library titles and the PDF items of the tab menu, read from Thoughts' stores. False in the live
     * page process (LivePageProcess), which has none of them: tabs are titled by their tasks' labels
     * (a reader's is its display title) and their menu has no Copy for agent or agent notes.
     */
    private val libraryTitles: Boolean = true,
    private val readerPlace: () -> AgentReaderPlace = { AgentReaderPlace() },
    private val currentDocument: () -> CurrentDocumentSnapshot = { CurrentDocumentSnapshot(null, null) },
) {
    private val tag = "OpenDocumentTabs"
    private var rendering = false
    private var fullscreen = false
    private var released = false
    private var projects = JsonArray()
    private var titleTargets = emptyMap<Int, ReaderTitleTarget>()
    private var publicationTitles = emptyMap<String, String>()
    private val sourceIndex = if (libraryTitles) SourceLinkedPdfIndex() else null
    private var reloadJob: Job? = null
    private val titleChangesJob = if (!libraryTitles) null else activity.lifecycleScope.launch {
        activity.repeatOnLifecycle(Lifecycle.State.STARTED) {
            PendingChangesSignal.generation.collect { reloadTitles() }
        }
    }
    private val titleObserver = sourceIndex?.observe {
        activity.runOnUiThread { reloadTitles() }
    }
    private var tasksById: Map<Int, ActivityManager.AppTask> = emptyMap()
    private var tabs: List<OpenDocumentTab> = emptyList()

    private val tabListener = object : TabLayout.OnTabSelectedListener {
        override fun onTabSelected(tab: TabLayout.Tab) {
            if (rendering) {
                return
            }
            val documentTab = tabs.getOrNull(tab.position) ?: return
            if (documentTab.isCurrent) {
                return
            }
            val task = tasksById[documentTab.taskId] ?: return
            try {
                switchOpenDocumentTask(
                    dismissCurrentDocumentUi = { host.dismissPdfCommentSheet() },
                    moveTargetTaskToFront = {
                        com.gitlab.mudlej.MjPdfReader.ui.agentnotes.AgentNotesListActivity.closeOverDocument(documentTab.taskId)
                        task.moveToFront()
                    },
                )
            } catch (error: RuntimeException) {
                Log.w(tag, "Unable to switch to document task ${documentTab.taskId}", error)
                refresh(isFullscreen = false)
            }
        }

        override fun onTabUnselected(tab: TabLayout.Tab) = Unit

        override fun onTabReselected(tab: TabLayout.Tab) = Unit
    }

    init {
        tabLayout.addOnTabSelectedListener(tabListener)
    }

    fun refresh(isFullscreen: Boolean) {
        if (released) return
        fullscreen = isFullscreen
        val current = currentDocument()
        val previous = liveDocuments[activity.taskId]
        // Publishing can relocate the PDF without changing the selected logical document.
        val live = if (previous != null && current.pdfDocumentId != null &&
            current.pdfDocumentId == previous.pdfDocumentId && current.titleTarget == ReaderTitleTarget()) {
            current.copy(titleTarget = previous.titleTarget)
        } else current
        liveDocuments[activity.taskId] = live
        val appTasks = try {
            activity.getSystemService(ActivityManager::class.java).appTasks
        } catch (error: RuntimeException) {
            Log.w(tag, "Unable to read open document tasks", error)
            emptyList()
        }
        var taskEntries = appTasks.mapNotNull { appTask ->
            val info = try {
                appTask.taskInfo
            } catch (error: RuntimeException) {
                Log.w(tag, "Unable to read an open document task", error)
                return@mapNotNull null
            }
            val taskId = taskId(info)
            DocumentTaskSnapshot(
                taskId = taskId,
                baseActivityClassName = info.baseActivity?.className,
                topActivityClassName = info.topActivity?.className,
                documentUri = info.baseIntent.data?.toString(),
                taskLabel = info.taskDescription?.label,
                titleTarget = ReaderTitleTarget(info.baseIntent.getStringExtra(EXTRA_DISPLAY_DOCUMENT_ID),
                    info.baseIntent.getStringExtra(EXTRA_DISPLAY_PROJECT_ID), info.baseIntent.getStringExtra(EXTRA_DISPLAY_TITLE)),
            ) to appTask
        }
        // Publishing moves an imported PDF from its Project folder into the Library folder, so the
        // same document can reopen under a new path. Close the stale tab instead of showing both.
        val appFiles = activity.filesDir.absolutePath + java.io.File.separator
        val currentPath = live.uri?.let(::documentTabPath)
        val currentTaskId = activity.taskId // A binder call; read it once.
        val stale = taskEntries.filter { (snapshot, _) ->
            if (!libraryTitles || snapshot.taskId == currentTaskId || snapshot.baseActivityClassName != MainActivity::class.java.name) {
                return@filter false
            }
            val other = liveDocuments[snapshot.taskId]
            val otherUri = other?.uri ?: snapshot.documentUri ?: return@filter false
            // A tab that swapped documents in place (a review session) is not a stale copy.
            if (currentPath == null || otherUri == live.uri || otherUri != snapshot.documentUri) return@filter false
            val otherPath = documentTabPath(otherUri)
            (live.pdfDocumentId != null && other?.pdfDocumentId == live.pdfDocumentId) ||
                (currentPath.startsWith(appFiles) && otherPath.startsWith(appFiles) &&
                    java.io.File(otherPath).name == java.io.File(currentPath).name)
        }
        stale.forEach { (snapshot, appTask) ->
            runCatching { appTask.finishAndRemoveTask() }
                .onFailure { Log.w(tag, "Unable to close a duplicate document tab", it) }
            liveDocuments.remove(snapshot.taskId)
        }
        if (stale.isNotEmpty()) taskEntries = taskEntries - stale.toSet()
        tasksById = taskEntries.associate { (snapshot, appTask) -> snapshot.taskId to appTask }
        val displayTitles = if (!libraryTitles) emptyMap() else taskEntries.mapNotNull { (snapshot, _) ->
            val observed = liveDocuments[snapshot.taskId]
            val target = observed?.titleTarget ?: snapshot.titleTarget
            val uri = observed?.uri ?: snapshot.documentUri ?: return@mapNotNull null
            if (isAgentNoteTab(uri) || isWebPageTab(uri)) return@mapNotNull null
            readerDisplayTitle(projects, publicationTitles, target, documentTabPath(uri),
                PhoneRenderQueue.defaultCanonicalPdfDirectory())?.let { snapshot.taskId to it }
        }.toMap()
        titleTargets = taskEntries.associate { (snapshot, _) ->
            snapshot.taskId to (liveDocuments[snapshot.taskId]?.titleTarget ?: snapshot.titleTarget)
        }
        tabs = buildOpenDocumentTabs(
            snapshots = taskEntries.map { (snapshot, _) ->
                liveDocuments[snapshot.taskId]?.let { snapshot.copy(documentUri = it.uri, taskLabel = it.title) } ?: snapshot
            },
            currentTaskId = activity.taskId,
            readerActivityClassName = MainActivity::class.java.name,
            currentDocument = live,
            displayTitles = displayTitles,
            noteActivityClassName = com.gitlab.mudlej.MjPdfReader.ui.agentnotes.AgentNoteActivity::class.java.name,
            pageActivityClassName = com.gitlab.mudlej.MjPdfReader.ui.html.HtmlAttachmentActivity::class.java.name,
            livePageActivityClassName = com.gitlab.mudlej.MjPdfReader.ui.html.LivePageActivity::class.java.name,
        )
        host.applyReaderDisplayTitle(displayTitles[activity.taskId])
        render(isFullscreen)
    }

    private fun reloadTitles() {
        val index = sourceIndex
        if (released || index == null) return
        reloadJob?.cancel()
        reloadJob = activity.lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                val catalogue = runCatching { LibraryProjectStore(activity).projects() }
                    .onFailure { Log.w(tag, "Could not refresh document display titles", it) }.getOrNull()
                catalogue to index.snapshot().libraryDisplayNamesByFilename
            }
            if (released) return@launch
            loaded.first?.let { projects = it }
            publicationTitles = loaded.second
            refresh(fullscreen)
        }
    }

    /** Keep the page this tab is left on, so another tab's "Copy for agent" can report it. */
    fun rememberPlace() {
        if (released) return
        val place = readerPlace()
        liveDocuments[activity.taskId]?.let { liveDocuments[activity.taskId] = it.copy(page = place.page, pages = place.pages) }
    }

    fun setFullscreen(isFullscreen: Boolean) {
        fullscreen = isFullscreen
        tabLayout.visibility = if (isFullscreen || tabs.isEmpty()) View.GONE else View.VISIBLE
    }

    fun release() {
        released = true
        reloadJob?.cancel()
        titleChangesJob?.cancel()
        titleObserver?.stopWatching()
        liveDocuments.remove(activity.taskId)
        tabLayout.removeOnTabSelectedListener(tabListener)
        tasksById = emptyMap()
        tabs = emptyList()
    }

    private companion object {
        val liveDocuments = mutableMapOf<Int, CurrentDocumentSnapshot>()
    }

    private fun close(documentTab: OpenDocumentTab) {
        val task = tasksById[documentTab.taskId] ?: return
        val returnToLibrary = shouldReturnToLibraryAfterClosing(tabs, documentTab)
        val replacementTask = replacementTabAfterClosing(tabs, documentTab)
            ?.let { tasksById[it.taskId] }
        val finish = {
            try {
                if (documentTab.isCurrent) {
                    when {
                        returnToLibrary -> activity.startActivity(Intent(activity, HomeActivity::class.java))
                        replacementTask != null -> replacementTask.moveToFront()
                        else -> activity.startActivity(Intent(activity, HomeActivity::class.java))
                    }
                }
                task.finishAndRemoveTask()
                if (!documentTab.isCurrent) {
                    refresh(isFullscreen = false)
                }
            } catch (error: RuntimeException) {
                Log.w(tag, "Unable to close document task ${documentTab.taskId}", error)
                refresh(isFullscreen = false)
            }
        }
        if (documentTab.isCurrent) {
            host.runAfterDirtyAnnotationPrompt(finish)
        } else {
            finish()
        }
    }

    private fun showTabMenu(anchor: View, documentTab: OpenDocumentTab) {
        val popup = PopupMenu(activity, anchor)
        popup.menu.add(0, 1, 0, R.string.close_document_tabs_left).isEnabled =
            tabsOnSide(tabs, documentTab, left = true).isNotEmpty()
        popup.menu.add(0, 2, 1, R.string.close_document_tabs_right).isEnabled =
            tabsOnSide(tabs, documentTab, left = false).isNotEmpty()
        // Like the desktop tab menu. The tab shows its full title elided, so copy the complete name.
        popup.menu.add(0, 3, 2, R.string.copy_document_tab_name)
        // An agent note or a web page is not a PDF: no PDF text for an agent, no notes of a document; nor
        // in the live page process, which reads none of Thoughts' stores.
        val note = !libraryTitles || !tabMenuHasPdfItems(documentTab.documentUri)
        // Paste into Codex or Claude: the document, its source and the reader's place.
        if (!note) popup.menu.add(0, 6, 4, R.string.copy_document_for_agent)
        // The same text sent to a session, as the Mac's Send to Agent.
        if (!note) popup.menu.add(0, 8, 5, R.string.send_document_to_agent)
        // Notes an agent sent about this document; known only for a Library document.
        val documentId = if (note) null else runCatching { documentIdOf(documentTab) }.getOrNull()
        if (!note) popup.menu.add(0, 7, 6, R.string.agent_notes).isEnabled = !documentId.isNullOrBlank()
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1, 2 -> closeSide(documentTab, left = item.itemId == 1)
                3 -> activity.getSystemService(ClipboardManager::class.java).setPrimaryClip(
                    ClipData.newPlainText(documentTab.title, documentTab.title),
                )
                6 -> copyForAgent(documentTab)
                8 -> chooseAgentSession(documentTab)
                7 -> activity.startActivity(com.gitlab.mudlej.MjPdfReader.ui.agentnotes.AgentNotesListActivity.intent(
                    activity, documentId = documentId, subtitle = documentTab.title))
                else -> return@setOnMenuItemClickListener false
            }
            true
        }
        popup.show()
    }

    private fun documentIdOf(documentTab: OpenDocumentTab): String? =
        agentDocumentFields(projects, titleTargetOf(documentTab), documentTabPath(documentTab.documentUri),
            PhoneRenderQueue.defaultCanonicalPdfDirectory(), documentTab.title)["document_id"]?.takeIf(String::isNotBlank)

    private fun copyForAgent(documentTab: OpenDocumentTab) {
        // The agent may answer with a note to draw on: listen for it while the user is in the agent app
        // (not while push delivers notes; AgentStudyListenerService.start says no then).
        com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentStudyListenerService.start(activity)
        val place = agentReaderPlaceForTab(documentTab.isCurrent, readerPlace, liveDocuments[documentTab.taskId])
        activity.lifecycleScope.launch { copyAgentText(activity, agentText(documentTab, place)) }
    }

    /**
     * Send to agent: the sessions a reply waker can wake (last one sent to first), then Copy for agent's text and
     * the page the tab shows sent to the one picked ([com.gitlab.mudlej.MjPdfReader.ui.agentnotes.SendToAgent]).
     */
    private fun chooseAgentSession(documentTab: OpenDocumentTab) {
        val app = activity.applicationContext
        val sendToAgent = com.gitlab.mudlej.MjPdfReader.ui.agentnotes.SendToAgent
        activity.lifecycleScope.launch {
            val sessions = withContext(Dispatchers.IO) {
                runCatching {
                    sendToAgent.recipients(com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNotes.api(app).wakers(), sendToAgent.lastSession(app))
                }.onFailure { Log.w(tag, "Could not list the agent sessions: ${it.javaClass.simpleName}") }.getOrNull()
            }
            if (sessions.isNullOrEmpty()) {
                Toast.makeText(activity, if (sessions == null) R.string.send_document_to_agent_offline else R.string.send_document_to_agent_none,
                    Toast.LENGTH_LONG).show()
                return@launch
            }
            com.google.android.material.dialog.MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.send_document_to_agent)
                .setItems(sessions.map { it.choiceText }.toTypedArray<CharSequence>()) { _, index -> sendToAgent(documentTab, sessions[index]) }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }

    private fun sendToAgent(documentTab: OpenDocumentTab, session: com.gitlab.mudlej.MjPdfReader.ui.agentnotes.SendToAgent.Recipient) {
        val app = activity.applicationContext
        val sendToAgent = com.gitlab.mudlej.MjPdfReader.ui.agentnotes.SendToAgent
        val place = agentReaderPlaceForTab(documentTab.isCurrent, readerPlace, liveDocuments[documentTab.taskId])
        val page = place.page.coerceAtLeast(1)
        val pages = place.pages.coerceAtLeast(page)
        val fields = agentDocumentFields(projects, titleTargetOf(documentTab), documentTabPath(documentTab.documentUri),
            PhoneRenderQueue.defaultCanonicalPdfDirectory(), documentTab.title)
        val name = fields["document_name"]?.takeIf(String::isNotBlank) ?: documentTab.title
        val studyPage = com.gitlab.mudlej.MjPdfReader.ui.agentnotes.StudyPage(
            uri = android.net.Uri.parse(documentTab.documentUri), password = null, index = page - 1, pages = pages,
            documentName = name, documentId = documentIdOf(documentTab), documentFilename = fields["pdf"]?.takeIf(String::isNotBlank),
            reviewCardId = null,
        )
        activity.lifecycleScope.launch {
            val text = agentText(documentTab, place)
            val sent = text.codePointCount(0, text.length) <= sendToAgent.MAX_MESSAGE_CHARACTERS && withContext(Dispatchers.IO) {
                com.gitlab.mudlej.MjPdfReader.ui.agentnotes.StudyPages.send(activity, studyPage, text, sendToAgent.title(name, page),
                    sendToAgent.origin(page, pages, name, session.sessionId))
            }
            if (sent) sendToAgent.rememberLast(app, session.sessionId)
            Toast.makeText(activity, activity.getString(
                if (sent) R.string.send_document_to_agent_sent else R.string.send_document_to_agent_failed, session.label), Toast.LENGTH_LONG).show()
        }
    }

    /** What Copy for agent copies for [documentTab] at [place]: the document and place, then its cards and feedback. */
    private suspend fun agentText(documentTab: OpenDocumentTab, place: AgentReaderPlace): String {
        val description = describeForAgent(documentTab, place)
        val documentId = documentIdOf(documentTab)
        val pdf = java.io.File(documentTabPath(documentTab.documentUri))
        run {
            // As on the desktop: the cards reviewed and the feedback given on this version of the PDF follow.
            val feedback = withContext(Dispatchers.IO) {
                runCatching {
                    val sha = pdf.takeIf { it.isFile }?.let { com.gitlab.mudlej.MjPdfReader.data.review.basicPdfSha256(it) }.orEmpty()
                    val cards = com.gitlab.mudlej.MjPdfReader.data.review.ReviewStore(activity.applicationContext)
                        .cardsWithHistory(pdf.nameWithoutExtension)
                    agentReviewedCardsSection(cards, com.gitlab.mudlej.MjPdfReader.data.review.ReviewCardFeedback.all(),
                        com.gitlab.mudlej.MjPdfReader.data.review.ReviewTagGroups.groups(),
                        com.gitlab.mudlej.MjPdfReader.data.review.ReviewTagMerges::apply, sha) +
                        (documentId?.let { id ->
                            agentTextFeedbackSection(com.gitlab.mudlej.MjPdfReader.data.review.DocumentFeedback.forDocument(id), sha)
                        } ?: "")
                }.onFailure { Log.w(tag, "Could not read the feedback for Copy for agent", it) }.getOrDefault("")
            }
            return description + feedback
        }
    }

    private fun titleTargetOf(documentTab: OpenDocumentTab): ReaderTitleTarget =
        titleTargets[documentTab.taskId] ?: liveDocuments[documentTab.taskId]?.titleTarget ?: ReaderTitleTarget()

    private fun describeForAgent(documentTab: OpenDocumentTab, place: AgentReaderPlace): String =
        agentDocumentDescription(projects, titleTargetOf(documentTab), documentTabPath(documentTab.documentUri),
            PhoneRenderQueue.defaultCanonicalPdfDirectory(), documentTab.title, place)

    private fun currentTab(): OpenDocumentTab = tabs.firstOrNull { it.isCurrent } ?: currentDocument().let { live ->
        val uri = live.uri.orEmpty()
        OpenDocumentTab(activity.taskId, uri, live.title?.takeIf(String::isNotBlank) ?: documentTabTitle(uri), true)
    }

    /** The current tab's "Copy for agent" text, as if the reader were at [place]. */
    fun currentDocumentDescription(place: AgentReaderPlace): String = describeForAgent(currentTab(), place)

    /** The current tab's document placeholders for the review card prompts ([agentDocumentFields]). */
    fun currentDocumentFields(): Map<String, String> {
        val current = currentTab()
        return agentDocumentFields(projects, titleTargetOf(current), documentTabPath(current.documentUri),
            PhoneRenderQueue.defaultCanonicalPdfDirectory(), current.title)
    }

    private fun closeSide(anchor: OpenDocumentTab, left: Boolean) {
        val closing = tabsOnSide(tabs, anchor, left)
        if (closing.isEmpty()) return
        val finish = {
            // Keep the anchor alive and close the current activity last.
            closing.sortedBy { it.isCurrent }.forEach { tab ->
                try {
                    if (tab.isCurrent) {
                        host.dismissPdfCommentSheet()
                        tasksById[anchor.taskId]?.moveToFront()
                    }
                    tasksById[tab.taskId]?.finishAndRemoveTask()
                } catch (error: RuntimeException) {
                    Log.w(tag, "Unable to close document task ${tab.taskId}", error)
                }
            }
            if (closing.none { it.isCurrent }) refresh(isFullscreen = false)
        }
        if (closing.any { it.isCurrent }) host.runAfterDirtyAnnotationPrompt(finish)
        else finish()
    }

    private fun render(isFullscreen: Boolean) {
        rendering = true
        try {
            tabLayout.removeAllTabs()
            tabs.forEach { documentTab ->
                val customView = activity.layoutInflater.inflate(
                    R.layout.item_open_document_tab,
                    tabLayout,
                    false,
                )
                customView.findViewById<TextView>(R.id.openDocumentTabTitle).apply {
                    text = documentTab.title
                    contentDescription = documentTab.title
                    // The notes window's tab, titled by the note on screen: a pen marks it among the PDFs;
                    // a web page's tab (of the Library or live) has the Library's web page icon.
                    val icon = when {
                        isAgentNoteTab(documentTab.documentUri) -> R.drawable.ic_agent_note_outline
                        isWebPageTab(documentTab.documentUri) -> R.drawable.ic_library_web_page
                        else -> null
                    }
                    if (icon != null) {
                        val size = (18 * resources.displayMetrics.density).toInt()
                        val pen = androidx.core.content.ContextCompat.getDrawable(activity, icon)
                        pen?.setBounds(0, 0, size, size)
                        setCompoundDrawablesRelative(pen, null, null, null)
                        compoundDrawablePadding = (6 * resources.displayMetrics.density).toInt()
                        TextViewCompat.setCompoundDrawableTintList(this, textColors)
                    }
                }
                customView.findViewById<ImageButton>(R.id.closeDocumentTab).apply {
                    contentDescription = activity.getString(R.string.close_document_tab_named, documentTab.title)
                    setOnClickListener { close(documentTab) }
                }
                val tab = tabLayout.newTab()
                    .setCustomView(customView)
                    .setContentDescription(documentTab.title)
                tabLayout.addTab(tab, false)
                tab.view.setOnLongClickListener {
                    showTabMenu(tab.view, documentTab)
                    true
                }
            }
            tabs.indexOfFirst { it.isCurrent }
                .takeIf { it >= 0 }
                ?.let { selectedIndex -> tabLayout.selectTab(tabLayout.getTabAt(selectedIndex)) }
            setFullscreen(isFullscreen)
        } finally {
            rendering = false
        }
    }

    @Suppress("DEPRECATION")
    private fun taskId(info: ActivityManager.RecentTaskInfo): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) info.taskId else info.id
    }
}
