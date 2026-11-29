// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.data.signin

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.IOException
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/**
 * Signing this phone in to a Thoughts server with a username and password, the server's capability
 * `app_sign_in_v1` (the server's protocol/app-sign-in.md). The server gives the phone its own device
 * token, which the app keeps exactly where a device token typed by hand is kept. Plain Kotlin, so
 * that host tests cover the requests, the answers and the refusals.
 */
object AppSignIn {
    const val CAPABILITY = "app_sign_in_v1"

    /** The phone's `platform`: phones get only the `app` device, no `source_sync` one. */
    const val PLATFORM = "android"

    const val READY_PATH = "/v1/ready"
    const val SIGN_IN_PATH = "/v1/apps/sign-in"
    const val DEVICES_PATH = "/v1/apps/devices"

    /** The password rule of the web sign-in (protocol/web-app.md), which `new_password` follows. */
    const val MIN_PASSWORD_LENGTH = 10
    const val MAX_PASSWORD_LENGTH = 256

    /** `device_name`: 1 to 64 characters after trimming, no control characters. */
    const val MAX_DEVICE_NAME_LENGTH = 64

    fun signOutPath(deviceId: String): String =
        "$DEVICES_PATH/${URLEncoder.encode(deviceId, StandardCharsets.UTF_8.name()).replace("+", "%20")}/sign-out"

    /** [raw] without surrounding spaces and control characters, at most 64 characters; may be empty. */
    fun cleanDeviceName(raw: String?): String = raw.orEmpty()
        .filterNot(Character::isISOControl)
        .trim()
        .let { if (it.codePointCount(0, it.length) <= MAX_DEVICE_NAME_LENGTH) it else it.substring(0, it.offsetByCodePoints(0, MAX_DEVICE_NAME_LENGTH)).trim() }
}

/**
 * One sign-in: with the login's [password], or, the first time, with the [invite] of a link and the
 * password the person chose ([newPassword]). Never both.
 */
class SignInRequest private constructor(
    val username: String,
    val deviceName: String,
    val password: String?,
    val invite: String?,
    val newPassword: String?,
) {
    fun toJson(): String = JsonObject().apply {
        addProperty("username", username)
        if (invite != null) {
            addProperty("invite", invite)
            addProperty("new_password", newPassword)
        } else {
            addProperty("password", password)
        }
        addProperty("device_name", deviceName)
        addProperty("platform", AppSignIn.PLATFORM)
    }.toString()

    val usesInvite: Boolean get() = invite != null

    /** Never shows the password or the invite. */
    override fun toString(): String = "SignInRequest(username=$username, deviceName=$deviceName, invite=${invite != null})"

    companion object {
        fun withPassword(username: String, password: String, deviceName: String) =
            SignInRequest(username.trim(), AppSignIn.cleanDeviceName(deviceName), password, null, null)

        fun withInvite(username: String, invite: String, newPassword: String, deviceName: String) =
            SignInRequest(username.trim(), AppSignIn.cleanDeviceName(deviceName), null, invite.trim(), newPassword)
    }
}

/** The server's `200` answer: this phone's `app` device. A `source_sync` device, if any, is ignored. */
class SignInResult(
    val username: String,
    val libraryId: String?,
    val libraryName: String?,
    val deviceId: String,
    val token: String,
) {
    /** Never shows the token. */
    override fun toString(): String = "SignInResult(username=$username, deviceId=$deviceId)"

    companion object {
        /** Throws [IOException] when [json] is not a sign-in answer with an app device token. */
        fun parse(json: String): SignInResult {
            val root = parseObject(json)
            val app = root.objectAt("devices")?.objectAt("app")
                ?: throw IOException("The server's answer has no device for this phone")
            val token = app.stringAt("token") ?: throw IOException("The server's answer has no device token")
            val library = root.objectAt("library")
            return SignInResult(
                username = root.stringAt("username").orEmpty(),
                libraryId = library?.stringAt("id"),
                libraryName = library?.stringAt("name"),
                deviceId = app.stringAt("device_id").orEmpty(),
                token = token,
            )
        }
    }
}

