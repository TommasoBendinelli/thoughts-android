// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.data.review

import com.google.gson.JsonParser
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * Card kinds (4 Dec 2026): a group asked only on knowledge or only on project cards, so a project
 * card asks how far the work is and what others said where a knowledge card asks Confidence.
 */
class ReviewTagCardKindsTest {
    private lateinit var directory: File
    private val previousGroups = ReviewTagGroups.file
    private val previousMerges = ReviewTagMerges.file

    @Before fun setUp() {
        directory = Files.createTempDirectory("tag-card-kinds").toFile()
        ReviewTagGroups.file = { File(directory, "tag-groups.json") }
        ReviewTagMerges.file = { File(directory, "tag-merges.json") }
    }

    @After fun tearDown() {
        ReviewTagGroups.file = previousGroups
        ReviewTagMerges.file = previousMerges
        directory.deleteRecursively()
    }

    private val record = """
        {"layout_id":"groups","schema_version":1,
         "groups":[{"group_id":"c","name":"Confidence","tags":["Blank","Sure"],"scale":["Blank","Sure"],"phase":"before","card_kind":"knowledge"},
                   {"group_id":"d","name":"Completion","tags":["Not started","Done"],"scale":["Not started","Done"],"phase":"before","card_kind":"project"},
                   {"group_id":"u","name":"Understanding","tags":["Lost","I get it"],"scale":["Lost","I get it"]},
                   {"group_id":"l","name":"Later","tags":["Soon"],"card_kind":"both"}],
         "updated_at":"2026-12-04T12:00:00.000Z","origin_id":"desktop"}
    """.trimIndent()

    private fun parse(json: String) = checkNotNull(ReviewTagGroups.parse(JsonParser.parseString(json).asJsonObject))

    @Test fun cardKindsAreReadKeptAndWrittenBack() {
        val layout = parse(record)
        assertEquals(listOf("knowledge", "project", null, null), layout.groups.map { it.cardKind })
        // A later client's kind stays as it was, and the group is asked on every card.
        assertEquals("both", layout.groups[3].extra["card_kind"]?.asString)
        assertFalse(layout.groups[0].extra.containsKey("card_kind"))
        assertTrue(layout.usesCardKinds)
        val written = layout.payload().getAsJsonArray("groups")
        assertEquals("knowledge", written[0].asJsonObject.get("card_kind").asString)
        assertEquals("project", written[1].asJsonObject.get("card_kind").asString)
        assertFalse(written[2].asJsonObject.has("card_kind"))
        assertEquals("both", written[3].asJsonObject.get("card_kind").asString)
        assertEquals(layout, parse(layout.payload().toString()))
        assertFalse(parse(record.replace(",\"card_kind\":\"knowledge\"", "").replace(",\"card_kind\":\"project\"", "")
            .replace(",\"card_kind\":\"both\"", "")).usesCardKinds)
        assertEquals("review_tag_card_kinds_v1", ReviewTagGroups.CARD_KINDS_CAPABILITY)
    }

    @Test fun reviewsOfDifferentCardKindsKeepTheirOwnGroups() {
        ReviewTagGroups.file().writeText("""{"schema_version":1,"record":$record,"pending":false}""")
        val layout = parse(record)
        val knowledge = listOf("Confidence", "Understanding", "Later")
        val project = listOf("Completion", "Understanding", "Later")
        assertEquals(knowledge, ReviewTagGroups.groupsAsked(ReviewKinds.KNOWLEDGE).map { it.name })
        assertEquals(project, ReviewTagGroups.groupsAsked(ReviewKinds.PROJECT).map { it.name })
        assertEquals(4, ReviewTagGroups.groups().size)
        assertEquals(knowledge, ReviewTagGroups.groupsAsked(ReviewKinds.KNOWLEDGE).map { it.name })
        assertEquals(project, ReviewTagGroups.groupsAsked(ReviewKinds.PROJECT).map { it.name })
        val names = { groups: List<ReviewTagGroups.Group> -> groups.map { it.name } }
        assertEquals(listOf("Confidence", "Understanding", "Later"), names(layout.groups.filter { it.askedOn(ReviewKinds.KNOWLEDGE) }))
        assertEquals(listOf("Completion", "Understanding", "Later"), names(layout.groups.filter { it.askedOn(ReviewKinds.PROJECT) }))
        // Outside a review every group is asked.
        assertEquals(4, layout.groups.count { it.askedOn(null) })
        // Edits keep the kinds.
        val renamed = ReviewTagGroups.applyEdit(layout.groups, ReviewTagGroups.Edit.Rename("d", "Progress"))
        assertEquals("project", renamed[1].cardKind)
        val phased = ReviewTagGroups.applyEdit(renamed, ReviewTagGroups.Edit.SetPhase("d", null))
        assertEquals("project", phased[1].cardKind)
        // The resolved groups (merged tag names) keep them too.
        assertEquals("project", ReviewTagGroups.resolved(layout.groups, emptyMap())[1].cardKind)
        assertNull(ReviewTagGroups.problemOf(layout.groups))
        assertEquals(ReviewTagGroups.Problem.INVALID, ReviewTagGroups.problemOf(listOf(layout.groups[1].copy(cardKind = "both"))))
    }

