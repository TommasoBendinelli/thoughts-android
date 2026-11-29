// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.data.review

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.time.temporal.ChronoUnit

/**
 * The before step of a review card shared live between the user's devices through the server
 * (protocol/review-drafts.md, capability [CAPABILITY]): what goes over the wire and the rules a
 * client applies to it. Nothing here touches Android or the network.
 */
object ReviewDrafts {
    const val CAPABILITY = "review_drafts_v1"
    const val BASE_PATH = "/v1/review-drafts"
    const val REASON_ANSWERED = "answered"
    const val REASON_CLEARED = "cleared"

    /** A before note is written this long after its last keystroke (§4.1). */
    const val NOTE_DELAY_MILLIS = 600L
    /** An "answered" tombstone of the card shown starts a Sync this much later (§4.2). */
    const val SYNC_AFTER_ANSWERED_MILLIS = 10_000L
    /** How long one changes request waits on the server (§2.4: at most 25). */
    const val WAIT_SECONDS = 25

    const val MAX_TAGS = 64
    const val MAX_TAG_LENGTH = 200
    const val MAX_NOTE_LENGTH = 20_000

    private val CARD_ID = Regex("[A-Za-z0-9-]{1,128}")

    /**
     * Two answer times this close are the same answer: devices may write an event time with another
     * precision (seconds, milliseconds), and two answers of one card are never this close.
     */
    private val SAME_ANSWER = Duration.ofSeconds(1)

    /** Whether the server takes [cardId] (§1); a card with another ID is never shared. */
    fun validCardId(cardId: String): Boolean = CARD_ID.matches(cardId)

    /** The key a card's draft goes by: IDs compare case-insensitively and the server stores them lowercase. */
    fun key(cardId: String): String = cardId.lowercase()

    /** RFC 3339 UTC, to the millisecond. */
    fun timestamp(instant: Instant): String = instant.truncatedTo(ChronoUnit.MILLIS).toString()

    /** An RFC 3339 time (any offset); null for anything else. */
    fun parseInstant(text: String?): Instant? {
        if (text.isNullOrBlank()) return null
        return runCatching { Instant.parse(text) }.getOrNull()
            ?: runCatching { OffsetDateTime.parse(text).toInstant() }.getOrNull()
    }

    /** How a draft's `based_on_answer_at` stands to the card's last answer as this device knows it (§4.3). */
    enum class Basis {
        /** Based on the answer this device knows last: current. */
        SAME,
        /** Based on an answer already followed by another one: stale, ignored and deleted. */
        EARLIER,
        /** Based on an answer this device has not synced yet: current, applied. */
        LATER,
    }

    fun basis(basedOn: Instant?, knownAnswer: Instant?): Basis = when {
        basedOn == null && knownAnswer == null -> Basis.SAME
        // Begun before the card's first answer that this device knows of.
        basedOn == null -> Basis.EARLIER
        knownAnswer == null -> Basis.LATER
        Duration.between(knownAnswer, basedOn).abs() < SAME_ANSWER -> Basis.SAME
        basedOn.isBefore(knownAnswer) -> Basis.EARLIER
        else -> Basis.LATER
    }

    /**
     * The tags as they are sent: no blank tag, none longer than the server takes (a shortened tag
     * would be another tag), each once, at most [MAX_TAGS].
     */
    fun wireTags(tags: List<String>): List<String> =
        tags.map(String::trim).filter { it.isNotEmpty() && it.length <= MAX_TAG_LENGTH }.distinct().take(MAX_TAGS)

    /** `PUT /v1/review-drafts/{card_id}` (§2.1). An empty [content] deletes the draft on the server. */
    fun putBody(content: ReviewDraftContent, basedOnAnswerAt: Instant?): String = JsonObject().apply {
        add("before_tags", JsonArray().apply { wireTags(content.tags).forEach(::add) })
        addProperty("before_note", content.note.take(MAX_NOTE_LENGTH))
        if (basedOnAnswerAt == null) add("based_on_answer_at", JsonNull.INSTANCE)
        else addProperty("based_on_answer_at", timestamp(basedOnAnswerAt))
    }.toString()

    /** `DELETE /v1/review-drafts/{card_id}` (§2.2). */
    fun deleteBody(reason: String): String {
        require(reason == REASON_ANSWERED || reason == REASON_CLEARED) { "Unknown reason $reason" }
        return JsonObject().apply { addProperty("reason", reason) }.toString()
    }

