// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.data.html

import android.content.Context
import android.content.SharedPreferences
import org.jsoup.Jsoup
import java.io.File
import java.net.URI
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

/**
 * The address of a live HTML page (protocol/html-live-pages.md §1, capability `html_live_pages_v1`):
 * an absolute `http` or `https` URL of at most 2048 characters, without a user name or password.
 * Any host is a valid address; whether this phone loads it is [loadsOnThisPhone].
 */
class LivePageAddress private constructor(
    /** The address as the page names it (trimmed). */
    val url: String,
    val scheme: String,
    /** Lower case; an IPv6 literal keeps its brackets (`[::1]`). */
    val host: String,
    /** -1 for the scheme's default port. */
    val port: Int,
) {
    /** `scheme://host[:port]` (no default port): what the person agrees to load, once per device. */
    val origin: String get() = "$scheme://$host" + if (port == -1) "" else ":$port"

    /**
     * Whether the phone loads it: `https` from any host, cleartext `http` only from this phone,
     * a local or private network address or a Tailscale name ([isLocalOrPrivateHost]).
     */
    val loadsOnThisPhone: Boolean get() = scheme == "https" || isLocalOrPrivateHost(host)

    /** `localhost` and loopback addresses: on the phone they are the phone itself. */
    val isLoopback: Boolean get() = isLoopbackHost(host)

    /** Whether a URL the page loads (scheme, host and port as a URI has them) is of this page's origin. */
    fun sameOrigin(scheme: String?, host: String?, port: Int): Boolean = originOf(scheme, host, port) == origin

    override fun equals(other: Any?) = other is LivePageAddress && other.url == url
    override fun hashCode() = url.hashCode()
    override fun toString() = url

    companion object {
        const val MAX_LENGTH = 2048

        /** The address of [raw], or null when it is not a valid live page address. */
        fun parse(raw: String?): LivePageAddress? {
            val text = raw?.trim() ?: return null
            if (text.isEmpty() || text.length > MAX_LENGTH || text.any { it.isWhitespace() || it.code < 32 || it.code == 127 }) return null
            val uri = runCatching { URI(text) }.getOrNull() ?: return null
            if (!uri.isAbsolute || uri.isOpaque) return null
            val scheme = uri.scheme?.lowercase()?.takeIf { it == "http" || it == "https" } ?: return null
            // No user name or password (`http://user:secret@host/`): the address is shown and shared.
            if (uri.rawUserInfo != null || uri.rawAuthority?.contains('@') == true) return null
            val host = uri.host?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
            if (uri.port !in -1..65535 || uri.port == 0) return null
            val port = if (uri.port == defaultPort(scheme)) -1 else uri.port
            return LivePageAddress(text, scheme, host, port)
        }

        /** `scheme://host[:port]` of any http(s) URL's parts (default ports dropped), or null for another scheme. */
        fun originOf(scheme: String?, host: String?, port: Int): String? {
            val s = scheme?.lowercase()?.takeIf { it == "http" || it == "https" } ?: return null
            val h = host?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
            val p = if (port == defaultPort(s)) -1 else port
            return "$s://$h" + if (p == -1) "" else ":$p"
        }

        private fun defaultPort(scheme: String) = if (scheme == "https") 443 else 80

        /**
         * Hosts the phone loads cleartext `http` from: this phone (`localhost`, loopback), private and
         * link-local networks (10/8, 172.16/12, 192.168/16, 169.254/16, fc00::/7, fe80::/10), the
         * carrier-grade NAT range Tailscale uses (100.64/10), single-label names (a LAN or MagicDNS
         * name such as `server`) and the local suffixes `.local`, `.lan`, `.home.arpa`, `.internal`
         * and Tailscale's `.ts.net` (its traffic is encrypted by Tailscale itself). No DNS lookup is
         * made: a public name that resolves to a private address still needs https.
         */
        fun isLocalOrPrivateHost(rawHost: String): Boolean {
            val host = rawHost.lowercase().trimEnd('.')
            if (host.isEmpty()) return false
            if (host.startsWith('[') && host.endsWith(']')) return isPrivateIpv6(host.substring(1, host.length - 1))
            ipv4(host)?.let { return isPrivateIpv4(it) }
            // 0x7f.1, 2130706433, 127.1: forms a browser reads as an IPv4 address, possibly a public one.
            if (endsInNumber(host)) return false
            if (host == "localhost" || host.endsWith(".localhost")) return true
            if ('.' !in host) return true
            return PRIVATE_SUFFIXES.any { host.endsWith(it) }
        }

        fun isLoopbackHost(rawHost: String): Boolean {
            val host = rawHost.lowercase().trimEnd('.')
            if (host == "localhost" || host.endsWith(".localhost") || host == "[::1]") return true
            return ipv4(host)?.let { it[0] == 127 } ?: false
        }

        private val PRIVATE_SUFFIXES = listOf(".local", ".lan", ".home.arpa", ".internal", ".ts.net")

        /** A dotted quad in its canonical form (no leading zeros), or null. */
        private fun ipv4(host: String): IntArray? {
            val parts = host.split('.')
            if (parts.size != 4) return null
            val octets = IntArray(4)
            for ((index, part) in parts.withIndex()) {
                if (!part.matches(OCTET)) return null
                octets[index] = part.toInt().takeIf { it <= 255 } ?: return null
            }
            return octets
        }

        private val OCTET = Regex("0|[1-9][0-9]{0,2}")

        private fun endsInNumber(host: String): Boolean {
            val last = host.substringAfterLast('.')
            return last.matches(NUMBER)
        }

        private val NUMBER = Regex("[0-9]+|0x[0-9a-f]*")

        private fun isPrivateIpv4(a: IntArray): Boolean = a[0] == 127 || a[0] == 10 ||
            (a[0] == 172 && a[1] in 16..31) || (a[0] == 192 && a[1] == 168) ||
            (a[0] == 169 && a[1] == 254) || (a[0] == 100 && a[1] in 64..127)

        private fun isPrivateIpv6(raw: String): Boolean {
            val address = raw.substringBefore('%')
            if (address == "::1") return true
            if (address.startsWith("::ffff:")) return ipv4(address.removePrefix("::ffff:"))?.let(::isPrivateIpv4) ?: false
            if (address.startsWith(":")) return false
            val first = address.substringBefore(':').takeIf { it.length in 1..4 }?.toIntOrNull(16) ?: return false
            return (first and 0xfe00) == 0xfc00 || (first and 0xffc0) == 0xfe80
        }
    }
}

