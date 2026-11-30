// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.data.review

import com.gitlab.mudlej.MjPdfReader.data.review.ReviewCardFeedback.Feedback
import com.gitlab.mudlej.MjPdfReader.data.review.ReviewCardFeedback.Kind
import com.gitlab.mudlej.MjPdfReader.data.review.ReviewCardFeedback.NewAnchor
import com.gitlab.mudlej.MjPdfReader.data.review.ReviewCardFeedback.Polarity
import com.gitlab.mudlej.MjPdfReader.data.review.ReviewCardFeedback.Upload
import com.gitlab.mudlej.MjPdfReader.data.sync.ThoughtsLocalStore
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * Document feedback (thoughts-server protocol/document-feedback.md): a passage of a Library PDF
 * marked liked or disliked while reading, with an optional comment. It is review card feedback
 * ([ReviewCardFeedback]) without a card: each highlight is a `document_feedback` record
 * (collection `document-feedback`, entity id = `feedback_id`) that belongs to the document
 * (`anchor.pdf.document_id`) and to the exact PDF bytes that were displayed
 * (`anchor.pdf.pdf_sha256`). Same priority, sticky delete and Undo as card feedback; changes wait
 * for a server that advertises [CAPABILITY] and are created and shown locally before that.
 *
 * The record shape, priority and timestamps are shared with [ReviewCardFeedback] (a record is a
 * [ReviewCardFeedback.Feedback] whose `cardId` is empty); only the rules that differ live here.
 *
 * A drawing (spec §10) and a text box (§11) are made on the Mac: this phone stores and shows them
 * and never writes one. A comment's pictures (§12) are added here as on the Mac, also to a text box.
 *
 * Feedback made in an HTML attachment page (§8, view `html_attachment`: on this phone from a live
 * page, html-live-pages.md §2.1) is kept, listed and synced like any other, anchored by its quote,
 * the page (`anchor.html_attachment`) and its `page_state`; it has no regions and is never drawn on
 * the PDF. A drawing made in a page (§10.1) is not kept here. Feedback on a live page also carries
 * the load it was given on (`anchor.live`): each load is a version of the page ([shownOnPage]).
 *
 * A like, a dislike, a question, a drawing or a text box can be starred (`starred`: true, [canStar]):
 * "use this feedback for the Mental Model", the page an agent writes about what the user knows, from
 * starred feedback alone. A comment (kind other) never is. Starring and unstarring are edits (a new
 * revision); unstarring removes the field. The server keeps the field as it keeps any other.
 */
object DocumentFeedback {
    const val ENTITY_TYPE = "document_feedback"
    const val COLLECTION = "document-feedback"
    const val CAPABILITY = "document_feedback_v1"
    /** Records with a `kind` wait for it: an older server refuses the whole batch (spec §9). */
    const val KINDS_CAPABILITY = "document_feedback_kinds_v1"
    /** Records with pictures wait for it: an older server refuses the whole batch (spec §12). */
    const val PICTURES_CAPABILITY = "document_feedback_pictures_v1"
    /** Records made in an HTML attachment page wait for it: an older server refuses the whole batch (spec §8). */
    const val HTML_ATTACHMENT_CAPABILITY = "document_feedback_html_attachment_v1"
    /** Pictures one comment can carry (spec §12). */
    const val MAX_PICTURES = 8
    const val MEDIA_PNG = "image/png"
    const val MEDIA_JPEG = "image/jpeg"
    /** A picture's width and height in pixels, as the server accepts them. */
    private const val MAX_PICTURE_PIXELS = 20000
    /** Fixed by the first write (spec §3). */
    private val IMMUTABLE_FIELDS = listOf("anchor", "created_at", "created_origin_id", "view")
    private const val MAX_REGIONS = 200
    private const val MAX_STROKES = 200
    private const val MAX_STROKE_POINTS = 5000
    /** A text box's font height, as a share of the page's height (spec §11). */
    private const val MIN_FONT_SIZE = 0.004
    private const val MAX_FONT_SIZE = 0.2
    private val SHA256 = Regex("[0-9a-f]{64}")

    // ---- Pure rules -------------------------------------------------------------------------

