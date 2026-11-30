// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.data.html

import com.gitlab.mudlej.MjPdfReader.data.review.DocumentFeedback
import com.gitlab.mudlej.MjPdfReader.data.review.FeedbackPictures
import com.gitlab.mudlej.MjPdfReader.data.review.ReviewCardFeedback
import com.gitlab.mudlej.MjPdfReader.data.review.ReviewCardFeedback.Kind
import com.gitlab.mudlej.MjPdfReader.data.review.ReviewCardFeedback.Polarity
import com.gitlab.mudlej.MjPdfReader.data.sync.documentFeedbackOutboxPlan
import com.gitlab.mudlej.MjPdfReader.ui.reader.agentTextFeedbackSection
import com.gitlab.mudlej.MjPdfReader.ui.reader.documentHistory
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
 * thoughts-server protocol/html-live-pages.md §2.1 on Android: the selection script's answer is read
 * and cut to the record's limits, and the record is document-feedback.md §8 feedback in an HTML
 * attachment (the page's path and the stored stub's SHA-256, the quote, `page_state.hash`), with one
 * picture of the page when the server takes pictures (§12).
 */
class LivePageFeedbackTest {
    private lateinit var directory: File
    private val previousFile = DocumentFeedback.file
    private val previousPictures = FeedbackPictures.directory
    private val documentId = "c1e62ecc-2dfb-4259-97cc-e319b1186848"
    private val pdfSha = "f4c8827551095a63ce58c6b1e2c5946014b7b3f62d0f96a780a2931f601a561e"
    private val stubSha = "ab12".repeat(16)
    private val path = "docs-course/tex/support/html/training.html"
    private val owner = HtmlAttachmentCards.Owner(documentId, "course-notes.pdf", pdfSha)
    private val target = LivePageFeedbackTarget(path, stubSha, documentId, pdfSha, "course-notes.pdf")
    private val now = Instant.parse("2026-11-23T10:15:30.123Z")

    @Before fun setUp() {
        directory = Files.createTempDirectory("live-page-feedback").toFile()
        DocumentFeedback.file = { File(directory, "document-feedback.json") }
        FeedbackPictures.directory = { File(directory, "pictures") }
    }

    @After fun tearDown() {
        DocumentFeedback.file = previousFile
        FeedbackPictures.directory = previousPictures
        directory.deleteRecursively()
    }

    /** The script's answer as `evaluateJavascript` hands it over: the JSON of the object it returned. */
    private fun answer(text: Any?, before: Any? = "", after: Any? = "", hash: Any? = "") = JsonObject().apply {
        fun put(name: String, value: Any?) = when (value) {
            null -> Unit
            is String -> addProperty(name, value)
            is Number -> addProperty(name, value)
            is Boolean -> addProperty(name, value)
            else -> add(name, JsonParser.parseString(value.toString()))
        }
        put("text", text); put("before", before); put("after", after); put("hash", hash)
    }.toString()

    // ---- The selection script and its answer -----------------------------------------------------

    @Test fun theScriptsAnswerBecomesTheQuoteWithItsContextAndPageState() {
        val selection = LivePageSelection.parse(answer("Validation loss", "Epoch 12 of 40.\n  ", " flattens after the warm-up", "#curves"))!!
        assertEquals("Validation loss", selection.text)
        assertEquals(LivePageQuote("Validation loss", "Epoch 12 of 40. ", " flattens after the warm-up", "#curves"), selection.quote)
    }

    @Test fun whitespaceIsCollapsedAndTheSelectionsOwnEdgesGoToItsContext() {
        val selection = LivePageSelection.parse(answer("\n  loss\tcurve   ", "the", "of\n\nrun 7"))!!
        // Copy copies what was selected; the quote collapses whitespace as the HTML viewer's text index does.
        assertEquals("\n  loss\tcurve   ", selection.text)
        assertEquals("loss curve", selection.quote.exact)
        assertEquals("the ", selection.quote.prefix)
        assertEquals(" of run 7", selection.quote.suffix)
        // Control characters are not text.
        assertEquals("ab", LivePageSelection.parse(answer("a\u0000b"))!!.quote.exact)
    }

    @Test fun theContextIsAtMost32CharactersOnEachSideAndNeverSplitsACharacter() {
        val before = "x".repeat(300) + "Before: " + "😀".repeat(30)
        val after = "😀".repeat(40) + " after"
        val quote = LivePageSelection.parse(answer("the passage", before, after))!!.quote
        assertEquals(LivePageFeedback.CONTEXT_LENGTH, quote.prefix.codePointCount(0, quote.prefix.length))
        assertEquals(LivePageFeedback.CONTEXT_LENGTH, quote.suffix.codePointCount(0, quote.suffix.length))
        assertEquals(": " + "😀".repeat(30), quote.prefix)
        assertEquals("😀".repeat(32), quote.suffix)
        assertFalse(Character.isLowSurrogate(quote.prefix.first()))
        assertFalse(Character.isHighSurrogate(quote.suffix.last()))
        // A short context stays as it is, without a leading space before or a trailing one after.
        val short = LivePageSelection.parse(answer("x", "  a ", " b  "))!!.quote
        assertEquals("a ", short.prefix)
        assertEquals(" b", short.suffix)
    }

