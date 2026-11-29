// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.reader

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/**
 * The new card's editor in the reader (activity_main.xml): it fits between the reader's bars and the
 * keyboard, its body scrolls and shrinks first, and its buttons are outside the body and not
 * clipped, so they stay whole whatever room there is.
 */
class ManualReviewEditorLayoutTest {
    private val android = "http://schemas.android.com/apk/res/android"
    private val app = "http://schemas.android.com/apk/res-auto"
    private val layout = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder()
        .parse(File("src/main/res/layout/activity_main.xml"))

    private fun byId(id: String): Element {
        val all = layout.getElementsByTagName("*")
        return (0 until all.length).map { all.item(it) as Element }.single { it.getAttributeNS(android, "id") == "@+id/$id" }
    }

    private fun Element.childElements(): List<Element> =
        (0 until childNodes.length).mapNotNull { childNodes.item(it) as? Element }

    private fun Element.ids(): Set<String> {
        val all = getElementsByTagName("*")
        return (0 until all.length).map { (all.item(it) as Element).getAttributeNS(android, "id").removePrefix("@+id/") }
            .filter(String::isNotEmpty).toSet()
    }

    @Test fun theEditorIsNeverTallerThanTheRoomBetweenTheBarsAndTheKeyboard() {
        val card = byId("manualReviewEditorCard")
        assertEquals("wrap_content", card.getAttributeNS(android, "layout_height"))
        assertEquals("true", card.getAttributeNS(app, "layout_constrainedHeight"))
        assertEquals("@id/secondBarScrollView", card.getAttributeNS(app, "layout_constraintTop_toBottomOf"))
        assertEquals("parent", card.getAttributeNS(app, "layout_constraintBottom_toBottomOf"))
        // At the bottom while it is smaller than the room.
        assertEquals("1", card.getAttributeNS(app, "layout_constraintVertical_bias"))
    }

    @Test fun theBodyScrollsAndShrinksFirstAndTheButtonsStayWhole() {
        val column = byId("manualReviewEditorCard").childElements().single()
        val (body, buttons) = column.childElements()
        assertEquals("androidx.core.widget.NestedScrollView", body.tagName)
        assertEquals("@+id/manualReviewEditorBody", body.getAttributeNS(android, "id"))
        // A weighted wrap_content child of a vertical LinearLayout gives up room first when the column is too tall.
        assertEquals("wrap_content", body.getAttributeNS(android, "layout_height"))
        assertEquals("1", body.getAttributeNS(android, "layout_weight"))
        assertTrue(body.ids().containsAll(listOf("manualReviewInstructions", "manualReviewQuestion", "manualReviewFirstDue",
            "manualReviewProjectCard")))

        assertEquals("@+id/manualReviewEditorButtons", buttons.getAttributeNS(android, "id"))
        assertTrue(buttons.ids().containsAll(listOf("manualReviewAnotherAreaButton", "manualReviewCancelButton", "manualReviewAddButton",
            "manualReviewButtonsFlow")))
        assertFalse(body.ids().contains("manualReviewAddButton"))
        // Outlines and shadows of the buttons are not cut by their row or the column.
        for (holder in listOf(buttons, column)) {
            assertEquals("false", holder.getAttributeNS(android, "clipChildren"))
            assertEquals("false", holder.getAttributeNS(android, "clipToPadding"))
        }
    }
}
