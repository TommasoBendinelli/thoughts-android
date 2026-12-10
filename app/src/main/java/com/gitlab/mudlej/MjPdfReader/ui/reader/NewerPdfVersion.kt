// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.reader

import java.io.File
import java.security.MessageDigest

/**
 * A newer version of the Library PDF on screen arrived with a Sync (as the Mac, a blue dot and
 * Reload new version, instead of the reader reloading by itself). The tab keeps the version shown until the person
 * reloads; this keeps its bytes where they stay put.
 *
 * A Sync switches the whole Library folder (current-pdfs) by renaming it: the version shown moves to the rollback
 * folder next to it ([PREVIOUS_FOLDER]), which the next Sync deletes. The open PDF keeps reading its file, but what
 * reads the document by its path (feedback context, cards) would see the new version. So the shown bytes are copied
 * to [keptFolder] and the reader points there until it reloads.
 */
internal object NewerPdfVersion {
    /** Where a Library switch leaves the version it replaced (FedoraRepository's rollback generation). */
    const val PREVIOUS_FOLDER = ".thoughts-library-previous"

    /**
     * The file to show [shownSha256] from while a newer version waits: [shown] itself when it is outside
     * [libraryFolder] (an immutable copy already), else a copy in [keptFolder] of the replaced file found in the
     * rollback folder, verified by its SHA-256. Null when it cannot be kept: then the reader reloads as before.
     */
    fun keep(shown: File?, shownSha256: String?, libraryFolder: File, keptFolder: File): File? {
        val sha = shownSha256?.lowercase()?.takeIf { it.matches(Regex("[0-9a-f]{64}")) } ?: return null
        if (shown == null) return null
        val inLibrary = shown.absoluteFile.parentFile?.absolutePath == libraryFolder.absolutePath
        if (!inLibrary) return shown.takeIf { it.isFile && sha256(it) == sha }
        keptFolder.mkdirs()
        val kept = File(keptFolder, "$sha.pdf")
        if (kept.isFile && sha256(kept) == sha) return kept
        val replaced = File(File(libraryFolder.absoluteFile.parentFile, PREVIOUS_FOLDER), shown.name)
        if (!replaced.isFile || sha256(replaced) != sha) return null
        val partial = File(keptFolder, "$sha.pdf.partial")
        replaced.copyTo(partial, overwrite = true)
        if (sha256(partial) != sha || !partial.renameTo(kept)) {
            partial.delete()
            return null
        }
        // One kept version at a time is enough: the others are from tabs reloaded since.
        keptFolder.listFiles()?.filter { it.name != kept.name }?.forEach(File::delete)
        return kept
    }

    private fun sha256(file: File): String = MessageDigest.getInstance("SHA-256").let { digest ->
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    }
}
