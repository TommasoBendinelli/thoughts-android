package com.gitlab.mudlej.MjPdfReader.data.sync

import android.content.Context
import com.gitlab.mudlej.MjPdfReader.data.source.DefaultFolder
import com.gitlab.mudlej.MjPdfReader.data.source.SourceFolderNames
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File
import java.security.MessageDigest
import java.time.Instant

/**
 * One entry of `default_folder_moves` in the Project catalogue (docs/one-folder-kind.md of the
 * server): the server moved the files of a Project's default folder [old] into its folder [new],
 * which has files of its own. [new] is null when only the configuration was there.
 */
internal data class DefaultFolderMove(
    val migrationId: String,
    val projectId: String,
    val folderId: String,
    val old: String,
    val new: String?,
) {
    /** `.thoughts/projects/<sha256(project id)>`: the same for both spellings of [old]. */
    val directory: String get() = old.substringBeforeLast('/')

    /** A second migration after a rollback has the same paths: only the run tells the two apart. */
    val key: Pair<String, String> get() = migrationId to directory

    companion object {
        const val KEY = "default_folder_moves"
        private val OLD = Regex("""\.thoughts/projects/[0-9a-f]{64}/(default|documents)""")
        private val NEW = Regex("docs-[A-Za-z0-9][A-Za-z0-9_.-]*")

        /** The entries as the server sent them; an older server sends none. One this app cannot follow is an error. */
        fun parse(value: JsonElement?): List<DefaultFolderMove> {
            if (value == null || value.isJsonNull) return emptyList()
            return value.asJsonArray.map { element ->
                val entry = element.asJsonObject
                fun field(name: String) = entry.get(name)?.takeUnless { it.isJsonNull }?.asString
                val move = DefaultFolderMove(
                    field("migration_id").orEmpty(), field("project_id").orEmpty(), field("folder_id").orEmpty(),
                    field("old").orEmpty(), field("new"),
                )
                require(move.migrationId.isNotBlank() && OLD.matches(move.old) && move.new?.let(NEW::matches) != false) {
                    "The server moved a folder in a way this app does not know. Update Thoughts, then tap Sync."
                }
                move
            }
        }

        fun toJson(moves: List<DefaultFolderMove>): JsonArray = JsonArray().apply {
            moves.forEach { move ->
                add(JsonObject().apply {
                    addProperty("migration_id", move.migrationId); addProperty("project_id", move.projectId)
                    addProperty("folder_id", move.folderId); addProperty("old", move.old)
                    if (move.new == null) add("new", JsonNull.INSTANCE) else addProperty("new", move.new)
                })
            }
        }

        /**
         * Rule P pairs for both spellings: the configuration, then the folder. Where only the
         * configuration was, files made here since (an import waiting for Sync) stay until a later
         * entry for the same folder names one: the server adds it when it gets a source for it.
         */
        fun pairs(moves: List<DefaultFolderMove>): Map<String, String> = buildMap {
            for (move in moves) for (segment in DefaultFolder.SEGMENTS) {
                put("${move.directory}/$segment/$CONFIGURATION", "${move.directory}/$CONFIGURATION")
                if (move.new != null) put("${move.directory}/$segment", move.new)
            }
        }

        const val CONFIGURATION = "thoughts-project.json"
    }
}

/** Why sources wait after the server rolled its migration back, and what of this phone's is not sent. A Sync message has 300 characters. */
internal fun undoneMovesMessage(unsentSources: List<String>, projectChanges: Int): String = buildString {
    append("The server undid moving these folders; this device already followed. Source files and Project changes wait here until ")
    append("it moves them again. Comments and cards are synchronized.")
    if (projectChanges > 0) append(" Waiting Project changes: $projectChanges.")
    if (unsentSources.isNotEmpty()) append(" Waiting files (${unsentSources.size}): ")
        .append(unsentSources.joinToString { it.substringAfterLast('/') }.let { if (it.length > 60) it.take(59) + "…" else it })
}