    /**
     * Reads a record from the server or from storage; one that breaks the record rules is refused:
     * a `card_id` (that is card feedback), no `anchor.pdf` or no region, a view other than PDF or an
     * HTML attachment page (one in a page has its page and no region, and is no drawing or text box
     * here), a drawing without valid strokes, a text box without a valid place, without text or
     * resolved, or pictures that break the rules of spec §12 (and any picture on a drawing).
     */
    fun parse(payload: JsonObject): Feedback? = runCatching {
        require(!payload.has("card_id"))
        val feedback = Feedback(payload.deepCopy())
        require(ReviewCardFeedback.validUuid4(feedback.id))
        val polarity = Polarity.of(payload.get("polarity")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty())
        require(polarity != null && (polarity == Polarity.NEUTRAL) == (feedback.kind != null))
        require(!feedback.isDrawing || feedback.strokes.isNotEmpty())
        // A text box has its place and its text, and only a text box has a place (spec §11).
        require(feedback.isTextBox == (payload.get("text_box")?.isJsonNull == false))
        require(!feedback.isTextBox || (feedback.textBox != null && feedback.comment.isNotBlank() && feedback.resolvedAt == null))
        val view = payload.get("view")?.let { if (it.isJsonPrimitive && it.asJsonPrimitive.isString) it.asString else null }
            ?: if (payload.has("view")) "" else ReviewCardFeedback.VIEW_PDF
        require(view == ReviewCardFeedback.VIEW_PDF || view == ReviewCardFeedback.VIEW_HTML_ATTACHMENT)
        val inPage = view == ReviewCardFeedback.VIEW_HTML_ATTACHMENT
        // A drawing in a page is made on a snapshot of it (§10.1), a text box only on the PDF: not kept here.
        require(!inPage || (!feedback.isPageMark && htmlAttachmentOf(payload) != null))
        // A drawing is its strokes: pictures go with a comment (spec §12).
        val pictures = requireNotNull(picturesOf(payload))
        require(pictures.isEmpty() || !feedback.isDrawing)
        require(feedback.exact.isNotBlank())
        require(feedback.pdfDocumentId.isNotBlank() && feedback.pdfSha256.isNotBlank())
        if (inPage) require((rawRegions(payload)?.size() ?: 0) == 0)
        else require(feedback.regions.isNotEmpty() && feedback.regions.size <= MAX_REGIONS)
        require(feedback.createdAt.isNotBlank() && feedback.updatedAt.isNotBlank())
        feedback
    }.getOrNull()

    /** `anchor.html_attachment` of a record made in a page (§8): its path and SHA-256; null when it is not valid. */
    private fun htmlAttachmentOf(payload: JsonObject): ReviewCardFeedback.HtmlAttachmentPlace? = runCatching {
        val anchor = payload.getAsJsonObject("anchor")
        val page = anchor.getAsJsonObject("html_attachment")
        val path = page.get("path").asJsonPrimitive.also { require(it.isString) }.asString
        val sha = page.get("sha256").asJsonPrimitive.also { require(it.isString) }.asString
        require(path.isNotBlank() && path.length <= 1024 && sha.matches(SHA256))
        val hash = anchor.get("page_state")?.takeIf { it.isJsonObject }?.asJsonObject?.get("hash")
            ?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
        ReviewCardFeedback.HtmlAttachmentPlace(path, sha, hash)
    }.getOrNull()

    /** `anchor.pdf.regions` as sent (null when absent): a record made in a page has none. */
    private fun rawRegions(payload: JsonObject): JsonArray? {
        val regions = payload.getAsJsonObject("anchor").getAsJsonObject("pdf").get("regions") ?: return null
        if (regions.isJsonNull) return null
        return regions.asJsonArray
    }

    /** Whether a payload was made in an HTML attachment page: then it waits for [HTML_ATTACHMENT_CAPABILITY] (spec §8). */
    fun isInHtmlAttachment(payload: JsonObject): Boolean =
        payload.get("view")?.takeIf { it.isJsonPrimitive }?.asString == ReviewCardFeedback.VIEW_HTML_ATTACHMENT

    /** Whether [incoming] replaces [stored] on the server (card feedback's priority, spec §3). */
    fun wins(incoming: Feedback, stored: Feedback?): Boolean = ReviewCardFeedback.wins(incoming, stored)

    /** The record in effect after [incoming] is applied to [stored], with the fields the first write fixed. */
    fun merge(stored: Feedback?, incoming: Feedback): Feedback {
        if (stored == null) return incoming
        if (!wins(incoming, stored)) return stored
        val payload = incoming.payload.deepCopy()
        IMMUTABLE_FIELDS.forEach { key ->
            val fixed = stored.payload.get(key)
            if (fixed != null) payload.add(key, fixed.deepCopy()) else payload.remove(key)
        }
        return Feedback(payload)
    }

