package com.gitlab.mudlej.MjPdfReader.data.sync

import com.gitlab.mudlej.MjPdfReader.data.source.DefaultFolder
import com.gitlab.mudlej.MjPdfReader.data.source.SourceEditQueue
import com.gitlab.mudlej.MjPdfReader.data.source.SourceFolderNames
import com.gitlab.mudlej.MjPdfReader.data.source.SourceSnapshot
import com.gitlab.mudlej.MjPdfReader.data.source.followSourceFolderNames
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** Following the server to one folder kind ("What a client does" in its docs/one-folder-kind.md). */
class DefaultFolderMovesTest {
    private class Interrupted : RuntimeException()

    private val new = "docs-reading-aaaaaa"
    private val directory = ".thoughts/projects/${DefaultFolder.projectKey("new:reading")}"
    private val old = "$directory/default"
    private val legacy = "$directory/documents"
    private val emptyDirectory = ".thoughts/projects/${DefaultFolder.projectKey("new:empty")}"
    private val move = DefaultFolderMove("run-1", "new:reading", "f1", old, new)
    private val nothingThere = DefaultFolderMove("run-1", "new:empty", "f2", "$emptyDirectory/default", null)
    private val moves = listOf(move, nothingThere)
    private lateinit var phone: Phone
    private val phones = mutableListOf<Phone>()

    private fun sha(text: String) = DefaultFolderMigration.sha256(text)
    private fun parse(text: String) = JsonParser.parseString(text).asJsonObject

    /** The files and rows of one phone; [step] is called before every change the migration makes on disk. */
    private inner class Phone {
        val root: File = Files.createTempDirectory("default-folder-moves").toFile()
        val files = File(root, "files")
        val working = File(root, "Documents/Thoughts Sources")
        val staging = File(files, "thoughts")
        val sourceEditor = File(files, "source-editor")
        val offline = File(sourceEditor, "offline")
        val proposalReview = File(files, "proposal-review")
        val requests = File(files, "thoughts/source-requests")
        val receipts = File(files, "thoughts/source-receipts")
        val journal = File(root, "no-backup/thoughts-sync/default-folder-moves.json")
        val projectState = File(root, "no-backup/thoughts-sync/projects/state.json")
        val sql = JdbcSourceFolderSql.inMemory()

        init { phones += this }

        fun migration(step: () -> Unit = {}) = DefaultFolderMoveMigration(
            DefaultFolderMigration.Layout(journal, listOf(working, staging), sourceEditor, proposalReview,
                listOf(requests, receipts, File(files, "source-comment-snapshot.json"))),
            requests, receipts, sql,
            listOf({ map -> if (projectState.isFile) parse(projectState.readText()).let { state ->
                if (rewriteQueuedProjectChanges(state, map)) projectState.writeText(state.toString())
            } }),
            step,
        )

        fun write(file: File, text: String) = file.apply { parentFile!!.mkdirs(); writeText(text) }
        fun working(path: String) = File(working, path)
        fun draft(path: String) = File(sourceEditor, "drafts/${sha(path)}.json")
        fun state(path: String) = File(offline, "working/${sha(path)}.json")
        fun json(file: File) = parse(file.readText())
        fun revision(path: String) = sql.one("SELECT revision FROM ThoughtsSourceSnapshot WHERE path = ?", path)
        fun kept() = File(offline, "merge-recoveries").listFiles().orEmpty().map { it.readText() }.toSet()

        /** A synced source; [edited]: with an edit saved in Thoughts, [outside]: changed by another app. */
        fun source(path: String, revision: Long, edited: String? = null, outside: String? = null, delivered: Boolean = false) {
            val synced = "synced $path"
            write(working(path), outside ?: edited ?: synced)
            write(state(path), """{"source_file":"$path","base_sha256":"${sha(synced)}"}""")
            sql.exec("INSERT INTO ThoughtsSourceSnapshot VALUES (?, ?, 's', 'o', 'res')", path, revision)
            if (edited == null) return
            val id = "request-${sha(path).take(8)}"
            write(draft(path), JsonObject().apply {
                addProperty("source_file", path); addProperty("request_id", id)
                addProperty("contents", edited); addProperty("base_contents", synced)
            }.toString())
            write(File(requests, "$id.json"), JsonObject().apply {
                addProperty("request_id", id); addProperty("action", "save"); addProperty("source_file", path)
                addProperty("contents", edited); addProperty("base_contents", synced)
            }.toString())
            if (delivered) deliver(path)
        }

        /** The server accepted the queued edit of [path]; the queue then forgets it, as after a real Sync. */
        fun deliver(path: String) {
            val id = json(draft(path)).get("request_id").asString
            write(File(receipts, "$id.json"), """{"request_id":"$id","status":"success","applied":true}""")
            File(requests, "$id.json").delete()
            draft(path).delete()
            write(state(path), """{"source_file":"$path","base_sha256":"${DefaultFolderMigration.sha256(working(path).readText())}"}""")
        }

        /** Every file and row, without the journal's times. */
        fun contents(): Map<String, String> = root.walkTopDown().filter(File::isFile).associate { file ->
            file.relativeTo(root).path to file.readText().replace(Regex("\"(started|updated)_at\":\"[^\"]*\""), "")
        } + listOf("ThoughtsSourceSnapshot", "ThoughtsProjection", "ThoughtsOutbox", "ThoughtsCommentScope").associateWith { table ->
            sql.query("SELECT * FROM $table").map { it.toString() }.sorted().joinToString("\n")
        }
    }

