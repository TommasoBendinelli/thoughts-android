// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.data.serveragent

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Locale

/**
 * Study sessions on the Thoughts server with the person's own Anthropic API key (thoughts-server
 * protocol/server-agents.md): reading GET /v1/agent-settings and /v1/agent-settings/usage, the words the phone shows
 * for them, the bodies it sends, and what Start does in "Start a new study session". No Android here: it is tested
 * on the JVM. The key itself only ever goes out in [keyBody]; nothing here keeps or shows it.
 */
object ServerAgent {
    /** Listed in GET /v1/health when the server runs sessions. */
    const val CAPABILITY = "server_agents_v1"
    const val SETTINGS_PATH = "/v1/agent-settings"
    const val USAGE_PATH = "/v1/agent-settings/usage?days=7"

    /** Where a new study session runs: the value sent in the page's origin.where. */
    const val WHERE_COMPUTER = "computer"
    const val WHERE_SERVER = "server"

    /** The caps the server takes, in USD. */
    val SESSION_CAP = 0.05..500.0
    val DAY_CAP = 0.05..2000.0

    /** USD per million tokens, for prompts up to [upToPromptTokens] tokens (null: any size). */
    data class Tier(val upToPromptTokens: Long?, val input: Double, val output: Double)

    data class Model(val id: String, val label: String, val tiers: List<Tier>)

    data class AgentSettings(
        /** False: this server cannot run sessions (turned off, or without the Claude API package). */
        val available: Boolean,
        /** A key is saved. */
        val configured: Boolean,
        val keyLast4: String?,
        /** null (not checked), "ok" or "rejected". */
        val keyStatus: String?,
        val model: String,
        val sessionCapUsd: Double,
        val dayCapUsd: Double,
        val defaultModel: String,
        val defaultSessionCapUsd: Double,
        val defaultDayCapUsd: Double,
        val models: List<Model>,
        val todayCostUsd: Double,
        val todayCalls: Int,
    )

    data class Session(
        val id: String,
        val title: String,
        /** "starting", "running" or "idle". */
        val state: String,
        val stopReason: String?,
        val model: String,
        val createdAt: String?,
        val lastActiveAt: String?,
        val costUsd: Double,
    )

    /** The server's list, for an answer that lacks "models". */
    val KNOWN_MODELS = listOf(
        Model("claude-opus-5-5", "Claude Opus 5.5", listOf(Tier(null, 4.0, 20.0))),
        Model("claude-sonnet-5-5", "Claude Sonnet 5.5", listOf(Tier(null, 2.0, 10.0))),
        Model("claude-haiku-5-5", "Claude Haiku 5.5", listOf(Tier(100_000, 0.10, 0.50), Tier(null, 0.50, 2.50))),
    )
    private const val DEFAULT_MODEL = "claude-opus-5-5"
    private const val DEFAULT_SESSION_CAP = 2.0
    private const val DEFAULT_DAY_CAP = 10.0

    // ---------- Reading the server's answers ----------

    private fun JsonObject.member(name: String): JsonElement? = get(name)?.takeUnless { it.isJsonNull }
    private fun JsonObject.text(name: String): String? = member(name)?.takeIf { it.isJsonPrimitive }?.asString
    private fun JsonObject.number(name: String): Double? =
        member(name)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asDouble
    private fun JsonObject.flag(name: String): Boolean? =
        member(name)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean
    private fun JsonObject.obj(name: String): JsonObject? = member(name)?.takeIf { it.isJsonObject }?.asJsonObject
    private fun JsonObject.objects(name: String): List<JsonObject> =
        member(name)?.takeIf { it.isJsonArray }?.asJsonArray?.mapNotNull { it.takeIf(JsonElement::isJsonObject)?.asJsonObject }
            .orEmpty()

    private fun model(json: JsonObject): Model? {
        val id = json.text("id")?.takeIf { it.isNotBlank() } ?: return null
        val tiers = json.objects("usd_per_million_tokens").mapNotNull { tier ->
            val input = tier.number("input") ?: return@mapNotNull null
            val output = tier.number("output") ?: return@mapNotNull null
            Tier(tier.number("up_to_prompt_tokens")?.toLong(), input, output)
        }
        return Model(id, json.text("label")?.takeIf { it.isNotBlank() } ?: id, tiers)
    }

