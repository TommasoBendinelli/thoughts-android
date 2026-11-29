// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.signin

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Toast
import androidx.annotation.VisibleForTesting
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import com.gitlab.mudlej.MjPdfReader.BuildConfig
import com.gitlab.mudlej.MjPdfReader.R
import com.gitlab.mudlej.MjPdfReader.core.ui.setupScreenChrome
import com.gitlab.mudlej.MjPdfReader.data.signin.AppSignIn
import com.gitlab.mudlej.MjPdfReader.data.signin.AppSignInException
import com.gitlab.mudlej.MjPdfReader.data.signin.AppSignInServices
import com.gitlab.mudlej.MjPdfReader.data.signin.ConnectLink
import com.gitlab.mudlej.MjPdfReader.data.signin.ServerAddressInput
import com.gitlab.mudlej.MjPdfReader.data.signin.ServerCheck
import com.gitlab.mudlej.MjPdfReader.data.signin.AccessRequest
import com.gitlab.mudlej.MjPdfReader.data.signin.ReadyAnswer
import com.gitlab.mudlej.MjPdfReader.data.signin.SignInForm
import com.gitlab.mudlej.MjPdfReader.data.signin.SignInProblem
import com.gitlab.mudlej.MjPdfReader.data.sync.ThoughtsServerAddress
import com.gitlab.mudlej.MjPdfReader.data.sync.ThoughtsServerSecretStore
import com.gitlab.mudlej.MjPdfReader.databinding.ActivitySignInBinding
import com.google.android.material.textfield.TextInputLayout
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Sign In: the server address (checked as it is typed), username, password and this phone's name.
 * With an invite (a `thoughts://connect` link) the person chooses a password instead, typed twice.
 * A link only fills the fields in: nothing is sent before Sign In is pressed, and the server's
 * address is shown. The token the server gives is kept where a typed device token is kept.
 */
class SignInActivity : AppCompatActivity() {
    private lateinit var binding: ActivitySignInBinding
    private val api get() = AppSignInServices.api()

    /** The open link's invite; it stays in the intent, never in saved state. */
    private var invite: String? = null
    private var fromLink = false
    private var checkJob: Job? = null
    private var signInJob: Job? = null

