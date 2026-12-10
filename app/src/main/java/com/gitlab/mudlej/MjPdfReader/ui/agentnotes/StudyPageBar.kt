// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.agentnotes

import android.app.Activity
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import android.util.Log
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceManager
import com.gitlab.mudlej.MjPdfReader.R
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNote
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNotes
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentStudyListenerService
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentPageTools
import com.gitlab.mudlej.MjPdfReader.databinding.ViewStudyPageBarBinding
import com.gitlab.mudlej.MjPdfReader.pdf.createPdfExtractor
import com.google.gson.JsonObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.time.Instant
import java.util.UUID
import kotlin.math.roundToInt

/** The page on screen in the reader, for a page sent to the agent. */
internal data class StudyPage(
    val uri: Uri,
    val password: String?,
    /** 0-based. */
    val index: Int,
    val pages: Int,
    val documentName: String,
    val documentId: String?,
    val documentFilename: String?,
    val reviewCardId: String?,
)

/** Pages the user sends from the reader to their agent: notes from this phone (`origin.kind` "phone_page"). */
internal object StudyPages {
    /** Wide enough to read small print and draw on, small enough for a quick upload. */
    const val WIDTH_PX = 1600
    /** A passage on the sent page (Ask About This): washed in its colour at this alpha, outlined opaque. */
    const val PASSAGE_WASH_ALPHA = 0.35f
    const val PASSAGE_OUTLINE_PX = 2f

    /** A passage to make plain on the rendered page: a normalized top-left rectangle and its colour (opaque RGB). */
    data class Passage(val left: Double, val top: Double, val right: Double, val bottom: Double, val colour: Int)

    /** The `origin` of a page sent from the reader: [page] is 1-based, of [pages], in the document named [documentName]. */
    fun origin(page: Int, pages: Int, documentName: String): JsonObject = JsonObject().apply {
        addProperty("kind", AgentNote.PHONE_PAGE)
        addProperty("page", page)
        addProperty("pages", pages)
        addProperty("document_name", documentName)
    }

    /**
     * Renders [page] and keeps it on the phone as an unsent page note, with [message]; returns it and
     * its PNG. [title] and [origin] replace Send Page's own; [passages] are drawn on the page, and
     * [below] (a question's pictures) under it, each as wide as the page.
     */
    fun prepare(
        activity: Activity,
        page: StudyPage,
        message: String?,
        title: String? = null,
        origin: JsonObject? = null,
        passages: List<Passage> = emptyList(),
        below: List<Bitmap> = emptyList(),
    ): Pair<AgentNote, ByteArray> {
        val rendered = render(activity, page, passages)
        val bitmap = if (below.isEmpty()) rendered else stack(rendered, below).also { rendered.recycle() }
        val png = ByteArrayOutputStream().use { output ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
            output.toByteArray()
        }
        val note = AgentNote(
            noteId = UUID.randomUUID().toString(),
            createdAt = Instant.now().toString(),
            title = title ?: activity.getString(R.string.study_page_title, page.documentName, page.index + 1),
            message = message,
            imageWidth = bitmap.width,
            imageHeight = bitmap.height,
            imageBytes = png.size.toLong(),
            documentId = page.documentId,
            documentFilename = page.documentFilename,
            reviewCardId = page.reviewCardId,
            origin = origin ?: StudyPages.origin(page.index + 1, page.pages, page.documentName),
        )
        bitmap.recycle()
        AgentNotes.store(activity).saveNote(note, png)
        return note to png
    }

    /** [page] rendered [WIDTH_PX] wide with [passages] marked on it. Off the main thread. */
    fun render(activity: Activity, page: StudyPage, passages: List<Passage> = emptyList()): Bitmap {
        val extractor = createPdfExtractor(activity, page.uri, page.password)
        val rendered = try {
            extractor.renderPageThumbnail(page.index, WIDTH_PX)
        } finally {
            extractor.close()
        } ?: throw IllegalStateException("The page could not be rendered")
        if (passages.isNotEmpty()) drawPassages(rendered, passages)
        return rendered
    }

    /**
     * Prepares [page] as [prepare] does and sends it to the server; true when the server has it.
     * Off the main thread. An unsent page note stays on the phone, as Send leaves it.
     */
    fun send(
        activity: Activity,
        page: StudyPage,
        message: String?,
        title: String? = null,
        origin: JsonObject? = null,
        passages: List<Passage> = emptyList(),
        below: List<Bitmap> = emptyList(),
    ): Boolean {
        val app = activity.applicationContext
        return try {
            val (note, png) = prepare(activity, page, message, title, origin, passages, below)
            val created = AgentNotes.api(app).createNote(note, png, 0)
            AgentNotes.store(app).updateNote(created)
            true
        } catch (error: IOException) {
            Log.w(AgentNotes.TAG, "study page not sent: ${error.javaClass.simpleName}")
            false
        } catch (error: IllegalStateException) {
            Log.w(AgentNotes.TAG, "study page not rendered: ${error.javaClass.simpleName}")
            false
        }
    }

