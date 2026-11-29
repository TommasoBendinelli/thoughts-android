// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.data.review

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.Instant

/**
 * thoughts-server protocol/reading-overlays.md, Android conformance: the §1 record with unknown
 * fields kept, the record rules, the §2 merge (last revision wins, sticky delete, fixed fields), the
 * user's Delete Mark / Delete Overlay as revision + 1 writes the server takes, Undo, and installing
 * the server's records with tombstones honoured.
 */
class ReadingOverlaysTest {
    private lateinit var directory: File
    private val previousFile = ReadingOverlays.file
    private val overlayId = "5b0c1f6e-2a47-4d1e-9c3b-7e8f2a6d4c10"
    private val documentId = "c1e62ecc-2dfb-4259-97cc-e319b1186848"
    private val pdfSha = "f4c8827551095a63ce58c6b1e2c5946014b7b3f62d0f96a780a2931f601a561e"
    private val now = Instant.parse("2026-11-19T18:00:00.000Z")

    private fun mark(id: String, kind: String, exact: String, page: Int, top: Double, comment: String = "", extra: String = "") =
        """{"mark_id":"$id","kind":"$kind","comment":"$comment",$extra"anchor":{"version":1,""" +
            """"quote":{"exact":"$exact","prefix":"","suffix":", which"},"pdf":{"document_id":"$documentId",""" +
            """"pdf_sha256":"$pdfSha","regions":[{"page":$page,"rect":[0.0830,$top,0.9120,${top + 0.014}]}]}}}"""

    /** The §1 example with two more marks, and unknown fields at the top, in a mark and in the author. */
    private val example = """{"schema_version":1,"overlay_id":"$overlayId","title":"What to read, from your mental model",""" +
        """"summary":"Sections 1-2 repeat what your KL cards cover; read Section 3 and Table 2 closely.",""" +
        """"document":{"document_id":"$documentId","pdf_sha256":"$pdfSha",""" +
        """"filename":"Course_notes_0a1b2c3d4e5f_0a1b2c3d.pdf"},""" +
        """"author":{"agent":"claude","label":"Agent Study","conversation_id":"abc","conversation_url":"https://claude.ai/code/session_01X","team":"x"},""" +
        """"marks":[${mark("m1", "skip", "Background on the loss", 3, 0.2010, "You know reverse KL from 6 cards.", """"future":{"a":[1,2.50]},""")},""" +
        """${mark("m2", "read", "3 Method", 4, 0.1000, "Read closely.")},${mark("m3", "note", "Table 2", 5, 0.5000, "The loss you asked about.")}],""" +
        """"revision":1,"created_at":"2026-11-19T17:30:00.000Z","updated_at":"2026-11-19T17:30:00.000Z",""" +
        """"created_origin_id":"server-connector","origin_id":"server-connector","deleted":false,"agent_extra":{"k":true}}"""

    @Before fun setUp() {
        directory = Files.createTempDirectory("reading-overlays").toFile()
        ReadingOverlays.file = { File(directory, "reading-overlays.json") }
    }

    @After fun tearDown() {
        ReadingOverlays.file = previousFile
        directory.deleteRecursively()
    }

    private fun parse(json: String) = ReadingOverlays.parse(JsonParser.parseString(json).asJsonObject)!!

    private fun overlay(edit: JsonObject.() -> Unit = {}): ReadingOverlays.Overlay =
        parse(JsonParser.parseString(example).asJsonObject.apply(edit).toString())

