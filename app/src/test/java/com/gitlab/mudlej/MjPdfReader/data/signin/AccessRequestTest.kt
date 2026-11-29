// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.data.signin

import java.net.URI
import java.net.URLDecoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** "No account? Request access" (protocol/app-sign-in.md 5). */
class AccessRequestTest {
    private fun ready(contact: String?) =
        """{"status":"ready","version":"1","capabilities":["app_sign_in_v1"],"access_contact":${contact?.let { "\"$it\"" } ?: "null"}}"""

    @Test fun onlyAPlainAddressIsTaken() {
        assertEquals("owner@example.org", AccessRequest.contactOf(200, ready("owner@example.org")))
        assertEquals("owner@example.org", AccessRequest.contactOf(200, ready(" owner@example.org ")))
        assertNull(AccessRequest.contactOf(200, ready(null)))
        assertNull(AccessRequest.contactOf(200, """{"status":"ready"}"""))
        assertNull(AccessRequest.contactOf(404, ready("owner@example.org")))
        assertNull(AccessRequest.contactOf(200, "not json"))
        assertNull(AccessRequest.contactOf(200, ready("owner@example.org?cc=x@example.org")))
        assertNull(AccessRequest.contactOf(200, ready("Owner <owner@example.org>")))
        assertNull(AccessRequest.contactOf(200, ready("a@b.org,c@d.org")))
        assertNull(AccessRequest.contactOf(200, ready("ownér@example.org")))
    }

    @Test fun theAnswerCarriesTheCheckAndTheContact() {
        assertEquals(ReadyAnswer(ServerCheck.FOUND, "owner@example.org"), ReadyAnswer.of(200, ready("owner@example.org")))
        assertEquals(ReadyAnswer(ServerCheck.NOT_FOUND, null), ReadyAnswer.of(404, "{}"))
    }

    @Test fun theEmailNamesTheServerAndTheUsername() {
        val mailto = AccessRequest.mailto("owner@example.org", "https://thoughts.example.org", " sam ")
        assertFalse(mailto.contains('+'))
        val uri = URI(mailto)
        assertEquals("mailto", uri.scheme)
        val (address, query) = uri.rawSchemeSpecificPart.split('?', limit = 2)
        assertEquals("owner@example.org", address)
        val fields = query.split('&').associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
        assertEquals("Thoughts access request", fields["subject"])
        assertEquals("Hello,\n\nI would like to use the Thoughts server at https://thoughts.example.org. Could you send me an invite?\n\n" +
            "Username I would like: sam\nMy name: \n", fields["body"])
    }
}
