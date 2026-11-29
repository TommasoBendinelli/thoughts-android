// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.data.review

import com.gitlab.mudlej.MjPdfReader.data.sync.ThoughtsLocalStore
import java.io.File
import java.io.InputStream
import java.security.MessageDigest

/**
 * The pictures of document feedback comments on this phone (thoughts-server
 * protocol/document-feedback.md §12): one file per object, named by its SHA-256, under
 * [ThoughtsLocalStore.feedbackPictures]. A picture added here is kept before its record is saved and
 * uploaded (`POST /v1/objects`) before Sync sends the record; one added on another device is fetched
 * (`GET /v1/objects/{sha256}`) when it is shown.
 *
 * Also the rules for making one: at most [MAX_SIDE] pixels on its longer side, JPEG for a photo and
 * PNG when the picture came as a PNG (a screenshot).
 */
object FeedbackPictures {
    /** The longer side of a picture as it is kept and uploaded (spec §12). */
    const val MAX_SIDE = 2048
    const val JPEG_QUALITY = 85
    /** What a picture fetched from the server may weigh: a 2048-pixel PNG is well below it. */
    const val MAX_BYTES = 40L * 1024 * 1024
    private val SHA256 = Regex("[0-9a-f]{64}")
    private val PNG_SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

    /** Overridable for tests. */
    @Volatile var directory: () -> File = { ThoughtsLocalStore.feedbackPictures() }

    // ---- Making a picture --------------------------------------------------------------------

    /**
     * The size a picture of [width] × [height] pixels is kept at: the same shape, its longer side at
     * most [maxSide]; never larger than it came, never below one pixel.
     */
    fun scaledSize(width: Int, height: Int, maxSide: Int = MAX_SIDE): Pair<Int, Int> {
        require(width > 0 && height > 0 && maxSide > 0)
        val longer = maxOf(width, height)
        if (longer <= maxSide) return width to height
        val scale = maxSide.toDouble() / longer
        val scaledWidth = if (width == longer) maxSide else Math.round(width * scale).toInt().coerceIn(1, maxSide)
        val scaledHeight = if (height == longer) maxSide else Math.round(height * scale).toInt().coerceIn(1, maxSide)
        return scaledWidth to scaledHeight
    }

    /**
     * The power of two a picture of [width] × [height] can be decoded at and still be at least
     * [targetWidth] × [targetHeight]: decoding a 12-megapixel photo whole is not needed for 2048 pixels.
     */
    fun sampleSize(width: Int, height: Int, targetWidth: Int, targetHeight: Int): Int {
        var sample = 1
        while (width / (sample * 2) >= targetWidth && height / (sample * 2) >= targetHeight) sample *= 2
        return sample
    }

    /** Whether [header] (the first bytes of a file) starts like a PNG. */
    fun isPng(header: ByteArray): Boolean =
        header.size >= PNG_SIGNATURE.size && PNG_SIGNATURE.indices.all { header[it] == PNG_SIGNATURE[it] }

    /** The type a picture is kept as: PNG for a PNG (a screenshot or a drawing), else JPEG (a photo). */
    fun mediaTypeFor(header: ByteArray): String = if (isPng(header)) DocumentFeedback.MEDIA_PNG else DocumentFeedback.MEDIA_JPEG

    // ---- Kept pictures -----------------------------------------------------------------------

    /** The picture's file on this phone, or null when it is not here (yet). */
    fun file(sha256: String): File? {
        if (!sha256.matches(SHA256)) return null
        return File(runCatching(directory).getOrNull() ?: return null, sha256).takeIf { it.isFile && it.length() > 0 }
    }

    /** Keeps [bytes] by their SHA-256 and returns it; the same picture twice is kept once. */
    @Synchronized
    fun put(bytes: ByteArray): String {
        val sha = sha256(bytes)
        if (file(sha) != null) return sha
        val target = directory()
        target.mkdirs()
        val temporary = File.createTempFile("picture-", ".part", target)
        try {
            temporary.writeBytes(bytes)
            check(temporary.renameTo(File(target, sha))) { "Could not keep the picture." }
        } finally {
            temporary.delete()
        }
        return sha
    }

    /**
     * Keeps the picture [sha256] that [download] writes to the file it is given, once its bytes are
     * checked against that SHA-256; returns where it is kept.
     */
    @Synchronized
    fun receive(sha256: String, download: (File) -> Unit): File {
        require(sha256.matches(SHA256)) { "Invalid SHA-256" }
        file(sha256)?.let { return it }
        val target = directory()
        target.mkdirs()
        val temporary = File.createTempFile("download-", ".part", target)
        try {
            download(temporary)
            check(temporary.length() in 1..MAX_BYTES) { "The picture is empty or too large." }
            check(temporary.inputStream().use(::sha256) == sha256) { "The picture download is incomplete or damaged." }
            check(temporary.renameTo(File(target, sha256))) { "Could not keep the picture." }
        } finally {
            temporary.delete()
        }
        return File(target, sha256)
    }

    fun sha256(bytes: ByteArray): String = hex(MessageDigest.getInstance("SHA-256").digest(bytes))

    private fun sha256(input: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            digest.update(buffer, 0, read)
        }
        return hex(digest.digest())
    }

    private fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }
}
