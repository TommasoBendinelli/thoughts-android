// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.agentnotes

import androidx.annotation.DrawableRes
import com.gitlab.mudlej.MjPdfReader.R

/**
 * Which agent runs a session, shown as a symbol where the note screen names who answers.
 */
enum class AgentKind(val displayName: String, @DrawableRes val icon: Int) {
    CLAUDE("Claude", R.drawable.ic_agent_claude),
    CODEX("Codex", R.drawable.ic_agent_codex),
    /** Antigravity's agent. */
    GEMINI("Gemini", R.drawable.ic_agent_gemini);

    companion object {
        /**
         * The agent of a session kind (a waker's `kind`: codex, antigravity, or a Claude Code one such as desktop,
         * terminal, remote_control or headless) or of a note's `origin.conversation_agent` (claude, codex,
         * antigravity). Null when nothing is said.
         */
        fun of(kind: String?): AgentKind? = when (kind?.trim()?.lowercase()) {
            null, "" -> null
            "codex" -> CODEX
            "antigravity", "gemini" -> GEMINI
            else -> CLAUDE
        }
    }
}
