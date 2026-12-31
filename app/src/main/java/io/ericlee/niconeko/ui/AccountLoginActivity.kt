package io.ericlee.niconeko.ui

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import io.ericlee.niconeko.data.account.OfficialLoginPolicy
import io.ericlee.niconeko.data.account.OfficialLoginSession
import io.ericlee.niconeko.data.preferences.AppPreferences
import io.ericlee.niconeko.ui.components.NicoIcon
import io.ericlee.niconeko.ui.components.NicoSymbol
import io.ericlee.niconeko.ui.theme.NicoTheme
import java.io.ByteArrayInputStream

/** Official account pages use a normal Activity host; account sessions leave it only in memory. */
class AccountLoginActivity : ComponentActivity() {
    private var webView: WebView? = null
    private var cookies: CookieManager? = null
    private var attempt = 0L
    private var ending = false
    private var succeeded = false
    private var resultDelivered = false
    private var cookieCleanupRequested = false
    private var loading by mutableStateOf(true)
    private var error by mutableStateOf<String?>(null)
    private var viewRevision by mutableIntStateOf(0)

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge()
        setResult(RESULT_CANCELED)
        attempt = OfficialLoginSession.begin()
        onBackPressedDispatcher.addCallback(this) {
            val page = webView
            if (!ending && page?.canGoBack() == true) {
                error = null
                page.goBack()
            } else closeLogin()
        }
        val settings = AppPreferences(getSharedPreferences("niconeko", MODE_PRIVATE)).settings.value
        setContent {
            NicoTheme(settings) {
                Scaffold(topBar = {
                    TopAppBar(title = { Text("登录") }, navigationIcon = {
                        IconButton(onClick = ::closeLogin, enabled = !ending) {
                            NicoIcon(NicoSymbol.Close, "关闭")
                        }
                    })
                }) { padding ->
                    Column(Modifier.fillMaxSize().padding(padding).imePadding()) {
                        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                        Box(Modifier.weight(1f).fillMaxWidth()) {
                            androidx.compose.runtime.key(viewRevision) {
                                AndroidView(factory = { createLoginView() }, modifier = Modifier.fillMaxSize())
                            }
                            error?.let { message ->
                                androidx.compose.material3.Surface(Modifier.fillMaxSize()) {
                                    Column(Modifier.fillMaxSize().padding(24.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically)) {
                                        Text(message, color = MaterialTheme.colorScheme.error)
                                        Button(onClick = ::retry, enabled = !ending) { Text("重试") }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // The official sign-in and challenge forms need JS. OfficialLoginPolicy gates top-level navigation.
    @SuppressLint("SetJavaScriptEnabled")
    private fun createLoginView(): View = try {
        WebView(this).apply {
            webView = this
            isSaveEnabled = false
            setSaveFromParentEnabled(false)
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            settings.domStorageEnabled = true
            settings.javaScriptEnabled = true
            runCatching { WebView.setWebContentsDebuggingEnabled(false) }
            val manager = CookieManager.getInstance()
            cookies = manager
            runCatching { manager.setAcceptThirdPartyCookies(this, true) }
            webChromeClient = object : WebChromeClient() {
                override fun onPermissionRequest(request: PermissionRequest) = request.deny()
                override fun onConsoleMessage(consoleMessage: ConsoleMessage): Boolean = true
            }
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    if (request.isForMainFrame && completeLogin(request.url.toString())) return true
                    val allowed = OfficialLoginPolicy.allowNavigation(request.url.toString(), request.isForMainFrame)
                    if (!allowed && request.isForMainFrame) fail("此登录链接不可用。")
                    return !allowed
                }

                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                    if (OfficialLoginPolicy.allowNavigation(request.url.toString(), request.isForMainFrame)) null else WebResourceResponse(
                        "text/plain", "UTF-8", 403, "Forbidden", emptyMap(), ByteArrayInputStream(ByteArray(0)))

                override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                    if (!ending) { loading = true; error = null }
                }

                override fun onPageFinished(view: WebView, url: String) {
                    if (ending) return
                    loading = false
                    completeLogin(url)
                }

                override fun onReceivedError(view: WebView, request: WebResourceRequest, failure: WebResourceError) {
                    if (request.isForMainFrame) fail("登录页面加载失败，请检查网络。")
                }

                override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                    if (request.isForMainFrame) fail("登录服务暂时不可用（HTTP ${response.statusCode}）。")
                }

                override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, failure: android.net.http.SslError) {
                    handler.cancel()
                    if (OfficialLoginPolicy.isCompletionUrl(failure.url)) fail("登录连接证书错误。")
                }

                override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                    fail("登录页面暂时不可用。")
                    releaseView()
                    return true
                }
            }
            manager.removeAllCookies {
                if (!ending && !isDestroyed && webView === this && OfficialLoginSession.isCurrent(attempt)) {
                    try {
                        if (manager.hasCookies()) fail("无法清除旧登录状态，请重试。")
                        else loadUrl(OfficialLoginPolicy.LOGIN_URL)
                    } catch (_: Exception) { fail("登录页面加载失败。") }
                }
            }
        }
    } catch (_: Exception) {
        releaseView()
        View(this).apply { post { fail("系统登录组件不可用。") } }
    }

    private fun completeLogin(url: String): Boolean {
        if (ending || !OfficialLoginSession.isCurrent(attempt) || !OfficialLoginPolicy.isCompletionUrl(url)) return false
        val rawCookie = runCatching { cookies?.getCookie(OfficialLoginPolicy.COOKIE_URL) }.getOrNull()
        if (!OfficialLoginSession.offer(attempt, rawCookie)) return false
        succeeded = true
        closeLogin()
        return true
    }

    private fun fail(message: String) {
        if (ending || isDestroyed) return
        loading = false
        error = message
    }

    private fun retry() {
        if (ending) return
        releaseView()
        OfficialLoginSession.cancel(attempt)
        attempt = OfficialLoginSession.begin()
        succeeded = false
        cookieCleanupRequested = false
        error = null
        loading = true
        viewRevision += 1
    }

    private fun closeLogin() {
        if (ending) return
        ending = true
        releaseView()
        if (!OfficialLoginSession.isCurrent(attempt)) {
            succeeded = false
            finishLogin()
            return
        }
        cookieCleanupRequested = true
        val manager = cookies
        if (manager == null) finishLogin() else try {
            manager.removeAllCookies {
                if (isDestroyed) return@removeAllCookies
                if (!OfficialLoginSession.isCurrent(attempt)) {
                    succeeded = false
                    finishLogin()
                } else try {
                    if (manager.hasCookies()) cleanupFailed() else finishLogin()
                } catch (_: Exception) { cleanupFailed() }
            }
        } catch (_: Exception) {
            cleanupFailed()
        }
    }

    private fun cleanupFailed() {
        if (isDestroyed) return
        if (!OfficialLoginSession.isCurrent(attempt)) {
            succeeded = false
            finishLogin()
            return
        }
        OfficialLoginSession.cancel(attempt)
        attempt = OfficialLoginSession.begin()
        succeeded = false
        ending = false
        cookieCleanupRequested = false
        loading = false
        error = "无法清除登录状态，请重试。"
    }

    private fun finishLogin() {
        if (isDestroyed) return
        if (!OfficialLoginSession.isCurrent(attempt)) succeeded = false
        if (!succeeded) OfficialLoginSession.cancel(attempt)
        resultDelivered = true
        setResult(if (succeeded) RESULT_OK else RESULT_CANCELED,
            Intent().putExtra(EXTRA_ATTEMPT_ID, attempt))
        finish()
    }

    override fun onStart() {
        super.onStart()
        runCatching { webView?.onResume() }
    }

    override fun onStop() {
        runCatching { webView?.onPause() }
        super.onStop()
    }

    override fun onDestroy() {
        ending = true
        releaseView()
        if (!resultDelivered) {
            if (!cookieCleanupRequested && OfficialLoginSession.isCurrent(attempt)) {
                runCatching { cookies?.removeAllCookies(null) }
            }
            OfficialLoginSession.cancel(attempt)
        }
        super.onDestroy()
    }

    private fun releaseView() {
        webView?.apply {
            runCatching { stopLoading() }
            runCatching {
                webViewClient = WebViewClient()
                webChromeClient = WebChromeClient()
                (parent as? ViewGroup)?.removeView(this)
                removeAllViews()
            }
            runCatching { destroy() }
        }
        webView = null
    }

    companion object {
        const val EXTRA_ATTEMPT_ID = OfficialLoginPolicy.EXTRA_ATTEMPT_ID
    }
}