/** One entry of `GET /v1/apps/devices`: a signed-in app or an open web session. */
data class AppDevice(
    val deviceId: String,
    val name: String,
    val platform: String,
    val kind: String,
    val username: String?,
    val createdAt: String?,
    val lastSeenAt: String?,
    val signedOutAt: String?,
    val current: Boolean,
) {
    val signedOut: Boolean get() = signedOutAt != null

    companion object {
        /** The devices still signed in, in the server's order (newest first). */
        fun parseList(json: String): List<AppDevice> {
            val devices = parseObject(json).get("devices")?.takeIf(JsonElement::isJsonArray)?.asJsonArray
                ?: throw IOException("The server's answer has no device list")
            return devices.mapNotNull { element ->
                val item = element.takeIf(JsonElement::isJsonObject)?.asJsonObject ?: return@mapNotNull null
                val id = item.stringAt("device_id") ?: return@mapNotNull null
                AppDevice(
                    deviceId = id,
                    name = item.stringAt("name") ?: id,
                    platform = item.stringAt("platform").orEmpty(),
                    kind = item.stringAt("kind").orEmpty(),
                    username = item.stringAt("username"),
                    createdAt = item.stringAt("created_at"),
                    lastSeenAt = item.stringAt("last_seen_at"),
                    signedOutAt = item.stringAt("signed_out_at"),
                    current = item.get("current")?.takeIf(JsonElement::isJsonPrimitive)?.asJsonPrimitive
                        ?.takeIf { it.isBoolean }?.asBoolean == true,
                )
            }.filterNot(AppDevice::signedOut)
        }
    }
}

/**
 * The server refused a request. [message] is what the person reads: the server's own detail, with
 * the wait it asks for (`Retry-After`) when it limits tries (`429`) or is busy (`503`).
 */
class AppSignInException(
    val status: Int,
    val detail: String,
    val retryAfterSeconds: Long? = null,
) : IOException(composeMessage(status, detail, retryAfterSeconds)) {
    companion object {
        fun fromResponse(status: Int, body: String?, retryAfter: String?): AppSignInException =
            AppSignInException(status, detailOf(body) ?: "The server answered HTTP $status", parseRetryAfter(retryAfter))

        /** The `detail` of a FastAPI error: a string, or the list of field errors of a `422`. */
        fun detailOf(body: String?): String? {
            val root = runCatching { JsonParser.parseString(body.orEmpty()) }.getOrNull()
                ?.takeIf(JsonElement::isJsonObject)?.asJsonObject ?: return null
            val detail = root.get("detail") ?: return null
            return when {
                detail.isJsonPrimitive -> detail.asString.trim().takeIf(String::isNotEmpty)
                detail.isJsonArray -> fieldErrors(detail.asJsonArray)
                else -> null
            }
        }

        private fun fieldErrors(errors: JsonArray): String? = errors.mapNotNull { element ->
            val error = element.takeIf(JsonElement::isJsonObject)?.asJsonObject ?: return@mapNotNull null
            val message = error.stringAt("msg") ?: return@mapNotNull null
            val field = error.get("loc")?.takeIf(JsonElement::isJsonArray)?.asJsonArray
                ?.lastOrNull()?.takeIf(JsonElement::isJsonPrimitive)?.asString
                ?.takeUnless { it == "body" }
            if (field != null) "$field: $message" else message
        }.joinToString("; ").takeIf(String::isNotEmpty)

        /** `Retry-After` in seconds; a date or anything else is not used. */
        fun parseRetryAfter(value: String?): Long? =
            value?.trim()?.takeIf { it.isNotEmpty() && it.length <= 9 && it.all(Char::isDigit) }?.toLong()

        fun composeMessage(status: Int, detail: String, retryAfterSeconds: Long?): String {
            if ((status != 429 && status != 503) || retryAfterSeconds == null) return detail
            val sentence = detail.trimEnd().let { if (it.endsWith('.') || it.endsWith('!')) it else "$it." }
            return "$sentence Try again in ${waitText(retryAfterSeconds)}."
        }

        /** 5 → "5 seconds", 900 → "15 minutes", 5400 → "2 hours" (rounded up). */
        fun waitText(seconds: Long): String {
            fun plural(count: Long, unit: String) = if (count == 1L) "1 $unit" else "$count ${unit}s"
            return when {
                seconds < 60 -> plural(seconds.coerceAtLeast(1), "second")
                seconds < 3600 -> plural((seconds + 59) / 60, "minute")
                else -> plural((seconds + 3599) / 3600, "hour")
            }
        }
    }
}

