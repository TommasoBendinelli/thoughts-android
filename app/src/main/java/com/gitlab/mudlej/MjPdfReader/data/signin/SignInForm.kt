// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.data.signin

import com.gitlab.mudlej.MjPdfReader.data.sync.ThoughtsServerAddress
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Locale

/** The server address as the person types it. */
object ServerAddressInput {
    /**
     * The address to check and sign in to: [raw] trimmed, with `https://` put in front when no scheme
     * was typed, as [ThoughtsServerAddress.normalize] accepts it (https, a host, no user, query or
     * fragment). Null when it cannot be a server address.
     */
    fun candidate(raw: String?): String? {
        val typed = raw.orEmpty().trim()
        if (typed.isEmpty()) return null
        val withScheme = if ("://" in typed) typed else "https://$typed"
        return runCatching { ThoughtsServerAddress.normalize(withScheme) }.getOrNull()
    }
}

/** A field of the Sign In screen that needs another look before anything is sent. */
enum class SignInProblem {
    SERVER,
    USERNAME,
    PASSWORD,
    NEW_PASSWORD_TOO_SHORT,
    NEW_PASSWORD_TOO_LONG,
    PASSWORDS_DIFFER,
    DEVICE_NAME,
}

/** The Sign In screen's fields, checked before the request is made. */
data class SignInForm(
    val server: String,
    val username: String,
    val password: String,
    /** The link's invite: the person chooses a password ([newPassword], typed twice) instead. */
    val invite: String?,
    val newPassword: String,
    val newPasswordAgain: String,
    val deviceName: String,
) {
    val serverAddress: String? get() = ServerAddressInput.candidate(server)

    fun problems(): Set<SignInProblem> = buildSet {
        if (serverAddress == null) add(SignInProblem.SERVER)
        if (username.isBlank()) add(SignInProblem.USERNAME)
        if (invite == null) {
            if (password.isEmpty()) add(SignInProblem.PASSWORD)
        } else {
            val length = newPassword.codePointCount(0, newPassword.length)
            when {
                length < AppSignIn.MIN_PASSWORD_LENGTH -> add(SignInProblem.NEW_PASSWORD_TOO_SHORT)
                length > AppSignIn.MAX_PASSWORD_LENGTH -> add(SignInProblem.NEW_PASSWORD_TOO_LONG)
                newPassword != newPasswordAgain -> add(SignInProblem.PASSWORDS_DIFFER)
            }
        }
        if (AppSignIn.cleanDeviceName(deviceName).isEmpty() || deviceName.any(Character::isISOControl)) {
            add(SignInProblem.DEVICE_NAME)
        }
    }

    /** The request for a form without [problems]. */
    fun request(): SignInRequest {
        check(problems().isEmpty()) { "The form has problems: ${problems()}" }
        return if (invite == null) {
            SignInRequest.withPassword(username, password, deviceName)
        } else {
            SignInRequest.withInvite(username, invite, newPassword, deviceName)
        }
    }
}

/**
 * `thoughts://connect?server=<address>&username=<name>[&invite=<code>]`, the link of an invite
 * (protocol/app-sign-in.md, section 2). It only fills in the Sign In screen: the person checks the
 * server shown and presses Sign In.
 */
data class ConnectLink(val server: String, val username: String, val invite: String?) {
    /** Never shows the invite. */
    override fun toString(): String = "ConnectLink(server=$server, username=$username, invite=${invite != null})"

    companion object {
        const val SCHEME = "thoughts"
        const val HOST = "connect"
        private const val MAX_USERNAME_LENGTH = 64
        private const val MAX_INVITE_LENGTH = 512

        /**
         * The link's fields, or null for anything else: another scheme or host, a path, a missing
         * or repeated `server`, a server address that is not https, or a field with control
         * characters. A link without a username leaves the field empty; an invite needs one.
         */
        fun parse(link: String?): ConnectLink? {
            val uri = runCatching { URI(link?.trim().orEmpty()) }.getOrNull() ?: return null
            if (!uri.scheme.equals(SCHEME, ignoreCase = true)) return null
            if (uri.host?.lowercase(Locale.ROOT) != HOST || uri.rawUserInfo != null || uri.port != -1) return null
            if (!uri.rawPath.isNullOrEmpty() && uri.rawPath != "/") return null
            val fields = queryFields(uri.rawQuery ?: return null) ?: return null
            val server = fields["server"]?.let { raw ->
                runCatching { ThoughtsServerAddress.normalize(raw) }.getOrNull()
            } ?: return null
            val username = fields["username"]?.trim().orEmpty()
            val invite = fields["invite"]?.trim()?.takeIf(String::isNotEmpty)
            if (username.length > MAX_USERNAME_LENGTH || username.any(Char::isWhitespace)) return null
            if (invite != null && (username.isEmpty() || invite.length > MAX_INVITE_LENGTH || invite.any(Char::isWhitespace))) {
                return null
            }
            return ConnectLink(server, username, invite)
        }

        /** Decoded `name=value` pairs; null when a name repeats or a value has control characters. */
        private fun queryFields(rawQuery: String): Map<String, String>? {
            val fields = linkedMapOf<String, String>()
            for (pair in rawQuery.split('&')) {
                if (pair.isEmpty()) continue
                val name = decode(pair.substringBefore('=')) ?: return null
                val value = decode(pair.substringAfter('=', "")) ?: return null
                if (value.any(Character::isISOControl)) return null
                if (fields.put(name, value) != null) return null
            }
            return fields
        }

        private fun decode(text: String): String? =
            runCatching { URLDecoder.decode(text, StandardCharsets.UTF_8.name()) }.getOrNull()
    }
}
