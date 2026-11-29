// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.data.sync

import com.gitlab.mudlej.MjPdfReader.data.review.DocumentFeedback
import com.gitlab.mudlej.MjPdfReader.data.review.ReadingOverlays
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** protocol/reading-overlays.md §1, §4: deletions wait for reading_overlays_v1 and full Syncs; document Sync scope. */
class ReadingOverlaysSyncTest {
    private val upload = ReadingOverlays.Upload(
        "op-current", "5b0c1f6e-2a47-4d1e-9c3b-7e8f2a6d4c10", 1L, "2026-11-19T18:00:00.000Z", JsonObject(),
    )

    private fun row(id: String, state: String = ThoughtsOutboxEntity.STATE_PENDING, type: String = ReadingOverlays.ENTITY_TYPE) =
        ThoughtsOutboxEntity(id, id.hashCode().toLong(), type, upload.entityId, ReadingOverlays.COLLECTION,
            null, "2026-11-19T17:00:00.000Z", "{}", 0L, deliveryState = state)

    @Test fun deletionsWaitForAServerThatAcceptsThem() {
        val older = listOf(row("older"))
        // Document feedback support is not enough: overlays have their own capability.
        for (capabilities in listOf(emptyList(), listOf(DocumentFeedback.CAPABILITY, DocumentFeedback.KINDS_CAPABILITY))) {
            val plan = readingOverlaysOutboxPlan(capabilities, targeted = false, pending = listOf(upload), undelivered = older)
            assertEquals(emptyList<ReadingOverlays.Upload>(), plan.uploads)
            assertEquals(emptyList<String>(), plan.superseded)
        }
        // A Sync of one PDF leaves them for the next full Sync.
        assertEquals(emptyList<ReadingOverlays.Upload>(),
            readingOverlaysOutboxPlan(listOf(ReadingOverlays.CAPABILITY), true, listOf(upload), older).uploads)
        assertEquals(listOf(upload),
            readingOverlaysOutboxPlan(listOf(ReadingOverlays.CAPABILITY), false, listOf(upload), emptyList()).uploads)
    }

    @Test fun onlyTheLatestRevisionOfEachOverlayIsSent() {
        val undelivered = listOf(row("older"), row("blocked", ThoughtsOutboxEntity.STATE_BLOCKED), row(upload.operationId),
            row("feedback", type = DocumentFeedback.ENTITY_TYPE), row("sent", ThoughtsOutboxEntity.STATE_ACCEPTED))
        val plan = readingOverlaysOutboxPlan(listOf(ReadingOverlays.CAPABILITY), false, listOf(upload), undelivered)
        assertEquals(listOf(upload), plan.uploads)
        assertEquals(listOf("older", "blocked"), plan.superseded)
    }

    @Test fun documentSyncScopesOverlaysByTheirDocumentId() {
        val documentId = "c1e62ecc-2dfb-4259-97cc-e319b1186848"
        val payload = JsonParser.parseString("""{"document":{"document_id":"$documentId","pdf_sha256":"${"a".repeat(64)}"}}""").asJsonObject
        assertTrue(readingOverlayBelongsTo(payload, documentId))
        assertTrue(readingOverlayBelongsTo(payload, documentId.uppercase()))
        assertFalse(readingOverlayBelongsTo(payload, "0b5c4c4e-7a8e-4d7b-9a51-1f1f2f3f4f5f"))
        assertFalse(readingOverlayBelongsTo(payload, null))
        assertFalse(readingOverlayBelongsTo(JsonObject(), documentId))
        assertFalse(readingOverlayBelongsTo(JsonParser.parseString("""{"document":[]}""").asJsonObject, documentId))
        // Not by a mark's anchor alone (that is document feedback's field).
        assertFalse(readingOverlayBelongsTo(JsonParser.parseString("""{"anchor":{"pdf":{"document_id":"$documentId"}}}""").asJsonObject, documentId))
    }
}
