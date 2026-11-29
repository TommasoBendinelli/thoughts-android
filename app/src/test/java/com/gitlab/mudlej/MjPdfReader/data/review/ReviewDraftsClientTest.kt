// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.data.review

import com.gitlab.mudlej.MjPdfReader.data.sync.ThoughtsServerConfig
import com.google.gson.JsonParser
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLConnection
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** protocol/review-drafts.md §2 over HTTP, against a fake server on localhost. */
class ReviewDraftsClientTest {
    private class Recorded(val method: String, val path: String, val headers: Map<String, String>, val body: String)

    private class Reply(val status: Int, val body: String)

    /** A one-request-per-connection HTTP server on localhost, enough for HttpURLConnection. */
    private class FakeServer(private val reply: (Recorded) -> Reply) : AutoCloseable {
        private val socket = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        val requests = CopyOnWriteArrayList<Recorded>()
        val baseUrl = "http://127.0.0.1:${socket.localPort}"
        private val thread = Thread {
            while (!socket.isClosed) {
                val client = runCatching { socket.accept() }.getOrNull() ?: break
                runCatching { client.use(::serve) }
            }
        }.apply { isDaemon = true; start() }

        private fun serve(client: Socket) {
            val input = client.getInputStream()
            val requestLine = readLine(input)
            val headers = mutableMapOf<String, String>()
            while (true) {
                val line = readLine(input)
                if (line.isEmpty()) break
                headers[line.substringBefore(':').trim().lowercase()] = line.substringAfter(':').trim()
            }
            val length = headers["content-length"]?.toInt() ?: 0
            val body = ByteArray(length)
            var read = 0
            while (read < length) {
                val n = input.read(body, read, length - read)
                if (n < 0) break
                read += n
            }
            val parts = requestLine.split(' ')
            val recorded = Recorded(parts[0], parts[1], headers, String(body, StandardCharsets.UTF_8))
            requests += recorded
            val response = reply(recorded)
            val bytes = response.body.toByteArray(StandardCharsets.UTF_8)
            client.getOutputStream().apply {
                write(("HTTP/1.1 ${response.status} Status\r\nContent-Type: application/json\r\n" +
                    "Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n").toByteArray(StandardCharsets.ISO_8859_1))
                write(bytes)
                flush()
            }
        }

        private fun readLine(input: InputStream): String {
            val line = ByteArrayOutputStream()
            while (true) {
                val c = input.read()
                if (c < 0 || c == '\n'.code) break
                if (c != '\r'.code) line.write(c)
            }
            return line.toString(StandardCharsets.ISO_8859_1.name())
        }

        override fun close() {
            socket.close()
            thread.join(1_000)
        }
    }

    private val servers = mutableListOf<FakeServer>()
    private val connections = CopyOnWriteArrayList<URLConnection>()
    private val logs = CopyOnWriteArrayList<String>()
    private val card = "6f1c2d3e-0000-4000-8000-000000000001"
    private val note = "So I think I know, I mean, I have like a rough idea"

    @After fun closeServers() = servers.forEach { it.close() }

    private fun server(reply: (Recorded) -> Reply) = FakeServer(reply).also { servers += it }

    private fun client(baseUrl: String?) = ReviewDraftsClient(
        config = { baseUrl?.let { ThoughtsServerConfig(it, "device-token") } },
        connectionFactory = { url -> url.openConnection().also { connections += it } },
        connectTimeoutMillis = 2_000,
        readTimeoutMillis = 5_000,
        log = { logs += it },
    )

    private fun recordJson(sequence: Int, fromThisDevice: Boolean = true) = """
        {"card_id":"$card","before_tags":["Unsure","OK","Glasses"],"before_note":"$note",
         "based_on_answer_at":"2026-10-04T08:12:00Z","revision":3,"sequence":$sequence,
         "updated_at":"2026-11-22T19:12:03.512Z","from_this_device":$fromThisDevice}
    """.trimIndent()

