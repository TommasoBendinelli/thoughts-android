package com.gitlab.mudlej.MjPdfReader.data.sync

import com.gitlab.mudlej.MjPdfReader.data.source.DefaultFolder
import com.gitlab.mudlej.MjPdfReader.ui.reader.agentProjectConfigurationPath
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Version 6 Projects (docs/one-folder-kind.md of the server), from a catalogue the server made. */
class OneFolderKindTest {
    private val catalogue = JsonParser.parseString(
        requireNotNull(javaClass.getResource("/project-manifest-v6/catalogue.json")).readText()).asJsonObject
    private val before get() = catalogue.getAsJsonObject("before").getAsJsonArray("projects").deepCopy()
    private val after get() = catalogue.getAsJsonObject("after").getAsJsonArray("projects").deepCopy()

    private fun JsonArray.project(id: String) = map { it.asJsonObject }.single { it.get("id").asString == id }
    private val JsonObject.configuration get() = getAsJsonObject("project_configuration")
    private fun JsonObject.names(list: String) = getAsJsonArray(list).map { it.asJsonObject.get("name").asString }
    private fun JsonObject.files() = getAsJsonArray("sources").flatMap { source ->
        source.asJsonObject.getAsJsonArray("files").map { it.asJsonObject.get("id").asString }
    }
    private fun op(action: String, project: String, values: String = "{}") = JsonParser.parseString(values).asJsonObject.apply {
        addProperty("operation_id", "$action-$project"); addProperty("project_id", project); addProperty("action", action)
    }
    private fun import(project: String, name: String, id: String = "new-pdf") = op("import", project,
        """{"document_id":"$id","filename":"$name.pdf","name":"$name","sha256":"${"a".repeat(64)}","size_bytes":9,"local_path":"/staged/$name.pdf"}""")
    private fun shown(projects: JsonArray, vararg pending: JsonObject) = projectsWithQueuedChanges(JsonObject().apply {
        add("projects", projects); add("pending", JsonArray().apply { pending.forEach(::add) })
    })

    @Test fun theCatalogueShowsItsFoldersAndNoOther() {
        val reading = shown(after).project("new:reading")
        assertEquals(listOf("a", "b", "Paper"), reading.names("documents"))
        assertEquals(listOf("docs-reading-aaaaaa", "docs-figures-bbbbbb"), reading.names("sources"))
        assertEquals(listOf("docs-reading-aaaaaa/notes/a.md", "docs-reading-aaaaaa/paper.pdf", "docs-figures-bbbbbb/tex/source/b.tex"), reading.files())
        assertEquals(listOf("docs-reading-aaaaaa", "docs-figures-bbbbbb"), connectedSourceProjects(reading))
        assertFalse(shown(after).toString().contains("default", ignoreCase = true))
        // Nothing the phone does with a Project changes its version.
        assertEquals(after.project("new:reading").configuration, reading.configuration)
    }

    @Test fun theManifestIsInNoFolder() {
        val reading = shown(before).project("new:reading")
        val directory = ".thoughts/projects/" + DefaultFolder.projectKey("new:reading")
        assertEquals("$directory/thoughts-project.json", agentProjectConfigurationPath(reading))
        assertNull(defaultSourceFolder(reading))
        assertEquals(directory, stagedImportFolder(reading))
        // A version 5 Project keeps both in its default folder.
        val older = JsonObject().apply { addProperty("id", "new:older"); add("project_configuration", emptyProjectConfiguration("new:older", "Older", "default")) }
        assertEquals(DefaultFolder.path("new:older", "default"), stagedImportFolder(older))
        assertEquals(DefaultFolder.path("new:older", "default") + "/thoughts-project.json", agentProjectConfigurationPath(older))
    }

    @Test fun aQueuedImportGoesToTheFirstFolderAsOnTheServer() {
        val queued = shown(before, import("new:reading", "paper")).project("new:reading")
        val synced = shown(after).project("new:reading")
        assertEquals(synced.files(), queued.files())
        val document = queued.getAsJsonArray("documents").last().asJsonObject
        assertEquals("docs-reading-aaaaaa/paper.pdf", document.get("managed_path").asString)
        assertEquals("/staged/paper.pdf", document.get("local_path").asString)
        assertEquals(synced.configuration.getAsJsonArray("documents").last().asJsonObject.get("source"),
            queued.configuration.getAsJsonArray("documents").last().asJsonObject.get("source"))
        assertEquals(6, queued.configuration.get("schema_version").asInt)
        requireOneFolderKind(queued.configuration)
    }

