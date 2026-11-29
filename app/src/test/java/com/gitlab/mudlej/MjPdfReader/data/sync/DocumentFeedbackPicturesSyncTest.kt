// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.data.sync

import com.gitlab.mudlej.MjPdfReader.data.review.DocumentFeedback
import com.gitlab.mudlej.MjPdfReader.data.review.ReviewCardFeedback
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * protocol/document-feedback.md §12 in Sync: a record with pictures waits for
 * document_feedback_pictures_v1, and its pictures reach the server (POST /v1/objects) before it does.
 */
class DocumentFeedbackPicturesSyncTest {
    private lateinit var directory: File
    private val first = "1".repeat(64)
    private val second = "2".repeat(64)
    private val third = "3".repeat(64)

    @Before fun setUp() {
        directory = Files.createTempDirectory("feedback-picture-sync").toFile()
    }

    @After fun tearDown() {
        directory.deleteRecursively()
    }

    private fun upload(id: String, vararg pictures: String, deleted: Boolean = false, kind: String? = null) = ReviewCardFeedback.Upload(
        "op-$id", id, null, "2026-11-20T10:00:00.000Z",
        JsonObject().apply {
            addProperty("feedback_id", id)
            kind?.let { addProperty("kind", it) }
            addProperty("deleted", deleted)
            if (pictures.isNotEmpty()) add("pictures", JsonArray().apply {
                pictures.forEach { sha ->
                    add(DocumentFeedback.Picture(sha, if (sha == second) "image/png" else "image/jpeg", 2048, 1536).toJson())
                }
            })
        },
    )

    /** The server's objects and every request in order; [failing] objects are refused. */
    private class FakeServer(held: Set<String> = emptySet(), val failing: Set<String> = emptySet()) : FeedbackPictureServer {
        val objects = held.toMutableSet()
        val requests = mutableListOf<String>()
        override fun hasObject(sha256: String): Boolean = (sha256 in objects).also { requests += "has $sha256" }
        override fun upload(file: File, sha256: String, mediaType: String) {
            requests += "upload $sha256 $mediaType ${file.readText()}"
            if (sha256 in failing) throw IOException("HTTP 503")
            objects += sha256
        }
    }

    private fun local(vararg shas: String): (String) -> File? = { sha ->
        if (sha in shas) File(directory, sha).apply { writeText("bytes of ${sha.take(1)}") } else null
    }

    @Test fun aRecordWithPicturesWaitsForTheServerToTakeThem() {
        val like = upload("like")
        val withPictures = upload("pictured", first)
        val question = upload("question", first, kind = "question")
        val pending = listOf(like, withPictures, question)
        val older = listOf(DocumentFeedback.CAPABILITY, DocumentFeedback.KINDS_CAPABILITY)
        // An older server refuses the whole batch: only the records without pictures go.
        val plan = documentFeedbackOutboxPlan(older, false, pending, emptyList())
        assertEquals(listOf(like), plan.uploads)
        assertEquals(emptyList<String>(), plan.superseded)
        // Pictures alone are not enough: a question still waits for kinds.
        assertEquals(listOf(like, withPictures),
            documentFeedbackOutboxPlan(listOf(DocumentFeedback.CAPABILITY, DocumentFeedback.PICTURES_CAPABILITY), false, pending, emptyList()).uploads)
        assertEquals(pending, documentFeedbackOutboxPlan(older + DocumentFeedback.PICTURES_CAPABILITY, false, pending, emptyList()).uploads)
        // A record whose pictures were all removed has none to wait for.
        val removed = upload("removed").copy(payload = upload("removed").payload.apply { add("pictures", JsonArray()) })
        assertEquals(listOf(removed), documentFeedbackOutboxPlan(older, false, listOf(removed), emptyList()).uploads)
        // Still nothing without document feedback at all, or on a targeted Sync.
        assertEquals(emptyList<ReviewCardFeedback.Upload>(),
            documentFeedbackOutboxPlan(listOf(DocumentFeedback.PICTURES_CAPABILITY), false, pending, emptyList()).uploads)
        assertEquals(emptyList<ReviewCardFeedback.Upload>(),
            documentFeedbackOutboxPlan(older + DocumentFeedback.PICTURES_CAPABILITY, true, pending, emptyList()).uploads)
    }

    @Test fun picturesAreUploadedBeforeTheRecordThatNamesThem() {
        val server = FakeServer(held = setOf(third))
        val events = mutableListOf<String>()
        val records = listOf(upload("a", first, second), upload("b"), upload("c", second, third))
        // What FedoraRepository.captureDocumentFeedback does: the records go to the outbox afterwards.
        val ready = withFeedbackPicturesUploaded(records, server, local(first, second))
        events += server.requests
        ready.forEach { record ->
            // Every picture the record names is on the server by the time it is queued.
            assertTrue(DocumentFeedback.picturesOf(record.payload)!!.all { it.objectSha256 in server.objects })
            events += "record ${record.entityId}"
        }
        assertEquals(records, ready)
        assertEquals(listOf(
            "has $first", "upload $first image/jpeg bytes of 1",
            "has $second", "upload $second image/png bytes of 2",
            // The second record naming it does not send it again; the server had the third already.
            "has $third",
            "record a", "record b", "record c",
        ), events)
    }

    @Test fun aRecordWhosePictureCannotGoWaitsAndHoldsNothingElseBack() {
        val server = FakeServer(failing = setOf(second))
        val failures = mutableListOf<String>()
        val records = listOf(
            upload("failed", first, second),
            upload("missing", third),
            upload("fine", first),
            upload("plain"),
            // Deleted: its pictures are never shown again, so one that is nowhere does not hold it back.
            upload("deleted", third, deleted = true),
        )
        val ready = withFeedbackPicturesUploaded(records, server, local(first, second)) { record, _ -> failures += record.entityId }
        assertEquals(listOf("fine", "plain", "deleted"), ready.map { it.entityId })
        assertEquals(listOf("failed", "missing"), failures)
        assertEquals(setOf(first), server.objects)
        // The first picture went once; the failed one is tried again at the next Sync.
        assertEquals(1, server.requests.count { it.startsWith("upload $first") })
        val again = withFeedbackPicturesUploaded(records.take(1), FakeServer(held = setOf(first)), local(first, second))
        assertEquals(listOf("failed"), again.map { it.entityId })
    }
}