    /** The last answer of `GET /v1/ready`, for the address it was asked for. */
    private var lastCheck: Pair<String, ReadyAnswer>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySignInBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setupScreenChrome()
        title = getString(R.string.sign_in_title)
        binding.signInServerLayout.placeholderText = ThoughtsServerAddress.EXAMPLE_BASE_URL
        binding.signInServerInput.doAfterTextChanged { scheduleCheck() }
        binding.signInUsernameInput.doAfterTextChanged { binding.signInUsernameLayout.error = null }
        binding.signInPasswordInput.doAfterTextChanged { binding.signInPasswordLayout.error = null }
        binding.signInNewPasswordInput.doAfterTextChanged { binding.signInNewPasswordLayout.error = null }
        binding.signInPasswordAgainInput.doAfterTextChanged { binding.signInPasswordAgainLayout.error = null }
        binding.signInDeviceNameInput.doAfterTextChanged { binding.signInDeviceNameLayout.error = null }
        binding.signInDeviceNameInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) { signIn(); true } else false
        }
        binding.signInButton.setOnClickListener { signIn() }
        binding.signInAccess.setOnClickListener { requestAccess() }
        binding.signInUseToken.setOnClickListener {
            DeviceTokenDialog.show(this) { if (ThoughtsServerSecretStore(this).config() != null) finish() }
        }
        applyIntent(intent, fillFields = savedInstanceState == null)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        signInJob?.cancel()
        setBusy(false)
        applyIntent(intent, fillFields = true)
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    private fun applyIntent(intent: Intent, fillFields: Boolean) {
        val linkText = intent.dataString
        val link = ConnectLink.parse(linkText)
        fromLink = linkText != null
        invite = link?.invite
        showInviteFields(invite != null)
        binding.signInLinkNotice.visibility = if (fromLink) View.VISIBLE else View.GONE
        if (linkText != null && link == null) {
            binding.signInLinkNoticeText.setText(R.string.sign_in_link_not_valid)
            binding.signInLinkServer.visibility = View.GONE
        } else if (link != null) {
            binding.signInLinkNoticeText.setText(R.string.sign_in_from_link)
            binding.signInLinkServer.visibility = View.VISIBLE
            binding.signInLinkServer.text = link.server
        }
        if (fillFields) {
            binding.signInServerInput.setText(
                link?.server ?: intent.getStringExtra(EXTRA_SERVER) ?: defaultAddress(ThoughtsServerSecretStore(this).baseUrl()),
            )
            binding.signInUsernameInput.setText(link?.username.orEmpty())
            binding.signInPasswordInput.setText("")
            binding.signInNewPasswordInput.setText("")
            binding.signInPasswordAgainInput.setText("")
            if (binding.signInDeviceNameInput.text.isNullOrEmpty()) binding.signInDeviceNameInput.setText(defaultDeviceName(this))
            showError(null)
        }
        scheduleCheck(immediate = true)
    }

    private fun showInviteFields(withInvite: Boolean) {
        binding.signInIntro.setText(if (withInvite) R.string.sign_in_intro_invite else R.string.sign_in_intro)
        binding.signInPasswordLayout.visibility = if (withInvite) View.GONE else View.VISIBLE
        binding.signInNewPasswordLayout.visibility = if (withInvite) View.VISIBLE else View.GONE
        binding.signInPasswordAgainLayout.visibility = if (withInvite) View.VISIBLE else View.GONE
    }

    private fun serverText(): String = binding.signInServerInput.text?.toString().orEmpty()

    /** Asks `GET /v1/ready` once the address has not changed for a moment. */
    private fun scheduleCheck(immediate: Boolean = false) {
        checkJob?.cancel()
        val typed = serverText()
        val candidate = ServerAddressInput.candidate(typed)
        if (candidate == null) {
            showCheck(if (typed.isBlank()) null else CheckDisplay.INVALID)
            showAccess(null)
            return
        }
        lastCheck?.takeIf { it.first == candidate }?.let { showCheck(CheckDisplay.of(it.second.check)); showAccess(it.second); return }
        showCheck(CheckDisplay.CHECKING)
        showAccess(null)
        checkJob = lifecycleScope.launch {
            if (!immediate) delay(CHECK_DELAY_MS)
            val result = withContext(Dispatchers.IO) { api.readyAnswer(candidate) }
            lastCheck = candidate to result
            if (ServerAddressInput.candidate(serverText()) == candidate) {
                showCheck(CheckDisplay.of(result.check))
                showAccess(result)
            }
        }
    }

    /**
     * No account (protocol/app-sign-in.md 5): "Request access" when the server names whom to ask,
     * else whom to ask. Not with an invite (a login already) or before a server answered.
     */
    private fun showAccess(answer: ReadyAnswer?) {
        val view = binding.signInAccess
        if (answer?.check != ServerCheck.FOUND || invite != null) {
            view.visibility = View.GONE
            return
        }
        view.visibility = View.VISIBLE
        val contact = answer.accessContact
        view.text = if (contact != null) getText(R.string.sign_in_access_request) else getString(R.string.sign_in_access_ask)
        view.isClickable = contact != null
        view.isFocusable = contact != null
        view.contentDescription = contact?.let { getString(R.string.sign_in_access_request_description, it) }
    }

    /** Opens the email app with the request to the server's access contact; the person sends it. */
    private fun requestAccess() {
        val (address, answer) = lastCheck ?: return
        val contact = answer.accessContact ?: return
        if (ServerAddressInput.candidate(serverText()) != address) return
        val username = binding.signInUsernameInput.text?.toString().orEmpty()
        val intent = Intent(Intent.ACTION_SENDTO, android.net.Uri.parse(AccessRequest.mailto(contact, address, username)))
            .putExtra(Intent.EXTRA_EMAIL, arrayOf(contact))
            .putExtra(Intent.EXTRA_SUBJECT, AccessRequest.SUBJECT)
            .putExtra(Intent.EXTRA_TEXT, AccessRequest.body(address, username))
        try {
            startActivity(intent)
        } catch (error: android.content.ActivityNotFoundException) {
            Toast.makeText(this, getString(R.string.sign_in_access_no_mail_app, contact), Toast.LENGTH_LONG).show()
        }
    }

    private enum class CheckDisplay(val text: Int, val problem: Boolean) {
        CHECKING(R.string.sign_in_server_checking, false),
        INVALID(R.string.sign_in_server_invalid, true),
        FOUND(R.string.sign_in_server_found, false),
        NOT_FOUND(R.string.sign_in_server_not_found, true),
        TOO_OLD(R.string.sign_in_server_too_old, true),
        NOT_READY(R.string.sign_in_server_not_ready, true);

        companion object {
            fun of(check: ServerCheck) = when (check) {
                ServerCheck.FOUND -> FOUND
                ServerCheck.NOT_FOUND -> NOT_FOUND
                ServerCheck.TOO_OLD -> TOO_OLD
                ServerCheck.NOT_READY -> NOT_READY
            }
        }
    }

    private fun showCheck(display: CheckDisplay?) {
        val layout = binding.signInServerLayout
        if (display == null) {
            layout.error = null
            layout.helperText = null
            return
        }
        if (display.problem) {
            layout.helperText = null
            layout.error = getString(display.text)
        } else {
            layout.error = null
            layout.helperText = getString(display.text)
        }
    }

    private fun form() = SignInForm(
        server = serverText(),
        username = binding.signInUsernameInput.text?.toString().orEmpty(),
        password = binding.signInPasswordInput.text?.toString().orEmpty(),
        invite = invite,
        newPassword = binding.signInNewPasswordInput.text?.toString().orEmpty(),
        newPasswordAgain = binding.signInPasswordAgainInput.text?.toString().orEmpty(),
        deviceName = binding.signInDeviceNameInput.text?.toString().orEmpty(),
    )

    private fun signIn() {
        if (signInJob?.isActive == true) return
        val form = form()
        val problems = form.problems()
        showProblems(problems)
        val address = form.serverAddress
        if (problems.isNotEmpty() || address == null) return
        val request = form.request()
        showError(null)
        setBusy(true)
        signInJob = lifecycleScope.launch {
            try {
                // The password goes only to a Thoughts server that signs apps in.
                val check = lastCheck?.takeIf { it.first == address && it.second.check == ServerCheck.FOUND }?.second?.check
                    ?: withContext(Dispatchers.IO) { api.readyAnswer(address) }.also { lastCheck = address to it }.check
                if (check != ServerCheck.FOUND) {
                    showCheck(CheckDisplay.of(check))
                    return@launch
                }
                val result = withContext(Dispatchers.IO) { api.signIn(address, request) }
                // The store can refuse the address (Thoughts Test keeps to its own server) or fail
                // to encrypt the token: then nothing was saved.
                runCatching { AppSignInServices.keep(this@SignInActivity, address, result) }.exceptionOrNull()?.let {
                    showError(it.message ?: it.javaClass.simpleName)
                    return@launch
                }
                Toast.makeText(this@SignInActivity, getString(R.string.sign_in_done, result.username.ifEmpty { request.username }),
                    Toast.LENGTH_LONG).show()
                finishSignedIn()
            } catch (error: AppSignInException) {
                showError(error.message)
            } catch (error: IOException) {
                showError(getString(R.string.sign_in_unreachable, error.message ?: error.javaClass.simpleName))
            } finally {
                setBusy(false)
            }
        }
    }

    private fun finishSignedIn() {
        // Opened from a link in the browser, with nothing of the app beneath: go on to the Library.
        if (fromLink && isTaskRoot) AppSignInServices.openLibrary(this)
        setResult(RESULT_OK)
        finish()
    }

    private fun showProblems(problems: Set<SignInProblem>) {
        fun TextInputLayout.problem(text: Int?) {
            error = text?.let(::getString)
        }
        if (SignInProblem.SERVER in problems) showCheck(CheckDisplay.INVALID)
        binding.signInUsernameLayout.problem(R.string.sign_in_need_username.takeIf { SignInProblem.USERNAME in problems })
        binding.signInPasswordLayout.problem(R.string.sign_in_need_password.takeIf { SignInProblem.PASSWORD in problems })
        binding.signInNewPasswordLayout.problem(
            when {
                SignInProblem.NEW_PASSWORD_TOO_SHORT in problems -> R.string.sign_in_password_too_short
                SignInProblem.NEW_PASSWORD_TOO_LONG in problems -> R.string.sign_in_password_too_long
                else -> null
            },
        )
        binding.signInPasswordAgainLayout.problem(R.string.sign_in_passwords_differ.takeIf { SignInProblem.PASSWORDS_DIFFER in problems })
        binding.signInDeviceNameLayout.problem(R.string.sign_in_need_device_name.takeIf { SignInProblem.DEVICE_NAME in problems })
    }

    private fun showError(message: String?) {
        binding.signInError.text = message
        binding.signInError.visibility = if (message.isNullOrBlank()) View.GONE else View.VISIBLE
    }

    private fun setBusy(busy: Boolean) {
        binding.signInButton.isEnabled = !busy
        binding.signInButton.setText(if (busy) R.string.sign_in_button_busy else R.string.sign_in_button)
        binding.signInProgress.visibility = if (busy) View.VISIBLE else View.GONE
        binding.signInUseToken.isEnabled = !busy
    }

    companion object {
        /** An address to start with instead of the saved one. */
        const val EXTRA_SERVER = "server"
        private const val CHECK_DELAY_MS = 600L

        fun intent(context: Context): Intent = Intent(context, SignInActivity::class.java)

        /** The address the screen starts with: the saved one; Thoughts Test only knows its own server. */
        @VisibleForTesting
        fun defaultAddress(saved: String?): String =
            saved?.takeIf(String::isNotBlank) ?: if (BuildConfig.IS_TEST_ENVIRONMENT) BuildConfig.TEST_SERVER_URL else ""

        /** The phone's own name (Settings › About phone › Device name), else its model. */
        fun defaultDeviceName(context: Context): String {
            val named = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N_MR1) {
                runCatching { Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME) }.getOrNull()
            } else {
                null
            }
            return AppSignIn.cleanDeviceName(named).ifEmpty { AppSignIn.cleanDeviceName(Build.MODEL) }
        }
    }
}
