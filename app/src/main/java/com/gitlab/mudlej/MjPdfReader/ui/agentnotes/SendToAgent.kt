// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.agentnotes

import android.content.Context
import com.google.gson.JsonObject
import java.time.Instant

/**
 * Send to agent, as the Mac's: Copy for agent's text, as is, with the page on screen, to one session a reply waker can
 * wake (agent-notes.md, "Copy for agent's text" and "Pages sent to one session"): a page with
 * `origin.copy_for_agent` and the session in `origin.conversation_id`. The session takes it as context the owner
 * pasted and waits for their request; no note answers it.
 */
internal object SendToAgent {
    /** The server takes Copy for agent's text up to this many characters (4000 for any other note). */
    const val MAX_MESSAGE_CHARACTERS = 60_000
    private const val PREFERENCES = "send_to_agent"
    private const val LAST_SESSION = "last_session"

    /** A session to send to, from `GET /v1/agent-notes/wakers` (as the Mac's Recipient). */
    data class Recipient(
        val sessionId: String,
        val title: String,
        val machine: String,
        /** idle, busy or closed. */
        val state: String,
        /** Its machine's waker beat lately. */
        val live: Boolean,
        val lastActive: Instant?,
        /** The waker's kind of session: codex, antigravity, or a Claude Code one (desktop, terminal, remote_control, headless). */
        val kind: String = "",
    ) {
        /** The agent the session runs: Codex, Antigravity, else Claude (every Claude Code kind). */
        val agentName: String get() = when (kind.trim().lowercase()) {
            "codex" -> "Codex"
            "antigravity" -> "Antigravity"
            else -> "Claude"
        }

        /**
         * "<title> · <agent>" (a session without a title by the start of its id): which agent, not which computer.
         */
        val label: String get() = "$name · $agentName"

        /** The session's title alone (a session without a title by the start of its id). */
        val name: String get() = title.replace(Regex("\\s+"), " ").trim().ifEmpty { "Session ${sessionId.take(8)}" }

        /** The agent as a symbol: Codex, Gemini (Antigravity), else Claude. */
        val agentKind: AgentKind get() = AgentKind.of(kind) ?: AgentKind.CLAUDE

        /** The label, with what the session is doing when it is not simply waiting. */
        val choiceText: String get() = when {
            !live -> "$label · offline"
            state == "busy" -> "$label · busy"
            state == "closed" -> "$label · closed"
            else -> label
        }
    }

    /**
     * The sessions of a wakers answer, one per session: those of live wakers first, then open sessions (idle,
     * busy) before closed ones, then the most recently active; one its waker cannot wake (wakeable false) is left
     * out. [last], the session sent to last time, comes first when it is listed.
     */
    fun recipients(wakers: JsonObject, last: String? = null): List<Recipient> {
        val found = mutableListOf<Recipient>()
        wakers.getAsJsonArray("wakers")?.forEach { element ->
            val waker = element.takeIf { it.isJsonObject }?.asJsonObject ?: return@forEach
            val machine = waker.text("machine")
            val live = waker.get("live")?.takeIf { it.isJsonPrimitive }?.asBoolean == true
            waker.getAsJsonArray("sessions")?.forEach sessions@{ value ->
                val session = value.takeIf { it.isJsonObject }?.asJsonObject ?: return@sessions
                val id = session.text("session_id").trim()
                val wakeable = session.get("wakeable")?.takeIf { it.isJsonPrimitive }?.asBoolean ?: true
                if (id.isEmpty() || !wakeable) return@sessions
                val active = runCatching { Instant.parse(session.text("last_active_at")) }.getOrNull()
                found += Recipient(id, session.text("title"), machine, session.text("state"), live, active, session.text("kind"))
            }
        }
        val ordered = found.sortedWith(
            compareByDescending<Recipient> { it.live }
                .thenByDescending { it.state != "closed" }
                .thenByDescending { it.lastActive ?: Instant.EPOCH },
        ).distinctBy { it.sessionId }
        val first = ordered.firstOrNull { it.sessionId == last } ?: return ordered
        return listOf(first) + (ordered - first)
    }

    /** The page's origin: Send Page's, for [sessionId], holding Copy for agent's text. */
    fun origin(page: Int, pages: Int, documentName: String, sessionId: String): JsonObject =
        StudyPages.origin(page, pages, documentName).apply {
            addProperty("copy_for_agent", true)
            addProperty("conversation_id", sessionId)
        }

    /** The page's title, as the Mac's. */
    fun title(documentName: String, page: Int): String = "Copy for agent: $documentName · page $page"

    fun lastSession(context: Context): String? =
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).getString(LAST_SESSION, null)

    fun rememberLast(context: Context, sessionId: String) {
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).edit().putString(LAST_SESSION, sessionId).apply()
    }

    private fun JsonObject.text(name: String): String =
        get(name)?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
}