    @Test fun theExampleRecordIsReadAndKeptWhole() {
        val overlay = parse(example)
        assertEquals(overlayId, overlay.id)
        assertEquals("What to read, from your mental model", overlay.title)
        assertEquals(documentId, overlay.documentId)
        assertEquals(pdfSha, overlay.pdfSha256)
        assertEquals("Agent Study", overlay.authorLabel)
        assertEquals("https://claude.ai/code/session_01X", overlay.conversationUrl)
        assertEquals(listOf("m1", "m2", "m3"), overlay.marks.map { it.id })
        assertEquals(listOf(ReadingOverlays.Kind.SKIP, ReadingOverlays.Kind.READ, ReadingOverlays.Kind.NOTE), overlay.marks.map { it.kind })
        val skip = overlay.marks.first()
        assertEquals("Background on the loss", skip.exact)
        assertEquals(", which", skip.suffix)
        assertEquals(listOf(ReviewCardFeedback.Region(3, 0.083, 0.201, 0.912, 0.201 + 0.014)), skip.regions)
        // Unknown fields survive, numbers as written.
        assertEquals(JsonParser.parseString(example), overlay.payload)
        assertTrue(overlay.payload.toString().contains("\"future\":{\"a\":[1,2.50]}"))
    }

    @Test fun theLabelFallsBackToTheAgentAndAnUnknownKindIsANote() {
        val overlay = overlay {
            getAsJsonObject("author").remove("label")
            getAsJsonArray("marks")[1].asJsonObject.addProperty("kind", "highlight")
        }
        assertEquals("claude", overlay.authorLabel)
        assertEquals(ReadingOverlays.Kind.NOTE, overlay.marks[1].kind)
        assertEquals("highlight", overlay.marks[1].payload.get("kind").asString) // the wire value stays
    }

    @Test fun recordsThatBreakTheRulesAreRefused() {
        val record = JsonParser.parseString(example).asJsonObject
        fun refused(edit: JsonObject.() -> Unit) = assertNull(ReadingOverlays.parse(record.deepCopy().apply(edit)))
        refused { addProperty("overlay_id", "not-a-uuid") }
        refused { addProperty("overlay_id", overlayId.uppercase()) }
        refused { getAsJsonObject("document").addProperty("document_id", "x") }
        refused { remove("document") }
        refused { addProperty("title", "  ") }
        refused { remove("revision") }
        refused { addProperty("marks", "m1") }
        refused { remove("updated_at") }
        // A mark this phone cannot place is kept in the record but not shown.
        val withBroken = parse(record.deepCopy().apply {
            getAsJsonArray("marks").add(JsonObject().apply { addProperty("mark_id", "m9"); addProperty("kind", "read") })
        }.toString())
        assertEquals(3, withBroken.marks.size)
        assertEquals(4, withBroken.payload.getAsJsonArray("marks").size())
    }

    @Test fun quoteStartIsTheFirstHundredCharacters() {
        val long = "word ".repeat(40) + "\n end"
        val record = overlay { getAsJsonArray("marks")[0].asJsonObject.getAsJsonObject("anchor").getAsJsonObject("quote").addProperty("exact", long) }
        // 100 characters are twenty "word "; the space before the cut goes.
        assertEquals("word ".repeat(20).trimEnd() + "…", record.marks.first().quoteStart())
        assertEquals("word word…", record.marks.first().quoteStart(10))
        assertEquals("Table 2", record.marks[2].quoteStart())
    }

    @Test fun lastRevisionWinsAndDeleteIsSticky() {
        val first = overlay()
        val second = overlay { addProperty("revision", 2); addProperty("updated_at", "2026-11-19T17:40:00.000Z"); addProperty("title", "Replaced") }
        val deleted = overlay { addProperty("revision", 2); addProperty("updated_at", "2026-11-19T17:35:00.000Z"); addProperty("deleted", true) }
        assertTrue(ReadingOverlays.wins(second, first))
        assertFalse(ReadingOverlays.wins(first, second))
        // At equal revision a delete wins in both arrival orders, whatever the times.
        assertEquals(deleted, ReadingOverlays.merge(second, deleted))
        assertEquals(deleted, ReadingOverlays.merge(deleted, second))
        // Only a higher revision revives it.
        val undo = overlay { addProperty("revision", 3); addProperty("updated_at", "2026-11-19T17:36:00.000Z") }
        assertEquals(undo, ReadingOverlays.merge(deleted, undo))
    }