    /**
     * The strokes of a drawing's payload (spec §10), each flattened to `[x0, y0, x1, y1, …]`; empty
     * when the payload has none or one breaks the rules, as the server would refuse it.
     */
    internal fun strokesOf(payload: JsonObject): List<FloatArray> = runCatching {
        val strokes = payload.getAsJsonObject("drawing").getAsJsonArray("strokes")
        require(strokes.size() in 1..MAX_STROKES)
        strokes.map { stroke ->
            val points = stroke.asJsonObject.getAsJsonArray("points")
            require(points.size() in 1..MAX_STROKE_POINTS)
            val flat = FloatArray(points.size() * 2)
            points.forEachIndexed { index, point ->
                val pair = point.asJsonArray
                require(pair.size() == 2)
                val x = pair[0].asDouble
                val y = pair[1].asDouble
                require(x in 0.0..1.0 && y in 0.0..1.0)
                flat[index * 2] = x.toFloat()
                flat[index * 2 + 1] = y.toFloat()
            }
            flat
        }
    }.getOrDefault(emptyList())

    /**
     * Where a text box is on its page (spec §11): its rect `[left, top, right, bottom]` in normalized
     * top-left page coordinates, where the text starts at the top left and wraps at the width, and the
     * height of its font as a share of the page's height.
     */
    data class TextBox(val left: Float, val top: Float, val right: Float, val bottom: Float, val fontSize: Float)

    /** The text box of a payload; null when it has none or it breaks the rules, as the server would refuse it. */
    internal fun textBoxOf(payload: JsonObject): TextBox? = runCatching {
        val box = payload.getAsJsonObject("text_box")
        val rect = box.getAsJsonArray("rect")
        require(rect.size() == 4 && rect.all { it.isJsonPrimitive && it.asJsonPrimitive.isNumber })
        val (left, top, right, bottom) = rect.map { it.asDouble }
        require(0.0 <= left && left < right && right <= 1.0 && 0.0 <= top && top < bottom && bottom <= 1.0)
        val fontSize = box.get("font_size")
        require(fontSize.isJsonPrimitive && fontSize.asJsonPrimitive.isNumber && fontSize.asDouble in MIN_FONT_SIZE..MAX_FONT_SIZE)
        TextBox(left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat(), fontSize.asFloat)
    }.getOrNull()

    /**
     * A picture added to a comment (spec §12): an object uploaded to the server (`POST /v1/objects`)
     * before the record that names it, PNG or JPEG, with its size in pixels.
     */
    data class Picture(val objectSha256: String, val mediaType: String, val width: Int, val height: Int) {
        fun toJson(): JsonObject = JsonObject().apply {
            addProperty("object_sha256", objectSha256)
            addProperty("media_type", mediaType)
            addProperty("width", width)
            addProperty("height", height)
        }
    }

    /**
     * The pictures of a payload, oldest first; empty when it has none (no field, null or an empty
     * list), null when they break the rules as the server would refuse them: more than
     * [MAX_PICTURES], an object twice, or a picture without its object, a PNG or JPEG type and size.
     */
    internal fun picturesOf(payload: JsonObject): List<Picture>? = runCatching {
        val field = payload.get("pictures")
        if (field == null || field.isJsonNull) return@runCatching emptyList()
        val pictures = field.asJsonArray.map { requireNotNull(pictureOf(it)) }
        require(pictureProblem(pictures) == null)
        pictures
    }.getOrNull()

    /** One entry of `pictures`; null when it breaks the rules. */
    private fun pictureOf(element: JsonElement): Picture? = runCatching {
        val picture = element.asJsonObject
        fun text(name: String): String = picture.get(name).asJsonPrimitive.also { require(it.isString) }.asString
        fun pixels(name: String): Int {
            val value = picture.get(name).asJsonPrimitive
            // Whole pixels only: the server takes no 1.5.
            require(value.isNumber && value.asString.all(Char::isDigit))
            return value.asString.toInt().also { require(it in 1..MAX_PICTURE_PIXELS) }
        }
        val sha = text("object_sha256")
        val type = text("media_type")
        require(sha.matches(SHA256) && (type == MEDIA_PNG || type == MEDIA_JPEG))
        Picture(sha, type, pixels("width"), pixels("height"))
    }.getOrNull()

    /** Whether a payload names any picture: then it waits for [PICTURES_CAPABILITY] (spec §12). */
    fun hasPictures(payload: JsonObject): Boolean =
        payload.get("pictures")?.takeIf { it.isJsonArray }?.asJsonArray?.size()?.let { it > 0 } == true

    /** Why [pictures] would be refused for one comment, or null when they can be saved. */
    fun pictureProblem(pictures: List<Picture>): String? = when {
        pictures.size > MAX_PICTURES -> "A comment has at most $MAX_PICTURES pictures."
        pictures.map { it.objectSha256 }.toSet().size != pictures.size -> "This picture is already there."
        pictures.any { !it.objectSha256.matches(SHA256) || it.mediaType !in setOf(MEDIA_PNG, MEDIA_JPEG) ||
            it.width !in 1..MAX_PICTURE_PIXELS || it.height !in 1..MAX_PICTURE_PIXELS } -> "The picture is not usable."
        else -> null
    }