    /** GET (and PUT) /v1/agent-settings. */
    fun settings(json: JsonObject): AgentSettings {
        val defaults = json.obj("defaults")
        val today = json.obj("usage_today")
        val configured = json.flag("configured") == true
        val defaultModel = defaults?.text("model") ?: DEFAULT_MODEL
        return AgentSettings(
            available = json.flag("available") != false,
            configured = configured,
            keyLast4 = json.text("key_last4")?.takeIf { configured && it.isNotBlank() },
            keyStatus = json.text("key_status")?.takeIf { configured },
            model = json.text("model") ?: defaultModel,
            sessionCapUsd = json.number("session_cap_usd") ?: DEFAULT_SESSION_CAP,
            dayCapUsd = json.number("day_cap_usd") ?: DEFAULT_DAY_CAP,
            defaultModel = defaultModel,
            defaultSessionCapUsd = defaults?.number("session_cap_usd") ?: DEFAULT_SESSION_CAP,
            defaultDayCapUsd = defaults?.number("day_cap_usd") ?: DEFAULT_DAY_CAP,
            models = json.objects("models").mapNotNull(::model).ifEmpty { KNOWN_MODELS },
            todayCostUsd = today?.number("cost_usd") ?: 0.0,
            todayCalls = today?.number("api_calls")?.toInt() ?: 0,
        )
    }

    /** GET /v1/agent-settings/usage: the latest sessions, the most recently active first. */
    fun sessions(json: JsonObject): List<Session> = json.objects("sessions").mapNotNull { session ->
        val id = session.text("session_id") ?: return@mapNotNull null
        Session(
            id = id,
            title = session.text("title")?.takeIf { it.isNotBlank() } ?: "Study session",
            state = session.text("state") ?: "idle",
            stopReason = session.text("stop_reason"),
            model = session.text("model").orEmpty(),
            createdAt = session.text("created_at"),
            lastActiveAt = session.text("last_active_at"),
            costUsd = session.number("cost_usd") ?: 0.0,
        )
    }

    // ---------- Words ----------

    /** "$1.23"; an amount above zero that rounds to nothing is "under $0.01". */
    fun usd(value: Double): String = when {
        value > 0 && value < 0.005 -> "under $0.01"
        else -> "$" + BigDecimal.valueOf(value).setScale(2, RoundingMode.HALF_UP).toPlainString()
    }

    /** A price per million tokens: "$4", "$0.10". */
    private fun price(value: Double): String =
        if (value == Math.floor(value)) "$" + value.toLong() else "$" + String.format(Locale.ROOT, "%.2f", value)

    /** "$4 in · $20 out per million tokens", with the second rate of a model priced by prompt size. */
    fun prices(model: Model): String {
        val first = model.tiers.firstOrNull() ?: return ""
        val line = "${price(first.input)} in · ${price(first.output)} out per million tokens"
        val above = model.tiers.getOrNull(1)
        val limit = first.upToPromptTokens
        if (above == null || limit == null) return line
        return line + " (prompts up to ${String.format(Locale.US, "%,d", limit)} tokens; above: " +
            "${price(above.input)} in · ${price(above.output)} out)"
    }

    /** The model's name ("Claude Opus 5.5"), from [models] or the known list; else its id. */
    fun modelLabel(id: String, models: List<Model> = KNOWN_MODELS): String =
        (models + KNOWN_MODELS).firstOrNull { it.id == id }?.label ?: id

    /** "Key …wxyz · works", "Key …wxyz · refused by Anthropic", "No key yet". */
    fun keyLine(settings: AgentSettings): String {
        if (!settings.configured) return "No key yet"
        val ending = settings.keyLast4?.let { "Key …$it" } ?: "Key saved"
        return when (settings.keyStatus) {
            "ok" -> "$ending · works"
            "rejected" -> "$ending · refused by Anthropic"
            else -> "$ending · not checked yet"
        }
    }

    /** "Today: $0.42 of $10.00 · 12 calls" (the UTC day). */
    fun todayLine(settings: AgentSettings): String {
        val calls = if (settings.todayCalls == 1) "1 call" else "${settings.todayCalls} calls"
        return "Today: ${usd(settings.todayCostUsd)} of ${usd(settings.dayCapUsd)} · $calls"
    }