    @Test fun theFirstWriteFixesAuthorCreationAndDocument() {
        val stored = overlay()
        val incoming = overlay {
            addProperty("revision", 2)
            addProperty("updated_at", "2026-11-19T17:40:00.000Z")
            add("author", JsonObject().apply { addProperty("agent", "codex") })
            addProperty("created_at", "2026-11-20T00:00:00.000Z")
            addProperty("created_origin_id", "mac")
            getAsJsonObject("document").addProperty("document_id", "0b5c4c4e-7a8e-4d7b-9a51-1f1f2f3f4f5f")
            getAsJsonObject("document").addProperty("pdf_sha256", "a".repeat(64))
        }
        val merged = ReadingOverlays.merge(stored, incoming)
        assertEquals(2L, merged.revision)
        assertEquals("Agent Study", merged.authorLabel)
        assertEquals("2026-11-19T17:30:00.000Z", merged.createdAt)
        assertEquals("server-connector", merged.payload.get("created_origin_id").asString)
        assertEquals(documentId, merged.documentId)
        // A replacement on a newer PDF changes the PDF.
        assertEquals("a".repeat(64), merged.pdfSha256)
    }

    @Test fun deleteMarkWritesTheNextRevisionWithoutIt() {
        val original = overlay()
        val next = ReadingOverlays.withoutMark(original, "m2", "android-moto", now)!!
        assertEquals(2L, next.revision)
        assertEquals(listOf("m1", "m3"), next.marks.map { it.id })
        assertEquals("2026-11-19T18:00:00.000Z", next.updatedAt)
        assertEquals("android-moto", next.originId)
        assertFalse(next.deleted)
        assertFalse(next.payload.has("deleted_at"))
        // Everything else as it was: unknown fields, the other marks' anchors, the fixed fields.
        assertEquals(original.payload.get("agent_extra"), next.payload.get("agent_extra"))
        assertEquals(original.payload.getAsJsonArray("marks")[0], next.payload.getAsJsonArray("marks")[0])
        assertEquals(original.payload.get("author"), next.payload.get("author"))
        assertEquals(original.createdAt, next.createdAt)
        assertNull(ReadingOverlays.writeProblem(next))
        // A mark it does not have, or a deleted overlay: nothing to write.
        assertNull(ReadingOverlays.withoutMark(original, "m7", "android-moto", now))
        assertNull(ReadingOverlays.withoutMark(ReadingOverlays.tombstone(original, "android-moto", now), "m1", "android-moto", now))
    }

    /** spec §4, "Mark notes": a mark's note_id (and every mark field the phone does not know) is read and written back as it came. */
    @Test fun aMarksNoteIdIsReadAndKeptWhenTheStoreWritesARevision() {
        val noteId = "8f14e45f-ceea-467a-9575-8a7c5e2b1d30"
        val withNote = """{"schema_version":1,"overlay_id":"$overlayId","title":"Guide",""" +
            """"document":{"document_id":"$documentId","pdf_sha256":"$pdfSha","filename":"paper.pdf"},"author":{"agent":"claude"},""" +
            """"marks":[${mark("m1", "read", "One", 1, 0.1, "Short.", """"note_id":"${noteId.uppercase()}","later_field":[1,{"x":"y"}],""")},""" +
            """${mark("m2", "skim", "Two", 2, 0.2, "", """"note_id":"not-a-uuid",""")},${mark("m3", "skip", "Three", 3, 0.3)}],""" +
            """"revision":1,"created_at":"2026-11-19T17:30:00.000Z","updated_at":"2026-11-19T17:30:00.000Z",""" +
            """"origin_id":"server-connector","deleted":false}"""
        val original = parse(withNote)
        assertEquals(noteId, original.mark("m1")!!.noteId)
        assertNull(original.mark("m2")!!.noteId)
        assertNull(original.mark("m3")!!.noteId)
        val m1 = original.payload.getAsJsonArray("marks")[0]

        // Delete Mark writes the other marks exactly as they came, note_id and unknown fields included.
        ReadingOverlays.installServer(listOf(JsonParser.parseString(withNote).asJsonObject))
        val written = ReadingOverlays.removeMark(overlayId, "m3", "android", now)!!
        val sent = ReadingOverlays.pendingUploads().single().payload.getAsJsonArray("marks")
        assertEquals(listOf(m1, original.payload.getAsJsonArray("marks")[1]), sent.toList())
        assertEquals(noteId.uppercase(), sent[0].asJsonObject.get("note_id").asString)
        assertEquals(JsonParser.parseString("""[1,{"x":"y"}]"""), sent[0].asJsonObject.get("later_field"))
        assertEquals(noteId, ReadingOverlays.find(overlayId)!!.mark("m1")!!.noteId)
        // Undo brings the deleted mark back whole too.
        val restored = ReadingOverlays.restore(written, original, "android", now)!!
        assertEquals(original.payload.getAsJsonArray("marks"), restored.payload.getAsJsonArray("marks"))
    }

