// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// The desktop's ReviewDocumentToolsTest::agentPromptTemplatesRender.
class AgentPromptTemplatesTest {
    private val fields = mapOf(
        "card_id" to "card-1",
        "question" to "Explain GRPO",
        "note" to "   ",
        "answer_text" to "Line one\nLine two\n\n",
    )

    @Test fun linesWithAnEmptyPlaceholderAreLeftOutAndOtherBracesStay() {
        assertEquals(
            "Card card-1: \"Explain GRPO\"\nKeep \\frac{a}{b} and {unknown}\nLine one\nLine two\nEnd\n",
            AgentPromptTemplates.render(
                "Card {card_id}: \"{question}\"\r\nNote: {note}\nPages: {answer_pages}\n" +
                    "Keep \\frac{a}{b} and {unknown}\n{answer_text}\nEnd\n\n\n",
                fields,
            ),
        )
        assertEquals("", AgentPromptTemplates.render("{note}", fields))
    }

    @Test fun theCardTextEndsWithFeedbackItsTemplateLeftOut() {
        val withFeedback = fields + ("answer_feedback" to "Answer feedback: liked \"x\"\n")
        assertEquals("Card card-1\nAnswer feedback: liked \"x\"\n",
            AgentPromptTemplates.renderForCard(withFeedback, "Card {card_id}\n"))
        assertEquals("Card card-1\n", AgentPromptTemplates.renderForCard(fields, "Card {card_id}\n"))
    }

    @Test fun theCardTextEndsWithTheCurrentReviewAfterTheFeedbackUnlessItsTemplatePlacesIt() {
        // As the desktop's ReviewDocumentToolsTest: the answer being given now follows the feedback.
        val review = "Current review (being given now, not saved yet):\n- Before seeing the answer: Unsure\n"
        val withBoth = fields + ("answer_feedback" to "Answer feedback: liked \"x\"\n") + ("current_review" to review)
        assertEquals("Card card-1\nAnswer feedback: liked \"x\"\n$review",
            AgentPromptTemplates.renderForCard(withBoth, "Card {card_id}\n"))
        assertEquals(review + "Card card-1\nAnswer feedback: liked \"x\"\n",
            AgentPromptTemplates.renderForCard(withBoth, "{current_review}\nCard {card_id}\n"))
        val card = AgentPromptTemplates.renderForCard(withBoth, AgentPromptTemplates.DEFAULT_AGENT_TEMPLATE)
        assertTrue(card, card.endsWith("Answer feedback: liked \"x\"\n$review"))
        assertTrue(AgentPromptTemplates.placeholders(AgentPromptTemplates.Kind.AGENT).any { it.first == "current_review" })
    }

    @Test fun theStudyModePromptNeverWatchesTheGlassesFolders() {
        // An edited prompt can still name the folder.
        assertEquals("Photos in /m/photos\n", AgentPromptTemplates.studyModePrompt("Photos in {mentra_folder}/photos\n", "/m"))
        val prompt = AgentPromptTemplates.studyModePrompt(AgentPromptTemplates.DEFAULT_STUDY_MODE_TEMPLATE,
            "/home/example/glasses")
        assertTrue(prompt, prompt.startsWith("Agent study mode is on in Thoughts on my phone.\n"))
        // 10 Dec 2026: glasses photos come only through the app (a reply with the owner's marks, or a page); a
        // folder watcher answered a photo meant for another session, without the circle drawn on it.
        assertTrue(prompt, prompt.contains("the photo reaches you as my reply to one of your notes, with what I drew on it, " +
            "or as a page I send. Never watch a folder for glasses photos or videos"))
        for (watching in listOf("glasses/photos", "Watch both folders", "IMG_YYYYMMDD", "VID_YYYYMMDD", "transcribe",
            "captures set to true", "{mentra_folder}")) {
            assertFalse(watching, AgentPromptTemplates.DEFAULT_STUDY_MODE_TEMPLATE.contains(watching))
        }
        assertFalse(prompt, prompt.contains("Copy for physical studying"))
    }

