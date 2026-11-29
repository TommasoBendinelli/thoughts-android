// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.data.problemreport

import com.google.gson.JsonArray
import com.google.gson.JsonNull
import com.google.gson.JsonObject

/**
 * A problem report (thoughts-server protocol/problem-reports.md): what the person wrote, a picture of
 * the screen and the app's own logs, for the person who runs the server. Pure helpers, so they can
 * be tested without Android.
 */
object ProblemReports {
    /** The longer side of a sent picture, in pixels. */
    const val MAX_PICTURE_SIDE = 2560
    /** What the logs of one report may hold together, in bytes (the server takes 8 MB). */
    const val MAX_LOG_BYTES = 6 * 1024 * 1024
    /** The server keeps at most this much of the context (protocol/problem-reports.md). */
    const val MAX_CONTEXT_CHARS = 2_000

    data class Log(val name: String, val text: String)

    data class App(val version: String, val os: String, val device: String)

    /** [width] × [height] scaled down so the longer side is at most [MAX_PICTURE_SIDE]. */
    fun scaledSize(width: Int, height: Int): Pair<Int, Int> {
        val longer = maxOf(width, height)
        if (longer <= MAX_PICTURE_SIDE || longer <= 0) return width to height
        val scale = MAX_PICTURE_SIDE.toDouble() / longer
        return maxOf(1, (width * scale).toInt()) to maxOf(1, (height * scale).toInt())
    }

    /** Logs cut so that together they stay under [limit] bytes; each keeps its newest part, from a line start. */
    fun fitted(logs: List<Log>, limit: Int = MAX_LOG_BYTES): List<Log> {
        var left = limit
        val kept = mutableListOf<Log>()
        for (log in logs) {
            if (log.text.isEmpty() || left <= 0) continue
            var bytes = log.text.toByteArray(Charsets.UTF_8)
            if (bytes.size > left) {
                // The limit is reached: this log keeps its newest whole lines, and the logs after it are left out.
                bytes = bytes.copyOfRange(bytes.size - left, bytes.size)
                val newline = bytes.indexOf('\n'.code.toByte())
                bytes = if (newline >= 0) bytes.copyOfRange(newline + 1, bytes.size) else ByteArray(0)
                if (bytes.isNotEmpty()) kept += log.copy(text = String(bytes, Charsets.UTF_8))
                break
            }
            left -= bytes.size
            kept += log
        }
        return kept
    }

    /** The POST /v1/problem-reports body. */
    /** [context] says where the person was, e.g. "Reader: notes.pdf · page 4 of 12"; null leaves it out. */
    fun body(kind: String, description: String, pictureBase64: String?, logs: List<Log>, app: App, clientTime: String,
             context: String? = null): JsonObject =
        JsonObject().apply {
            addProperty("kind", kind)
            addProperty("description", description.trim())
            context?.trim()?.takeIf(String::isNotEmpty)?.let { addProperty("context", it.take(MAX_CONTEXT_CHARS)) }
            addProperty("client_time", clientTime)
            add("app", JsonObject().apply {
                addProperty("name", "thoughts-android")
                addProperty("version", app.version)
                addProperty("platform", "android")
                addProperty("os", app.os)
                addProperty("device", app.device)
            })
            add("screenshot", pictureBase64?.let { JsonObject().apply { addProperty("data", it) } } ?: JsonNull.INSTANCE)
            add("logs", JsonArray().apply {
                logs.forEach { log -> add(JsonObject().apply { addProperty("name", log.name); addProperty("text", log.text) }) }
            })
        }

    /** A refusal or failure in words; [status] 0 when the server could not be reached. */
    fun failure(status: Int, answer: JsonObject): String {
        val detail = answer.get("detail")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
        return when {
            status == 0 -> "Could not reach the Thoughts server. Check the connection and try again."
            status == 401 -> "Sign in to your Thoughts server first."
            status == 404 -> "This Thoughts server cannot take problem reports yet."
            status == 413 && detail.isEmpty() -> "The report is too large. Leave out the logs and try again."
            detail.isNotEmpty() -> detail
            else -> "The server could not keep the report ($status). Try again later."
        }
    }

    /** Size in words, e.g. "1.2 MB". */
    fun size(bytes: Long): String = when {
        bytes >= 1024 * 1024 -> String.format(java.util.Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024.0))
        bytes >= 1024 -> "${bytes / 1024} KB"
        else -> "$bytes bytes"
    }
}
