// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.data.update

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AppUpdatesTest {
    private val shaA = "a".repeat(64)
    private val shaB = "b".repeat(64)
    private val shaC = "c".repeat(64)

    private fun json(text: String) = JsonParser.parseString(text).asJsonObject

    @Test fun theServerChannelListsItsBuildsNewestFirstAndSkipsBrokenOnes() {
        val answer = json("""{"platform":"android","builds":[
            {"version_code":2149,"version_name":"3.0.2149","sha256":"$shaA","size_bytes":10,"url":"/v1/app-updates/android/$shaA.apk","notes":"New"},
            {"version_code":2150,"version_name":"3.0.2150","sha256":"${shaB.uppercase()}","size_bytes":11,"url":"/v1/app-updates/android/$shaB.apk"},
            {"version_code":2151,"version_name":"3.0.2151","sha256":"short","url":"/v1/app-updates/android/x.apk"},
            {"version_code":2152,"version_name":"3.0.2152","sha256":"$shaC","url":"https://elsewhere.example.org/x.apk"}]}""")
        val builds = AppUpdates.serverBuilds(answer)
        assertEquals(listOf(2150L, 2149L), builds.map { it.versionCode })
        assertEquals(shaB, builds.first().sha256)
        assertEquals(AppUpdates.Source.SERVER, builds.first().source)
        assertEquals("New", builds.last().notes)
        assertEquals(emptyList<AppUpdates.Update>(), AppUpdates.serverBuilds(json("""{"builds":[]}""")))
    }

    @Test fun aReleaseTagGivesItsBuildNumber() {
        assertEquals(2148L, AppUpdates.releaseVersionCode("v3.0.2148"))
        assertEquals(7L, AppUpdates.releaseVersionCode("7"))
        assertNull(AppUpdates.releaseVersionCode("latest"))
    }

    @Test fun theChecksumFileNamesEachApk() {
        val sums = "$shaA  Thoughts-3.0.2148.apk\n$shaB *Thoughts-3.0.2148-arm64-v8a.apk\n"
        assertEquals(shaA, AppUpdates.checksumFor(sums, "Thoughts-3.0.2148.apk"))
        assertEquals(shaB, AppUpdates.checksumFor(sums, "Thoughts-3.0.2148-arm64-v8a.apk"))
        assertNull(AppUpdates.checksumFor(sums, "Thoughts-3.0.2148-x86.apk"))
    }

    private val release = json("""{"tag_name":"v3.0.2148","draft":false,"prerelease":false,"body":"Notes","assets":[
        {"name":"Thoughts-3.0.2148.apk","size":27000000,"browser_download_url":"https://github.example.org/Thoughts-3.0.2148.apk"},
        {"name":"Thoughts-3.0.2148-arm64-v8a.apk","size":13000000,"browser_download_url":"https://github.example.org/Thoughts-3.0.2148-arm64-v8a.apk"},
        {"name":"SHA256SUMS","size":200,"browser_download_url":"https://github.example.org/SHA256SUMS"}]}""")
    private val sums = "$shaA  Thoughts-3.0.2148.apk\n$shaB  Thoughts-3.0.2148-arm64-v8a.apk\n"

    @Test fun aPhoneGetsTheApkOfItsAbiElseTheUniversalOne() {
        val arm = AppUpdates.githubUpdate(release, sums, listOf("arm64-v8a", "armeabi-v7a"))!!
        assertEquals("Thoughts-3.0.2148-arm64-v8a.apk", arm.fileName)
        assertEquals(shaB, arm.sha256)
        assertEquals(2148L, arm.versionCode)
        assertEquals(AppUpdates.Source.GITHUB, arm.source)
        val other = AppUpdates.githubUpdate(release, sums, listOf("x86_64"))!!
        assertEquals("Thoughts-3.0.2148.apk", other.fileName)
        assertEquals(shaA, other.sha256)
    }

    @Test fun noChecksumOrAPreReleaseMeansNoUpdate() {
        assertNull(AppUpdates.githubUpdate(release, null, listOf("arm64-v8a")))
        assertNull(AppUpdates.githubUpdate(release, "$shaA  Something-else.apk", listOf("arm64-v8a")))
        val pre = json(release.toString().replace("\"prerelease\":false", "\"prerelease\":true"))
        assertNull(AppUpdates.githubUpdate(pre, sums, listOf("arm64-v8a")))
    }

    @Test fun aLibraryWithServerBuildsStaysOnItsChannel() {
        val server = AppUpdates.serverBuilds(json("""{"builds":[{"version_code":2149,"version_name":"3.0.2149","sha256":"$shaA","url":"/v1/app-updates/android/$shaA.apk"}]}"""))
        val github = AppUpdates.githubUpdate(release, sums, listOf("arm64-v8a"))!!.copy(versionCode = 2160)
        // The server's build wins even when a release is newer: it carries this Library's build options.
        assertEquals(2149L, AppUpdates.choose(server, github, installedCode = 2148)?.versionCode)
        assertNull(AppUpdates.choose(server, github, installedCode = 2149))
        // Without server builds, the release is offered when it is newer.
        assertEquals(2160L, AppUpdates.choose(emptyList(), github, installedCode = 2148)?.versionCode)
        assertNull(AppUpdates.choose(emptyList(), github, installedCode = 2160))
    }
}
