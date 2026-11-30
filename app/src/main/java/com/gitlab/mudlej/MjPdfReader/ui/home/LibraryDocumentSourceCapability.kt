// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.home

import com.gitlab.mudlej.MjPdfReader.data.render.LibraryPdfKind
import com.gitlab.mudlej.MjPdfReader.data.render.SourceLinkedPdfIndexSnapshot
import com.gitlab.mudlej.MjPdfReader.data.render.SourcePdfCapability
import com.google.gson.JsonObject

internal fun libraryDocumentSourceCapability(
    document: JsonObject,
    index: SourceLinkedPdfIndexSnapshot,
): SourcePdfCapability {
    fun text(key: String) = document.get(key)?.takeUnless { it.isJsonNull }?.asString.orEmpty()
    // Imported components can share the filename of a source-linked project PDF.
    if (document.get("imported")?.takeUnless { it.isJsonNull }?.asBoolean == true) {
        return SourcePdfCapability.NOT_SOURCE_LINKED
    }
    val source = text("source_file")
    if (source.isNotBlank()) {
        return if (source.endsWith(".pdf", ignoreCase = true)) SourcePdfCapability.NOT_SOURCE_LINKED
        else SourcePdfCapability.SOURCE_LINKED
    }
    val filename = text("filename")
    return when {
        index.libraryKindsByFilename[filename] == LibraryPdfKind.UNLINKED -> SourcePdfCapability.NOT_SOURCE_LINKED
        filename in index.filenames || index.libraryKindsByFilename[filename] == LibraryPdfKind.SOURCE_LINKED -> SourcePdfCapability.SOURCE_LINKED
        index.available -> SourcePdfCapability.NOT_SOURCE_LINKED
        else -> SourcePdfCapability.INDEX_UNAVAILABLE
    }
}

internal fun libraryDocumentMissingSources(document: JsonObject, capability: SourcePdfCapability): List<String> {
    if (capability != SourcePdfCapability.SOURCE_LINKED) return emptyList()
    return document.get("missing_sources")?.takeIf { it.isJsonArray }?.asJsonArray?.mapNotNull {
        it.takeIf { value -> value.isJsonPrimitive }?.asString?.takeIf(String::isNotBlank)
    }?.distinct().orEmpty()
}

/** An imported PDF, as the desktop's Library tells it: marked imported, or its id or source is a PDF. */
internal fun libraryDocumentImported(document: JsonObject): Boolean {
    fun text(key: String) = document.get(key)?.takeUnless { it.isJsonNull }?.asString.orEmpty()
    return document.get("imported")?.takeUnless { it.isJsonNull }?.asBoolean == true ||
        text("id").endsWith(".pdf", ignoreCase = true) || text("source_file").endsWith(".pdf", ignoreCase = true)
}

/**
 * A project's documents as its Library lists them: those built from sources (LaTeX, Markdown) first,
 * then imported PDFs, each group in alphabetical order of its names, as on the desktop.
 */
internal fun libraryDocumentsInListOrder(documents: List<JsonObject>): List<JsonObject> {
    val (imported, sourced) = documents.partition(::libraryDocumentImported)
    val byName = compareBy(libraryNameOrder()) { document: JsonObject ->
        document.get("name")?.takeUnless { it.isJsonNull }?.asString.orEmpty()
    }
    return sourced.sortedWith(byName) + imported.sortedWith(byName)
}

/**
 * Names in the order people read them, as the desktop's Library sorts them: case does not count and
 * numbers count as numbers ("page 2" before "page 10"). A new comparator per sort: Collator is not
 * thread-safe.
 */
internal fun libraryNameOrder(): Comparator<String> {
    val collator = java.text.Collator.getInstance().apply { strength = java.text.Collator.SECONDARY }
    val chunk = Regex("[0-9]+|[^0-9]+")
    return Comparator { left, right ->
        val a = chunk.findAll(left).map { it.value }.toList()
        val b = chunk.findAll(right).map { it.value }.toList()
        for (i in 0 until minOf(a.size, b.size)) {
            val x = a[i]
            val y = b[i]
            val result = if (x[0] in '0'..'9' && y[0] in '0'..'9') {
                val nx = x.trimStart('0')
                val ny = y.trimStart('0')
                if (nx.length != ny.length) nx.length - ny.length else nx.compareTo(ny)
            } else collator.compare(x, y)
            if (result != 0) return@Comparator result
        }
        a.size - b.size
    }
}