/** A proposal decision, or a card change that edits its passage or markers: it waits with the sources. */
internal fun ThoughtsOutboxEntity.changesSource(): Boolean =
    entityType == AGENT_PROPOSAL_RESOLUTION_ENTITY_TYPE || entityType == AGENT_PROPOSAL_UNDO_ENTITY_TYPE ||
        JsonParser.parseString(payloadJson).asJsonObject.let { it.has("source_change") || it.has("delete_source") }

/**
 * This phone's half of the move to one kind of folder ("What a client does" in the server's
 * docs/one-folder-kind.md): for every entry of `default_folder_moves` it has not applied, it moves
 * its files, stored paths and queued changes. Runs during Sync, under the Sync lock, after
 * [DefaultFolderMigration] and [SourceFolderNamesMigration] and before a source is read or sent.
 *
 * Unlike a rename, the new folder has files of its own. A source that exists in both folders is
 * decided once, by what this phone has not sent, never by comparing the files:
 * - `move`: only the old copy exists;
 * - `replace`: the old copy has unsent edits, the new one none: the old one replaces it, with the
 *   base its edits were made on;
 * - `drop`: the old copy has none: the new one stays, and Sync brings the server's;
 * - `wait`: both have. The old copy stays where it is until the new one is delivered
 *   ([release]), so that each is sent with its own base and none is merged here.
 * A copy that is dropped although its text is not a known version is kept in merge-recoveries.
 *
 * The journal holds the decisions and is written before what it describes, and every step can be
 * repeated: an interrupted run is finished at the next start or Sync.
 */