    @Test fun aLongSelectionKeepsItsFirst4000CharactersAndTheRestLeadsTheSuffix() {
        val selected = "a".repeat(3999) + " " + "b".repeat(100)
        val quote = LivePageSelection.parse(answer(selected, "", " then"))!!.quote
        assertEquals("a".repeat(3999), quote.exact)
        assertEquals(" " + "b".repeat(31), quote.suffix)
        // Never half of a surrogate pair at the cut.
        val emoji = LivePageSelection.parse(answer("a".repeat(3999) + "😀" + "tail"))!!.quote
        assertEquals("a".repeat(3999), emoji.exact)
        assertEquals("😀tail", emoji.suffix)
        assertTrue(ReviewCardFeedback.anchorProblem(LivePageFeedback.anchor(target, quote)) == null)
    }

    @Test fun thePageStateIsTheHashWhenItCanBeStoredElseNone() {
        fun hash(value: Any?) = LivePageSelection.parse(answer("text", hash = value))!!.quote.hash
        assertEquals("#run=7&tab=loss", hash("#run=7&tab=loss"))
        assertEquals("", hash(""))
        assertEquals("", hash("#"))
        assertEquals("", hash(null))
        assertEquals("", hash("run=7"))
        assertEquals("", hash("#a\u0001b"))
        assertEquals("", hash("#" + "x".repeat(512)))
        assertEquals("#" + "x".repeat(511), hash("#" + "x".repeat(511)))
        assertEquals("", hash(7))
    }

    @Test fun anAnswerWithoutASelectionOrNotOfTheScriptsShapeIsNone() {
        for (raw in listOf(null, "", "null", "\"text\"", "[1,2]", "42", "{", "{}", answer(null), answer(17), answer("   \n\t"),
            answer(JsonObject().apply { addProperty("x", 1) }))) {
            assertNull(raw, LivePageSelection.parse(raw))
        }
        // Context of another type is no context, not a reason to drop the selection.
        assertEquals(LivePageQuote("loss", "", "", ""), LivePageSelection.parse(answer("loss", 3, true, JsonArray()))!!.quote)
    }

    @Test fun theScriptIsSelfContainedAndOnlyReads() {
        val script = LivePageFeedback.SELECTION_SCRIPT
        // One expression the app evaluates: a function called at once, whose value is the answer.
        assertTrue(script.startsWith("(function () {"))
        assertTrue(script.endsWith("})()"))
        assertTrue(script.contains("window.getSelection()"))
        assertTrue(script.contains("location.hash"))
        assertTrue(script.contains("var CONTEXT = ${LivePageFeedback.RAW_CONTEXT},"))
        assertTrue(script.contains("text.slice(0, ${LivePageFeedback.MAX_TEXT})"))
        // Nothing the page could use: no globals, listeners, messages, DOM or storage writes, network or navigation.
        for (forbidden in listOf("window.thoughts", "window[", "globalThis", "addEventListener", "postMessage", "dispatchEvent",
            "appendChild", "insertBefore", "setAttribute", "innerHTML", "outerHTML", "textContent =", "document.write",
            "createElement", "localStorage", "sessionStorage", "indexedDB", "document.cookie", "fetch(", "XMLHttpRequest",
            "sendBeacon", "WebSocket", "location.href", "location.assign", "location.replace", "location.hash =",
            "removeAllRanges", "addRange", "collapse(", "modify(", "eval(", "Function(", "$", "\\u")) {
            assertFalse(forbidden, script.contains(forbidden))
        }
    }

    // ---- The toolbar ------------------------------------------------------------------------------

    @Test fun theReadersItemsReplaceTheToolbarOfASelectionOfThePagesText() {
        val cut = 1; val copy = 2; val paste = 3; val share = 4; val selectAll = 5
        val edit = setOf(cut, paste)
        val titles = setOf("Cut", "Paste")
        // Text of the page: Copy, Share, Select all, Web search.
        assertFalse(LivePageFeedback.keepsPlatformMenu(listOf(copy to "Copy", share to "Share", selectAll to "Select all",
            0x7f000001 to "Web search"), edit, titles))
        // An editable field, or the insertion point's Paste, keeps the WebView's own toolbar.
        assertTrue(LivePageFeedback.keepsPlatformMenu(listOf(cut to "Cut", copy to "Copy", paste to "Paste"), edit, titles))
        assertTrue(LivePageFeedback.keepsPlatformMenu(listOf(paste to "Paste", selectAll to "Select all"), edit, titles))
        // Known by its title when the WebView uses ids of its own.
        assertTrue(LivePageFeedback.keepsPlatformMenu(listOf(0x7f000002 to " paste ", 0x7f000003 to "Select all"), edit, titles))
        assertFalse(LivePageFeedback.keepsPlatformMenu(listOf(0x7f000003 to null), edit, titles))
        // Nothing to replace.
        assertTrue(LivePageFeedback.keepsPlatformMenu(emptyList(), edit, titles))
    }

    // ---- The page and its document ------------------------------------------------------------------