    @Test fun everyEarlierDefaultStudyModePromptIsKnown() {
        assertEquals(7, AgentPromptTemplates.PREVIOUS_STUDY_MODE_DEFAULT_SHA256.size)
        assertTrue(AgentPromptTemplates.isPreviousStudyModeDefault(AgentPromptTemplates.PREVIOUS_DEFAULT_STUDY_MODE_TEMPLATE))
        assertFalse(AgentPromptTemplates.isPreviousStudyModeDefault(AgentPromptTemplates.DEFAULT_STUDY_MODE_TEMPLATE))
        assertFalse(AgentPromptTemplates.isPreviousStudyModeDefault(AgentPromptTemplates.PREVIOUS_DEFAULT_STUDY_MODE_TEMPLATE + "x"))
    }

    @Test fun theStudyModePromptExplainsAndNeverGrades() {
        val prompt = AgentPromptTemplates.DEFAULT_STUDY_MODE_TEMPLATE
        // Study mode explains and never grades: no ✓/✗ or colour marks.
        for (grading in listOf("grade it", "grade against", "you grade", "green = right", "red = fix", "what is right and what is wrong")) {
            assertFalse(grading, prompt.contains(grading))
        }
        assertTrue(prompt, prompt.contains("Explain, never grade"))
        assertTrue(prompt, prompt.contains("name it in one plain line and show the right step"))
        // Links open the line that backs a claim, not only its page (9 Dec 2026).
        assertTrue(prompt, prompt.contains("[p. N](<Library filename>.pdf#quote=a%20few%20exact%20words&page=N)"))
        assertTrue(prompt, prompt.contains("Link #page=N alone only for a whole figure or table. My own notes first"))
        assertFalse(prompt, prompt.contains("Link each claim to its page"))
        assertTrue(prompt, prompt.contains("knowledge_profile"))
        assertTrue(prompt, prompt.contains("\"Answering rules for agent notes\""))
        // Reply watching stays: it brings the pictures meant for this session.
        assertTrue(prompt, prompt.contains("run `~/.local/bin/thoughts-watch-replies` as a background monitor"))
        assertTrue(prompt, prompt.contains("answer each reply to your own notes"))
        assertTrue(prompt, prompt.contains("the Thoughts reply agent answers the replies no running agent covers"))
        assertTrue(prompt, prompt.contains("PAGE line"))
        // The study session owns its document and card, so the Thoughts reply agent leaves their pages to it.
        assertTrue(prompt, prompt.contains("call own_topic with a label for what we are studying, " +
            "and the document (document_ids) and card (review_card_ids) we are studying, so the Thoughts reply agent " +
            "leaves the pages and replies about them to you."))
        assertTrue(prompt, prompt.contains("Keep your reply watcher running (below), because the claim lasts only while you listen."))
        assertTrue(prompt, prompt.contains("When we move to another card or document, call own_topic again for it."))
        assertTrue(prompt, prompt.contains("Call release_topic when study mode ends."))
        assertTrue(prompt, prompt.contains("add `--conversation <your conversation id>`, the id you pass to own_topic"))
        // Ownership comes before the pictures it covers.
        assertTrue(prompt.indexOf("own_topic") < prompt.indexOf("Read every picture"))
        assertFalse(AgentPromptTemplates.PREVIOUS_DEFAULT_STUDY_MODE_TEMPLATE.contains("own_topic"))
    }

    @Test fun defaultsUseTheirOwnPlaceholdersAndLeaveTheAnswerOut() {
        for (kind in AgentPromptTemplates.Kind.entries) {
            val known = AgentPromptTemplates.placeholders(kind).map { it.first }.toSet()
            val template = AgentPromptTemplates.defaultTemplate(kind)
            Regex("\\{([a-z_]+)\\}").findAll(template).forEach { assertTrue(it.value, it.groupValues[1] in known) }
            assertFalse(AgentPromptTemplates.usesPlaceholder(template, "answer_text"))
        }
        assertEquals(listOf("mentra_folder"),
            AgentPromptTemplates.placeholders(AgentPromptTemplates.Kind.STUDY_MODE).map { it.first })
        val card = AgentPromptTemplates.renderForCard(fields, AgentPromptTemplates.DEFAULT_AGENT_TEMPLATE)
        assertTrue(card, card.startsWith("Review card: card-1\nQuestion: \"Explain GRPO\"\n"))
        assertFalse(card, card.contains("Line one"))
    }
}