    /**
     * Writes [pictures] into [payload]: no field when there is none. A picture the payload already
     * names keeps its entry as it was, with any field this phone does not know.
     */
    private fun putPictures(payload: JsonObject, pictures: List<Picture>) {
        val kept = payload.get("pictures")?.takeIf { it.isJsonArray }?.asJsonArray?.mapNotNull { element ->
            element.takeIf { it.isJsonObject }?.asJsonObject?.let { entry ->
                entry.get("object_sha256")?.takeIf { it.isJsonPrimitive }?.asString?.let { it to entry }
            }
        }?.toMap().orEmpty()
        if (pictures.isEmpty()) {
            payload.remove("pictures")
            return
        }
        payload.add("pictures", JsonArray().apply {
            pictures.forEach { picture ->
                add(kept[picture.objectSha256]?.takeIf { pictureOf(it) == picture }?.deepCopy() ?: picture.toJson())
            }
        })
    }

    /**
     * Whether [record] shows on the PDF with SHA-256 [displayedSha256] (spec §9, §10, §11): a like, a
     * dislike, a question, a drawing or a text box on the version it was made on (a question only
     * until it is resolved); a comment (kind other) follows the text on every version until resolved.
     * Feedback made in an HTML attachment page is never drawn on the PDF (spec §8).
     */
    fun shownOn(record: Feedback, displayedSha256: String): Boolean = if (record.isInHtmlAttachment) false else when (record.kind) {
        ReviewCardFeedback.Kind.OTHER -> record.resolvedAt == null
        ReviewCardFeedback.Kind.QUESTION -> record.resolvedAt == null && record.pdfSha256.equals(displayedSha256, ignoreCase = true)
        else -> record.pdfSha256.equals(displayedSha256, ignoreCase = true)
    }

    /**
     * Whether [record] is one of the "N from earlier versions": hidden on [displayedSha256] and drawn
     * once the reader asks. Not a drawing or a text box, which is never drawn on another version
     * (spec §10, §11), and this phone has no list to offer it in.
     */
    fun offeredAsEarlier(record: Feedback, displayedSha256: String): Boolean =
        !record.isPageMark && !record.isInHtmlAttachment && !shownOn(record, displayedSha256)

    // ---- Star (use for the Mental Model) --------------------------------------------------------

    /** Whether a record of kind [kind] can be starred: a like, a dislike, a question, a drawing or a text box; never a comment. */
    fun canStar(kind: Kind?): Boolean = kind != Kind.OTHER

    /** Whether [record] can be starred or unstarred: document feedback in effect that is no comment ([canStar]). */
    fun canStar(record: Feedback): Boolean = record.cardId.isEmpty() && !record.deleted && canStar(record.kind)

    /** Writes the star into [payload]: `"starred": true`, or no field at all when not starred. */
    private fun putStarred(payload: JsonObject, starred: Boolean) {
        if (starred) payload.addProperty("starred", true) else payload.remove("starred")
    }

    // ---- Versions of a page (html-live-pages.md §2.1) -------------------------------------------

    /** What joins the SHA-256 of a live page's stub and its load in a [pageVersion]. */
    const val LOAD_MARK = "#load="

    /**
     * The version of an HTML attachment page as shown (document-feedback.md §9 with
     * html-live-pages.md §2.1): the SHA-256 of the page as stored ([sha256]; a live page's stub) and,
     * while a live page is shown, [LOAD_MARK] and when the load shown finished ([loadedAt], as
     * `anchor.live.loaded_at` has it). Each load of a live page (opening it, Reload, a navigation of
     * the page) is a version of it, as a PDF build is of a document.
     */
    fun pageVersion(sha256: String, loadedAt: String?): String =
        sha256.lowercase() + if (loadedAt.isNullOrEmpty()) "" else LOAD_MARK + loadedAt

    /**
     * The version of its page [record] was given on: [pageVersion] of `anchor.html_attachment.sha256`
     * and, for feedback on a live page, of its load (`anchor.live.loaded_at`); null for feedback on
     * the PDF.
     */
    fun pageVersion(record: Feedback): String? {
        if (!record.isInHtmlAttachment) return null
        return pageVersion(record.htmlAttachmentSha256 ?: return null, record.liveLoadedAt)
    }

