// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.data.signin

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SignInFormTest {
    private fun form(
        server: String = "https://thoughts.example.org",
        username: String = "alex",
        password: String = "correct horse",
        invite: String? = null,
        newPassword: String = "",
        again: String = "",
        deviceName: String = "Alex's Pixel",
    ) = SignInForm(server, username, password, invite, newPassword, again, deviceName)

    @Test fun aCompletePasswordFormHasNoProblems() {
        assertEquals(emptySet<SignInProblem>(), form().problems())
        val json = JsonParser.parseString(form().request().toJson()).asJsonObject
        assertEquals("correct horse", json.get("password").asString)
    }

    @Test fun emptyFieldsAreNamed() {
        assertEquals(
            setOf(SignInProblem.SERVER, SignInProblem.USERNAME, SignInProblem.PASSWORD, SignInProblem.DEVICE_NAME),
            form(server = " ", username = "  ", password = "", deviceName = " \t").problems(),
        )
        assertThrows(IllegalStateException::class.java) { form(password = "").request() }
    }

    @Test fun aPasswordIsSentAsTyped() {
        // Spaces may belong to a password: only an empty one is refused.
        assertEquals(emptySet<SignInProblem>(), form(password = " ").problems())
    }

    @Test fun aChosenPasswordHasTenToTwoHundredFiftySixCharactersAndIsTypedTwice() {
        assertEquals(setOf(SignInProblem.NEW_PASSWORD_TOO_SHORT),
            form(invite = "code", newPassword = "123456789", again = "123456789").problems())
        assertEquals(setOf(SignInProblem.NEW_PASSWORD_TOO_LONG),
            form(invite = "code", newPassword = "x".repeat(257), again = "x".repeat(257)).problems())
        assertEquals(setOf(SignInProblem.PASSWORDS_DIFFER),
            form(invite = "code", newPassword = "1234567890", again = "1234567891").problems())
        assertEquals(emptySet<SignInProblem>(),
            form(invite = "code", password = "", newPassword = "1234567890", again = "1234567890").problems())
        // Ten characters, not ten UTF-16 units.
        assertEquals(setOf(SignInProblem.NEW_PASSWORD_TOO_SHORT),
            form(invite = "code", newPassword = "😀".repeat(9), again = "😀".repeat(9)).problems())
    }

    @Test fun anInviteFormSendsTheInvite() {
        val request = form(invite = "invite-code", password = "", newPassword = "a new password", again = "a new password").request()
        assertTrue(request.usesInvite)
        val json = JsonParser.parseString(request.toJson()).asJsonObject
        assertEquals("invite-code", json.get("invite").asString)
        assertEquals("a new password", json.get("new_password").asString)
        assertNull(json.get("password"))
    }

    @Test fun aDeviceNameWithAControlCharacterIsRefused() {
        assertEquals(setOf(SignInProblem.DEVICE_NAME), form(deviceName = "Pixel\u0000").problems())
    }

    @Test fun theServerAddressGetsHttpsWhenNoSchemeIsTyped() {
        assertEquals("https://thoughts.example.org", ServerAddressInput.candidate("thoughts.example.org"))
        assertEquals("https://thoughts.example.org", ServerAddressInput.candidate("  https://thoughts.example.org/ "))
        assertEquals("https://thoughts.example.org:8443", ServerAddressInput.candidate("thoughts.example.org:8443"))
        assertEquals("https://thoughts.example.org/library", ServerAddressInput.candidate("https://thoughts.example.org/library"))
    }

    @Test fun anAddressThatCannotBeAServerIsRefused() {
        assertNull(ServerAddressInput.candidate(""))
        assertNull(ServerAddressInput.candidate("http://thoughts.example.org"))
        assertNull(ServerAddressInput.candidate("ftp://thoughts.example.org"))
        assertNull(ServerAddressInput.candidate("https://alex@thoughts.example.org"))
        assertNull(ServerAddressInput.candidate("https://thoughts.example.org/?next=1"))
        assertNull(ServerAddressInput.candidate("https://thoughts.example.org/#x"))
        assertNull(ServerAddressInput.candidate("thoughts example org"))
        assertNull(ServerAddressInput.candidate("https://"))
    }
}
