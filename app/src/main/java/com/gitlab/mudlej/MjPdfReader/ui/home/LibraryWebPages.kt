// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.home

import com.gitlab.mudlej.MjPdfReader.data.html.HtmlAttachmentFile
import com.gitlab.mudlej.MjPdfReader.data.html.LivePageStub
import com.gitlab.mudlej.MjPdfReader.data.source.DefaultFolder
import com.google.gson.JsonObject
import org.jsoup.Jsoup
import java.io.File

/**
 * A web page of a Project, as the desktop Library lists it under "Web pages": an HTML page
 * directly in a source folder's `tex/support/html` (protocol/html-pages.md). Every built document
 * carries all the pages of its folder, so the phone lists the pages its source bundles hold.
 * A live page (a stub naming a site, protocol/html-live-pages.md) shows the site as it is now.
 */
data class LibraryWebPage(val path: String, val title: String, val address: String?, val bytes: Long) {
    val live: Boolean get() = address != null
}

/** How much of a page is read for its title; the title sits in the head. */
internal const val LIBRARY_WEB_PAGE_HEAD_BYTES = 256 * 1024

/** The page [file] describes: a live page's address and title, or an embedded page's `<title>`. */
internal fun libraryWebPage(file: HtmlAttachmentFile): LibraryWebPage {
    val name = file.path.substringAfterLast('/')
    LivePageStub.read(file.file)?.let { stub ->
        return LibraryWebPage(file.path, stub.title?.let(::simplified)?.takeIf(String::isNotEmpty) ?: stub.address.host.ifEmpty { name },
            stub.address.toString(), file.file.length())
    }
    val title = runCatching { libraryWebPageTitle(readHead(file.file)) }.getOrNull()
    return LibraryWebPage(file.path, title ?: name.substringBeforeLast('.'), null, file.file.length())
}

/** The text of the first `<title>` in [head], or null. */
internal fun libraryWebPageTitle(head: String): String? {
    val match = Regex("<title\\b[^>]*>(.*?)</title\\s*>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)).find(head)
        ?: return null
    return simplified(Jsoup.parse(match.groupValues[1]).text()).takeIf(String::isNotEmpty)
}

/**
 * The pages of [project]: those directly in one of its source folders' `tex/support/html`, in
 * alphabetical order of the titles the rows show (across its folders), as on the desktop.
 */
internal fun libraryWebPagesOf(project: JsonObject, pages: List<LibraryWebPage>): List<LibraryWebPage> {
    val folders = project.getAsJsonObject("project_configuration")?.getAsJsonArray("source_folders")
        ?.mapNotNull { it.takeIf { value -> value.isJsonObject }?.asJsonObject?.get("path")?.takeIf { path -> path.isJsonPrimitive }?.asString }
        ?.filter(String::isNotEmpty)?.map(DefaultFolder::rewriteLegacyDefaultFolder)?.distinct().orEmpty()
    return folders.flatMap { folder ->
        val prefix = "$folder/tex/support/html/"
        // A default folder may still be spelled `documents` on one side: both are compared as `default`.
        pages.filter { page ->
            val path = DefaultFolder.rewriteLegacyDefaultFolder(page.path)
            path.startsWith(prefix) && '/' !in path.removePrefix(prefix) && path.endsWith(".html", ignoreCase = true)
        }
    }.sortedWith(compareBy(libraryNameOrder()) { it.title })
}

private fun simplified(text: String) = text.replace(Regex("\\s+"), " ").trim()

private fun readHead(file: File): String = file.inputStream().use { input ->
    val buffer = ByteArray(minOf(file.length(), LIBRARY_WEB_PAGE_HEAD_BYTES.toLong()).toInt())
    var read = 0
    while (read < buffer.size) {
        val count = input.read(buffer, read, buffer.size - read)
        if (count < 0) break
        read += count
    }
    String(buffer, 0, read, Charsets.UTF_8)
}