/**
 * A live page's stub (protocol/html-live-pages.md §1): an HTML page of at most 8 KiB, without
 * scripts, whose `<meta name="thoughts-live-page" content="<address>">` names a valid address.
 * Every other page, a snapshot (`thoughts-live-source`) included, is an embedded page.
 */
data class LivePageStub(val address: LivePageAddress, val title: String?) {
    companion object {
        const val MAX_BYTES = 8 * 1024
        const val META = "thoughts-live-page"

        /** The stub in [bytes], or null when they are not a live page's stub. */
        fun parse(bytes: ByteArray): LivePageStub? {
            if (bytes.isEmpty() || bytes.size > MAX_BYTES) return null
            val text = utf8(bytes)?.removePrefix("\uFEFF") ?: return null
            // Cheap test first: most pages are embedded ones.
            if (!text.contains(META, ignoreCase = true)) return null
            val document = runCatching { Jsoup.parse(text) }.getOrNull() ?: return null
            // A stub holds nothing a reader runs; a page with scripts stays an embedded page.
            if (document.select("script").isNotEmpty()) return null
            val meta = document.select("meta[name]").firstOrNull { it.attr("name").trim().equals(META, ignoreCase = true) }
                ?: return null
            val address = LivePageAddress.parse(meta.attr("content")) ?: return null
            val title = document.title().trim().takeIf { it.isNotEmpty() }
            return LivePageStub(address, title)
        }

        /** The stub in [file] (only a file of at most [MAX_BYTES] is read), or null. */
        fun read(file: File): LivePageStub? {
            if (!file.isFile || file.length() !in 1..MAX_BYTES.toLong()) return null
            return parse(file.readBytes())
        }

        private fun utf8(bytes: ByteArray): String? = try {
            StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: CharacterCodingException) {
            null
        }
    }
}

/**
 * "Open" for a live page's origin, remembered on this device (protocol/html-live-pages.md §2): the
 * first page of an origin asks, later pages of it open directly. Kept out of backups (the answer
 * belongs to this device), and only the live page process reads or writes it.
 */
class LivePageConsent(private val preferences: SharedPreferences) {
    fun allowed(address: LivePageAddress): Boolean = preferences.getBoolean(KEY_PREFIX + address.origin, false)

    fun allow(address: LivePageAddress) {
        preferences.edit().putBoolean(KEY_PREFIX + address.origin, true).apply()
    }

    /** The origins agreed to, sorted. */
    fun origins(): List<String> = preferences.all.filter { (key, value) -> key.startsWith(KEY_PREFIX) && value == true }
        .keys.map { it.removePrefix(KEY_PREFIX) }.sorted()

    companion object {
        /** SharedPreferences file `live_page_origins.xml` (excluded in backup_rules and data_extraction_rules). */
        const val PREFERENCES = "live_page_origins"
        private const val KEY_PREFIX = "origin:"

        fun of(context: Context) = LivePageConsent(context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE))
    }
}
