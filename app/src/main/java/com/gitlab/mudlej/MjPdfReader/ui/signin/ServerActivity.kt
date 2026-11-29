// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.signin

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.format.DateUtils
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.gitlab.mudlej.MjPdfReader.R
import com.gitlab.mudlej.MjPdfReader.core.ui.setupScreenChrome
import com.gitlab.mudlej.MjPdfReader.data.signin.AppDevice
import com.gitlab.mudlej.MjPdfReader.data.signin.AppSignInException
import com.gitlab.mudlej.MjPdfReader.data.signin.AppSignInServices
import com.gitlab.mudlej.MjPdfReader.data.signin.ServerCheck
import com.gitlab.mudlej.MjPdfReader.data.sync.ThoughtsServerConfig
import com.gitlab.mudlej.MjPdfReader.data.sync.ThoughtsServerSecretStore
import com.gitlab.mudlej.MjPdfReader.databinding.ActivityServerBinding
import com.gitlab.mudlej.MjPdfReader.databinding.ItemServerDeviceBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.IOException
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Settings › Thoughts server, once this phone has a token: the server's address, the devices
 * signed in to it (when the server has `app_sign_in_v1`) with Sign Out for each, and Sign Out of
 * This Phone. Without a token it hands over to [SignInActivity].
 */
class ServerActivity : AppCompatActivity() {
    private lateinit var binding: ActivityServerBinding
    private val api get() = AppSignInServices.api()
    private var loadJob: Job? = null

    /** This phone's entry of the device list, when the server lists it. */
    private var thisPhone: AppDevice? = null

    /** Whether the server lists devices (`app_sign_in_v1`); null until it answered. */
    private var listsDevices: Boolean? = null