internal class DefaultFolderMoveMigration(
    private val layout: DefaultFolderMigration.Layout,
    private val requests: File,
    private val receipts: File,
    private val sql: DefaultFolderSql? = null,
    private val lockedRewrites: List<(Map<String, String>) -> Any?> = emptyList(),
    /** Called before every change on disk; tests interrupt there. */
    private val step: () -> Unit = {},
) {
    /** A state the migration must not resolve on its own; nothing unsent was changed. */
    class Problem(message: String) : IllegalStateException(message)

    /** Sources and Project changes wait on this phone, comments and cards go on: a [Problem], or the server undid a followed move. */
    class Halted(message: String) : IllegalStateException(message)

    private data class Decision(val new: String, val action: String)

    private data class Journal(
        val phase: String = DONE,
        val startedAt: String = Instant.now().toString(),
        val applied: List<DefaultFolderMove> = emptyList(),
        /** The entries the unfinished run is applying. */
        val moves: List<DefaultFolderMove> = emptyList(),
        /** Old path of every source in the unfinished run; null until it is decided. */
        val plan: Map<String, Decision>? = null,
        /** Old path to new path of the sources that wait ([Decision.action] `wait`). */
        val waiting: Map<String, String> = emptyMap(),
    )

    fun interrupted(): Boolean = read().phase != DONE

    fun applied(): List<DefaultFolderMove> = read().applied

    /** Applied entries the server no longer has, unless it sends a new one for the same folder. */
    fun undone(server: List<DefaultFolderMove>): List<DefaultFolderMove> {
        val keys = server.map(DefaultFolderMove::key).toSet()
        val directories = server.map(DefaultFolderMove::directory).toSet()
        return applied().filter { it.key !in keys && it.directory !in directories }
    }

    fun needed(server: List<DefaultFolderMove>): Boolean = interrupted() || pending(server).isNotEmpty()

    private fun pending(server: List<DefaultFolderMove>, journal: Journal = read()): List<DefaultFolderMove> {
        val known = (journal.applied + journal.moves).map(DefaultFolderMove::key).toSet()
        return server.filter { it.key !in known }
    }

    /** Finishes an interrupted run, then applies the entries of [server] this phone has not applied. */
    fun run(server: List<DefaultFolderMove>) {
        if (interrupted()) finish(read())
        val journal = read()
        val moves = pending(server, journal).ifEmpty { return }
        for (move in moves) {
            val before = journal.applied.lastOrNull { it.directory == move.directory && it.new != null } ?: continue
            // This phone's files are in the first folder among its own; which ones is not known any more.
            if (before.new != move.new) throw Problem(
                "This device needs a fresh copy of the Library: save your unsent edits, then set up Thoughts again. Until then only " +
                    "comments and cards are synchronized. The server moved a Project's files to ${move.new ?: "no folder"}, " +
                    "but this phone moved them to ${before.new} before.",
            )
        }
        finish(journal.copy(phase = STARTED, startedAt = Instant.now().toString(), moves = moves, plan = null).also(::write))
    }

    /** Lets the old copies follow whose new copy has nothing unsent any more. True when one did. */
    fun release(): Boolean {
        val journal = read()
        if (journal.phase != DONE || journal.waiting.isEmpty()) return false
        val ready = queued().let { queued -> journal.waiting.filterValues { !unsent(it, queued) } }.ifEmpty { return false }
        finish(journal.copy(phase = STARTED, startedAt = Instant.now().toString(), waiting = journal.waiting - ready.keys,
            plan = ready.mapValues { Decision(it.value, REPLACE) }).also(::write))
        return true
    }

    private fun finish(started: Journal) {
        var journal = started
        val pairs = DefaultFolderMove.pairs(journal.moves)
        install(journal)
        fun save(phase: String, plan: Map<String, Decision>) {
            journal = journal.copy(phase = phase, plan = plan).also(::write)
        }
        if (journal.phase == STARTED) {
            val plan = (journal.plan ?: decide(pairs)).toMutableMap()
            save(STARTED, plan)
            // First make room for the old copies: a new copy is only removed while it holds nothing unsent.
            val queued = queued()
            for ((old, decision) in plan.filterValues { it.action == REPLACE }) {
                if (unsent(decision.new, queued)) plan[old] = decision.copy(action = WAIT) else clear(decision.new)
            }
            save(MOVING, plan)
        }
        if (journal.phase == MOVING) {
            val plan = journal.plan.orEmpty().toMutableMap()
            val queued = queued()
            for ((old, decision) in plan.toMap()) {
                if (decision.action == DROP && unsent(old, queued)) {
                    // Edited after the decision (an interrupted run, an editor left open).
                    plan[old] = decision.copy(action = if (unsent(decision.new, queued)) WAIT else REPLACE)
                    save(MOVING, plan)
                    if (plan.getValue(old).action == REPLACE) clear(decision.new)
                }
                val exact = mapOf(old to decision.new) + pairs
                when (plan.getValue(old).action) {
                    DROP -> { clear(old); moveNotes(old, decision.new) }
                    MOVE, REPLACE -> if (!moveSource(old, decision.new, exact)) {
                        plan[old] = decision.copy(action = WAIT)
                        save(MOVING, plan)
                    }
                }
            }
            moveOtherFiles(journal.moves, pairs)
            save(REWRITING, plan)
        }
        val plan = journal.plan.orEmpty()
        val waiting = journal.waiting + plan.filterValues { it.action == WAIT }.mapValues { it.value.new }
        // The pairs cover every source but one that waited and now follows; a waiting path is its own new name.
        val map = pairs + plan.filterKeys { pairs.isEmpty() }.mapValues { it.value.new } + waiting.keys.associateWith { it }
        for (tree in listOf(layout.sourceEditor) + layout.jsonTrees) SourceFolderNamesMigration.rewriteJsonTree(layout, tree, map, step)
        lockedRewrites.forEach { step(); it(map) }
        step()
        SourceFolderNamesMigration.dropCaches(layout)
        delete(File(layout.sourceEditor, "offline/working-observations.json"))
        step()
        sql?.let { SourceFolderNamesMigration.rewriteDatabase(it, map, plan.filterValues { step -> step.action == REPLACE }.mapValues { it.value.new }) }
        journal = journal.copy(phase = DONE, applied = journal.applied + journal.moves, moves = emptyList(), plan = null, waiting = waiting)
        write(journal)
        install(journal)
    }

    // Decisions ------------------------------------------------------------------------------

    private fun decide(pairs: Map<String, String>): Map<String, Decision> {
        val queued = queued()
        val olds = pairs.keys.filter { !it.endsWith("/${DefaultFolderMove.CONFIGURATION}") }
        val paths = sortedSetOf<String>()
        for (old in olds) File(workingTree, old).walkTopDown().filter(File::isFile)
            .forEach { paths += it.relativeTo(workingTree).invariantSeparatorsPath }
        for (directory in listOf(drafts, working, materialization)) for (file in jsonFiles(directory)) {
            json(file)?.text("source_file")?.let(paths::add)
        }
        paths += queued.keys
        return paths.filter { path -> olds.any { path.startsWith("$it/") } && path !in pairs }.associateWith { old ->
            val new = SourceFolderNames.rewrite(old, pairs)
            val tracked = keyed(working, new).isFile || keyed(drafts, new).isFile || new in queued
            Decision(new, when {
                !tracked && !File(workingTree, new).exists() -> MOVE
                unsent(old, queued) && unsent(new, queued) -> WAIT
                unsent(old, queued) || !tracked -> REPLACE
                else -> DROP
            })
        }
    }

    /** Paths of queued saves and conflict resolutions the server has not confirmed. */
    private fun queued(): Map<String, Set<String>> = jsonFiles(requests).mapNotNull { file ->
        val path = json(file)?.takeIf { it.text("action") in setOf("save", "resolve_conflict") }?.text("source_file")
        path?.takeIf { !confirmed(file.nameWithoutExtension) }?.let { it to file.nameWithoutExtension }
    }.groupBy({ it.first }, { it.second }).mapValues { it.value.toSet() }

    /** Whether the server lacks an edit of [path]: queued, a draft, or a working file that is not its synced version. */
    private fun unsent(path: String, queued: Map<String, Set<String>>): Boolean {
        if (path in queued) return true
        json(keyed(drafts, path))?.let { draft ->
            val request = draft.text("resolution_request_id") ?: draft.text("request_id")
            if (request == null || !confirmed(request)) return true
        }
        val state = json(keyed(working, path)) ?: return false
        val file = File(workingTree, path)
        return file.isFile && sha256(file) != state.text("base_sha256")
    }

    private fun confirmed(requestId: String): Boolean = json(File(receipts, "$requestId.json"))?.let {
        it.text("status") == "success" && it.get("applied")?.asBoolean == true
    } == true

    // Files ----------------------------------------------------------------------------------

    /** Removes this phone's copy of [path], which holds nothing unsent; a text that is not its synced version is kept aside. */
    private fun clear(path: String) {
        val file = File(workingTree, path)
        if (file.isFile) {
            if (sha256(file) != json(keyed(working, path))?.text("base_sha256")) keepAside(file.readBytes(), path)
            delete(file)
        }
        for (directory in listOf(drafts, materialization, working)) delete(keyed(directory, path))
        delete(File(appWritten, sha256(path)))
    }

    /** False, moving nothing, when both copies have a draft: the new one was edited since the decision. */
    private fun moveSource(old: String, new: String, map: Map<String, String>): Boolean {
        val draft = keyed(drafts, new)
        if (keyed(drafts, old).isFile && draft.isFile && draft.readText() != rewritten(keyed(drafts, old), map)) return false
        for (directory in listOf(drafts, working, materialization)) {
            val from = keyed(directory, old)
            if (!from.isFile) continue
            step()
            DefaultFolderMigration.atomicWrite(keyed(directory, new), rewritten(from, map))
            delete(from)
        }
        rename(File(appWritten, sha256(old)), File(appWritten, sha256(new)))
        moveNotes(old, new)
        val target = File(workingTree, new)
        if (File(workingTree, old).isFile && target.isFile) keepAside(target.readBytes(), new)
        val source = File(workingTree, old)
        rename(source, target)
        generateSequence(source.parentFile, File::getParentFile).takeWhile { it != workingTree && it.delete() }.count() // Only empty ones go.
        return true
    }

    /** The proposal review journal (left where it is when the new path has one) and kept recoveries. */
    private fun moveNotes(old: String, new: String) {
        val (oldKey, newKey) = sha256(old) to sha256(new)
        val journal = File(layout.proposalReview, "$oldKey.json")
        if (journal.isFile && !File(layout.proposalReview, "$newKey.json").exists()) {
            // The journal itself last: until then an interrupted move starts again.
            for (sibling in layout.proposalReview.listFiles().orEmpty().filter { it.name.startsWith("$oldKey.") && it != journal }) {
                rename(sibling, File(layout.proposalReview, newKey + sibling.name.removePrefix(oldKey)))
            }
            rename(journal, File(layout.proposalReview, "$newKey.json"))
        }
        for (file in recoveries.listFiles().orEmpty().filter { it.name.startsWith("$oldKey.") }) {
            val target = File(recoveries, newKey + file.name.removePrefix(oldKey))
            rename(file, if (target.exists()) File(recoveries, "${target.name}.${sha256(file)}") else target)
        }
    }

    /** What is left in the old folders: the replaced configuration, and imported PDFs waiting for Sync. */
    private fun moveOtherFiles(moves: List<DefaultFolderMove>, pairs: Map<String, String>) {
        for (move in moves) for (segment in DefaultFolder.SEGMENTS) {
            val old = "${move.directory}/$segment"
            val configuration = "$old/${DefaultFolderMove.CONFIGURATION}"
            // A version 5 configuration edited here is never sent: the server refuses it.
            for (id in queued()[configuration].orEmpty()) File(requests, "$id.json").let { request ->
                json(request)?.text("contents")?.let { keepAside(it.toByteArray(), configuration) }
                delete(request)
            }
            clear(configuration)
            pairs[old]?.let { new ->
                for (root in layout.folderRoots.drop(1)) for (file in File(root, old).walkTopDown().filter(File::isFile).toList()) {
                    val target = File(File(root, new), file.relativeTo(File(root, old)).path)
                    if (target.isFile && !DefaultFolderMigration.sameBytes(file, target)) throw Problem(
                        "An imported file is in two folders on this phone: ${file.path} and ${target.path}. Remove one, then tap Sync.",
                    )
                    rename(file, target)
                }
            }
            for (root in layout.folderRoots) File(root, old).walkBottomUp().filter(File::isDirectory).forEach { it.delete() } // Only empty ones go.
        }
    }

    private fun rename(from: File, to: File) {
        if (!from.exists()) return
        step()
        to.parentFile?.mkdirs()
        check(from.renameTo(to)) { "${from.path} could not be moved to ${to.path}" }
    }

    private fun delete(file: File) {
        if (!file.exists()) return
        step()
        check(file.delete()) { "${file.path} could not be removed" }
    }

    /** Named by its contents, so nothing kept earlier is overwritten. */
    private fun keepAside(contents: ByteArray, path: String) {
        step()
        val kept = File(recoveries, "${sha256(path)}.moved.${sha256(contents)}")
        if (kept.isFile) return
        kept.parentFile?.mkdirs()
        val temporary = File(recoveries, ".${kept.name}.tmp")
        temporary.writeBytes(contents)
        check(temporary.renameTo(kept)) { "The text of $path could not be kept" }
    }

    private val workingTree get() = layout.folderRoots.first()
    private val offline = File(layout.sourceEditor, "offline")
    private val drafts = File(layout.sourceEditor, "drafts")
    private val working = File(offline, "working")
    private val materialization = File(offline, "materialization")
    private val appWritten = File(offline, "app-written")
    private val recoveries = File(offline, "merge-recoveries")

    private fun keyed(directory: File, path: String) = File(directory, "${sha256(path)}.json")
    private fun jsonFiles(directory: File) = directory.listFiles().orEmpty().filter { it.isFile && it.extension == "json" }.sortedBy(File::getName)
    private fun json(file: File): JsonObject? =
        if (file.isFile) runCatching { JsonParser.parseString(file.readText()).asJsonObject }.getOrNull() else null
    private fun JsonObject.text(name: String) = get(name)?.takeIf { it.isJsonPrimitive }?.asString?.takeIf(String::isNotBlank)
    private fun rewritten(file: File, map: Map<String, String>): String =
        SourceFolderNames.rewriteJsonValues(JsonParser.parseString(file.readText()), map, SourceFolderNamesMigration.SKIP_KEYS).toString()
    private fun sha256(text: String) = DefaultFolderMigration.sha256(text)
    private fun sha256(file: File): String = sha256(file.readBytes())
    private fun sha256(contents: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(contents).joinToString("") { "%02x".format(it) }

    // Journal --------------------------------------------------------------------------------

    private fun read(): Journal = readJournal(layout.journal)

    private fun write(journal: Journal) {
        step()
        DefaultFolderMigration.atomicWrite(layout.journal, JsonObject().apply {
            addProperty("schema_version", 1)
            addProperty("phase", journal.phase)
            addProperty("started_at", journal.startedAt)
            addProperty("updated_at", Instant.now().toString())
            add("applied", DefaultFolderMove.toJson(journal.applied))
            add("moves", DefaultFolderMove.toJson(journal.moves))
            add("waiting", JsonObject().apply { journal.waiting.forEach(::addProperty) })
            journal.plan?.let { plan ->
                add("plan", JsonObject().apply {
                    for ((old, decision) in plan) add(old, JsonObject().apply {
                        addProperty("new", decision.new); addProperty("action", decision.action)
                    })
                })
            }
        }.toString())
    }

    companion object {
        private const val STARTED = "started"
        private const val MOVING = "moving"
        private const val REWRITING = "rewriting"
        private const val DONE = "done"
        private const val MOVE = "move"
        private const val REPLACE = "replace"
        private const val DROP = "drop"
        private const val WAIT = "wait"

        fun journal(context: Context): File = File(context.noBackupFilesDir, "thoughts-sync/default-folder-moves.json")

        /** A journal that cannot be read is an error: taken as empty, applied moves would look new. */
        private fun readJournal(file: File): Journal {
            if (!file.isFile) return Journal()
            val value = JsonParser.parseString(file.readText()).asJsonObject
            return Journal(
                phase = value.get("phase").asString,
                startedAt = value.get("started_at").asString,
                applied = DefaultFolderMove.parse(value.get("applied")),
                moves = DefaultFolderMove.parse(value.get("moves")),
                plan = value.getAsJsonObject("plan")?.entrySet()?.associate { (old, decision) ->
                    old to decision.asJsonObject.let { Decision(it.get("new").asString, it.get("action").asString) }
                },
                waiting = value.getAsJsonObject("waiting").entrySet().associate { it.key to it.value.asString },
            )
        }

        private fun install(journal: Journal) = SourceFolderNames.installMoves(
            DefaultFolderMove.pairs(journal.applied + journal.moves),
            journal.waiting.keys + journal.plan.orEmpty().filterValues { it.action == WAIT }.keys,
        )

        /** Reads the journal once at process start: paths in the old folders are followed from then on. */
        fun install(context: Context) = installFrom(journal(context))

        internal fun installFrom(journal: File) {
            runCatching { install(readJournal(journal)) }
        }

        fun forContext(context: Context, database: androidx.room.RoomDatabase) = DefaultFolderMoveMigration(
            SourceFolderNamesMigration.layout(context, journal(context)),
            ThoughtsLocalStore.sourceRequests(),
            ThoughtsLocalStore.sourceReceipts(),
            RoomDefaultFolderSql(database),
            listOf(
                { map -> LibraryProjectStore(context).rewriteQueuedChanges(map) },
                { map -> DocumentIdentityStore().rewriteSourceFolderNames(map) },
            ),
        )
    }
}