    /**
     * Whether [record], given in an HTML attachment page, shows on the version of the page shown,
     * [shownVersion] (its [pageVersion]): the version rule of document-feedback.md §9 with a live
     * page's loads as its versions (html-live-pages.md §2.1). A like, a dislike or a question shows
     * only on the version it was given on (a question until it is resolved): after a Reload those of
     * the earlier load are from earlier versions, and so is feedback without a load once a load is
     * shown. A comment (kind other) follows its text on every version until it is resolved.
     *
     * [shownVersion] null: no live page is shown (the reader's History and Copy for agent), so the
     * page counts as shown as it was stored, without a load. Feedback given on a load of a live page
     * is then from an earlier version ([fromEarlierLoad]); feedback in an embedded page, and on a
     * live page from before loads were recorded, is as its PDF version has it. False for feedback on
     * the PDF.
     */
    fun shownOnPage(record: Feedback, shownVersion: String? = null): Boolean {
        val given = pageVersion(record) ?: return false
        val onVersion = given == (shownVersion ?: pageVersion(record.htmlAttachmentSha256.orEmpty(), null))
        return when (record.kind) {
            Kind.OTHER -> record.resolvedAt == null
            Kind.QUESTION -> record.resolvedAt == null && onVersion
            else -> onVersion
        }
    }

    /**
     * In the reader, where no live page is shown: whether [record] is from an earlier version of its
     * page because it was given on a load of a live page and the version rule hides it there
     * ([shownOnPage]): a like, a dislike, a question, or a comment once it is resolved; an open
     * comment follows its text. History lists it under its load, and Copy for agent leaves it out of
     * "this PDF version", as each does with feedback of another PDF version. False for feedback on
     * the PDF, in an embedded page, or on a live page from before loads were recorded: their PDF
     * version decides as before.
     */
    fun fromEarlierLoad(record: Feedback): Boolean =
        record.isInHtmlAttachment && record.liveLoadedAt != null && !shownOnPage(record)

    /** Why [anchor] would be refused by the server, or null when it is valid. */
    fun anchorProblem(anchor: NewAnchor): String? = when {
        anchor.htmlEditionSha256 != null -> "Feedback on the HTML view is not supported."
        // In an HTML attachment page the quote and the page are the anchor (spec §8).
        anchor.htmlAttachment == null && (anchor.regions.isEmpty() || anchor.regions.size > MAX_REGIONS) -> "The selection has no usable area."
        else -> ReviewCardFeedback.anchorProblem(anchor)
    }

    internal fun uploadOf(feedback: Feedback): Upload = ReviewCardFeedback.uploadOf(feedback, ENTITY_TYPE)

    /** A document's records in effect, oldest first; deleted ones are left out. */
    fun visible(records: Collection<Feedback>, documentId: String): List<Feedback> =
        records.filter { !it.deleted && it.pdfDocumentId.equals(documentId, ignoreCase = true) }
            .sortedWith(compareBy({ it.createdAt }, { it.id }))

    // ---- Local record -----------------------------------------------------------------------

    /** [feedback] is the record in effect; [pending] while a local write has not reached the server. */
    private data class Entry(val feedback: Feedback, val pending: Boolean, val serverKnown: Boolean)

    /** Overridable for tests. */
    @Volatile var file: () -> File = { ThoughtsLocalStore.documentFeedback() }
    @Volatile private var cached: Triple<File, Long, Map<String, Entry>>? = null

    /** Every record in effect, tombstones included. */
    fun all(): List<Feedback> = load().values.map { it.feedback }

    fun find(id: String): Feedback? = load()[id]?.feedback

    /** The document's non-deleted feedback, oldest first. */
    fun forDocument(documentId: String): List<Feedback> = visible(all(), documentId)

    /** Local writes still to be sent. */
    fun pendingUploads(): List<Upload> = load().values.filter { it.pending }.map { uploadOf(it.feedback) }

    @Synchronized
    fun create(
        polarity: Polarity,
        comment: String,
        anchor: NewAnchor,
        originId: String,
        now: Instant = Instant.now(),
        /** The version of the PDF the passage was marked on; left out when unknown. */
        version: ReviewVersionStamp? = null,
        /** A question or another comment: [polarity] is then neutral. */
        kind: Kind? = null,
        /** Pictures added while writing it, already kept by [FeedbackPictures] (spec §12). */
        pictures: List<Picture> = emptyList(),
        /** Starred in the editor before it closed: use it for the Mental Model. Never a comment ([canStar]). */
        starred: Boolean = false,
    ): Feedback {
        anchorProblem(anchor)?.let { throw IllegalArgumentException(it) }
        require((polarity == Polarity.NEUTRAL) == (kind != null)) { "A kind goes with a neutral polarity." }
        require(kind != Kind.DRAWING && kind != Kind.TEXT) { "Drawings and text boxes are made on the Mac." }
        require(!starred || canStar(kind)) { "A comment is not starred." }
        pictureProblem(pictures)?.let { throw IllegalArgumentException(it) }
        val id = UUID.randomUUID().toString()
        val time = ReviewCardFeedback.timestamp(now.truncatedTo(ChronoUnit.MILLIS))
        val payload = ReviewCardFeedback.newPayload(id, null, polarity, ReviewCardFeedback.cleanComment(comment), anchor, time, originId)
        kind?.let { payload.addProperty("kind", it.wire) }
        putPictures(payload, pictures)
        putStarred(payload, starred)
        val feedback = Feedback(ReviewVersionStamp.put(payload, version))
        write(load() + (id to Entry(feedback, pending = true, serverKnown = false)))
        return feedback
    }

