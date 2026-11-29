// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.links

import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Locale

/** A link that opens a document on the Overlay tab, on one of its reading overlays (reading-overlays.md §4). */
data class ReadingOverlayLink(val documentId: String, val overlayId: String)

/**
 * The overlay a link names, or null when it is not an overlay link: the server's `open_url`
 * `thoughts://open/document?document_id=<id>&overlay=<overlay_id>`, or the document link form with
 * the id in the path, `thoughts://open/document/<id>?…&overlay=<overlay_id>` (also on a Thoughts
 * server host of [httpsHosts]). Other parameters (a page, a version) are ignored; one given twice
 * makes the link invalid. Both ids are canonical UUIDs, lowercase.
 */
fun parseReadingOverlayLink(value: String?, httpsHosts: Set<String> = emptySet()): ReadingOverlayLink? {
    val uri = value?.trim()?.let { runCatching { URI(it) }.getOrNull() } ?: return null
    if (uri.userInfo != null || uri.fragment != null) return null
    val path = uri.rawPath.orEmpty()
    val pathId = when {
        uri.scheme == "thoughts" && uri.host == "open" -> when {
            path == "/document" || path == "/document/" -> null
            path.startsWith("/document/") -> path.removePrefix("/document/").removeSuffix("/")
            else -> return null
        }
        uri.scheme == "https" && uri.port == -1 && uri.host?.lowercase(Locale.ROOT) in httpsHosts &&
            path.startsWith("/open/document/") -> path.removePrefix("/open/document/").removeSuffix("/")
        else -> return null
    }
    val query = mutableMapOf<String, String>()
    for (part in uri.rawQuery.orEmpty().split('&').filter(String::isNotEmpty)) {
        val key = part.substringBefore('=')
        val decoded = runCatching { URLDecoder.decode(part.substringAfter('=', ""), StandardCharsets.UTF_8.name()) }.getOrNull() ?: return null
        if (query.put(key, decoded) != null) return null
    }
    val overlayId = query["overlay"]?.lowercase(Locale.ROOT)?.takeIf(::canonicalUuid) ?: return null
    val documentId = (pathId ?: query["document_id"])?.lowercase(Locale.ROOT)?.takeIf(::canonicalUuid) ?: return null
    // Both forms at once must agree.
    if (pathId != null && query["document_id"] != null && !query["document_id"].equals(pathId, ignoreCase = true)) return null
    return ReadingOverlayLink(documentId, overlayId)
}

private val UUID_PATTERN = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")

private fun canonicalUuid(value: String): Boolean = UUID_PATTERN.matches(value)

/** The overlay the reader opens the Overlay tab on, after its document loaded. */
const val EXTRA_READING_OVERLAY_ID = "org.tbend.thoughts.READING_OVERLAY_ID"