    private val STOP_REASONS = mapOf(
        "cap_session" to "Stopped at its cap",
        "cap_day" to "Stopped at the day cap",
        "no_key" to "Waits for a key",
        "key_rejected" to "Key refused",
        "key_unreadable" to "Waits for your key again",
        "billing" to "Anthropic could not charge your account",
        "refusal" to "Claude declined",
        "steps" to "Paused after many steps",
        "busy" to "Claude API busy",
        "no_prompt" to "No prompt",
        "error" to "Stopped by an error",
    )

    /** A session's state in a few words ("Running", "Waiting for you", "Stopped at its cap"). */
    fun sessionState(session: Session): String = when {
        session.state == "running" -> "Running"
        session.stopReason != null && session.stopReason in STOP_REASONS -> STOP_REASONS.getValue(session.stopReason)
        session.state == "starting" -> "Not started"
        else -> "Waiting for you"
    }

    /** "<when> · Claude Opus 5.5 · Waiting for you"; [whenText] is the session's last activity, as the phone says it. */
    fun sessionDetail(session: Session, models: List<Model>, whenText: String?): String =
        listOfNotNull(whenText?.takeIf { it.isNotBlank() }, session.model.takeIf { it.isNotBlank() }?.let { modelLabel(it, models) },
            sessionState(session)).joinToString(" · ")

    /** What a refused or failed request says: the server's own words when it gave some. [status] 0: no answer. */
    fun refusal(status: Int, answer: JsonObject): String {
        val detail = answer.text("detail")?.trim().orEmpty()
        return when {
            status == 0 -> "Could not reach the Thoughts server. Check the connection and try again."
            status == 401 -> "Sign in to your Thoughts server first."
            status == 404 -> "This Thoughts server does not run study sessions yet."
            detail.isNotEmpty() -> detail
            status >= 500 -> "The server had a problem ($status). Try again shortly."
            else -> "The server refused the request ($status)."
        }
    }

    // ---------- What the phone sends ----------

    /** A cap typed by the person ("2", "1.50", "$3", "2,5"): a number in [range] with at most two decimals, or null. */
    fun cap(text: String, range: ClosedFloatingPointRange<Double>): Double? {
        val trimmed = text.trim().removePrefix("$").trim()
        if (!Regex("""\d+([.,]\d{1,2})?|[.,]\d{1,2}""").matches(trimmed)) return null
        val value = trimmed.replace(',', '.').toDoubleOrNull() ?: return null
        return value.takeIf { it in range }
    }

    /** A cap as the field shows it: "2", "2.5", "0.05". */
    fun capText(value: Double): String =
        BigDecimal.valueOf(value).setScale(2, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()

    /** PUT /v1/agent-settings with a new key only (checked by the server before it is saved). */
    fun keyBody(key: String): JsonObject = JsonObject().apply { addProperty("api_key", key.trim()) }

    /** PUT /v1/agent-settings with the model and the caps. */
    fun choicesBody(model: String, sessionCapUsd: Double, dayCapUsd: Double): JsonObject = JsonObject().apply {
        addProperty("model", model)
        addProperty("session_cap_usd", sessionCapUsd)
        addProperty("day_cap_usd", dayCapUsd)
    }

    // ---------- Start a new study session ----------

    enum class StartAction {
        /** The page goes to the computers' reply wakers, as before. */
        COMPUTER,

        /** The page asks the server for a session (origin.where "server"). */
        SERVER,

        /** No key saved on the server: open Settings › Server agent instead of sending. */
        ADD_KEY,
    }

    /**
     * What Start does: [where] is the remembered choice, [serverOffered] whether the dialog offers "On the server"
     * (the server lists [CAPABILITY]), [configured] what GET /v1/agent-settings said (null: it could not tell, and
     * the server answers a page it cannot start with a note saying why).
     */
    fun startAction(where: String, serverOffered: Boolean, configured: Boolean?): StartAction = when {
        where != WHERE_SERVER || !serverOffered -> StartAction.COMPUTER
        configured == false -> StartAction.ADD_KEY
        else -> StartAction.SERVER
    }
}