    @Before fun setUp() {
        SourceFolderNames.installLocal(emptyMap()); SourceFolderNames.installMoves(emptyMap())
        phone = Phone()
    }

    @After fun tearDown() {
        phones.forEach { it.sql.connection.close(); it.root.deleteRecursively() }
        SourceFolderNames.installLocal(emptyMap()); SourceFolderNames.installMoves(emptyMap())
    }

    /** A phone that was offline while the server moved the folders, with every kind of unsent work. */
    private fun Phone.fixture() = apply {
        source("$old/notes/only.md", 3)
        source("$old/notes/only-edited.md", 4, edited = "mine, see $old/notes/only.md")
        source("$old/both.tex", 5); source("$new/both.tex", 6)
        source("$old/old-edited.tex", 7, edited = "old edit"); source("$new/old-edited.tex", 8)
        source("$old/new-edited.tex", 9); source("$new/new-edited.tex", 10, edited = "new edit")
        source("$old/both-edited.tex", 11, edited = "old edit"); source("$new/both-edited.tex", 12, edited = "new edit")
        source("$old/outside.tex", 13, outside = "changed by another app"); source("$new/outside.tex", 14)
        source("$old/sent.tex", 15, edited = "sent edit", delivered = true); source("$new/sent.tex", 16)
        source("$old/loose.tex", 17); write(working("$new/loose.tex"), "a file Thoughts does not know")
        source("$new/other.tex", 18, edited = "untouched")
        source("$legacy/spelled.tex", 19)
        source("$old/thoughts-project.json", 21, edited = """{"schema_version":5,"name":"Mine"}""")
        write(working("$emptyDirectory/default/thoughts-project.json"), """{"schema_version":5}""")
        write(File(staging, "$old/paper.pdf"), "%PDF-1")
        write(File(staging, "$emptyDirectory/default/first.pdf"), "%PDF-2")
        val path = "$old/notes/only-edited.md"
        write(File(offline, "materialization/${sha(path)}.json"), """{"source_file":"$path","action":"merge"}""")
        write(File(offline, "app-written/${sha(path)}"), "hash")
        write(File(offline, "merge-recoveries/${sha(path)}.local"), "older phone text")
        write(File(offline, "working-observations.json"), """{"files":{"$path":{}}}""")
        write(File(offline, "source-location-index.json"), """{"files":{"$path":{}}}""")
        write(File(proposalReview, "${sha(path)}.json"), """{"filename":"$path"}""")
        write(File(proposalReview, "${sha(path)}.synced"), "synced text")
        write(File(files, "source-comment-snapshot.json"), """{"entries":{"x":"$path"},"scopes":["project:$old"]}""")
        write(projectState, """{"projects":[],"default_folder_moves":${DefaultFolderMove.toJson(moves)},"pending":[
            {"operation_id":"o1","project_id":"new:reading","action":"include_source","source_file":"$old/notes/only.md"},
            {"operation_id":"o2","project_id":"new:reading","action":"import","filename":"paper.pdf","local_path":"${staging.path}/$old/paper.pdf"},
            {"operation_id":"o3","project_id":"new:empty","action":"import","filename":"first.pdf","local_path":"${staging.path}/$emptyDirectory/default/first.pdf"}]}""")
        sql.exec("INSERT INTO ThoughtsProjection VALUES ('logical_comment', 'comments', 'c1', 1, 0, ?, 5, '')",
            """{"comment_id":"c1","thread_root_id":"c1","scope":{"source_file":"$path"},"contents":"about $old"}""")
        sql.exec("INSERT INTO ThoughtsCommentScope VALUES (?, 'c1', 'projection')", "project:$old")
        sql.exec("""INSERT INTO ThoughtsOutbox (operationId, deviceSequence, entityType, entityId, collection, clientTimestamp,
            payloadJson, createdAtEpochMillis, proposalSourceFile, failureDetail) VALUES ('op', 1, 'agent_proposal_resolution', 'e', 'proposals', 't', ?, 0, ?, '')""",
            """{"source_file":"$legacy/notes/only.md"}""", "$old/notes/only.md")
    }

