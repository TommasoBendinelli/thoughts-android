// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.data.html

import android.content.SharedPreferences
import com.gitlab.mudlej.MjPdfReader.ui.html.LivePageProcess
import java.io.File
import java.nio.file.Files
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/** Live HTML pages (protocol/html-live-pages.md): the stub, its address, the http rule and the origin consent. */
class LivePagesTest {
    private fun stub(address: String, title: String = "Training curves", extraHead: String = "") = """<!doctype html>
<html lang="en"><head><meta charset="utf-8">
<meta name="thoughts-live-page" content="$address">
<title>$title</title>$extraHead</head>
<body><p>Live page: <a href="$address">$address</a>.
It opens in Thoughts, on a device that can reach this address.</p></body></html>
"""

    private fun parse(html: String) = LivePageStub.parse(html.toByteArray())

    // ---- The stub -------------------------------------------------------------------------------

    @Test fun theSpecStubIsALivePage() {
        val page = parse(stub("http://localhost:18770/"))!!
        assertEquals("http://localhost:18770/", page.address.url)
        assertEquals("Training curves", page.title)
        assertEquals("http://localhost:18770", page.address.origin)
        assertTrue(page.address.isLoopback)
        assertTrue(page.address.loadsOnThisPhone)
    }

    @Test fun stubWithoutTitleAndMetaNameInAnotherCase() {
        val html = """<html><head><META NAME=" Thoughts-Live-Page " CONTENT=" https://dashboard.example.org:8443/runs#latest "></head><body></body></html>"""
        val page = parse(html)!!
        assertEquals("https://dashboard.example.org:8443/runs#latest", page.address.url)
        assertEquals("https://dashboard.example.org:8443", page.address.origin)
        assertNull(page.title)
    }

    @Test fun stubWithByteOrderMarkIsALivePage() {
        val bytes = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + stub("https://example.org/").toByteArray()
        assertNotNull(LivePageStub.parse(bytes))
    }

    @Test fun embeddedPagesAndSnapshotsAreNotLivePages() {
        assertNull(parse("<!doctype html><html><head><title>Plain</title></head><body><p>Plain page.</p></body></html>"))
        // A snapshot names the address it was taken from, but is an embedded page.
        assertNull(parse("""<!doctype html><html><head><meta name="thoughts-live-source" content="http://localhost:18770/">
            <meta name="thoughts-snapshot-at" content="2026-11-19T10:00:00Z"><title>Training curves</title></head>
            <body><p>Snapshot of http://localhost:18770/, 19 Nov 2026 11:00</p><img src="data:image/png;base64,AAAA"></body></html>"""))
        // The name in text only (not a meta element).
        assertNull(parse("<html><body><p>thoughts-live-page content=\"http://localhost:1/\"</p></body></html>"))
        assertNull(LivePageStub.parse(ByteArray(0)))
    }

    @Test fun aStubHoldsNothingThatRunsAndAtMost8KiB() {
        assertNull(parse(stub("http://localhost:18770/", extraHead = "<script>fetch('/')</script>")))
        assertNull(parse(stub("http://localhost:18770/", extraHead = "<script src=\"app.js\"></script>")))
        val padding = "<!--" + "x".repeat(8 * 1024) + "-->"
        assertNull(parse(stub("http://localhost:18770/", extraHead = padding)))
        val exact = stub("http://localhost:18770/")
        val filled = exact.replace("</body>", "<!--" + "y".repeat(8 * 1024 - exact.length - 7) + "--></body>")
        assertEquals(8 * 1024, filled.toByteArray().size)
        assertNotNull(parse(filled))
    }

    @Test fun notUtf8IsNotALivePage() {
        val bytes = stub("http://localhost:18770/").toByteArray() + byteArrayOf(0xC3.toByte(), 0x28)
        assertNull(LivePageStub.parse(bytes))
    }

    @Test fun aStubWithAnInvalidAddressIsNotALivePage() {
        for (address in listOf("", "localhost:18770", "/relative", "ftp://files.example.org/", "javascript:alert(1)",
            "file:///sdcard/page.html", "http://user:secret@localhost:18770/")) {
            assertNull(address, parse(stub(address)))
        }
    }

