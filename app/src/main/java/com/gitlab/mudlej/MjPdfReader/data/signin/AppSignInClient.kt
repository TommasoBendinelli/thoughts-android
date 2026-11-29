// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.data.signin

import com.gitlab.mudlej.MjPdfReader.data.sync.ThoughtsServerConfig
import com.gitlab.mudlej.MjPdfReader.data.sync.TokenConnections
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLConnection
import java.nio.charset.StandardCharsets

/** The server calls of signing in and of the device list; a fake replaces it in UI tests. */
interface AppSignInApi {
    /** What the server at [baseUrl] says it is; never throws. */
    fun ready(baseUrl: String): ServerCheck

    /** [ready] with where to ask for a login (protocol/app-sign-in.md 5); never throws. */
    fun readyAnswer(baseUrl: String): ReadyAnswer = ReadyAnswer(ready(baseUrl))

    /** Signs this phone in; throws [AppSignInException] for a refusal, [IOException] without an answer. */
    fun signIn(baseUrl: String, request: SignInRequest): SignInResult

    fun devices(config: ThoughtsServerConfig): List<AppDevice>

    /** Signs [deviceId] out. Throws [AppSignInException] (`404`: not listed, so already gone). */
    fun signOut(config: ThoughtsServerConfig, deviceId: String)
}

/**
 * HTTP client for `GET /v1/ready`, `POST /v1/apps/sign-in`, `GET /v1/apps/devices` and
 * `POST /v1/apps/devices/{id}/sign-out`. Call it off the main thread. No request follows a
 * redirect: the password and the token go only to the address the person sees. [log] receives
 * status and timing, never a password, invite or token.
 */
class AppSignInClient(
    private val connectionFactory: (URL) -> URLConnection = TokenConnections.open,
    private val log: (String) -> Unit = {},
) : AppSignInApi {
    override fun ready(baseUrl: String): ServerCheck = readyAnswer(baseUrl).check

    override fun readyAnswer(baseUrl: String): ReadyAnswer = try {
        val answer = request("GET", baseUrl, AppSignIn.READY_PATH, token = null, body = null, label = "ready",
            connectTimeoutMs = 5_000, readTimeoutMs = 8_000)
        ReadyAnswer.of(answer.status, answer.body)
    } catch (error: IOException) {
        log("sign-in ready unreachable: ${error.javaClass.simpleName}")
        ReadyAnswer(ServerCheck.NOT_FOUND)
    } catch (error: IllegalArgumentException) {
        ReadyAnswer(ServerCheck.NOT_FOUND)
    }

    override fun signIn(baseUrl: String, request: SignInRequest): SignInResult {
        val answer = request("POST", baseUrl, AppSignIn.SIGN_IN_PATH, token = null,
            body = request.toJson().toByteArray(StandardCharsets.UTF_8), label = "sign-in")
        if (answer.status != 200) throw AppSignInException.fromResponse(answer.status, answer.body, answer.retryAfter)
        return SignInResult.parse(answer.body)
    }

    override fun devices(config: ThoughtsServerConfig): List<AppDevice> {
        val answer = request("GET", config.baseUrl, AppSignIn.DEVICES_PATH, config.token, body = null, label = "devices")
        if (answer.status != 200) throw AppSignInException.fromResponse(answer.status, answer.body, answer.retryAfter)
        return AppDevice.parseList(answer.body)
    }

    override fun signOut(config: ThoughtsServerConfig, deviceId: String) {
        val answer = request("POST", config.baseUrl, AppSignIn.signOutPath(deviceId), config.token,
            body = ByteArray(0), label = "sign-out")
        if (answer.status !in 200..299) throw AppSignInException.fromResponse(answer.status, answer.body, answer.retryAfter)
    }

    private class Answer(val status: Int, val body: String, val retryAfter: String?)

    private fun request(
        method: String,
        baseUrl: String,
        path: String,
        token: String?,
        body: ByteArray?,
        label: String,
        connectTimeoutMs: Int = 10_000,
        readTimeoutMs: Int = 60_000,
    ): Answer {
        val started = System.nanoTime()
        val connection = connectionFactory(URI.create(baseUrl.trimEnd('/') + path).toURL()) as HttpURLConnection
        try {
            connection.requestMethod = method
            connection.connectTimeout = connectTimeoutMs
            connection.readTimeout = readTimeoutMs
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.setRequestProperty("Accept", "application/json")
            if (token != null) connection.setRequestProperty("Authorization", "Bearer $token")
            if (body != null) {
                connection.doOutput = true
                if (body.isNotEmpty()) connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                // Buffered, not streamed: a few hundred bytes, and a streamed request's 401 hides
                // the server's detail on some HttpURLConnection implementations.
                connection.outputStream.use { it.write(body) }
            }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.use(::readLimited)?.let { String(it, StandardCharsets.UTF_8) }.orEmpty()
            log("sign-in $label status=$status ms=${(System.nanoTime() - started) / 1_000_000}")
            return Answer(status, text, connection.getHeaderField("Retry-After"))
        } finally {
            connection.disconnect()
        }
    }

    private fun readLimited(input: InputStream): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            output.write(buffer, 0, read)
            if (output.size() > MAX_ANSWER_BYTES) throw IOException("The server's answer is too large")
        }
        return output.toByteArray()
    }

    private companion object {
        const val MAX_ANSWER_BYTES = 1_000_000
    }
}
