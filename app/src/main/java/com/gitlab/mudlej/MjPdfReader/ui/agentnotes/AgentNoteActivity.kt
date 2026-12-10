// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.agentnotes

import android.app.ActivityManager
import android.net.Uri
import com.gitlab.mudlej.MjPdfReader.ui.home.HomeActivity
import com.gitlab.mudlej.MjPdfReader.ui.reader.AGENT_NOTE_TAB_SCHEME
import com.gitlab.mudlej.MjPdfReader.ui.reader.CurrentDocumentSnapshot
import com.gitlab.mudlej.MjPdfReader.ui.reader.DocumentTabsHost
import com.gitlab.mudlej.MjPdfReader.ui.reader.OpenDocumentTabsController
import android.app.Application
import android.content.Context
import android.content.ActivityNotFoundException
import android.content.Intent
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNoteLink
import com.gitlab.mudlej.MjPdfReader.data.sync.ThoughtsLocalStore
import com.gitlab.mudlej.MjPdfReader.ui.links.EXTRA_REMOTE_PDF_LINK
import com.gitlab.mudlej.MjPdfReader.ui.links.installedRemotePdf
import com.gitlab.mudlej.MjPdfReader.ui.links.parseRemotePdfLink
import com.gitlab.mudlej.MjPdfReader.ui.reader.MainActivity
import com.gitlab.mudlej.MjPdfReader.ui.reader.navigation.AgentNotePlace
import com.gitlab.mudlej.MjPdfReader.ui.reader.navigation.EXTRA_AGENT_NOTE_PLACE
import com.gitlab.mudlej.MjPdfReader.ui.reader.navigation.ReaderNoteHistory
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Bundle
import android.util.Log
import android.view.Menu
import androidx.appcompat.widget.TooltipCompat
import android.view.MenuItem
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.constraintlayout.widget.ConstraintSet
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.Lifecycle
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.gitlab.mudlej.MjPdfReader.R
import com.gitlab.mudlej.MjPdfReader.core.ui.AppSnackbar
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNote
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.agentNoteAnswered
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNoteAnswered
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNoteDraft
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNoteInbox
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNoteUnseen
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNoteCoverer
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AGENT_NOTE_ANSWER_BY_CAPABILITY
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNoteAgent
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNoteListening
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNoteListeningAnswer
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNoteListeningCache
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNoteReplySources
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNoteStore
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNoteServerCapabilities
import com.gitlab.mudlej.MjPdfReader.data.serveragent.ServerAgent
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNoteWake
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNotesHttpException
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNoteNotifier
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNotes
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentStudyListenerService
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AGENT_NOTE_REPLY_PHOTO_LISTS_CAPABILITY
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNoteReplyPhotoMeta
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AnnotationDocument
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.LocalAgentNoteReply
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.agentNoteReplyForConversation
import com.gitlab.mudlej.MjPdfReader.data.Preferences
import com.gitlab.mudlej.MjPdfReader.data.glasses.GlassesCamera
import com.gitlab.mudlej.MjPdfReader.data.glasses.GlassesCameraException
import com.gitlab.mudlej.MjPdfReader.data.glasses.GlassesCameraProblem
import com.gitlab.mudlej.MjPdfReader.data.glasses.GlassesPhoto
import androidx.preference.PreferenceManager
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.agentNoteSampleSize
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.arrowNotes
import com.gitlab.mudlej.MjPdfReader.databinding.ActivityAgentNoteBinding
import com.gitlab.mudlej.MjPdfReader.ui.agents.AgentConversationLinks
import com.google.android.material.color.MaterialColors
import com.google.android.material.snackbar.Snackbar
import com.google.gson.JsonObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the note screen shows. */
sealed interface AgentNoteScreenState {
    data object Loading : AgentNoteScreenState
    data class Failed(val message: String) : AgentNoteScreenState
    class Ready(
        val note: AgentNote,
        val bitmap: Bitmap,
        val document: AnnotationDocument,
        val readOnly: Boolean,
        /** Read-only reply: its comment. */
        val replyMessage: String? = null,
        /** Read-only reply: what the answering agent was allowed to use, when the reply says. */
        val replySources: AgentNoteReplySources? = null,
    ) : AgentNoteScreenState
    /**
     * A reply on its way: [takingPicture] while Send with picture waits for the glasses' photo, then
     * while it is saved and sent. The note stays usable meanwhile (the reply took the drawing and
     * comment as they were when Send was pressed); only Send waits.
     */
    class Sending(val ready: Ready, val takingPicture: Boolean = false) : AgentNoteScreenState
    /**
     * A reply went out (or is queued): the note stays open, drawings kept, ready for another reply.
     * [listening]: whether an agent heard it (the server's answer); [comment] is what was sent;
     * [wake]: the session a reply waker wakes for it (the same answer).
     */
    class Sent(
        val ready: Ready,
        val delivered: Boolean,
        val listening: AgentNoteListening = AgentNoteListening.UNKNOWN,
        val comment: String? = null,
        val coverer: AgentNoteCoverer? = null,
        val wake: AgentNoteWake? = null,
        /** The glasses' picture sent with the reply (Send with picture), shown on request; null without one. */
        val photo: ByteArray? = null,
    ) : AgentNoteScreenState
}

/** What the note screen says when Send with picture got no picture (nothing was sent). */
fun agentNotePictureProblemText(problem: GlassesCameraProblem): Int = when (problem) {
    GlassesCameraProblem.NOT_SET_UP -> R.string.agent_note_picture_not_set_up
    GlassesCameraProblem.NOT_CONNECTED -> R.string.agent_note_picture_not_connected
    GlassesCameraProblem.NOT_ALLOWED -> R.string.agent_note_picture_not_allowed
    GlassesCameraProblem.CAMERA_BUSY -> R.string.agent_note_picture_busy
    GlassesCameraProblem.NO_PHOTO -> R.string.agent_note_picture_no_photo
}

/** The subtitle after Send: queued, or sent and whether an agent hears it. */
fun agentNoteSentStatus(delivered: Boolean, listening: AgentNoteListening): Int = when {
    !delivered -> R.string.agent_note_queued
    listening == AgentNoteListening.LISTENING -> R.string.agent_note_sent_waiting
    listening == AgentNoteListening.NOT_LISTENING -> R.string.agent_note_sent_not_listening
    else -> R.string.agent_note_sent_plain
}

/** Holds the decoded note and the strokes across rotation; the draft file covers process death. */
class AgentNoteViewModel(application: Application) : AndroidViewModel(application) {
    private val mutableState = MutableStateFlow<AgentNoteScreenState>(AgentNoteScreenState.Loading)
    val state: StateFlow<AgentNoteScreenState> = mutableState
    private var started = false

    private val mutableListening = MutableStateFlow(AgentNoteListening.UNKNOWN)
    /** Whether the agent that sent the note listens for the reply (last answer; UNKNOWN until one, or offline). */
    val listening: StateFlow<AgentNoteListening> = mutableListening
    private val mutableCoverer = MutableStateFlow<AgentNoteCoverer?>(null)
    /** Who answers a reply while [listening] (the sender's agent, a topic owner or the reply agent); null when unnamed. */
    val coverer: StateFlow<AgentNoteCoverer?> = mutableCoverer
    private val mutableAnswer = MutableStateFlow<AgentNoteListeningAnswer?>(null)
    /** The server's last answer about who listens, with the user's choice and the agents to choose from; null before any. */
    val answer: StateFlow<AgentNoteListeningAnswer?> = mutableAnswer
    private val mutableCanChangeAnswerer = MutableStateFlow(false)
    /** Whether the server lets the user choose who answers ([AGENT_NOTE_ANSWER_BY_CAPABILITY]). */
    val canChangeAnswerer: StateFlow<Boolean> = mutableCanChangeAnswerer
    private val mutableServerReachable = MutableStateFlow(true)
    /** False once a request about who listens did not reach the server, until one does; "Change" needs the server. */
    val serverReachable: StateFlow<Boolean> = mutableServerReachable

    private fun showAnswer(answer: AgentNoteListeningAnswer) {
        mutableCoverer.value = answer.coverer
        mutableListening.value = answer.state
        mutableAnswer.value = answer
    }

    /**
     * Follows whether an agent listens for replies to [noteId] until the caller is cancelled (its
     * screen is no longer visible): the answer kept for the note during the last minute or the
     * server's at once, then the server's every minute ([AgentNoteListeningCache.follow]). Keeps
     * the last answer when offline.
     */
    suspend fun followListening(noteId: String) {
        val app = getApplication<Application>()
        // Asked once per server and kept: an older server shows the line without "Change".
        suspend fun learnWhetherTheChoiceIsOffered() = withContext(Dispatchers.IO) {
            runCatching {
                AgentNoteServerCapabilities.shared.has(AGENT_NOTE_ANSWER_BY_CAPABILITY, AgentNotes.api(app)::capabilities)
            }.onSuccess { mutableCanChangeAnswerer.value = it }
        }
        kotlinx.coroutines.coroutineScope {
            // Beside the first answer, which may be a kept one that asks the server nothing.
            launch { learnWhetherTheChoiceIsOffered() }
            AgentNoteListeningCache.shared.follow(
                noteId,
                ask = {
                    withContext(Dispatchers.IO) { AgentNotes.api(app).listeningAnswer(noteId) }.also {
                        mutableServerReachable.value = true
                        if (!mutableCanChangeAnswerer.value) learnWhetherTheChoiceIsOffered()
                    }
                },
                show = ::showAnswer,
                failed = {
                    if (it !is AgentNotesHttpException) mutableServerReachable.value = false
                    Log.i(AgentNotes.TAG, "listening check failed: ${it.javaClass.simpleName}")
                },
            )
        }
    }

    /**
     * Sends the user's choice of who answers replies to [noteId] ([agent]; null is automatic). The
     * line and the answer kept for the note follow the server's answer. Returns the failure, or
     * null: after a failure the choice is as it was.
     */
    suspend fun chooseAnswerer(noteId: String, agent: AgentNoteAgent?): Exception? {
        val app = getApplication<Application>()
        return try {
            showAnswer(withContext(Dispatchers.IO) {
                AgentNoteListeningCache.shared.choose(noteId, agent) { AgentNotes.api(app).setAnswerBy(noteId, it) }
            })
            mutableServerReachable.value = true
            null
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: Exception) {
            Log.i(AgentNotes.TAG, "answer-by choice failed: ${error.javaClass.simpleName}")
            // A transport failure means the server cannot be reached now; a refusal does not.
            if (error !is AgentNotesHttpException) mutableServerReachable.value = false
            error
        }
    }

    /**
     * A picture added to the message with +: from the glasses, the phone's
     * camera or the gallery. It shows over the comment, and in the big area when tapped, to draw on ([document]);
     * Send sends it with the note and the comment.
     */
    internal class Attachment(val id: String, val photo: GlassesPhoto, val bitmap: Bitmap, val document: AnnotationDocument)

    private val mutableAttachments = MutableStateFlow<List<Attachment>>(emptyList())
    /** The pictures of the message, in the order they were added. */
    internal val attachments: StateFlow<List<Attachment>> = mutableAttachments
    /** The picture in the big area, to draw on; null for the note. */
    internal val shownAttachment = MutableStateFlow<String?>(null)
    /** While the glasses take a picture for the message. */
    internal val takingGlassesPicture = MutableStateFlow(false)
    /** Set when a picture for the message could not be read. */
    internal val pictureUnreadable = MutableStateFlow(false)

    /** Whether one more picture fits in the message ([MAX_ATTACHMENTS]). */
    internal fun canAddPicture() =
        mutableAttachments.value.size + (if (takingGlassesPicture.value) 1 else 0) < MAX_ATTACHMENTS

    /** Adds [photo] to the message and shows it in the big area; false when it cannot be read. Off the main thread. */
    internal fun addPicture(photo: GlassesPhoto): Boolean {
        val bitmap = decodeBytesBounded(photo.bytes, MAX_ATTACHMENT_PIXELS) ?: return false
        val attachment = Attachment(UUID.randomUUID().toString(), photo, bitmap, AnnotationDocument(bitmap.width, bitmap.height))
        mutableAttachments.update { it + attachment }
        shownAttachment.value = attachment.id
        return true
    }

    internal fun removePicture(id: String) {
        mutableAttachments.update { list -> list.filterNot { it.id == id } }
        if (shownAttachment.value == id) shownAttachment.value = null
    }

    /**
     * Hold Send › Send with a phone photo or a gallery picture (the send buttons from before, on a
     * hold): the message goes as soon as the picture is in; cleared when none comes.
     */
    internal var sendWithNextPicture = false
    /** Set when the message went by itself once its glasses picture came (hold Send › Send with a glasses picture). */
    internal val sentWithPicture = MutableStateFlow(false)
    /** Whether the last glasses picture was to be sent at once, so Try again does the same. */
    private var glassesThenSend = false

    /**
     * The glasses take a picture for the message; [thenSend]: the message goes once it is in (hold Send › Send with a
     * glasses picture). [pictureFailure] says why when none comes; then nothing is sent.
     */
    internal fun addGlassesPicture(thenSend: Boolean = glassesThenSend) {
        if (takingGlassesPicture.value || !canAddPicture()) return
        glassesThenSend = thenSend
        takingGlassesPicture.value = true
        val app = getApplication<Application>()
        AgentNotes.ioScope.launch {
            try {
                if (!addPicture(glassesCamera(app).takePhoto())) pictureUnreadable.value = true
                else if (thenSend) viewModelScope.launch {
                    takingGlassesPicture.value = false
                    if (send()) sentWithPicture.value = true
                }
            } catch (error: GlassesCameraException) {
                Log.w(AgentNotes.TAG, "glasses picture failed: ${error.problem}")
                pictureFailure.value = error.problem
            } catch (error: Exception) {
                Log.w(AgentNotes.TAG, "glasses picture failed: ${error.javaClass.simpleName}")
                pictureUnreadable.value = true
            } finally {
                takingGlassesPicture.value = false
            }
        }
    }

