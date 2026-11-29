// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.data.signin

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.annotation.VisibleForTesting
import com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNotesPush
import com.gitlab.mudlej.MjPdfReader.data.sync.ThoughtsServerSecretStore
import com.gitlab.mudlej.MjPdfReader.data.sync.ThoughtsSyncScheduler

/** Where the phone keeps its server address and device token ([ThoughtsServerSecretStore]). */
fun interface DeviceTokenStore {
    fun set(baseUrl: String, token: String)
}

/**
 * Keeps a sign-in's `app` device token for [baseUrl] exactly where a device token typed by hand is
 * kept, then runs [connected]. Every server call reads the token from the store when it is made,
 * so nothing else has to be told.
 */
fun keepSignIn(store: DeviceTokenStore, baseUrl: String, result: SignInResult, connected: () -> Unit) {
    store.set(baseUrl, result.token)
    connected()
}

object AppSignInServices {
    const val TAG = "ThoughtsSignIn"

    /** Replaces the server calls in instrumented tests. */
    @VisibleForTesting
    @Volatile
    var apiOverride: AppSignInApi? = null

    /** Replaces [serverChanged]'s Sync and push registration in instrumented tests. */
    @VisibleForTesting
    @Volatile
    var serverChangedOverride: ((Context, Boolean) -> Unit)? = null

    /** Replaces [openLibrary] in instrumented tests. */
    @VisibleForTesting
    @Volatile
    var openLibraryOverride: ((Context) -> Unit)? = null

    fun api(): AppSignInApi = apiOverride ?: AppSignInClient(log = { Log.i(TAG, it) })

    /** Opens the Library, after a sign-in from a link that had nothing of the app beneath it. */
    fun openLibrary(context: Context) {
        openLibraryOverride?.let { return it(context) }
        context.packageManager.getLaunchIntentForPackage(context.packageName)?.let {
            context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    /** Saves a successful sign-in and connects: a Sync starts, push registers with the server. */
    fun keep(context: Context, baseUrl: String, result: SignInResult) {
        val app = context.applicationContext
        keepSignIn(ThoughtsServerSecretStore(app), baseUrl, result) { serverChanged(app, connected = true) }
    }

    /** Removes the address and token from this phone ("Sign Out of This Phone"). */
    fun forget(context: Context) {
        val app = context.applicationContext
        ThoughtsServerSecretStore(app).clear()
        serverChanged(app, connected = false)
    }

    /**
     * What the server dialog does after it saved or removed a token: push follows the server,
     * and a newly connected phone starts a Sync at once instead of after a restart.
     */
    fun serverChanged(context: Context, connected: Boolean) {
        serverChangedOverride?.let { return it(context, connected) }
        AgentNotesPush.serverChanged(context)
        if (connected) ThoughtsSyncScheduler.enqueue(context)
    }
}