    /** Whether the device list was loaded, so that [thisPhone] being null means "not listed". */
    private var devicesLoaded = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityServerBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setupScreenChrome()
        title = getString(R.string.server_title)
        binding.serverDevicesRetry.setOnClickListener { load() }
        binding.serverSignOutPhone.setOnClickListener { confirmSignOutOfThisPhone() }
        binding.serverUseToken.setOnClickListener {
            DeviceTokenDialog.show(this) {
                listsDevices = null
                load()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        load()
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    private fun config(): ThoughtsServerConfig? = runCatching { ThoughtsServerSecretStore(this).config() }.getOrNull()

    private fun load() {
        val config = config()
        if (config == null) {
            // Signed out here or elsewhere (or the token was removed): sign in again.
            startActivity(SignInActivity.intent(this))
            finish()
            return
        }
        binding.serverAddress.text = config.baseUrl
        loadJob?.cancel()
        loadJob = lifecycleScope.launch {
            if (listsDevices == null) {
                when (val check = withContext(Dispatchers.IO) { api.ready(config.baseUrl) }) {
                    ServerCheck.FOUND -> listsDevices = true
                    ServerCheck.TOO_OLD -> listsDevices = false
                    else -> {
                        // Offline or not ready: ask again with Try Again or when the screen returns.
                        binding.serverDevicesSection.visibility = View.VISIBLE
                        binding.serverDevicesList.removeAllViews()
                        devicesLoaded = false
                        thisPhone = null
                        showStatus(getString(R.string.server_devices_failed, getString(
                            if (check == ServerCheck.NOT_READY) R.string.sign_in_server_not_ready else R.string.sign_in_server_not_found,
                        )))
                        binding.serverDevicesRetry.visibility = View.VISIBLE
                        return@launch
                    }
                }
            }
            if (listsDevices != true) {
                // An older server signs nothing in or out: only the token on this phone can go.
                binding.serverDevicesSection.visibility = View.GONE
                return@launch
            }
            binding.serverDevicesSection.visibility = View.VISIBLE
            if (binding.serverDevicesList.childCount == 0) showStatus(getString(R.string.server_devices_loading))
            binding.serverDevicesRetry.visibility = View.GONE
            val loaded = withContext(Dispatchers.IO) { runCatching { api.devices(config) } }
            loaded.onSuccess(::showDevices).onFailure { error ->
                binding.serverDevicesList.removeAllViews()
                devicesLoaded = false
                thisPhone = null
                showStatus(getString(R.string.server_devices_failed, describe(error)))
                binding.serverDevicesRetry.visibility = View.VISIBLE
            }
        }
    }

    private fun showStatus(text: String?) {
        binding.serverDevicesStatus.text = text
        binding.serverDevicesStatus.visibility = if (text == null) View.GONE else View.VISIBLE
    }

    private fun showDevices(devices: List<AppDevice>) {
        devicesLoaded = true
        thisPhone = devices.firstOrNull(AppDevice::current)
        binding.serverDevicesList.removeAllViews()
        showStatus(if (devices.isEmpty()) getString(R.string.server_devices_none) else null)
        for (device in devices) {
            val row = ItemServerDeviceBinding.inflate(layoutInflater, binding.serverDevicesList, false)
            row.root.tag = "serverDevice:${device.deviceId}"
            row.serverDeviceName.text = device.name
            row.serverDeviceDetail.text = detail(this, device)
            row.serverDeviceThisPhone.visibility = if (device.current) View.VISIBLE else View.GONE
            // This phone signs out with the button below, which also removes its token here.
            row.serverDeviceSignOut.visibility = if (device.current) View.GONE else View.VISIBLE
            row.serverDeviceSignOut.contentDescription = getString(R.string.server_device_sign_out_title, device.name)
            row.serverDeviceSignOut.setOnClickListener { confirmSignOut(device) }
            binding.serverDevicesList.addView(row.root)
        }
    }

    private fun confirmSignOut(device: AppDevice) {
        MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.server_device_sign_out_title, device.name))
            .setMessage(R.string.server_device_sign_out_message)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.server_device_sign_out) { _, _ -> signOut(device) }
            .show()
    }

    private fun signOut(device: AppDevice) {
        val config = config() ?: return load()
        lifecycleScope.launch {
            val outcome = withContext(Dispatchers.IO) { runCatching { api.signOut(config, device.deviceId) } }
            outcome.exceptionOrNull()?.takeUnless { it is AppSignInException && it.status == 404 }?.let { error ->
                Toast.makeText(this@ServerActivity, getString(R.string.server_device_sign_out_failed, describe(error)),
                    Toast.LENGTH_LONG).show()
            }
            load()
        }
    }

    private fun confirmSignOutOfThisPhone() {
        val config = config() ?: return load()
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.server_sign_out_phone_title)
            .setMessage(getString(R.string.server_sign_out_phone_message, config.baseUrl))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.server_device_sign_out) { _, _ -> signOutOfThisPhone(config) }
            .show()
    }

    /**
     * Signs this phone out on the server (so its token stops working there too), then removes the
     * token here. A phone the server does not list (a token typed by hand) only removes its token.
     */
    private fun signOutOfThisPhone(config: ThoughtsServerConfig) {
        // An older server, or a token typed by hand that the server does not list: nothing to sign out there.
        if (listsDevices == false || (listsDevices == true && devicesLoaded && thisPhone == null)) {
            return forgetAndSignInAgain(config.baseUrl)
        }
        val device = thisPhone ?: return offerToForget(config.baseUrl, getString(R.string.sign_in_server_not_found))
        binding.serverSignOutPhone.isEnabled = false
        lifecycleScope.launch {
            val outcome = withContext(Dispatchers.IO) { runCatching { api.signOut(config, device.deviceId) } }
            binding.serverSignOutPhone.isEnabled = true
            val error = outcome.exceptionOrNull()
            // 404: not listed any more; 401: the token was already disabled.
            if (error == null || (error is AppSignInException && (error.status == 404 || error.status == 401))) {
                forgetAndSignInAgain(config.baseUrl)
                return@launch
            }
            offerToForget(config.baseUrl, describe(error))
        }
    }

    /** The server could not sign this phone out ([reason]): remove the token here only? */
    private fun offerToForget(address: String, reason: String) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.server_sign_out_phone_offline_title)
            .setMessage(getString(R.string.server_sign_out_phone_offline_message, reason))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.server_sign_out_phone_remove) { _, _ -> forgetAndSignInAgain(address) }
            .show()
    }

    /** Removes the token and shows Sign In, starting from the same [address]. */
    private fun forgetAndSignInAgain(address: String) {
        AppSignInServices.forget(this)
        Toast.makeText(this, R.string.server_signed_out, Toast.LENGTH_LONG).show()
        startActivity(SignInActivity.intent(this).putExtra(SignInActivity.EXTRA_SERVER, address))
        finish()
    }

    private fun describe(error: Throwable): String = when (error) {
        is AppSignInException -> error.message.orEmpty()
        is IOException -> getString(R.string.sign_in_unreachable, error.message ?: error.javaClass.simpleName)
        else -> error.message ?: error.javaClass.simpleName
    }

    companion object {
        fun intent(context: Context): Intent = Intent(context, ServerActivity::class.java)

        /**
         * The screen for Settings › Thoughts server: the server and its devices once a token is
         * kept, else Sign In.
         */
        fun openFromSettings(context: Context) {
            val signedIn = runCatching { ThoughtsServerSecretStore(context).config() }.getOrNull() != null
            context.startActivity(if (signedIn) intent(context) else SignInActivity.intent(context))
        }

        /** "Android · Last seen 5 minutes ago". */
        fun detail(context: Context, device: AppDevice): String {
            val platform = when (device.platform) {
                "android" -> context.getString(R.string.server_platform_android)
                "ios" -> context.getString(R.string.server_platform_ios)
                "macos" -> context.getString(R.string.server_platform_macos)
                "windows" -> context.getString(R.string.server_platform_windows)
                "linux" -> context.getString(R.string.server_platform_linux)
                "web" -> context.getString(R.string.server_platform_web)
                else -> device.platform
            }
            val seen = relative(device.lastSeenAt)?.let { context.getString(R.string.server_device_last_seen, it) }
                ?: relative(device.createdAt)?.let { context.getString(R.string.server_device_signed_in, it) }
            return listOfNotNull(platform.takeIf(String::isNotBlank), seen).joinToString(" · ")
        }

        private fun relative(timestamp: String?): String? {
            val millis = timestamp?.let(::epochMillis) ?: return null
            val now = System.currentTimeMillis()
            return DateUtils.getRelativeTimeSpanString(millis.coerceAtMost(now), now, DateUtils.MINUTE_IN_MILLIS).toString()
        }

        /** An ISO-8601 time with `Z`, an offset, or none (UTC). */
        private fun epochMillis(timestamp: String): Long? = runCatching { Instant.parse(timestamp) }
            .recoverCatching { OffsetDateTime.parse(timestamp).toInstant() }
            .recoverCatching { LocalDateTime.parse(timestamp).toInstant(ZoneOffset.UTC) }
            .getOrNull()?.toEpochMilli()
    }
}
