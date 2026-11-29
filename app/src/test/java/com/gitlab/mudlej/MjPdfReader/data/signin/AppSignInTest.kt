// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.data.signin

import com.google.gson.JsonParser
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AppSignInTest {
    @Test fun aPasswordSignInSendsTheFieldsOfTheContract() {
        val json = JsonParser.parseString(
            SignInRequest.withPassword(" alex ", "correct horse", "  Alex's Pixel ").toJson(),
        ).asJsonObject
        assertEquals(setOf("username", "password", "device_name", "platform"), json.keySet())
        assertEquals("alex", json.get("username").asString)
        assertEquals("correct horse", json.get("password").asString)
        assertEquals("Alex's Pixel", json.get("device_name").asString)
        assertEquals("android", json.get("platform").asString)
    }

    @Test fun anInviteSignInSendsTheInviteAndTheNewPasswordButNoPassword() {
        val request = SignInRequest.withInvite("alex", "aW52aXRl_-", "a new password", "Pixel 8")
        val json = JsonParser.parseString(request.toJson()).asJsonObject
        assertEquals(setOf("username", "invite", "new_password", "device_name", "platform"), json.keySet())
        assertEquals("aW52aXRl_-", json.get("invite").asString)
        assertEquals("a new password", json.get("new_password").asString)
        assertTrue(request.usesInvite)
    }

    @Test fun neitherRequestNorResultShowsSecretsInText() {
        val request = SignInRequest.withInvite("alex", "secret-invite", "secret password", "Pixel")
        assertFalse(request.toString().contains("secret"))
        val result = SignInResult("alex", null, null, "android-0123456789abcdef", "secret-token")
        assertFalse(result.toString().contains("secret"))
        val link = ConnectLink("https://thoughts.example.org", "alex", "secret-invite")
        assertFalse(link.toString().contains("secret"))
    }

    @Test fun theAnswerGivesTheAppDeviceTokenAndIgnoresSourceSync() {
        val result = SignInResult.parse(
            """{"username":"alex","library":{"id":"lib-1","name":"Alex"},
               "devices":{"app":{"device_id":"android-1a2b3c4d5e6f7a8b","token":"app-token"},
                          "source_sync":{"device_id":"android-sync-9c8d7e6f5a4b3c2d","token":"sync-token"}}}""",
        )
        assertEquals("alex", result.username)
        assertEquals("lib-1", result.libraryId)
        assertEquals("Alex", result.libraryName)
        assertEquals("android-1a2b3c4d5e6f7a8b", result.deviceId)
        assertEquals("app-token", result.token)
    }

    @Test fun anAnswerWithoutAnAppTokenIsRefused() {
        assertThrows(IOException::class.java) { SignInResult.parse("""{"username":"alex","devices":{}}""") }
        assertThrows(IOException::class.java) {
            SignInResult.parse("""{"devices":{"app":{"device_id":"android-1","token":""}}}""")
        }
        assertThrows(IOException::class.java) { SignInResult.parse("<html>Sign in</html>") }
    }

    @Test fun theDeviceListKeepsSignedInDevicesInTheServersOrder() {
        val devices = AppDevice.parseList(
            """{"devices":[
                {"device_id":"android-1","name":"Alex's Pixel","platform":"android","kind":"app","username":"alex",
                 "created_at":"2026-11-18T10:00:00Z","last_seen_at":"2026-11-18T11:00:00Z","signed_out_at":null,"current":true},
                {"device_id":"web-2","name":"Web browser (alex)","platform":"web","kind":"web","username":"alex",
                 "created_at":"2026-11-17T10:00:00Z","last_seen_at":null,"signed_out_at":null,"current":false},
                {"device_id":"macos-3","name":"Old Mac","platform":"macos","kind":"app",
                 "created_at":"2026-11-01T10:00:00Z","signed_out_at":"2026-11-02T10:00:00Z","current":false},
                {"name":"no id"}
            ]}""",
        )
        assertEquals(listOf("android-1", "web-2"), devices.map { it.deviceId })
        assertTrue(devices[0].current)
        assertEquals("2026-11-18T11:00:00Z", devices[0].lastSeenAt)
        assertFalse(devices[1].current)
        assertNull(devices[1].lastSeenAt)
        assertEquals("web", devices[1].platform)
        assertThrows(IOException::class.java) { AppDevice.parseList("""{"items":[]}""") }
    }

    @Test fun wrongPasswordShowsTheServersDetail() {
        val error = AppSignInException.fromResponse(401, """{"detail":"Wrong username or password"}""", null)
        assertEquals(401, error.status)
        assertEquals("Wrong username or password", error.message)
        val invite = AppSignInException.fromResponse(
            401, """{"detail":"This invite does not work. It may have expired or been used already; ask for a new one."}""", null,
        )
        assertEquals("This invite does not work. It may have expired or been used already; ask for a new one.", invite.message)
    }

    @Test fun tooManyTriesSaysHowLongToWait() {
        val error = AppSignInException.fromResponse(429, """{"detail":"Too many failed authentication attempts"}""", "900")
        assertEquals(900L, error.retryAfterSeconds)
        assertEquals("Too many failed authentication attempts. Try again in 15 minutes.", error.message)
        val busy = AppSignInException.fromResponse(503, """{"detail":"Too many sign-ins at once; try again shortly"}""", "5")
        assertEquals("Too many sign-ins at once; try again shortly. Try again in 5 seconds.", busy.message)
        // A date, or no header, gives the detail alone.
        assertEquals("Too many failed authentication attempts",
            AppSignInException.fromResponse(429, """{"detail":"Too many failed authentication attempts"}""",
                "Wed, 18 Nov 2026 18:00:00 GMT").message)
    }

    @Test fun waitsAreRoundedUpToWholeUnits() {
        assertEquals("1 second", AppSignInException.waitText(0))
        assertEquals("59 seconds", AppSignInException.waitText(59))
        assertEquals("1 minute", AppSignInException.waitText(60))
        assertEquals("2 minutes", AppSignInException.waitText(61))
        assertEquals("1 hour", AppSignInException.waitText(3600))
        assertEquals("2 hours", AppSignInException.waitText(5400))
    }

    @Test fun fieldErrorsNameTheirField() {
        val error = AppSignInException.fromResponse(
            422,
            """{"detail":[{"type":"missing","loc":["body","device_name"],"msg":"Field required"},
                         {"type":"value_error","loc":["body"],"msg":"Value error, give a password or an invite, not both"}]}""",
            null,
        )
        assertEquals("device_name: Field required; Value error, give a password or an invite, not both", error.message)
        assertEquals("The server answered HTTP 502", AppSignInException.fromResponse(502, "<html>Bad gateway</html>", null).message)
    }

    @Test fun readyNamesWhatAnsweredAtTheAddress() {
        assertEquals(ServerCheck.FOUND, ServerCheck.of(200,
            """{"status":"ready","version":"1.0","capabilities":["web_app_v1","app_sign_in_v1"],"storage":{}}"""))
        assertEquals(ServerCheck.TOO_OLD, ServerCheck.of(200,
            """{"status":"ready","version":"0.9","capabilities":["web_app_v1"],"storage":{}}"""))
        assertEquals(ServerCheck.TOO_OLD, ServerCheck.of(200, """{"status":"ready","version":"0.1"}"""))
        assertEquals(ServerCheck.NOT_READY, ServerCheck.of(503, """{"detail":"Object store is unavailable"}"""))
        assertEquals(ServerCheck.NOT_FOUND, ServerCheck.of(200, "<html>Welcome</html>"))
        assertEquals(ServerCheck.NOT_FOUND, ServerCheck.of(200, """{"ok":true}"""))
        assertEquals(ServerCheck.NOT_FOUND, ServerCheck.of(404, """{"detail":"Not Found"}"""))
        assertEquals(ServerCheck.NOT_FOUND, ServerCheck.of(503, "Service Unavailable"))
    }

    @Test fun signOutPathEncodesTheDeviceId() {
        assertEquals("/v1/apps/devices/macos-1a2b3c4d5e6f7a8b/sign-out", AppSignIn.signOutPath("macos-1a2b3c4d5e6f7a8b"))
        assertEquals("/v1/apps/devices/a%2Fb%20c/sign-out", AppSignIn.signOutPath("a/b c"))
    }

    @Test fun deviceNamesAreTrimmedAndCut() {
        assertEquals("Alex's Pixel", AppSignIn.cleanDeviceName("  Alex's\u0007 Pixel \n"))
        assertEquals(64, AppSignIn.cleanDeviceName("x".repeat(80)).length)
        assertEquals("", AppSignIn.cleanDeviceName(null))
    }

    @Test fun aSignInIsKeptWhereTheTypedTokenIsKeptAndThenConnects() {
        val saved = mutableListOf<Pair<String, String>>()
        var connected = 0
        val result = SignInResult.parse(
            """{"username":"alex","devices":{"app":{"device_id":"android-1","token":"app-token"},
               "source_sync":{"device_id":"android-sync-1","token":"sync-token"}}}""",
        )
        keepSignIn({ url, token -> saved += url to token }, "https://thoughts.example.org", result) {
            assertEquals("stored before connecting", 1, saved.size)
            connected++
        }
        assertEquals(listOf("https://thoughts.example.org" to "app-token"), saved)
        assertEquals(1, connected)
    }

    @Test fun aStoreThatRefusesTheAddressDoesNotConnect() {
        var connected = false
        val result = SignInResult("alex", null, null, "android-1", "app-token")
        assertThrows(IllegalArgumentException::class.java) {
            keepSignIn({ _, _ -> throw IllegalArgumentException("Thoughts Test can only connect to the isolated test server") },
                "https://thoughts.example.org", result) { connected = true }
        }
        assertFalse(connected)
    }
}
