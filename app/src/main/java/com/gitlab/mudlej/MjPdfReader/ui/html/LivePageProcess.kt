// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.html

import android.app.Application
import android.content.Context
import android.os.Build
import android.util.Log
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewDatabase
import java.io.File

/**
 * The process live HTML pages run in (`<applicationId>:livepage`, [LivePageActivity]).
 *
 * A live page is a network page: it gets a process of its own so that it shares nothing with
 * Thoughts. The process starts none of Thoughts' stores, Sync or workers (App.onCreate returns
 * early), and its WebView keeps cookies, cache, web storage and service workers in a data
 * directory of its own (`app_webview_livepage`, cache in `cache/webview_livepage`,
 * [WebView.setDataDirectorySuffix]), which is
 * deleted whenever the process starts and emptied when the last live page closes. A page that
 * crashes its renderer, or runs out of memory, takes only this process with it.
 */
object LivePageProcess {
    /** The manifest's `android:process=":livepage"` of [LivePageActivity]. */
    const val NAME = "livepage"
    private const val TAG = "ThoughtsLivePage"

    /** Whether this is the live page process (any API level; Application.getProcessName from 28). */
    fun isCurrent(): Boolean = processName()?.endsWith(":$NAME") == true

    private fun processName(): String? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) Application.getProcessName()
        else runCatching { File("/proc/self/cmdline").readText().substringBefore('\u0000').trim() }.getOrNull()

    /** Whether live pages can have a WebView store of their own here (Android 9+). */
    val supported: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P

    /** App.onCreate of the live page process, before any WebView exists: a fresh, separate store. */
    fun onProcessStart(app: Application) {
        if (!supported) return
        runCatching {
            File(app.applicationInfo.dataDir, "app_webview_$NAME").deleteRecursively()
            File(app.cacheDir, "webview_$NAME").deleteRecursively()
        }.onFailure { Log.w(TAG, "old live page store not removed: ${it.message}") }
        WebView.setDataDirectorySuffix(NAME)
    }

    /** Empties the live pages' store: cookies, web storage, HTTP auth and form data (cache: per view). */
    fun clearStorage(context: Context) {
        if (!supported || !isCurrent()) return
        runCatching {
            CookieManager.getInstance().removeAllCookies(null)
            CookieManager.getInstance().flush()
            WebStorage.getInstance().deleteAllData()
            WebViewDatabase.getInstance(context).clearHttpAuthUsernamePassword()
            @Suppress("DEPRECATION")
            WebViewDatabase.getInstance(context).clearFormData()
        }.onFailure { Log.w(TAG, "live page store not emptied: ${it.message}") }
    }
}
