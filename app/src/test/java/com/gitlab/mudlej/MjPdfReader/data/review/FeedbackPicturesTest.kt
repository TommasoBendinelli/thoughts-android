// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.data.review

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * document-feedback.md §12 on Android: a picture is made at most 2048 pixels on its longer side, JPEG
 * for a photo and PNG for a PNG, and kept on this phone by its SHA-256.
 */
class FeedbackPicturesTest {
    private lateinit var directory: File
    private val previous = FeedbackPictures.directory

    @Before fun setUp() {
        directory = Files.createTempDirectory("feedback-picture-store").toFile()
        FeedbackPictures.directory = { File(directory, "pictures") }
    }

    @After fun tearDown() {
        FeedbackPictures.directory = previous
        directory.deleteRecursively()
    }

    @Test fun theLongerSideBecomesAtMost2048KeepingTheShape() {
        // A 12-megapixel photo, landscape and portrait.
        assertEquals(2048 to 1536, FeedbackPictures.scaledSize(4000, 3000))
        assertEquals(1536 to 2048, FeedbackPictures.scaledSize(3000, 4000))
        // A phone screenshot.
        assertEquals(945 to 2048, FeedbackPictures.scaledSize(1080, 2340))
        // A square and a panorama.
        assertEquals(2048 to 2048, FeedbackPictures.scaledSize(4096, 4096))
        assertEquals(2048 to 228, FeedbackPictures.scaledSize(9000, 1000))
        // Never below a pixel.
        assertEquals(2048 to 1, FeedbackPictures.scaledSize(100_000, 10))
        // A picture that is small enough stays as it is: it is never made larger.
        assertEquals(2048 to 1000, FeedbackPictures.scaledSize(2048, 1000))
        assertEquals(640 to 480, FeedbackPictures.scaledSize(640, 480))
        assertEquals(1 to 1, FeedbackPictures.scaledSize(1, 1))
        for ((width, height) in listOf(5000 to 3001, 2049 to 2049, 3024 to 4032, 12000 to 9000, 2050 to 7)) {
            val (scaledWidth, scaledHeight) = FeedbackPictures.scaledSize(width, height)
            assertEquals(2048, maxOf(scaledWidth, scaledHeight))
            // The shorter side is the same share of the longer one, to half a pixel.
            val scale = 2048.0 / maxOf(width, height)
            assertEquals(width * scale, scaledWidth.toDouble(), 0.5)
            assertEquals(height * scale, scaledHeight.toDouble(), 0.5)
        }
        assertThrows(IllegalArgumentException::class.java) { FeedbackPictures.scaledSize(0, 10) }
    }

    @Test fun decodingSkipsWhatIsNotNeededButNeverDropsBelowTheTarget() {
        assertEquals(1, FeedbackPictures.sampleSize(2048, 1536, 2048, 1536))
        assertEquals(1, FeedbackPictures.sampleSize(4000, 3000, 2048, 1536))
        assertEquals(2, FeedbackPictures.sampleSize(4096, 3072, 2048, 1536))
        assertEquals(4, FeedbackPictures.sampleSize(8160, 6120, 2040, 1530))
        assertEquals(1, FeedbackPictures.sampleSize(640, 480, 640, 480))
        for ((width, height) in listOf(4000 to 3000, 8160 to 6120, 3024 to 4032, 12000 to 9000)) {
            val (targetWidth, targetHeight) = FeedbackPictures.scaledSize(width, height)
            val sample = FeedbackPictures.sampleSize(width, height, targetWidth, targetHeight)
            assertTrue(width / sample >= targetWidth && height / sample >= targetHeight)
            assertEquals(0, sample and (sample - 1))
        }
    }

    @Test fun aPngStaysPngAndEverythingElseIsJpeg() {
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 13)
        assertTrue(FeedbackPictures.isPng(png))
        assertEquals("image/png", FeedbackPictures.mediaTypeFor(png))
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE1.toByte(), 0, 0, 0, 0)
        assertEquals("image/jpeg", FeedbackPictures.mediaTypeFor(jpeg))
        // HEIC, WebP and a cut PNG header are photos to keep as JPEG.
        assertEquals("image/jpeg", FeedbackPictures.mediaTypeFor("....ftypheic".toByteArray()))
        assertEquals("image/jpeg", FeedbackPictures.mediaTypeFor("RIFF....WEBP".toByteArray()))
        assertFalse(FeedbackPictures.isPng(png.copyOf(7)))
        assertFalse(FeedbackPictures.isPng(ByteArray(0)))
    }

    @Test fun picturesAreKeptByTheirSha256() {
        val bytes = "a picture".toByteArray()
        val sha = FeedbackPictures.put(bytes)
        assertEquals(FeedbackPictures.sha256(bytes), sha)
        assertEquals(File(directory, "pictures/$sha"), FeedbackPictures.file(sha))
        assertEquals("a picture", FeedbackPictures.file(sha)!!.readText())
        // The same picture twice is kept once.
        assertEquals(sha, FeedbackPictures.put(bytes))
        assertEquals(listOf(sha), File(directory, "pictures").list()!!.toList())
        assertNull(FeedbackPictures.file("0".repeat(64)))
        assertNull(FeedbackPictures.file("../$sha"))
    }

    @Test fun aFetchedPictureIsKeptOnlyWhenItsBytesMatch() {
        val bytes = "from the Mac".toByteArray()
        val sha = FeedbackPictures.sha256(bytes)
        assertThrows(IllegalStateException::class.java) {
            FeedbackPictures.receive(sha) { it.writeBytes("something else".toByteArray()) }
        }
        assertNull(FeedbackPictures.file(sha))
        assertThrows(IllegalStateException::class.java) { FeedbackPictures.receive(sha) { } }
        assertEquals(File(directory, "pictures/$sha"), FeedbackPictures.receive(sha) { it.writeBytes(bytes) })
        // Here already: nothing is fetched.
        assertEquals(File(directory, "pictures/$sha"), FeedbackPictures.receive(sha) { error("fetched again") })
        // Nothing left over from the failed ones.
        assertEquals(listOf(sha), File(directory, "pictures").list()!!.toList())
    }
}