    @Test fun aLivePageOpenedFromADocumentsLinkHasItsTarget() {
        assertEquals(target, LivePageFeedbackTarget.of(path, stubSha.uppercase(), owner.copy(documentId = documentId.uppercase())))
        // No document, or one that cannot own feedback: the WebView's own toolbar.
        assertNull(LivePageFeedbackTarget.of(path, stubSha, null))
        assertNull(LivePageFeedbackTarget.of(path, stubSha, owner.copy(documentId = "")))
        assertNull(LivePageFeedbackTarget.of(path, stubSha, owner.copy(pdfSha256 = "0".repeat(64))))
        assertNull(LivePageFeedbackTarget.of(path, stubSha, owner.copy(pdfFilename = "../notes.pdf")))
        assertNull(LivePageFeedbackTarget.of("docs-course/tex/support/html/training.png", stubSha, owner))
        assertNull(LivePageFeedbackTarget.of(path, "ab12", owner))
        // Through intent extras and back.
        val extras = target.extras()
        assertEquals(target, LivePageFeedbackTarget.fromExtras(extras::get))
        assertNull(LivePageFeedbackTarget.fromExtras((extras - LivePageFeedbackTarget.EXTRA_STUB_SHA256)::get))
        assertNull(LivePageFeedbackTarget.fromExtras((extras + (LivePageFeedbackTarget.EXTRA_DOCUMENT_ID to "nope"))::get))
        assertNull(LivePageFeedbackTarget.fromExtras(emptyMap<String, String>()::get))
    }

    @Test fun theRequestCrossesToThoughtsAsStringsAndIsCheckedAgainThere() {
        val name = "0b5c4c4e-7a8e-4d7b-9a51-1f1f2f3f4f5f.jpg"
        val request = LivePageFeedbackRequest(LivePageFeedbackAction.COMMENT, target,
            LivePageQuote("Validation loss", "Epoch 12 ", " flattens", "#curves"), name)
        assertEquals(request, LivePageFeedbackRequest.fromExtras(request.extras()::get))
        // Every kind of the menu: Feedback, Question…, Comment… (and Like, Dislike from code).
        for (action in LivePageFeedbackAction.entries) {
            assertEquals(action, LivePageFeedbackRequest.fromExtras(request.copy(action = action).extras()::get)!!.action)
        }
        assertEquals(listOf("LIKE", "DISLIKE", "FEEDBACK", "QUESTION", "COMMENT"), LivePageFeedbackAction.entries.map { it.name })
        assertEquals(request.copy(captureName = null), LivePageFeedbackRequest.fromExtras((request.extras() - LivePageFeedbackRequest.EXTRA_CAPTURE)::get))
        // A capture is only ever a file of the captures folder.
        for (bad in listOf("../document-feedback.json", "/data/x.jpg", "0B5C4C4E-7A8E-4D7B-9A51-1F1F2F3F4F5F.jpg", "$name.png")) {
            assertNull(LivePageFeedbackRequest.fromExtras((request.extras() + (LivePageFeedbackRequest.EXTRA_CAPTURE to bad))::get)!!.captureName)
        }
        // Cut to the record's limits whatever it carries.
        val long = LivePageFeedbackRequest.fromExtras((request.extras() + (LivePageFeedbackRequest.EXTRA_PREFIX to "p".repeat(300)) +
            (LivePageFeedbackRequest.EXTRA_HASH to "no-hash"))::get)!!
        assertEquals("p".repeat(32), long.quote.prefix)
        assertEquals("", long.quote.hash)
        assertNull(LivePageFeedbackRequest.fromExtras((request.extras() + (LivePageFeedbackRequest.EXTRA_ACTION to "DELETE"))::get))
        assertNull(LivePageFeedbackRequest.fromExtras((request.extras() + (LivePageFeedbackRequest.EXTRA_EXACT to " "))::get))
        assertNull(LivePageFeedbackRequest.fromExtras((request.extras() - LivePageFeedbackTarget.EXTRA_PATH)::get))
    }

    // ---- The record -----------------------------------------------------------------------------

    private val quote = LivePageQuote("Validation loss", "Epoch 12 of 40. ", " flattens after the warm-up", "#curves")
    private val picture = DocumentFeedback.Picture("d".repeat(64), DocumentFeedback.MEDIA_JPEG, 1080, 2048)

