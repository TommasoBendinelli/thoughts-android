// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.data.html

import com.gitlab.mudlej.MjPdfReader.data.review.DocumentFeedback
import com.gitlab.mudlej.MjPdfReader.data.review.FeedbackPictures
import com.gitlab.mudlej.MjPdfReader.data.review.ReviewCardFeedback
import com.gitlab.mudlej.MjPdfReader.data.review.ReviewCardFeedback.Feedback
import com.gitlab.mudlej.MjPdfReader.data.review.ReviewCardFeedback.Kind
import com.gitlab.mudlej.MjPdfReader.data.review.ReviewCardFeedback.Polarity
import com.gitlab.mudlej.MjPdfReader.data.review.ReviewVersionStamp
import com.gitlab.mudlej.MjPdfReader.ui.links.HtmlAttachmentLink
import com.google.gson.JsonParser
import java.io.File
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * Text feedback on a live HTML page (thoughts-server protocol/html-live-pages.md §2.1): Like, Dislike,
 * Question… and Comment… on a selection of the page, made by the reader, never by the page. The record is
 * document feedback in an HTML attachment (document-feedback.md §8): the page's path and the SHA-256
 * of its stored stub, the selection's quote, the page's `location.hash`, the load of the page it was
 * given on (`anchor.live`: each load is a version of the page, [LivePageLoads]) and one picture of
 * what the page showed (§12) when the server takes pictures.
 *
 * The live page gets no bridge (no JavaScript interface): the reader reads the selection with
 * [SELECTION_SCRIPT], which the app runs in the page with `evaluateJavascript`. Android's WebView
 * has no isolated script world, so the script is self-contained and read-only: it defines nothing,
 * changes nothing in the page and carries nothing of the app's; its answer comes back to the app
 * only, and the page cannot call the app. What it answers is the page's data: [LivePageSelection.parse]
 * checks and cuts every field. The quote is never marked on the live page: any mark there is readable
 * by the page's own scripts.
 */
object LivePageFeedback {
    /** Characters of quote context before and after the selection (the quote's `prefix` and `suffix`). */
    const val CONTEXT_LENGTH = 32
    /** Raw characters the script sends on each side, before whitespace is collapsed. */
    internal const val RAW_CONTEXT = 256
    /** The most selected text the script sends (Copy copies it; the quote keeps the first 4000 characters). */
    internal const val MAX_TEXT = 200_000

