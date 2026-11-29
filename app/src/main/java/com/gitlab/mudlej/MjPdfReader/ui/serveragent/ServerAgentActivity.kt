// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.serveragent

import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.format.DateUtils
import android.text.style.RelativeSizeSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.LinearLayout
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.gitlab.mudlej.MjPdfReader.R
import com.gitlab.mudlej.MjPdfReader.core.ui.setupScreenChrome
import com.gitlab.mudlej.MjPdfReader.data.serveragent.ServerAgent
import com.gitlab.mudlej.MjPdfReader.databinding.ActivityServerAgentBinding
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.radiobutton.MaterialRadioButton
import java.time.Instant
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Settings › Agent notes and prompts › Server agent: study sessions started "On the server" run on the Thoughts
 * server with the person's own Anthropic API key (thoughts-server protocol/server-agents.md). The key is write-only:
 * Check & save sends it once (the server checks it with Anthropic before it keeps it) and the screen shows only its
 * last four characters; Remove key forgets it. Also the model, the caps per session and per day, today's spend and
 * the latest sessions with their cost.
 */
class ServerAgentActivity : AppCompatActivity() {
    private lateinit var binding: ActivityServerAgentBinding
    private var loadJob: Job? = null
    private var settings: ServerAgent.AgentSettings? = null