    @Test fun aGroupWithoutStepsOrTagsIsAFreeTextRow() {
        val layout = parse(record.replace(
            "{\"group_id\":\"l\",\"name\":\"Later\",\"tags\":[\"Soon\"],\"card_kind\":\"both\"}",
            "{\"group_id\":\"p\",\"name\":\"Feedback from people\",\"tags\":[],\"card_kind\":\"project\"}"))
        val text = layout.groups.single { it.id == "p" }
        assertTrue(text.isText)
        assertFalse(text.isScale)
        assertFalse(layout.groups.single { it.id == "u" }.isText)
        assertEquals("project", text.cardKind)
    }

    @Test fun aGroupWithARangeIsANumberRow() {
        val layout = parse(record.replace(
            "{\"group_id\":\"l\",\"name\":\"Later\",\"tags\":[\"Soon\"],\"card_kind\":\"both\"}",
            "{\"group_id\":\"g\",\"name\":\"Goal\",\"tags\":[],\"phase\":\"before\",\"card_kind\":\"project\"}," +
                "{\"group_id\":\"n\",\"name\":\"Completion %\",\"tags\":[],\"range\":{\"min\":0,\"max\":100,\"unit\":\"%\"},\"phase\":\"before\",\"card_kind\":\"project\"}," +
                "{\"group_id\":\"x\",\"name\":\"Odd\",\"tags\":[],\"range\":{\"min\":5,\"max\":5}}"))
        val number = layout.groups.single { it.id == "n" }
        assertEquals(ReviewTagGroups.Range(0, 100, "%"), number.range)
        assertTrue(number.isRange)
        assertFalse(number.isText)
        assertFalse(number.isScale)
        assertTrue(layout.groups.single { it.id == "g" }.isText)
        // A range this client cannot show is kept as it was, and the row is not a number row.
        val odd = layout.groups.single { it.id == "x" }
        assertNull(odd.range)
        assertTrue(odd.extra.containsKey("range"))
        assertFalse(odd.isText)
        assertTrue(layout.usesRanges)
        assertEquals(layout, parse(layout.payload().toString()))
        val written = layout.payload().getAsJsonArray("groups").map { it.asJsonObject }.single { it.get("group_id").asString == "n" }
        assertEquals(100, written.getAsJsonObject("range").get("max").asInt)
        assertEquals("%", written.getAsJsonObject("range").get("unit").asString)
        // Every whole number of the range is a value; nothing else is.
        assertEquals("57%", ReviewTagGroups.rangeTag(number, 57))
        assertEquals(57, ReviewTagGroups.rangeValue(number, "57%"))
        assertEquals(0, ReviewTagGroups.rangeValue(number, "0%"))
        assertNull(ReviewTagGroups.rangeValue(number, "101%"))
        assertNull(ReviewTagGroups.rangeValue(number, "57"))
        assertNull(ReviewTagGroups.rangeValue(number, "057%"))
        assertNull(ReviewTagGroups.rangeValue(layout.groups.single { it.id == "u" }, "57%"))
        assertEquals(ReviewTagGroups.Problem.INVALID, ReviewTagGroups.problemOf(listOf(number.copy(scale = listOf("a")))))
    }

    @Test fun aNumberAnswerIsKeptAsItsRowsStep() {
        val groups = listOf(
            ReviewTagGroups.Group("c", "Confidence", listOf("Blank", "Sure"), scale = listOf("Blank", "Sure"), phase = ReviewTagGroups.PHASE_BEFORE),
            ReviewTagGroups.Group("n", "Completion", emptyList(), phase = ReviewTagGroups.PHASE_BEFORE, range = ReviewTagGroups.Range(0, 100, "%")),
            ReviewTagGroups.Group("u", "Understanding", listOf("Lost", "I get it"), scale = listOf("Lost", "I get it")),
        )
        assertEquals(listOf("57%", "Sure", "Lost"), ReviewTagScales.onlySteps(listOf("57%", "free", "Sure", "Lost", "250%"), groups))
        // The before panel's summary names the number in its group's place.
        assertEquals(listOf("Sure", "57%", "Lost"), ReviewTagScales.summaryTags(listOf("Lost", "57%", "Sure"), groups))
        // Asked before the answer, the number is asked afresh and does not carry into the after step.
        assertEquals(listOf("Lost"), ReviewAnswerPhases.afterStart(listOf("57%", "Sure", "Lost"), groups))
        // The answer records it with the other tags.
        assertEquals(listOf("Sure", "57%", "Lost"), ReviewAnswerPhases.recordedTags(listOf("Sure", "57%"), listOf("Lost"), groups))
    }
}
