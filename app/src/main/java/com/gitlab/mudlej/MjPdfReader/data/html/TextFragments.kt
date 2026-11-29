// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.data.html

import java.net.URLDecoder

/**
 * The passage a web link names with a text fragment (`https://…#:~:text=[prefix-,]start[,end][,-suffix]`),
 * as agents write them in notes so the page opens at that passage. WebView does not always scroll to
 * it by itself, so the page view finds it with [script] once the page has loaded: it selects the
 * passage and scrolls it into view. Only the first `text=` directive counts.
 */
data class TextFragment(val start: String, val end: String? = null, val prefix: String? = null, val suffix: String? = null) {
    /**
     * A script for the loaded page that selects the passage (from [start] to [end] when given) and
     * scrolls it to the upper third of the screen; it evaluates to true when the passage was found.
     * The selection is the page's own (no mark is added to the page).
     */
    fun script(): String {
        val start = jsString(start)
        val end = jsString(end.orEmpty())
        return """
(function(start, end) {
  var selection = window.getSelection();
  if (!selection || typeof window.find !== 'function') return false;
  selection.removeAllRanges();
  window.scrollTo(0, 0);
  if (!window.find(start, false, false, true, false, true, false)) return false;
  if (end) {
    var first = selection.getRangeAt(0);
    var from = first.startContainer, offset = first.startOffset;
    if (window.find(end, false, false, false, false, true, false)) {
      var last = selection.getRangeAt(0);
      var range = document.createRange();
      range.setStart(from, offset);
      range.setEnd(last.endContainer, last.endOffset);
      selection.removeAllRanges();
      selection.addRange(range);
    }
  }
  var box = selection.getRangeAt(0).getBoundingClientRect();
  window.scrollBy(0, box.top - window.innerHeight / 3);
  return true;
})($start, $end)
""".trim()
    }

    companion object {
        private const val DIRECTIVE = ":~:"

        /** The text fragment of [url], or null when it has none. */
        fun of(url: String): TextFragment? {
            val hash = url.indexOf('#').takeIf { it >= 0 } ?: return null
            val fragment = url.substring(hash + 1)
            val directives = fragment.indexOf(DIRECTIVE).takeIf { it >= 0 } ?: return null
            val text = fragment.substring(directives + DIRECTIVE.length).split('&')
                .firstOrNull { it.startsWith("text=") }?.removePrefix("text=")?.takeIf { it.isNotEmpty() } ?: return null
            val parts = text.split(',').map { decode(it) ?: return null }.toMutableList()
            val prefix = parts.firstOrNull()?.takeIf { it.endsWith('-') && parts.size > 1 }?.let { parts.removeAt(0).dropLast(1) }
            val suffix = parts.lastOrNull()?.takeIf { it.startsWith('-') && parts.size > 1 }?.let { parts.removeAt(parts.size - 1).drop(1) }
            if (parts.isEmpty() || parts.size > 2) return null
            val start = parts[0].takeIf { it.isNotBlank() } ?: return null
            val end = parts.getOrNull(1)?.takeIf { it.isNotBlank() }
            return TextFragment(start, end, prefix?.takeIf { it.isNotBlank() }, suffix?.takeIf { it.isNotBlank() })
        }

        /** [url] without its text fragment directive (`#:~:…`), as the page's address is shown. */
        fun withoutDirective(url: String): String {
            val hash = url.indexOf('#').takeIf { it >= 0 } ?: return url
            val directives = url.indexOf(DIRECTIVE, hash).takeIf { it >= 0 } ?: return url
            return url.substring(0, directives).removeSuffix("#")
        }

        /** [text] as a JavaScript string literal: quotes, backslashes, line ends and control characters escaped. */
        internal fun jsString(text: String): String = buildString {
            append('"')
            text.forEach { c ->
                when {
                    c == '"' -> append("\\\"")
                    c == '\\' -> append("\\\\")
                    c.code < 0x20 || c == '\u2028' || c == '\u2029' || c == '<' -> append("\\u%04x".format(c.code))
                    else -> append(c)
                }
            }
            append('"')
        }

        // A `+` stays a plus (text fragments are percent-encoded, not form-encoded).
        private fun decode(part: String): String? = runCatching { URLDecoder.decode(part.replace("+", "%2B"), "UTF-8") }.getOrNull()
    }
}
