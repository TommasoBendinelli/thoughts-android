package com.gitlab.mudlej.MjPdfReader.data.sync

import android.database.sqlite.SQLiteDatabase
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import com.gitlab.mudlej.MjPdfReader.BuildConfig
import com.gitlab.mudlej.MjPdfReader.data.Preferences
import com.gitlab.mudlej.MjPdfReader.data.annotation.AnnotationEdit
import com.gitlab.mudlej.MjPdfReader.data.annotation.LogicalCommentStore
import com.gitlab.mudlej.MjPdfReader.data.annotation.logicalCommentMutationPayload
import com.gitlab.mudlej.MjPdfReader.data.source.SourceEditQueue
import com.gitlab.mudlej.MjPdfReader.ui.sync.SyncBatteryPromptState
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import java.io.File
import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test

/**
 * The phone's steps of tools/one-folder-kind-live-test.py, which runs them one at a time against a
 * server that is migrated in between and does all the checking: after each step the phone's state is
 * in files/live-state.json. It uses nothing newer than the app of 10 December 2026, so the same file
 * also runs in a build of that version.
 */
class DefaultFolderMovesLiveServerTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val arguments = InstrumentationRegistry.getArguments()
    private val state = JsonObject()
    private fun argument(name: String): String = requireNotNull(arguments.getString(name)) { "Run tools/one-folder-kind-live-test.py" }

    @Before fun dismissFirstRunScreens() {
        ThoughtsLocalStore.install(context)
        Preferences(androidx.preference.PreferenceManager.getDefaultSharedPreferences(context)).apply {
            setFirstInstall(false); setShowFeaturesDialog(false); setLastSeenVersionCode(BuildConfig.VERSION_CODE)
            setHomeTab(com.gitlab.mudlej.MjPdfReader.ui.home.HomeTab.LIBRARY)
        }
        SyncBatteryPromptState(File(context.noBackupFilesDir, "thoughts-sync/battery-prompt-seen-v1")).markShown()
    }

    /** One Sync as the Sync button starts it. A process that just started first settles what an earlier one left. */
    @Test fun sync() {
        SystemClock.sleep(3_000)
        val operations = SyncOperationStore(context)
        val id = operations.begin(null, false)
        ThoughtsSyncScheduler.enqueue(context, preparedOperationId = id, origin = ExplicitSyncOrigin.BACKGROUND_COMMAND)
        val end = SystemClock.uptimeMillis() + 120_000
        var record = operations.operation(id)
        while ((record == null || !isTerminalSyncOperationStatus(record.status)) && SystemClock.uptimeMillis() < end) {
            SystemClock.sleep(250)
            record = operations.operation(id)
        }
        state.addProperty("sync", record?.status)
        state.addProperty("message", record?.displayMessage)
        state.add("events", JsonArray().apply { record?.events?.forEach(::add) })
    }

    /** Adds a line at the start or the end of a source, as Save in the source editor does. */
    @Test fun editSource() {
        val queue = SourceEditQueue(context, scheduleRequests = false)
        val snapshot = requireNotNull(queue.openOfflineSource(argument("path"), 1)?.cachedSnapshot) { "The source is not on the phone" }
        val line = argument("text") + "\n"
        queue.saveForNextSync(snapshot, argument("pdf"), "0".repeat(64),
            if (arguments.getString("at") == "start") line + snapshot.contents else snapshot.contents + line)
    }

    @Test fun editComment() = runBlocking {
        LogicalCommentStore(context).update(argument("comment"), stamp = false) {
            requireNotNull(logicalCommentMutationPayload(it, argument("comment"), deleted = false, contents = argument("text")))
        }
    }

    @Test fun addComment() = runBlocking {
        val now = Instant.now().toString()
        LogicalCommentStore(context).edit(argument("pdf"), argument("sha256"), listOf(AnnotationEdit.AddPdfComment(
            0, argument("comment"), RectF(10f, 40f, 30f, 20f), argument("text"), "Phone", now, now)))
    }

    @Test fun importPdf() {
        val file = File(context.cacheDir, "live-import.pdf")
        PdfDocument().apply {
            startPage(PdfDocument.PageInfo.Builder(200, 200, 1).create()).also { it.canvas.drawText(argument("name"), 20f, 50f, Paint()) }.let(::finishPage)
            file.outputStream().use(::writeTo)
            close()
        }
        LibraryProjectStore(context).stageImport(project(argument("project")), file, argument("name") + ".pdf")
    }

    @Test fun createProject() {
        val project = JsonObject().apply { addProperty("id", argument("project")); addProperty("revision", 0) }
        LibraryProjectStore(context).enqueue("create", project, JsonObject().apply { addProperty("name", argument("name")) })
    }

    @Test fun changeProject() {
        val values = JsonObject().apply { argument("values").split(";").forEach { it.split("=", limit = 2).let { (key, value) -> addProperty(key, value) } } }
        LibraryProjectStore(context).enqueue(argument("action"), project(argument("project")), values)
    }

    @Test fun look() = Unit

    private fun project(id: String) = LibraryProjectStore(context).projects().map { it.asJsonObject }.single { it.get("id").asString == id }

    @After fun writeState() {
        val store = LibraryProjectStore(context)
        runCatching { store.projects() }.onSuccess { state.add("projects", it) }.onFailure { state.addProperty("projects_error", it.toString()) }
        state.addProperty("pending_project_changes", store.pendingCount())
        state.add("refused", JsonArray().apply { store.refusedChanges().forEach { add(it.toString()) } })
        state.add("unsent_sources", JsonArray().apply {
            SourceEditQueue(context, scheduleRequests = false).pendingSourceMutations().forEach { add("${it.sourceFile} ${it.state}") }
        })
        SQLiteDatabase.openDatabase(context.getDatabasePath("app-db.db").path, null, SQLiteDatabase.OPEN_READONLY).use { database ->
            state.add("unsent_records", rows(database, "SELECT entityType, entityId, deliveryState, failureDetail FROM ThoughtsOutbox WHERE deliveryState IN ('pending','blocked')"))
            state.add("snapshots", rows(database, "SELECT path, revision FROM ThoughtsSourceSnapshot ORDER BY path"))
        }
        state.add("files", JsonArray().apply {
            for (root in listOf(context.filesDir, context.noBackupFilesDir)) root.walkTopDown().filter(File::isFile)
                .forEach { add("${root.name}/${it.relativeTo(root).invariantSeparatorsPath}") }
        })
        File(context.filesDir, "live-state.json").writeText(state.toString())
    }

    private fun rows(database: SQLiteDatabase, query: String) = JsonArray().apply {
        database.rawQuery(query, null).use { cursor ->
            while (cursor.moveToNext()) add((0 until cursor.columnCount).joinToString(" ") { cursor.getString(it).orEmpty() })
        }
    }
}
