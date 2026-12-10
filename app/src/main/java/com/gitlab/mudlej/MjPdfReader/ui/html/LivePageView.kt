// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.html

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.gitlab.mudlej.MjPdfReader.data.html.LivePageAddress
import com.gitlab.mudlej.MjPdfReader.data.html.LivePageFeedback
import com.gitlab.mudlej.MjPdfReader.data.html.LivePageLoads
import com.gitlab.mudlej.MjPdfReader.data.html.LivePageSelection
import com.gitlab.mudlej.MjPdfReader.data.review.FeedbackPictures
import java.io.ByteArrayInputStream
import java.time.Instant

/**
 * A live HTML page (protocol/html-live-pages.md §2), shown like a browser tab, in the live page
 * process only ([LivePageProcess]):
 *
 * - The page's scripts run and it uses the network, within its own origin: a main-frame
 *   navigation to another origin is never loaded here. A tapped link goes to the system browser
 *   ([Events.onExternalLink]); a redirect or a script that leaves is stopped ([Events.onLeftOrigin]).
 * - No bridge: no JavaScript interface, no file or content access, no file chooser, no
 *   permissions (camera, microphone, location), no new windows and no downloads.
 * - Text feedback (html-live-pages.md §2.1) is the reader's: with [selectionActions] the selection's
 *   toolbar offers the reader's items instead of the WebView's (not in an editable field, nor for an
 *   insertion point, which keep the WebView's), and [readSelection] reads the selection with a
 *   script the app runs ([LivePageFeedback.SELECTION_SCRIPT], read-only; the page cannot call it or
 *   the app). [capture] copies what the view shows for the record's picture. [loadedAt] is the load
 *   the feedback belongs to: when the page shown last finished loading ([LivePageLoads]).
 * - Cookies of the page's own origin only (third-party cookies off), in the process's own store.
 * - Cleartext `http` only to local and private hosts ([LivePageAddress.isLocalOrPrivateHost]),
 *   also for every request of the page; an https page loads no http resources at all.
 * - With [followsRedirects] (a note's web link) a redirect of the page to another origin is followed,
 *   as a browser does (`act.org` to `www.act.org`): that origin becomes the page's.
 */
@SuppressLint("SetJavaScriptEnabled", "ViewConstructor")
class LivePageView(context: Context, private val address: LivePageAddress, private val events: Events) : WebView(context) {
    /** A redirect to another origin is followed and that origin becomes the page's (a note's web link). */
    var followsRedirects = false

    /** The page's origin: the address's, or where [followsRedirects] led (read on WebView's threads). */
    @Volatile
    private var origin: LivePageAddress = address
    /** What the page did, on the main thread. */
    interface Events {
        /** The main frame could not be loaded ([url]: what failed). */
        fun onUnreachable(url: String)
        /** The page's origin presented a certificate this device does not trust (never proceeded). */
        fun onCertificateRefused(url: String)
        /** A navigation away from the page's origin (a redirect, a script, a form) was stopped. */
        fun onLeftOrigin(url: Uri)
        /** A link to another origin (or mailto:) the person tapped. */
        fun onExternalLink(url: Uri)
        /** The page's renderer stopped (crashed or killed); this view must be destroyed. */
        fun onStopped()
        fun onDownloadRefused()
        fun onPageLoaded(url: String)
        /** The title the page reports (a WebView reports the address while a page has none). */
        fun onTitle(title: String?) = Unit
    }

    /** The reader's own items in the selection's toolbar (html-live-pages.md §2.1). */
    interface SelectionActions {
        fun populate(menu: Menu)
        /** True when [item] is the reader's; the reader closes [mode] once it has read the selection. */
        fun onItem(mode: ActionMode, item: MenuItem): Boolean
    }

    /** The reader's selection actions; null keeps the WebView's toolbar. */
    var selectionActions: SelectionActions? = null

    /** The loads of the page shown (html-live-pages.md §2.1), on the main thread. */
    private val loads = LivePageLoads()

    /**
     * When the page shown last finished loading (opening it, Reload, a navigation of the page), or
     * null before the first load finished: the version of the page its text feedback belongs to.
     */
    val loadedAt: Instant? get() = loads.loadedAt