    @Test fun deletingTheLastMarkIsTheOverlaysTombstone() {
        var current = overlay()
        current = ReadingOverlays.withoutMark(current, "m1", "android", now)!!
        current = ReadingOverlays.withoutMark(current, "m2", "android", now)!!
        val last = ReadingOverlays.withoutMark(current, "m3", "android", now)!!
        assertEquals(4L, last.revision)
        assertTrue(last.deleted)
        assertEquals("2026-11-19T18:00:00.002Z", last.updatedAt) // always after the previous write
        assertEquals("2026-11-19T18:00:00.000Z", last.payload.get("deleted_at").asString)
        // The server refuses an overlay without marks, so the last one stays in the tombstone.
        assertEquals(listOf("m3"), last.marks.map { it.id })
        assertNull(ReadingOverlays.writeProblem(last))
    }

    @Test fun deleteOverlayIsATombstoneOneRevisionUp() {
        val original = overlay { addProperty("revision", 3); addProperty("updated_at", "2026-11-19T19:00:00.000Z") }
        val tombstone = ReadingOverlays.tombstone(original, "android", now)
        assertEquals(4L, tombstone.revision)
        assertTrue(tombstone.deleted)
        // The clock was behind the last write: updated_at still goes forward.
        assertEquals("2026-11-19T19:00:00.001Z", tombstone.updatedAt)
        assertEquals(3, tombstone.marks.size)
        assertNull(ReadingOverlays.writeProblem(tombstone))
    }

    @Test fun revisionsTheServerWouldRefuseAreNotWritten() {
        val good = ReadingOverlays.withoutMark(overlay(), "m1", "android", now)!!
        fun problem(edit: JsonObject.() -> Unit) = ReadingOverlays.writeProblem(parse(good.payload.deepCopy().apply(edit).toString()))
        assertEquals("revision", problem { addProperty("revision", 1) })
        assertEquals("mark_id", problem { getAsJsonArray("marks").add(getAsJsonArray("marks")[0].deepCopy()) })
        assertEquals("mark_id", problem { getAsJsonArray("marks")[0].asJsonObject.addProperty("mark_id", "m 1") })
        assertEquals("marks", problem { add("marks", JsonArray()) })
        assertEquals("marks.anchor.pdf", problem {
            getAsJsonArray("marks")[0].asJsonObject.getAsJsonObject("anchor").getAsJsonObject("pdf").addProperty("pdf_sha256", "a".repeat(64))
        })
        assertEquals("deleted", problem { addProperty("deleted", "no") })
        assertEquals("origin_id", problem { addProperty("origin_id", "") })
    }