    /**
     * Saves a new polarity, kind, comment, pictures ([pictures] null keeps them) and star ([starred]
     * null keeps it); null when nothing changed (no new revision is written). A record that becomes a
     * comment (kind other) loses its star ([canStar]). The anchor stays as the first write made it (spec §3).
     */
    @Synchronized
    fun edit(
        id: String,
        polarity: Polarity,
        comment: String,
        originId: String,
        now: Instant = Instant.now(),
        version: ReviewVersionStamp? = null,
        kind: Kind? = null,
        pictures: List<Picture>? = null,
        starred: Boolean? = null,
    ): Feedback? {
        require((polarity == Polarity.NEUTRAL) == (kind != null)) { "A kind goes with a neutral polarity." }
        require(starred != true || canStar(kind)) { "A comment is not starred." }
        val entry = requireNotNull(load()[id]) { "No such feedback" }
        require(!entry.feedback.deleted) { "This feedback was deleted." }
        require(!entry.feedback.isPageMark && kind != Kind.DRAWING && kind != Kind.TEXT) {
            "Drawings and text boxes are changed on the Mac."
        }
        pictures?.let { pictureProblem(it)?.let { problem -> throw IllegalArgumentException(problem) } }
        val text = ReviewCardFeedback.cleanComment(comment)
        val picturesChanged = pictures != null && pictures != entry.feedback.pictures
        val star = canStar(kind) && (starred ?: entry.feedback.starred)
        val starChanged = star != entry.feedback.starred
        if (entry.feedback.polarity == polarity && entry.feedback.kind == kind && entry.feedback.comment == text && !picturesChanged &&
            !starChanged) return null
        val next = ReviewCardFeedback.nextRevision(entry.feedback, now, originId) {
            addProperty("polarity", polarity.wire)
            addProperty("comment", text)
            if (kind != null) addProperty("kind", kind.wire)
            else {
                remove("kind")
                remove("resolved_at") // Only a question or another comment is resolved.
            }
            if (picturesChanged) putPictures(this, pictures.orEmpty())
            // An unchanged star stays as it was written.
            if (starChanged) putStarred(this, star)
            ReviewVersionStamp.put(this, version)
        }
        write(load() + (id to entry.copy(feedback = next, pending = true)))
        return next
    }

    /**
     * Saves the pictures of [id] and nothing else; null when they are the same. Also for a text box
     * from the Mac, whose text and place stay as they are; never for a drawing (spec §12).
     */
    @Synchronized
    fun editPictures(id: String, pictures: List<Picture>, originId: String, now: Instant = Instant.now()): Feedback? {
        val entry = requireNotNull(load()[id]) { "No such feedback" }
        require(!entry.feedback.deleted) { "This feedback was deleted." }
        require(!entry.feedback.isDrawing) { "A drawing has no pictures." }
        pictureProblem(pictures)?.let { throw IllegalArgumentException(it) }
        if (entry.feedback.pictures == pictures) return null
        val next = ReviewCardFeedback.nextRevision(entry.feedback, now, originId) { putPictures(this, pictures) }
        write(load() + (id to entry.copy(feedback = next, pending = true)))
        return next
    }

    /**
     * Stars [id] for the Mental Model, or takes the star away (the field is removed); null when
     * nothing changes. Any feedback in effect but a comment ([canStar]), drawings and text boxes from
     * the Mac included, whose strokes, text and place stay as they are, as does every other field.
     */
    @Synchronized
    fun setStarred(id: String, starred: Boolean, originId: String, now: Instant = Instant.now()): Feedback? {
        val entry = requireNotNull(load()[id]) { "No such feedback" }
        require(!entry.feedback.deleted) { "This feedback was deleted." }
        require(canStar(entry.feedback)) { "A comment is not starred." }
        if (entry.feedback.starred == starred) return null
        val next = ReviewCardFeedback.nextRevision(entry.feedback, now, originId) { putStarred(this, starred) }
        write(load() + (id to entry.copy(feedback = next, pending = true)))
        return next
    }