    @Test fun aPdfTheProjectHasStaysInItsFolder() {
        val projects = after
        val configuration = projects.project("new:reading").configuration
        val second = configuration.getAsJsonArray("source_folders")[1].asJsonObject
        configuration.getAsJsonArray("documents").last().asJsonObject.getAsJsonObject("source").add("folder_id", second.get("folder_id"))
        assertEquals(second, importFolder(configuration, "paper.pdf"))
        assertEquals("docs-reading-aaaaaa", importFolder(configuration, "other.pdf")!!.get("path").asString)
    }

    @Test fun aProjectWithoutFoldersTakesItsFirstImports() {
        val rename = op("rename_document", "new:empty", """{"document_id":"one","name":"Renamed"}""")
        val order = op("order", "new:empty", """{"documents":["two","one"]}""")
        val queued = shown(before, import("new:empty", "first", "one"), import("new:empty", "second", "two"), rename, order).project("new:empty")
        assertEquals(listOf("second", "Renamed"), queued.names("documents"))
        assertFalse(queued.getAsJsonArray("documents").first().asJsonObject.has("managed_path"))
        // The server names the folder: none is made up here.
        assertEquals(0, queued.getAsJsonArray("sources").size())
        requireOneFolderKind(queued.configuration)
        val removed = shown(before, import("new:empty", "first", "one"), op("remove_document", "new:empty", """{"document_id":"one"}"""))
        assertEquals(0, removed.project("new:empty").getAsJsonArray("documents").size())
        // After Sync, the created folder has the Project's name.
        val synced = shown(after).project("new:empty")
        assertEquals(listOf("Empty"), synced.names("sources"))
        assertTrue("docs-empty-95770f/first.pdf" in synced.files())
    }

    /** Also for a Project made offline, whose import waited in the default folder it was shown with. */
    @Test fun aDeliveredImportMovesToTheFolderTheServerChose() {
        val answer = catalogue.getAsJsonObject("after")
        val import = import("new:empty", "first", "one")
        assertEquals("docs-empty-95770f/first.pdf", stagedImportTarget(answer, import))
        assertNull(stagedImportTarget(answer, import("new:gone", "first")))
        val older = JsonObject().apply { add("projects", JsonArray().apply { add(JsonObject().apply {
            addProperty("id", "new:empty"); add("project_configuration", emptyProjectConfiguration("new:empty", "Empty", "default"))
        }) }) }
        assertNull(stagedImportTarget(older, import))
        val root = java.nio.file.Files.createTempDirectory("staged-import").toFile()
        try {
            fun staged(text: String) = java.io.File(root, "default/first.pdf").apply { parentFile!!.mkdirs(); writeText(text) }
            val target = java.io.File(root, "docs-empty-95770f/first.pdf")
            assertEquals(target, moveStagedImport(staged("%PDF-1"), target))
            assertNull(moveStagedImport(target, target))
            assertEquals(target, moveStagedImport(staged("%PDF-1"), target))
            assertFalse(java.io.File(root, "default/first.pdf").exists())
            // Never over another file.
            assertNull(moveStagedImport(staged("%PDF-2"), target))
            assertEquals("%PDF-1", target.readText())
            assertTrue(java.io.File(root, "default/first.pdf").exists())
        } finally { root.deleteRecursively() }
    }

    @Test fun onlyNotesOfItsFoldersAreOffered() {
        val reading = shown(before).project("new:reading")
        val directory = ".thoughts/projects/" + DefaultFolder.projectKey("new:reading")
        assertTrue(isIncludableSource(reading, "docs-reading-aaaaaa/notes/new.md"))
        for (path in listOf("$directory/documents/a.md", "$directory/default/a.md", "docs-reading-aaaaaa/paper.pdf", "docs-other/a.md"))
            assertFalse(path, isIncludableSource(reading, path))
        val note = op("include_source", "new:reading", """{"source_file":"docs-reading-aaaaaa/notes/new.md","new_document_id":"note"}""")
        val added = shown(before, note).project("new:reading").getAsJsonArray("documents").last().asJsonObject
        assertEquals("docs-reading-aaaaaa/notes/new.md", added.get("source_file").asString)
    }

