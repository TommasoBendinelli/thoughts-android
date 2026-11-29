// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.data.review

import com.gitlab.mudlej.MjPdfReader.data.review.DocumentFeedback.Picture
import com.gitlab.mudlej.MjPdfReader.data.review.ReviewCardFeedback.Kind
import com.gitlab.mudlej.MjPdfReader.data.review.ReviewCardFeedback.Polarity
import com.google.gson.JsonParser
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.Instant

/**
 * thoughts-server protocol/document-feedback.md §12 on Android: a comment's pictures are read, kept
 * through every write with the fields this phone does not know, refused when the server would refuse
 * them, and changed by an edit without touching the anchor.
 */
class DocumentFeedbackPicturesTest {
    private lateinit var directory: File
    private val previousFile = DocumentFeedback.file
    private val feedbackId = "9d2f4a51-7c0e-4b8a-a6f1-3e5b2c7d8e90"
    private val documentId = "c1e62ecc-2dfb-4259-97cc-e319b1186848"
    private val pdfSha = "f4c8827551095a63ce58c6b1e2c5946014b7b3f62d0f96a780a2931f601a561e"
    private val photo = Picture("d".repeat(64), "image/jpeg", 2048, 1536)
    private val screenshot = Picture("e".repeat(64), "image/png", 1080, 2048)
    private val sketch = Picture("f".repeat(64), "image/jpeg", 900, 1200)

    /** The §12 example on the §1 record, with fields this client does not know in a picture and beside them. */
    private fun record(
        picturesJson: String = """[{"object_sha256":"${"d".repeat(64)}","media_type":"image/jpeg","width":2048,""" +
            """"height":1536,"caption":"future"},{"object_sha256":"${"e".repeat(64)}","media_type":"image/png",""" +
            """"width":1080,"height":2048}]""",
        extra: String = "",
    ) = JsonParser.parseString(
        """{"schema_version":1,"feedback_id":"$feedbackId","polarity":"negative","comment":"Draw it like this",""" +
            """"anchor":{"version":1,"quote":{"exact":"The picture draws each route","prefix":"","suffix":""},""" +
            """"pdf":{"document_id":"$documentId","pdf_sha256":"$pdfSha","regions":[{"page":1,"rect":[0.033,0.509,0.893,0.52]}]}},""" +
            """"pictures":$picturesJson,"revision":1,"created_at":"2026-11-20T08:52:03.512Z",""" +
            """"updated_at":"2026-11-20T08:52:03.512Z","created_origin_id":"mac-okular","origin_id":"mac-okular",""" +
            """"deleted":false,"study_label":"S3"$extra}""",
    ).asJsonObject

    private fun anchor() = ReviewCardFeedback.NewAnchor(
        "The picture draws each route", "", " in the plane", documentId, pdfSha,
        listOf(ReviewCardFeedback.Region(1, 0.033, 0.509, 0.893, 0.52)),
    )

    @Before fun setUp() {
        directory = Files.createTempDirectory("feedback-pictures").toFile()
        DocumentFeedback.file = { File(directory, "document-feedback.json") }
    }

    @After fun tearDown() {
        DocumentFeedback.file = previousFile
        directory.deleteRecursively()
    }

    // Codec -----------------------------------------------------------------------------------

    @Test fun picturesAreReadAndRoundTripWithUnknownFields() {
        val parsed = DocumentFeedback.parse(record())!!
        assertEquals(listOf(photo, screenshot), parsed.pictures)
        assertTrue(DocumentFeedback.hasPictures(parsed.payload))
        assertEquals(record(), parsed.payload)
        // Stored and read back whole.
        DocumentFeedback.installServer(listOf(record()))
        assertEquals(record(), DocumentFeedback.find(feedbackId)!!.payload)
        assertEquals("future", DocumentFeedback.find(feedbackId)!!.payload.getAsJsonArray("pictures")[0].asJsonObject.get("caption").asString)
    }

    @Test fun noFieldNullOrAnEmptyListIsNoPicture() {
        for (json in listOf("null", "[]")) {
            val parsed = DocumentFeedback.parse(record(json))!!
            assertEquals(emptyList<Picture>(), parsed.pictures)
            assertFalse(DocumentFeedback.hasPictures(parsed.payload))
        }
        val without = record().apply { remove("pictures") }
        assertEquals(emptyList<Picture>(), DocumentFeedback.parse(without)!!.pictures)
        assertFalse(DocumentFeedback.hasPictures(without))
    }

