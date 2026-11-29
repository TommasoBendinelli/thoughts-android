// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.data.sync

import com.gitlab.mudlej.MjPdfReader.data.review.DocumentFeedback
import com.gitlab.mudlej.MjPdfReader.data.review.ReviewCardFeedback
import com.google.gson.JsonObject
import java.io.File
import org.tbend.thoughts.sdk.SyncClient

/** What a full Sync does with pending document feedback before it sends the outbox. */
internal data class DocumentFeedbackOutboxPlan(
    val uploads: List<ReviewCardFeedback.Upload>,
    /** Earlier unsent writes of a record; only its latest revision is worth sending. */
    val superseded: List<String>,
)

/**
 * Sends pending document feedback only to servers that accept it ([DocumentFeedback.CAPABILITY])
 * and only on full Syncs; otherwise it stays pending (and shown on this phone) for a later Sync.
 * Records with a `kind` also wait for [DocumentFeedback.KINDS_CAPABILITY], records with pictures
 * for [DocumentFeedback.PICTURES_CAPABILITY] (spec §12) and records made in an HTML attachment page
 * for [DocumentFeedback.HTML_ATTACHMENT_CAPABILITY] (spec §8); the rest go without them.
 */
internal fun documentFeedbackOutboxPlan(
    capabilities: Collection<String>,
    targeted: Boolean,
    pending: List<ReviewCardFeedback.Upload>,
    undelivered: List<ThoughtsOutboxEntity>,
): DocumentFeedbackOutboxPlan {
    if (DocumentFeedback.CAPABILITY !in capabilities || targeted) return DocumentFeedbackOutboxPlan(emptyList(), emptyList())
    val current = pending.mapTo(hashSetOf()) { it.operationId }
    val stale = undelivered.filter {
        it.entityType == DocumentFeedback.ENTITY_TYPE && it.isUndelivered && it.operationId !in current
    }.map { it.operationId }
    val kinds = DocumentFeedback.KINDS_CAPABILITY in capabilities
    val pictures = DocumentFeedback.PICTURES_CAPABILITY in capabilities
    val pages = DocumentFeedback.HTML_ATTACHMENT_CAPABILITY in capabilities
    return DocumentFeedbackOutboxPlan(pending.filter {
        (kinds || !it.payload.has("kind")) && (pictures || !DocumentFeedback.hasPictures(it.payload)) &&
            (pages || !DocumentFeedback.isInHtmlAttachment(it.payload))
    }, stale)
}

/** What Sync asks the server about feedback pictures: whether it holds one, and sending one (`POST /v1/objects`). */
internal interface FeedbackPictureServer {
    fun hasObject(sha256: String): Boolean
    fun upload(file: File, sha256: String, mediaType: String)
}

internal class SyncClientFeedbackPictureServer(private val client: SyncClient) : FeedbackPictureServer {
    override fun hasObject(sha256: String): Boolean = client.hasObject(sha256)

    override fun upload(file: File, sha256: String, mediaType: String) {
        file.inputStream().use { input -> client.uploadObject(input, file.length(), sha256, mediaType) }
    }
}

/**
 * The [uploads] Sync may send now, after sending the server every picture they name that it does not
 * hold yet, from this phone's copy ([local]): a record goes only after its pictures (spec §12). A record
 * whose picture failed to go, or is neither here nor on the server, stays pending for a later Sync and
 * holds nothing else back; a deletion goes anyway, since nobody is shown its pictures again.
 */
internal fun withFeedbackPicturesUploaded(
    uploads: List<ReviewCardFeedback.Upload>,
    server: FeedbackPictureServer,
    local: (String) -> File?,
    onFailure: (ReviewCardFeedback.Upload, Throwable) -> Unit = { _, _ -> },
): List<ReviewCardFeedback.Upload> {
    // An object goes once per Sync, however many records name it.
    val held = hashSetOf<String>()
    return uploads.filter { upload ->
        val pictures = DocumentFeedback.picturesOf(upload.payload).orEmpty()
        if (pictures.isEmpty()) return@filter true
        val deleted = upload.payload.get("deleted")?.takeIf { it.isJsonPrimitive }?.asBoolean == true
        runCatching {
            for (picture in pictures) {
                val sha = picture.objectSha256
                if (sha in held || server.hasObject(sha)) {
                    held += sha
                    continue
                }
                val file = local(sha)
                if (file == null) {
                    if (deleted) continue
                    throw IllegalStateException("Picture $sha is neither on this phone nor on the server")
                }
                server.upload(file, sha, picture.mediaType)
                held += sha
            }
        }.onFailure { onFailure(upload, it) }.isSuccess
    }
}

/**
 * Whether a `document_feedback` record belongs to the document whose permanent id is
 * [targetDocumentId] (a document Sync's scope, spec §1: `anchor.pdf.document_id`).
 */
internal fun documentFeedbackBelongsTo(payload: JsonObject, targetDocumentId: String?): Boolean {
    if (targetDocumentId.isNullOrBlank()) return false
    val documentId = runCatching {
        payload.getAsJsonObject("anchor")?.getAsJsonObject("pdf")?.get("document_id")
            ?.takeIf { it.isJsonPrimitive }?.asString
    }.getOrNull() ?: return false
    return documentId.equals(targetDocumentId, ignoreCase = true)
}