    /**
     * Reads the page's selection: `{text, before, after, hash}` (the selected text, up to [RAW_CONTEXT]
     * characters of the page's text before and after it, and `location.hash`), or null without a
     * selection. Reads only (getSelection, the DOM's text nodes through a TreeWalker, location.hash);
     * it adds no global, listener, element or attribute.
     */
    const val SELECTION_SCRIPT = """(function () {
  "use strict";
  try {
    var selection = window.getSelection ? window.getSelection() : null;
    if (!selection || selection.rangeCount < 1 || selection.isCollapsed) { return null; }
    var range = selection.getRangeAt(0);
    var text = String(selection.toString());
    if (!text) { return null; }
    var CONTEXT = $RAW_CONTEXT, STEPS = 5000;
    var SKIPPED = "|SCRIPT|STYLE|NOSCRIPT|TEMPLATE|HEAD|TITLE|";
    function hidden(node) {
      for (var e = node.parentNode; e && e.nodeType === 1; e = e.parentNode) {
        if (SKIPPED.indexOf("|" + String(e.nodeName).toUpperCase() + "|") >= 0) { return true; }
      }
      return false;
    }
    function textNodes() { return document.createTreeWalker(document.documentElement, 4, null); }
    function lastLeaf(node) { while (node.lastChild) { node = node.lastChild; } return node; }
    function before(container, offset) {
      var out = "", walker = textNodes(), node, steps = 0;
      if (container.nodeType === 3) {
        if (!hidden(container)) { out = String(container.data).slice(0, offset); }
        walker.currentNode = container;
      } else if (offset < container.childNodes.length) {
        walker.currentNode = container.childNodes[offset];
      } else {
        var leaf = lastLeaf(container);
        if (leaf.nodeType === 3 && !hidden(leaf)) { out = String(leaf.data); }
        walker.currentNode = leaf;
      }
      while (out.length < CONTEXT && steps++ < STEPS && (node = walker.previousNode())) {
        if (!hidden(node)) { out = String(node.data) + out; }
      }
      return out.slice(-CONTEXT);
    }
    function after(container, offset) {
      var out = "", walker = textNodes(), node, steps = 0;
      if (container.nodeType === 3) {
        if (!hidden(container)) { out = String(container.data).slice(offset); }
        walker.currentNode = container;
      } else if (offset < container.childNodes.length) {
        var child = container.childNodes[offset];
        if (child.nodeType === 3 && !hidden(child)) { out = String(child.data); }
        walker.currentNode = child;
      } else {
        walker.currentNode = lastLeaf(container);
      }
      while (out.length < CONTEXT && steps++ < STEPS && (node = walker.nextNode())) {
        if (!hidden(node)) { out = out + String(node.data); }
      }
      return out.slice(0, CONTEXT);
    }
    var prefix = "", suffix = "", hash = "";
    try { prefix = before(range.startContainer, range.startOffset); } catch (e) { prefix = ""; }
    try { suffix = after(range.endContainer, range.endOffset); } catch (e) { suffix = ""; }
    try { hash = String(window.location.hash || ""); } catch (e) { hash = ""; }
    return { text: text.slice(0, $MAX_TEXT), before: prefix, after: suffix, hash: hash };
  } catch (e) {
    return null;
  }
})()"""

    /**
     * What creation records about the passage: document-feedback.md §8 with the page as [target]
     * names it, and [load], the load of the live page it was given on (`anchor.live`), when known.
     */
    fun anchor(target: LivePageFeedbackTarget, quote: LivePageQuote, load: ReviewCardFeedback.LiveLoad? = null): ReviewCardFeedback.NewAnchor =
        ReviewCardFeedback.NewAnchor(
            exact = quote.exact,
            prefix = quote.prefix,
            suffix = quote.suffix,
            documentId = target.documentId,
            pdfSha256 = target.pdfSha256,
            regions = emptyList(),
            htmlAttachment = ReviewCardFeedback.HtmlAttachmentPlace(target.path, target.stubSha256,
                HtmlAttachmentCards.normalizeHash(quote.hash) ?: "", load),
        )

    /** `anchor.live` of the live page at [address] whose load finished at [loadedAt] (html-live-pages.md §2.1). */
    fun load(address: LivePageAddress, loadedAt: Instant): ReviewCardFeedback.LiveLoad =
        ReviewCardFeedback.LiveLoad(address.url, ReviewCardFeedback.timestamp(loadedAt))

    /**
     * `anchor.live` from what crossed from the live page process ([address], [loadedAt]): the
     * address as a live page names it and the time as RFC 3339 UTC with milliseconds; null when either
     * is missing or not valid (the record then goes without a load, as before loads were recorded).
     */
    fun load(address: String?, loadedAt: String?): ReviewCardFeedback.LiveLoad? {
        val page = LivePageAddress.parse(address) ?: return null
        val time = loadedAt?.takeIf { it.length <= 64 }?.let { runCatching { Instant.parse(it) }.getOrNull() } ?: return null
        return load(page, time)
    }

    /**
     * The pictures a new record carries: the picture of the page as it was shown ([capture]) when the
     * server takes pictures (`document_feedback_pictures_v1`, [serverTakesPictures]); none otherwise,
     * so the record is not held back for it (html-live-pages.md §2.1).
     */
    fun pictures(serverTakesPictures: Boolean, capture: DocumentFeedback.Picture?): List<DocumentFeedback.Picture> =
        if (serverTakesPictures && capture != null) listOf(capture) else emptyList()

