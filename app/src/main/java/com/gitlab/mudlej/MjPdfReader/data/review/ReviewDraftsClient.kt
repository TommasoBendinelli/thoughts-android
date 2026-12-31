// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.data.review

import com.gitlab.mudlej.MjPdfReader.data.sync.ThoughtsServerConfig
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLConnection
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.util.Collections

/** The server's review-draft endpoints (protocol/review-drafts.md §2), as the phone uses them. Blocking. */
interface ReviewDraftsApi {
    /** What the server can do (its capability names, from `/v1/health`). */
    fun capabilities(): Set<String>
    /** Stores the card's before step and answers its record, or the tombstone when [content] is empty. */
    fun put(cardId: String, content: ReviewDraftContent, basedOnAnswerAt: Instant?): ReviewDraftRecord
    /** Deletes the card's draft with [reason] and answers the tombstone. */
    fun delete(cardId: String, reason: String): ReviewDraftRecord
    /** The card's draft; null when it has none (404 `review_draft_not_found`). */
    fun get(cardId: String): ReviewDraftRecord?
    /** The changes after [after] (every current draft without it), waiting up to [wait] seconds for one. */
    fun changes(after: Long?, wait: Int): ReviewDraftChanges
    /** Ends a changes request that is waiting, so a stopped poll ends at once; writes go on. */
    fun abortChanges() = Unit
}

/** The server answered with an HTTP error; [errorCode] is its `error_code` when it sent one. */
class ReviewDraftsHttpException(val statusCode: Int, val errorCode: String?, message: String) : IOException(message) {
    /** The same request again cannot succeed (refused content, too large). */
    val permanent: Boolean get() = statusCode == 400 || statusCode == 413 || statusCode == 422
}

/** No Thoughts server is configured on this phone. */
class ReviewDraftsNotConfiguredException : IOException("The Thoughts server is not configured")

/**
 * HTTP client for `/v1/review-drafts` with the device token the app uses for every other /v1 call.
 * Call it off the main thread. [log] receives one line per request with status and timing, never
 * the content.
 */
class ReviewDraftsClient(
    private val config: () -> ThoughtsServerConfig?,
    private val connectionFactory: (URL) -> URLConnection = { it.openConnection() },
    private val connectTimeoutMillis: Int = 10_000,
    private val readTimeoutMillis: Int = 20_000,
    private val log: (String) -> Unit = {},
) : ReviewDraftsApi {
    /** The changes requests in flight, for [abortChanges]. */
    private val waiting = Collections.synchronizedSet(mutableSetOf<HttpURLConnection>())

    override fun capabilities(): Set<String> =
        request("GET", "/v1/health", label = "capabilities").get("capabilities")
            ?.takeIf(JsonElement::isJsonArray)?.asJsonArray
            ?.mapNotNullTo(linkedSetOf()) { it.takeIf(JsonElement::isJsonPrimitive)?.asString }
            .orEmpty()

    override fun put(cardId: String, content: ReviewDraftContent, basedOnAnswerAt: Instant?): ReviewDraftRecord =
        record(request("PUT", ReviewDrafts.cardPath(cardId), ReviewDrafts.putBody(content, basedOnAnswerAt), label = "put"))

    override fun delete(cardId: String, reason: String): ReviewDraftRecord =
        record(request("DELETE", ReviewDrafts.cardPath(cardId), ReviewDrafts.deleteBody(reason), label = "delete-$reason"))

    override fun get(cardId: String): ReviewDraftRecord? = try {
        record(request("GET", ReviewDrafts.cardPath(cardId), label = "get"))
    } catch (error: ReviewDraftsHttpException) {
        if (error.statusCode == 404) null else throw error
    }

    override fun changes(after: Long?, wait: Int): ReviewDraftChanges {
        val bounded = wait.coerceIn(0, ReviewDrafts.WAIT_SECONDS)
        val json = request("GET", ReviewDrafts.changesPath(after, bounded), readTimeout = (bounded + 15) * 1000,
            label = "changes", longPoll = true)
        return ReviewDrafts.parseChanges(json, after)
    }

    override fun abortChanges() {
        synchronized(waiting) { waiting.toList() }.forEach { runCatching { it.disconnect() } }
    }

    private fun record(json: JsonObject): ReviewDraftRecord =
        ReviewDrafts.parseRecord(json) ?: throw IOException("The server's answer is not a review draft")

    private fun request(
        method: String,
        path: String,
        body: String? = null,
        readTimeout: Int = readTimeoutMillis,
        label: String,
        longPoll: Boolean = false,
    ): JsonObject {
        val server = config() ?: throw ReviewDraftsNotConfiguredException()
        val started = System.nanoTime()
        val url = URI.create(server.baseUrl.trimEnd('/') + path).toURL()
        val connection = connectionFactory(url) as HttpURLConnection
        if (longPoll) waiting += connection
        try {
            connection.requestMethod = method
            connection.connectTimeout = connectTimeoutMillis
            connection.readTimeout = readTimeout
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("Authorization", "Bearer ${server.token}")
            com.gitlab.mudlej.MjPdfReader.data.sync.TokenConnections.reportCapabilities(connection)
            connection.setRequestProperty("Accept", "application/json")
            val bytes = body?.toByteArray(StandardCharsets.UTF_8)
            if (bytes != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                connection.setFixedLengthStreamingMode(bytes.size)
                connection.outputStream.use { it.write(bytes) }
            }
            val status = connection.responseCode
            if (status !in 200..299) {
                val error = runCatching { connection.errorStream?.use { parse(readLimited(it)) } }.getOrNull()
                val code = error?.get("error_code")?.takeIf { it.isJsonPrimitive }?.asString
                val detail = error?.get("detail")?.takeIf { it.isJsonPrimitive }?.asString
                log("review-drafts $label failed status=$status code=$code ms=${elapsedMs(started)}")
                throw ReviewDraftsHttpException(status, code, detail ?: "Review drafts request failed with HTTP $status")
            }
            val json = parse(readLimited(connection.inputStream))
            log("review-drafts $label ok status=$status ms=${elapsedMs(started)}")
            return json
        } catch (error: IOException) {
            if (error !is ReviewDraftsHttpException) {
                log("review-drafts $label failed ${error.javaClass.simpleName} ms=${elapsedMs(started)}")
            }
            throw error
        } finally {
            if (longPoll) waiting -= connection
            connection.disconnect()
        }
    }

    private fun parse(bytes: ByteArray): JsonObject = try {
        JsonParser.parseString(String(bytes, StandardCharsets.UTF_8)).asJsonObject
    } catch (error: RuntimeException) {
        throw IOException("The server's answer is not a JSON object", error)
    }

    private fun readLimited(input: InputStream): ByteArray = input.use {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val read = it.read(buffer)
            if (read < 0) break
            output.write(buffer, 0, read)
            if (output.size() > MAX_JSON_BYTES) throw IOException("The server's answer is too large")
        }
        output.toByteArray()
    }

    private fun elapsedMs(started: Long) = (System.nanoTime() - started) / 1_000_000

    private companion object {
        /** 200 drafts of 128 KiB at most, with room to spare. */
        const val MAX_JSON_BYTES = 32L * 1024 * 1024
    }
}