    @Test fun aLikeIsDocumentFeedbackInAnHtmlAttachmentWithThePageTheStubAndThePageState() {
        val saved = LivePageFeedback.create(target, quote, Polarity.POSITIVE, null, "", emptyList(), "android-cph2719", now = now)
        val payload = saved.payload
        assertEquals("html_attachment", payload.get("view").asString)
        assertEquals("positive", payload.get("polarity").asString)
        assertFalse(payload.has("kind"))
        assertFalse(payload.has("card_id"))
        val anchor = payload.getAsJsonObject("anchor")
        assertEquals(JsonParser.parseString("""{"exact":"Validation loss","prefix":"Epoch 12 of 40. ","suffix":" flattens after the warm-up"}"""),
            anchor.get("quote"))
        assertEquals(JsonParser.parseString("""{"path":"$path","sha256":"$stubSha"}"""), anchor.get("html_attachment"))
        assertEquals(JsonParser.parseString("""{"hash":"#curves"}"""), anchor.get("page_state"))
        // The document and the PDF that linked the page; no area on it.
        assertEquals(JsonParser.parseString("""{"document_id":"$documentId","pdf_sha256":"$pdfSha","regions":[]}"""), anchor.get("pdf"))
        assertEquals("2026-11-23T10:15:30.123Z", payload.get("created_at").asString)
        assertEquals("android-cph2719", payload.get("origin_id").asString)
        // Kept and read back as it was made, and pending for Sync.
        assertEquals(saved, DocumentFeedback.find(saved.id))
        assertTrue(saved.isInHtmlAttachment)
        assertEquals(path, saved.htmlAttachmentPath)
        assertEquals(stubSha, saved.htmlAttachmentSha256)
        assertEquals("#curves", saved.pageHash)
        assertEquals(listOf(saved.id), DocumentFeedback.pendingUploads().map { it.entityId })
        assertEquals(listOf(saved), DocumentFeedback.forDocument(documentId))
    }

    @Test fun aCommentAndAQuestionAreNeutralWithTheirKindAndText() {
        val comment = LivePageFeedback.create(target, quote, Polarity.NEUTRAL, Kind.OTHER, "  Why does it flatten?  ", emptyList(), "o", now = now)
        assertEquals("neutral", comment.payload.get("polarity").asString)
        assertEquals("other", comment.payload.get("kind").asString)
        assertEquals("Why does it flatten?", comment.comment)
        val question = LivePageFeedback.create(target, quote.copy(hash = ""), Polarity.NEUTRAL, Kind.QUESTION, "Which run?", emptyList(), "o", now = now)
        assertEquals("question", question.payload.get("kind").asString)
        assertEquals("", question.pageHash)
        assertEquals(JsonParser.parseString("""{"hash":""}"""), question.payload.getAsJsonObject("anchor").get("page_state"))
    }

    @Test fun thePictureOfThePageGoesWithTheRecordOnlyWhenTheServerTakesPictures() {
        assertEquals(listOf(picture), LivePageFeedback.pictures(serverTakesPictures = true, capture = picture))
        assertEquals(emptyList<DocumentFeedback.Picture>(), LivePageFeedback.pictures(serverTakesPictures = false, capture = picture))
        assertEquals(emptyList<DocumentFeedback.Picture>(), LivePageFeedback.pictures(serverTakesPictures = true, capture = null))
        val with = LivePageFeedback.create(target, quote, Polarity.NEGATIVE, null, "", LivePageFeedback.pictures(true, picture), "o", now = now)
        assertEquals(JsonParser.parseString("""[{"object_sha256":"${"d".repeat(64)}","media_type":"image/jpeg","width":1080,"height":2048}]"""),
            with.payload.get("pictures"))
        assertEquals(listOf(picture), DocumentFeedback.find(with.id)!!.pictures)
        val without = LivePageFeedback.create(target, quote, Polarity.NEGATIVE, null, "", LivePageFeedback.pictures(false, picture), "o", now = now)
        assertFalse(without.payload.has("pictures"))
        // Sync: both wait for document_feedback_html_attachment_v1; the one with a picture also for pictures.
        val pending = DocumentFeedback.pendingUploads()
        fun sent(vararg capabilities: String) = documentFeedbackOutboxPlan(listOf(DocumentFeedback.CAPABILITY) + capabilities,
            false, pending, emptyList()).uploads.map { it.entityId }.toSet()
        assertEquals(emptySet<String>(), sent(DocumentFeedback.PICTURES_CAPABILITY, DocumentFeedback.KINDS_CAPABILITY))
        assertEquals(setOf(without.id), sent(DocumentFeedback.HTML_ATTACHMENT_CAPABILITY))
        assertEquals(setOf(with.id, without.id), sent(DocumentFeedback.HTML_ATTACHMENT_CAPABILITY, DocumentFeedback.PICTURES_CAPABILITY))
    }

    @Test fun feedbackCannotBeMadeForAPageWithoutADocumentOrWithAnAreaOnThePdf() {
        assertThrows(IllegalArgumentException::class.java) {
            LivePageFeedback.create(target.copy(documentId = "not-a-uuid"), quote, Polarity.POSITIVE, null, "", emptyList(), "o")
        }
        val anchor = LivePageFeedback.anchor(target, quote)
        val place = anchor.htmlAttachment!!
        assertNull(DocumentFeedback.anchorProblem(anchor))
        assertNotNull(DocumentFeedback.anchorProblem(anchor.copy(regions = listOf(ReviewCardFeedback.Region(1, 0.1, 0.1, 0.2, 0.2)))))
        assertNotNull(DocumentFeedback.anchorProblem(anchor.copy(htmlAttachment = place.copy(sha256 = "x"))))
        assertNotNull(DocumentFeedback.anchorProblem(anchor.copy(htmlAttachment = place.copy(path = ""))))
        assertNotNull(DocumentFeedback.anchorProblem(anchor.copy(htmlAttachment = place.copy(hash = "curves"))))
        // Card feedback is never made in an HTML page.
        assertThrows(IllegalArgumentException::class.java) {
            ReviewCardFeedback.create("card-1", Polarity.POSITIVE, "", anchor, "o")
        }
        assertEquals(emptyList<ReviewCardFeedback.Feedback>(), DocumentFeedback.all())
    }