    /** [page] with [pictures] under it, each scaled to the page's width, on white. */
    fun stack(page: Bitmap, pictures: List<Bitmap>): Bitmap {
        val width = page.width
        val heights = pictures.map { (it.height.toLong() * width / it.width.coerceAtLeast(1)).toInt().coerceAtLeast(1) }
        val gap = 16
        val out = Bitmap.createBitmap(width, page.height + heights.sum() + gap * pictures.size, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(out)
        canvas.drawColor(android.graphics.Color.WHITE)
        canvas.drawBitmap(page, 0f, 0f, null)
        val paint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
        var top = page.height
        pictures.forEachIndexed { index, picture ->
            top += gap
            canvas.drawBitmap(picture, null, android.graphics.Rect(0, top, width, top + heights[index]), paint)
            top += heights[index]
        }
        return out
    }

    /** Each passage washed in its colour and outlined, so it is plain on the page the agent sees. */
    private fun drawPassages(bitmap: Bitmap, passages: List<Passage>) {
        val canvas = Canvas(bitmap)
        val wash = Paint().apply { style = Paint.Style.FILL }
        val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = PASSAGE_OUTLINE_PX
        }
        val width = bitmap.width.toFloat()
        val height = bitmap.height.toFloat()
        passages.forEach { passage ->
            val rect = RectF((passage.left * width).toFloat(), (passage.top * height).toFloat(),
                (passage.right * width).toFloat(), (passage.bottom * height).toFloat())
            if (rect.width() <= 0f || rect.height() <= 0f) return@forEach
            val rgb = passage.colour and 0x00FFFFFF
            wash.color = ((PASSAGE_WASH_ALPHA * 255).roundToInt() shl 24) or rgb
            outline.color = 0xFF000000.toInt() or rgb
            canvas.drawRect(rect, wash)
            canvas.drawRect(rect, outline)
        }
    }
}

/**
 * Opens [page] in Agent Notes, where it is drawn on, commented and sent, with [tool] chosen and [message] in
 * the comment field; [onOpened] runs once the screen opens. A toast says when the page cannot be rendered.
 */
internal fun openStudyPageInAgentNotes(
    activity: AppCompatActivity,
    page: StudyPage,
    tool: AnnotationCanvasView.Mode = AnnotationCanvasView.Mode.SCROLL,
    message: String? = null,
    /** Passages to mark on the page (a selection opened in Agent Notes). */
    passages: List<StudyPages.Passage> = emptyList(),
    onOpened: () -> Unit = {},
) {
    activity.lifecycleScope.launch {
        val note = try {
            // The comment goes to the note screen's field, not into the page note itself.
            withContext(Dispatchers.IO) { StudyPages.prepare(activity, page, null, passages = passages).first }
        } catch (error: Exception) {
            Log.w(AgentNotes.TAG, "study page not prepared: ${error.javaClass.simpleName}")
            Toast.makeText(activity, R.string.study_page_open_failed, Toast.LENGTH_LONG).show()
            null
        } ?: return@launch
        onOpened()
        activity.startActivity(AgentNoteActivity.pageIntent(activity, note.noteId, tool, message))
    }
}

/**
 * The agent tools under the page on screen ([AgentPageTools]; Study mode showed them until push).
 * Since 28 Nov 2026 the reader no longer shows them: the long-press menu's Open in Agent Notes opens
 * the page in Agent Notes instead. A drawing tool renders
 * the page and opens it in the note screen with that tool (the comment goes along); Send sends the
 * page as it is, with the comment, to the agent as a note from this phone.
 *
 * During a review the bar folds into one Agent button above the card, so the page keeps its room;
 * the button opens the full bar, which folds again after Send, a drawing tool or its arrow.
 */
