// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.data.review

import com.gitlab.mudlej.MjPdfReader.data.review.ReviewCardFeedback.Region
import com.gitlab.mudlej.MjPdfReader.data.sync.ThoughtsLocalStore
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * Reading overlays (thoughts-server protocol/reading-overlays.md): an agent's reading guide over a
 * Library PDF, a `reading_overlay` record (collection `reading-overlays`, entity id = `overlay_id`)
 * whose marks say what to read carefully, skim or skip, or only remark on, each with the agent's
 * comment. It belongs to the agent, not to the user: it is kept apart from the user's comments and
 * feedback, and this phone never makes one.
 *
 * It syncs as document feedback does (§2): last revision wins on (revision, deleted, `updated_at`,
 * origin id), a delete is sticky. The user's two edits are revisions too: Delete Mark writes the
 * record again without that mark (the last mark's deletion is the overlay's tombstone instead) and
 * Delete Overlay writes `deleted: true`. Payloads are kept whole, so fields this phone does not know
 * survive both, a mark's `note_id` and any field of a mark among them (the server replaces `marks`
 * with what the phone sends). The marks' anchors are never changed here: a passage is found again at display time.
 */
object ReadingOverlays {
    const val ENTITY_TYPE = "reading_overlay"
    const val COLLECTION = "reading-overlays"
    const val CAPABILITY = "reading_overlays_v1"
    const val MAX_MARKS = 500
    /** Characters of a mark's quote the Overlay tab shows (spec §4). */
    const val QUOTE_START_LENGTH = 100
    /** Fixed by the first write (spec §1); `document.document_id` too, kept apart. */
    private val IMMUTABLE_FIELDS = listOf("author", "created_at", "created_origin_id")
    private val MARK_ID = Regex("[A-Za-z0-9_-]{1,16}")
    private val UUID_PATTERN = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
    private val SHA256 = Regex("[0-9a-f]{64}")

    /** What a mark advises (spec §1). */
    enum class Kind(val wire: String) {
        /** Read this carefully. */
        READ("read"),
        /** Read quickly. */
        SKIM("skim"),
        /** The user can leave it out, usually because they know it. */
        SKIP("skip"),
        /** No advice, only the comment. */
        NOTE("note");

        companion object {
            fun of(value: String): Kind? = entries.firstOrNull { it.wire == value }
        }
    }

    /** One mark of an overlay: its passage (document feedback's anchor) and the agent's comment. */
    class Mark internal constructor(val payload: JsonObject) {
        val id: String get() = payload.string("mark_id")
        /** What it advises; a kind this phone does not know is shown as a note, as the Mac does. */
        val kind: Kind get() = Kind.of(payload.string("kind")) ?: Kind.NOTE
        val comment: String get() = payload.string("comment")
        /**
         * The agent note that explains the mark at length (spec §4, "Mark notes"), lowercase; null
         * when it has none or the id is not a UUID. Kept in [payload] whatever it holds.
         */
        val noteId: String? get() = payload.string("note_id").trim().lowercase().takeIf { it.matches(UUID_PATTERN) }
        private val anchor: JsonObject? get() = payload.obj("anchor")
        private val quote: JsonObject? get() = anchor?.obj("quote")
        private val pdf: JsonObject? get() = anchor?.obj("pdf")
        val exact: String get() = quote?.string("exact").orEmpty()
        val prefix: String get() = quote?.string("prefix").orEmpty()
        val suffix: String get() = quote?.string("suffix").orEmpty()
        val pdfDocumentId: String get() = pdf?.string("document_id").orEmpty()
        val pdfSha256: String get() = pdf?.string("pdf_sha256").orEmpty()
        /** One rectangle per line, in reading order: 1-based page, normalized top-left `[left, top, right, bottom]`. */
        val regions: List<Region> by lazy {
            pdf?.get("regions")?.takeIf { it.isJsonArray }?.asJsonArray?.mapNotNull { value ->
                val region = value.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
                val page = region.get("page")?.takeIf { it.isNumber() }?.asInt?.takeIf { it >= 1 } ?: return@mapNotNull null
                val rect = region.get("rect")?.takeIf { it.isJsonArray }?.asJsonArray
                    ?.takeIf { it.size() == 4 && it.all { number -> number.isNumber() } } ?: return@mapNotNull null
                Region(page, rect[0].asDouble, rect[1].asDouble, rect[2].asDouble, rect[3].asDouble)
            }.orEmpty()
        }

