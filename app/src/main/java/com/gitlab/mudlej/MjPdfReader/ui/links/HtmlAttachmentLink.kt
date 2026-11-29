// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.links

import com.gitlab.mudlej.MjPdfReader.data.source.SourceOwner

object HtmlAttachmentLink {
    /**
     * HTML of a source folder's `tex/` or `markdown/` tree. The folder is a connected `docs-*` folder or a
     * Project's default folder (`.thoughts/projects/<64 hex>/default`), as the server's
     * source_resources.is_html_source_path defines it; every segment after the folder is a plain name.
     */
    fun isPath(value: String): Boolean {
        val owner = SourceOwner.of(value) ?: return false
        val parts = value.removePrefix(owner).removePrefix("/").split('/')
        return value.startsWith("$owner/") && parts.size >= 2 && parts[0] in setOf("tex", "markdown") &&
            parts.all { it.isNotEmpty() && !it.startsWith('.') } &&
            value.none { it.code < 32 || it in "\\\\?#%" } &&
            value.substringAfterLast('.').lowercase() in setOf("html", "htm")
    }
    fun parse(value: String): String? = value.takeIf { it.startsWith("thoughts-html:") }
        ?.removePrefix("thoughts-html:")?.let { raw ->
            if ('?' in raw || '#' in raw || raw.startsWith("//")) null
            else runCatching { java.net.URLDecoder.decode(raw.replace("+", "%2B"), "UTF-8") }.getOrNull()
        }?.takeIf(::isPath)
            // A PDF not rebuilt since this phone moved its connected folders links to the old name.
            ?.let { com.gitlab.mudlej.MjPdfReader.data.source.SourceFolderNames.followLocal(it) }
}