    @Test fun aPutSendsTheStepWithTheDeviceToken() {
        val server = server { Reply(200, recordJson(1042)) }
        val record = client(server.baseUrl + "/").put(card,
            ReviewDraftContent(listOf("Unsure", "OK", "Glasses"), note), Instant.parse("2026-10-04T08:12:00Z"))

        val request = server.requests.single()
        assertEquals("PUT", request.method)
        assertEquals("/v1/review-drafts/$card", request.path)
        assertEquals("Bearer device-token", request.headers["authorization"])
        assertTrue(request.headers["content-type"].orEmpty().startsWith("application/json"))
        val body = JsonParser.parseString(request.body).asJsonObject
        assertEquals(listOf("Unsure", "OK", "Glasses"), body.getAsJsonArray("before_tags").map { it.asString })
        assertEquals(note, body.get("before_note").asString)
        assertEquals("2026-10-04T08:12:00Z", body.get("based_on_answer_at").asString)
        assertEquals(1042L, record.sequence)
        assertTrue(record.fromThisDevice)
        // The log has the status and timing, never the content.
        assertTrue(logs.single().startsWith("review-drafts put ok status=200"))
        assertFalse(logs.any { "Glasses" in it || note in it })
    }

    @Test fun aDeleteNamesItsReasonAndAnswersTheTombstone() {
        val server = server {
            Reply(200, """{"card_id":"$card","deleted":true,"reason":"answered","revision":4,"sequence":1043,
                "updated_at":"2026-11-22T19:13:00.000Z","from_this_device":true}""")
        }
        val tombstone = client(server.baseUrl).delete(card, ReviewDrafts.REASON_ANSWERED)
        val request = server.requests.single()
        assertEquals("DELETE", request.method)
        assertEquals("/v1/review-drafts/$card", request.path)
        assertEquals("""{"reason":"answered"}""", request.body)
        assertTrue(tombstone.answered)
    }

    @Test fun aCardWithoutADraftAnswersNull() {
        val server = server { Reply(404, """{"detail":"No draft","error_code":"review_draft_not_found"}""") }
        assertNull(client(server.baseUrl).get(card))
        assertEquals("GET", server.requests.single().method)
    }

    @Test fun aRefusedDraftIsAPermanentError() {
        val server = server { Reply(422, """{"detail":"Too many tags","error_code":"invalid_review_draft"}""") }
        try {
            client(server.baseUrl).put(card, ReviewDraftContent(listOf("Sure"), ""), null)
            fail("422 must throw")
        } catch (error: ReviewDraftsHttpException) {
            assertEquals(422, error.statusCode)
            assertEquals("invalid_review_draft", error.errorCode)
            assertTrue(error.permanent)
        }
        assertFalse(ReviewDraftsHttpException(503, null, "busy").permanent)
        assertFalse(ReviewDraftsHttpException(401, null, "token").permanent)
    }

    @Test fun theChangesRequestWaitsWithTheCursor() {
        val server = server {
            Reply(200, """{"changes":[${recordJson(1044, fromThisDevice = false)}],"cursor":1044,"more":false}""")
        }
        val page = client(server.baseUrl).changes(after = 1042, wait = 25)
        assertEquals("/v1/review-drafts/changes?after=1042&wait=25", server.requests.single().path)
        // The read timeout covers the server's wait plus 15 s.
        assertEquals(40_000, connections.single().readTimeout)
        assertEquals(1044L, page.cursor)
        assertFalse(page.changes.single().fromThisDevice)
        assertFalse(page.more)
    }

    @Test fun theCapabilitiesComeFromHealth() {
        val server = server { Reply(200, """{"status":"ok","capabilities":["agent_notes_v1","review_drafts_v1"]}""") }
        assertTrue(ReviewDrafts.CAPABILITY in client(server.baseUrl).capabilities())
        assertEquals("/v1/health", server.requests.single().path)
    }

    @Test fun noServerConfiguredSendsNothing() {
        try {
            client(null).changes(null, 25)
            fail("Not configured must throw")
        } catch (_: ReviewDraftsNotConfiguredException) {
        }
        assertTrue(connections.isEmpty())
    }
}