    fun changesPath(after: Long?, wait: Int): String = buildString {
        append(BASE_PATH).append("/changes?")
        if (after != null && after > 0) append("after=").append(after).append('&')
        append("wait=").append(wait.coerceIn(0, WAIT_SECONDS))
    }

    fun cardPath(cardId: String): String {
        require(validCardId(cardId)) { "Not a review-draft card ID" }
        return "$BASE_PATH/$cardId"
    }

    /** A record or tombstone of §1; null when it is not one (no card ID, a wrong type). */
    fun parseRecord(json: JsonObject): ReviewDraftRecord? = runCatching {
        val cardId = json.string("card_id")?.takeIf(::validCardId) ?: return null
        val deleted = json.get("deleted")?.takeIf(JsonElement::isJsonPrimitive)?.asBoolean == true
        val tags = json.get("before_tags")?.takeIf(JsonElement::isJsonArray)?.asJsonArray
            ?.mapNotNull { element -> element.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString }
            .orEmpty()
        ReviewDraftRecord(
            cardId = key(cardId),
            content = if (deleted) ReviewDraftContent.EMPTY else ReviewDraftContent(tags, json.string("before_note").orEmpty()),
            basedOnAnswerAt = parseInstant(json.string("based_on_answer_at")),
            revision = json.long("revision") ?: 0L,
            sequence = json.long("sequence") ?: return null,
            updatedAt = json.string("updated_at"),
            fromThisDevice = json.get("from_this_device")?.takeIf(JsonElement::isJsonPrimitive)?.asBoolean == true,
            deleted = deleted,
            reason = if (deleted) json.string("reason") ?: REASON_CLEARED else null,
        )
    }.getOrNull()

    /** `GET /v1/review-drafts/changes` (§2.4); entries that are not records are left out. */
    fun parseChanges(json: JsonObject, after: Long?): ReviewDraftChanges {
        val changes = json.get("changes")?.takeIf(JsonElement::isJsonArray)?.asJsonArray
            ?.mapNotNull { element -> element.takeIf(JsonElement::isJsonObject)?.asJsonObject?.let(::parseRecord) }
            .orEmpty()
            .sortedBy { it.sequence }
        val cursor = json.long("cursor") ?: changes.maxOfOrNull { it.sequence } ?: after ?: 0L
        val more = json.get("more")?.takeIf(JsonElement::isJsonPrimitive)?.asBoolean == true
        return ReviewDraftChanges(changes, cursor, more)
    }

    private fun JsonObject.string(name: String): String? =
        get(name)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString

    private fun JsonObject.long(name: String): Long? =
        get(name)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asLong
}

/** The before step's shared part: the picks (tag names, in pick order) and the note as typed. */
data class ReviewDraftContent(val tags: List<String>, val note: String) {
    /** No pick and no note: the server keeps nothing for it. */
    val empty: Boolean get() = tags.isEmpty() && note.isBlank()

    /** The same picks (in any order) and note; two empty steps are the same whatever blanks they hold. */
    fun sameAs(other: ReviewDraftContent?): Boolean {
        other ?: return false
        if (empty && other.empty) return true
        return note == other.note && tags.toSet() == other.tags.toSet()
    }

    companion object {
        val EMPTY = ReviewDraftContent(emptyList(), "")
    }
}

/** A draft or, with [deleted], a tombstone (§1). [cardId] is lowercase, as the server stores it. */
data class ReviewDraftRecord(
    val cardId: String,
    val content: ReviewDraftContent,
    val basedOnAnswerAt: Instant?,
    val revision: Long,
    val sequence: Long,
    val updatedAt: String?,
    val fromThisDevice: Boolean,
    val deleted: Boolean = false,
    /** [ReviewDrafts.REASON_ANSWERED] or [ReviewDrafts.REASON_CLEARED] for a tombstone. */
    val reason: String? = null,
) {
    val answered: Boolean get() = deleted && reason == ReviewDrafts.REASON_ANSWERED
}

/** One answer of the changes feed: oldest first, [cursor] for the next request, [more] when it was cut. */
data class ReviewDraftChanges(val changes: List<ReviewDraftRecord>, val cursor: Long, val more: Boolean)