        /** The quote as the Overlay tab starts it: whitespace folded, at most [length] code points, then "…". */
        fun quoteStart(length: Int = QUOTE_START_LENGTH): String {
            val folded = exact.replace(Regex("\\s+"), " ").trim()
            val codePoints = folded.codePointCount(0, folded.length)
            if (codePoints <= length) return folded
            return folded.substring(0, folded.offsetByCodePoints(0, length)).trimEnd() + "…"
        }

        override fun equals(other: Any?): Boolean = other is Mark && other.payload == payload
        override fun hashCode(): Int = payload.hashCode()
    }

    /** An overlay as the server or this phone holds it; [payload] is the whole record. */
    class Overlay internal constructor(val payload: JsonObject) {
        val id: String get() = payload.string("overlay_id")
        val title: String get() = payload.string("title")
        val summary: String get() = payload.string("summary")
        private val document: JsonObject? get() = payload.obj("document")
        val documentId: String get() = document?.string("document_id").orEmpty()
        /** The exact PDF bytes the current marks were placed on. */
        val pdfSha256: String get() = document?.string("pdf_sha256").orEmpty()
        val filename: String get() = document?.string("filename").orEmpty()
        private val author: JsonObject? get() = payload.obj("author")
        val agent: String get() = author?.string("agent").orEmpty()
        /** The name the user knows the agent by; the agent's id when it has none. */
        val authorLabel: String get() = author?.string("label")?.trim()?.ifEmpty { null } ?: agent
        val conversationId: String get() = author?.string("conversation_id").orEmpty()
        val conversationUrl: String get() = author?.string("conversation_url").orEmpty()
        /** The marks this phone can show, in the record's (reading) order; others stay in [payload]. */
        val marks: List<Mark> by lazy {
            payload.get("marks")?.takeIf { it.isJsonArray }?.asJsonArray?.mapNotNull { value ->
                value.takeIf { it.isJsonObject }?.asJsonObject?.let(::Mark)
                    ?.takeIf { it.id.isNotEmpty() && it.exact.isNotBlank() && it.regions.isNotEmpty() }
            }.orEmpty()
        }
        val revision: Long get() = payload.get("revision")?.takeIf { it.isNumber() }?.asLong ?: 1L
        val createdAt: String get() = payload.string("created_at")
        val updatedAt: String get() = payload.string("updated_at")
        val originId: String get() = payload.string("origin_id")
        val deleted: Boolean get() = payload.get("deleted")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean == true

        fun mark(markId: String): Mark? = marks.firstOrNull { it.id == markId }

        override fun equals(other: Any?): Boolean = other is Overlay && other.payload == payload
        override fun hashCode(): Int = payload.hashCode()
        override fun toString(): String = payload.toString()
    }

    data class Upload(
        val operationId: String,
        val entityId: String,
        val baseRevision: Long?,
        val clientTimestamp: String,
        val payload: JsonObject,
    )

    // ---- Pure rules -------------------------------------------------------------------------

    /**
     * Reads a record from the server or from storage; null when it is not an overlay this phone can
     * keep: no valid `overlay_id` or `document.document_id`, no title, or no revision and times.
     * Marks are read one by one ([Overlay.marks]); one this phone cannot show is kept, not shown.
     */
    fun parse(payload: JsonObject): Overlay? = runCatching {
        val overlay = Overlay(payload.deepCopy())
        require(ReviewCardFeedback.validUuid4(overlay.id))
        require(ReviewCardFeedback.validUuid4(overlay.documentId.lowercase()))
        require(overlay.title.isNotBlank())
        require(payload.get("revision")?.isNumber() == true && overlay.revision >= 1)
        require(overlay.createdAt.isNotBlank() && overlay.updatedAt.isNotBlank())
        require(payload.get("marks")?.isJsonArray != false)
        overlay
    }.getOrNull()

    /**
     * Server write priority (document-feedback.md §3): revision, then deleted (a delete ranks above
     * a non-delete), then `updated_at` and origin id. At equal revision a delete wins whatever the
     * times or arrival order; only a higher revision revives a deleted overlay.
     */
    internal fun priority(a: Overlay, b: Overlay): Int =
        compareValuesBy(a, b, { it.revision }, { it.deleted }, { it.updatedAt }, { it.originId })