    @Test fun everythingUnsentFollowsWithItsOwnBase() {
        phone.fixture()
        val migration = phone.migration()
        assertTrue(migration.needed(moves))
        migration.run(moves)
        with(phone) {
            assertFalse(working(legacy).exists())
            assertEquals(listOf("both-edited.tex"), working(old).list()!!.toList())
            assertEquals("synced $old/notes/only.md", working("$new/notes/only.md").readText())
            assertEquals("synced $legacy/spelled.tex", working("$new/spelled.tex").readText())
            // An edit keeps its text and its base; its path follows.
            val edited = "$new/notes/only-edited.md"
            assertEquals("mine, see $old/notes/only.md", working(edited).readText())
            assertEquals("mine, see $old/notes/only.md", json(draft(edited)).get("contents").asString)
            assertEquals(edited, json(draft(edited)).get("source_file").asString)
            val request = json(File(requests, "request-${sha("$old/notes/only-edited.md").take(8)}.json"))
            assertEquals(edited, request.get("source_file").asString)
            assertEquals("synced $old/notes/only-edited.md", request.get("base_contents").asString)
            assertEquals(4L, revision(edited))
            for (name in listOf("offline/materialization/${sha(edited)}.json", "offline/app-written/${sha(edited)}",
                "offline/merge-recoveries/${sha(edited)}.local")) assertTrue(name, File(sourceEditor, name).isFile)
            assertEquals(setOf("${sha(edited)}.json", "${sha(edited)}.synced"), proposalReview.list()!!.toSet())
            assertFalse(File(offline, "working-observations.json").exists())
            assertFalse(File(offline, "source-location-index.json").exists())
            // Both folders: only unsent edits decide, and each keeps the revision it was made on.
            assertEquals("synced $new/both.tex", working("$new/both.tex").readText()); assertEquals(6L, revision("$new/both.tex"))
            assertEquals("old edit", working("$new/old-edited.tex").readText()); assertEquals(7L, revision("$new/old-edited.tex"))
            assertEquals(sha("synced $old/old-edited.tex"), json(state("$new/old-edited.tex")).get("base_sha256").asString)
            assertEquals("new edit", working("$new/new-edited.tex").readText()); assertEquals(10L, revision("$new/new-edited.tex"))
            assertEquals("changed by another app", working("$new/outside.tex").readText()); assertEquals(13L, revision("$new/outside.tex"))
            assertEquals("untouched", working("$new/other.tex").readText()); assertEquals(18L, revision("$new/other.tex"))
            // A sent edit is not a known version of the file for this phone: kept aside, the server has it.
            assertEquals("synced $new/sent.tex", working("$new/sent.tex").readText())
            assertEquals("synced $old/loose.tex", working("$new/loose.tex").readText())
            assertTrue("a file Thoughts does not know" in kept())
            // Edited in both: the old copy waits with its own base.
            assertEquals("new edit", working("$new/both-edited.tex").readText()); assertEquals(12L, revision("$new/both-edited.tex"))
            assertEquals("old edit", working("$old/both-edited.tex").readText()); assertEquals(11L, revision("$old/both-edited.tex"))
            assertEquals(setOf("$old/both-edited.tex"), SourceFolderNames.waitingMoves)
            assertEquals("$old/both-edited.tex", SourceFolderNames.followLocal("$old/both-edited.tex"))
            // A version 5 configuration is never sent; what was written in it is kept.
            assertFalse(draft("$old/thoughts-project.json").exists())
            assertFalse(File(requests, "request-${sha("$old/thoughts-project.json").take(8)}.json").exists())
            assertTrue("""{"schema_version":5,"name":"Mine"}""" in kept())
            // Imports waiting for Sync are read where the queued change says.
            val pending = json(projectState).getAsJsonArray("pending").map { it.asJsonObject }
            assertEquals("$new/notes/only.md", pending[0].get("source_file").asString)
            assertEquals("%PDF-1", File(pending[1].get("local_path").asString).readText())
            assertEquals("${staging.path}/$new/paper.pdf", pending[1].get("local_path").asString)
            assertEquals("%PDF-2", File(pending[2].get("local_path").asString).readText())
            // The server's own map in the Project state is not rewritten.
            assertEquals(moves, DefaultFolderMove.parse(json(projectState).get(DefaultFolderMove.KEY)))
            // Comments, proposal decisions and their index.
            val comment = parse(sql.one("SELECT payloadJson FROM ThoughtsProjection") as String)
            assertEquals(edited, comment.getAsJsonObject("scope").get("source_file").asString)
            assertEquals("about $old", comment.get("contents").asString)
            assertEquals("$new/notes/only.md", sql.one("SELECT proposalSourceFile FROM ThoughtsOutbox"))
            assertEquals("$new/notes/only.md", parse(sql.one("SELECT payloadJson FROM ThoughtsOutbox") as String).get("source_file").asString)
            assertEquals(1L, sql.one("SELECT COUNT(*) FROM ThoughtsCommentScope WHERE scopeKey = ?", "project:$new"))
            assertEquals("project:$new", json(File(files, "source-comment-snapshot.json")).getAsJsonArray("scopes")[0].asString)
        }
        assertEquals(moves, migration.applied())
        assertFalse(migration.needed(moves))
        val done = phone.contents()
        phone.migration { throw Interrupted() }.run(moves)
        assertEquals(done, phone.contents())
        // An editor opened before the move saves to the new path; a new process knows that too.
        SourceFolderNames.installMoves(emptyMap())
        DefaultFolderMoveMigration.installFrom(phone.journal)
        assertEquals("$new/notes/only.md", queuedSourceFile(JsonObject(), "$legacy/notes/only.md"))
        assertEquals(setOf("$old/both-edited.tex"), SourceFolderNames.waitingMoves)
    }

