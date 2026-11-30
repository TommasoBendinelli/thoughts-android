// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.data.update

import com.google.gson.JsonObject

/**
 * Updates of the app itself (thoughts-server protocol/app-updates.md). Two places offer them:
 * - the signed-in server's channel for this Library (`GET /v1/app-updates/android`), where its owner
 *   puts the builds made for it (with its own build options, push included);
 * - the public GitHub releases of the app, signed with the project's release key.
 * A Library whose server channel holds a build stays on that channel; otherwise the releases are asked.
 * Nothing is installed without its SHA-256 and a signing certificate the installed app accepts.
 */
object AppUpdates {
    enum class Source { SERVER, GITHUB }

    data class Update(
        val versionCode: Long,
        val versionName: String,
        val sha256: String,
        val sizeBytes: Long,
        /** A server path (`/v1/app-updates/android/<sha256>.apk`) for [Source.SERVER], an https URL for [Source.GITHUB]. */
        val location: String,
        val source: Source,
        val notes: String = "",
        val fileName: String = "Thoughts-$versionName.apk",
    )

    private val SHA256 = Regex("[0-9a-f]{64}")

    /** The builds of the server's channel, newest first; malformed entries are left out. */
    fun serverBuilds(answer: JsonObject): List<Update> =
        answer.getAsJsonArray("builds")?.mapNotNull { value ->
            val build = value.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
            val code = build.long("version_code") ?: return@mapNotNull null
            val sha = build.text("sha256").lowercase().takeIf(SHA256::matches) ?: return@mapNotNull null
            val url = build.text("url").takeIf { it.startsWith("/v1/app-updates/android/") } ?: return@mapNotNull null
            val name = build.text("version_name").ifBlank { code.toString() }
            Update(code, name, sha, build.long("size_bytes") ?: -1, url, Source.SERVER, build.text("notes"))
        }.orEmpty().sortedByDescending { it.versionCode }

    /**
     * The release's version code: the last number of its tag (`v3.0.2148` is 2148), as the app's
     * releases are numbered by their build. Null for a tag without one.
     */
    fun releaseVersionCode(tag: String): Long? = Regex("([0-9]+)\\D*$").find(tag)?.groupValues?.get(1)?.toLongOrNull()

    /** The SHA-256 a `SHA256SUMS` file (`<sha256>  <file>` per line) gives [fileName], or null. */
    fun checksumFor(sums: String, fileName: String): String? = sums.lineSequence().mapNotNull { line ->
        val parts = line.trim().split(Regex("\\s+"), limit = 2)
        if (parts.size == 2 && parts[1].removePrefix("*") == fileName) parts[0].lowercase().takeIf(SHA256::matches) else null
    }.firstOrNull()

    /**
     * The APK of a GitHub [release] for this phone: the one built for its first supported ABI that the
     * release has (`Thoughts-<name>-arm64-v8a.apk`), else the universal one (`Thoughts-<name>.apk`).
     * [sums] is the release's `SHA256SUMS`; without a checksum for the chosen file there is no update.
     */
    fun githubUpdate(release: JsonObject, sums: String?, abis: List<String>): Update? {
        if (release.get("draft")?.asBoolean == true || release.get("prerelease")?.asBoolean == true) return null
        val tag = release.text("tag_name")
        val code = releaseVersionCode(tag) ?: return null
        val name = tag.removePrefix("v")
        val assets = release.getAsJsonArray("assets")?.mapNotNull { it.takeIf { value -> value.isJsonObject }?.asJsonObject }.orEmpty()
        fun asset(file: String) = assets.firstOrNull { it.text("name") == file }
        val chosen = abis.firstNotNullOfOrNull { abi -> asset("Thoughts-$name-$abi.apk") } ?: asset("Thoughts-$name.apk") ?: return null
        val file = chosen.text("name")
        val url = chosen.text("browser_download_url").takeIf { it.startsWith("https://") } ?: return null
        val sha = sums?.let { checksumFor(it, file) } ?: return null
        return Update(code, name, sha, chosen.long("size") ?: -1, url, Source.GITHUB, release.text("body").take(2000), file)
    }

    /** What to offer: the server channel's newest build when it has one, otherwise the release; only if newer than [installedCode]. */
    fun choose(server: List<Update>, github: Update?, installedCode: Long): Update? =
        (server.firstOrNull() ?: github)?.takeIf { it.versionCode > installedCode }

    private fun JsonObject.text(key: String): String = get(key)?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
    private fun JsonObject.long(key: String): Long? = get(key)?.takeIf { it.isJsonPrimitive }?.asString?.toLongOrNull()
}