    /** Closes a question or another comment, or opens it again; null when nothing changes. */
    @Synchronized
    fun resolve(id: String, resolved: Boolean, originId: String, now: Instant = Instant.now()): Feedback? {
        val entry = requireNotNull(load()[id]) { "No such feedback" }
        require(entry.feedback.kind != null && !entry.feedback.isPageMark) { "Only a question or another comment is resolved." }
        if ((entry.feedback.resolvedAt != null) == resolved) return null
        val next = ReviewCardFeedback.nextRevision(entry.feedback, now, originId) {
            if (resolved) addProperty("resolved_at", ReviewCardFeedback.timestamp(now.truncatedTo(ChronoUnit.MILLIS)))
            else remove("resolved_at")
        }
        write(load() + (id to entry.copy(feedback = next, pending = true)))
        return next
    }

    /** Deletes a highlight everywhere: the tombstone carries the whole record and syncs. */
    @Synchronized
    fun remove(id: String, originId: String, now: Instant = Instant.now()): Feedback? {
        val entry = load()[id] ?: return null
        if (entry.feedback.deleted) return entry.feedback
        val next = ReviewCardFeedback.nextRevision(entry.feedback, now, originId) {
            addProperty("deleted", true)
            addProperty("deleted_at", ReviewCardFeedback.timestamp(now.truncatedTo(ChronoUnit.MILLIS)))
        }
        write(load() + (id to entry.copy(feedback = next, pending = true)))
        return next
    }

    /**
     * Undo of [tombstone] (as [remove] returned it): revision + 1, not deleted, no `deleted_at`.
     * Works even if Sync settled and dropped the tombstone meanwhile.
     */
    @Synchronized
    fun undo(tombstone: Feedback, originId: String, now: Instant = Instant.now()): Feedback {
        val entries = load()
        val entry = entries[tombstone.id]
        val current = entry?.feedback?.takeIf { ReviewCardFeedback.priority(it, tombstone) >= 0 } ?: tombstone
        if (!current.deleted) return current
        val next = ReviewCardFeedback.nextRevision(current, now, originId) {
            addProperty("deleted", false)
            remove("deleted_at")
        }
        write(entries + (tombstone.id to Entry(next, pending = true, serverKnown = entry?.serverKnown ?: true)))
        return next
    }

    /**
     * Moves highlight [id] to another passage. The anchor is fixed by the first write (spec §3), so
     * a new record takes [anchor] with [polarity], [kind], [comment], [pictures] and [starred] (null:
     * the old one's; a comment is never starred), and the old one's resolved state, and the old one
     * is deleted, in one write: both sync like any create and delete.
     */
    @Synchronized
    fun replacePassage(
        id: String,
        polarity: Polarity,
        comment: String,
        anchor: NewAnchor,
        originId: String,
        now: Instant = Instant.now(),
        version: ReviewVersionStamp? = null,
        kind: Kind? = null,
        pictures: List<Picture>? = null,
        starred: Boolean? = null,
    ): ReviewCardFeedback.Replacement {
        anchorProblem(anchor)?.let { throw IllegalArgumentException(it) }
        require((polarity == Polarity.NEUTRAL) == (kind != null)) { "A kind goes with a neutral polarity." }
        require(starred != true || canStar(kind)) { "A comment is not starred." }
        pictures?.let { pictureProblem(it)?.let { problem -> throw IllegalArgumentException(problem) } }
        val entries = load()
        val entry = requireNotNull(entries[id]) { "No such feedback" }
        require(!entry.feedback.deleted) { "This feedback was deleted." }
        require(!entry.feedback.isPageMark && kind != Kind.DRAWING && kind != Kind.TEXT) { "Drawings and text boxes are changed on the Mac." }
        val newId = UUID.randomUUID().toString()
        val time = ReviewCardFeedback.timestamp(now.truncatedTo(ChronoUnit.MILLIS))
        val payload = ReviewCardFeedback.newPayload(newId, null, polarity, ReviewCardFeedback.cleanComment(comment), anchor, time, originId)
        kind?.let { payload.addProperty("kind", it.wire) }
        if (kind != null) entry.feedback.payload.get("resolved_at")?.let { payload.add("resolved_at", it.deepCopy()) }
        // The old record's entries as they were, unknown fields included, unless the pictures changed.
        entry.feedback.payload.get("pictures")?.takeIf { it.isJsonArray }?.let { payload.add("pictures", it.deepCopy()) }
        putPictures(payload, pictures ?: entry.feedback.pictures)
        putStarred(payload, canStar(kind) && (starred ?: entry.feedback.starred))
        // Who wrote it, when the other person of a shared Project did (server-set shared_author,
        // project-links.md §15.5), goes with the comment as it was; the server decides what it keeps.
        entry.feedback.payload.get("shared_author")?.let { payload.add("shared_author", it.deepCopy()) }
        val created = Feedback(ReviewVersionStamp.put(payload, version))
        val tombstone = ReviewCardFeedback.nextRevision(entry.feedback, now, originId) {
            addProperty("deleted", true)
            addProperty("deleted_at", time)
        }
        write(entries + (id to entry.copy(feedback = tombstone, pending = true)) +
            (newId to Entry(created, pending = true, serverKnown = false)))
        return ReviewCardFeedback.Replacement(created, tombstone)
    }