    /** Saves a new record of the passage [quote] of the live page [target] ([DocumentFeedback.create]). */
    fun create(
        target: LivePageFeedbackTarget,
        quote: LivePageQuote,
        polarity: Polarity,
        kind: Kind?,
        comment: String,
        pictures: List<DocumentFeedback.Picture>,
        originId: String,
        version: ReviewVersionStamp? = null,
        now: Instant = Instant.now(),
        /** The load of the live page the passage was marked on; null when none had finished. */
        load: ReviewCardFeedback.LiveLoad? = null,
        /** Starred in the editor: use it for the Mental Model ([DocumentFeedback.canStar]: never a comment). */
        starred: Boolean = false,
    ): Feedback {
        require(target.valid) { "This page has no Library document to belong to." }
        return DocumentFeedback.create(polarity, comment, anchor(target, quote, load), originId, now, version, kind, pictures, starred)
    }

    /**
     * Whether the WebView's own selection toolbar stays as it is: it is for an editable field or an
     * insertion point (it offers Cut or Paste), or it is empty. [items] are its items' ids and titles,
     * [editIds] and [editTitles] those of Cut and Paste on this device. Otherwise the reader's Like,
     * Dislike, Question…, Comment… and Copy replace it.
     */
    fun keepsPlatformMenu(items: List<Pair<Int, CharSequence?>>, editIds: Set<Int>, editTitles: Set<String>): Boolean {
        if (items.isEmpty()) return true
        val titles = editTitles.map { it.trim().lowercase() }.filter(String::isNotEmpty).toSet()
        return items.any { (id, title) -> id in editIds || title?.toString()?.trim()?.lowercase()?.let { it in titles } == true }
    }
}

/** What the person chose in the live page's selection toolbar. */
/** FEEDBACK opens the editor with no kind chosen (one button for Like and Dislike, 28 Nov 2026). */
enum class LivePageFeedbackAction { LIKE, DISLIKE, FEEDBACK, QUESTION, COMMENT }

/**
 * The quote of a passage of a live page as it is recorded: [exact] (whitespace runs collapsed to one
 * space, trimmed, at most [ReviewCardFeedback.MAX_QUOTE_LENGTH] characters), [prefix] and [suffix]
 * (at most [LivePageFeedback.CONTEXT_LENGTH] characters of the text around it, collapsed the same
 * way) and [hash], the page's `location.hash` ("" for none or one that cannot be stored).
 */
data class LivePageQuote(val exact: String, val prefix: String, val suffix: String, val hash: String)