    @Test fun storeDeletesAreQueuedAsRevisionsAndSettledBySync() {
        ReadingOverlays.installServer(listOf(JsonParser.parseString(example).asJsonObject))
        assertEquals(listOf(overlayId), ReadingOverlays.forDocument(documentId.uppercase()).map { it.id })
        assertEquals(emptyList<ReadingOverlays.Upload>(), ReadingOverlays.pendingUploads())

        val written = ReadingOverlays.removeMark(overlayId, "m2", "android", now)!!
        val upload = ReadingOverlays.pendingUploads().single()
        assertEquals(overlayId, upload.entityId)
        assertEquals(1L, upload.baseRevision)
        assertEquals(written.updatedAt, upload.clientTimestamp)
        assertEquals(written.payload, upload.payload)
        assertEquals(upload.operationId, ReadingOverlays.pendingUploads().single().operationId) // stable across reads
        assertEquals(listOf("m1", "m3"), ReadingOverlays.find(overlayId)!!.marks.map { it.id })

        // A Sync before the server took it: the server's revision 1 does not undo the local write.
        ReadingOverlays.installServer(listOf(JsonParser.parseString(example).asJsonObject))
        assertEquals(2L, ReadingOverlays.find(overlayId)!!.revision)
        assertEquals(1, ReadingOverlays.pendingUploads().size)

        // The server holds it now: settled.
        ReadingOverlays.installServer(listOf(written.payload))
        assertEquals(emptyList<ReadingOverlays.Upload>(), ReadingOverlays.pendingUploads())
        assertEquals(2L, ReadingOverlays.find(overlayId)!!.revision)
    }

    @Test fun deleteOverlayIsKeptUntilTheServerDropsIt() {
        ReadingOverlays.installServer(listOf(JsonParser.parseString(example).asJsonObject))
        val tombstone = ReadingOverlays.remove(overlayId, "android", now)!!
        assertTrue(tombstone.deleted)
        assertEquals(emptyList<ReadingOverlays.Overlay>(), ReadingOverlays.forDocument(documentId))
        assertEquals(tombstone, ReadingOverlays.remove(overlayId, "android", now)) // already deleted: nothing new
        val operation = ReadingOverlays.pendingUploads().single().operationId
        // Accepted: the projection is gone (the server keeps the tombstone), so is the local record.
        ReadingOverlays.installServer(emptyList(), accepted = setOf(operation))
        assertNull(ReadingOverlays.find(overlayId))
        assertEquals(emptyList<ReadingOverlays.Upload>(), ReadingOverlays.pendingUploads())
    }

    @Test fun aTombstoneFromTheServerRemovesTheOverlay() {
        ReadingOverlays.installServer(listOf(JsonParser.parseString(example).asJsonObject))
        // A deleted record is not a live projection: Sync removes it.
        ReadingOverlays.installServer(listOf(overlay { addProperty("revision", 2); addProperty("deleted", true) }.payload))
        assertNull(ReadingOverlays.find(overlayId))
        ReadingOverlays.installServer(listOf(JsonParser.parseString(example).asJsonObject))
        ReadingOverlays.installServer(emptyList())
        assertNull(ReadingOverlays.find(overlayId))
    }

    @Test fun aLocalWriteTheServerOvertookGivesWay() {
        ReadingOverlays.installServer(listOf(JsonParser.parseString(example).asJsonObject))
        ReadingOverlays.removeMark(overlayId, "m1", "android", now)!!
        val operation = ReadingOverlays.pendingUploads().single().operationId
        // The agent replaced the overlay meanwhile (revision 2 from the server, later): superseded.
        val replaced = overlay { addProperty("revision", 2); addProperty("updated_at", "2026-11-19T18:30:00.000Z"); addProperty("title", "Replaced") }
        ReadingOverlays.installServer(listOf(replaced.payload), superseded = setOf(operation))
        assertEquals("Replaced", ReadingOverlays.find(overlayId)!!.title)
        assertEquals(emptyList<ReadingOverlays.Upload>(), ReadingOverlays.pendingUploads())
    }