    /** Whether [incoming] replaces [stored] on the server. */
    fun wins(incoming: Overlay, stored: Overlay?): Boolean = stored == null || priority(incoming, stored) > 0

    /**
     * The record in effect after [incoming] is applied to [stored]: the winner, with the author,
     * creation time, creating origin and document id the first write fixed (spec §1).
     */
    fun merge(stored: Overlay?, incoming: Overlay): Overlay {
        if (stored == null) return incoming
        if (!wins(incoming, stored)) return stored
        val payload = incoming.payload.deepCopy()
        IMMUTABLE_FIELDS.forEach { key -> stored.payload.get(key)?.let { payload.add(key, it.deepCopy()) } }
        stored.payload.obj("document")?.get("document_id")?.let { documentId ->
            val document = payload.obj("document") ?: JsonObject().also { payload.add("document", it) }
            document.add("document_id", documentId.deepCopy())
        }
        return Overlay(payload)
    }

    /** The document's overlays in effect, newest first (by `created_at`); deleted ones are left out. */
    fun visible(records: Collection<Overlay>, documentId: String): List<Overlay> =
        records.filter { !it.deleted && it.documentId.equals(documentId, ignoreCase = true) }
            .sortedWith(compareByDescending<Overlay> { it.createdAt }.thenBy { it.id })

    /**
     * The revision Delete Mark writes (spec §2): revision + 1 without mark [markId]; when it was the
     * last mark, the overlay's tombstone instead (the server refuses an overlay without marks, so
     * the last mark stays in it). Null when the overlay is deleted or has no such mark.
     */
    fun withoutMark(overlay: Overlay, markId: String, originId: String, now: Instant): Overlay? {
        if (overlay.deleted) return null
        val marks = overlay.payload.get("marks")?.takeIf { it.isJsonArray }?.asJsonArray ?: return null
        val kept = JsonArray()
        var found = false
        marks.forEach { value ->
            val id = value.takeIf { it.isJsonObject }?.asJsonObject?.string("mark_id")
            if (id == markId && !found) found = true else kept.add(value.deepCopy())
        }
        if (!found) return null
        if (kept.size() == 0) return tombstone(overlay, originId, now)
        return nextRevision(overlay, now, originId) { add("marks", kept) }
    }

    /** The revision Delete Overlay writes (spec §2): revision + 1, `deleted: true`, `deleted_at`. */
    fun tombstone(overlay: Overlay, originId: String, now: Instant): Overlay = nextRevision(overlay, now, originId) {
        addProperty("deleted", true)
        addProperty("deleted_at", ReviewCardFeedback.timestamp(now.truncatedTo(ChronoUnit.MILLIS)))
    }

    /**
     * Why the server would refuse [overlay] as the user's revision (spec §1, the server's schema),
     * or null when it can be queued: a valid id, document and title, a revision after the first,
     * `updated_at` and origin, and unless deleted 1–500 marks with valid, unique mark ids, each
     * placed on the overlay's own PDF. Anchors are the server's and are not changed here.
     */
    fun writeProblem(overlay: Overlay): String? {
        val payload = overlay.payload
        val marks = payload.get("marks")?.takeIf { it.isJsonArray }?.asJsonArray
        val ids = marks?.map { it.takeIf { mark -> mark.isJsonObject }?.asJsonObject?.string("mark_id").orEmpty() }.orEmpty()
        return when {
            !ReviewCardFeedback.validUuid4(overlay.id) -> "overlay_id"
            !ReviewCardFeedback.validUuid4(overlay.documentId) -> "document.document_id"
            !overlay.pdfSha256.matches(SHA256) || overlay.filename.isEmpty() -> "document"
            overlay.title.isBlank() -> "title"
            overlay.revision < 2 -> "revision"
            overlay.updatedAt.isBlank() || runCatching { Instant.parse(overlay.updatedAt) }.isFailure -> "updated_at"
            overlay.originId.isBlank() -> "origin_id"
            payload.get("deleted")?.let { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean } != true -> "deleted"
            marks == null || (!overlay.deleted && (marks.size() == 0 || marks.size() > MAX_MARKS)) -> "marks"
            ids.any { !it.matches(MARK_ID) } || ids.toSet().size != ids.size -> "mark_id"
            marks.any { mark ->
                val pdf = mark.takeIf { it.isJsonObject }?.asJsonObject?.obj("anchor")?.obj("pdf")
                pdf?.string("document_id") != overlay.documentId || pdf.string("pdf_sha256") != overlay.pdfSha256
            } -> "marks.anchor.pdf"
            else -> null
        }
    }

