// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.signin

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.view.View
import android.view.inspector.WindowInspector
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import androidx.preference.Preference
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.gitlab.mudlej.MjPdfReader.BuildConfig
import com.gitlab.mudlej.MjPdfReader.R
import com.gitlab.mudlej.MjPdfReader.data.signin.AppDevice
import com.gitlab.mudlej.MjPdfReader.data.signin.AppSignInApi
import com.gitlab.mudlej.MjPdfReader.data.signin.AppSignInException
import com.gitlab.mudlej.MjPdfReader.data.signin.AppSignInServices
import com.gitlab.mudlej.MjPdfReader.data.signin.ServerCheck
import com.gitlab.mudlej.MjPdfReader.data.signin.SignInRequest
import com.gitlab.mudlej.MjPdfReader.data.signin.SignInResult
import com.gitlab.mudlej.MjPdfReader.data.sync.ThoughtsServerConfig
import com.gitlab.mudlej.MjPdfReader.data.sync.ThoughtsServerSecretStore
import com.gitlab.mudlej.MjPdfReader.testing.TestRunIdentity
import com.gitlab.mudlej.MjPdfReader.ui.settings.SettingsActivity
import com.gitlab.mudlej.MjPdfReader.ui.settings.SettingsFragment
import com.gitlab.mudlej.MjPdfReader.ui.settings.SettingsPage
import com.gitlab.mudlej.MjPdfReader.ui.settings.SettingsPreferenceFactory
import com.google.android.material.textfield.TextInputLayout
import com.google.gson.JsonParser
import java.net.URLEncoder
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/**
 * Sign In, the invite link and the server's devices against a fake server
 * ([AppSignInServices.apiOverride]): nothing leaves the emulator, no Sync starts. The token is
 * kept in the sandbox's own secret store, which allows only Thoughts Test's server address.
 */
class SignInInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context get() = instrumentation.targetContext
    private val store by lazy { ThoughtsServerSecretStore(context) }
    private val server = BuildConfig.TEST_SERVER_URL
    private val token by lazy { "test-token-${TestRunIdentity.id}" }

    private class FakeApi : AppSignInApi {
        val readyAsked = CopyOnWriteArrayList<String>()
        val signIns = CopyOnWriteArrayList<Pair<String, SignInRequest>>()
        val signOuts = CopyOnWriteArrayList<String>()
        @Volatile var check: (String) -> ServerCheck = { ServerCheck.FOUND }
        @Volatile var answer: (SignInRequest) -> SignInResult = { error("no sign-in expected") }
        @Volatile var devices: List<AppDevice> = emptyList()

        override fun ready(baseUrl: String): ServerCheck = check(baseUrl).also { readyAsked += baseUrl }
        override fun signIn(baseUrl: String, request: SignInRequest): SignInResult {
            signIns += baseUrl to request
            return answer(request)
        }
        override fun devices(config: ThoughtsServerConfig): List<AppDevice> = devices
        override fun signOut(config: ThoughtsServerConfig, deviceId: String) {
            signOuts += deviceId
            devices = devices.filterNot { it.deviceId == deviceId }
        }
    }

    private val api = FakeApi()
    private val serverChanges = CopyOnWriteArrayList<Boolean>()
    private val libraryOpened = CopyOnWriteArrayList<Unit>()

    @Before fun setUp() {
        check(context.packageName == "org.tbend.thoughts.sandbox" && BuildConfig.IS_TEST_ENVIRONMENT)
        store.clear()
        AppSignInServices.apiOverride = api
        AppSignInServices.serverChangedOverride = { _, connected -> serverChanges += connected }
        AppSignInServices.openLibraryOverride = { libraryOpened += Unit }
    }

    @After fun tearDown() {
        AppSignInServices.apiOverride = null
        AppSignInServices.serverChangedOverride = null
        AppSignInServices.openLibraryOverride = null
        store.clear()
    }

    @Test fun anInviteLinkFillsInTheScreenAndSignsInOnlyWhenSignInIsPressed() {
        api.answer = { SignInResult("alex", "library", "Library", "android-0123456789abcdef", token) }
        val link = "thoughts://connect?server=${URLEncoder.encode(server, "UTF-8")}&username=alex&invite=invite-${TestRunIdentity.id}"
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(link)).setClass(context, SignInActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ActivityScenario.launch<SignInActivity>(intent).use { scenario ->
            awaitOn(scenario, "the server check") { it.layout(R.id.signInServerLayout).helperText?.toString() == "Thoughts server found" }
            scenario.onActivity { activity ->
                assertEquals(server, activity.text(R.id.signInServerInput))
                assertEquals("alex", activity.text(R.id.signInUsernameInput))
                assertTrue(activity.text(R.id.signInDeviceNameInput).isNotBlank())
                // The address the link names is shown above the fields.
                assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.signInLinkNotice).visibility)
                assertEquals(server, activity.findViewById<TextView>(R.id.signInLinkServer).text.toString())
                // Choose a password, twice; no password field.
                assertEquals(View.GONE, activity.findViewById<View>(R.id.signInPasswordLayout).visibility)
                assertEquals("Choose a password", activity.layout(R.id.signInNewPasswordLayout).hint?.toString())
                assertEquals("Again", activity.layout(R.id.signInPasswordAgainLayout).hint?.toString())
            }
            instrumentation.waitForIdleSync()
            assertTrue("the link signs nothing in by itself", api.signIns.isEmpty())
            assertNull(store.config())

            scenario.onActivity { activity ->
                activity.findViewById<EditText>(R.id.signInNewPasswordInput).setText("too short")
                activity.findViewById<EditText>(R.id.signInPasswordAgainInput).setText("too short")
                activity.findViewById<Button>(R.id.signInButton).performClick()
                assertEquals("At least 10 characters", activity.layout(R.id.signInNewPasswordLayout).error?.toString())
            }
            scenario.onActivity { activity ->
                activity.findViewById<EditText>(R.id.signInNewPasswordInput).setText("a long new password")
                activity.findViewById<EditText>(R.id.signInPasswordAgainInput).setText("a long new passw0rd")
                activity.findViewById<Button>(R.id.signInButton).performClick()
                assertNull(activity.layout(R.id.signInNewPasswordLayout).error)
                assertEquals("The two passwords differ", activity.layout(R.id.signInPasswordAgainLayout).error?.toString())
            }
            instrumentation.waitForIdleSync()
            assertTrue(api.signIns.isEmpty())

            scenario.onActivity { activity ->
                activity.findViewById<EditText>(R.id.signInPasswordAgainInput).setText("a long new password")
                activity.findViewById<EditText>(R.id.signInDeviceNameInput).setText("Alex's test phone")
                activity.findViewById<Button>(R.id.signInButton).performClick()
            }
            await("the token is kept") { store.config() != null }
        }
        val (address, request) = api.signIns.single()
        assertEquals(server, address)
        val body = JsonParser.parseString(request.toJson()).asJsonObject
        assertEquals("alex", body.get("username").asString)
        assertEquals("invite-${TestRunIdentity.id}", body.get("invite").asString)
        assertEquals("a long new password", body.get("new_password").asString)
        assertFalse(body.has("password"))
        assertEquals("Alex's test phone", body.get("device_name").asString)
        assertEquals("android", body.get("platform").asString)
        assertEquals(ThoughtsServerConfig(server, token), store.config())
        assertEquals(listOf(true), serverChanges)
    }

    @Test fun aWrongPasswordShowsTheServersDetailAndKeepsNothing() {
        api.answer = { throw AppSignInException(401, "Wrong username or password") }
        ActivityScenario.launch<SignInActivity>(SignInActivity.intent(context).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use { scenario ->
            awaitOn(scenario, "the server check") { it.layout(R.id.signInServerLayout).helperText?.toString() == "Thoughts server found" }
            scenario.onActivity { activity ->
                // Thoughts Test starts with its own server; no link, so no notice.
                assertEquals(server, activity.text(R.id.signInServerInput))
                assertEquals(View.GONE, activity.findViewById<View>(R.id.signInLinkNotice).visibility)
                assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.signInPasswordLayout).visibility)
                assertEquals(View.GONE, activity.findViewById<View>(R.id.signInNewPasswordLayout).visibility)
                // Empty fields are named before anything is sent.
                activity.findViewById<Button>(R.id.signInButton).performClick()
                assertEquals("Enter your username", activity.layout(R.id.signInUsernameLayout).error?.toString())
                assertEquals("Enter your password", activity.layout(R.id.signInPasswordLayout).error?.toString())
                activity.findViewById<EditText>(R.id.signInUsernameInput).setText("alex")
                activity.findViewById<EditText>(R.id.signInPasswordInput).setText("not the password")
                activity.findViewById<Button>(R.id.signInButton).performClick()
            }
            awaitOn(scenario, "the server's detail") { it.text(R.id.signInError) == "Wrong username or password" }
            assertEquals(1, api.signIns.size)
            assertNull(store.config())
            assertTrue(serverChanges.isEmpty())

            // Too many tries: the detail and the wait.
            api.answer = { throw AppSignInException(429, "Too many failed authentication attempts", 900) }
            scenario.onActivity { it.findViewById<Button>(R.id.signInButton).performClick() }
            awaitOn(scenario, "the wait") {
                it.text(R.id.signInError) == "Too many failed authentication attempts. Try again in 15 minutes."
            }

            // An older server: the check says so and the password is not sent there.
            api.check = { if (it == server) ServerCheck.FOUND else ServerCheck.TOO_OLD }
            scenario.onActivity { it.findViewById<EditText>(R.id.signInServerInput).setText("thoughts.example.org") }
            awaitOn(scenario, "the too-old message") {
                it.layout(R.id.signInServerLayout).error?.toString() == "This server is too old for signing in; ask for a device token"
            }
            val before = api.signIns.size
            scenario.onActivity { it.findViewById<Button>(R.id.signInButton).performClick() }
            instrumentation.waitForIdleSync()
            SystemClock.sleep(300)
            assertEquals(before, api.signIns.size)
            assertTrue("https:// is put in front", "https://thoughts.example.org" in api.readyAsked)

            api.check = { ServerCheck.NOT_FOUND }
            scenario.onActivity { it.findViewById<EditText>(R.id.signInServerInput).setText("nothing.example.org") }
            awaitOn(scenario, "the not-found message") {
                it.layout(R.id.signInServerLayout).error?.toString() == "No Thoughts server at this address"
            }
            scenario.onActivity { it.findViewById<EditText>(R.id.signInServerInput).setText("http://thoughts.example.org") }
            awaitOn(scenario, "the https message") {
                it.layout(R.id.signInServerLayout).error?.toString() == "Enter the server’s https:// address"
            }
        }
        assertNull(store.config())
    }

    @Test fun aPasswordSignInKeepsTheTokenAndConnectsAtOnce() {
        api.answer = { SignInResult("alex", null, null, "android-0123456789abcdef", token) }
        ActivityScenario.launch<SignInActivity>(SignInActivity.intent(context).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use { scenario ->
            awaitOn(scenario, "the server check") { it.layout(R.id.signInServerLayout).helperText?.toString() == "Thoughts server found" }
            scenario.onActivity { activity ->
                activity.findViewById<EditText>(R.id.signInUsernameInput).setText("alex")
                activity.findViewById<EditText>(R.id.signInPasswordInput).setText("the right password")
                activity.findViewById<Button>(R.id.signInButton).performClick()
            }
            await("the token is kept") { store.config() != null }
        }
        assertEquals(ThoughtsServerConfig(server, token), store.config())
        assertEquals("the right password", JsonParser.parseString(api.signIns.single().second.toJson()).asJsonObject.get("password").asString)
        assertEquals(listOf(true), serverChanges)
        assertTrue("opened from Settings, not from a link: back to where it was", libraryOpened.isEmpty())
    }

    @Test fun theServerScreenListsDevicesAndSignsThemOut() {
        store.set(server, token)
        api.devices = listOf(
            AppDevice("android-0123456789abcdef", "Alex's test phone", "android", "app", "alex",
                "2026-11-18T10:00:00Z", "2026-11-18T10:05:00Z", null, current = true),
            AppDevice("macos-fedcba9876543210", "Alex's MacBook", "macos", "app", "alex",
                "2026-11-17T09:00:00Z", null, null, current = false),
        )
        val signInMonitor = instrumentation.addMonitor(SignInActivity::class.java.name, null, false)
        try {
            ActivityScenario.launch<ServerActivity>(ServerActivity.intent(context).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use { scenario ->
                awaitOn(scenario, "two devices") { it.findViewById<android.view.ViewGroup>(R.id.serverDevicesList).childCount == 2 }
                scenario.onActivity { activity ->
                    assertEquals(server, activity.findViewById<TextView>(R.id.serverAddress).text.toString())
                    val phone = activity.row("android-0123456789abcdef")
                    assertEquals("Alex's test phone", phone.findViewById<TextView>(R.id.serverDeviceName).text.toString())
                    assertEquals(View.VISIBLE, phone.findViewById<View>(R.id.serverDeviceThisPhone).visibility)
                    assertEquals(View.GONE, phone.findViewById<View>(R.id.serverDeviceSignOut).visibility)
                    assertTrue(phone.findViewById<TextView>(R.id.serverDeviceDetail).text.startsWith("Android · Last seen"))
                    val mac = activity.row("macos-fedcba9876543210")
                    assertEquals(View.GONE, mac.findViewById<View>(R.id.serverDeviceThisPhone).visibility)
                    assertTrue(mac.findViewById<TextView>(R.id.serverDeviceDetail).text.startsWith("macOS · Signed in"))
                    mac.findViewById<View>(R.id.serverDeviceSignOut).performClick()
                }
                confirmDialog("Sign out Alex's MacBook?")
                await("the Mac is signed out") { api.signOuts == listOf("macos-fedcba9876543210") }
                awaitOn(scenario, "one device left") { it.findViewById<android.view.ViewGroup>(R.id.serverDevicesList).childCount == 1 }
                assertNotNull("signing another device out keeps this phone's token", store.config())

                scenario.onActivity { it.findViewById<View>(R.id.serverSignOutPhone).performClick() }
                confirmDialog("Sign out of this phone?")
                await("this phone is signed out on the server and here") {
                    api.signOuts.contains("android-0123456789abcdef") && store.config() == null
                }
                val signIn = instrumentation.waitForMonitorWithTimeout(signInMonitor, 10_000)
                assertNotNull("Sign In is shown", signIn)
                signIn?.finish()
            }
        } finally {
            instrumentation.removeMonitor(signInMonitor)
        }
        assertEquals(listOf(false), serverChanges)
    }

    @Test fun anOlderServerShowsNoDevicesAndSignsOutOnlyHere() {
        store.set(server, token)
        api.check = { ServerCheck.TOO_OLD }
        val signInMonitor = instrumentation.addMonitor(SignInActivity::class.java.name, null, false)
        try {
            ActivityScenario.launch<ServerActivity>(ServerActivity.intent(context).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use { scenario ->
                await("the server was asked") { api.readyAsked.isNotEmpty() }
                instrumentation.waitForIdleSync()
                scenario.onActivity { activity ->
                    assertEquals(View.GONE, activity.findViewById<View>(R.id.serverDevicesSection).visibility)
                    activity.findViewById<View>(R.id.serverSignOutPhone).performClick()
                }
                confirmDialog("Sign out of this phone?")
                await("the token is removed") { store.config() == null }
                instrumentation.waitForMonitorWithTimeout(signInMonitor, 10_000)?.finish()
            }
        } finally {
            instrumentation.removeMonitor(signInMonitor)
        }
        assertTrue(api.signOuts.isEmpty())
    }

    @Test fun settingsOpensSignInWithoutATokenAndTheServerWithOne() {
        val intent = Intent(context, SettingsActivity::class.java)
            .putExtra(SettingsActivity.EXTRA_PAGE, SettingsPage.SYNCHRONIZATION.name)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ActivityScenario.launch<SettingsActivity>(intent).use { scenario ->
            fun preference(activity: SettingsActivity): Preference? =
                (activity.supportFragmentManager.findFragmentById(R.id.fragment_container_view) as? SettingsFragment)
                    ?.findPreference(SettingsPreferenceFactory.THOUGHTS_SERVER_KEY)
            awaitOn(scenario, "the server entry") { preference(it) != null }
            scenario.onActivity { assertEquals("Not signed in · server updates are unavailable", preference(it)!!.summary.toString()) }

            val signIn = instrumentation.addMonitor(SignInActivity::class.java.name, null, false)
            scenario.onActivity { preference(it)!!.performClick() }
            val opened = instrumentation.waitForMonitorWithTimeout(signIn, 10_000)
            instrumentation.removeMonitor(signIn)
            assertNotNull("no token: Sign In", opened)
            opened!!.finish()

            store.set(server, token)
            val serverScreen = instrumentation.addMonitor(ServerActivity::class.java.name, null, false)
            scenario.onActivity { preference(it)!!.performClick() }
            val shown = instrumentation.waitForMonitorWithTimeout(serverScreen, 10_000)
            instrumentation.removeMonitor(serverScreen)
            assertNotNull("a token: the server and its devices", shown)
            shown!!.finish()
        }
    }

    @Test fun onlyConnectLinksOpenSignIn() {
        val pm = context.packageManager
        fun handlers(link: String) = pm.queryIntentActivities(
            Intent(Intent.ACTION_VIEW, Uri.parse(link)).addCategory(Intent.CATEGORY_BROWSABLE).setPackage(context.packageName), 0,
        ).map { it.activityInfo.name }
        assertEquals(listOf(SignInActivity::class.java.name),
            handlers("thoughts://connect?server=https%3A%2F%2Fthoughts.example.org&username=alex&invite=code"))
        assertFalse(SignInActivity::class.java.name in handlers("thoughts://open/document/x"))
        assertFalse(SignInActivity::class.java.name in handlers("https://connect/?server=https%3A%2F%2Fthoughts.example.org"))
    }

    // ------------------------------------------------------------------ helpers

    private fun Activity.layout(id: Int): TextInputLayout = findViewById(id)
    private fun Activity.text(id: Int): String = findViewById<TextView>(id).text?.toString().orEmpty()
    private fun Activity.row(deviceId: String): View =
        checkNotNull(findViewById<View>(R.id.serverDevicesList).findViewWithTag("serverDevice:$deviceId")) { "no row for $deviceId" }

    /** Presses the positive button of the dialog titled [title]. */
    private fun confirmDialog(title: String) {
        var root: View? = null
        await("the dialog \"$title\"") {
            instrumentation.runOnMainSync {
                root = WindowInspector.getGlobalWindowViews().asReversed().firstOrNull { view ->
                    view.isShown && view.findViewById<View>(android.R.id.button1) != null && showsText(view, title)
                }
            }
            root != null
        }
        instrumentation.runOnMainSync { root!!.findViewById<View>(android.R.id.button1).performClick() }
        instrumentation.waitForIdleSync()
    }

    private fun <A : Activity> awaitOn(scenario: ActivityScenario<A>, what: String, condition: (A) -> Boolean) {
        await(what) {
            var met = false
            scenario.onActivity { met = condition(it) }
            met
        }
    }

    private fun await(what: String, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 15_000
        while (SystemClock.uptimeMillis() < deadline) {
            instrumentation.waitForIdleSync()
            if (condition()) return
            SystemClock.sleep(50)
        }
        fail("Timed out waiting for $what")
    }

    private fun showsText(view: View, text: String): Boolean = when (view) {
        is TextView -> view.text?.toString() == text
        is android.view.ViewGroup -> (0 until view.childCount).any { showsText(view.getChildAt(it), text) }
        else -> false
    }
}
