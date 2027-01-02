package com.music.bitchord.extensions

import android.app.Activity
import android.app.Application
import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.io.ByteArrayInputStream
import java.lang.ref.WeakReference
import java.net.URI
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Host implementation of `myspoti.auth.open` (webview.auth).
 *
 * One verification page at a time, in a UMtify-branded dialog
 * over the current activity. The page is isolated per extension
 * with an AndroidX WebKit multi-profile (same profile name
 * ExtensionManager deletes on uninstall, so provider cookies die
 * with the extension). Where multi-profile is unavailable — or
 * profile setup fails — the page refuses to open rather than load
 * in the app's shared cookie jar, where an extension-chosen host
 * could ride or plant cookies beside the app's own sign-ins.
 * Verification is unavailable on such a WebView; the extension
 * itself keeps working unverified.
 *
 * Navigation policy ([AuthUrlPolicy]): main-frame https only on
 * the auth host or its subdomains, https subresources allowed
 * (captcha widgets), every other scheme blocked except the
 * declared callback, whose full URL is returned to the script.
 * The script — not this host — decides whether the callback
 * proves anything (state check + session exchange), and only
 * the script writes the verified state the UI reads.
 *
 * Hidden requests (silent renewal) load off-screen with a short
 * cap and fail honestly; surfacing a visible page afterwards is
 * the script's decision, never a surprise popup from here.
 */
object ExtensionAuthHost {

    private const val TAG = "ExtAuth"
    private const val VISIBLE_TIMEOUT_MS = 180_000L
    private const val HIDDEN_TIMEOUT_MS = 20_000L

    // The gateway in front of the challenge rejects non-browser
    // user agents; the WebView must present as Chrome Android,
    // matching what the extension script sends on its API calls.
    private const val CHROME_ANDROID_UA =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

    private val busy = AtomicBoolean(false)
    private val callbacksRegistered = AtomicBoolean(false)

    @Volatile
    private var currentActivity: WeakReference<Activity>? = null

    /**
     * Tracks the resumed activity so a verify press (or a silent
     * renewal during playback) can present the page. Call once
     * with the application context at startup; calling with an
     * activity (the extensions screen does) also works.
     */
    fun attach(context: Context) {
        if (context is Activity) {
            currentActivity = WeakReference(context)
        }
        val app = context.applicationContext as? Application ?: return
        if (!callbacksRegistered.compareAndSet(false, true)) return
        app.registerActivityLifecycleCallbacks(
            object : Application.ActivityLifecycleCallbacks {
                override fun onActivityResumed(activity: Activity) {
                    currentActivity = WeakReference(activity)
                }

                override fun onActivityPaused(activity: Activity) {
                    if (currentActivity?.get() === activity) {
                        // Keep the reference while paused: a dialog
                        // we presented pauses the activity beneath
                        // it, and dropping it would strand the
                        // in-flight verification.
                    }
                }

                override fun onActivityDestroyed(activity: Activity) {
                    if (currentActivity?.get() === activity) {
                        currentActivity = null
                    }
                }

                override fun onActivityCreated(
                    activity: Activity,
                    savedInstanceState: Bundle?,
                ) = Unit

                override fun onActivityStarted(activity: Activity) = Unit
                override fun onActivityStopped(activity: Activity) = Unit
                override fun onActivitySaveInstanceState(
                    activity: Activity,
                    outState: Bundle,
                ) = Unit
            },
        )
    }

