// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.agentnotes

import android.content.Context
import com.gitlab.mudlej.MjPdfReader.R
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.util.Log
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNote
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNotes
import com.gitlab.mudlej.MjPdfReader.data.serveragent.ServerAgent
import com.google.gson.JsonObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.time.Instant
import java.util.UUID

/**
 * "Start a new study session" without copying: a page (origin.kind phone_page) whose origin.start_session asks the
 * reply waker of the computer where the glasses captures arrive to start a new Claude session with the page's text
 * as its prompt. copy_for_agent lets the page hold a prompt longer than an ordinary page's 4000 characters
 * (thoughts-server protocol/agent-notes.md, "Copy for agent's text"); a waker that starts sessions never treats it
 * as pasted context. The waker answers with a note "Study session started" (or why it could not start one).
 * With origin.where "server" the Thoughts server runs the session itself, with the person's own Anthropic API key
 * (protocol/server-agents.md), and answers with "Study session started on the server" (or why not).
 */
internal object StudySessionStart {
    /** The agents a computer can start: the value sent in origin.agent. */
    const val CLAUDE = "claude"
    const val CODEX = "codex"
    /** Antigravity on the Mac, as the Mac's New Session ▸ Antigravity. */
    const val ANTIGRAVITY = "antigravity"
    /** The agents a computer can start, in the order they are offered. */
    val AGENTS = listOf(CLAUDE, CODEX, ANTIGRAVITY)
    private const val PREFERENCES = "study_session_start"
    private const val AGENT = "agent"
    private const val WHERE = "where"

    /**
     * The page's origin: a page from this phone that asks for a new session with [agent] on a computer, or on the
     * Thoughts server when [where] is [ServerAgent.WHERE_SERVER] (the server runs Claude: no agent to choose).
     */
    fun origin(agent: String = CLAUDE, where: String = ServerAgent.WHERE_COMPUTER): JsonObject = JsonObject().apply {
        addProperty("kind", AgentNote.PHONE_PAGE)
        addProperty("start_session", true)
        addProperty("copy_for_agent", true)
        if (where == ServerAgent.WHERE_SERVER) {
            addProperty("where", ServerAgent.WHERE_SERVER)
        } else {
            addProperty("agent", agent.takeIf { it in AGENTS } ?: CLAUDE)
            addProperty("where", ServerAgent.WHERE_COMPUTER)
        }
    }

    /** Who a start page starts: [agent] (one of [AGENTS]) on a computer, or Claude on the server ([where]). */
    data class Start(val agent: String, val where: String) {
        val onServer: Boolean get() = where == ServerAgent.WHERE_SERVER
    }

    /** The new session [origin] asks for (a computer's Claude Code when it says nothing else). */
    fun startOf(origin: JsonObject?): Start {
        fun field(key: String) = origin?.get(key)?.takeIf { it.isJsonPrimitive }?.asString
        return if (field("where") == ServerAgent.WHERE_SERVER) Start(CLAUDE, ServerAgent.WHERE_SERVER)
        else Start(field("agent")?.takeIf { it in AGENTS } ?: CLAUDE, ServerAgent.WHERE_COMPUTER)
    }

    /**
     * A session picture's [origin], starting [start] instead of the session it asked for; the rest of it (card,
     * comment) stays.
     */
    fun withStart(origin: JsonObject?, start: Start): JsonObject = (origin?.deepCopy() ?: JsonObject()).apply {
        remove("agent")
        remove("where")
        origin(start.agent, start.where).entrySet().forEach { (key, value) -> add(key, value) }
    }

    /**
     * A glasses picture that starts the session: a start page as [origin] says, kept on the phone
     * unsent ([preparePicture]) so the user can draw on it and comment; its Send starts the session with it.
     */
    fun pictureOrigin(agent: String = CLAUDE, where: String = ServerAgent.WHERE_COMPUTER): JsonObject =
        origin(agent, where).apply { addProperty("session_picture", true) }

    /**
     * What a session picture's first Send sends as its message: the session's [prompt], then where it starts (the
     * picture, page [noteId], which the started session's get_note shows with the drawing) and the user's [comment].
     */
    fun pictureMessage(prompt: String, noteId: String, comment: String?, card: Boolean = false): String = buildString {
        append(prompt.trimEnd())
        if (card) {
            append("\n- This session starts from my page ").append(noteId)
            append(", with what I wrote or drew on it. Call get_note(note_id=\"").append(noteId)
            append("\") to see it, and answer it first with a note.")
        } else {
            append("\n- This session starts from my glasses picture: page ").append(noteId)
            append(", with what I drew on it. Call get_note(note_id=\"").append(noteId)
            append("\") to see it, and answer it first with a note on that picture.")
        }
        comment?.trim()?.takeIf(String::isNotEmpty)?.let { append("\n- My comment on the picture: ").append(it) }
        append("\n")
    }

    /**
     * What a note sent to a new session sends as its message (hold Send on a note): the session's
     * [prompt], then where it starts: page [noteId], the note on screen ([title], its words [noteText]) with what was
     * drawn on it, and the user's [comment]. The note it came from is not named: get_note on it would claim its replies.
     */
    fun noteMessage(prompt: String, noteId: String, title: String?, noteText: String?, comment: String?, picture: String? = null): String = buildString {
        append(prompt.trimEnd())
        append("\n- This session starts from my page ").append(noteId)
        title?.trim()?.takeIf(String::isNotEmpty)?.let { append(", the note \"").append(it).append('"') }
        append(", with what I drew on it. Call get_note(note_id=\"").append(noteId)
        append("\") to see it, and answer it first with a note.")
        noteText?.trim()?.takeIf(String::isNotEmpty)?.let { append("\n- The note's own words: ").append(it.take(NOTE_TEXT_CHARACTERS)) }
        comment?.trim()?.takeIf(String::isNotEmpty)?.let { append("\n- My comment on it: ").append(it) }
        picture?.let { append("\n- ").append(it) }
        append("\n")
    }