    private val main = Handler(Looper.getMainLooper())
    @Volatile private var destroyed = false
    /** Requests refused (cleartext to a public host, another origin's main frame, file or content). */
    @Volatile var refusedRequests = 0
        private set

    init {
        settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            @Suppress("DEPRECATION")
            allowFileAccessFromFileURLs = false
            @Suppress("DEPRECATION")
            allowUniversalAccessFromFileURLs = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            setGeolocationEnabled(false)
            mediaPlaybackRequiresUserGesture = true
            @Suppress("DEPRECATION")
            saveFormData = false
            // A dashboard made for a computer screen fits the phone's width and can be zoomed.
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = true
            displayZoomControls = false
        }
        isSaveEnabled = false
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
        setDownloadListener { _, _, _, _, _ -> refusedRequests++; events.onDownloadRefused() }
        webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest) = request.deny()
            override fun onReceivedTitle(view: WebView, title: String?) {
                if (!destroyed) events.onTitle(title)
            }
            override fun onGeolocationPermissionsShowPrompt(origin: String?, callback: GeolocationPermissions.Callback?) {
                callback?.invoke(origin, false, false)
            }
            override fun onShowFileChooser(view: WebView?, callback: ValueCallback<Array<Uri>>?, params: FileChooserParams?): Boolean {
                callback?.onReceiveValue(null)
                return true
            }
        }
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val url = request.url
                val scheme = url.scheme?.lowercase()
                // Frames inside the page may load web content (their requests pass shouldInterceptRequest).
                if (!request.isForMainFrame) return scheme !in FRAME_SCHEMES
                if ((scheme == "http" || scheme == "https") && sameOrigin(url)) return false
                if (followsRedirects && request.isRedirect && !request.hasGesture() && adopt(url)) return false
                when {
                    request.hasGesture() && scheme in EXTERNAL_SCHEMES -> events.onExternalLink(url)
                    scheme == "http" || scheme == "https" -> events.onLeftOrigin(url)
                    else -> Log.i(TAG, "refused a $scheme: navigation")
                }
                return true
            }

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val url = request.url
                val scheme = url.scheme?.lowercase()
                val refused = when {
                    scheme == "file" || scheme == "content" -> true
                    scheme == "http" && !LivePageAddress.isLocalOrPrivateHost(url.host.orEmpty()) -> true
                    // A main-frame load that did not pass shouldOverrideUrlLoading (a form's POST).
                    request.isForMainFrame && (scheme == "http" || scheme == "https") && !sameOrigin(url) &&
                        !(followsRedirects && adopt(url)) -> {
                        main.post { if (!destroyed) events.onLeftOrigin(url) }
                        true
                    }
                    else -> false
                }
                if (!refused) return null
                refusedRequests++
                Log.i(TAG, "refused ${if (scheme == "http" || scheme == "https") "$scheme://${url.host}" else "$scheme:"}")
                return WebResourceResponse("text/plain", "utf-8", 403, "Forbidden",
                    mapOf("Cache-Control" to "no-store"), ByteArrayInputStream(ByteArray(0)))
            }

            override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
                val uri = url?.let(Uri::parse) ?: return
                val scheme = uri.scheme?.lowercase()
                if ((scheme == "http" || scheme == "https") && !sameOrigin(uri) && !(followsRedirects && adopt(uri))) {
                    loads.stopped()
                    view.stopLoading()
                    events.onLeftOrigin(uri)
                    return
                }
                // A new document (a navigation within it has no start): a new load, a new version of the page.
                if (scheme == "http" || scheme == "https") loads.started()
            }

            override fun onPageFinished(view: WebView, url: String?) {
                loads.finished()
                if (url != null) events.onPageLoaded(url)
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (!request.isForMainFrame) return
                Log.i(TAG, "main frame not loaded: ${error.errorCode} ${error.description}")
                events.onUnreachable(request.url.toString())
            }

            override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
                // Never proceed: an untrusted certificate is a page this device cannot check.
                handler.cancel()
                val uri = runCatching { Uri.parse(error.url) }.getOrNull()
                if (uri != null && sameOrigin(uri)) events.onCertificateRefused(error.url)
            }

            @androidx.annotation.RequiresApi(android.os.Build.VERSION_CODES.O)
            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                Log.w(TAG, "renderer gone (crashed: ${detail.didCrash()})")
                events.onStopped()
                return true
            }
        }
    }

    private fun sameOrigin(url: Uri) = origin.sameOrigin(url.scheme, url.host, url.port)

    /** A redirect's origin becomes the page's, when the phone loads it at all. */
    private fun adopt(url: Uri): Boolean {
        val next = LivePageAddress.parse(url.toString())?.takeIf { it.loadsOnThisPhone } ?: return false
        Log.i(TAG, "followed a redirect to ${next.origin}")
        origin = next
        return true
    }

    // ---- The selection (html-live-pages.md §2.1) -------------------------------------------------

    override fun startActionMode(callback: ActionMode.Callback?, type: Int): ActionMode? =
        super.startActionMode(callback?.let(::wrap), type)

    override fun startActionMode(callback: ActionMode.Callback?): ActionMode? =
        super.startActionMode(callback?.let(::wrap))

    /** The reader's actions as an icon row ([PageSelectionBar]) while a selection of the page's text shows. */
    private var selectionCallback: PageSelectionCallback? = null

    /**
     * The reader's items in an icon row ([PageSelectionBar]) in place of the WebView's toolbar, for a
     * selection of the page's text; one for an editable field or an insertion point (Cut, Paste) stays the WebView's.
     */
    private fun wrap(original: ActionMode.Callback): ActionMode.Callback {
        val actions = selectionActions ?: return original
        return PageSelectionCallback(this, original, actions::populate, actions::onItem).also { selectionCallback = it }
    }

    override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean {
        selectionCallback?.onHostTouch(event)
        return super.dispatchTouchEvent(event)
    }

    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        selectionCallback?.onHostScrolled()
    }

    /**
     * Reads the page's selection with [LivePageFeedback.SELECTION_SCRIPT], run by the app; [done]
     * gets it on the main thread, or null without one, when the script answered nothing usable or
     * did not answer within [timeoutMs]. Nothing is added to the page.
     */
    fun readSelection(timeoutMs: Long = SELECTION_TIMEOUT_MS, done: (LivePageSelection?) -> Unit) {
        if (destroyed) return done(null)
        var answered = false
        val late = Runnable {
            if (answered) return@Runnable
            answered = true
            Log.i(TAG, "the selection was not read in time")
            done(null)
        }
        main.postDelayed(late, timeoutMs)
        evaluateJavascript(LivePageFeedback.SELECTION_SCRIPT) { result ->
            if (answered) return@evaluateJavascript
            answered = true
            main.removeCallbacks(late)
            done(if (destroyed) null else LivePageSelection.parse(result))
        }
    }

    /**
     * What the view shows now, at most [FeedbackPictures.MAX_SIDE] pixels on its longer side, for
     * the record's picture (html-live-pages.md §2.1); [done] gets null when it cannot be copied.
     * The selection's toolbar and handles are windows of their own and are not in it.
     */
    fun capture(done: (Bitmap?) -> Unit) {
        if (destroyed) return done(null)
        capturePage(this, done)
    }

    /** Opens the page's address (or [url] of its origin). */
    fun open(url: String = address.url) {
        loadUrl(url)
    }

    override fun destroy() {
        destroyed = true
        selectionActions = null
        stopLoading()
        webChromeClient = null
        setDownloadListener(null)
        clearHistory()
        // The HTTP cache is shared by every WebView of the process: only live pages.
        clearCache(true)
        super.destroy()
    }

    companion object {
        private const val TAG = "ThoughtsLivePage"
        /** How long the selection script may take before the selection counts as unreadable. */
        private const val SELECTION_TIMEOUT_MS = 3_000L
        /** Cut and Paste: a toolbar with either is for an editable field or an insertion point. */
        private val FRAME_SCHEMES = setOf("http", "https", "about", "data", "blob")
        private val EXTERNAL_SCHEMES = setOf("http", "https", "mailto")
    }
}