internal class StudyPageBar(
    private val activity: AppCompatActivity,
    private val bar: ViewStudyPageBarBinding,
    /** True while the reader shows a PDF. */
    private val documentOpen: () -> Boolean,
    /** The page on screen, or null before the PDF has loaded. */
    private val currentPage: () -> StudyPage?,
) {
    private var busy = false
    private val preferences = PreferenceManager.getDefaultSharedPreferences(activity)
    private val studyModeChanged = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> refresh() }
    /** The reader opened the folded bar (during a review). */
    private var opened = false
    /** The bar's own background, taken away while it is folded into its button. */
    private val fullBackground = bar.root.background

    init {
        // Over the navigation bar: keep the tools clear of it.
        ViewCompat.setOnApplyWindowInsetsListener(bar.root) { view, insets ->
            val bottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars() or WindowInsetsCompat.Type.ime()).bottom
            view.updatePadding(bottom = bottom + (4 * view.resources.displayMetrics.density).toInt())
            insets
        }
        bar.studyPageToolGroup.check(R.id.studyPageScroll)
        bar.studyPageToolGroup.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked || checkedId == R.id.studyPageScroll) return@addOnButtonCheckedListener
            val tool = when (checkedId) {
                R.id.studyPageHighlighter -> AnnotationCanvasView.Mode.HIGHLIGHTER
                R.id.studyPageEraser -> AnnotationCanvasView.Mode.ERASER
                R.id.studyPageNumber -> AnnotationCanvasView.Mode.NUMBER
                else -> AnnotationCanvasView.Mode.PEN
            }
            // The hand stays the reader's tool: the page opens to be marked up, and the bar is ready again after.
            bar.studyPageToolGroup.check(R.id.studyPageScroll)
            markUp(tool)
        }
        bar.studyPageSend.setOnClickListener { sendAsIs() }
        bar.studyPageExpand.setOnClickListener {
            opened = true
            refresh()
        }
        bar.studyPageCollapse.setOnClickListener { fold() }
        preferences.registerOnSharedPreferenceChangeListener(studyModeChanged)
        refresh()
    }

    /** True while the review's before step is asked: the page needs the room, the bar is back at the answer. */
    var steppedAside = false
        set(value) {
            if (field == value) return
            field = value
            refresh()
        }

    /** True while a review card is on screen: the bar is folded into its button unless [opened]. */
    var inReview = false
        set(value) {
            if (field == value) return
            field = value
            // Each review starts folded.
            opened = false
            refresh()
        }


    /** Shown while the agent tools under the page are on and a PDF is open, unless [steppedAside]; folded during a review. */
    fun refresh() {
        bar.root.visibility = View.GONE
        val folded = inReview && !opened
        bar.studyPageFull.visibility = if (folded) View.GONE else View.VISIBLE
        bar.studyPageCollapsedRow.visibility = if (folded) View.VISIBLE else View.GONE
        bar.studyPageCollapse.visibility = if (inReview) View.VISIBLE else View.GONE
        // Folded, only the button takes touches: the page beside it stays usable.
        bar.root.background = if (folded) null else fullBackground
        bar.root.isClickable = !folded
    }

    private fun fold() {
        if (!opened) return
        hideKeyboard()
        opened = false
        refresh()
    }

    fun release() = preferences.unregisterOnSharedPreferenceChangeListener(studyModeChanged)

    private fun comment(): String? = bar.studyPageCommentField.text?.toString()?.trim()?.takeIf(String::isNotEmpty)

    /**
     * The comment field's text while the user sees the field (the bar shown and not folded into its
     * button), for a reading overlay mark's Ask About This; null when there is no field to see.
     */
    fun visibleComment(): String? {
        if (bar.root.visibility != View.VISIBLE || bar.studyPageFull.visibility != View.VISIBLE) return null
        return bar.studyPageCommentField.text?.toString().orEmpty()
    }

    /** The comment went with a page another way (Ask About This): the field empties as after Send. */
    fun clearComment() {
        hideKeyboard()
        bar.studyPageCommentField.text = null
        fold()
    }

    private fun markUp(tool: AnnotationCanvasView.Mode) {
        val page = currentPage() ?: return
        if (busy) return
        busy = true
        openStudyPageInAgentNotes(activity, page, tool, comment()) {
            hideKeyboard()
            bar.studyPageCommentField.text = null
            fold()
        }
        busy = false
    }

    private fun sendAsIs() {
        val page = currentPage() ?: return
        if (busy) return
        busy = true
        bar.studyPageSend.isEnabled = false
        val message = comment()
        activity.lifecycleScope.launch {
            val sent = withContext(Dispatchers.IO) { StudyPages.send(activity, page, message) }
            busy = false
            bar.studyPageSend.isEnabled = true
            if (sent) {
                hideKeyboard()
                bar.studyPageCommentField.text = null
                fold()
                // Listens for the answer for 30 minutes, unless push delivers it anyway.
                AgentStudyListenerService.start(activity)
            }
            Toast.makeText(activity, if (sent) R.string.agent_note_sent else R.string.agent_note_page_send_failed, Toast.LENGTH_SHORT).show()
        }
    }

    private fun hideKeyboard() {
        val field = bar.studyPageCommentField
        if (!field.hasFocus()) return
        activity.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(field.windowToken, 0)
        field.clearFocus()
    }
}