    @Test fun anEditWaitingForAnotherFollowsOnceThatIsDelivered() {
        phone.fixture()
        val migration = phone.migration()
        migration.run(moves)
        assertFalse(migration.release())
        phone.deliver("$new/both-edited.tex")
        phone.sql.exec("UPDATE ThoughtsSourceSnapshot SET revision = 20 WHERE path = ?", "$new/both-edited.tex")
        assertTrue(migration.release())
        with(phone) {
            assertFalse(working(old).exists())
            assertEquals("old edit", working("$new/both-edited.tex").readText())
            assertEquals(11L, revision("$new/both-edited.tex"))
            val request = json(File(requests, "request-${sha("$old/both-edited.tex").take(8)}.json"))
            assertEquals("$new/both-edited.tex", request.get("source_file").asString)
            assertEquals("synced $old/both-edited.tex", request.get("base_contents").asString)
        }
        assertEquals(emptySet<String>(), SourceFolderNames.waitingMoves)
        assertEquals("$new/both-edited.tex", SourceFolderNames.followLocal("$old/both-edited.tex"))
        assertFalse(migration.release())
        assertEquals(moves, migration.applied())
    }

    /** Runs [run] on fresh phones, stopping it before each of its changes in turn, and finishes it as a new process does. */
    private fun interruptEverywhere(prepare: Phone.() -> Unit, run: DefaultFolderMoveMigration.() -> Unit): Int {
        fun prepared(): Phone { SourceFolderNames.installMoves(emptyMap()); return Phone().apply(prepare) }
        fun Phone.relative() = contents().mapValues { it.value.replace(root.path, "") }
        var steps = 0
        val expected = prepared().apply { migration { steps++ }.run() }.relative()
        fun stopAt(count: Int): () -> Unit { var left = count; return { if (left-- == 0) throw Interrupted() } }
        for (first in 0 until steps) {
            val second = first % 4
            val phone = prepared()
            assertThrows(Interrupted::class.java) { phone.migration(stopAt(first)).run() }
            fun resume(step: () -> Unit) {
                SourceFolderNames.installMoves(emptyMap())
                DefaultFolderMoveMigration.installFrom(phone.journal)
                phone.migration(step).run { if (interrupted()) run(emptyList()) else run() }
            }
            try { resume(stopAt(second)) } catch (_: Interrupted) { resume {} }
            assertEquals("interrupted before change $first, then $second", expected, phone.relative())
            phone.sql.connection.close(); phone.root.deleteRecursively()
        }
        return steps
    }

