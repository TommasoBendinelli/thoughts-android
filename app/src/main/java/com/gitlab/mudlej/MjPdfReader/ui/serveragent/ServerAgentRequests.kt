// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.serveragent

import android.content.Context
import android.util.Log
import com.gitlab.mudlej.MjPdfReader.data.serveragent.ServerAgent
import com.gitlab.mudlej.MjPdfReader.data.sync.FedoraRepository
import com.google.gson.JsonObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * /v1/agent-settings on the Thoughts server this phone syncs with (FedoraRepository.serverJson). Bodies are never
 * logged: one of them carries the person's API key.
 */
internal object ServerAgentRequests {
    private const val TAG = "ThoughtsServerAgent"

    /** (HTTP status, answer); status 0 when the server gave no answer, 401 when Sync is not set up here. */
    suspend fun call(context: Context, method: String, path: String, body: JsonObject? = null): Pair<Int, JsonObject> =
        withContext(Dispatchers.IO) {
            try {
                FedoraRepository(context.applicationContext).serverJson(method, path, body)
            } catch (error: CancellationException) {
                throw error
            } catch (error: IllegalArgumentException) {
                401 to JsonObject() // Sync is not configured on this phone
            } catch (error: Exception) {
                Log.w(TAG, "$method ${path.substringBefore('?')} failed: ${error.javaClass.simpleName}")
                0 to JsonObject()
            }
        }

    /** Whether the server has a key; null when it could not tell (offline, an older server, not signed in). */
    suspend fun configured(context: Context): Boolean? {
        val (status, answer) = call(context, "GET", ServerAgent.SETTINGS_PATH)
        return if (status in 200..299) ServerAgent.settings(answer).configured else null
    }
}
