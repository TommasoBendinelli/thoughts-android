// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.reader

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest

class NewerPdfVersionTest {
    @get:Rule val temp = TemporaryFolder()

    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    /** A Library switch: the shown version moved to the rollback folder, the newer one is in the Library folder. */
    private fun switched(old: ByteArray, new: ByteArray): Triple<File, File, File> {
        val library = temp.newFolder("current-pdfs")
        val previous = File(temp.root, NewerPdfVersion.PREVIOUS_FOLDER).apply { mkdirs() }
        File(previous, "paper.pdf").writeBytes(old)
        val shown = File(library, "paper.pdf").apply { writeBytes(new) }
        return Triple(library, shown, File(temp.root, "kept"))
    }

    @Test
    fun theShownVersionIsKeptFromTheRollbackFolder() {
        val old = "old version".toByteArray()
        val (library, shown, kept) = switched(old, "new version".toByteArray())
        val file = NewerPdfVersion.keep(shown, sha(old), library, kept)!!
        assertEquals(File(kept, "${sha(old)}.pdf"), file)
        assertArrayEquals(old, file.readBytes())
        // Asked again (another Sync event), the copy is reused.
        assertEquals(file, NewerPdfVersion.keep(shown, sha(old).uppercase(), library, kept))
    }

    @Test
    fun nothingIsKeptWhenTheShownVersionIsGoneOrDiffers() {
        val old = "old version".toByteArray()
        val (library, shown, kept) = switched("something else".toByteArray(), "new version".toByteArray())
        assertNull(NewerPdfVersion.keep(shown, sha(old), library, kept))
        assertNull(NewerPdfVersion.keep(shown, "not a sha", library, kept))
        assertNull(NewerPdfVersion.keep(null, sha(old), library, kept))
        assertFalse(File(kept, "${sha(old)}.pdf").exists())
    }

    @Test
    fun aFileOutsideTheLibraryFolderIsShownAsItIs() {
        val bytes = "verified cache copy".toByteArray()
        val library = temp.newFolder("current-pdfs")
        val cached = File(temp.newFolder("verified"), "${sha(bytes)}.pdf").apply { writeBytes(bytes) }
        assertEquals(cached, NewerPdfVersion.keep(cached, sha(bytes), library, File(temp.root, "kept")))
    }
}