    var message = ""
    var messageDirty = false
    /** A page from the reader: the session it is sent to (Answered by), or null for any agent (the waker's choice). */
    internal var pageSession: SendToAgent.Recipient? = null
    /** A session picture: the new session chosen on its chip, when it is not the one it was taken for. */
    internal var sessionStart: StudySessionStart.Start? = null
    /**
     * A page from the reader or an agent note: a new session chosen on its chip; Send starts it with this note, as
     * hold Send does, and the chip goes back.
     */
    internal var replyStart: StudySessionStart.Start? = null
    /** A note opens in Scroll, so one finger moves through it until a drawing tool is picked. */
    var mode = AnnotationCanvasView.Mode.SCROLL
    var color = INK

    /** The tool and comment a page from the reader opens with; ignored once the note has loaded. */
    fun startWith(tool: AnnotationCanvasView.Mode?, comment: String?) {
        if (started) return
        tool?.let { mode = it }
        if (!comment.isNullOrBlank()) {
            message = comment
            messageDirty = true
        }
    }

    fun load(noteId: String, replyId: String?) {
        if (started) return
        started = true
        AgentNotes.ioScope.launch {
            mutableState.value = try {
                loadState(noteId, replyId)
            } catch (error: Exception) {
                Log.w(AgentNotes.TAG, "agent note load failed: ${error.javaClass.simpleName}")
                AgentNoteScreenState.Failed(
                    getApplication<Application>().getString(
                        if (error is IOException) R.string.agent_note_load_failed_offline else R.string.agent_note_load_failed,
                    ),
                )
            }
        }
    }

    private fun loadState(noteId: String, replyId: String?): AgentNoteScreenState.Ready {
        val app = getApplication<Application>()
        val store = AgentNotes.store(app)
        var note = store.note(noteId)
        if (note == null || store.imageFile(noteId) == null) {
            val api = AgentNotes.api(app)
            note = api.note(noteId)
            store.saveNote(note, api.downloadImage(note))
        }
        if (replyId != null) {
            val file = store.replyImageFile(replyId)
            if (!file.isFile) {
                val api = AgentNotes.api(app)
                val reply = note.replies.firstOrNull { it.replyId == replyId }
                    ?: api.note(noteId).replies.first { it.replyId == replyId }
                store.saveDownloadedReply(reply, api.downloadReplyImage(reply))
            }
            val decoded = decodeBounded(file)
            val local = store.reply(replyId)
            val fromServer = note.replies.firstOrNull { it.replyId == replyId }
            return AgentNoteScreenState.Ready(
                note, decoded.bitmap, AnnotationDocument(decoded.bitmap.width, decoded.bitmap.height), true,
                local?.message ?: fromServer?.message, local?.sourcesChoice ?: fromServer?.sourcesChoice,
            )
        }
        val decoded = decodeBounded(requireNotNull(store.imageFile(noteId)))
        val bitmap = decoded.bitmap
        val draft = store.draft(noteId)?.let(AgentNoteDraft::fromJson)
        val restored = draft?.let { runCatching { AnnotationDocument.fromJson(it.strokesJson) }.getOrNull() }?.let {
            if (it.imageWidth == bitmap.width && it.imageHeight == bitmap.height) it
            else it.scaledTo(bitmap.width, bitmap.height, decoded.sourceWidth, decoded.sourceHeight)
        }
        // The draft keeps the comment and drawing, not the tool: a note always opens with the hand, so a finger
        // scrolls instead of drawing, unless a page from the reader brought its tool (startWith).
        if (draft != null) message = draft.message
        val document = restored ?: AnnotationDocument(bitmap.width, bitmap.height, decoded.sourceWidth, decoded.sourceHeight)
        document.markSaved()
        if (note.openedAt == null && !note.isPhonePage) {
            AgentNotes.ioScope.launch {
                runCatching { AgentNotes.api(app).receipt(noteId, "opened") }
                    .onSuccess { store.updateNote(it) }
                    .onFailure { Log.i(AgentNotes.TAG, "opened receipt failed: ${it.javaClass.simpleName}") }
            }
        }
        return AgentNoteScreenState.Ready(note, bitmap, document, false)
    }

    /** Keeps the strokes (and comment, tool) on disk until sent. */
    fun saveDraft() {
        val ready = currentReady() ?: return
        if (ready.readOnly || (!ready.document.dirty && !messageDirty)) return
        val noteId = ready.note.noteId
        val store = AgentNotes.store(getApplication())
        if (ready.document.isEmpty && message.isBlank()) {
            AgentNotes.ioScope.launch { store.clearDraft(noteId) }
        } else {
            val json = AgentNoteDraft(ready.document.toJson(), message, mode.name.lowercase(),
                AnnotationDocument.colorHex(color)).toJson()
            AgentNotes.ioScope.launch { runCatching { store.saveDraft(noteId, json) } }
        }
        ready.document.markSaved()
        messageDirty = false
    }

    /** Renders the composite, queues the reply in the outbox, and posts it. */
    private fun currentReady(): AgentNoteScreenState.Ready? = when (val state = mutableState.value) {
        is AgentNoteScreenState.Ready -> state
        is AgentNoteScreenState.Sent -> state.ready
        // Drawing goes on while a reply is on its way: its draft is kept like any other.
        is AgentNoteScreenState.Sending -> state.ready
        else -> null
    }

    /**
     * Sends the reply, with the pictures added with + ([attachments]), each as drawn on. It runs in the background:
     * the reply takes the drawing, the comment and the pictures as they are now (the message box empties at once),
     * and the note stays usable while the reply is sent. When it cannot be sent the comment and pictures come back
     * unless new ones were added. Whether a send started.
     */
    internal fun send(newSession: StudySessionStart.Start? = null): Boolean {
        // One reply at a time: Send waits while the previous one is on its way.
        if (mutableState.value is AgentNoteScreenState.Sending) return false
        val ready = currentReady() ?: return false
        if (ready.readOnly) return false
        val chosenStart = replyStart.takeIf { newSession == null && !ready.note.isSessionPicture }
        val startNew = newSession ?: chosenStart
        // The pictures with what is drawn on each now (drawing on goes into the next message, not this one).
        val added = mutableAttachments.value
        val pictures = added.map { attachment ->
            attachment to (runCatching { AnnotationDocument.fromJson(attachment.document.toJson()) }.getOrNull() ?: attachment.document)
        }
        mutableAttachments.value = emptyList()
        shownAttachment.value = null
        mutableState.value = AgentNoteScreenState.Sending(ready)
        val app = getApplication<Application>()
        val comment = message.trim().takeIf(String::isNotEmpty)
        val strokes = ready.document.toJson()
        val revision = ready.document.revision
        val strokeCount = ready.document.strokes.size
        val markerCount = ready.document.markers.size
        // The drawing as it is now: drawing on goes into the next reply, not this one.
        val drawing = runCatching { AnnotationDocument.fromJson(strokes) }.getOrNull()?.takeIf {
            it.imageWidth == ready.document.imageWidth && it.imageHeight == ready.document.imageHeight
        } ?: ready.document
        // The comment goes with this reply; the field is free for the next one at once.
        message = ""
        messageDirty = false
        /** The screen still shows this note (it may have moved on while the reply was on its way). */
        fun stillShown() = currentReady() === ready
        /**
         * The reply holds the drawing: its draft goes, unless more was drawn or typed while it was on
         * its way (that stays a draft, saved as usual).
         */
        fun settleDraft(store: AgentNoteStore) {
            if (ready.document.revision != revision || message.isNotBlank()) return
            store.clearDraft(ready.note.noteId)
            ready.document.markSaved()
        }
        /** Nothing was sent: the comment and pictures come back unless new ones were added meanwhile. */
        fun keepComment() {
            if (comment != null && message.isBlank()) {
                message = comment
                messageDirty = true
            }
            if (added.isNotEmpty() && mutableAttachments.value.isEmpty()) mutableAttachments.value = added
        }
        AgentNotes.ioScope.launch {
            val result = try {
                // Each picture as drawn on; one with nothing drawn on it as it came.
                val shots = pictures.map { (attachment, drawing) ->
                    if (drawing.isEmpty) attachment.bitmap else AnnotationCanvasView.renderComposite(attachment.bitmap, drawing)
                }
                val photos = added.map { it.photo }
                val composite = AnnotationCanvasView.renderComposite(ready.bitmap, drawing)
                val png = ByteArrayOutputStream().use { output ->
                    composite.compress(Bitmap.CompressFormat.PNG, 100, output)
                    output.toByteArray()
                }
                if (startNew != null) {
                    // Hold Send › a new session, or a new session chosen on the chip: the note as
                    // it is now, with the drawing, the comment and a picture if one was taken, is the first page of a
                    // new session started as chosen there; the note gets no reply.
                    val pageId = UUID.randomUUID().toString()
                    val image = if (shots.isEmpty()) composite else stackPictures(listOf(composite) + shots).also {
                        composite.recycle()
                    }
                    val asJpeg = shots.isNotEmpty() || ready.note.mediaType.equals("image/jpeg", ignoreCase = true)
                    val pageBytes = if (!asJpeg) png else ByteArrayOutputStream().use { output ->
                        image.compress(Bitmap.CompressFormat.JPEG, StudySessionStart.PICTURE_JPEG_QUALITY, output)
                        output.toByteArray()
                    }
                    val pictureLine = pagePictureLine(photos.map { it.capture })
                    val pref = Preferences(PreferenceManager.getDefaultSharedPreferences(app))
                    val page = AgentNote(
                        noteId = pageId,
                        createdAt = java.time.Instant.now().toString(),
                        title = ready.note.title,
                        message = StudySessionStart.noteMessage(StudyModeControls.studyModePrompt(pref), pageId,
                            ready.note.title, ready.note.shownMessage, comment, pictureLine),
                        mediaType = if (asJpeg) "image/jpeg" else "image/png",
                        imageWidth = image.width,
                        imageHeight = image.height,
                        imageBytes = pageBytes.size.toLong(),
                        origin = StudySessionStart.pictureOrigin(startNew.agent, startNew.where).apply {
                            comment?.let { addProperty("comment", it) }
                        },
                    )
                    image.recycle()
                    val created = try {
                        AgentNotes.api(app).createNote(page, pageBytes, strokeCount)
                    } catch (error: IOException) {
                        Log.w(AgentNotes.TAG, "new session page not sent: ${error.javaClass.simpleName}")
                        if (stillShown()) {
                            keepComment()
                            mutableState.value = ready
                            pageSendFailure.value = true
                        }
                        return@launch
                    }
                    val store = AgentNotes.store(app)
                    store.saveNote(created, pageBytes)
                    settleDraft(store)
                    Log.i(AgentNotes.TAG, "new session page sent bytes=${pageBytes.size} strokes=$strokeCount")
                    // The chip's choice is used: the next reply goes as the chip says by default again.
                    if (chosenStart != null && replyStart == chosenStart) replyStart = null
                    if (stillShown()) {
                        mutableState.value = ready
                        newSessionSent.value = startNew
                    }
                    return@launch
                }
                if (ready.note.isPhonePage) {
                    // A page from the reader: Send creates a note from this phone (each later Send a new one).
                    // The pictures added with + go under the page; with a session chosen, the page is that
                    // session's (agent-notes.md, "Pages sent to one session").
                    val first = ready.note.isUnsentPhonePage
                    val image = if (shots.isEmpty()) composite else stackPictures(listOf(composite) + shots).also {
                        composite.recycle()
                    }
                    val session = pageSession
                    val pageId = if (first) ready.note.noteId else UUID.randomUUID().toString()
                    val pageMessage = listOfNotNull(comment, pagePictureLine(photos.map { it.capture }))
                        .joinToString("\n").ifEmpty { null }
                    // A glasses picture that starts a session (6 Dec 2026): its first Send carries the session's prompt
                    // (the comment is kept in the origin, to show) and goes to no existing session; a later Send is an
                    // ordinary page, starting nothing.
                    // One sent to a running session chosen on its chip is an ordinary page of that session.
                    val sessionPicture = ready.note.isSessionPicture
                    val startsSession = sessionPicture && first && session == null
                    val start = sessionStart
                    val pageOrigin = when {
                        !sessionPicture -> ready.note.origin
                        startsSession -> (if (start == null) ready.note.origin?.deepCopy() else StudySessionStart.withStart(ready.note.origin, start))
                            ?.apply { comment?.let { addProperty("comment", it) } }
                        else -> JsonObject().apply { addProperty("kind", AgentNote.PHONE_PAGE) }
                    }
                    // A glasses picture goes as JPEG, full size: a PNG of a 3264×2448 photo would be about 15 MB. So
                    // does a page with pictures under it. A blank page alone stays PNG: text on white.
                    val asJpeg = (sessionPicture && !ready.note.isSessionCard) || shots.isNotEmpty()
                    val pageBytes = when {
                        image === composite && !asJpeg -> png
                        !asJpeg -> ByteArrayOutputStream().use { output ->
                            image.compress(Bitmap.CompressFormat.PNG, 100, output)
                            output.toByteArray()
                        }
                        else -> jpeg(image)
                    }
                    val page = ready.note.copy(
                        noteId = pageId,
                        mediaType = if (asJpeg) "image/jpeg" else "image/png",
                        imageBytes = pageBytes.size.toLong(),
                        message = if (startsSession) {
                            val pref = Preferences(PreferenceManager.getDefaultSharedPreferences(app))
                            StudySessionStart.pictureMessage(StudyModeControls.studyModePrompt(pref), pageId, pageMessage,
                                card = ready.note.isSessionCard)
                        } else pageMessage,
                        imageWidth = image.width, imageHeight = image.height,
                        origin = if (session == null || startsSession) pageOrigin else (pageOrigin?.deepCopy() ?: JsonObject()).apply {
                            addProperty("conversation_id", session.sessionId)
                        },
                    )
                    image.recycle()
                    val created = try {
                        AgentNotes.api(app).createNote(page, pageBytes, strokeCount)
                    } catch (error: IOException) {
                        Log.w(AgentNotes.TAG, "page note not sent: ${error.javaClass.simpleName}")
                        if (stillShown()) {
                            keepComment()
                            mutableState.value = ready
                            pageSendFailure.value = true
                        }
                        return@launch
                    }
                    val store = AgentNotes.store(app)
                    if (first) store.updateNote(created)
                    settleDraft(store)
                    Log.i(AgentNotes.TAG, "page note sent bytes=${png.size} strokes=$strokeCount")
                    if (stillShown()) mutableState.value = AgentNoteScreenState.Sent(ready, delivered = true)
                    return@launch
                }
                // Each picture as it came when nothing is drawn on it (and it is not too large), else as drawn on.
                fun asSent(index: Int): GlassesPhoto {
                    val (attachment, drawing) = pictures[index]
                    val original = attachment.photo
                    return if (drawing.isEmpty && original.bytes.size <= MAX_ORIGINAL_PHOTO_BYTES) original
                    else GlassesPhoto(jpeg(shots[index]), original.capture)
                }
                // Several pictures go apart where the server takes several photos with a reply,
                // else one under the other in one picture; one picture goes as it came.
                val apart = pictures.size > 1 && runCatching {
                    AgentNoteServerCapabilities.shared.has(AGENT_NOTE_REPLY_PHOTO_LISTS_CAPABILITY, AgentNotes.api(app)::capabilities)
                }.getOrDefault(false)
                val sentPhotos: List<GlassesPhoto> = when {
                    pictures.isEmpty() -> emptyList()
                    pictures.size == 1 && pictures[0].second.isEmpty -> listOf(pictures[0].first.photo)
                    apart -> pictures.indices.map(::asSent)
                    else -> listOf(GlassesPhoto(
                        jpeg(if (shots.size == 1) shots[0] else stackPictures(shots)),
                        photos.joinToString(",") { it.capture }.take(MAX_CAPTURE_CHARACTERS),
                    ))
                }
                val photo = sentPhotos.firstOrNull()
                val local = LocalAgentNoteReply(
                    replyId = UUID.randomUUID().toString(),
                    noteId = ready.note.noteId,
                    createdAtMillis = System.currentTimeMillis(),
                    mediaType = "image/png",
                    imageWidth = composite.width,
                    imageHeight = composite.height,
                    strokeCount = strokeCount,
                    message = comment,
                    sent = false,
                    photoMediaType = photo?.mediaType,
                    photoCapture = photo?.capture,
                    morePhotos = sentPhotos.drop(1).map { AgentNoteReplyPhotoMeta(it.mediaType, it.capture) },
                    // What an agent may use is chosen when its session starts (New session), not per reply.
                    sources = null,
                )
                composite.recycle()
                val store = AgentNotes.store(app)
                store.queueReply(local, png, strokes, photo?.bytes, sentPhotos.drop(1).map { it.bytes })
                settleDraft(store)
                Log.i(AgentNotes.TAG, "agent note reply queued bytes=${png.size} strokes=$strokeCount markers=$markerCount " +
                    "photos=${sentPhotos.map { it.bytes.size }}")
                val server = AgentNotes.sync(app).sendReply(local)
                if (server != null && (server.listening != AgentNoteListening.UNKNOWN || server.wake != null)) {
                    mutableCoverer.value = server.coverer
                    mutableListening.value = server.listening
                    // What the server said when it took the reply is the newest answer for this note.
                    AgentNoteListeningCache.shared.keepAfterReply(ready.note.noteId, server.listening, server.coverer, server.wake)
                        ?.let { mutableAnswer.value = it }
                }
                AgentNoteScreenState.Sent(ready, server != null, server?.listening ?: AgentNoteListening.UNKNOWN, comment,
                    server?.coverer, server?.wake, photo?.bytes)
            } catch (error: Exception) {
                // Rendering or saving failed (memory, disk): nothing was queued; stay on the note.
                Log.w(AgentNotes.TAG, "agent note reply could not be saved: ${error.javaClass.simpleName}")
                null
            }
            if (!stillShown()) return@launch
            if (result != null) {
                mutableState.value = result
            } else {
                keepComment()
                mutableState.value = ready
                sendFailure.value = true
            }
        }
        return true
    }