    /** The model id of each radio button. */
    private val modelOfButton = mutableMapOf<Int, String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityServerAgentBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setupScreenChrome()
        title = getString(R.string.server_agent_title)
        binding.serverAgentRetry.setOnClickListener { load() }
        binding.serverAgentSaveKey.setOnClickListener { saveKey() }
        binding.serverAgentKey.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_DONE) {
                saveKey()
                true
            } else {
                false
            }
        }
        binding.serverAgentRemoveKey.setOnClickListener { confirmRemoveKey() }
        binding.serverAgentSave.setOnClickListener { saveChoices() }
    }

    override fun onResume() {
        super.onResume()
        // A key typed but not saved stays in its field; the rest is read again (another device may have changed it).
        if (settings == null) load() else loadSpending()
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    private fun showStatus(text: String?, retry: Boolean = false) {
        binding.serverAgentStatus.text = text
        binding.serverAgentStatus.visibility = if (text == null) View.GONE else View.VISIBLE
        binding.serverAgentRetry.visibility = if (retry) View.VISIBLE else View.GONE
    }

    private fun load() {
        loadJob?.cancel()
        loadJob = lifecycleScope.launch {
            if (settings == null) {
                binding.serverAgentContent.visibility = View.GONE
                showStatus(getString(R.string.server_agent_loading))
            }
            val (status, answer) = ServerAgentRequests.call(this@ServerAgentActivity, "GET", ServerAgent.SETTINGS_PATH)
            if (status !in 200..299) {
                if (settings == null) {
                    showStatus(ServerAgent.refusal(status, answer), retry = status != 404)
                } else {
                    Toast.makeText(this@ServerAgentActivity, ServerAgent.refusal(status, answer), Toast.LENGTH_LONG).show()
                }
                return@launch
            }
            val loaded = ServerAgent.settings(answer)
            if (!loaded.available) {
                settings = null
                binding.serverAgentContent.visibility = View.GONE
                showStatus(getString(R.string.server_agent_unavailable))
                return@launch
            }
            showStatus(null)
            binding.serverAgentContent.visibility = View.VISIBLE
            showKey(loaded)
            showChoices(loaded)
            settings = loaded
            showToday(loaded)
            showSessions()
        }
    }

    /** Today's spend from GET /v1/agent-settings and the sessions from /usage, without touching the fields. */
    private fun loadSpending() {
        lifecycleScope.launch {
            val (status, answer) = ServerAgentRequests.call(this@ServerAgentActivity, "GET", ServerAgent.SETTINGS_PATH)
            if (status in 200..299) {
                val fresh = ServerAgent.settings(answer)
                showKey(fresh)
                showToday(fresh)
                settings = fresh
            }
            showSessions()
        }
    }

    // ---------- The key ----------

    private fun showKey(settings: ServerAgent.AgentSettings) {
        binding.serverAgentKeyState.text = ServerAgent.keyLine(settings)
        binding.serverAgentKeyState.setTextColor(MaterialColors.getColor(binding.serverAgentKeyState,
            if (settings.keyStatus == "rejected") androidx.appcompat.R.attr.colorError else com.google.android.material.R.attr.colorOnSurface))
        binding.serverAgentRemoveKey.visibility = if (settings.configured) View.VISIBLE else View.GONE
    }

    private fun showKeyMessage(text: String?, error: Boolean) {
        binding.serverAgentKeyMessage.text = text
        binding.serverAgentKeyMessage.visibility = if (text == null) View.GONE else View.VISIBLE
        binding.serverAgentKeyMessage.setTextColor(MaterialColors.getColor(binding.serverAgentKeyMessage,
            if (error) androidx.appcompat.R.attr.colorError else com.google.android.material.R.attr.colorOnSurfaceVariant))
    }

    private fun keyBusy(busy: Boolean) {
        binding.serverAgentSaveKey.isEnabled = !busy
        binding.serverAgentRemoveKey.isEnabled = !busy
        binding.serverAgentKey.isEnabled = !busy
    }

    private fun saveKey() {
        val key = binding.serverAgentKey.text?.toString()?.trim().orEmpty()
        if (key.isEmpty()) {
            showKeyMessage(getString(R.string.server_agent_key_empty), error = true)
            binding.serverAgentKey.requestFocus()
            return
        }
        keyBusy(true)
        showKeyMessage(getString(R.string.server_agent_key_checking), error = false)
        lifecycleScope.launch {
            val (status, answer) = ServerAgentRequests.call(
                this@ServerAgentActivity, "PUT", ServerAgent.SETTINGS_PATH, ServerAgent.keyBody(key))
            keyBusy(false)
            if (status !in 200..299) {
                // The server's own words: the key was refused, the model is not available to it, Anthropic could not
                // be reached. Nothing was saved; the key stays in the field to try again.
                showKeyMessage(ServerAgent.refusal(status, answer), error = true)
                return@launch
            }
            binding.serverAgentKey.setText("")
            showKeyMessage(null, error = false)
            val saved = ServerAgent.settings(answer)
            showKey(saved)
            showToday(saved)
            settings = saved
            Toast.makeText(this@ServerAgentActivity, R.string.server_agent_key_saved, Toast.LENGTH_SHORT).show()
        }
    }

    private fun confirmRemoveKey() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.server_agent_remove_title)
            .setMessage(R.string.server_agent_remove_message)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.server_agent_remove_key) { _, _ -> removeKey() }
            .show()
    }

    private fun removeKey() {
        keyBusy(true)
        lifecycleScope.launch {
            val (status, answer) = ServerAgentRequests.call(this@ServerAgentActivity, "DELETE", ServerAgent.SETTINGS_PATH)
            keyBusy(false)
            if (status !in 200..299) {
                showKeyMessage(ServerAgent.refusal(status, answer), error = true)
                return@launch
            }
            showKeyMessage(null, error = false)
            Toast.makeText(this@ServerAgentActivity, R.string.server_agent_key_removed, Toast.LENGTH_SHORT).show()
            // The model and the caps are back to the defaults too.
            load()
        }
    }

    // ---------- Model and caps ----------

    private fun showChoices(settings: ServerAgent.AgentSettings) {
        val group = binding.serverAgentModels
        group.removeAllViews()
        modelOfButton.clear()
        for (model in settings.models) {
            val name = if (model.id == settings.defaultModel) getString(R.string.server_agent_model_default, model.label) else model.label
            val label = SpannableStringBuilder(name).apply {
                val prices = ServerAgent.prices(model)
                if (prices.isNotEmpty()) {
                    append("\n")
                    val start = length
                    append(prices)
                    setSpan(RelativeSizeSpan(0.8f), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
            val button = MaterialRadioButton(this).apply {
                id = View.generateViewId()
                text = label
                setPadding(paddingLeft, dp(8), paddingRight, dp(8))
            }
            modelOfButton[button.id] = model.id
            group.addView(button, RadioGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            if (model.id == settings.model) group.check(button.id)
        }
        binding.serverAgentSessionCap.setText(ServerAgent.capText(settings.sessionCapUsd))
        binding.serverAgentDayCap.setText(ServerAgent.capText(settings.dayCapUsd))
        binding.serverAgentSessionCapLayout.error = null
        binding.serverAgentDayCapLayout.error = null
        binding.serverAgentCapsHelp.text = getString(R.string.server_agent_caps_help,
            ServerAgent.usd(settings.defaultSessionCapUsd), ServerAgent.usd(settings.defaultDayCapUsd))
        showSaveMessage(null, error = false)
    }

    private fun showSaveMessage(text: String?, error: Boolean) {
        binding.serverAgentSaveMessage.text = text
        binding.serverAgentSaveMessage.visibility = if (text == null) View.GONE else View.VISIBLE
        binding.serverAgentSaveMessage.setTextColor(MaterialColors.getColor(binding.serverAgentSaveMessage,
            if (error) androidx.appcompat.R.attr.colorError else com.google.android.material.R.attr.colorOnSurfaceVariant))
    }

    private fun saveChoices() {
        val current = settings ?: return
        val sessionCap = ServerAgent.cap(binding.serverAgentSessionCap.text?.toString().orEmpty(), ServerAgent.SESSION_CAP)
        val dayCap = ServerAgent.cap(binding.serverAgentDayCap.text?.toString().orEmpty(), ServerAgent.DAY_CAP)
        binding.serverAgentSessionCapLayout.error = if (sessionCap == null) capRange(ServerAgent.SESSION_CAP) else null
        binding.serverAgentDayCapLayout.error = if (dayCap == null) capRange(ServerAgent.DAY_CAP) else null
        if (sessionCap == null || dayCap == null) return
        val model = modelOfButton[binding.serverAgentModels.checkedRadioButtonId] ?: current.model
        binding.serverAgentSave.isEnabled = false
        showSaveMessage(getString(R.string.server_agent_saving), error = false)
        lifecycleScope.launch {
            val (status, answer) = ServerAgentRequests.call(
                this@ServerAgentActivity, "PUT", ServerAgent.SETTINGS_PATH, ServerAgent.choicesBody(model, sessionCap, dayCap))
            binding.serverAgentSave.isEnabled = true
            if (status !in 200..299) {
                showSaveMessage(ServerAgent.refusal(status, answer), error = true)
                return@launch
            }
            val saved = ServerAgent.settings(answer)
            showChoices(saved)
            showKey(saved)
            showToday(saved)
            settings = saved
            Toast.makeText(this@ServerAgentActivity, R.string.server_agent_saved, Toast.LENGTH_SHORT).show()
        }
    }

    private fun capRange(range: ClosedFloatingPointRange<Double>): String =
        getString(R.string.server_agent_cap_invalid, ServerAgent.usd(range.start), ServerAgent.usd(range.endInclusive))

    // ---------- Spending ----------

    private fun showToday(settings: ServerAgent.AgentSettings) {
        binding.serverAgentToday.text = ServerAgent.todayLine(settings)
    }

    private fun showSessions() {
        lifecycleScope.launch {
            val (status, answer) = ServerAgentRequests.call(this@ServerAgentActivity, "GET", ServerAgent.USAGE_PATH)
            val list = binding.serverAgentSessions
            list.removeAllViews()
            if (status !in 200..299) {
                binding.serverAgentSessionsStatus.text = getString(R.string.server_agent_sessions_failed)
                binding.serverAgentSessionsStatus.visibility = View.VISIBLE
                return@launch
            }
            val sessions = ServerAgent.sessions(answer)
            binding.serverAgentSessionsStatus.text = getString(R.string.server_agent_no_sessions)
            binding.serverAgentSessionsStatus.visibility = if (sessions.isEmpty()) View.VISIBLE else View.GONE
            val models = settings?.models ?: ServerAgent.KNOWN_MODELS
            for (session in sessions) list.addView(sessionRow(session, models))
        }
    }

    private fun sessionRow(session: ServerAgent.Session, models: List<ServerAgent.Model>): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, dp(8))
        }
        val words = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        words.addView(TextView(this).apply {
            text = session.title
            setTypeface(typeface, Typeface.BOLD)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        words.addView(TextView(this).apply {
            text = ServerAgent.sessionDetail(session, models, whenText(session.lastActiveAt ?: session.createdAt))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurfaceVariant))
        })
        row.addView(words, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(TextView(this).apply {
            text = ServerAgent.usd(session.costUsd)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(dp(12), 0, 0, 0)
        })
        return row
    }

    /** "5 minutes ago", "Yesterday", "24 Nov" for an RFC 3339 time; null when the server gave none. */
    private fun whenText(time: String?): String? {
        val millis = time?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() } ?: return null
        return DateUtils.getRelativeTimeSpanString(millis, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        fun intent(context: Context): Intent = Intent(context, ServerAgentActivity::class.java)
    }
}
