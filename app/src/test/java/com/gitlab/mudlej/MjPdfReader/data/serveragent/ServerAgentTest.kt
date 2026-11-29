// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.data.serveragent

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Settings › Server agent and "On the server" in a new study session (thoughts-server protocol/server-agents.md). */
class ServerAgentTest {
    private fun json(text: String) = JsonParser.parseString(text).asJsonObject

    private val answer = json("""{"provider":"anthropic","available":true,"configured":true,"key_last4":"wxyz",
        "key_status":"ok","key_checked_at":"2026-11-26T10:00:00Z","model":"claude-sonnet-5-5","session_cap_usd":3.5,
        "day_cap_usd":25.0,"defaults":{"model":"claude-opus-5-5","session_cap_usd":2.0,"day_cap_usd":10.0},
        "models":[
          {"id":"claude-opus-5-5","label":"Claude Opus 5.5","usd_per_million_tokens":[{"up_to_prompt_tokens":null,"input":4.0,"output":20.0,"cache_write":5.0,"cache_read":0.2}]},
          {"id":"claude-sonnet-5-5","label":"Claude Sonnet 5.5","usd_per_million_tokens":[{"up_to_prompt_tokens":null,"input":2.0,"output":10.0,"cache_write":2.5,"cache_read":0.2}]},
          {"id":"claude-haiku-5-5","label":"Claude Haiku 5.5","usd_per_million_tokens":[{"up_to_prompt_tokens":100000,"input":0.1,"output":0.5,"cache_write":0.125,"cache_read":0.01},{"up_to_prompt_tokens":null,"input":0.5,"output":2.5,"cache_write":0.625,"cache_read":0.05}]}],
        "usage_today":{"day":"2026-11-26","cost_usd":0.421337,"api_calls":12,"input_tokens":1000,"output_tokens":200,
          "cache_creation_input_tokens":0,"cache_read_input_tokens":0}}""")

    @Test
    fun theSettingsAnswerIsReadWithoutTheKey() {
        val settings = ServerAgent.settings(answer)
        assertTrue(settings.available)
        assertTrue(settings.configured)
        assertEquals("wxyz", settings.keyLast4)
        assertEquals("ok", settings.keyStatus)
        assertEquals("claude-sonnet-5-5", settings.model)
        assertEquals(3.5, settings.sessionCapUsd, 0.0)
        assertEquals(25.0, settings.dayCapUsd, 0.0)
        assertEquals("claude-opus-5-5", settings.defaultModel)
        assertEquals(listOf("claude-opus-5-5", "claude-sonnet-5-5", "claude-haiku-5-5"), settings.models.map { it.id })
        assertEquals(12, settings.todayCalls)
        assertEquals("Today: $0.42 of $25.00 · 12 calls", ServerAgent.todayLine(settings))
        // Nothing configured: defaults, the known models, no key ending even if one were sent.
        val empty = ServerAgent.settings(json("""{"available":true,"configured":false,"key_last4":"abcd","key_status":"ok"}"""))
        assertFalse(empty.configured)
        assertNull(empty.keyLast4)
        assertNull(empty.keyStatus)
        assertEquals("claude-opus-5-5", empty.model)
        assertEquals(2.0, empty.sessionCapUsd, 0.0)
        assertEquals(10.0, empty.dayCapUsd, 0.0)
        assertEquals(ServerAgent.KNOWN_MODELS, empty.models)
        assertEquals("Today: $0.00 of $10.00 · 0 calls", ServerAgent.todayLine(empty))
        assertFalse(ServerAgent.settings(json("""{"available":false,"configured":false}""")).available)
    }

    @Test
    fun theKeyStateIsSaidInAFewWords() {
        val settings = ServerAgent.settings(answer)
        assertEquals("Key …wxyz · works", ServerAgent.keyLine(settings))
        assertEquals("Key …wxyz · refused by Anthropic", ServerAgent.keyLine(settings.copy(keyStatus = "rejected")))
        assertEquals("Key …wxyz · not checked yet", ServerAgent.keyLine(settings.copy(keyStatus = null)))
        assertEquals("No key yet", ServerAgent.keyLine(settings.copy(configured = false)))
    }

    @Test
    fun amountsAndPricesReadPlainly() {
        assertEquals("$1.23", ServerAgent.usd(1.234))
        assertEquals("$0.43", ServerAgent.usd(0.425))
        assertEquals("$0.00", ServerAgent.usd(0.0))
        assertEquals("under $0.01", ServerAgent.usd(0.001))
        assertEquals("$2000.00", ServerAgent.usd(2000.0))
        val models = ServerAgent.settings(answer).models
        assertEquals("$4 in · $20 out per million tokens", ServerAgent.prices(models[0]))
        assertEquals("$2 in · $10 out per million tokens", ServerAgent.prices(models[1]))
        assertEquals(
            "$0.10 in · $0.50 out per million tokens (prompts up to 100,000 tokens; above: $0.50 in · $2.50 out)",
            ServerAgent.prices(models[2]),
        )
        assertEquals(ServerAgent.KNOWN_MODELS.map(ServerAgent::prices), models.map(ServerAgent::prices))
        assertEquals("Claude Haiku 5.5", ServerAgent.modelLabel("claude-haiku-5-5", models))
        assertEquals("claude-future", ServerAgent.modelLabel("claude-future", models))
    }