/** The live page's selection as [LivePageFeedback.SELECTION_SCRIPT] read it: [text] as selected (for Copy) and its [quote]. */
data class LivePageSelection(val text: String, val quote: LivePageQuote) {
    companion object {
        /**
         * The selection in [result], the script's answer as `evaluateJavascript` gives it (JSON); null
         * when there is none or the answer is not one: no object, no text, or no visible text.
         */
        fun parse(result: String?): LivePageSelection? = runCatching {
            val json = JsonParser.parseString(result ?: return null)
            if (!json.isJsonObject) return null
            val answer = json.asJsonObject
            fun text(name: String): String? = answer.get(name)
                ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
            val text = text("text") ?: return null
            of(
                text.take(LivePageFeedback.MAX_TEXT),
                text("before").orEmpty().takeLast(LivePageFeedback.RAW_CONTEXT),
                text("after").orEmpty().take(LivePageFeedback.RAW_CONTEXT),
                text("hash"),
            )
        }.getOrNull()

        /** The selection of [text] between [before] and [after] in a page at [hash]; null without visible text. */
        fun of(text: String, before: String, after: String, hash: String?): LivePageSelection? {
            val selected = collapse(text)
            val whole = selected.trim(' ')
            if (whole.isEmpty()) return null
            var cut = minOf(whole.length, ReviewCardFeedback.MAX_QUOTE_LENGTH)
            if (cut < whole.length && cut > 0 && whole[cut - 1].isHighSurrogate()) cut--
            val exact = whole.substring(0, cut).trimEnd(' ')
            // A longer selection keeps its start; what follows the cut leads the suffix.
            val rest = whole.substring(exact.length)
            val lead = if (selected.startsWith(' ')) " " else ""
            val trail = if (selected.endsWith(' ')) " " else ""
            val prefix = lastCodePoints(collapse(before + lead), LivePageFeedback.CONTEXT_LENGTH).trimStart(' ')
            val suffix = firstCodePoints(collapse(rest + trail + after), LivePageFeedback.CONTEXT_LENGTH).trimEnd(' ')
            return LivePageSelection(text, LivePageQuote(exact, prefix, suffix, HtmlAttachmentCards.normalizeHash(hash) ?: ""))
        }

        /** Whitespace runs as one space (as the HTML viewer's text index has them), other control characters dropped. */
        private fun collapse(value: String): String {
            val out = StringBuilder(value.length)
            var space = false
            for (char in value) {
                if (char.isWhitespace()) {
                    space = true
                    continue
                }
                if (char.code < 32 || char.code == 127) continue
                if (space) out.append(' ')
                space = false
                out.append(char)
            }
            if (space) out.append(' ')
            return out.toString()
        }

        private fun lastCodePoints(value: String, count: Int): String {
            val points = value.codePointCount(0, value.length)
            return if (points <= count) value else value.substring(value.offsetByCodePoints(0, points - count))
        }

        private fun firstCodePoints(value: String, count: Int): String {
            val points = value.codePointCount(0, value.length)
            return if (points <= count) value else value.substring(0, value.offsetByCodePoints(0, count))
        }
    }
}

/**
 * The live page feedback is made for: the page's logical [path] and the [stubSha256] of the page as
 * stored (its live stub), and the Library document whose PDF linked it ([documentId], [pdfSha256],
 * [pdfFilename]), which document-feedback.md §8 requires. A page opened without such a document (the
 * Library's source list, a project read as one PDF) has none, and keeps the WebView's own toolbar.
 */
data class LivePageFeedbackTarget(
    val path: String,
    val stubSha256: String,
    val documentId: String,
    val pdfSha256: String,
    val pdfFilename: String,
) {
    val valid: Boolean get() = HtmlAttachmentLink.isPath(path) && SHA256.matches(stubSha256) &&
        ReviewCardFeedback.validUuid4(documentId) && SHA256.matches(pdfSha256) && pdfSha256 != UNKNOWN_SHA256

    /** As intent extras between the live page process and Thoughts. */
    fun extras(): Map<String, String> = mapOf(
        EXTRA_PATH to path, EXTRA_STUB_SHA256 to stubSha256, EXTRA_DOCUMENT_ID to documentId,
        EXTRA_PDF_SHA256 to pdfSha256, EXTRA_PDF_FILENAME to pdfFilename,
    )

    companion object {
        const val EXTRA_PATH = "live_feedback_path"
        const val EXTRA_STUB_SHA256 = "live_feedback_stub_sha256"
        const val EXTRA_DOCUMENT_ID = "live_feedback_document_id"
        const val EXTRA_PDF_SHA256 = "live_feedback_pdf_sha256"
        const val EXTRA_PDF_FILENAME = "live_feedback_pdf_filename"
        private val SHA256 = Regex("[0-9a-f]{64}")
        private val UNKNOWN_SHA256 = "0".repeat(64)

        /** The page at [path] stored as [stubSha256], linked from [owner]'s PDF; null when feedback cannot be made for it. */
        fun of(path: String, stubSha256: String, owner: HtmlAttachmentCards.Owner?): LivePageFeedbackTarget? {
            owner ?: return null
            return LivePageFeedbackTarget(path, stubSha256.lowercase(), owner.documentId.lowercase(), owner.pdfSha256.lowercase(),
                owner.pdfFilename).takeIf { it.valid && owner.valid }
        }

        /** The target in a set of extras ([extras]); null when they hold none or not a valid one. */
        fun fromExtras(get: (String) -> String?): LivePageFeedbackTarget? {
            val target = LivePageFeedbackTarget(
                get(EXTRA_PATH) ?: return null, get(EXTRA_STUB_SHA256) ?: return null, get(EXTRA_DOCUMENT_ID) ?: return null,
                get(EXTRA_PDF_SHA256) ?: return null, get(EXTRA_PDF_FILENAME).orEmpty(),
            )
            return target.takeIf { it.valid }
        }
    }
}

