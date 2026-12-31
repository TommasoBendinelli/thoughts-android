package com.gitlab.mudlej.MjPdfReader.data.sync

import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.gitlab.mudlej.MjPdfReader.data.AppDatabase
import com.gitlab.mudlej.MjPdfReader.data.source.DefaultFolder
import com.gitlab.mudlej.MjPdfReader.data.source.SourceFolderNames
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.tbend.thoughts.sdk.SyncClient

/** What of the move to one folder kind needs Android: Room, the Project store and the document registry. */
class DefaultFolderMovesInstrumentedTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(context.cacheDir, "default-folder-moves-${UUID.randomUUID()}")
    private val projectId = "new:" + UUID.randomUUID()
    private val old = DefaultFolder.path(projectId, "default")
    private val new = "docs-moved-aaaaaa"
    private val move = DefaultFolderMove("run-1", projectId, "f1", old, new)
    private val savedRenames = SourceFolderNames.localRenames
    private val savedMoves = SourceFolderNames.localMoves
    private val savedWaiting = SourceFolderNames.waitingMoves

    @Before fun setUp() { ThoughtsLocalStore.install(context); root.mkdirs() }

    @After fun tearDown() {
        SourceFolderNames.installLocal(savedRenames); SourceFolderNames.installMoves(savedMoves, savedWaiting)
        root.deleteRecursively()
        File(ThoughtsLocalStore.privateRoot(), old).parentFile?.deleteRecursively()
        File(ThoughtsLocalStore.privateRoot(), new).deleteRecursively()
    }

    private fun json(text: String) = JsonParser.parseString(text).asJsonObject

    /** A server that gives [answers] by method and path, and remembers the requests' headers. */
    private class Server(private val answers: (String) -> Pair<Int, String>) {
        val requests = mutableListOf<Pair<String, String?>>()
        val client = SyncClient("https://thoughts.invalid", "token", connectionFactory = { url -> connection(url) })
        private fun connection(url: URL) = object : HttpURLConnection(url) {
            private val answer by lazy { requests += "$method ${url.path}" to getRequestProperty("If-None-Match"); answers("$method ${url.path}") }
            override fun connect() = Unit
            override fun disconnect() = Unit
            override fun usingProxy() = false
            override fun getOutputStream() = ByteArrayOutputStream()
            override fun getResponseCode() = answer.first
            override fun getInputStream() = answer.second.byteInputStream()
            override fun getErrorStream() = answer.second.byteInputStream()
            override fun getHeaderField(name: String?): String? = when (name?.lowercase()) { "etag" -> "\"e1\""; "content-length" -> "1"; else -> null }
        }
    }

    @Test fun theRoomDatabaseAndTheQueuedChangesFollow() {
        val database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        try {
            val sql = RoomDefaultFolderSql(database)
            sql.update("INSERT INTO ThoughtsSourceSnapshot VALUES (?, 3, 's', 'o', 'res')", arrayOf("$old/a.tex"))
            sql.update("INSERT INTO ThoughtsSourceSnapshot VALUES (?, 4, 's', 'o', 'res')", arrayOf("$old/b.tex"))
            sql.update("INSERT INTO ThoughtsSourceSnapshot VALUES (?, 9, 's', 'o', 'res')", arrayOf("$new/b.tex"))
            val projects = File(root, "projects").apply { mkdirs() }
            File(projects, "state.json").writeText("""{"projects":[],"default_folder_moves":${DefaultFolderMove.toJson(listOf(move))},
                "pending":[{"operation_id":"o","project_id":"$projectId","action":"include_source","source_file":"$old/a.tex"}]}""")
            val store = LibraryProjectStore(context, projects)
            val editor = File(root, "source-editor")
            val working = File(root, "sources")
            for (path in listOf("$old/a.tex", "$old/b.tex", "$new/b.tex")) File(working, path).apply { parentFile!!.mkdirs(); writeText(path) }
            // Without unsent edits in either copy, the new folder's own file stays.
            File(editor, "offline/working/${DefaultFolderMigration.sha256("$new/b.tex")}.json").apply { parentFile!!.mkdirs() }
                .writeText("""{"source_file":"$new/b.tex","base_sha256":"${DefaultFolderMigration.sha256("$new/b.tex")}"}""")
            val migration = DefaultFolderMoveMigration(
                DefaultFolderMigration.Layout(File(root, "journal.json"), listOf(working, File(root, "private")), editor, File(root, "review"), emptyList()),
                File(root, "requests"), File(root, "receipts"), sql, listOf({ map -> store.rewriteQueuedChanges(map) }),
            )
            assertEquals(listOf(move), store.storedDefaultFolderMoves())
            migration.run(requireNotNull(store.storedDefaultFolderMoves()))
            assertEquals(listOf(listOf<Any?>("$new/a.tex", 3L), listOf<Any?>("$new/b.tex", 9L)),
                sql.query("SELECT path, revision FROM ThoughtsSourceSnapshot ORDER BY path", emptyArray()))
            assertEquals("$old/a.tex", File(working, "$new/a.tex").readText())
            assertEquals("$new/b.tex", File(working, "$new/b.tex").readText())
            val pending = json(File(projects, "state.json").readText()).getAsJsonArray("pending").single().asJsonObject
            assertEquals("$new/a.tex", pending.get("source_file").asString)
            assertFalse(migration.needed(listOf(move)))
        } finally { database.close() }
    }

    @Test fun theMovesAreFetchedEvenWhenAnOlderAppStoredTheCatalogue() {
        val state = File(root, "state.json").apply { writeText("""{"projects":[],"pending":[],"downloaded":true,"projects_etag":"e1"}""") }
        val store = LibraryProjectStore(context, root)
        assertNull(store.storedDefaultFolderMoves())
        val server = Server { 200 to """{"projects":[],"default_folder_moves":${DefaultFolderMove.toJson(listOf(move))}}""" }
        store.refreshCatalogue(server.client)
        assertEquals(listOf(move), store.storedDefaultFolderMoves())
        // From then on an unchanged catalogue answers 304.
        store.refreshCatalogue(server.client)
        assertEquals(listOf(null, "\"e1\""), server.requests.map { it.second })
        assertEquals("e1", json(state.readText()).get("projects_etag").asString)
    }

    /** A Project made offline with a default folder; the server creates it in version 6. */
    @Test fun aProjectMadeOfflineArrivesInVersionSix() {
        val store = LibraryProjectStore(context, root)
        val project = JsonObject().apply { addProperty("id", projectId); addProperty("revision", 0) }
        store.enqueue("create", project, JsonObject().apply { addProperty("name", "Offline") })
        val input = File(root, "paper.pdf").apply { writeText("%PDF-1.4\n% $projectId\n") }
        store.stageImport(project, input, "Paper.pdf")
        val shown = store.projects().single().asJsonObject.getAsJsonArray("documents").single().asJsonObject
        val staged = File(shown.get("local_path").asString)
        val id = shown.get("document_id").asString
        assertEquals(DefaultFolder.projectKey(projectId), staged.parentFile!!.parentFile!!.name)
        val folderId = UUID.randomUUID().toString()
        fun configuration(folders: String, documents: String) = """{"schema_version":6,"kind":"thoughts-project","id":"$projectId","name":"Offline",
            "source_folders":[$folders],"documents":[$documents],"rendering":{},"document_names":{}}"""
        val empty = configuration("", "")
        val filled = configuration("""{"folder_id":"$folderId","path":"$new"}""",
            """{"document_id":"$id","source":{"folder_id":"$folderId","path":"${staged.name}"},"format":"pdf","included":true}""")
        var edits = 0
        val server = Server { request -> when (request) {
            "POST /v1/library/projects" -> 200 to """{"projects":[{"id":"$projectId","revision":${++edits},"name":"Offline","documents":[],"sources":[],
                "project_configuration":${if (edits == 1) empty else filled}}],"default_folder_moves":[]}"""
            "POST /v1/library/imports" -> 200 to """{"document_id":"$id","filename":"${staged.name}","sha256":"","status":"imported"}"""
            else -> 200 to """{"projects":[],"default_folder_moves":[]}"""
        } }
        try {
            assertTrue(store.synchronize(server.client).isEmpty())
            assertEquals(0, store.pendingCount())
            val moved = File(ThoughtsLocalStore.privateRoot(), "$new/${staged.name}")
            assertTrue(moved.isFile)
            assertFalse(staged.exists())
            val identities = DocumentIdentityStore()
            assertEquals(moved, identities.fileForId(id))
            // A reader still open on the old path keeps the document's identity.
            assertEquals(id, identities.forFile(staged)?.get("document_id")?.asString)
            assertEquals(id, identities.forRegisteredPath(staged)?.get("document_id")?.asString)
        } finally { DocumentIdentityStore().forgetImport(id) }
    }
}