    /**
     * Opens [request] and blocks the calling (script) thread
     * until the callback URL arrives, the user cancels, or the
     * timeout expires. Throws with an honest reason otherwise.
     */
    fun open(extensionId: String, request: AuthRequest): String {
        val checked = request.checked()
        if (!busy.compareAndSet(false, true)) {
            throw IllegalStateException(
                "another verification page is already open",
            )
        }
        try {
            val activity = currentActivity?.get()
                ?.takeIf { !it.isFinishing && !it.isDestroyed }
                ?: throw IllegalStateException(
                    "no UMtify screen is open to show the " +
                        "verification page; open UMtify and retry",
                )
            val timeoutMs = if (checked.hidden) {
                HIDDEN_TIMEOUT_MS
            } else {
                VISIBLE_TIMEOUT_MS
            }
            val latch = CountDownLatch(1)
            val done = AtomicBoolean(false)
            var resultUrl: String? = null
            var failure: String? = null
            var dialog: Dialog? = null
            var webView: WebView? = null

            fun finish(url: String?, error: String?) {
                if (!done.compareAndSet(false, true)) return
                resultUrl = url
                failure = error
                Handler(Looper.getMainLooper()).post {
                    runCatching { dialog?.dismiss() }
                    webView?.let { view ->
                        runCatching {
                            view.stopLoading()
                            (view.parent as? ViewGroup)?.removeView(view)
                            view.destroy()
                        }
                    }
                }
                latch.countDown()
            }

            Handler(Looper.getMainLooper()).post {
                if (activity.isFinishing || activity.isDestroyed) {
                    finish(null, "the UMtify screen closed before verification opened")
                    return@post
                }
                runCatching {
                    val view = buildWebView(
                        activity, extensionId, checked,
                        onCallback = { url -> finish(url, null) },
                        onError = { message -> finish(null, message) },
                    )
                    webView = view
                    if (!checked.hidden) {
                        dialog = buildDialog(activity, extensionId, view) {
                            finish(null, "verification cancelled")
                        }
                        dialog?.show()
                    }
                    view.loadUrl(checked.url)
                }.onFailure { error ->
                    Log.w(TAG, "auth page failed for $extensionId: ${error.message}")
                    finish(null, "verification page could not open: ${error.message}")
                }
            }

            val completed = latch.await(
                timeoutMs + 10_000L, TimeUnit.MILLISECONDS,
            )
            if (!completed || (!done.get())) {
                finish(
                    null,
                    if (checked.hidden) {
                        "silent verification did not complete"
                    } else {
                        "verification timed out"
                    },
                )
                // Give the cleanup post a moment; the answer is
                // already decided either way.
                latch.await(2, TimeUnit.SECONDS)
            }
            resultUrl?.let { return it }
            throw IllegalStateException(failure ?: "verification did not complete")
        } finally {
            busy.set(false)
        }
    }