    /** Set when saving the reply itself failed (not a network failure). */
    val sendFailure = MutableStateFlow(false)
    /** Set when Send with picture got no picture from the glasses; nothing was sent. */
    val pictureFailure = MutableStateFlow<GlassesCameraProblem?>(null)

    private fun glassesCamera(app: Application) = GlassesCamera(
        baseUrl = { Preferences(PreferenceManager.getDefaultSharedPreferences(app)).getGlassesCameraUrl() },
        log = { Log.i(AgentNotes.TAG, it) },
    )
    /** Set when a page from the reader could not reach the server; the marks and comment are kept. */
    val pageSendFailure = MutableStateFlow(false)
    /** Set when the note went to a new session (hold Send): the session that starts with it. */
    internal val newSessionSent = MutableStateFlow<StudySessionStart.Start?>(null)

    class Decoded(val bitmap: Bitmap, val sourceWidth: Int, val sourceHeight: Int)

    companion object {
        /** The one drawing colour, black (0xRRGGBB); the screen has no colour choice. */
        const val INK = 0x000000
        const val MAX_DECODED_PIXELS = 12_000_000L
        /** At most this many pictures go with one message. */
        const val MAX_ATTACHMENTS = 4
        /** A picture of the message is decoded to at most this many pixels: four of them stay light, and sharp enough. */
        const val MAX_ATTACHMENT_PIXELS = 4_000_000L
        /** The server takes images up to this many pixels a side (agent-notes.md, "Reply photos"). */
        const val MAX_PICTURE_SIDE = 8192
        /** A picture sent apart goes as it came up to this size; a larger one is sent at its decoded size. */
        private const val MAX_ORIGINAL_PHOTO_BYTES = 3 * 1024 * 1024
        /** The server takes a photo's capture name up to this many characters. */
        const val MAX_CAPTURE_CHARACTERS = 128
        private const val STACK_GAP = 16

        fun decodeBytesBounded(bytes: ByteArray, maxPixels: Long): Bitmap? {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            val options = BitmapFactory.Options().apply {
                inSampleSize = agentNoteSampleSize(bounds.outWidth, bounds.outHeight, maxPixels)
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        }

        /**
         * [images] one under the other on white, [STACK_GAP] apart, each as wide as the first; all scaled down when
         * that would be taller than the server takes ([MAX_PICTURE_SIDE]).
         */
        fun stackPictures(images: List<Bitmap>): Bitmap {
            val ratios = images.map { it.height.toDouble() / it.width.coerceAtLeast(1) }
            val gaps = STACK_GAP * (images.size - 1)
            var width = images.first().width.coerceIn(1, MAX_PICTURE_SIDE)
            if (width * ratios.sum() + gaps > MAX_PICTURE_SIDE) {
                width = ((MAX_PICTURE_SIDE - gaps) / ratios.sum()).toInt().coerceAtLeast(1)
            }
            val heights = ratios.map { (it * width).toInt().coerceAtLeast(1) }
            val out = Bitmap.createBitmap(width, heights.sum() + gaps, Bitmap.Config.ARGB_8888)
            val canvas = android.graphics.Canvas(out)
            canvas.drawColor(android.graphics.Color.WHITE)
            val paint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
            var top = 0
            images.forEachIndexed { index, image ->
                canvas.drawBitmap(image, null, android.graphics.Rect(0, top, width, top + heights[index]), paint)
                top += heights[index] + STACK_GAP
            }
            return out
        }

        fun jpeg(image: Bitmap): ByteArray = ByteArrayOutputStream().use { output ->
            image.compress(Bitmap.CompressFormat.JPEG, StudySessionStart.PICTURE_JPEG_QUALITY, output)
            output.toByteArray()
        }

        /**
         * The line a page or a new session's note gets for the pictures under it (by their capture names: the phone
         * camera's PHONE_, the gallery's GALLERY_, else the glasses'); null for none.
         */
        fun pagePictureLine(captures: List<String>): String? {
            fun from(capture: String) = when {
                capture.startsWith("PHONE_") -> "a photo from my phone"
                capture.startsWith(PictureSource.GALLERY_CAPTURE) -> "a picture from my phone's gallery"
                else -> "a picture from my glasses"
            }
            return when (captures.size) {
                0 -> null
                1 -> when {
                    captures[0].startsWith("PHONE_") -> PAGE_PHONE_PICTURE_LINE
                    captures[0].startsWith(PictureSource.GALLERY_CAPTURE) -> PAGE_GALLERY_PICTURE_LINE
                    else -> PAGE_PICTURE_LINE
                }
                else -> "Under the page, one under the other: " + captures.joinToString("; ", transform = ::from) + "."
            }
        }

        fun decodeBounded(file: File): Decoded {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw IllegalStateException("The note image cannot be read")
            val options = BitmapFactory.Options().apply {
                inSampleSize = agentNoteSampleSize(bounds.outWidth, bounds.outHeight, MAX_DECODED_PIXELS)
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val bitmap = BitmapFactory.decodeFile(file.path, options)
                ?: throw IllegalStateException("The note image cannot be read")
            return Decoded(bitmap, bounds.outWidth, bounds.outHeight)
        }
    }
}

/**
 * An agent note: the agent's title and message, the image to draw on (pen, highlighter, eraser,
 * numbered markers, undo/redo), a comment typed in the field under it, and Send. With [EXTRA_REPLY_ID] it shows a past reply read-only.
 */
/**
 * Agent notes, one window for all of them (launchMode singleTask): a note that arrives, or is
 * opened from the list, replaces the one on screen, and the bar's arrows step through all notes in
 * the order they were sent, whichever chat sent them. Each note keeps its own view model, so its drawing and comment stay
 * when you step away and back. The window is one tab next to the reader's documents, and shows
 * their tab strip too, so switching between the note and a PDF is one tap either way.
 */
class AgentNoteActivity : AppCompatActivity(), AnnotationCanvasView.Listener, DocumentTabsHost {
    private lateinit var binding: ActivityAgentNoteBinding
    private lateinit var viewModel: AgentNoteViewModel
    private val noteId: String get() = intent.getStringExtra(EXTRA_NOTE_ID).orEmpty()
    private val replyId: String? get() = intent.getStringExtra(EXTRA_REPLY_ID)
    private var announcedSent: AgentNoteScreenState.Sent? = null
    private var boundReady: AgentNoteScreenState.Ready? = null
    /** The note's message shows one line (true) or all of it: the user's last choice, kept for every note. */
    private var messageCollapsed = Preferences.agentNoteMessageCollapsedDefault
    /** Whether the message on screen is longer than one line, so a tap on it changes something. */
    private var messageLong = false
    /** Set while the comment field is filled from the view model, so that is not a user edit. */
    private var fillingComment = false
    private var composerOpen = false
    private var keyboardShown = false
    private var noteTitle: String? = null
    /** All notes, oldest first (the arrows' order), and this note's place in them. */
    private var conversation: List<AgentNote> = emptyList()
    private var position = -1
    /** Notes that arrived and were not opened yet, oldest first: the New note button. */
    private var waiting: List<AgentNote> = emptyList()
    private var statusText: String? = null
    private var stateJob: Job? = null
    /** The reader's tabs; this window is one of them, titled by the note on screen. */
    private var tabs: OpenDocumentTabsController? = null

    /** The note on screen, so a second arrival of it does not open it again. */
    val shownNoteId: String? get() = noteId.takeIf { replyId == null }

    /** Where the camera app saves a photo for the message (+ › Phone camera), while it is open. */
    private var phonePhotoFile: File? = null
    private val phoneCamera = registerForActivityResult(ActivityResultContracts.TakePicture()) { taken ->
        val file = phonePhotoFile
        phonePhotoFile = null
        if (file == null) return@registerForActivityResult
        if (!taken || !file.isFile || file.length() == 0L) {
            file.delete()
            viewModel.sendWithNextPicture = false
            return@registerForActivityResult
        }
        val shown = viewModel
        lifecycleScope.launch {
            val added = withContext(Dispatchers.IO) {
                try {
                    runCatching { shown.addPicture(PictureSource.phonePhoto(file)) }.getOrDefault(false)
                } finally {
                    file.delete()
                }
            }
            if (added) {
                sendIfAsked(shown)
            } else {
                shown.sendWithNextPicture = false
                AppSnackbar.make(binding.root, R.string.agent_note_picture_not_added, Snackbar.LENGTH_LONG).show()
            }
        }
    }

    /** + › Gallery: the photo picker's choices join the message, up to [AgentNoteViewModel.MAX_ATTACHMENTS]. */
    private val galleryPicker = registerForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(AgentNoteViewModel.MAX_ATTACHMENTS),
    ) { uris ->
        val shown = viewModel
        if (uris.isEmpty()) {
            shown.sendWithNextPicture = false
            return@registerForActivityResult
        }
        lifecycleScope.launch {
            var unreadable = false
            var full = false
            var any = false
            withContext(Dispatchers.IO) {
                for (uri in uris) {
                    if (!shown.canAddPicture()) {
                        full = true
                        break
                    }
                    val added = runCatching { shown.addPicture(PictureSource.galleryPhoto(this@AgentNoteActivity, uri)) }.getOrDefault(false)
                    if (added) any = true else unreadable = true
                }
            }
            if (any) sendIfAsked(shown) else shown.sendWithNextPicture = false
            when {
                unreadable -> AppSnackbar.make(binding.root, R.string.agent_note_picture_not_added, Snackbar.LENGTH_LONG).show()
                full -> AppSnackbar.make(binding.root, getString(R.string.agent_note_pictures_full, AgentNoteViewModel.MAX_ATTACHMENTS),
                    Snackbar.LENGTH_LONG).show()
            }
        }
    }

    private fun pickGalleryPictures() {
        try {
            galleryPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        } catch (_: android.content.ActivityNotFoundException) {
            viewModel.sendWithNextPicture = false
            AppSnackbar.make(binding.root, R.string.agent_note_picture_not_added, Snackbar.LENGTH_LONG).show()
        }
    }

    /** + › Phone camera: the camera app takes the photo, and it joins the message. */
    private fun takePhonePicture() {
        val file = PictureSource.cameraFile(this)
        phonePhotoFile = file
        try {
            phoneCamera.launch(FileProvider.getUriForFile(this, "$packageName.fileprovider", file))
        } catch (_: android.content.ActivityNotFoundException) {
            phonePhotoFile = null
            viewModel.sendWithNextPicture = false
            AppSnackbar.make(binding.root, R.string.feedback_picture_no_camera, Snackbar.LENGTH_LONG).show()
        }
    }

    /** +: a picture for the message, from the glasses, the phone's camera or the gallery. */
    private fun showAddMenu() {
        val shown = viewModel
        if (!shown.canAddPicture()) {
            AppSnackbar.make(binding.root, getString(R.string.agent_note_pictures_full, AgentNoteViewModel.MAX_ATTACHMENTS),
                Snackbar.LENGTH_LONG).show()
            return
        }
        androidx.appcompat.widget.PopupMenu(this, binding.agentNoteAdd).apply {
            menu.add(0, ADD_GLASSES, 0, R.string.agent_note_add_glasses_picture).setIcon(R.drawable.ic_composer_glasses)
            menu.add(0, ADD_PHONE_CAMERA, 1, R.string.agent_note_picture_source_phone).setIcon(R.drawable.ic_composer_camera)
            menu.add(0, ADD_GALLERY, 2, R.string.agent_note_picture_source_gallery).setIcon(R.drawable.ic_composer_gallery)
            setForceShowIcon(true)
            setOnMenuItemClickListener { item ->
                hideKeyboard()
                shown.sendWithNextPicture = false
                when (item.itemId) {
                    ADD_GLASSES -> shown.addGlassesPicture(thenSend = false)
                    ADD_PHONE_CAMERA -> takePhonePicture()
                    ADD_GALLERY -> pickGalleryPictures()
                }
                true
            }
            show()
        }
    }

    /**
     * Hold Send: send with a picture taken or picked now (glasses, phone camera, gallery), with the pictures already
     * added, or send to a new session.
     */
    private fun showSendMenu(): Boolean {
        val ready = boundReady
        if (ready == null || ready.readOnly || !binding.agentNoteSend.isEnabled) return false
        val shown = viewModel
        val room = shown.canAddPicture()
        androidx.appcompat.widget.PopupMenu(this, binding.agentNoteSend, Gravity.END).apply {
            menu.add(0, ADD_GLASSES, 0, R.string.agent_note_send_with_glasses_picture).setIcon(R.drawable.ic_send_with_glasses).isEnabled = room
            menu.add(0, ADD_PHONE_CAMERA, 1, R.string.agent_note_send_with_phone_picture).setIcon(R.drawable.ic_send_with_picture).isEnabled = room
            menu.add(0, ADD_GALLERY, 2, R.string.agent_note_send_with_gallery_picture).setIcon(R.drawable.ic_send_with_gallery).isEnabled = room
            menu.add(0, SEND_NEW_SESSION, 3, R.string.agent_note_send_to_new_session).setIcon(R.drawable.ic_comment_add)
            setForceShowIcon(true)
            setOnMenuItemClickListener { item ->
                hideKeyboard()
                shown.sendWithNextPicture = item.itemId == ADD_PHONE_CAMERA || item.itemId == ADD_GALLERY
                when (item.itemId) {
                    ADD_GLASSES -> shown.addGlassesPicture(thenSend = true)
                    ADD_PHONE_CAMERA -> takePhonePicture()
                    ADD_GALLERY -> pickGalleryPictures()
                    SEND_NEW_SESSION -> sendToNewSession()
                }
                true
            }
            show()
        }
        return true
    }

    /** Hold Send › Send with a phone photo or a gallery picture: the message goes now that its picture is in. */
    private fun sendIfAsked(shown: AgentNoteViewModel) {
        if (!shown.sendWithNextPicture) return
        shown.sendWithNextPicture = false
        if (shown.send() && shown === viewModel) fillComment("")
    }

    /** The picture in the big area: the note, or the message's picture chosen over the comment. */
    private var canvasDocument: AnnotationDocument? = null
    /** Where each picture was zoomed and scrolled, so going back to one finds it as it was left. */
    private val viewports = java.util.IdentityHashMap<AnnotationDocument, AnnotationCanvasView.Viewport?>()
    /** Small copies of the pictures for the strip over the comment. */
    private val thumbnailBases = java.util.WeakHashMap<Bitmap, Bitmap>()

    /** The big area shows the note or the message's picture chosen in the strip ([force]: set it again). */
    private fun showCanvas(force: Boolean = false) {
        val ready = boundReady ?: return
        val attachment = viewModel.attachments.value.firstOrNull { it.id == viewModel.shownAttachment.value }
        val document = attachment?.document ?: ready.document
        if (!force && document === canvasDocument) return
        val canvas = binding.agentNoteCanvas
        canvasDocument?.let { viewports[it] = canvas.viewport }
        canvasDocument = document
        canvas.setContent(attachment?.bitmap ?: ready.bitmap, document)
        // Links are fractions of the picture, so they hold at any decoded size; a reply is drawn on the
        // note's picture, so they hold there too while its shape is the note's. A picture of the message has none.
        canvas.links = if (attachment != null) emptyList() else ready.note.links.takeIf {
            ready.note.imageWidth <= 0 || ready.note.imageHeight <= 0 || ready.bitmap.width <= 0 ||
                kotlin.math.abs(ready.bitmap.height.toFloat() / ready.bitmap.width -
                    ready.note.imageHeight.toFloat() / ready.note.imageWidth) < 0.01f
        }.orEmpty()
        viewports[document]?.let { canvas.viewport = it }
        updateUndoRedo()
    }

    /**
     * The message's pictures over the comment: the note first, then each picture with its x, the one in the big area
     * framed; a turning wheel while the glasses take one. Hidden while the message has none.
     */
    private fun showAttachments() {
        val shown = viewModel
        val ready = boundReady
        val added = shown.attachments.value
        val taking = shown.takingGlassesPicture.value
        val strip = binding.agentNoteAttachments
        strip.removeAllViews()
        val visible = ready != null && !ready.readOnly && (added.isNotEmpty() || taking)
        binding.agentNoteAttachmentsScroll.visibility = if (visible) View.VISIBLE else View.GONE
        if (visible && ready != null) {
            val showing = shown.shownAttachment.value
            strip.addView(attachmentThumb(ready.bitmap, ready.document, getString(R.string.agent_note_attachment_note),
                selected = showing == null, label = true, onTap = { shown.shownAttachment.value = null }))
            added.forEachIndexed { index, attachment ->
                strip.addView(attachmentThumb(attachment.bitmap, attachment.document,
                    getString(R.string.agent_note_attachment_picture, index + 1), selected = attachment.id == showing,
                    onTap = { shown.shownAttachment.value = attachment.id },
                    remove = getString(R.string.agent_note_attachment_remove, index + 1) to { shown.removePicture(attachment.id) }))
            }
            if (taking) {
                strip.addView(FrameLayout(this).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(THUMB_DP), dp(THUMB_DP)).apply { marginEnd = dp(8) }
                    contentDescription = getString(R.string.agent_note_taking_picture)
                    background = ContextCompat.getDrawable(context, R.drawable.agent_note_attachment_selected)
                    addView(ProgressBar(context).apply { isIndeterminate = true },
                        FrameLayout.LayoutParams(dp(28), dp(28), Gravity.CENTER))
                })
            }
        }
        showCanvas()
        updateSendEnabled()
    }

    private fun attachmentThumb(
        bitmap: Bitmap, document: AnnotationDocument, name: String, selected: Boolean, label: Boolean = false,
        onTap: () -> Unit, remove: Pair<String, () -> Unit>? = null,
    ): View {
        val radius = dp(10).toFloat()
        return FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(THUMB_DP), dp(THUMB_DP)).apply { marginEnd = dp(8) }
            contentDescription = name
            isSelected = selected
            setOnClickListener { onTap() }
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(view: View, outline: android.graphics.Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, radius)
                }
            }
            clipToOutline = true
            addView(ImageView(context).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                setImageBitmap(thumbnail(bitmap, document))
            }, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            if (label) {
                addView(TextView(context).apply {
                    text = name
                    gravity = Gravity.CENTER
                    textSize = 11f
                    setTextColor(android.graphics.Color.WHITE)
                    setBackgroundColor(0x99000000.toInt())
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
            }
            remove?.let { (description, action) ->
                addView(ImageButton(context).apply {
                    setImageResource(R.drawable.ic_close)
                    imageTintList = android.content.res.ColorStateList.valueOf(android.graphics.Color.WHITE)
                    background = ContextCompat.getDrawable(context, R.drawable.agent_note_attachment_remove)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    setPadding(dp(3), dp(3), dp(3), dp(3))
                    contentDescription = description
                    setOnClickListener { action() }
                }, FrameLayout.LayoutParams(dp(22), dp(22), Gravity.TOP or Gravity.END).apply { setMargins(0, dp(3), dp(3), 0) })
            }
            if (selected) foreground = ContextCompat.getDrawable(context, R.drawable.agent_note_attachment_selected)
        }
    }

    /** A small copy of [bitmap] with what is drawn on it. */
    private fun thumbnail(bitmap: Bitmap, document: AnnotationDocument): Bitmap {
        val base = thumbnailBases.getOrPut(bitmap) {
            val scale = (dp(THUMB_DP).toFloat() / minOf(bitmap.width, bitmap.height).coerceAtLeast(1)).coerceAtMost(1f)
            Bitmap.createScaledBitmap(bitmap, (bitmap.width * scale).toInt().coerceAtLeast(1),
                (bitmap.height * scale).toInt().coerceAtLeast(1), true)
        }
        return if (document.isEmpty) base else AnnotationCanvasView.renderComposite(base, document)
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    /** Send waits while the previous reply is on its way, and while the glasses take a picture for this one. */
    private var sendingNow = false
    private fun updateSendEnabled() {
        binding.agentNoteSend.isEnabled = !sendingNow && !viewModel.takingGlassesPicture.value
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        phonePhotoFile?.let { outState.putString(STATE_PHONE_PHOTO, it.path) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        phonePhotoFile = savedInstanceState?.getString(STATE_PHONE_PHOTO)?.let(::File)
        binding = ActivityAgentNoteBinding.inflate(layoutInflater)
        setContentView(binding.root)
        // Android 15+ draws the app under the status and navigation bars: keep the title bar and tools clear of them.
        WindowCompat.setDecorFitsSystemWindows(window, false)
        // The keyboard pushes the comment field and tools up (the note above shrinks) instead of covering them.
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, ime.bottom))
            // The keyboard went away (Back, or its own button): the message box folds back to one line.
            val keyboard = insets.isVisible(WindowInsetsCompat.Type.ime())
            if (keyboardShown && !keyboard && binding.agentNoteCommentField.hasFocus()) {
                binding.agentNoteCommentField.post { binding.agentNoteCommentField.clearFocus() }
            }
            keyboardShown = keyboard
            insets
        }
        setSupportActionBar(binding.agentNoteToolbar)
        // One shape always: Home, All notes, the notes pager (‹ 41 / 57 ›), and Back and Forward where the
        // reader has them. The title is the note's tab, as a document's is.
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.setHomeAsUpIndicator(R.drawable.ic_home)
        supportActionBar?.setDisplayShowTitleEnabled(false)
        // Next to Home: back to the list of agent notes.
        // With a new note waiting (its dot), the button opens that note; else the list.
        binding.agentNoteAllNotes.setOnClickListener {
            if (waiting.isNotEmpty()) openWaitingNote() else startActivity(AgentNotesListActivity.intent(this))
        }
        TooltipCompat.setTooltipText(binding.agentNoteAllNotes, getString(R.string.agent_notes))
        binding.agentNotePrevious.setOnClickListener { step(-1) }
        binding.agentNoteNext.setOnClickListener { step(1) }
        TooltipCompat.setTooltipText(binding.agentNotePrevious, getString(R.string.agent_note_previous))
        TooltipCompat.setTooltipText(binding.agentNoteNext, getString(R.string.agent_note_next))
        if (noteId.isBlank()) {
            finish()
            return
        }
        tabs = OpenDocumentTabsController(this, this, binding.agentNoteTabs) {
            // While a note loads, its tab reads "Agent note" rather than the note's id.
            CurrentDocumentSnapshot(uri = intent.data?.toString(), title = noteTitle ?: getString(R.string.agent_note))
        }
        binding.agentNoteCanvas.listener = this
        if (savedInstanceState == null && !intent.hasExtra(EXTRA_AGENT_NOTE_PLACE)) ReaderNoteHistory.forget()
        binding.agentNoteMessageRow.setOnClickListener {
            if (!messageLong) return@setOnClickListener
            messageCollapsed = !messageCollapsed
            preferences().setAgentNoteMessageCollapsed(messageCollapsed)
            applyMessageLook()
        }
        // A new width (rotation, split screen) can make the message fit on one line, or no longer fit.
        binding.agentNoteMessage.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateMessageToggle() }
        setUpTools()
        showNote()
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                AgentNoteInbox.waiting.collect { notes ->
                    waiting = notes.filter { it.noteId != noteId }
                    // A note that arrives is one arrow away as soon as it is here.
                    boundReady?.let { loadConversation(it.note) }
                    showWaitingDot()
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getStringExtra(EXTRA_NOTE_ID).isNullOrBlank()) return
        switchTo(intent)
    }

    /** Puts the note of [next] on screen in place of the current one, whose draft is kept. */
    private fun switchTo(next: Intent) {
        // Anything but a reader's Back or Forward is a new way here: no arrow leads back into the reader.
        if (!next.hasExtra(EXTRA_AGENT_NOTE_PLACE)) ReaderNoteHistory.forget()
        if (next.getStringExtra(EXTRA_NOTE_ID) == noteId && next.getStringExtra(EXTRA_REPLY_ID) == replyId) {
            // The note is on screen as it was left; only the arrows change.
            invalidateOptionsMenu()
            return
        }
        hideKeyboard()
        viewModel.saveDraft()
        setIntent(next)
        showNote()
    }

    /** Shows the note the intent names, with its own view model (keyed by note and reply). */
    private fun showNote() {
        viewModel = ViewModelProvider(this)["$noteId/${replyId.orEmpty()}", AgentNoteViewModel::class.java]
        // A page from the reader starts with the tool picked there and the comment typed there.
        intent.getStringExtra(EXTRA_START_TOOL)?.let { name ->
            viewModel.startWith(AnnotationCanvasView.Mode.entries.firstOrNull { it.name == name }, intent.getStringExtra(EXTRA_START_MESSAGE))
            intent.removeExtra(EXTRA_START_TOOL)
            intent.removeExtra(EXTRA_START_MESSAGE)
        }
        announcedSent = null
        boundReady = null
        noteTitle = null
        statusText = null
        messageCollapsed = preferences().getAgentNoteMessageCollapsed()
        applyMessageLook()
        binding.agentNoteTools.visibility = View.GONE
        supportActionBar?.title = getString(R.string.agent_note)
        updateHeader()
        AgentNoteNotifier.cancel(this, noteId)
        AgentNoteInbox.opened(noteId)
        AgentNoteUnseen.opened(this, noteId)
        if (replyId == null) AgentStudyListenerService.start(this)
        viewModel.load(noteId, replyId)
        stateJob?.cancel()
        val shown = viewModel
        stateJob = lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { shown.state.collect(::render) }
                launch { shown.answer.collect { updateAnswerLine() } }
                launch { shown.canChangeAnswerer.collect { updateAnswerLine() } }
                launch { shown.serverReachable.collect { updateAnswerLine() } }
                launch { shown.attachments.collect { showAttachments() } }
                launch { shown.shownAttachment.collect { showAttachments() } }
                launch { shown.takingGlassesPicture.collect { showAttachments() } }
                launch {
                    shown.sentWithPicture.collect { sent ->
                        if (sent) {
                            shown.sentWithPicture.value = false
                            fillComment("")
                        }
                    }
                }
                launch {
                    shown.pictureUnreadable.collect { unreadable ->
                        if (unreadable) {
                            shown.pictureUnreadable.value = false
                            AppSnackbar.make(binding.root, R.string.agent_note_picture_not_added, Snackbar.LENGTH_LONG).show()
                        }
                    }
                }
                launch {
                    // An agent's note (not a page, not a past reply): ask once each time its screen
                    // comes up, unless the note was asked about in the last minute, and then every
                    // minute while it stays on screen, so the line under the title follows an agent
                    // that starts or stops listening. Leaving the screen ends it (repeatOnLifecycle).
                    val loaded = when (val first = shown.state.first { it !is AgentNoteScreenState.Loading }) {
                        is AgentNoteScreenState.Ready -> first
                        is AgentNoteScreenState.Sending -> first.ready
                        is AgentNoteScreenState.Sent -> first.ready
                        is AgentNoteScreenState.Failed, AgentNoteScreenState.Loading -> null
                    } ?: return@launch
                    if (loaded.readOnly || loaded.note.isPhonePage) return@launch
                    shown.followListening(loaded.note.noteId)
                }
                launch {
                    shown.newSessionSent.collect { start ->
                        if (start != null) {
                            shown.newSessionSent.value = null
                            updateAnsweredByChip()
                            AppSnackbar.make(binding.root, getString(R.string.agent_note_new_session_sent, newSessionName(start)),
                                Snackbar.LENGTH_LONG).show()
                        }
                    }
                }
                launch {
                    shown.pageSendFailure.collect { failed ->
                        if (failed) {
                            shown.pageSendFailure.value = false
                            fillComment(shown.message)
                            AppSnackbar.make(binding.root, R.string.agent_note_page_send_failed, Snackbar.LENGTH_LONG).show()
                        }
                    }
                }
                launch {
                    shown.pictureFailure.collect { problem ->
                        if (problem != null) {
                            shown.pictureFailure.value = null
                            fillComment(shown.message)
                            AppSnackbar.make(binding.root, agentNotePictureProblemText(problem), Snackbar.LENGTH_LONG)
                                .setAction(R.string.agent_note_picture_try_again) { shown.addGlassesPicture() }
                                .show()
                        }
                    }
                }
                launch {
                    shown.sendFailure.collect { failed ->
                        if (failed) {
                            shown.sendFailure.value = false
                            fillComment(shown.message)
                            AppSnackbar.make(binding.root, R.string.agent_note_send_failed, Snackbar.LENGTH_LONG).show()
                        }
                    }
                }
            }
        }
    }

    /** Finds the notes for the arrows: all notes on the phone, in the order they were sent. */
    /**
     * The title line's button to what this note answers (agentNoteAnswered): your reply, opened as "Your reply" (the
     * previous note with your marks, your words and your photo), or the page you sent. Hidden on your own replies and
     * pages, and when nothing of yours came before the note.
     */
    private fun loadAnswered(ready: AgentNoteScreenState.Ready) {
        val button = binding.agentNoteShowAnswered
        button.visibility = View.GONE
        if (ready.readOnly || ready.note.isPhonePage) return
        val shownId = noteId
        lifecycleScope.launch {
            val answered = withContext(Dispatchers.IO) {
                val store = AgentNotes.store(applicationContext)
                runCatching { agentNoteAnswered(ready.note, store.notes(), store.repliesByNote()) }.getOrNull()
            }
            if (shownId != noteId || boundReady !== ready || answered == null) return@launch
            TooltipCompat.setTooltipText(button, getString(R.string.agent_note_show_answered))
            button.setOnClickListener {
                startActivity(when (answered) {
                    is AgentNoteAnswered.Reply -> replyIntent(this@AgentNoteActivity, answered.noteId, answered.replyId)
                    is AgentNoteAnswered.Page -> intent(this@AgentNoteActivity, answered.noteId)
                })
            }
            button.visibility = View.VISIBLE
        }
    }

    private fun loadConversation(note: AgentNote) {
        val shownId = noteId
        lifecycleScope.launch {
            val notes = withContext(Dispatchers.IO) { arrowNotes(AgentNotes.store(applicationContext).notes(), note) }
            if (shownId != noteId) return@launch
            conversation = notes
            position = notes.indexOfFirst { it.noteId == note.noteId }
            updateHeader()
            invalidateOptionsMenu()
        }
    }

    /**
     * The pager's "41 / 57" (this note among all notes in sending order) with ‹ and › dimmed where
     * they cannot go, and the note's state ("Sent ✓ · waiting for the agent") on its own line.
     */
    private fun updateHeader() {
        val placed = position >= 0 && conversation.isNotEmpty()
        binding.agentNotePosition.text = if (placed) getString(R.string.agent_note_position, position + 1, conversation.size) else ""
        dimUnless(binding.agentNotePrevious, placed && position > 0)
        dimUnless(binding.agentNoteNext, placed && position < conversation.lastIndex)
        val state = statusText?.takeIf(String::isNotBlank)
        binding.agentNoteStateLine.text = state
        binding.agentNoteStateLine.visibility = if (state == null) View.GONE else View.VISIBLE
        val title = noteTitle?.takeIf(String::isNotBlank)
        binding.agentNoteTitleLine.text = title
        binding.agentNoteTitleLine.visibility = if (title == null) View.GONE else View.VISIBLE
        binding.agentNoteHeader.visibility = if (title == null && state == null) View.GONE else View.VISIBLE
    }

    private fun dimUnless(button: View, enabled: Boolean) {
        button.isEnabled = enabled
        button.alpha = if (enabled) 1f else DIMMED_ALPHA
    }

    /**
     * The dot on Agent notes while a note that arrived waits (the dot instead of a "New note"
     * button); the button's description says how many.
     */
    private fun showWaitingDot() {
        binding.agentNoteAllNotesDot.visibility = if (waiting.isEmpty()) View.GONE else View.VISIBLE
        binding.agentNoteAllNotes.contentDescription = when (waiting.size) {
            0 -> getString(R.string.agent_notes)
            1 -> getString(R.string.agent_notes) + ": " + getString(R.string.agent_note_new)
            else -> getString(R.string.agent_notes) + ": " + getString(R.string.agent_notes_new, waiting.size)
        }
    }

    /** The oldest note that waits: several are read in the order they came. */
    private fun openWaitingNote() {
        val next = waiting.firstOrNull() ?: return
        switchTo(intent(this, next.noteId))
    }

    private fun step(by: Int) {
        val target = conversation.getOrNull(position + by) ?: return
        switchTo(intent(this, target.noteId))
    }

    private fun setUpTools() {
        // One line with + and Send until the comment is tapped (see the layout).
        binding.agentNoteCommentField.minimumHeight = (40 * resources.displayMetrics.density).toInt()
        binding.agentNoteCommentField.setOnFocusChangeListener { _, focused -> foldComposer(open = focused) }
        binding.agentNoteCommentField.doAfterTextChanged { text ->
            if (fillingComment) return@doAfterTextChanged
            viewModel.message = text?.toString().orEmpty()
            viewModel.messageDirty = true
        }
        binding.agentNoteToolGroup.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            viewModel.mode = when (checkedId) {
                R.id.agentNoteScroll -> AnnotationCanvasView.Mode.SCROLL
                R.id.agentNoteHighlighter -> AnnotationCanvasView.Mode.HIGHLIGHTER
                R.id.agentNoteEraser -> AnnotationCanvasView.Mode.ERASER
                R.id.agentNoteNumber -> AnnotationCanvasView.Mode.NUMBER
                else -> AnnotationCanvasView.Mode.PEN
            }
            applyTool()
        }
        binding.agentNoteUndo.setOnClickListener {
            canvasDocument?.undo()
            binding.agentNoteCanvas.documentChanged()
            updateUndoRedo()
        }
        binding.agentNoteRedo.setOnClickListener {
            canvasDocument?.redo()
            binding.agentNoteCanvas.documentChanged()
            updateUndoRedo()
        }
        binding.agentNoteSend.setOnClickListener {
            hideKeyboard()
            if (viewModel.send()) fillComment("")
        }
        // Hold Send: more ways to send (with a picture taken or picked now, or to a new session whose options are
        // chosen again as in New session).
        binding.agentNoteSend.setOnLongClickListener { showSendMenu() }
        ViewCompat.replaceAccessibilityAction(binding.agentNoteSend, AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_LONG_CLICK,
            getString(R.string.agent_note_send_options)) { _, _ -> showSendMenu() }
        binding.agentNoteAdd.setOnClickListener { showAddMenu() }
        binding.agentNoteOpenConversation.setOnClickListener {
            boundReady?.note?.let { openConversation(it, viewModel.message, replied = false) }
        }
        binding.agentNoteAnswerChange.setOnClickListener { showAnswerChoice() }
        binding.agentNoteAnsweredByRow.setOnClickListener { showAnswerChoice() }
        // The chip only shows the row's state (Chip makes itself focusable: the row is the one stop), but its
        // arrow takes its own touches: it opens the choice too.
        binding.agentNoteAnsweredBy.isFocusable = false
        binding.agentNoteAnsweredBy.setOnCloseIconClickListener {
            if (binding.agentNoteAnsweredByRow.isEnabled) binding.agentNoteAnsweredByRow.performClick()
        }
        // A screen reader hears the row as the button it is, with its description (what it does, who answers now).
        ViewCompat.setAccessibilityDelegate(binding.agentNoteAnsweredByRow, object : androidx.core.view.AccessibilityDelegateCompat() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfoCompat) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = android.widget.Button::class.java.name
            }
        })
    }

    private fun applyTool() {
        binding.agentNoteCanvas.mode = viewModel.mode
        binding.agentNoteCanvas.color = viewModel.color
        val checked = when (viewModel.mode) {
            AnnotationCanvasView.Mode.SCROLL -> R.id.agentNoteScroll
            AnnotationCanvasView.Mode.PEN -> R.id.agentNotePen
            AnnotationCanvasView.Mode.HIGHLIGHTER -> R.id.agentNoteHighlighter
            AnnotationCanvasView.Mode.ERASER -> R.id.agentNoteEraser
            AnnotationCanvasView.Mode.NUMBER -> R.id.agentNoteNumber
        }
        if (binding.agentNoteToolGroup.checkedButtonId != checked) binding.agentNoteToolGroup.check(checked)
    }

    private fun render(state: AgentNoteScreenState) {
        when (state) {
            AgentNoteScreenState.Loading -> {
                binding.agentNoteProgress.visibility = View.VISIBLE
                binding.agentNoteStatus.visibility = View.GONE
            }
            is AgentNoteScreenState.Failed -> {
                binding.agentNoteProgress.visibility = View.GONE
                binding.agentNoteStatus.visibility = View.VISIBLE
                binding.agentNoteStatus.text = state.message
            }
            is AgentNoteScreenState.Ready -> {
                bind(state, sending = false)
                showSending(null)
            }
            is AgentNoteScreenState.Sending -> {
                bind(state.ready, sending = true)
                showSending(state)
            }
            is AgentNoteScreenState.Sent -> {
                // The note stays open with the drawing until the agent answers (a new note opens on top).
                bind(state.ready, sending = false)
                statusText = agentNoteSentText(state.delivered, state.listening, state.coverer, ::getString, state.wake)
                    .let { if (state.photo != null) getString(R.string.agent_note_sent_with_picture_status, it) else it }
                updateHeader()
                if (announcedSent !== state) {
                    announcedSent = state
                    // Sending cleared the comment (anything typed since rotation is kept in the view model).
                    fillComment(viewModel.message)
                    AgentStudyListenerService.start(this)
                    if (state.delivered && state.listening == AgentNoteListening.NOT_LISTENING && state.wake == null &&
                        !state.ready.note.isPhonePage
                    ) {
                        // Stored, but no agent will act on it (none listens, no waker wakes one): say so, and offer the
                        // conversation that sent the note.
                        val snackbar = AppSnackbar.make(binding.root, R.string.agent_note_sent_nobody_listening, Snackbar.LENGTH_LONG)
                        if (state.ready.note.hasConversation) {
                            snackbar.setAction(R.string.proposal_open_conversation) {
                                openConversation(state.ready.note, state.comment, replied = true)
                            }
                        }
                        snackbar.show()
                    } else if (state.photo != null) {
                        // Send with picture said nothing about the picture, so it looked as if none was taken:
                        // say it went, and let the person see it.
                        val photo = state.photo
                        AppSnackbar.make(binding.root,
                            if (state.delivered) R.string.agent_note_sent_with_picture else R.string.agent_note_queued_with_picture,
                            Snackbar.LENGTH_LONG)
                            .setAction(R.string.agent_note_show_picture) { showSentPicture(photo) }
                            .show()
                    } else {
                        Toast.makeText(
                            applicationContext,
                            if (state.delivered) R.string.agent_note_sent else R.string.agent_note_queued,
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                }
            }
        }
    }

    private fun bind(ready: AgentNoteScreenState.Ready, sending: Boolean) {
        binding.agentNoteProgress.visibility = View.GONE
        binding.agentNoteStatus.visibility = View.GONE
        if (boundReady !== ready) {
            boundReady = ready
            invalidateOptionsMenu()
            val title = ready.note.title.ifBlank { getString(R.string.agent_note) }
            if (title != noteTitle) {
                noteTitle = title
                supportActionBar?.title = title
                updateHeader()
                @Suppress("DEPRECATION")
                setTaskDescription(ActivityManager.TaskDescription(title))
                tabs?.refresh(isFullscreen = false)
            }
            statusText = if (!ready.readOnly) null else listOfNotNull(
                getString(R.string.agent_note_your_reply),
                agentNoteReplySourcesNote(ready.replySources)?.let(::getString),
            ).joinToString(" · ")
            updateHeader()
            loadConversation(ready.note)
            loadAnswered(ready)
            val text = if (ready.readOnly) ready.replyMessage else ready.note.shownMessage
            binding.agentNoteMessage.text = text
            binding.agentNoteMessageRow.visibility = if (text.isNullOrBlank()) View.GONE else View.VISIBLE
            binding.agentNoteMessage.post { updateMessageToggle() }
            binding.agentNoteCanvas.readOnly = ready.readOnly
            canvasDocument = null
            viewports.clear()
            showCanvas(force = true)
            // Shown again by a reader's Back: zoomed and scrolled as when its link was followed.
            AgentNotePlace.fromJson(intent.getStringExtra(EXTRA_AGENT_NOTE_PLACE))
                ?.takeIf { it.noteId == ready.note.noteId && it.replyId == replyId }?.let { place ->
                    place.zoom?.let { binding.agentNoteCanvas.viewport = AnnotationCanvasView.Viewport(it, place.left, place.top) }
                }
            intent.removeExtra(EXTRA_AGENT_NOTE_PLACE)
            binding.agentNoteTools.visibility = if (ready.readOnly) View.GONE else View.VISIBLE
            fillComment(viewModel.message)
            applyTool()
            updateAnswerLine()
        }
        // A reply on its way runs in the background: the note stays usable, only Send waits for it.
        sendingNow = sending
        showAttachments()
        updateUndoRedo()
    }

    private fun preferences() = Preferences(PreferenceManager.getDefaultSharedPreferences(this))

    /** One line or the whole message, as [messageCollapsed] says; the picture below gets the room either way. */
    private fun applyMessageLook() {
        binding.agentNoteMessage.maxLines = agentNoteMessageLook(messageCollapsed).maxLines
        // The text is laid out again with the new line limit before its length can be judged.
        binding.agentNoteMessage.post { updateMessageToggle() }
    }

    /** The chevron and the tap only for a message longer than one line; a short one just reads. */
    private fun updateMessageToggle() {
        val message = binding.agentNoteMessage
        val layout = message.layout ?: return
        val lines = layout.lineCount
        messageLong = lines > 0 && agentNoteMessageIsLong(messageCollapsed, lines, layout.getEllipsisCount(lines - 1))
        val look = agentNoteMessageLook(messageCollapsed)
        binding.agentNoteMessageToggle.setImageResource(look.chevron)
        binding.agentNoteMessageToggle.visibility = if (messageLong) View.VISIBLE else View.INVISIBLE
        val row = binding.agentNoteMessageRow
        row.isClickable = messageLong
        ViewCompat.setStateDescription(row, if (messageLong) getString(look.state) else null)
        if (messageLong) {
            ViewCompat.replaceAccessibilityAction(row, AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_CLICK, getString(look.action), null)
        }
    }

    /** The glasses' picture that went with the reply, fitted to the screen. */
    private fun showSentPicture(bytes: ByteArray) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val longest = maxOf(bounds.outWidth, bounds.outHeight).coerceAtLeast(1)
        var sample = 1
        while (longest / (sample * 2) >= SENT_PICTURE_MAX_PX) sample *= 2
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: return
        val image = android.widget.ImageView(this).apply {
            setImageBitmap(bitmap)
            adjustViewBounds = true
            scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
            contentDescription = getString(R.string.agent_note_sent_picture_title)
        }
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle(R.string.agent_note_sent_picture_title)
            .setView(image)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    /**
     * The reply on its way, in the subtitle: "Taking a picture with the glasses…" while Send with
     * picture waits for it, then "Sending…"; [sending] null takes either away.
     */
    private fun showSending(sending: AgentNoteScreenState.Sending?) {
        val texts = listOf(getString(R.string.agent_note_taking_picture), getString(R.string.agent_note_sending))
        val text = when {
            sending == null -> statusText.takeUnless { it in texts }
            sending.takingPicture -> texts[0]
            else -> texts[1]
        }
        if (text == statusText) return
        statusText = text
        updateHeader()
    }

    /**
     * The line under the title of an agent's note (not a page, not a past reply): whether an agent
     * listens for a reply, which one, and "Change" ([agentNoteAnswerLine]). No line while the
     * server has not said, or cannot tell.
     */
    private fun updateAnswerLine() {
        updateAnsweredByChip()
        val ready = boundReady
        val timeFormat = android.text.format.DateFormat.getTimeFormat(this)
        val line = if (ready == null || ready.readOnly || ready.note.isPhonePage) null else agentNoteAnswerLine(
            viewModel.answer.value, viewModel.canChangeAnswerer.value, viewModel.serverReachable.value, ::getString,
        ) { timeFormat.format(java.util.Date(it)) }
        // Only a line that needs attention shows (nobody listens, its machine is offline); the usual
        // case takes no room, and who answers is the chip over the comment.
        binding.agentNoteAnswerLine.visibility = if (line == null || line.usual) View.GONE else View.VISIBLE
        if (line == null || ready == null) return
        val foreground = MaterialColors.getColor(
            binding.agentNoteAnswerLine,
            if (line.warning) com.google.android.material.R.attr.colorOnErrorContainer else com.google.android.material.R.attr.colorOnSurface,
        )
        binding.agentNoteAnswerLine.setBackgroundColor(
            if (line.warning) MaterialColors.getColor(binding.agentNoteAnswerLine, com.google.android.material.R.attr.colorErrorContainer)
            else android.graphics.Color.TRANSPARENT,
        )
        val muted = MaterialColors.getColor(binding.agentNoteAnswerLine, com.google.android.material.R.attr.colorOnSurfaceVariant)
        binding.agentNoteAnswerText.text = line.text
        binding.agentNoteAnswerText.setTextColor(if (line.muted) muted else foreground)
        binding.agentNoteAnswerMark.setImageResource(
            when (line.mark) {
                AgentNoteAnswerMark.LISTENING, AgentNoteAnswerMark.WOKEN -> R.drawable.ic_overview_filter_check
                AgentNoteAnswerMark.OFFLINE -> R.drawable.ic_schedule_small
                AgentNoteAnswerMark.WAITING, AgentNoteAnswerMark.NOBODY -> R.drawable.ic_warning
            },
        )
        binding.agentNoteAnswerMark.imageTintList = android.content.res.ColorStateList.valueOf(
            when (line.mark) {
                AgentNoteAnswerMark.LISTENING, AgentNoteAnswerMark.WOKEN ->
                    MaterialColors.getColor(binding.agentNoteAnswerLine, androidx.appcompat.R.attr.colorPrimary)
                AgentNoteAnswerMark.OFFLINE, AgentNoteAnswerMark.WAITING -> muted
                AgentNoteAnswerMark.NOBODY -> foreground
            },
        )
        binding.agentNoteAnswerMark.contentDescription = getString(
            when (line.mark) {
                AgentNoteAnswerMark.LISTENING -> R.string.agent_note_answer_mark_listening
                AgentNoteAnswerMark.WOKEN -> R.string.agent_note_answer_mark_woken
                AgentNoteAnswerMark.OFFLINE -> R.string.agent_note_answer_mark_offline
                AgentNoteAnswerMark.WAITING, AgentNoteAnswerMark.NOBODY -> R.string.agent_note_answer_mark_not_listening
            },
        )
        // While nobody listens, the conversation that sent the note is one tap away, as on the old bar.
        binding.agentNoteOpenConversation.visibility = if (line.warning && ready.note.hasConversation) View.VISIBLE else View.GONE
        binding.agentNoteOpenConversation.setTextColor(foreground)
        binding.agentNoteAnswerChange.visibility = if (line.changeOffered) View.VISIBLE else View.GONE
        binding.agentNoteAnswerChange.isEnabled = line.changeEnabled
        binding.agentNoteAnswerChange.setTextColor(if (line.changeEnabled) foreground else androidx.core.graphics.ColorUtils.setAlphaComponent(foreground, 97))
        // Offline the choice cannot be sent: the button says why it is off.
        binding.agentNoteAnswerChange.contentDescription = getString(
            if (line.changeEnabled) R.string.agent_note_answer_change else R.string.agent_note_answer_change_needs_server,
        )
    }

    /**
     * "Change": Automatic and the agents that could answer now, the current choice checked. A
     * choice goes to the server; the line follows its answer, and on failure a Snackbar says so and
     * the choice stays as it was.
     */
    /**
     * A page from the reader: any agent, a new Claude Code, Codex or Antigravity session (or one on the server), or
     * one of
     * the sessions a reply waker can wake (last one sent to first).
     */
    private fun showPageSessionChoice() {
        val app = applicationContext
        lifecycleScope.launch {
            val (sessions, serverOffered) = withContext(Dispatchers.IO) {
                val listed = runCatching { SendToAgent.recipients(AgentNotes.api(app).wakers(), SendToAgent.lastSession(app)) }
                    .onFailure { Log.w(AgentNotes.TAG, "agent sessions not listed: ${it.javaClass.simpleName}") }.getOrNull()
                listed to serverRunsSessions(app)
            }
            if (isFinishing || isDestroyed) return@launch
            if (sessions == null) {
                AppSnackbar.make(binding.root, R.string.send_document_to_agent_offline, Snackbar.LENGTH_LONG).show()
                return@launch
            }
            AgentSessionKinds.remember(sessions)
            val starts = newSessionStarts(serverOffered || viewModel.replyStart?.onServer == true)
            val entries = listOf(getString(R.string.agent_note_page_any_agent_choice)) + starts.map(::newSessionName) +
                sessions.map { it.choiceText }
            val checked = viewModel.replyStart?.let { 1 + starts.indexOf(it) }
                ?: viewModel.pageSession?.let { chosen -> sessions.indexOfFirst { it.sessionId == chosen.sessionId }.let { if (it < 0) 0 else 1 + starts.size + it } }
                ?: 0
            com.google.android.material.dialog.MaterialAlertDialogBuilder(this@AgentNoteActivity)
                .setTitle(R.string.agent_note_answer_choice_title)
                .setSingleChoiceItems(entries.toTypedArray<CharSequence>(), checked) { dialog, index ->
                    dialog.dismiss()
                    viewModel.replyStart = starts.getOrNull(index - 1)
                    viewModel.pageSession = sessions.getOrNull(index - 1 - starts.size)
                    viewModel.pageSession?.let { SendToAgent.rememberLast(app, it.sessionId) }
                    viewModel.replyStart?.let(::rememberStart)
                    updateAnsweredByChip()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }

    /** The new sessions a note can start: Claude Code, Codex and Antigravity on a computer, and the server's when it runs sessions. */
    private fun newSessionStarts(serverOffered: Boolean): List<StudySessionStart.Start> = buildList {
        StudySessionStart.AGENTS.forEach { add(StudySessionStart.Start(it, ServerAgent.WHERE_COMPUTER)) }
        if (serverOffered) add(StudySessionStart.Start(StudySessionStart.CLAUDE, ServerAgent.WHERE_SERVER))
    }

    /** Whether the Thoughts server runs sessions (server_agents_v1). Off the main thread. */
    private fun serverRunsSessions(app: android.content.Context): Boolean = runCatching {
        AgentNoteServerCapabilities.shared.has(ServerAgent.CAPABILITY, AgentNotes.api(app)::capabilities)
    }.getOrDefault(false)

    /** A new session chosen on a chip is the next one New session offers too; one on the server needs the API key. */
    private fun rememberStart(start: StudySessionStart.Start) {
        StudySessionStart.setWhere(applicationContext, start.where)
        if (!start.onServer) StudySessionStart.setAgent(applicationContext, start.agent)
        if (start.onServer) offerServerKey()
    }

    /**
     * A glasses picture (or blank page) that starts a session: who gets it. A new Claude Code or Codex session on
     * the computer, a new one on the server when the server runs
     * sessions, or one of the sessions a reply waker can wake, which gets it as a page and starts nothing.
     */
    private fun showSessionPictureChoice(ready: AgentNoteScreenState.Ready) {
        val app = applicationContext
        lifecycleScope.launch {
            val (sessions, serverOffered) = withContext(Dispatchers.IO) {
                val listed = runCatching { SendToAgent.recipients(AgentNotes.api(app).wakers(), SendToAgent.lastSession(app)) }
                    .onFailure { Log.w(AgentNotes.TAG, "agent sessions not listed: ${it.javaClass.simpleName}") }.getOrNull()
                listed to serverRunsSessions(app)
            }
            if (isFinishing || isDestroyed) return@launch
            sessions?.let(AgentSessionKinds::remember)
            val current = viewModel.sessionStart ?: StudySessionStart.startOf(ready.note.origin)
            val starts = newSessionStarts(serverOffered || current.onServer)
            val listed = sessions.orEmpty()
            val entries = starts.map(::newSessionName) + listed.map { it.choiceText }
            val chosen = viewModel.pageSession
            val checked = if (chosen != null) listed.indexOfFirst { it.sessionId == chosen.sessionId }.let { if (it < 0) -1 else it + starts.size }
                else starts.indexOf(current)
            com.google.android.material.dialog.MaterialAlertDialogBuilder(this@AgentNoteActivity)
                .setTitle(R.string.agent_note_answer_choice_title)
                .setSingleChoiceItems(entries.toTypedArray<CharSequence>(), checked) { dialog, index ->
                    dialog.dismiss()
                    if (index < starts.size) {
                        val start = starts[index]
                        viewModel.pageSession = null
                        viewModel.sessionStart = start
                        // Kept with the picture, for when it opens again, and as the next session's choice.
                        StudySessionStart.setWhere(app, start.where)
                        if (!start.onServer) StudySessionStart.setAgent(app, start.agent)
                        val note = ready.note.copy(origin = StudySessionStart.withStart(ready.note.origin, start))
                        lifecycleScope.launch(Dispatchers.IO) { AgentNotes.store(app).updateNote(note) }
                        if (start.onServer) offerServerKey()
                    } else {
                        val session = listed[index - starts.size]
                        viewModel.pageSession = session
                        SendToAgent.rememberLast(app, session.sessionId)
                    }
                    updateAnsweredByChip()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
            if (sessions == null) {
                AppSnackbar.make(binding.root, R.string.send_document_to_agent_offline, Snackbar.LENGTH_LONG).show()
            }
        }
    }

    /** A session on the server needs the person's API key: without one, Settings › Server agent opens, as Start does. */
    private fun offerServerKey() {
        val app = applicationContext
        lifecycleScope.launch {
            if (com.gitlab.mudlej.MjPdfReader.ui.serveragent.ServerAgentRequests.configured(app) != false) return@launch
            if (isFinishing || isDestroyed) return@launch
            Toast.makeText(this@AgentNoteActivity, R.string.agent_notes_start_session_add_key, Toast.LENGTH_LONG).show()
            startActivity(com.gitlab.mudlej.MjPdfReader.ui.serveragent.ServerAgentActivity.intent(this@AgentNoteActivity))
        }
    }

    /** Hold Send: the New session choices, then this note, drawing and comment, starts that session. */
    private fun sendToNewSession() {
        hideKeyboard()
        StudyModeControls.startStudySession(this, Preferences(PreferenceManager.getDefaultSharedPreferences(this))) { start ->
            if (viewModel.send(newSession = start)) fillComment("")
        }
    }

    /** "A new Codex session", "A new Antigravity session", "A new session on the server". */
    private fun newSessionName(start: StudySessionStart.Start): String = (
        if (start.onServer) getString(R.string.agent_note_page_new_server_session)
        else getString(R.string.agent_note_page_new_session, StudySessionStart.agentName(this, start.agent))
        ).replaceFirstChar { it.titlecase(java.util.Locale.ROOT) }

    private fun showAnswerChoice() {
        val ready = boundReady ?: return
        if (ready.note.isSessionPicture && ready.note.isUnsentPhonePage) {
            showSessionPictureChoice(ready)
            return
        }
        if (ready.note.isPhonePage) {
            showPageSessionChoice()
            return
        }
        val answer = viewModel.answer.value ?: return
        val choices = agentNoteAnswerChoices(answer, ::getString)
        val shown = viewModel
        val app = applicationContext
        lifecycleScope.launch {
            // After who can answer, a new Claude Code, Codex or Antigravity session.
            val starts = newSessionStarts(withContext(Dispatchers.IO) { serverRunsSessions(app) } || shown.replyStart?.onServer == true)
            if (isFinishing || isDestroyed) return@launch
            val entries = choices.map { choice ->
                if (choice.detail == null) choice.title else android.text.SpannableStringBuilder(choice.title).apply {
                    append("\n")
                    val start = length
                    append(choice.detail)
                    setSpan(android.text.style.RelativeSizeSpan(0.8f), start, length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            } + starts.map(::newSessionName)
            val checked = shown.replyStart?.let { choices.size + starts.indexOf(it) } ?: choices.indexOfFirst { it.checked }
            com.google.android.material.dialog.MaterialAlertDialogBuilder(this@AgentNoteActivity)
                .setTitle(R.string.agent_note_answer_choice_title)
                .setSingleChoiceItems(entries.toTypedArray<CharSequence>(), checked) { dialog, index ->
                    dialog.dismiss()
                    if (index >= choices.size) {
                        shown.replyStart = starts[index - choices.size].also(::rememberStart)
                        updateAnsweredByChip()
                        return@setSingleChoiceItems
                    }
                    val hadStart = shown.replyStart != null
                    shown.replyStart = null
                    val choice = choices[index]
                    if (choice.checked) {
                        if (hadStart) updateAnsweredByChip()
                        return@setSingleChoiceItems
                    }
                    lifecycleScope.launch {
                        val failure = shown.chooseAnswerer(ready.note.noteId, choice.agent) ?: return@launch
                        if (isFinishing || isDestroyed) return@launch
                        AppSnackbar.make(binding.root, agentNoteAnswerChangeFailure(failure), Snackbar.LENGTH_LONG).show()
                    }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }

    /**
     * The chip over the comment: who answers, by name ("Agent Study", the session's title), with the symbol of its
     * agent (Claude, Codex, Gemini) where the chat icon was ([agentNoteAnswererChip]). It opens the
     * choice of who answers when the server lets the user choose and was reached; otherwise it only says who.
     */
    private fun updateAnsweredByChip() {
        val ready = boundReady
        // A page that starts a session goes to that new session, or to the running session chosen on the chip.
        if (ready != null && !ready.readOnly && ready.note.isSessionPicture && ready.note.isUnsentPhonePage) {
            val session = viewModel.pageSession
            if (session != null) {
                showAnswerer(session.name, session.agentKind, canChoose = true)
                return
            }
            val start = viewModel.sessionStart ?: StudySessionStart.startOf(ready.note.origin)
            showAnswerer(newSessionName(start), AgentKind.of(start.agent) ?: AgentKind.CLAUDE, canChoose = true)
            return
        }
        // A new session chosen on the chip of a page or a note: Send starts it with this note.
        val replyStart = viewModel.replyStart
        if (ready != null && !ready.readOnly && replyStart != null) {
            showAnswerer(newSessionName(replyStart), AgentKind.of(replyStart.agent) ?: AgentKind.CLAUDE, canChoose = true)
            return
        }
        // A page from the reader: who gets it, any agent or the session chosen (as Send to agent on a tab).
        if (ready != null && !ready.readOnly && ready.note.isPhonePage) {
            val session = viewModel.pageSession
            if (session != null) showAnswerer(session.name, session.agentKind, canChoose = true)
            else showAnswerer(
                getString(R.string.agent_note_page_any_agent).replaceFirstChar { it.titlecase(java.util.Locale.ROOT) },
                null,
                canChoose = true,
            )
            return
        }
        if (ready == null || ready.readOnly || ready.note.isPhonePage) {
            binding.agentNoteAnsweredByRow.visibility = View.GONE
            return
        }
        var missed = false
        val chip = agentNoteAnswererChip(
            viewModel.answer.value,
            ready.note.conversationTitle,
            AgentKind.of(ready.note.conversationAgent),
            { id -> AgentSessionKinds.of(id).also { if (it == null && id != null) missed = true } },
        ) { id, args -> getString(id, *args) }
        // A session nobody has placed yet (a topic owner's): ask the wakers which agent runs it.
        if (missed) refreshSessionKinds()
        if (chip == null) {
            binding.agentNoteAnsweredByRow.visibility = View.GONE
            return
        }
        val canChoose = viewModel.canChangeAnswerer.value && viewModel.serverReachable.value && viewModel.answer.value != null
        showAnswerer(chip.name, chip.agent, canChoose)
    }

    /** The chat icon's tint from the layout, for a chip that names no agent. */
    private val plainAnswererIconTint by lazy { binding.agentNoteAnsweredBy.chipIconTint }

    /** The chip shows [name] with [agent]'s symbol (in its own colours), or the chat icon when no agent is known. */
    private fun showAnswerer(name: String, agent: AgentKind?, canChoose: Boolean) {
        val chip = binding.agentNoteAnsweredBy
        val plainTint = plainAnswererIconTint
        binding.agentNoteAnsweredByRow.visibility = View.VISIBLE
        chip.text = name
        chip.setChipIconResource(agent?.icon ?: R.drawable.ic_agent_conversation)
        chip.chipIconTint = if (agent != null) null else plainTint
        chip.isCloseIconVisible = canChoose
        binding.agentNoteAnsweredByRow.isEnabled = canChoose
        val said = getString(
            R.string.agent_note_answered_by,
            agent?.let { getString(R.string.agent_note_answerer_with_agent, name, it.displayName) } ?: name,
        )
        binding.agentNoteAnsweredByRow.contentDescription =
            if (canChoose) getString(R.string.agent_note_answered_by_chip_description, said) else said
    }

    /** Asks the reply wakers which agent runs each session, at most every few minutes, then shows the chip again. */
    private fun refreshSessionKinds() {
        if (!AgentSessionKinds.claimRefresh()) return
        val app = applicationContext
        lifecycleScope.launch {
            var sessions: List<SendToAgent.Recipient>? = null
            try {
                sessions = withContext(Dispatchers.IO) {
                    runCatching { SendToAgent.recipients(AgentNotes.api(app).wakers()) }
                        .onFailure { Log.w(AgentNotes.TAG, "agent kinds not listed: ${it.javaClass.simpleName}") }.getOrNull()
                }
            } finally {
                AgentSessionKinds.refreshed(sessions)
            }
            if (sessions != null && !isFinishing && !isDestroyed) updateAnsweredByChip()
        }
    }

    /**
     * Opens the conversation that sent [note], with the comment on the clipboard (and which note it
     * answers), so pasting it there wakes that conversation with the user's words.
     */
    private fun openConversation(note: AgentNote, comment: String?, replied: Boolean) {
        val text = agentNoteReplyForConversation(note.title, note.noteId, comment, replied)
        if (text != null) {
            (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager)
                .setPrimaryClip(android.content.ClipData.newPlainText(getString(R.string.agent_note), text))
            Toast.makeText(applicationContext, R.string.agent_note_reply_copied, Toast.LENGTH_SHORT).show()
        }
        AgentConversationLinks.openOrExplain(this, note)
    }

    private fun updateUndoRedo() {
        val document = canvasDocument
        binding.agentNoteUndo.isEnabled = document?.canUndo == true
        binding.agentNoteUndo.alpha = if (document?.canUndo == true) 1f else 0.38f
        binding.agentNoteRedo.isEnabled = document?.canRedo == true
        binding.agentNoteRedo.alpha = if (document?.canRedo == true) 1f else 0.38f
    }

    override fun onDocumentChanged() = updateUndoRedo()

    /**
     * A tapped link of the note: a Library PDF page opens in the reader, a web page in Thoughts' own page view.
     * The reader keeps this note in its history, so its Back arrow comes back here.
     */
    override fun onLinkTapped(link: AgentNoteLink) {
        // A reading overlay: its document on the Overlay tab, on that overlay.
        com.gitlab.mudlej.MjPdfReader.ui.links.parseReadingOverlayLink(link.href)?.let { overlay ->
            val file = com.gitlab.mudlej.MjPdfReader.ui.links.readingOverlayDocument(overlay.documentId)
            if (file == null) {
                AppSnackbar.make(binding.root, R.string.reading_overlay_link_document_missing, Snackbar.LENGTH_LONG).show()
                return
            }
            ReaderNoteHistory.forget()
            invalidateOptionsMenu()
            startActivity(Intent(this, MainActivity::class.java).apply {
                action = Intent.ACTION_VIEW
                data = Uri.fromFile(file)
                putExtra(com.gitlab.mudlej.MjPdfReader.ui.links.EXTRA_READING_OVERLAY_ID, overlay.overlayId)
                putExtra(EXTRA_AGENT_NOTE_PLACE, placeOnScreen().toJson())
            })
            return
        }
        val remote = parseRemotePdfLink(link.href)
        if (remote != null) {
            val file = installedRemotePdf(ThoughtsLocalStore.currentPdfs(), remote.filename)
            if (file == null) {
                AppSnackbar.make(binding.root, R.string.remote_pdf_link_unavailable, Snackbar.LENGTH_LONG).show()
                return
            }
            // Following a link starts a new way on from this note.
            ReaderNoteHistory.forget()
            invalidateOptionsMenu()
            startActivity(Intent(this, MainActivity::class.java).apply {
                action = Intent.ACTION_VIEW
                data = Uri.fromFile(file)
                putExtra(EXTRA_REMOTE_PDF_LINK, link.href)
                putExtra(EXTRA_AGENT_NOTE_PLACE, placeOnScreen().toJson())
            })
            return
        }
        if (!link.href.startsWith("https://", ignoreCase = true) && !link.href.startsWith("http://", ignoreCase = true)) return
        // A web page opens in Thoughts, at the passage its text fragment names; the browser only when it cannot.
        com.gitlab.mudlej.MjPdfReader.ui.html.LivePageActivity.linkIntent(this, link.href, link.label)?.let {
            startActivity(it)
            return
        }
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link.href)).addCategory(Intent.CATEGORY_BROWSABLE))
        } catch (_: ActivityNotFoundException) {
            AppSnackbar.make(binding.root, R.string.agent_note_link_no_app, Snackbar.LENGTH_LONG).show()
        }
    }

    /** This note as a place of the reader's history: which note, and how its picture is zoomed and scrolled. */
    private fun placeOnScreen(): AgentNotePlace {
        val viewport = binding.agentNoteCanvas.viewport
        return AgentNotePlace(noteId, replyId, noteTitle, viewport?.zoom, viewport?.left ?: 0f, viewport?.top ?: 0f)
    }

    /**
     * Back or Forward on a note that a reader tab's arrow showed: that tab comes to the front and
     * takes the step from the note's place in its history.
     */
    /** The reader tab read last, when it is still open (and is not this window). */
    private fun lastDocumentTask(): ActivityManager.AppTask? {
        val readerTaskId = ReaderNoteHistory.lastReaderTaskId?.takeIf { it != taskId } ?: return null
        return runCatching {
            getSystemService(ActivityManager::class.java).appTasks.firstOrNull { appTaskId(it) == readerTaskId }
        }.getOrNull()
    }

    /** Back on a note no reader arrow showed: the document read last comes to the front, as it was. */
    private fun backToLastDocument() {
        val task = lastDocumentTask()
        if (task != null) {
            hideKeyboard()
            try {
                ReaderNoteHistory.lastReaderTaskId?.let(AgentNotesListActivity::closeOverDocument)
                task.moveToFront()
                return
            } catch (error: RuntimeException) {
                Log.w(AgentNotes.TAG, "document tab not shown: ${error.javaClass.simpleName}")
            }
        }
        ReaderNoteHistory.lastReaderTaskId?.let(ReaderNoteHistory::readerClosed)
        invalidateOptionsMenu()
    }

    private fun stepReaderHistory(back: Boolean) {
        val shown = ReaderNoteHistory.shownFor(noteId, replyId)
        if (shown == null) {
            if (back) backToLastDocument()
            return
        }
        val task = runCatching {
            getSystemService(ActivityManager::class.java).appTasks.firstOrNull { appTaskId(it) == shown.readerTaskId }
        }.getOrNull()
        if (task != null) {
            hideKeyboard()
            ReaderNoteHistory.request(shown.readerTaskId, back)
            try {
                AgentNotesListActivity.closeOverDocument(shown.readerTaskId)
                task.moveToFront()
                return
            } catch (error: RuntimeException) {
                Log.w(AgentNotes.TAG, "reader tab not shown: ${error.javaClass.simpleName}")
                ReaderNoteHistory.returned(shown.readerTaskId)
            }
        }
        // The tab was closed: its history went with it.
        ReaderNoteHistory.forget()
        invalidateOptionsMenu()
    }

    @Suppress("DEPRECATION")
    private fun appTaskId(task: ActivityManager.AppTask): Int? = runCatching {
        val info = task.taskInfo
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) info.taskId else info.id
    }.getOrNull()

    override fun onLimitReached() {
        AppSnackbar.make(binding.root, R.string.agent_note_too_many_strokes, Snackbar.LENGTH_LONG).show()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        // A note that just arrived waits behind the dot on Agent notes instead of replacing the one being read.
        // Back and Forward always, where the reader has them: they lead on in the history of the reader
        // tab whose arrow showed this note; without one, Back goes back to the document read last.
        // Each is dimmed when it has nowhere to go.
        val shown = ReaderNoteHistory.shownFor(noteId, replyId)
        val backEnabled = if (shown != null) shown.canGoBack else lastDocumentTask() != null
        listOf(
            Triple(MENU_HISTORY_BACK, R.string.nav_back, R.drawable.ic_nav_back) to backEnabled,
            Triple(MENU_HISTORY_FORWARD, R.string.nav_forward, R.drawable.ic_nav_forward) to (shown?.canGoForward == true),
        ).forEach { (item, enabled) ->
            menu.add(Menu.NONE, item.first, Menu.NONE, item.second).apply {
                setIcon(item.third)
                setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
                isEnabled = enabled
                icon?.mutate()?.alpha = if (enabled) 255 else (255 * DIMMED_ALPHA).toInt()
            }
        }
        // No ⋮ menu: All notes is the button next to Home, and Open in Claude went.
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean = when (item.itemId) {
        android.R.id.home -> {
            startActivity(Intent(this, HomeActivity::class.java))
            true
        }
        MENU_HISTORY_BACK -> {
            stepReaderHistory(back = true)
            true
        }
        MENU_HISTORY_FORWARD -> {
            stepReaderHistory(back = false)
            true
        }
        else -> super.onOptionsItemSelected(item)
    }

    private fun fillComment(text: String) {
        val field = binding.agentNoteCommentField
        if (field.text?.toString() == text) return
        fillingComment = true
        field.setText(text)
        field.setSelection(field.length())
        fillingComment = false
    }

    /**
     * The message box as in Claude's app: folded, + · comment (one line) · Send on one row; open while the comment
     * is being written, the comment across the whole width (two lines, growing to five) with + and Send under it.
     * Only constraints change, so the field keeps its focus and the keyboard.
     */
    private fun foldComposer(open: Boolean) {
        if (composerOpen == open) return
        composerOpen = open
        val field = binding.agentNoteCommentField
        val parent = ConstraintSet.PARENT_ID
        ConstraintSet().apply {
            clone(binding.agentNoteComposer)
            if (open) {
                connect(field.id, ConstraintSet.START, parent, ConstraintSet.START)
                connect(field.id, ConstraintSet.END, parent, ConstraintSet.END)
            } else {
                connect(field.id, ConstraintSet.START, binding.agentNoteAdd.id, ConstraintSet.END)
                connect(field.id, ConstraintSet.END, binding.agentNoteSend.id, ConstraintSet.START)
            }
            for (button in listOf(binding.agentNoteAdd, binding.agentNoteSend)) {
                clear(button.id, ConstraintSet.TOP)
                clear(button.id, ConstraintSet.BOTTOM)
                if (open) {
                    connect(button.id, ConstraintSet.TOP, field.id, ConstraintSet.BOTTOM)
                } else {
                    connect(button.id, ConstraintSet.TOP, field.id, ConstraintSet.TOP)
                    connect(button.id, ConstraintSet.BOTTOM, field.id, ConstraintSet.BOTTOM)
                }
            }
        }.applyTo(binding.agentNoteComposer)
        field.minLines = if (open) 2 else 1
        field.maxLines = if (open) 5 else 1
        field.gravity = (if (open) Gravity.TOP else Gravity.CENTER_VERTICAL) or Gravity.START
        // Folded with a long comment: its start shows, as a one-line box would.
        if (!open) field.scrollTo(0, 0)
    }

    private fun hideKeyboard() {
        val field = binding.agentNoteCommentField
        if (!field.hasFocus()) return
        getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(field.windowToken, 0)
        field.clearFocus()
    }

    override fun onResume() {
        super.onResume()
        tabs?.refresh(isFullscreen = false)
        // The reader may have taken its step back since: the arrows follow.
        invalidateOptionsMenu()
    }

    override fun onPause() {
        super.onPause()
        if (::viewModel.isInitialized) viewModel.saveDraft()
    }

    override fun onDestroy() {
        tabs?.release()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_NOTE_ID = "agent_note_id"
        const val EXTRA_REPLY_ID = "agent_note_reply_id"
        private const val EXTRA_START_TOOL = "agent_note_start_tool"
        private const val EXTRA_START_MESSAGE = "agent_note_start_message"
        /** Back, Forward, ‹ and › where they cannot go, as the reader dims its arrows. */
        private const val DIMMED_ALPHA = 0.38f
        /** The sent picture is decoded at most about this long on its longer side. */
        private const val SENT_PICTURE_MAX_PX = 1600
        private const val MENU_HISTORY_BACK = 5
        private const val MENU_HISTORY_FORWARD = 6
        // Every note opens in the one notes window (launchMode singleTask); the data tells notes and replies apart.
        fun intent(context: Context, noteId: String): Intent =
            Intent(context, AgentNoteActivity::class.java)
                .setData(tabUri(noteId))
                .putExtra(EXTRA_NOTE_ID, noteId)

        /** A page from the reader (a note from this phone, not sent yet), opened with [tool] and the [message] typed so far. */
        fun pageIntent(context: Context, noteId: String, tool: AnnotationCanvasView.Mode, message: String?): Intent =
            intent(context, noteId)
                .putExtra(EXTRA_START_TOOL, tool.name)
                .putExtra(EXTRA_START_MESSAGE, message)

        /** The note (or reply) of [place], shown by a reader's Back or Forward as it was when its link was followed. */
        fun historyIntent(context: Context, place: AgentNotePlace): Intent =
            (place.replyId?.let { replyIntent(context, place.noteId, it) } ?: intent(context, place.noteId))
                .putExtra(EXTRA_AGENT_NOTE_PLACE, place.toJson())

        fun replyIntent(context: Context, noteId: String, replyId: String): Intent =
            Intent(context, AgentNoteActivity::class.java)
                .setData(tabUri(noteId).buildUpon().appendPath("reply").appendPath(replyId).build())
                .putExtra(EXTRA_NOTE_ID, noteId)
                .putExtra(EXTRA_REPLY_ID, replyId)

        private const val STATE_PHONE_PHOTO = "phone_photo_file"
        private const val ADD_GLASSES = 1
        private const val ADD_PHONE_CAMERA = 2
        private const val ADD_GALLERY = 3
        private const val SEND_NEW_SESSION = 4
        /** A picture's square over the comment, in dp. */
        private const val THUMB_DP = 56

        private fun tabUri(noteId: String): Uri =
            Uri.Builder().scheme(AGENT_NOTE_TAB_SCHEME).authority("note").appendPath(noteId).build()
    }
}

/** A page sent with the glasses' picture says where the picture is (it is drawn under the page). */
private const val PAGE_PICTURE_LINE = "Under the page: a picture from my glasses."
/** The same for a photo the phone's camera took (PictureSource.PHONE). */
private const val PAGE_PHONE_PICTURE_LINE = "Under the page: a photo from my phone."
/** The same for a picture from the phone's gallery (PictureSource.GALLERY). */
private const val PAGE_GALLERY_PICTURE_LINE = "Under the page: a picture from my phone's gallery."

/**
 * Which agent runs each session, by its id, from the reply wakers' sessions (`GET /v1/agent-notes/wakers`, their
 * `kind`): the symbol on the note screen's chip for a session the note itself does not place. Kept for the app's
 * life and asked again at most every five minutes.
 */
private object AgentSessionKinds {
    private const val FRESH_MILLIS = 5 * 60_000L

    @Volatile private var kinds: Map<String, String> = emptyMap()
    private var askedAt = 0L
    private var asking = false

    /** The agent of [sessionId]; a listed session without a kind is a Claude Code one (wakers before kinds). */
    fun of(sessionId: String?): AgentKind? = sessionId?.let { kinds[it] }?.let { AgentKind.of(it) ?: AgentKind.CLAUDE }

    @Synchronized
    fun remember(sessions: List<SendToAgent.Recipient>) {
        kinds = sessions.associate { it.sessionId to it.kind }
        askedAt = android.os.SystemClock.elapsedRealtime()
    }

    /** True when the caller should ask now: never asked, or not within five minutes, and nobody is asking. */
    @Synchronized
    fun claimRefresh(): Boolean {
        val now = android.os.SystemClock.elapsedRealtime()
        if (asking || (askedAt != 0L && now - askedAt < FRESH_MILLIS)) return false
        asking = true
        return true
    }

    /** The answer of a claimed ask; null when it failed (asked again after five minutes). */
    @Synchronized
    fun refreshed(sessions: List<SendToAgent.Recipient>?) {
        asking = false
        if (sessions != null) remember(sessions) else askedAt = android.os.SystemClock.elapsedRealtime()
    }
}