    @Test fun versionFiveProjectsBesideItStayAsTheyAre() {
        val projects = before.apply { add(JsonObject().apply {
            addProperty("id", "new:older"); addProperty("name", "Older"); addProperty("revision", 1); add("documents", JsonArray())
            add("project_configuration", emptyProjectConfiguration("new:older", "Older", "documents"))
        }) }.let { shown(it, import("new:older", "paper")) }
        val older = projects.project("new:older")
        assertEquals(5, older.configuration.get("schema_version").asInt)
        assertEquals(listOf("Default source folder"), older.names("sources"))
        val folder = DefaultFolder.path("new:older", "documents")
        assertEquals(listOf("$folder/thoughts-project.json", "$folder/paper.pdf"), older.files())
        assertEquals("$folder/paper.pdf", older.getAsJsonArray("documents").single().asJsonObject.get("managed_path").asString)
        assertEquals(6, projects.project("new:reading").configuration.get("schema_version").asInt)
    }

    /** The server decides alike: version 6 once the Library has a version 6 Project or recorded moves. */
    @Test fun aNewProjectHasTheVersionTheServerGivesIt() {
        val create = op("create", "new:made", """{"name":"Made"}""")
        fun made(projects: JsonArray, moves: String?) = projectsWithQueuedChanges(JsonObject().apply {
            add("projects", projects); add("pending", JsonArray().apply { add(create); add(import("new:made", "paper")) })
            moves?.let { add("default_folder_moves", JsonParser.parseString(it)) }
        }).project("new:made")
        val move = """[{"migration_id":"m","project_id":"p","folder_id":"f","old":"${DefaultFolder.path("p", "default")}","new":null}]"""
        for (project in listOf(made(before, null), made(before, "[]"), made(JsonArray(), move))) {
            assertEquals(6, project.configuration.get("schema_version").asInt)
            assertEquals(0, project.configuration.getAsJsonArray("source_folders").size())
            assertEquals(listOf("paper"), project.names("documents"))
            assertEquals(".thoughts/projects/" + DefaultFolder.projectKey("new:made"), stagedImportFolder(project))
            requireOneFolderKind(project.configuration)
        }
        for (project in listOf(made(JsonArray(), null), made(JsonArray(), "[]"))) {
            assertEquals(5, project.configuration.get("schema_version").asInt)
            assertEquals(DefaultFolder.path("new:made", "documents"), stagedImportFolder(project))
        }
    }

    @Test fun aChangeQueuedForTheFormerDefaultFolderHidesNoProject() {
        val stale = op("include_source", "new:reading",
            """{"source_file":"${DefaultFolder.path("new:reading", "default")}/a.md","new_document_id":"note"}""")
        val skipped = mutableListOf<RuntimeException>()
        val state = JsonObject().apply { add("projects", before); add("pending", JsonArray().apply { add(stale) }) }
        assertEquals(2, projectsWithQueuedChanges(state, skipped::add).size())
        assertEquals(1, skipped.size)
    }

    @Test fun invalidManifestsAreRefused() {
        fun refused(change: (JsonObject) -> Unit) {
            val projects = after.apply { change(project("new:reading").configuration) }
            assertThrows(IllegalArgumentException::class.java) { currentManifestProjects(projects) }
        }
        fun JsonObject.folder(index: Int) = getAsJsonArray("source_folders")[index].asJsonObject
        fun JsonObject.source(index: Int) = getAsJsonArray("documents")[index].asJsonObject.getAsJsonObject("source")
        assertEquals(2, currentManifestProjects(after).size())
        refused { it.addProperty("schema_version", 7) }
        refused { it.addProperty("kind", "thoughts-library-project") }
        refused { it.add("default_folder_id", it.folder(0).get("folder_id")) }
        refused { it.folder(0).addProperty("path", DefaultFolder.path("new:reading", "default")) }
        refused { it.folder(1).addProperty("path", "docs-READING-aaaaaa") }
        refused { it.folder(1).add("folder_id", it.folder(0).get("folder_id")) }
        // Documents need a folder of the Project.
        refused { it.add("source_folders", JsonArray()) }
        // An imported PDF lies directly in a folder, under a filename the Project has once.
        refused { it.source(2).addProperty("path", "papers/paper.pdf") }
        refused {
            it.getAsJsonArray("documents").add(it.getAsJsonArray("documents")[2].deepCopy())
            it.source(3).add("folder_id", it.folder(1).get("folder_id")); it.source(3).addProperty("path", "Paper.pdf")
        }
    }

    @Test fun aProjectInBothVersionsIsRefused() {
        val both = before.apply { add(JsonObject().apply {
            addProperty("id", "new:reading"); add("documents", JsonArray())
            add("project_configuration", emptyProjectConfiguration("new:reading", "Reading", "default"))
        }) }
        assertThrows(IllegalArgumentException::class.java) { currentManifestProjects(both) }
    }
}