    @Test fun undoBringsTheMarkBackAsTheNextRevision() {
        ReadingOverlays.installServer(listOf(JsonParser.parseString(example).asJsonObject))
        val before = ReadingOverlays.find(overlayId)!!
        val written = ReadingOverlays.removeMark(overlayId, "m3", "android", now)!!
        val restored = ReadingOverlays.restore(written, before, "android", now)!!
        assertEquals(3L, restored.revision)
        assertEquals(listOf("m1", "m2", "m3"), restored.marks.map { it.id })
        assertTrue(Instant.parse(restored.updatedAt).isAfter(Instant.parse(written.updatedAt)))
        assertNull(ReadingOverlays.writeProblem(restored))
        assertEquals(restored.payload, ReadingOverlays.pendingUploads().single().payload)

        // Undo of Delete Overlay, after Sync settled and dropped the tombstone.
        ReadingOverlays.installServer(listOf(restored.payload))
        val tombstone = ReadingOverlays.remove(overlayId, "android", now)!!
        ReadingOverlays.installServer(emptyList(), accepted = setOf(ReadingOverlays.pendingUploads().single().operationId))
        assertNull(ReadingOverlays.find(overlayId))
        val revived = ReadingOverlays.restore(tombstone, restored, "android", now)!!
        assertEquals(5L, revived.revision)
        assertFalse(revived.deleted)
        assertFalse(revived.payload.has("deleted_at"))
        assertEquals(revived, ReadingOverlays.forDocument(documentId).single())
    }

    @Test fun undoDoesNotTakeBackALaterWrite() {
        ReadingOverlays.installServer(listOf(JsonParser.parseString(example).asJsonObject))
        val before = ReadingOverlays.find(overlayId)!!
        val written = ReadingOverlays.removeMark(overlayId, "m3", "android", now)!!
        ReadingOverlays.installServer(listOf(written.payload))
        val replaced = overlay { addProperty("revision", 3); addProperty("updated_at", "2026-11-19T18:30:00.000Z") }
        ReadingOverlays.installServer(listOf(replaced.payload))
        assertNull(ReadingOverlays.restore(written, before, "android", now))
        assertEquals(3L, ReadingOverlays.find(overlayId)!!.revision)
    }

    @Test fun aRevisionTheServerWouldRefuseIsNotQueued() {
        // A record whose marks repeat an id (the server would refuse the whole batch).
        val broken = JsonParser.parseString(example).asJsonObject.apply {
            getAsJsonArray("marks").add(getAsJsonArray("marks")[0].deepCopy())
        }
        ReadingOverlays.installServer(listOf(broken))
        assertThrows(IllegalArgumentException::class.java) { ReadingOverlays.removeMark(overlayId, "m2", "android", now) }
        assertEquals(emptyList<ReadingOverlays.Upload>(), ReadingOverlays.pendingUploads())
        assertEquals(1L, ReadingOverlays.find(overlayId)!!.revision)
    }

    @Test fun visibleIsTheDocumentsLiveOverlaysNewestFirst() {
        val older = overlay()
        val newer = overlay {
            addProperty("overlay_id", "7a1e2b3c-4d5e-4f60-8a9b-0c1d2e3f4a5b")
            addProperty("created_at", "2026-11-19T17:50:00.000Z")
        }
        val gone = overlay { addProperty("overlay_id", "8a1e2b3c-4d5e-4f60-8a9b-0c1d2e3f4a5b"); addProperty("deleted", true) }
        val elsewhere = overlay {
            addProperty("overlay_id", "9a1e2b3c-4d5e-4f60-8a9b-0c1d2e3f4a5b")
            getAsJsonObject("document").addProperty("document_id", "0b5c4c4e-7a8e-4d7b-9a51-1f1f2f3f4f5f")
        }
        assertEquals(listOf(newer.id, older.id), ReadingOverlays.visible(listOf(older, gone, elsewhere, newer), documentId).map { it.id })
        assertNotEquals(older, newer)
        assertNotNull(ReadingOverlays.parse(gone.payload))
    }
}
