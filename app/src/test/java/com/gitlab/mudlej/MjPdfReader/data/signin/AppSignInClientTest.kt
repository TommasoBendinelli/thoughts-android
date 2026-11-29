// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.data.signin

import com.gitlab.mudlej.MjPdfReader.data.sync.ThoughtsServerConfig
import com.google.gson.JsonParser
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AppSignInClientTest {
    private val logged = CopyOnWriteArrayList<String>()
    private val client = AppSignInClient(log = { logged += it })

    @Test fun signInPostsTheFormWithoutATokenAndReturnsTheAppDevice() {
        FakeServer {
            Reply(200, """{"username":"alex","library":{"id":"l","name":"L"},
                "devices":{"app":{"device_id":"android-1a2b3c4d5e6f7a8b","token":"app-token"}}}""")
        }.use { server ->
            val result = client.signIn(server.baseUrl, SignInRequest.withPassword("alex", "correct horse", "Alex's Pixel"))
            assertEquals("app-token", result.token)
            val request = server.requests.single()
            assertEquals("POST", request.method)
            assertEquals("/v1/apps/sign-in", request.path)
            assertNull(request.headers["authorization"])
            assertTrue(request.headers["content-type"]!!.startsWith("application/json"))
            val body = JsonParser.parseString(request.body).asJsonObject
            assertEquals("alex", body.get("username").asString)
            assertEquals("correct horse", body.get("password").asString)
            assertEquals("android", body.get("platform").asString)
        }
        assertFalse("nothing secret is logged", logged.any { "correct horse" in it || "app-token" in it })
    }

    @Test fun aRefusalCarriesTheServersDetailAndWait() {
        FakeServer {
            Reply(429, """{"detail":"Too many failed authentication attempts"}""", mapOf("Retry-After" to "900"))
        }.use { server ->
            val error = assertThrows(AppSignInException::class.java) {
                client.signIn(server.baseUrl, SignInRequest.withPassword("alex", "wrong", "Pixel"))
            }
            assertEquals(429, error.status)
            assertEquals("Too many failed authentication attempts. Try again in 15 minutes.", error.message)
        }
        FakeServer { Reply(401, """{"detail":"Wrong username or password"}""") }.use { server ->
            val error = assertThrows(AppSignInException::class.java) {
                client.signIn(server.baseUrl, SignInRequest.withPassword("alex", "wrong", "Pixel"))
            }
            assertEquals("Wrong username or password", error.message)
        }
    }

    @Test fun aRedirectIsNotFollowed() {
        FakeServer { request ->
            if (request.path == "/v1/apps/sign-in") Reply(307, "", mapOf("Location" to "/elsewhere")) else Reply(200, "{}")
        }.use { server ->
            assertThrows(AppSignInException::class.java) {
                client.signIn(server.baseUrl, SignInRequest.withPassword("alex", "correct horse", "Pixel"))
            }
            assertEquals(listOf("/v1/apps/sign-in"), server.requests.map { it.path })
        }
    }

    @Test fun readyIsAskedWithoutATokenAndNeverThrows() {
        FakeServer { Reply(200, """{"status":"ready","version":"1","capabilities":["app_sign_in_v1"]}""") }.use { server ->
            assertEquals(ServerCheck.FOUND, client.ready(server.baseUrl + "/"))
            assertEquals("/v1/ready", server.requests.single().path)
            assertNull(server.requests.single().headers["authorization"])
        }
        val closed = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }
        assertEquals(ServerCheck.NOT_FOUND, client.ready("http://127.0.0.1:$closed"))
        assertEquals(ServerCheck.NOT_FOUND, client.ready("not a url"))
    }

    @Test fun readyNamesWhereToAskForALogin() {
        FakeServer { Reply(200, """{"status":"ready","version":"1","capabilities":["app_sign_in_v1"],"access_contact":"owner@example.org"}""") }.use { server ->
            assertEquals(ReadyAnswer(ServerCheck.FOUND, "owner@example.org"), client.readyAnswer(server.baseUrl))
        }
        FakeServer { Reply(200, """{"status":"ready","version":"1","capabilities":["app_sign_in_v1"],"access_contact":null}""") }.use { server ->
            assertEquals(ReadyAnswer(ServerCheck.FOUND, null), client.readyAnswer(server.baseUrl))
        }
    }

    @Test fun devicesAndSignOutUseThePhonesToken() {
        FakeServer { request ->
            when (request.path) {
                "/v1/apps/devices" -> Reply(200, """{"devices":[{"device_id":"android-1","name":"Alex's Pixel",
                    "platform":"android","kind":"app","current":true}]}""")
                "/v1/apps/devices/macos-2/sign-out" -> Reply(204, "")
                else -> Reply(404, """{"detail":"Device not found"}""")
            }
        }.use { server ->
            val config = ThoughtsServerConfig(server.baseUrl, "phone-token")
            val devices = client.devices(config)
            assertEquals("Alex's Pixel", devices.single().name)
            client.signOut(config, "macos-2")
            val gone = assertThrows(AppSignInException::class.java) { client.signOut(config, "macos-3") }
            assertEquals(404, gone.status)
            assertEquals(listOf("GET", "POST", "POST"), server.requests.map { it.method })
            assertTrue(server.requests.all { it.headers["authorization"] == "Bearer phone-token" })
            assertEquals("0", server.requests[1].headers["content-length"])
        }
    }

    // ------------------------------------------------------------------ a local HTTP server

    private class Recorded(val method: String, val path: String, val headers: Map<String, String>, val body: String)
    private class Reply(val status: Int, val body: String, val headers: Map<String, String> = emptyMap())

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
            val body = ByteArray(headers["content-length"]?.toInt() ?: 0)
            var read = 0
            while (read < body.size) {
                val n = input.read(body, read, body.size - read)
                if (n < 0) break
                read += n
            }
            val parts = requestLine.split(' ')
            val recorded = Recorded(parts[0], parts[1], headers, String(body, StandardCharsets.UTF_8))
            requests += recorded
            val response = reply(recorded)
            val bytes = response.body.toByteArray(StandardCharsets.UTF_8)
            val extra = response.headers.entries.joinToString("") { "${it.key}: ${it.value}\r\n" }
            client.getOutputStream().apply {
                write(("HTTP/1.1 ${response.status} Status\r\nContent-Type: application/json\r\n$extra" +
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
}
