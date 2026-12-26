package com.music.bitchord.ui.screens

import android.annotation.SuppressLint
import android.net.http.SslError
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.R
import com.music.bitchord.extensions.ExtensionAuth
import com.music.bitchord.extensions.ExtensionManager
import com.music.bitchord.extensions.PendingAuth
import java.net.URI

/**
 * Root overlay host for extension sign-in pages, beside the Discord /
 * Spotify login overlays in MainActivity. Renders only while
 * [ExtensionManager.pendingAuth] holds a page the user asked for; a
 * background hook can never put this on screen (the trigger gate in
 * ExtensionAuthRegistry refuses first).
 */
@Composable
fun ExtensionAuthOverlayHost() {
    val pending by ExtensionManager.pendingAuth.collectAsStateWithLifecycle()
    pending?.let { auth ->
        key(auth.id) {
            ExtensionAuthScreen(auth)
        }
    }
}

/**
 * UMtify-branded verification page for one extension.
 *
 * Isolation: where the device WebView supports multi-profile
 * (androidx.webkit `MULTI_PROFILE`), the page runs in a per-extension
 * profile — cookies and storage separate from UMtify's own Google /
 * Discord / Spotify sign-ins and from other extensions, deletable on
 * sign-out/uninstall. Where it does not, the default profile is shared
 * and the chrome says so honestly instead of claiming isolation.
 *
 * Navigation is https-only. The declared callback is matched exactly
 * (see [ExtensionAuth.callbackMatches]) and intercepted before load —
 * a custom-scheme callback is never fetched. Cancel/back delivers an
 * error result to the extension; the 180s timeout lives in
 * [ExtensionManager].
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun ExtensionAuthScreen(auth: PendingAuth) {
    var currentHost by remember(auth.id) {
        mutableStateOf(runCatching { URI(auth.url).host }.getOrNull().orEmpty())
    }
    var pageError by remember(auth.id) { mutableStateOf(false) }
    var unavailable by remember(auth.id) { mutableStateOf(false) }
    var loading by remember(auth.id) { mutableStateOf(true) }
    val webViewHolder = remember(auth.id) { arrayOfNulls<WebView>(1) }
    val isolated = remember(auth.id) {
        runCatching {
            androidx.webkit.WebViewFeature.isFeatureSupported(
                androidx.webkit.WebViewFeature.MULTI_PROFILE,
            )
        }.getOrDefault(false)
    }

    fun cancel() = ExtensionManager.cancelAuth(auth.id, "cancelled")

    BackHandler {
        val view = webViewHolder[0]
        if (view != null && view.canGoBack()) view.goBack() else cancel()
    }

    DisposableEffect(auth.id) {
        onDispose {
            webViewHolder[0]?.let { view ->
                view.stopLoading()
                view.webViewClient = WebViewClient()
                view.webChromeClient = null
                (view.parent as? ViewGroup)?.removeView(view)
                view.destroy()
            }
            webViewHolder[0] = null
        }
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {
        Column(modifier = Modifier.fillMaxSize().navigationBarsPadding()) {
            Row(
                modifier = Modifier.fillMaxWidth().statusBarsPadding()
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = { cancel() }) {
                    Icon(
                        Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.extensions_cancel),
                        tint = MaterialTheme.colorScheme.onBackground,
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = auth.extensionName,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onBackground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = stringResource(
                            R.string.extensions_auth_stays, auth.extensionName,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(
                    onClick = { webViewHolder[0]?.reload() },
                    enabled = !unavailable,
                ) {
                    Icon(
                        Icons.Rounded.Refresh,
                        contentDescription = stringResource(R.string.extensions_refresh),
                        tint = MaterialTheme.colorScheme.onBackground,
                    )
                }
            }
            Text(
                text = currentHost,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
            )
            if (!isolated && !unavailable) {
                Text(
                    text = stringResource(R.string.extensions_auth_shared_profile),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
                )
            }
            if (pageError && !unavailable) {
                Text(
                    text = stringResource(R.string.extensions_auth_page_error),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
                )
            }
            if (loading && !unavailable) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            if (unavailable) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                ) {
                    Text(
                        text = stringResource(R.string.extensions_auth_unavailable),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    Button(
                        onClick = {
                            ExtensionManager.cancelAuth(auth.id, "webview unavailable")
                        },
                        modifier = Modifier.padding(top = 12.dp),
                    ) {
                        Text(stringResource(R.string.extensions_cancel))
                    }
                }
            } else {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { context ->
                        val webView = runCatching { WebView(context) }.getOrNull()
                        if (webView == null) {
                            // No WebView package on this device: honest
                            // fallback instead of a crash or a blank page.
                            Handler(Looper.getMainLooper()).post {
                                loading = false
                                unavailable = true
                            }
                            return@AndroidView View(context)
                        }
                        webView.apply {
                            // MATCH_PARENT, not the WRAP_CONTENT Compose
                            // hands a bare view: see DiscordLoginScreen.
                            layoutParams = ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT,
                            )
                            if (isolated) {
                                runCatching {
                                    androidx.webkit.WebViewCompat.setProfile(
                                        this,
                                        ExtensionAuth.profileName(auth.extensionId),
                                    )
                                }
                            }
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.allowFileAccess = false
                            settings.allowContentAccess = false
                            settings.mixedContentMode =
                                WebSettings.MIXED_CONTENT_NEVER_ALLOW
                            settings.safeBrowsingEnabled = true
                            settings.javaScriptCanOpenWindowsAutomatically = false
                            settings.setSupportMultipleWindows(false)
                            settings.setSupportZoom(true)
                            settings.builtInZoomControls = true
                            settings.displayZoomControls = false
                            CookieManager.getInstance()
                                .setAcceptThirdPartyCookies(this, false)

                            fun checkCallback(url: String?): Boolean {
                                if (url != null &&
                                    ExtensionAuth.callbackMatches(auth.callback, url)
                                ) {
                                    stopLoading()
                                    ExtensionManager.completeAuth(auth.id, url)
                                    return true
                                }
                                return false
                            }

                            fun noteUrl(url: String?) {
                                runCatching { URI(url).host }.getOrNull()
                                    ?.takeIf { it.isNotBlank() }
                                    ?.let { currentHost = it }
                            }

                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(
                                    view: WebView,
                                    request: WebResourceRequest,
                                ): Boolean {
                                    val url = request.url?.toString()
                                    if (checkCallback(url)) return true
                                    val scheme = request.url?.scheme?.lowercase()
                                    // https only: http, intent, market and
                                    // every other scheme stay unloaded.
                                    return scheme != "https"
                                }

                                override fun onPageStarted(
                                    view: WebView?,
                                    url: String?,
                                    favicon: android.graphics.Bitmap?,
                                ) {
                                    // Server redirects to an https callback
                                    // may not pass shouldOverrideUrlLoading.
                                    if (checkCallback(url)) return
                                    pageError = false
                                    loading = true
                                    noteUrl(url)
                                }

                                override fun doUpdateVisitedHistory(
                                    view: WebView?,
                                    url: String?,
                                    isReload: Boolean,
                                ) {
                                    // SPA pushState onto the callback URL.
                                    if (checkCallback(url)) return
                                    noteUrl(url)
                                }

                                override fun onPageFinished(view: WebView?, url: String?) {
                                    loading = false
                                    noteUrl(url)
                                }

                                override fun onReceivedError(
                                    view: WebView?,
                                    request: WebResourceRequest?,
                                    error: WebResourceError?,
                                ) {
                                    if (request?.isForMainFrame == true) {
                                        loading = false
                                        pageError = true
                                    }
                                }

                                override fun onReceivedSslError(
                                    view: WebView?,
                                    handler: SslErrorHandler?,
                                    error: SslError?,
                                ) {
                                    // Never proceed past a bad certificate
                                    // on a sign-in page.
                                    handler?.cancel()
                                    loading = false
                                    pageError = true
                                }
                            }
                            webChromeClient = object : WebChromeClient() {
                                override fun onProgressChanged(
                                    view: WebView?,
                                    newProgress: Int,
                                ) {
                                    loading = newProgress < 100
                                }
                            }
                            webViewHolder[0] = this
                            loadUrl(auth.url)
                        }
                    },
                )
            }
        }
    }
}
