// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.data.update

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import com.gitlab.mudlej.MjPdfReader.BuildConfig
import com.gitlab.mudlej.MjPdfReader.data.sync.FedoraRepository
import com.google.gson.JsonParser
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Asks the server channel and the GitHub releases for a newer app ([AppUpdates]), downloads and checks it. */
class AppUpdateChecker(private val context: Context) {
    data class Check(val update: AppUpdates.Update?, val installedName: String, val installedCode: Long, val problem: String?)

    fun installedCode(): Long = packageInfo().let { if (Build.VERSION.SDK_INT >= 28) it.longVersionCode else @Suppress("DEPRECATION") it.versionCode.toLong() }

    private fun packageInfo(): PackageInfo = context.packageManager.getPackageInfo(context.packageName, 0)

    suspend fun check(): Check = withContext(Dispatchers.IO) {
        val installed = installedCode()
        val installedName = packageInfo().versionName.orEmpty()
        val problems = mutableListOf<String>()
        val server = runCatching {
            val (status, answer) = FedoraRepository(context.applicationContext).serverJson("GET", "/v1/app-updates/android")
            if (status == 200) AppUpdates.serverBuilds(answer) else emptyList() // 404: a server without the channel
        }.onFailure { Log.i(TAG, "No server update channel: ${it.message}") }.getOrDefault(emptyList())
        val github = if (server.isNotEmpty() || BuildConfig.UPDATE_REPOSITORY.isBlank()) null else runCatching { githubRelease() }
            .onFailure { problems += "GitHub: ${it.message}"; Log.w(TAG, "Release check failed", it) }.getOrNull()
        Check(AppUpdates.choose(server, github, installed), installedName, installed, problems.firstOrNull())
    }

    private fun githubRelease(): AppUpdates.Update? {
        val release = JsonParser.parseString(fetchText("https://api.github.com/repos/${BuildConfig.UPDATE_REPOSITORY}/releases/latest", 2 shl 20)).asJsonObject
        val sumsUrl = release.getAsJsonArray("assets")?.mapNotNull { it.takeIf { value -> value.isJsonObject }?.asJsonObject }
            ?.firstOrNull { it.get("name")?.asString == "SHA256SUMS" }?.get("browser_download_url")?.asString
        val sums = sumsUrl?.takeIf { it.startsWith("https://") }?.let { fetchText(it, 64 * 1024) }
        return AppUpdates.githubUpdate(release, sums, Build.SUPPORTED_ABIS.toList())
    }

    private fun fetchText(url: String, limit: Int): String {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 15_000
            connection.readTimeout = 30_000
            connection.setRequestProperty("Accept", "application/vnd.github+json, text/plain")
            if (connection.responseCode !in 200..299) throw IOException("HTTP ${connection.responseCode}")
            val bytes = connection.inputStream.use { it.readNBytesCompat(limit + 1) }
            if (bytes.size > limit) throw IOException("The answer is too large")
            return bytes.toString(Charsets.UTF_8)
        } finally {
            connection.disconnect()
        }
    }

    /**
     * Downloads [update] into the app's cache and checks it: its SHA-256, its package name, a newer
     * version, and a signing certificate the installed app accepts ([AppUpdateSignature]). Returns the
     * file, ready for [AppUpdateInstaller]; throws with a sentence for the person otherwise.
     */
    suspend fun download(update: AppUpdates.Update, progress: (Long, Long) -> Unit): File = withContext(Dispatchers.IO) {
        val folder = File(context.cacheDir, "app-updates").apply { mkdirs() }
        folder.listFiles()?.filter { it.name != "${update.sha256}.apk" }?.forEach(File::delete)
        val target = File(folder, "${update.sha256}.apk")
        val partial = File(folder, "${update.sha256}.part")
        if (!target.isFile || sha256(target) != update.sha256) {
            when (update.source) {
                AppUpdates.Source.SERVER -> FedoraRepository(context.applicationContext).serverDownload(update.location, partial, progress)
                AppUpdates.Source.GITHUB -> downloadUrl(update.location, partial, progress)
            }
            val sha = sha256(partial)
            if (sha != update.sha256) { partial.delete(); throw IOException("The download is damaged (its checksum does not match). Try again.") }
            if (!partial.renameTo(target)) throw IOException("Could not keep the download")
        }
        val archive = archiveInfo(target) ?: run { target.delete(); throw IOException("The download is not an app Android can read.") }
        if (archive.packageName != context.packageName) { target.delete(); throw IOException("The download is a different app (${archive.packageName}).") }
        val code = if (Build.VERSION.SDK_INT >= 28) archive.longVersionCode else @Suppress("DEPRECATION") archive.versionCode.toLong()
        if (code <= installedCode()) throw IOException("The download is not newer than the installed version.")
        if (!AppUpdateSignature.acceptedBy(context, target)) throw IOException(
            "This update is signed with a different key than the installed app, so Android would refuse it. " +
                "To switch, uninstall Thoughts after a full Sync and install the new version.")
        target
    }

    private fun archiveInfo(file: File): PackageInfo? = context.packageManager.getPackageArchiveInfo(file.path, 0)

    private fun downloadUrl(url: String, target: File, progress: (Long, Long) -> Unit) {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 15_000
            connection.readTimeout = 60_000
            if (connection.responseCode !in 200..299) throw IOException("HTTP ${connection.responseCode}")
            val total = connection.contentLengthLong
            copy(connection.inputStream, target, total, progress)
        } finally {
            connection.disconnect()
        }
    }

    companion object {
        private const val TAG = "ThoughtsAppUpdate"
        const val MAX_BYTES = 300L * 1024 * 1024

        internal fun copy(input: java.io.InputStream, target: File, total: Long, progress: (Long, Long) -> Unit) {
            var done = 0L
            target.outputStream().use { out ->
                input.use { stream ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = stream.read(buffer)
                        if (read < 0) break
                        out.write(buffer, 0, read)
                        done += read
                        if (done > MAX_BYTES) throw IOException("The download is larger than an app can be")
                        progress(done, total)
                    }
                }
                out.fd.sync()
            }
        }

        fun sha256(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { stream ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = stream.read(buffer)
                    if (read < 0) break
                    digest.update(buffer, 0, read)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }

        private fun java.io.InputStream.readNBytesCompat(limit: Int): ByteArray {
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            while (out.size() < limit) {
                val read = read(buffer, 0, minOf(buffer.size, limit - out.size()))
                if (read < 0) break
                out.write(buffer, 0, read)
            }
            return out.toByteArray()
        }
    }
}
