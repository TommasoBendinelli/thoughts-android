// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.agentnotes

import android.content.Context
import android.graphics.Bitmap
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
            addProperty("agent", if (agent == CODEX) CODEX else CLAUDE)
            addProperty("where", ServerAgent.WHERE_COMPUTER)
        }
    }

    /** The agent chosen last time (Claude Code at first). */
    fun agent(context: Context): String =
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).getString(AGENT, CLAUDE).takeIf { it == CODEX } ?: CLAUDE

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