    @Test fun theRecordIsListedInHistoryAndForAgentsAndNeverDrawnOnThePdf() {
        val saved = LivePageFeedback.create(target, quote, Polarity.NEGATIVE, null, "Too noisy", emptyList(), "o", now = now)
        assertFalse(DocumentFeedback.shownOn(saved, pdfSha))
        assertFalse(DocumentFeedback.offeredAsEarlier(saved, pdfSha))
        assertFalse(DocumentFeedback.offeredAsEarlier(saved, "a".repeat(64)))
        val history = documentHistory(pdfSha, listOf(saved), emptyList())
        assertEquals(listOf("Disliked · training.html" to "Too noisy"), history.single().comments.map { it.label to it.text })
        assertNull(history.single().comments.single().page)
        // Opening the row brings the page back (a live page loads its address), not the PDF.
        assertEquals(path, history.single().comments.single().htmlPage)
        assertNull(history.single().comments.single().region)
        assertTrue(agentTextFeedbackSection(listOf(saved), pdfSha).contains(
            "- Disliked (in the HTML page $path): \"Validation loss\" — Too noisy\n"))
    }

    @Test fun feedbackStarredInTheEditorIsSavedStarredAndHistoryMarksIt() {
        val like = LivePageFeedback.create(target, quote, Polarity.POSITIVE, null, "", emptyList(), "o", now = now)
        assertFalse(like.payload.has("starred"))
        val starred = LivePageFeedback.create(target, quote, Polarity.NEUTRAL, Kind.QUESTION, "Which run?", emptyList(), "o",
            now = now.plusSeconds(1), starred = true)
        assertTrue(starred.starred)
        assertEquals("html_attachment", starred.payload.get("view").asString)
        assertTrue(DocumentFeedback.find(starred.id)!!.starred)
        // A comment is never starred.
        assertThrows(IllegalArgumentException::class.java) {
            LivePageFeedback.create(target, quote, Polarity.NEUTRAL, Kind.OTHER, "Why?", emptyList(), "o", now = now, starred = true)
        }
        // History puts a star before the starred one only.
        val comments = documentHistory(pdfSha, listOf(like, starred), emptyList()).single().comments
        assertEquals(listOf(false, true), comments.map { it.starred })
        // Starred later, as any feedback can be.
        assertTrue(DocumentFeedback.setStarred(like.id, true, "o")!!.starred)
    }

    // ---- A load is a version (html-live-pages.md §2.1) ----------------------------------------------

    private val address = LivePageAddress.parse("http://server:18770/runs?tab=loss")!!
    private val firstLoad = LivePageFeedback.load(address, Instant.parse("2026-11-23T10:15:01.250Z"))
    private val reload = LivePageFeedback.load(address, Instant.parse("2026-11-23T10:20:44.007Z"))
    private fun shown(load: ReviewCardFeedback.LiveLoad?) = DocumentFeedback.pageVersion(stubSha, load?.loadedAt)

    @Test fun theRecordCarriesTheLoadOfTheLivePageItWasGivenOn() {
        val saved = LivePageFeedback.create(target, quote, Polarity.POSITIVE, null, "", emptyList(), "o", now = now, load = firstLoad)
        assertEquals(JsonParser.parseString("""{"address":"http://server:18770/runs?tab=loss","loaded_at":"2026-11-23T10:15:01.250Z"}"""),
            saved.payload.getAsJsonObject("anchor").get("live"))
        // The rest of the anchor is as before.
        assertEquals(JsonParser.parseString("""{"path":"$path","sha256":"$stubSha"}"""), saved.payload.getAsJsonObject("anchor").get("html_attachment"))
        assertEquals("http://server:18770/runs?tab=loss", saved.liveAddress)
        assertEquals("2026-11-23T10:15:01.250Z", saved.liveLoadedAt)
        // Kept as made: read back from storage and through the record rules.
        assertEquals(saved, DocumentFeedback.find(saved.id))
        assertEquals(saved, DocumentFeedback.parse(saved.payload))
        // An edit keeps the anchor, its load included.
        val edited = DocumentFeedback.edit(saved.id, Polarity.NEGATIVE, "Too noisy", "o")!!
        assertEquals("2026-11-23T10:15:01.250Z", edited.liveLoadedAt)
        // Without a finished load the record goes without one, as before.
        val without = LivePageFeedback.create(target, quote, Polarity.POSITIVE, null, "", emptyList(), "o", now = now)
        assertFalse(without.payload.getAsJsonObject("anchor").has("live"))
        assertNull(without.liveLoadedAt)
    }

