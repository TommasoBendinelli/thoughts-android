// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.data.sync

import com.gitlab.mudlej.MjPdfReader.data.review.ReadingOverlays
import com.google.gson.JsonObject

/** What a full Sync does with the user's pending overlay deletions before it sends the outbox. */
internal data class ReadingOverlaysOutboxPlan(
    val uploads: List<ReadingOverlays.Upload>,
    /** Earlier unsent writes of an overlay; only its latest revision is worth sending. */
    val superseded: List<String>,
)

/**
 * Delete Mark and Delete Overlay are queued like document feedback (reading-overlays.md §4): sent
 * only to a server that advertises [ReadingOverlays.CAPABILITY] (an older one would refuse the whole
 * batch) and only on full Syncs; otherwise they stay pending, and shown so on this phone.
 */
internal fun readingOverlaysOutboxPlan(
    capabilities: Collection<String>,
    targeted: Boolean,
    pending: List<ReadingOverlays.Upload>,
    undelivered: List<ThoughtsOutboxEntity>,
): ReadingOverlaysOutboxPlan {
    if (ReadingOverlays.CAPABILITY !in capabilities || targeted) return ReadingOverlaysOutboxPlan(emptyList(), emptyList())
    val current = pending.mapTo(hashSetOf()) { it.operationId }
    val stale = undelivered.filter {
        it.entityType == ReadingOverlays.ENTITY_TYPE && it.isUndelivered && it.operationId !in current
    }.map { it.operationId }
    return ReadingOverlaysOutboxPlan(pending, stale)
}

/**
 * Whether a `reading_overlay` record belongs to the document whose permanent id is
 * [targetDocumentId] (a document Sync's scope, spec §1: `document.document_id`).
 */
internal fun readingOverlayBelongsTo(payload: JsonObject, targetDocumentId: String?): Boolean {
    if (targetDocumentId.isNullOrBlank()) return false
    val documentId = runCatching {
        payload.getAsJsonObject("document")?.get("document_id")?.takeIf { it.isJsonPrimitive }?.asString
    }.getOrNull() ?: return false
    return documentId.equals(targetDocumentId, ignoreCase = true)
}