    @Test fun anInterruptionAtAnyStepLosesNothing() {
        assertTrue(interruptEverywhere({ fixture() }) { run(moves) } > 40)
    }

    @Test fun anInterruptedReleaseLosesNothing() {
        assertTrue(interruptEverywhere({ fixture(); migration().run(moves); deliver("$new/both-edited.tex") }) { release() } > 8)
    }

    @Test fun anEditMadeBetweenInterruptionAndResumeIsKept() {
        phone.source("$old/a.tex", 1); phone.source("$new/a.tex", 2)
        var steps = 0
        assertThrows(Interrupted::class.java) { phone.migration { if (steps++ == 3) throw Interrupted() }.run(moves) }
        phone.write(phone.working("$old/a.tex"), "edited meanwhile")
        phone.migration().run(emptyList())
        assertEquals("edited meanwhile", phone.working("$new/a.tex").readText())
        assertEquals(1L, phone.revision("$new/a.tex"))
    }

    @Test fun aRollbackIsSeenAndASecondMigrationIsFollowed() {
        phone.fixture()
        val migration = phone.migration()
        migration.run(moves)
        val followed = phone.contents()
        assertEquals(emptyList<DefaultFolderMove>(), migration.undone(moves))
        // Rolled back: no entry, or an older server that sends no field.
        assertEquals(moves, migration.undone(emptyList()))
        assertEquals(listOf(nothingThere), migration.undone(listOf(move)))
        assertFalse(migration.needed(emptyList()))
        assertEquals(followed, phone.contents())
        // Edits go on at the new path and stay unsent; then the server migrates again.
        phone.source("$new/later.tex", 30, edited = "during the rollback")
        val again = moves.map { it.copy(migrationId = "run-2") }
        assertEquals(emptyList<DefaultFolderMove>(), migration.undone(again))
        assertTrue(migration.needed(again))
        migration.run(again)
        assertFalse(migration.needed(again))
        assertEquals("during the rollback", phone.working("$new/later.tex").readText())
        assertEquals(30L, phone.revision("$new/later.tex"))
        assertEquals("old edit", phone.working("$old/both-edited.tex").readText())
        assertEquals(setOf("$old/both-edited.tex"), SourceFolderNames.waitingMoves)
        phone.deliver("$new/both-edited.tex")
        assertTrue(migration.release())
        // Rolled back once more: the first run's entries do not hide it.
        assertEquals(again, migration.undone(emptyList()).filter { it.migrationId == "run-2" })
    }