    @Test fun theLoadIsRfc3339UtcWithMillisecondsAndAValidAddress() {
        assertEquals(ReviewCardFeedback.LiveLoad("http://server:18770/runs?tab=loss", "2026-11-23T10:15:01.250Z"), firstLoad)
        assertEquals("2026-11-23T10:15:01.000Z", LivePageFeedback.load(address, Instant.parse("2026-11-23T10:15:01Z")).loadedAt)
        assertEquals("2026-11-23T10:15:01.123Z", LivePageFeedback.load(address, Instant.parse("2026-11-23T10:15:01.123456789Z")).loadedAt)
        // What crosses from the live page process is checked again and written the same way.
        assertEquals(firstLoad, LivePageFeedback.load(address.url, "2026-11-23T10:15:01.250Z"))
        assertEquals("2026-11-23T10:15:01.000Z", LivePageFeedback.load(address.url, "2026-11-23T10:15:01Z")!!.loadedAt)
        for ((page, time) in listOf(null to firstLoad.loadedAt, address.url to null, "file:///sdcard/x.html" to firstLoad.loadedAt,
            "http://user:secret@server/" to firstLoad.loadedAt, address.url to "yesterday", address.url to "2026-11-23 10:15:01")) {
            assertNull("$page $time", LivePageFeedback.load(page, time))
        }
        // The server is never sent a load it would not take.
        val anchor = LivePageFeedback.anchor(target, quote, firstLoad)
        assertNull(DocumentFeedback.anchorProblem(anchor))
        fun withLoad(load: ReviewCardFeedback.LiveLoad) = anchor.copy(htmlAttachment = anchor.htmlAttachment!!.copy(live = load))
        assertNotNull(DocumentFeedback.anchorProblem(withLoad(firstLoad.copy(loadedAt = "2026-11-23T10:15:01Z"))))
        assertNotNull(DocumentFeedback.anchorProblem(withLoad(firstLoad.copy(loadedAt = "2026-11-23T25:15:01.250Z"))))
        assertNotNull(DocumentFeedback.anchorProblem(withLoad(firstLoad.copy(address = ""))))
        assertNotNull(DocumentFeedback.anchorProblem(withLoad(firstLoad.copy(address = "javascript:alert(1)"))))
        assertNotNull(DocumentFeedback.anchorProblem(withLoad(firstLoad.copy(address = "http://server/a b"))))
    }

    @Test fun theLoadCrossesWithTheRequestAndOneThatIsNotValidIsLeftOut() {
        val request = LivePageFeedbackRequest(LivePageFeedbackAction.LIKE, target, quote, null, firstLoad)
        assertEquals(firstLoad.address, request.extras()[LivePageFeedbackRequest.EXTRA_LIVE_ADDRESS])
        assertEquals(firstLoad.loadedAt, request.extras()[LivePageFeedbackRequest.EXTRA_LOADED_AT])
        assertEquals(request, LivePageFeedbackRequest.fromExtras(request.extras()::get))
        assertNull(LivePageFeedbackRequest(LivePageFeedbackAction.LIKE, target, quote, null).extras()[LivePageFeedbackRequest.EXTRA_LOADED_AT])
        // The feedback is still saved, without a load.
        for (bad in listOf(LivePageFeedbackRequest.EXTRA_LOADED_AT to "soon", LivePageFeedbackRequest.EXTRA_LIVE_ADDRESS to "ftp://server/")) {
            assertEquals(request.copy(load = null), LivePageFeedbackRequest.fromExtras((request.extras() + bad)::get))
        }
        assertEquals(request.copy(load = null), LivePageFeedbackRequest.fromExtras((request.extras() - LivePageFeedbackRequest.EXTRA_LOADED_AT)::get))
    }

    @Test fun eachLoadOfANewDocumentIsANewVersionAndANavigationWithinItIsNot() {
        val loads = LivePageLoads()
        assertNull(loads.loadedAt)
        // Opening the page.
        loads.started()
        assertTrue(loads.finished(Instant.parse("2026-11-23T10:15:01.250999Z")))
        assertEquals(Instant.parse("2026-11-23T10:15:01.250Z"), loads.loadedAt)
        // A fragment or history.pushState: WebView reports a finish without a start.
        assertFalse(loads.finished(Instant.parse("2026-11-23T10:16:00Z")))
        assertEquals(Instant.parse("2026-11-23T10:15:01.250Z"), loads.loadedAt)
        // A load that left the page's origin was stopped: the page shown is still the last load.
        loads.started(); loads.stopped()
        assertFalse(loads.finished(Instant.parse("2026-11-23T10:17:00Z")))
        assertEquals(Instant.parse("2026-11-23T10:15:01.250Z"), loads.loadedAt)
        // Reload.
        loads.started()
        assertTrue(loads.finished(Instant.parse("2026-11-23T10:20:44.007Z")))
        assertEquals(Instant.parse("2026-11-23T10:20:44.007Z"), loads.loadedAt)
        // Two loads are never the same version, even within a millisecond or with the clock set back.
        loads.started(); loads.finished(Instant.parse("2026-11-23T10:20:44.007Z"))
        assertEquals(Instant.parse("2026-11-23T10:20:44.008Z"), loads.loadedAt)
        loads.started(); loads.finished(Instant.parse("2026-11-23T09:00:00Z"))
        assertEquals(Instant.parse("2026-11-23T10:20:44.009Z"), loads.loadedAt)
    }