    @Test fun picturesTheServerWouldRefuseAreRefused() {
        fun entry(sha: String = "d".repeat(64), type: String = "\"image/jpeg\"", width: String = "1200", height: String = "900") =
            """{"object_sha256":"$sha","media_type":$type,"width":$width,"height":$height}"""
        // As the server's test_pictures_are_consistent.
        val refused = listOf(
            "[${entry(sha = "D".repeat(64))}]",
            "[${entry(sha = "d".repeat(63))}]",
            "[${entry(type = "\"image/gif\"")}]",
            "[${entry(type = "1")}]",
            "[${entry(width = "0")}]",
            "[${entry(height = "1.5")}]",
            "[${entry(width = "-3")}]",
            "[${entry(width = "20001")}]",
            "[${entry(width = "\"1200\"")}]",
            "[${entry()},${entry()}]",
            (0 until 9).joinToString(",", "[", "]") { entry(sha = "%x".format(it).repeat(64)) },
            "\"picture.png\"",
            "[{\"object_sha256\":\"${"d".repeat(64)}\",\"media_type\":\"image/png\",\"width\":10}]",
        )
        for (json in refused) assertNull(json, DocumentFeedback.parse(record(json)))
        // Eight is the most, and 20000 pixels a side.
        assertEquals(8, DocumentFeedback.parse(record((0 until 8).joinToString(",", "[", "]") {
            entry(sha = "%x".format(it).repeat(64), width = "20000")
        }))!!.pictures.size)
    }

    @Test fun aDrawingHasNoPictures() {
        val drawing = record(extra = ""","kind":"drawing","drawing":{"strokes":[{"points":[[0.2,0.3]]}]}""").apply {
            addProperty("polarity", "neutral")
        }
        assertNull(DocumentFeedback.parse(drawing))
        assertTrue(DocumentFeedback.parse(drawing.apply { remove("pictures") })!!.isDrawing)
    }

    // Writes ----------------------------------------------------------------------------------

    @Test fun aCommentIsCreatedWithItsPictures() {
        val created = DocumentFeedback.create(Polarity.NEUTRAL, "Like this?", anchor(), "android", kind = Kind.QUESTION,
            pictures = listOf(photo, screenshot))
        assertEquals(listOf(photo, screenshot), created.pictures)
        assertEquals(
            JsonParser.parseString("""[{"object_sha256":"${"d".repeat(64)}","media_type":"image/jpeg","width":2048,"height":1536},""" +
                """{"object_sha256":"${"e".repeat(64)}","media_type":"image/png","width":1080,"height":2048}]"""),
            created.payload.get("pictures"),
        )
        assertEquals(created, DocumentFeedback.parse(created.payload))
        assertEquals(listOf(photo, screenshot), DocumentFeedback.pendingUploads().single().payload.let { DocumentFeedback.parse(it)!!.pictures })
        // A like without pictures has no field.
        assertFalse(DocumentFeedback.create(Polarity.POSITIVE, "", anchor(), "android").payload.has("pictures"))
        // What the server would refuse is not made.
        assertThrows(IllegalArgumentException::class.java) {
            DocumentFeedback.create(Polarity.POSITIVE, "", anchor(), "android", pictures = listOf(photo, photo))
        }
        assertThrows(IllegalArgumentException::class.java) {
            DocumentFeedback.create(Polarity.POSITIVE, "", anchor(), "android",
                pictures = (0 until 9).map { photo.copy(objectSha256 = "%x".format(it).repeat(64)) })
        }
        assertThrows(IllegalArgumentException::class.java) {
            DocumentFeedback.create(Polarity.POSITIVE, "", anchor(), "android", pictures = listOf(photo.copy(mediaType = "image/gif")))
        }
    }

    @Test fun anEditChangesThePicturesAndKeepsTheAnchor() {
        DocumentFeedback.installServer(listOf(record()))
        val stored = DocumentFeedback.find(feedbackId)!!
        // Pictures left as they are (null) or the same: nothing to write.
        assertNull(DocumentFeedback.edit(feedbackId, Polarity.NEGATIVE, "Draw it like this", "android"))
        assertNull(DocumentFeedback.edit(feedbackId, Polarity.NEGATIVE, "Draw it like this", "android", pictures = listOf(photo, screenshot)))
        // A comment edit keeps the pictures whole, with their unknown fields.
        val commented = DocumentFeedback.edit(feedbackId, Polarity.NEGATIVE, "Draw it so", "android", Instant.parse("2026-11-20T10:00:00Z"))!!
        assertEquals(stored.payload.get("pictures"), commented.payload.get("pictures"))
        // Removing one keeps the other as it was; adding one appends it.
        val edited = DocumentFeedback.edit(feedbackId, Polarity.NEGATIVE, "Draw it so", "android", Instant.parse("2026-11-20T10:01:00Z"),
            pictures = listOf(photo, sketch))!!
        assertEquals(3L, edited.revision)
        assertEquals(listOf(photo, sketch), edited.pictures)
        assertEquals("future", edited.payload.getAsJsonArray("pictures")[0].asJsonObject.get("caption").asString)
        assertEquals(stored.payload.get("anchor"), edited.payload.get("anchor"))
        assertEquals("S3", edited.payload.get("study_label").asString)
        assertEquals("Draw it so", edited.comment)
        // Removing them all leaves no field.
        val none = DocumentFeedback.edit(feedbackId, Polarity.NEGATIVE, "Draw it so", "android", pictures = emptyList())!!
        assertFalse(none.payload.has("pictures"))
        assertEquals(stored.payload.get("anchor"), none.payload.get("anchor"))
        assertEquals(DocumentFeedback.uploadOf(none).payload, DocumentFeedback.pendingUploads().single().payload)
    }

    @Test fun aTextBoxTakesPicturesAndADrawingDoesNot() {
        val textBox = JsonParser.parseString(
            """{"schema_version":1,"feedback_id":"$feedbackId","polarity":"neutral","kind":"text","comment":"Why not the median?",""" +
                """"anchor":{"version":1,"quote":{"exact":"Text","prefix":"","suffix":""},"pdf":{"document_id":"$documentId",""" +
                """"pdf_sha256":"$pdfSha","regions":[{"page":3,"rect":[0,0,1,1]}]}},"text_box":{"rect":[0.1,0.3,0.35,0.35],""" +
                """"font_size":0.0145},"view":"pdf","revision":1,"created_at":"2026-11-09T08:52:03.512Z",""" +
                """"updated_at":"2026-11-09T08:52:03.512Z","created_origin_id":"mac-okular","origin_id":"mac-okular","deleted":false}""",
        ).asJsonObject
        DocumentFeedback.installServer(listOf(textBox))
        val edited = DocumentFeedback.editPictures(feedbackId, listOf(sketch), "android")!!
        assertEquals(listOf(sketch), edited.pictures)
        assertEquals(textBox.get("text_box"), edited.payload.get("text_box"))
        assertEquals("Why not the median?", edited.comment)
        assertEquals(textBox.get("anchor"), edited.payload.get("anchor"))
        assertTrue(DocumentFeedback.parse(edited.payload)!!.isTextBox)
        assertNull(DocumentFeedback.editPictures(feedbackId, listOf(sketch), "android"))
        assertFalse(DocumentFeedback.editPictures(feedbackId, emptyList(), "android")!!.payload.has("pictures"))

        val drawing = textBox.deepCopy().apply {
            addProperty("feedback_id", "00000000-0000-4000-8000-000000000001")
            addProperty("kind", "drawing")
            remove("text_box")
            add("drawing", JsonParser.parseString("""{"strokes":[{"points":[[0.2,0.3]]}]}"""))
        }
        DocumentFeedback.installServer(listOf(textBox, drawing))
        assertThrows(IllegalArgumentException::class.java) {
            DocumentFeedback.editPictures("00000000-0000-4000-8000-000000000001", listOf(sketch), "android")
        }
    }

    @Test fun aNewPassageKeepsThePicturesUnlessTheyChanged() {
        DocumentFeedback.installServer(listOf(record()))
        val wider = anchor().copy(exact = "The picture draws each route in the plane")
        val moved = DocumentFeedback.replacePassage(feedbackId, Polarity.NEGATIVE, "Draw it like this", wider, "android").created
        assertEquals(listOf(photo, screenshot), moved.pictures)
        assertEquals("future", moved.payload.getAsJsonArray("pictures")[0].asJsonObject.get("caption").asString)
        val again = DocumentFeedback.replacePassage(moved.id, Polarity.NEGATIVE, "Draw it like this", anchor(), "android",
            pictures = listOf(sketch)).created
        assertEquals(listOf(sketch), again.pictures)
    }

    @Test fun aDeletionKeepsThePictures() {
        DocumentFeedback.installServer(listOf(record()))
        val tombstone = DocumentFeedback.remove(feedbackId, "android")!!
        assertEquals(record().get("pictures"), tombstone.payload.get("pictures"))
        assertEquals(listOf(photo, screenshot), DocumentFeedback.undo(tombstone, "android").pictures)
    }

    @Test fun pictureProblemsAreNamed() {
        assertNull(DocumentFeedback.pictureProblem(emptyList()))
        assertNull(DocumentFeedback.pictureProblem(listOf(photo, screenshot)))
        assertEquals("This picture is already there.", DocumentFeedback.pictureProblem(listOf(photo, photo.copy(width = 10))))
        assertEquals("The picture is not usable.", DocumentFeedback.pictureProblem(listOf(photo.copy(height = 0))))
        assertEquals("A comment has at most 8 pictures.",
            DocumentFeedback.pictureProblem((0 until 9).map { photo.copy(objectSha256 = "%x".format(it).repeat(64)) }))
    }
}