    @Test fun aSecondMigrationIntoAnotherFolderStopsBeforeAnyChange() {
        phone.fixture()
        val migration = phone.migration()
        migration.run(moves)
        val followed = phone.contents()
        for (other in listOf("docs-reading-bbbbbb", null)) {
            val problem = assertThrows(DefaultFolderMoveMigration.Problem::class.java) {
                migration.run(listOf(move.copy(migrationId = "run-2", new = other)))
            }
            assertTrue(problem.message, "fresh copy of the Library" in problem.message.orEmpty())
        }
        assertEquals(followed, phone.contents())
        // The first run moved no files of the other Project: any later entry for it is followed.
        val later = nothingThere.copy(migrationId = "run-2", new = "docs-empty-95770f")
        migration.run(listOf(move, later))
        assertFalse(migration.needed(listOf(move, later)))
    }

    /** The server adds a second entry for the same folder when a device sends it a source for a Project that had none. */
    @Test fun aLaterEntryNamesTheFolderOfAProjectThatHadNone() {
        phone.fixture()
        val migration = phone.migration()
        migration.run(moves)
        val folder = "docs-empty-95770f"
        val later = moves + nothingThere.copy(migrationId = "note", new = folder)
        assertEquals(emptyList<DefaultFolderMove>(), migration.undone(later))
        migration.run(later)
        assertFalse(migration.needed(later))
        assertEquals("$folder/a.md", SourceFolderNames.followLocal("$emptyDirectory/default/a.md"))
        val import = phone.json(phone.projectState).getAsJsonArray("pending")[2].asJsonObject
        assertEquals("${phone.staging.path}/$folder/first.pdf", import.get("local_path").asString)
        assertEquals("%PDF-2", File(import.get("local_path").asString).readText())
        // A phone that was off meanwhile gets both at once.
        val late = Phone().fixture()
        SourceFolderNames.installMoves(emptyMap())
        late.migration().run(later)
        assertEquals("%PDF-2", File(late.staging, "$folder/first.pdf").readText())
        assertFalse(File(late.staging, "$emptyDirectory/default").exists())
    }

    @Test fun anImportedFileInBothFoldersIsNotOverwritten() {
        phone.write(File(phone.staging, "$old/paper.pdf"), "one")
        phone.write(File(phone.staging, "$new/paper.pdf"), "two")
        assertThrows(DefaultFolderMoveMigration.Problem::class.java) { phone.migration().run(moves) }
        assertEquals("one", File(phone.staging, "$old/paper.pdf").readText())
        phone.write(File(phone.staging, "$old/paper.pdf"), "two")
        phone.migration().run(moves)
        assertFalse(File(phone.staging, "$old/paper.pdf").exists())
        assertEquals("two", File(phone.staging, "$new/paper.pdf").readText())
    }

    /** With the editor's own queue: an edit saved offline is listed, sent and recovered under the new path. */
    @Test fun theEditorsQueueFollows() {
        fun queue() = SourceEditQueue(phone.requests, phone.receipts, phone.sourceEditor, {}, {}, null) {}
        val path = "$old/notes/idea.tex"
        val opened = SourceSnapshot("a".repeat(64), path, 1, sha("base\n"), "base\n")
        queue().enqueueSave(opened, "paper.pdf", "c".repeat(64), "edited\n")
        phone.migration().run(moves)
        assertEquals(listOf("$new/notes/idea.tex"), queue().pendingSourceMutations().map { it.sourceFile })
        // Saved again from an editor that is still open on the old path.
        queue().enqueueSave(opened, "paper.pdf", "c".repeat(64), "edited twice\n")
        assertEquals(listOf("$new/notes/idea.tex"), queue().pendingSourceMutations().map { it.sourceFile })
        val sent = phone.requests.listFiles()!!.map { phone.json(it) }
        assertEquals(setOf("$new/notes/idea.tex"), sent.map { it.get("source_file").asString }.toSet())
        assertTrue(sent.any { it.get("contents").asString == "edited twice\n" })
        assertFalse(queue().waitsForMovedSource(phone.requests.listFiles()!!.first()))
        SourceFolderNames.installMoves(SourceFolderNames.localMoves, setOf("$new/notes/idea.tex"))
        assertTrue(queue().waitsForMovedSource(phone.requests.listFiles()!!.first()))
    }