    @Test fun readsOnlySmallFiles() {
        val dir = Files.createTempDirectory("live-pages").toFile()
        try {
            val small = File(dir, "small.html").apply { writeText(stub("http://10.0.0.5:6006/")) }
            assertEquals("http://10.0.0.5:6006/", LivePageStub.read(small)!!.address.url)
            val large = File(dir, "large.html").apply { writeText(stub("http://10.0.0.5:6006/") + " ".repeat(9000)) }
            assertNull(LivePageStub.read(large))
            assertNull(LivePageStub.read(File(dir, "missing.html")))
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---- The address ----------------------------------------------------------------------------

    @Test fun validAddresses() {
        for (url in listOf("http://localhost:18770/", "https://example.org", "HTTPS://Example.ORG/Path?q=1#x",
            "http://[::1]:8080/", "http://192.168.1.20/", "https://host.example.org:65535/a")) {
            assertNotNull(url, LivePageAddress.parse(url))
        }
        // The meta element's content is trimmed.
        assertEquals("http://localhost:1/", LivePageAddress.parse("  http://localhost:1/\n")!!.url)
        assertEquals(2048, ("https://example.org/" + "a".repeat(2028)).length)
        assertNotNull(LivePageAddress.parse("https://example.org/" + "a".repeat(2028)))
    }

    @Test fun invalidAddresses() {
        for (url in listOf(null, "", "   ", "example.org", "//example.org/", "http:///path", "http:example.org",
            "mailto:someone@example.org", "data:text/html,hi", "javascript:alert(1)", "file:///etc/hosts",
            "content://org.example/page", "intent://scan#Intent;scheme=zxing;end",
            "http://user@example.org/", "http://user:secret@example.org/", "https://a@b@example.org/",
            "http://exa mple.org/", "http://example.org/a\nb", "http://example.org/\u0007", "http://example.org:0/", "http://example.org:99999/",
            "http://bad\\host/", "https://example.org/" + "a".repeat(2029))) {
            assertNull(url.toString(), LivePageAddress.parse(url))
        }
    }

    @Test fun originIsSchemeHostAndPort() {
        assertEquals("https://example.org", LivePageAddress.parse("HTTPS://Example.ORG:443/x")!!.origin)
        assertEquals("http://example.org", LivePageAddress.parse("http://example.org:80")!!.origin)
        assertEquals("http://example.org:443", LivePageAddress.parse("http://example.org:443/")!!.origin)
        assertEquals("http://[::1]:8080", LivePageAddress.parse("http://[::1]:8080/a")!!.origin)
        val address = LivePageAddress.parse("http://localhost:18770/runs")!!
        assertTrue(address.sameOrigin("http", "LOCALHOST", 18770))
        assertFalse(address.sameOrigin("https", "localhost", 18770))
        assertFalse(address.sameOrigin("http", "localhost", 18771))
        assertFalse(address.sameOrigin("http", "127.0.0.1", 18770))
        assertFalse(address.sameOrigin("ftp", "localhost", 18770))
        assertFalse(address.sameOrigin(null, "localhost", 18770))
        val https = LivePageAddress.parse("https://example.org/")!!
        assertTrue(https.sameOrigin("https", "example.org", -1))
        assertTrue(https.sameOrigin("https", "example.org", 443))
        assertFalse(https.sameOrigin("http", "example.org", -1))
    }

    // ---- Cleartext http -------------------------------------------------------------------------

    @Test fun httpLoadsOnlyFromLocalAndPrivateHosts() {
        val loads = listOf("localhost", "dashboard.localhost", "127.0.0.1", "127.8.9.10", "10.0.2.2", "10.255.255.255",
            "172.16.0.1", "172.31.255.254", "192.168.1.20", "169.254.10.1", "100.64.0.1", "100.101.102.103",
            "100.127.255.255", "[::1]", "[fd7a:115c:a1e0::1]", "[fc00::5]", "[fe80::1]", "[::ffff:192.168.0.9]",
            "server", "nas.local", "router.lan", "printer.home.arpa", "build.internal", "server.example.ts.net",
            "localhost.")
        for (host in loads) {
            assertTrue(host, LivePageAddress.isLocalOrPrivateHost(host))
            assertTrue(host, LivePageAddress.parse("http://$host:8080/")!!.loadsOnThisPhone)
        }
        val refused = listOf("example.org", "8.8.8.8", "172.32.0.1", "172.15.0.1", "192.169.1.1", "100.128.0.1",
            "100.63.0.1", "169.255.0.1", "0.0.0.0", "[2001:db8::1]", "[::]", "[::ffff:8.8.8.8]",
            "2130706433", "0x7f000001", "127.1", "127.0.0.01", "1.2.3.4.5", "localhost.example.org",
            "example.ts.net.attacker.org", "")
        for (host in refused) {
            assertFalse(host, LivePageAddress.isLocalOrPrivateHost(host))
        }
        // A single-label name (a LAN or MagicDNS name), even "local", is private.
        assertTrue(LivePageAddress.isLocalOrPrivateHost("local"))
        assertFalse(LivePageAddress.parse("http://example.org/")!!.loadsOnThisPhone)
        assertFalse(LivePageAddress.parse("http://8.8.8.8:6006/")!!.loadsOnThisPhone)
        // https loads from any host.
        assertTrue(LivePageAddress.parse("https://example.org/")!!.loadsOnThisPhone)
        assertTrue(LivePageAddress.parse("https://8.8.8.8/")!!.loadsOnThisPhone)
    }

    @Test fun loopbackIsThisPhone() {
        for (host in listOf("localhost", "app.localhost", "127.0.0.1", "127.1.2.3", "[::1]")) {
            assertTrue(host, LivePageAddress.isLoopbackHost(host))
        }
        for (host in listOf("10.0.2.2", "server", "[fd00::1]", "localhost.example.org")) {
            assertFalse(host, LivePageAddress.isLoopbackHost(host))
        }
    }

    // ---- Consent per origin ---------------------------------------------------------------------

    @Test fun openIsRememberedPerOrigin() {
        val preferences = MemoryPreferences()
        val consent = LivePageConsent(preferences)
        val runs = LivePageAddress.parse("http://localhost:18770/runs")!!
        assertFalse(consent.allowed(runs))
        consent.allow(runs)
        assertTrue(consent.allowed(runs))
        // Another page of the same origin, written differently.
        assertTrue(consent.allowed(LivePageAddress.parse("HTTP://LocalHost:18770/other?x=1")!!))
        // Another port, scheme or host is another origin.
        assertFalse(consent.allowed(LivePageAddress.parse("http://localhost:18771/runs")!!))
        assertFalse(consent.allowed(LivePageAddress.parse("https://localhost:18770/runs")!!))
        assertFalse(consent.allowed(LivePageAddress.parse("http://127.0.0.1:18770/runs")!!))
        // The default port is the same origin either way.
        consent.allow(LivePageAddress.parse("https://example.org:443/a")!!)
        assertTrue(consent.allowed(LivePageAddress.parse("https://example.org/b")!!))
        assertEquals(listOf("http://localhost:18770", "https://example.org"), consent.origins())
        // Remembered: a new store on the same preferences (the next time the page opens).
        assertTrue(LivePageConsent(preferences).allowed(runs))
        assertEquals(mapOf("origin:http://localhost:18770" to true, "origin:https://example.org" to true), preferences.values)
    }

    // ---- The process ----------------------------------------------------------------------------

    @Test fun theLivePageActivityRunsInItsOwnProcessAndIsNotExported() {
        val activities = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder()
            .parse(File("src/main/AndroidManifest.xml")).getElementsByTagName("activity")
        val android = "http://schemas.android.com/apk/res/android"
        val live = (0 until activities.length).map { activities.item(it) as Element }
            .single { it.getAttributeNS(android, "name") == ".ui.html.LivePageActivity" }
        assertEquals(":${LivePageProcess.NAME}", live.getAttributeNS(android, "process"))
        assertEquals("false", live.getAttributeNS(android, "exported"))
        // No other component shares the live page process.
        val inProcess = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder()
            .parse(File("src/main/AndroidManifest.xml")).getElementsByTagName("*")
        val shared = (0 until inProcess.length).map { inProcess.item(it) as Element }
            .filter { it.getAttributeNS(android, "process") == ":${LivePageProcess.NAME}" }
        assertEquals(1, shared.size)
    }

    @Test fun livePageFeedbackIsSavedInThoughtsOwnProcessByAnActivityThatIsNotExported() {
        // html-live-pages.md §2.1: the live page process has none of Thoughts' stores; nothing outside the app starts it.
        val activities = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder()
            .parse(File("src/main/AndroidManifest.xml")).getElementsByTagName("activity")
        val android = "http://schemas.android.com/apk/res/android"
        val feedback = (0 until activities.length).map { activities.item(it) as Element }
            .single { it.getAttributeNS(android, "name") == ".ui.html.LivePageFeedbackActivity" }
        assertEquals("", feedback.getAttributeNS(android, "process"))
        assertEquals("false", feedback.getAttributeNS(android, "exported"))
        assertEquals(0, feedback.getElementsByTagName("intent-filter").length)
    }

    @Test fun theLivePageStoreIsNotBackedUp() {
        for (rules in listOf("src/main/res/xml/backup_rules.xml", "src/main/res/xml/data_extraction_rules.xml")) {
            val text = File(rules).readText()
            assertTrue(rules, text.contains("path=\"${LivePageConsent.PREFERENCES}.xml\""))
            assertTrue(rules, text.contains("path=\"app_webview_${LivePageProcess.NAME}/\""))
        }
    }

    private class MemoryPreferences : SharedPreferences {
        val values = mutableMapOf<String, Any?>()
        override fun getAll(): Map<String, *> = values
        override fun getString(key: String?, defValue: String?): String? = values[key] as? String ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String?, defValue: Int) = defValue
        override fun getLong(key: String?, defValue: Long) = defValue
        override fun getFloat(key: String?, defValue: Float) = defValue
        override fun getBoolean(key: String?, defValue: Boolean) = values[key] as? Boolean ?: defValue
        override fun contains(key: String?) = values.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val changes = mutableListOf<() -> Unit>()
            override fun putString(key: String, value: String?) = apply { changes += { values[key] = value } }
            override fun putStringSet(key: String, values: MutableSet<String>?) = this
            override fun putInt(key: String, value: Int) = this
            override fun putLong(key: String, value: Long) = this
            override fun putFloat(key: String, value: Float) = this
            override fun putBoolean(key: String, value: Boolean) = apply { changes += { values[key] = value } }
            override fun remove(key: String) = apply { changes += { values.remove(key) } }
            override fun clear() = apply { changes += { values.clear() } }
            override fun commit(): Boolean { changes.forEach { it() }; return true }
            override fun apply() { commit() }
        }
    }
}