/**
 * What the live page asks Thoughts to save (LivePageFeedbackActivity): the [action], the page
 * ([target]), the passage ([quote]), the name of the picture of the page ([captureName], in
 * [LivePageCaptures]), if one was made, and the load of the page it was marked on ([load],
 * html-live-pages.md §2.1), when one had finished. Only these strings cross from the live page process.
 */
data class LivePageFeedbackRequest(
    val action: LivePageFeedbackAction,
    val target: LivePageFeedbackTarget,
    val quote: LivePageQuote,
    val captureName: String?,
    val load: ReviewCardFeedback.LiveLoad? = null,
) {
    fun extras(): Map<String, String> = target.extras() + listOfNotNull(
        EXTRA_ACTION to action.name, EXTRA_EXACT to quote.exact, EXTRA_PREFIX to quote.prefix,
        EXTRA_SUFFIX to quote.suffix, EXTRA_HASH to quote.hash, captureName?.let { EXTRA_CAPTURE to it },
        load?.let { EXTRA_LIVE_ADDRESS to it.address }, load?.let { EXTRA_LOADED_AT to it.loadedAt },
    ).toMap()

    companion object {
        const val EXTRA_ACTION = "live_feedback_action"
        const val EXTRA_EXACT = "live_feedback_exact"
        const val EXTRA_PREFIX = "live_feedback_prefix"
        const val EXTRA_SUFFIX = "live_feedback_suffix"
        const val EXTRA_HASH = "live_feedback_hash"
        const val EXTRA_CAPTURE = "live_feedback_capture"
        const val EXTRA_LIVE_ADDRESS = "live_feedback_live_address"
        const val EXTRA_LOADED_AT = "live_feedback_loaded_at"

        /**
         * The request in a set of extras; null when one is missing or not valid. The quote is taken
         * as the live page made it, cut again to the record's limits; a load that is not valid is left
         * out ([LivePageFeedback.load]).
         */
        fun fromExtras(get: (String) -> String?): LivePageFeedbackRequest? {
            val action = LivePageFeedbackAction.entries.firstOrNull { it.name == get(EXTRA_ACTION) } ?: return null
            val target = LivePageFeedbackTarget.fromExtras(get) ?: return null
            val selection = LivePageSelection.of(get(EXTRA_EXACT) ?: return null, get(EXTRA_PREFIX).orEmpty(),
                get(EXTRA_SUFFIX).orEmpty(), get(EXTRA_HASH)) ?: return null
            return LivePageFeedbackRequest(action, target, selection.quote, get(EXTRA_CAPTURE)?.takeIf(LivePageCaptures::validName),
                LivePageFeedback.load(get(EXTRA_LIVE_ADDRESS), get(EXTRA_LOADED_AT)))
        }
    }
}

/**
 * The loads of the page a live page view shows (html-live-pages.md §2.1): each load (opening it,
 * Reload, a navigation of the page) is a version of the page, and its feedback belongs to it.
 * [loadedAt] is when the page shown last finished loading, null before the first load finished.
 *
 * WebView reports a load of a new document as [started] and then [finished]; a navigation within
 * the document (a fragment, `history.pushState`) only as finished, and it is no new load. A load
 * that is stopped ([stopped]: one that left the page's origin) is none either. Each load's time is
 * later than the one before, to the millisecond, so two loads are never the same version.
 */