    @Test
    fun capsAreCheckedBeforeTheyAreSent() {
        assertEquals(2.0, ServerAgent.cap("2", ServerAgent.SESSION_CAP)!!, 0.0)
        assertEquals(1.5, ServerAgent.cap(" 1.50 ", ServerAgent.SESSION_CAP)!!, 0.0)
        assertEquals(2.5, ServerAgent.cap("2,5", ServerAgent.SESSION_CAP)!!, 0.0)
        assertEquals(3.0, ServerAgent.cap("$3", ServerAgent.SESSION_CAP)!!, 0.0)
        assertEquals(0.05, ServerAgent.cap("0.05", ServerAgent.SESSION_CAP)!!, 0.0)
        assertEquals(2000.0, ServerAgent.cap("2000", ServerAgent.DAY_CAP)!!, 0.0)
        for (bad in listOf("0.01", "500.01", "abc", "1.234", "", "-1", "1,000.00")) {
            assertNull(bad, ServerAgent.cap(bad, ServerAgent.SESSION_CAP))
        }
        assertNull(ServerAgent.cap("2000.01", ServerAgent.DAY_CAP))
        assertEquals("2", ServerAgent.capText(2.0))
        assertEquals("2.5", ServerAgent.capText(2.5))
        assertEquals("0.05", ServerAgent.capText(0.05))
        assertEquals("""{"model":"claude-haiku-5-5","session_cap_usd":3.5,"day_cap_usd":25.0}""",
            ServerAgent.choicesBody("claude-haiku-5-5", 3.5, 25.0).toString())
        // The key goes out trimmed and alone (built here, not a real key).
        val key = "sk-ant-" + "x".repeat(20)
        assertEquals(setOf("api_key"), ServerAgent.keyBody("  $key\n").keySet())
        assertEquals(key, ServerAgent.keyBody(key).get("api_key").asString)
    }

    @Test
    fun theServersRefusalIsShownAsItSaysIt() {
        val rejected = "The Claude API rejected this API key (401 authentication_error); nothing was saved."
        assertEquals(rejected, ServerAgent.refusal(422, json("""{"detail":"$rejected","error_code":"key_rejected"}""")))
        assertTrue(ServerAgent.refusal(0, JsonObject()).contains("Could not reach"))
        assertTrue(ServerAgent.refusal(401, JsonObject()).contains("Sign in"))
        assertTrue(ServerAgent.refusal(404, json("""{"detail":"Not Found"}""")).contains("does not run study sessions"))
        assertEquals("The server had a problem (502). Try again shortly.", ServerAgent.refusal(502, JsonObject()))
        // FastAPI's own 422 (a list) has no words for a person.
        assertEquals("The server refused the request (422).", ServerAgent.refusal(422, json("""{"detail":[{"msg":"x"}]}""")))
    }

    @Test
    fun sessionsAreListedWithTheirStateAndCost() {
        val sessions = ServerAgent.sessions(json("""{"days":[],"session_cap_usd":2.0,"day_cap_usd":10.0,"sessions":[
            {"session_id":"s1","conversation_id":"server-agent:s1","title":"Attention","state":"running","stop_reason":null,
             "model":"claude-opus-5-5","page_note_id":"n1","created_at":"2026-11-26T09:00:00Z","last_active_at":"2026-11-26T10:00:00Z","cost_usd":0.4123},
            {"session_id":"s2","title":"","state":"idle","stop_reason":"cap_session","model":"claude-sonnet-5-5","cost_usd":2.0031},
            {"session_id":"s3","state":"starting","stop_reason":"no_key","model":"claude-opus-5-5","cost_usd":0},
            {"session_id":"s4","state":"idle","stop_reason":null,"model":"claude-haiku-5-5"},
            {"title":"no id"}]}"""))
        assertEquals(listOf("s1", "s2", "s3", "s4"), sessions.map { it.id })
        assertEquals("Attention", sessions[0].title)
        assertEquals("Study session", sessions[1].title)
        assertEquals(listOf("Running", "Stopped at its cap", "Waits for a key", "Waiting for you"),
            sessions.map(ServerAgent::sessionState))
        assertEquals("Not started", ServerAgent.sessionState(sessions[2].copy(stopReason = null)))
        assertEquals("Waiting for you", ServerAgent.sessionState(sessions[3].copy(stopReason = "something new")))
        assertEquals("5 minutes ago · Claude Opus 5.5 · Running",
            ServerAgent.sessionDetail(sessions[0], ServerAgent.KNOWN_MODELS, "5 minutes ago"))
        assertEquals("Claude Sonnet 5.5 · Stopped at its cap", ServerAgent.sessionDetail(sessions[1], ServerAgent.KNOWN_MODELS, null))
        assertEquals("$2.00", ServerAgent.usd(sessions[1].costUsd))
        assertEquals(emptyList<ServerAgent.Session>(), ServerAgent.sessions(JsonObject()))
    }

    @Test
    fun startSendsToTheServerOnlyWhenItIsOfferedAndHasAKey() {
        val server = ServerAgent.WHERE_SERVER
        val computer = ServerAgent.WHERE_COMPUTER
        assertEquals(ServerAgent.StartAction.COMPUTER, ServerAgent.startAction(computer, serverOffered = true, configured = true))
        assertEquals(ServerAgent.StartAction.COMPUTER, ServerAgent.startAction(computer, serverOffered = false, configured = null))
        // Chosen once, but this server does not run sessions (any more): the dialog showed the computer.
        assertEquals(ServerAgent.StartAction.COMPUTER, ServerAgent.startAction(server, serverOffered = false, configured = null))
        assertEquals(ServerAgent.StartAction.SERVER, ServerAgent.startAction(server, serverOffered = true, configured = true))
        assertEquals(ServerAgent.StartAction.ADD_KEY, ServerAgent.startAction(server, serverOffered = true, configured = false))
        // Could not ask: the page goes; the server answers with a note when it cannot start the session.
        assertEquals(ServerAgent.StartAction.SERVER, ServerAgent.startAction(server, serverOffered = true, configured = null))
    }
}