    @Test fun feedbackShowsOnTheLoadItWasGivenOnAndAfterANewLoadIsFromAnEarlierVersion() {
        fun make(kind: Kind?, polarity: Polarity = if (kind == null) Polarity.POSITIVE else Polarity.NEUTRAL) =
            LivePageFeedback.create(target, quote, polarity, kind, if (kind == null) "" else "Which run?", emptyList(), "o", now = now, load = firstLoad)
        val like = make(null)
        val dislike = make(null, Polarity.NEGATIVE)
        val question = make(Kind.QUESTION)
        val comment = make(Kind.OTHER)
        assertEquals("$stubSha#load=2026-11-23T10:15:01.250Z", DocumentFeedback.pageVersion(like))
        // The same load shown: all of it.
        for (record in listOf(like, dislike, question, comment)) assertTrue(DocumentFeedback.shownOnPage(record, shown(firstLoad)))
        // After a Reload: likes, dislikes and questions are from an earlier version; a comment follows its text.
        assertFalse(DocumentFeedback.shownOnPage(like, shown(reload)))
        assertFalse(DocumentFeedback.shownOnPage(dislike, shown(reload)))
        assertFalse(DocumentFeedback.shownOnPage(question, shown(reload)))
        assertTrue(DocumentFeedback.shownOnPage(comment, shown(reload)))
        // Until it is resolved; a resolved question is not shown either.
        val resolved = DocumentFeedback.resolve(comment.id, true, "o")!!
        assertFalse(DocumentFeedback.shownOnPage(resolved, shown(reload)))
        assertFalse(DocumentFeedback.shownOnPage(DocumentFeedback.resolve(question.id, true, "o")!!, shown(firstLoad)))
        // Another stub (the page's address changed) is another version too.
        assertFalse(DocumentFeedback.shownOnPage(like, DocumentFeedback.pageVersion("cd34".repeat(16), firstLoad.loadedAt)))
        assertTrue(DocumentFeedback.shownOnPage(like, DocumentFeedback.pageVersion(stubSha.uppercase(), firstLoad.loadedAt)))
        // In the reader no load is shown: what was given on a load is from an earlier version, an open comment is not.
        assertTrue(DocumentFeedback.fromEarlierLoad(like))
        assertTrue(DocumentFeedback.fromEarlierLoad(dislike))
        assertTrue(DocumentFeedback.fromEarlierLoad(question))
        assertFalse(DocumentFeedback.fromEarlierLoad(comment))
        assertTrue(DocumentFeedback.fromEarlierLoad(resolved))
    }

    @Test fun feedbackWithoutALoadIsAsBeforeUntilALoadIsShownAndEmbeddedPagesAreUnchanged() {
        // On a live page before loads were recorded, or in an embedded page: the page's SHA-256 is its version.
        val old = LivePageFeedback.create(target, quote, Polarity.POSITIVE, null, "", emptyList(), "o", now = now)
        assertEquals(stubSha, DocumentFeedback.pageVersion(old))
        assertTrue(DocumentFeedback.shownOnPage(old))
        assertTrue(DocumentFeedback.shownOnPage(old, DocumentFeedback.pageVersion(stubSha, null)))
        assertFalse(DocumentFeedback.fromEarlierLoad(old))
        // Once a load of the live page is shown, it is from an earlier version.
        assertFalse(DocumentFeedback.shownOnPage(old, shown(firstLoad)))
        // An embedded page's feedback, made on the Mac: its version is the page's SHA-256, as before.
        val embeddedSha = "ef56".repeat(16)
        val embedded = DocumentFeedback.parse(old.payload.deepCopy().apply {
            addProperty("feedback_id", "4b1f5e0e-8f7c-4d7b-9a51-1f1f2f3f4f50")
            getAsJsonObject("anchor").getAsJsonObject("html_attachment").addProperty("sha256", embeddedSha)
        })!!
        assertEquals(embeddedSha, DocumentFeedback.pageVersion(embedded))
        assertTrue(DocumentFeedback.shownOnPage(embedded, DocumentFeedback.pageVersion(embeddedSha, null)))
        assertFalse(DocumentFeedback.shownOnPage(embedded, DocumentFeedback.pageVersion("0".repeat(64), null)))
        assertFalse(DocumentFeedback.fromEarlierLoad(embedded))
        // Listed in History under its PDF version and given to agents as before.
        val history = documentHistory(pdfSha, listOf(old, embedded), emptyList())
        assertEquals(listOf(pdfSha), history.map { it.sha256 })
        assertEquals(2, history.single().comments.size)
        assertEquals(2, agentTextFeedbackSection(listOf(old, embedded), pdfSha).lines().count { it.startsWith("- Liked (in the HTML page") })
        // Feedback on the PDF is never feedback of a page.
        val onPdf = DocumentFeedback.create(Polarity.POSITIVE, "", ReviewCardFeedback.NewAnchor("Validation loss", "", "", documentId, pdfSha,
            listOf(ReviewCardFeedback.Region(1, 0.1, 0.1, 0.5, 0.2))), "o", now)
        assertNull(DocumentFeedback.pageVersion(onPdf))
        assertFalse(DocumentFeedback.shownOnPage(onPdf, shown(firstLoad)))
        assertFalse(DocumentFeedback.fromEarlierLoad(onPdf))
    }