    /** The record [previous] becomes after a local write: next revision, later `updated_at`, this origin. */
    private fun nextRevision(previous: Overlay, now: Instant, originId: String, edit: JsonObject.() -> Unit): Overlay {
        val payload = previous.payload.deepCopy()
        payload.edit()
        payload.addProperty("revision", previous.revision + 1)
        payload.addProperty("updated_at", ReviewCardFeedback.timestamp(laterThan(previous.updatedAt, now)))
        payload.addProperty("origin_id", originId)
        return Overlay(payload)
    }

    /** Always after [previous], even if the clock went back. */
    private fun laterThan(previous: String, now: Instant): Instant {
        val last = runCatching { Instant.parse(previous) }.getOrNull() ?: return now.truncatedTo(ChronoUnit.MILLIS)
        val truncated = now.truncatedTo(ChronoUnit.MILLIS)
        return if (truncated.isAfter(last)) truncated else last.truncatedTo(ChronoUnit.MILLIS).plusMillis(1)
    }

    /** The operation for [overlay]'s current revision; its id is derived from the payload. */
    internal fun uploadOf(overlay: Overlay): Upload {
        val payload = overlay.payload.deepCopy()
        val digest = MessageDigest.getInstance("SHA-256").digest(payload.toString().toByteArray(StandardCharsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        val operationId = UUID.nameUUIDFromBytes(
            listOf(ENTITY_TYPE, overlay.id, overlay.revision.toString(), digest).joinToString("\u0000")
                .toByteArray(StandardCharsets.UTF_8),
        ).toString()
        return Upload(operationId, overlay.id, (overlay.revision - 1).takeIf { it > 0 }, overlay.updatedAt, payload)
    }

    // ---- Local record -----------------------------------------------------------------------

    /** [overlay] is the record in effect; [pending] while a local write has not reached the server. */
    private data class Entry(val overlay: Overlay, val pending: Boolean, val serverKnown: Boolean)

    /** Overridable for tests. */
    @Volatile var file: () -> File = { ThoughtsLocalStore.readingOverlays() }
    @Volatile private var cached: Triple<File, Long, Map<String, Entry>>? = null

    /** Every record in effect, tombstones included. */
    fun all(): List<Overlay> = load().values.map { it.overlay }

    fun find(id: String): Overlay? = load()[id]?.overlay

    /** The document's overlays in effect, newest first. */
    fun forDocument(documentId: String): List<Overlay> = visible(all(), documentId)

    /** Local writes still to be sent. */
    fun pendingUploads(): List<Upload> = load().values.filter { it.pending }.map { uploadOf(it.overlay) }

    /** Delete Mark (spec §2); the revision written, or null when there was nothing to delete. */
    @Synchronized
    fun removeMark(overlayId: String, markId: String, originId: String, now: Instant = Instant.now()): Overlay? {
        val entry = load()[overlayId] ?: return null
        val next = withoutMark(entry.overlay, markId, originId, now) ?: return null
        writeProblem(next)?.let { throw IllegalArgumentException("The overlay has no valid $it.") }
        write(load() + (overlayId to entry.copy(overlay = next, pending = true)))
        return next
    }

    /** Delete Overlay (spec §2); the tombstone written, or the record when it was already deleted. */
    @Synchronized
    fun remove(overlayId: String, originId: String, now: Instant = Instant.now()): Overlay? {
        val entry = load()[overlayId] ?: return null
        if (entry.overlay.deleted) return entry.overlay
        val next = tombstone(entry.overlay, originId, now)
        writeProblem(next)?.let { throw IllegalArgumentException("The overlay has no valid $it.") }
        write(load() + (overlayId to entry.copy(overlay = next, pending = true)))
        return next
    }

    /**
     * Undo of a Delete Mark or Delete Overlay: [previous] (the record before it) comes back whole as
     * the revision after [written] (the revision the delete wrote), not deleted. Works even if Sync
     * settled and dropped a tombstone meanwhile; null when a later write (the agent's replacement,
     * another device) overtook it, which Undo must not take back.
     */
    @Synchronized
    fun restore(written: Overlay, previous: Overlay, originId: String, now: Instant = Instant.now()): Overlay? {
        val entries = load()
        val entry = entries[written.id]
        if (entry != null && priority(entry.overlay, written) != 0) return null
        val restored = Overlay(previous.payload.deepCopy().apply {
            remove("deleted_at")
            addProperty("deleted", false)
            addProperty("revision", written.revision + 1)
            addProperty("updated_at", ReviewCardFeedback.timestamp(laterThan(written.updatedAt, now)))
            addProperty("origin_id", originId)
        })
        writeProblem(restored)?.let { throw IllegalArgumentException("The overlay has no valid $it.") }
        write(entries + (written.id to Entry(restored, pending = true, serverKnown = entry?.serverKnown ?: true)))
        return restored
    }

    /**
     * Installs the overlays Sync holds: [payloads] are the server's live records (a tombstone removes
     * the projection, so a record the server knew and no longer lists was deleted there). [accepted]
     * and [superseded] are the outbox outcomes of operations sent for pending local writes. A pending
     * local write stays until the server holds the same or a winning record.
     */
    @Synchronized
    fun installServer(payloads: List<JsonObject>, accepted: Set<String> = emptySet(), superseded: Set<String> = emptySet()) {
        val server = payloads.mapNotNull(::parse).filterNot { it.deleted }.groupBy { it.id }
            .mapValues { (_, records) -> records.maxWith { a, b -> priority(a, b) } }
        val current = load()
        val next = linkedMapOf<String, Entry>()
        for ((id, entry) in current) {
            val remote = server[id]
            if (remote != null) {
                next[id] = if (entry.pending && wins(entry.overlay, remote)) entry.copy(serverKnown = true)
                    else Entry(remote, pending = false, serverKnown = true)
                continue
            }
            val operationId = if (entry.pending) uploadOf(entry.overlay).operationId else null
            val gone = when {
                operationId != null && operationId in superseded -> true // the server keeps a tombstone that wins
                // Accepted but no longer live: deleted there, by this write or one that ranks higher.
                operationId != null -> operationId in accepted
                else -> entry.serverKnown // known to the server once and no longer listed: deleted there
            }
            if (!gone) next[id] = entry
        }
        for ((id, remote) in server) if (id !in next) next[id] = Entry(remote, pending = false, serverKnown = true)
        // Settled tombstones need not be kept: the server holds them.
        val pruned = next.filterValues { !(it.overlay.deleted && !it.pending) }
        if (pruned != current) write(pruned)
    }

    private fun load(): Map<String, Entry> {
        val target = runCatching(file).getOrNull() ?: return emptyMap()
        val stamp = if (target.isFile) target.lastModified() xor target.length() else -1L
        cached?.takeIf { it.first == target && it.second == stamp }?.let { return it.third }
        val value = runCatching {
            JsonParser.parseString(target.readText()).asJsonObject.getAsJsonArray("overlays").mapNotNull { element ->
                val saved = element.asJsonObject
                val overlay = saved.get("record")?.takeIf { it.isJsonObject }?.asJsonObject?.let(::parse)
                    ?: return@mapNotNull null
                overlay.id to Entry(
                    overlay,
                    pending = saved.get("pending")?.asBoolean == true,
                    serverKnown = saved.get("server_known")?.asBoolean == true,
                )
            }.toMap(linkedMapOf())
        }.getOrDefault(emptyMap())
        cached = Triple(target, stamp, value)
        return value
    }

    private fun write(entries: Map<String, Entry>) {
        val target = file()
        target.parentFile?.mkdirs()
        val temporary = File(target.parentFile, target.name + ".tmp")
        temporary.writeText(JsonObject().apply {
            addProperty("schema_version", 1)
            add("overlays", JsonArray().apply {
                entries.values.forEach { entry ->
                    add(JsonObject().apply {
                        add("record", entry.overlay.payload)
                        addProperty("pending", entry.pending)
                        addProperty("server_known", entry.serverKnown)
                    })
                }
            })
        }.toString())
        check(temporary.renameTo(target)) { "Could not save the reading overlays." }
        cached = null
    }

    private fun JsonObject.string(name: String): String =
        get(name)?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()

    private fun JsonObject.obj(name: String): JsonObject? = get(name)?.takeIf { it.isJsonObject }?.asJsonObject

    private fun JsonElement.isNumber(): Boolean = isJsonPrimitive && asJsonPrimitive.isNumber
}
