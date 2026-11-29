// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.signin

import android.text.InputType
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.gitlab.mudlej.MjPdfReader.R
import com.gitlab.mudlej.MjPdfReader.data.signin.AppSignInServices
import com.gitlab.mudlej.MjPdfReader.data.sync.ThoughtsServerAddress
import com.gitlab.mudlej.MjPdfReader.data.sync.ThoughtsServerSecretStore
import com.gitlab.mudlej.MjPdfReader.data.sync.TokenConnections
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.tbend.thoughts.sdk.SyncClient
import kotlin.math.roundToInt

/**
 * "Use a device token instead": the server address and a device token made on the server
 * (`thoughts-admin create-device`), typed by hand. This was the only way to connect before
 * signing in with a username and password; it stays for servers without `app_sign_in_v1`.
 */
object DeviceTokenDialog {
    /** [onChanged] runs after a token was saved, moved or removed, to show the new state. */
    fun show(activity: AppCompatActivity, onChanged: () -> Unit) {
        val secretStore = ThoughtsServerSecretStore(activity)
        val configured = secretStore.config()
        val serverInput = TextInputEditText(activity).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            // A new install starts blank: each person runs their own Thoughts server. An address
            // saved without its token (it was changed to another server) is shown again.
            setText(ThoughtsServerAddress.dialogPrefill(configured?.baseUrl ?: secretStore.baseUrl()))
            setSingleLine(true)
        }
        val tokenInput = TextInputEditText(activity).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine(true)
        }
        val serverLayout = TextInputLayout(activity).apply {
            hint = activity.getString(R.string.thoughts_server_url_hint)
            placeholderText = ThoughtsServerAddress.EXAMPLE_BASE_URL
            addView(serverInput)
        }
        val tokenLayout = TextInputLayout(activity).apply {
            hint = activity.getString(R.string.thoughts_server_token_hint)
            if (configured != null) helperText = activity.getString(R.string.thoughts_server_token_keep_hint)
            endIconMode = TextInputLayout.END_ICON_PASSWORD_TOGGLE
            addView(tokenInput)
        }
        val horizontalPadding = (24 * activity.resources.displayMetrics.density).roundToInt()
        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(horizontalPadding, 0, horizontalPadding, 0)
            addView(serverLayout)
            addView(tokenLayout)
        }
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.sign_in_use_token)
            .setMessage(R.string.thoughts_server_dialog_message)
            .setView(container)
            .setNegativeButton(android.R.string.cancel, null)
            .apply {
                if (configured != null) {
                    setNeutralButton(R.string.thoughts_server_clear) { _, _ ->
                        AppSignInServices.forget(activity)
                        onChanged()
                    }
                }
            }
            .setPositiveButton(R.string.thoughts_server_save_test) { _, _ ->
                val server = serverInput.text?.toString().orEmpty()
                // A blank token keeps the saved one while the address stays on the same server
                // (another path, a trailing slash). The saved token is never sent to another
                // server: for a new address it is removed and asked for again.
                val token = ThoughtsServerAddress.tokenForAddress(
                    tokenInput.text?.toString(), configured?.token, configured?.baseUrl, server,
                )
                if (token == null && configured != null) {
                    val moved = runCatching { secretStore.setAddressAwaitingToken(server) }
                    Toast.makeText(
                        activity,
                        moved.exceptionOrNull()?.let { it.message ?: activity.getString(R.string.thoughts_server_connection_failed) }
                            ?: activity.getString(R.string.thoughts_server_token_needed),
                        Toast.LENGTH_LONG,
                    ).show()
                    if (moved.isSuccess) {
                        AppSignInServices.serverChanged(activity, connected = false)
                        onChanged()
                        show(activity, onChanged)
                    }
                    return@setPositiveButton
                }
                val saved = runCatching { secretStore.set(server, token.orEmpty()) }
                if (saved.isFailure) {
                    Toast.makeText(
                        activity,
                        saved.exceptionOrNull()?.message ?: activity.getString(R.string.thoughts_server_connection_failed),
                        Toast.LENGTH_LONG,
                    ).show()
                    return@setPositiveButton
                }
                activity.lifecycleScope.launch {
                    val connected = withContext(Dispatchers.IO) {
                        runCatching {
                            val config = checkNotNull(secretStore.config())
                            SyncClient(config.baseUrl, config.token, connectionFactory = TokenConnections.open).library()
                        }.isSuccess
                    }
                    // Push follows the server either way; a Sync starts only once the token works.
                    AppSignInServices.serverChanged(activity, connected)
                    Toast.makeText(
                        activity,
                        if (connected) R.string.thoughts_server_connected else R.string.thoughts_server_connection_failed,
                        Toast.LENGTH_LONG,
                    ).show()
                    onChanged()
                }
            }
            .show()
    }
}