    /** Undo of [replacePassage]: the new record is deleted and the old one comes back, in one write. */
    @Synchronized
    fun undoReplacement(replacement: ReviewCardFeedback.Replacement, originId: String, now: Instant = Instant.now()): Feedback {
        val entries = load()
        val createdEntry = entries[replacement.created.id]
        val removed = createdEntry?.feedback?.takeUnless { it.deleted }?.let { current ->
            replacement.created.id to createdEntry.copy(feedback = ReviewCardFeedback.nextRevision(current, now, originId) {
                addProperty("deleted", true)
                addProperty("deleted_at", ReviewCardFeedback.timestamp(now.truncatedTo(ChronoUnit.MILLIS)))
            }, pending = true)
        }
        val tombstone = replacement.tombstone
        val oldEntry = entries[tombstone.id]
        val current = oldEntry?.feedback?.takeIf { ReviewCardFeedback.priority(it, tombstone) >= 0 } ?: tombstone
        val restored = if (!current.deleted) null else tombstone.id to Entry(ReviewCardFeedback.nextRevision(current, now, originId) {
            addProperty("deleted", false)
            remove("deleted_at")
        }, pending = true, serverKnown = oldEntry?.serverKnown ?: true)
        write(entries + listOfNotNull(removed, restored))
        return restored?.second?.feedback ?: current
    }

    /**
     * Installs the feedback Sync holds: [payloads] are the server's live records (a tombstone
     * removes the projection, so a record the server knew and no longer lists was deleted there).
     * [accepted] and [superseded] are the outbox outcomes of operations sent for pending local
     * writes. A pending local write stays until the server holds the same or a winning record, so
     * records made before the server supports document feedback are kept.
     */
    @Synchronized
    fun installServer(payloads: List<JsonObject>, accepted: Set<String> = emptySet(), superseded: Set<String> = emptySet()) {
        val server = payloads.mapNotNull(::parse).filterNot { it.deleted }.groupBy { it.id }
            .mapValues { (_, records) -> records.maxWith { a, b -> ReviewCardFeedback.priority(a, b) } }
        val current = load()
        val next = linkedMapOf<String, Entry>()
        for ((id, entry) in current) {
            val remote = server[id]
            if (remote != null) {
                next[id] = if (entry.pending && wins(entry.feedback, remote)) entry.copy(serverKnown = true)
                    else Entry(remote, pending = false, serverKnown = true)
                continue
            }
            val operationId = if (entry.pending) uploadOf(entry.feedback).operationId else null
            val gone = when {
                operationId != null && operationId in superseded -> true // the server keeps a tombstone that wins
                // Accepted but no longer live: a write that ranks higher replaced it on the server.
                operationId != null -> operationId in accepted
                else -> entry.serverKnown // known to the server once and no longer listed: deleted there
            }
            if (!gone) next[id] = entry
        }
        for ((id, remote) in server) if (id !in next) next[id] = Entry(remote, pending = false, serverKnown = true)
        // Settled tombstones need not be kept: the server holds them.
        val pruned = next.filterValues { !(it.feedback.deleted && !it.pending) }
        if (pruned != current) write(pruned)
    }

    private fun load(): Map<String, Entry> {
        val target = runCatching(file).getOrNull() ?: return emptyMap()
        val stamp = if (target.isFile) target.lastModified() xor target.length() else -1L
        cached?.takeIf { it.first == target && it.second == stamp }?.let { return it.third }
        val value = runCatching {
            JsonParser.parseString(target.readText()).asJsonObject.getAsJsonArray("feedback").mapNotNull { element ->
                val saved = element.asJsonObject
                val feedback = saved.get("record")?.takeIf { it.isJsonObject }?.asJsonObject?.let(::parse)
                    ?: return@mapNotNull null
                feedback.id to Entry(
                    feedback,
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
            add("feedback", JsonArray().apply {
                entries.values.forEach { entry ->
                    add(JsonObject().apply {
                        add("record", entry.feedback.payload)
                        addProperty("pending", entry.pending)
                        addProperty("server_known", entry.serverKnown)
                    })
                }
            })
        }.toString())
        check(temporary.renameTo(target)) { "Could not save the feedback." }
        cached = null
    }
}
