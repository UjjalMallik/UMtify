package com.music.bitchord.extensions

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import java.net.URI

/**
 * Full-height AMOLED + Liquid Crystal Glass verification sheet for Mornye extensions.
 *
 * Loads the extension's verification / Turnstile / OAuth page inside a hardened WebView
 * with JavaScript, DOM storage, and third-party cookies enabled, and automatically detects
 * callback redirects, captured tokens/grants, or `cf_clearance` cookies.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun MornyeVerifySheet(
    extensionId: String,
    pageUrl: String,
    onIsCallback: (String) -> Boolean,
    onVerified: (callbackUrl: String?, capturedCookies: Map<String, String>) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var loading by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    var completed by remember { mutableStateOf(false) }
    val collectedCookies = remember { LinkedHashMap<String, String>() }

    val latestIsCallback by rememberUpdatedState(onIsCallback)
    val latestOnVerified by rememberUpdatedState(onVerified)
    val latestOnDismiss by rememberUpdatedState(onDismiss)

    BackHandler {
        if (!completed) latestOnDismiss()
    }

    fun finishWithCallback(callbackUrl: String?) {
        if (completed) return
        completed = true
        runCatching { CookieManager.getInstance().flush() }
        latestOnVerified(callbackUrl, collectedCookies.toMap())
    }

    fun captureCookiesFor(url: String?) {
        if (url.isNullOrBlank() || !url.startsWith("https://", ignoreCase = true)) return
        val raw = runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull()
        if (!raw.isNullOrBlank()) {
            collectedCookies[url] = raw
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        // Liquid Crystal Glass top bar with Cancel on left and Verify title
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 12.dp, vertical = 8.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(Color(0xFF111111).copy(alpha = 0.88f))
                .border(0.8.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(18.dp))
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = { if (!completed) latestOnDismiss() }) {
                Text(
                    text = "Cancel",
                    color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.titleMedium,
                )
            }
            Spacer(Modifier.width(8.dp))
            Text(
                text = "Verify",
                color = Color.White,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = {
                captureCookiesFor(pageUrl)
                finishWithCallback(null)
            }) {
                Text(
                    text = "Done",
                    color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                )
            }
        }

        if (loading && !failed) {
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.dp),
                color = MaterialTheme.colorScheme.primary,
                trackColor = Color.White.copy(alpha = 0.08f),
            )
        }

        if (failed) {
            Text(
                text = "Could not load the verification page. Check your connection and try again.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            )
        }

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            AndroidView(
                factory = { ctx ->
                    WebView(ctx).apply {
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT,
                        )
                        setBackgroundColor(android.graphics.Color.BLACK)
                        val cookieManager = CookieManager.getInstance()
                        cookieManager.setAcceptCookie(true)
                        cookieManager.setAcceptThirdPartyCookies(this, true)

                        settings.apply {
                            javaScriptEnabled = true
                            domStorageEnabled = true
                            cacheMode = WebSettings.LOAD_NO_CACHE
                            allowFileAccess = false
                            allowContentAccess = false
                            @Suppress("DEPRECATION")
                            allowFileAccessFromFileURLs = false
                            @Suppress("DEPRECATION")
                            allowUniversalAccessFromFileURLs = false
                            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                            setSupportMultipleWindows(false)
                            javaScriptCanOpenWindowsAutomatically = false
                        }

                        addJavascriptInterface(
                            object {
                                @JavascriptInterface
                                fun onCallbackUrl(url: String?) {
                                    if (!url.isNullOrBlank() && latestIsCallback(url)) {
                                        post { finishWithCallback(url) }
                                    }
                                }
                            },
                            "__umtifyVerify",
                        )

                        webChromeClient = object : WebChromeClient() {
                            override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean = true
                        }

                        webViewClient = object : WebViewClient() {
                            private fun evaluateNavigation(url: String): Boolean {
                                if (completed) return true
                                if (isDangerousScheme(url)) return true
                                captureCookiesFor(url)
                                if (latestIsCallback(url)) {
                                    finishWithCallback(url)
                                    return true
                                }
                                return !isAllowedPage(url)
                            }

                            override fun shouldOverrideUrlLoading(
                                view: WebView?,
                                request: WebResourceRequest?,
                            ): Boolean {
                                val url = request?.url?.toString() ?: return true
                                if (!request.isForMainFrame) {
                                    return !url.startsWith("https://", ignoreCase = true)
                                }
                                return evaluateNavigation(url)
                            }

                            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                if (url != null && evaluateNavigation(url)) {
                                    view?.stopLoading()
                                    return
                                }
                                loading = true
                            }

                            override fun onPageFinished(view: WebView?, url: String?) {
                                loading = false
                                if (url != null) {
                                    captureCookiesFor(url)
                                    // Inject lightweight observer for SPA/history-push callback URLs
                                    view?.evaluateJavascript(
                                        """
                                        (function() {
                                            if (window.__umtifyVerifyHooked) return;
                                            window.__umtifyVerifyHooked = true;
                                            try {
                                                if (window.__umtifyVerify && window.location && window.location.href) {
                                                    window.__umtifyVerify.onCallbackUrl(window.location.href);
                                                }
                                            } catch (e) {}
                                        })();
                                        """.trimIndent(),
                                        null,
                                    )
                                }
                            }

                            override fun onReceivedError(
                                view: WebView?,
                                request: WebResourceRequest?,
                                error: WebResourceError?,
                            ) {
                                if (request?.isForMainFrame == true) failed = true
                            }

                            override fun onReceivedHttpError(
                                view: WebView?,
                                request: WebResourceRequest?,
                                errorResponse: WebResourceResponse?,
                            ) {
                                val code = errorResponse?.statusCode ?: 0
                                // Cloudflare Turnstile interstitials return 403/503 while solving — do not treat as fatal
                                if (request?.isForMainFrame == true && code >= 500 && code != 503) {
                                    failed = true
                                }
                            }
                        }

                        if (isAllowedPage(pageUrl)) {
                            loadUrl(pageUrl)
                        } else {
                            failed = true
                        }
                    }
                },
                modifier = Modifier.fillMaxSize(),
                onRelease = { view ->
                    runCatching {
                        view.stopLoading()
                        view.removeJavascriptInterface("__umtifyVerify")
                        view.destroy()
                    }
                },
            )
        }
    }

    LaunchedEffect(extensionId, pageUrl) {
        failed = false
        completed = false
    }
}

private val DANGEROUS_SCHEMES = setOf(
    "intent", "file", "javascript", "content", "data", "about", "blob", "android-app", "market",
)

private fun isDangerousScheme(url: String): Boolean {
    if (url == "about:blank") return false
    val scheme = runCatching { URI(url.trim()).scheme?.lowercase() }.getOrNull()
        ?: url.trim().substringBefore(':', "").lowercase()
    return scheme in DANGEROUS_SCHEMES
}

private fun isAllowedPage(url: String): Boolean {
    if (url == "about:blank") return true
    if (url.isBlank() || url != url.trim() || url.any { it.isISOControl() }) return false
    val uri = runCatching { URI(url) }.getOrNull() ?: return false
    return uri.scheme.equals("https", ignoreCase = true) && !uri.host.isNullOrBlank()
}

/**
 * Off-screen 1dp headless WebView host that silently completes non-interactive
 * Turnstile / cookie checks on app launch or token expiry without interrupting playback.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun MornyeSilentVerifyHost(
    extensionId: String,
    pageUrl: String,
    onIsCallback: (String) -> Boolean,
    onVerified: (callbackUrl: String?, capturedCookies: Map<String, String>) -> Unit,
    onTimeoutOrFailed: () -> Unit,
) {
    var completed by remember(extensionId, pageUrl) { mutableStateOf(false) }
    val collectedCookies = remember(extensionId, pageUrl) { LinkedHashMap<String, String>() }
    val latestIsCallback by rememberUpdatedState(onIsCallback)
    val latestOnVerified by rememberUpdatedState(onVerified)
    val latestOnTimeout by rememberUpdatedState(onTimeoutOrFailed)

    LaunchedEffect(extensionId, pageUrl) {
        kotlinx.coroutines.delay(8_000L)
        if (!completed) {
            completed = true
            latestOnTimeout()
        }
    }

    if (!isAllowedPage(pageUrl)) {
        LaunchedEffect(pageUrl) {
            if (!completed) {
                completed = true
                latestOnTimeout()
            }
        }
        return
    }

    Box(modifier = Modifier.size(1.dp).alpha(0f)) {
        AndroidView(
            factory = { ctx ->
                WebView(ctx).apply {
                    val cookieManager = CookieManager.getInstance()
                    cookieManager.setAcceptCookie(true)
                    cookieManager.setAcceptThirdPartyCookies(this, true)
                    settings.apply {
                        javaScriptEnabled = true
                        domStorageEnabled = true
                        cacheMode = WebSettings.LOAD_NO_CACHE
                        allowFileAccess = false
                        allowContentAccess = false
                        mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    }
                    addJavascriptInterface(
                        object {
                            @JavascriptInterface
                            fun onCallbackUrl(url: String?) {
                                if (!completed && !url.isNullOrBlank() && latestIsCallback(url)) {
                                    completed = true
                                    runCatching { CookieManager.getInstance().flush() }
                                    post { latestOnVerified(url, collectedCookies.toMap()) }
                                }
                            }
                        },
                        "__umtifyVerify",
                    )
                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                            val url = request?.url?.toString() ?: return true
                            if (completed || isDangerousScheme(url)) return true
                            runCatching { CookieManager.getInstance().getCookie(url) }
                                .getOrNull()
                                ?.takeIf { it.isNotBlank() }
                                ?.let { collectedCookies[url] = it }
                            if (latestIsCallback(url)) {
                                completed = true
                                runCatching { CookieManager.getInstance().flush() }
                                latestOnVerified(url, collectedCookies.toMap())
                                return true
                            }
                            return !isAllowedPage(url)
                        }

                        override fun onPageFinished(view: WebView?, url: String?) {
                            if (completed || url == null) return
                            runCatching { CookieManager.getInstance().getCookie(url) }
                                .getOrNull()
                                ?.takeIf { it.isNotBlank() }
                                ?.let { collectedCookies[url] = it }
                            view?.evaluateJavascript(
                                "(function(){try{if(window.__umtifyVerify&&window.location&&window.location.href){window.__umtifyVerify.onCallbackUrl(window.location.href);}}catch(e){}})();",
                                null,
                            )
                        }
                    }
                    loadUrl(pageUrl)
                }
            },
            onRelease = { view ->
                runCatching {
                    view.stopLoading()
                    view.removeJavascriptInterface("__umtifyVerify")
                    view.destroy()
                }
            },
        )
    }
}