    @Test fun entriesAreReadStrictly() {
        assertEquals(moves, DefaultFolderMove.parse(DefaultFolderMove.toJson(moves)))
        assertEquals(emptyList<DefaultFolderMove>(), DefaultFolderMove.parse(null))
        for (wrong in listOf(move.copy(migrationId = ""), move.copy(old = "docs-a"), move.copy(old = "$old/x"), move.copy(new = "../x"))) {
            assertThrows(IllegalArgumentException::class.java) { DefaultFolderMove.parse(DefaultFolderMove.toJson(listOf(wrong))) }
        }
        // Whichever spelling the manifest had, both are followed, whole path parts only.
        val pairs = DefaultFolderMove.pairs(listOf(move.copy(old = legacy), nothingThere))
        assertEquals("$new/a.tex", SourceFolderNames.rewrite("$old/a.tex", pairs))
        assertEquals("project:$new", SourceFolderNames.rewrite("project:$legacy", pairs))
        assertEquals("$directory/thoughts-project.json", SourceFolderNames.rewrite("$old/thoughts-project.json", pairs))
        assertEquals("$directory/defaults/a", SourceFolderNames.rewrite("$directory/defaults/a", pairs))
        assertEquals("$emptyDirectory/default/a.pdf", SourceFolderNames.rewrite("$emptyDirectory/default/a.pdf", pairs))
    }

    @Test fun aBundleFromBeforeTheMoveIsReadAtTheNewPaths() {
        SourceFolderNames.installMoves(DefaultFolderMove.pairs(moves))
        fun manifest(vararg paths: String) = parse("""{"sources":[${paths.joinToString { """{"path":"$it","synctex_path":"$it"}""" }}]}""")
        val read = followSourceFolderNames(manifest("$old/a.tex", "$new/b.tex")).getAsJsonArray("sources").map { it.asJsonObject }
        assertEquals(listOf("$new/a.tex", "$new/b.tex"), read.map { it.get("path").asString })
        assertEquals("$old/a.tex", read[0].get("synctex_path").asString)
        val current = manifest("$new/a.tex")
        assertEquals(current, followSourceFolderNames(current))
    }

    @Test fun theCatalogueAnswerBringsTheMoves() {
        // An app that did not know the moves stored this one: 304 would hide them.
        val state = parse("""{"downloaded":true,"projects":[],"pending":[],"projects_etag":"e1"}""")
        assertNull(catalogueEtag(state))
        keepCatalogue(state, parse("""{"projects":[],"default_folder_moves":${DefaultFolderMove.toJson(moves)}}"""))
        assertNull(catalogueEtag(state))
        state.addProperty("projects_etag", "e2")
        assertEquals("e2", catalogueEtag(state))
        assertEquals(moves, DefaultFolderMove.parse(state.get(DefaultFolderMove.KEY)))
        // A server without the field has moved nothing (any more).
        keepCatalogue(state, parse("""{"projects":[]}"""))
        assertEquals(JsonArray(), state.get(DefaultFolderMove.KEY))
    }

    @Test fun whatWaitsAfterARollbackIsSaid() {
        val message = undoneMovesMessage((1..6).map { "$new/$it.tex" }, 2)
        assertTrue(message.startsWith("The server undid moving these folders; this"))
        assertTrue(message.endsWith(" Waiting Project changes: 2. Waiting files (6): 1.tex, 2.tex, 3.tex, 4.tex, 5.tex, 6.tex"))
        assertTrue(undoneMovesMessage(List(40) { "$new/${"long-name".repeat(9)}$it.tex" }, 1234).length <= 300) // What a Sync message keeps.
        fun row(type: String, payload: String) = ThoughtsOutboxEntity(operationId = "o", deviceSequence = 1, entityType = type,
            baseRevision = null, entityId = "e", collection = "c", clientTimestamp = "t", payloadJson = payload, createdAtEpochMillis = 0)
        assertTrue(row(AGENT_PROPOSAL_RESOLUTION_ENTITY_TYPE, "{}").changesSource())
        assertTrue(row("review_card", """{"source_change":{}}""").changesSource())
        assertFalse(row("logical_comment", """{"contents":"source_change"}""").changesSource())
        assertFalse(row("review_event", "{}").changesSource())
    }
}