class LivePageLoads {
    var loadedAt: Instant? = null
        private set
    private var loading = false

    /** A load of a new document of the page's origin began. */
    fun started() {
        loading = true
    }

    /** The load that began was stopped: it does not become the page shown. */
    fun stopped() {
        loading = false
    }

    /** A load finished at [now]; true when it was a new load of the page (then [loadedAt] is its time). */
    fun finished(now: Instant = Instant.now()): Boolean {
        if (!loading) return false
        loading = false
        val time = now.truncatedTo(ChronoUnit.MILLIS)
        val previous = loadedAt
        loadedAt = if (previous != null && !time.isAfter(previous)) previous.plusMillis(1) else time
        return true
    }
}

/**
 * Pictures of a live page on their way from the live page process to Thoughts: the live page writes
 * the JPEG it captured into its own folder of the app's cache (`live-page-captures/<uuid>.jpg`) and
 * names it in its request; Thoughts keeps it as a feedback picture ([keep]) or drops it, and deletes
 * the file. Files left behind are removed after an hour.
 */
object LivePageCaptures {
    const val DIRECTORY = "live-page-captures"
    /** A JPEG at most 2048 pixels on its longer side is far below it. */
    const val MAX_BYTES = 16L * 1024 * 1024
    private const val KEEP_MS = 60 * 60 * 1000L
    private val NAME = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\.jpg")

    fun directory(cacheDir: File): File = File(cacheDir, DIRECTORY)

    fun validName(name: String): Boolean = NAME.matches(name)

    /** A new file for a capture (older ones left behind are removed first). */
    fun newFile(cacheDir: File, now: Long = System.currentTimeMillis()): File {
        val folder = directory(cacheDir)
        prune(folder, now)
        folder.mkdirs()
        return File(folder, "${UUID.randomUUID()}.jpg")
    }

    /** The capture named [name] in [cacheDir], when there is one of a usable size. */
    fun named(cacheDir: File, name: String?): File? {
        if (name == null || !validName(name)) return null
        return File(directory(cacheDir), name).takeIf { it.isFile && it.length() in 1..MAX_BYTES }
    }

    /**
     * Writes [bitmap] (a copy of what a page shows) as a JPEG for Thoughts to keep or drop; its name.
     * The caller recycles the bitmap.
     */
    fun write(cacheDir: File, bitmap: android.graphics.Bitmap): String {
        val file = newFile(cacheDir)
        try {
            file.outputStream().use { output ->
                check(bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, FeedbackPictures.JPEG_QUALITY, output)) { "not compressed" }
            }
        } catch (error: Throwable) {
            file.delete()
            throw error
        }
        return file.name
    }

    /** Whether [bytes] start like a JPEG. */
    fun isJpeg(bytes: ByteArray): Boolean =
        bytes.size >= 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte()

    /**
     * Keeps the JPEG [bytes] of [width] × [height] pixels (as decoded) as a feedback picture
     * ([FeedbackPictures]): at most [FeedbackPictures.MAX_SIDE] pixels on each side.
     */
    fun keep(bytes: ByteArray, width: Int, height: Int): DocumentFeedback.Picture {
        require(isJpeg(bytes)) { "The picture of the page is not a JPEG." }
        require(width in 1..FeedbackPictures.MAX_SIDE && height in 1..FeedbackPictures.MAX_SIDE) { "The picture of the page is too large." }
        return DocumentFeedback.Picture(FeedbackPictures.put(bytes), DocumentFeedback.MEDIA_JPEG, width, height)
    }

    private fun prune(folder: File, now: Long) {
        folder.listFiles()?.forEach { file -> if (now - file.lastModified() > KEEP_MS) file.delete() }
    }
}