    private fun buildWebView(
        activity: Activity,
        extensionId: String,
        request: AuthRequest,
        onCallback: (String) -> Unit,
        onError: (String) -> Unit,
    ): WebView {
        val authHost = URI(request.url).host?.lowercase().orEmpty()
        val view = WebView(activity)
        if (!applyProfile(view, extensionId)) {
            view.destroy()
            throw IllegalStateException(
                "verification needs a WebView with profile isolation; " +
                    "update Android System WebView and retry",
            )
        }
        view.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            userAgentString = CHROME_ANDROID_UA
            setSupportMultipleWindows(false)
            javaScriptCanOpenWindowsAutomatically = false
            allowFileAccess = false
            allowContentAccess = false
        }
        runCatching {
            val cookies = CookieManager.getInstance()
            cookies.setAcceptCookie(true)
            cookies.setAcceptThirdPartyCookies(view, true)
        }
        view.webChromeClient = WebChromeClient()
        view.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                webView: WebView,
                webRequest: WebResourceRequest,
            ): Boolean {
                val url = webRequest.url.toString()
                if (AuthUrlPolicy.isCallback(request, url)) {
                    onCallback(url)
                    return true
                }
                if (webRequest.isForMainFrame &&
                    !AuthUrlPolicy.navigationAllowed(authHost, url)
                ) {
                    Log.w(TAG, "blocked auth navigation away from $authHost")
                    return true
                }
                return false
            }

            override fun shouldInterceptRequest(
                webView: WebView,
                webRequest: WebResourceRequest,
            ): WebResourceResponse? {
                val url = webRequest.url.toString()
                if (AuthUrlPolicy.isCallback(request, url)) {
                    // Some challenge redirects surface here first;
                    // hand the full URL to the script and stop
                    // the load either way.
                    Handler(Looper.getMainLooper()).post { onCallback(url) }
                    return emptyResponse()
                }
                if (!AuthUrlPolicy.subresourceAllowed(url)) {
                    return emptyResponse()
                }
                return null
            }

            override fun onPageStarted(
                webView: WebView,
                url: String?,
                favicon: android.graphics.Bitmap?,
            ) {
                if (url != null && AuthUrlPolicy.isCallback(request, url)) {
                    webView.stopLoading()
                    onCallback(url)
                }
            }

            override fun onReceivedError(
                webView: WebView,
                webRequest: WebResourceRequest,
                error: WebResourceError,
            ) {
                if (webRequest.isForMainFrame) {
                    onError(
                        "verification page failed to load " +
                            "(${error.errorCode})",
                    )
                }
            }

            override fun onReceivedSslError(
                webView: WebView,
                handler: android.webkit.SslErrorHandler,
                error: android.net.http.SslError,
            ) {
                handler.cancel()
                onError("verification page presented an invalid certificate")
            }
        }
        return view
    }

    private fun emptyResponse(): WebResourceResponse =
        WebResourceResponse(
            "text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)),
        )

    /** True only when the view really runs in the extension's own profile. */
    private fun applyProfile(view: WebView, extensionId: String): Boolean {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
            Log.w(TAG, "WebView multi-profile unavailable; refusing shared-jar auth page")
            return false
        }
        return runCatching {
            val name = profileName(extensionId)
            ProfileStore.getInstance().getOrCreateProfile(name)
            WebViewCompat.setProfile(view, name)
            true
        }.onFailure { error ->
            Log.w(TAG, "auth profile setup failed: ${error.message}")
        }.getOrDefault(false)
    }

    /**
     * Must stay identical to ExtensionManager's authProfileName,
     * which deletes this profile on uninstall.
     */
    internal fun profileName(extensionId: String): String {
        val clean = extensionId.lowercase()
            .replace(Regex("[^a-z0-9]+"), "_")
            .trim('_')
            .take(40)
            .ifEmpty { "extension" }
        val hash = java.security.MessageDigest.getInstance("SHA-256")
            .digest(extensionId.toByteArray())
            .joinToString("") { "%02x".format(it) }
            .take(8)
        return "umtify_ext_${clean}_$hash"
    }

    private fun buildDialog(
        activity: Activity,
        extensionId: String,
        webView: WebView,
        onCancel: () -> Unit,
    ): Dialog {
        val dialog = Dialog(activity)
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(17, 17, 19))
        }
        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(48, 32, 24, 16)
        }
        val titles = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f,
            )
        }
        titles.addView(
            TextView(activity).apply {
                text = "UMtify"
                setTextColor(Color.WHITE)
                textSize = 18f
            },
        )
        titles.addView(
            TextView(activity).apply {
                text = extensionId
                setTextColor(Color.rgb(170, 170, 178))
                textSize = 12f
            },
        )
        header.addView(titles)
        header.addView(
            Button(activity).apply {
                text = "Close"
                setOnClickListener { onCancel() }
            },
        )
        root.addView(header)
        root.addView(
            ProgressBar(
                activity, null, android.R.attr.progressBarStyleHorizontal,
            ).apply { isIndeterminate = true },
        )
        root.addView(
            webView,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f,
            ),
        )
        dialog.setContentView(root)
        dialog.setCancelable(true)
        dialog.setCanceledOnTouchOutside(false)
        dialog.setOnCancelListener { onCancel() }
        dialog.window?.setLayout(
            ViewGroup.LayoutParams.MATCH_PARENT,
            (activity.resources.displayMetrics.heightPixels * 0.92).toInt(),
        )
        return dialog
    }
}