    @Test fun historyListsAnEarlierLoadAsAVersionOfItsOwnAndCopyForAgentLeavesItOut() {
        val like = LivePageFeedback.create(target, quote, Polarity.POSITIVE, null, "", emptyList(), "o", now = now, load = firstLoad)
        val question = LivePageFeedback.create(target, quote, Polarity.NEUTRAL, Kind.QUESTION, "Which run?", emptyList(), "o",
            now = now.plusSeconds(1), load = firstLoad)
        val comment = LivePageFeedback.create(target, quote, Polarity.NEUTRAL, Kind.OTHER, "Label the axes", emptyList(), "o",
            now = now.plusSeconds(2), load = firstLoad)
        val later = LivePageFeedback.create(target, quote.copy(exact = "Train loss"), Polarity.NEGATIVE, null, "", emptyList(), "o",
            now = now.plusSeconds(400), load = reload)
        val old = LivePageFeedback.create(target, quote.copy(exact = "Old"), Polarity.POSITIVE, null, "", emptyList(), "o", now = now.minusSeconds(60))
        val history = documentHistory(pdfSha, listOf(like, question, comment, later, old), emptyList())
        // The current PDF keeps the open comment (it follows its text) and the feedback without a load;
        // each load is an earlier version of the page, newest first, with what was given on it.
        assertEquals(listOf(pdfSha, shown(reload), shown(firstLoad)), history.map { it.sha256 })
        assertEquals(listOf(true, false, false), history.map { it.current })
        assertEquals(listOf(null, path, path), history.map { it.livePage })
        assertEquals(listOf("Liked · training.html", "Comment · training.html"), history[0].comments.map { it.label })
        assertEquals(listOf("Disliked · training.html"), history[1].comments.map { it.label })
        assertEquals(listOf("Liked · training.html", "Question · training.html"), history[2].comments.map { it.label })
        assertEquals(Instant.parse("2026-11-23T10:15:01.250Z"), history[2].firstAt)
        assertEquals(Instant.parse("2026-11-23T10:20:44.007Z"), history[1].firstAt)
        // A tap on a row brings the page back.
        assertTrue(history.flatMap { it.comments }.all { it.htmlPage == path })
        // Resolved, the comment is listed with its load too.
        DocumentFeedback.resolve(comment.id, true, "o")
        val resolved = documentHistory(pdfSha, DocumentFeedback.forDocument(documentId), emptyList())
        assertEquals(listOf("Liked · training.html"), resolved[0].comments.map { it.label })
        assertEquals(listOf("Liked · training.html", "Question · training.html", "Comment · training.html"),
            resolved.single { it.sha256 == shown(firstLoad) }.comments.map { it.label })
        // Copy for agent: no load is shown in the reader, so only the feedback without a load is "on this PDF version".
        val forAgent = agentTextFeedbackSection(DocumentFeedback.forDocument(documentId), pdfSha)
        assertTrue(forAgent.contains("- Liked (in the HTML page $path): \"Old\"\n"))
        assertFalse(forAgent.contains("Validation loss"))
        assertFalse(forAgent.contains("Train loss"))
        assertEquals("", agentTextFeedbackSection(listOf(like, question, later), pdfSha))
    }

    // ---- The picture of the page ----------------------------------------------------------------

    @Test fun aCaptureIsAJpegOfTheCapturesFolderKeptAsAFeedbackPicture() {
        val cache = File(directory, "cache")
        val file = LivePageCaptures.newFile(cache)
        assertEquals(File(cache, LivePageCaptures.DIRECTORY), file.parentFile)
        assertTrue(LivePageCaptures.validName(file.name))
        assertNull(LivePageCaptures.named(cache, file.name)) // not written yet
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3)
        file.writeBytes(jpeg)
        assertEquals(file, LivePageCaptures.named(cache, file.name))
        assertNull(LivePageCaptures.named(cache, "../" + file.name))
        assertNull(LivePageCaptures.named(cache, null))
        val kept = LivePageCaptures.keep(jpeg, 2048, 1152)
        assertEquals(DocumentFeedback.Picture(FeedbackPictures.sha256(jpeg), DocumentFeedback.MEDIA_JPEG, 2048, 1152), kept)
        assertTrue(FeedbackPictures.file(kept.objectSha256)!!.readBytes().contentEquals(jpeg))
        assertThrows(IllegalArgumentException::class.java) { LivePageCaptures.keep(jpeg, 2049, 100) }
        assertThrows(IllegalArgumentException::class.java) { LivePageCaptures.keep(jpeg, 0, 100) }
        assertThrows(IllegalArgumentException::class.java) { LivePageCaptures.keep(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47), 10, 10) }
        // Left behind for over an hour: removed when the next one is made.
        file.setLastModified(System.currentTimeMillis() - 2 * 60 * 60 * 1000L)
        LivePageCaptures.newFile(cache)
        assertFalse(file.exists())
    }
}