    /** "Claude Code", "Codex", "Antigravity": [agent]'s name as the phone shows it. */
    fun agentName(context: Context, agent: String): String = context.getString(when (agent) {
        CODEX -> R.string.agent_notes_session_agent_codex
        ANTIGRAVITY -> R.string.agent_notes_session_agent_antigravity
        else -> R.string.agent_notes_session_agent_claude
    })

    /** The note's own words kept in [noteMessage]: enough to say what it is about. */
    private const val NOTE_TEXT_CHARACTERS = 2_000

    /**
     * The glasses' [jpeg] as an unsent page note on this phone ([pictureOrigin]), kept as the glasses took it: no
     * scaling or re-encoding (the picture of the screen looked poor when shrunk to 1200 px).
     * Returns it. Off the main thread.
     */
    fun preparePicture(context: Context, jpeg: ByteArray, title: String, agent: String, where: String): AgentNote {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw IOException("The glasses picture could not be read")
        val note = AgentNote(
            noteId = UUID.randomUUID().toString(),
            createdAt = Instant.now().toString(),
            title = title,
            mediaType = "image/jpeg",
            imageWidth = bounds.outWidth,
            imageHeight = bounds.outHeight,
            imageBytes = jpeg.size.toLong(),
            origin = pictureOrigin(agent, where),
        )
        AgentNotes.store(context.applicationContext).saveNote(note, jpeg)
        return note
    }

    /**
     * Start without a picture:
     * a blank page, kept unsent on the phone as a session picture is ([pictureOrigin] with `card`), to write or draw on;
     * its Send starts the session. Returns it. Off the main thread.
     */
    fun prepareCard(context: Context, title: String, agent: String, where: String): AgentNote {
        val bitmap = Bitmap.createBitmap(CARD_WIDTH, CARD_HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(95, 99, 104)
            textSize = 40f
            typeface = Typeface.DEFAULT_BOLD
        }
        canvas.drawText(title, 64f, 96f, paint)
        val png = ByteArrayOutputStream().use { output ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
            bitmap.recycle()
            output.toByteArray()
        }
        val note = AgentNote(
            noteId = UUID.randomUUID().toString(),
            createdAt = Instant.now().toString(),
            title = title,
            imageWidth = CARD_WIDTH,
            imageHeight = CARD_HEIGHT,
            imageBytes = png.size.toLong(),
            origin = pictureOrigin(agent, where).apply { addProperty("card", true) },
        )
        AgentNotes.store(context.applicationContext).saveNote(note, png)
        return note
    }

    private const val CARD_WIDTH = 1200
    private const val CARD_HEIGHT = 1600

    /** How a session picture's drawing is sent: JPEG at this quality, sharp yet a few MB rather than a 15 MB PNG. */
    const val PICTURE_JPEG_QUALITY = 92

    /** The agent chosen last time (Claude Code at first). */
    fun agent(context: Context): String =
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).getString(AGENT, CLAUDE).takeIf { it in AGENTS } ?: CLAUDE

    fun setAgent(context: Context, agent: String) {
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).edit().putString(AGENT, agent).apply()
    }

    /** Where the session runs, as chosen last time (my computer at first). */
    fun where(context: Context): String =
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).getString(WHERE, ServerAgent.WHERE_COMPUTER)
            .takeIf { it == ServerAgent.WHERE_SERVER } ?: ServerAgent.WHERE_COMPUTER

    fun setWhere(context: Context, where: String) {
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).edit().putString(WHERE, where).apply()
    }

    /** Sends the page; true when the server has it. Off the main thread. */
    fun send(context: Context, title: String, prompt: String, agent: String = CLAUDE, where: String = ServerAgent.WHERE_COMPUTER): Boolean {
        val app = context.applicationContext
        return try {
            val png = picture(title)
            val note = AgentNote(
                noteId = UUID.randomUUID().toString(),
                createdAt = Instant.now().toString(),
                title = title,
                message = prompt,
                imageWidth = WIDTH,
                imageHeight = HEIGHT,
                imageBytes = png.size.toLong(),
                origin = origin(agent, where),
            )
            AgentNotes.store(app).saveNote(note, png)
            val created = AgentNotes.api(app).createNote(note, png, 0)
            AgentNotes.store(app).updateNote(created)
            true
        } catch (error: IOException) {
            Log.w(AgentNotes.TAG, "study session not started: ${error.javaClass.simpleName}")
            false
        } catch (error: IllegalStateException) {
            Log.w(AgentNotes.TAG, "study session not started: ${error.javaClass.simpleName}")
            false
        }
    }

    private const val WIDTH = 1200
    private const val HEIGHT = 480

    /** The page's picture (a page needs one): its title on a plain card. */
    private fun picture(title: String): ByteArray {
        val bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(32, 33, 36)
            textSize = 64f
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText(title, WIDTH / 2f, HEIGHT / 2f + 22f, paint)
        return ByteArrayOutputStream().use { output ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
            bitmap.recycle()
            output.toByteArray()
        }
    }
}