/** What `GET /v1/ready` says about an address while the person types it. */
enum class ServerCheck {
    /** A Thoughts server that signs apps in. */
    FOUND,
    /** No answer, or an answer that is not a Thoughts server's. */
    NOT_FOUND,
    /** A Thoughts server without `app_sign_in_v1`: it needs a device token. */
    TOO_OLD,
    /** A Thoughts server that answered `503`: running, but not ready yet. */
    NOT_READY;

    companion object {
        /** Classifies `GET /v1/ready`'s [status] and [body]. */
        fun of(status: Int, body: String?): ServerCheck {
            val root = runCatching { JsonParser.parseString(body.orEmpty()) }.getOrNull()
                ?.takeIf(JsonElement::isJsonObject)?.asJsonObject
            if (status == 503 && root?.has("detail") == true) return NOT_READY
            if (status != 200 || root == null || root.stringAt("status") == null || root.stringAt("version") == null) {
                return NOT_FOUND
            }
            val capabilities = root.get("capabilities")?.takeIf(JsonElement::isJsonArray)?.asJsonArray
                ?.mapNotNull { it.takeIf(JsonElement::isJsonPrimitive)?.asString }.orEmpty()
            return if (AppSignIn.CAPABILITY in capabilities) FOUND else TOO_OLD
        }
    }
}

/**
 * `GET /v1/ready` as the sign-in reads it: what the server is, and where a person without a login
 * asks for one (protocol/app-sign-in.md 5).
 */
data class ReadyAnswer(val check: ServerCheck, val accessContact: String? = null) {
    companion object {
        fun of(status: Int, body: String?) = ReadyAnswer(ServerCheck.of(status, body), AccessRequest.contactOf(status, body))
    }
}

/** "No account? Request access": an email to the server's access contact, which the person sends. */
object AccessRequest {
    // The server's rule: name@host.tld, ASCII, nothing a mailto: link reads as more recipients or fields.
    private val PLAIN = Regex("""^[^\s@<>()\[\]\\,;:"?&#%/]+@[^\s@<>()\[\]\\,;:"?&#%/]+\.[^\s@<>()\[\]\\,;:"?&#%/.]+$""")

    const val SUBJECT = "Thoughts access request"

    /** The plain address `GET /v1/ready` names as `access_contact`, or null. */
    fun contactOf(status: Int, body: String?): String? {
        if (status != 200) return null
        val root = runCatching { JsonParser.parseString(body.orEmpty()) }.getOrNull()
            ?.takeIf(JsonElement::isJsonObject)?.asJsonObject ?: return null
        val contact = root.stringAt("access_contact")?.trim() ?: return null
        return contact.takeIf { it.length <= 254 && it.all { c -> c.code < 128 } && PLAIN.matches(it) }
    }

    /** The message's text: the server and the username typed (blank when none). */
    fun body(server: String, username: String) =
        "Hello,\n\nI would like to use the Thoughts server at $server. Could you send me an invite?\n\n" +
            "Username I would like: ${username.trim()}\nMy name: \n"

    /** `mailto:` with subject and body; spaces as `%20`, since mail apps read a `+` literally. */
    fun mailto(contact: String, server: String, username: String): String =
        "mailto:$contact?subject=${encode(SUBJECT)}&body=${encode(body(server, username))}"

    private fun encode(text: String) = URLEncoder.encode(text, StandardCharsets.UTF_8.name()).replace("+", "%20")
}

private fun parseObject(json: String): JsonObject = try {
    JsonParser.parseString(json).asJsonObject
} catch (error: RuntimeException) {
    throw IOException("The server's answer is not a JSON object", error)
}

private fun JsonObject.objectAt(key: String): JsonObject? = get(key)?.takeIf(JsonElement::isJsonObject)?.asJsonObject

private fun JsonObject.stringAt(key: String): String? =
    get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString?.takeIf(String::isNotBlank)
