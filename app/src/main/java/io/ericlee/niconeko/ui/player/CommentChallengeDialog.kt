package io.ericlee.niconeko.ui.player

import android.annotation.SuppressLint
import android.content.Context
import android.net.http.SslError
import androidx.core.net.toUri
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebMessage
import android.webkit.WebMessagePort
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.io.ByteArrayInputStream
import java.net.URI
import java.util.UUID
import org.json.JSONObject

@Composable
internal fun CommentChallengeDialog(controller: CommentChallengeController) {
    val request by controller.request.collectAsState()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(controller, lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) controller.cancel() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); controller.cancel() }
    }
    val current = request ?: return
    AlertDialog(onDismissRequest = controller::cancel, title = { Text("验证") },
        text = {
            if (current.error != null) Text(current.error, style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error)
            else key(current.id) { TurnstileContent(current, controller) }
        },
        confirmButton = { if (current.error != null) TextButton(onClick = controller::retry) { Text("重试") } },
        dismissButton = { TextButton(onClick = controller::cancel) { Text("取消") } })
}

@Composable
private fun TurnstileContent(request: CommentChallengeRequest, controller: CommentChallengeController) {
    val context = LocalContext.current
    var loading by remember(request.id) { mutableStateOf(true) }
    val created = remember(context, request.id) {
        runCatching {
            TurnstileView(context).apply {
                try {
                    initialize(request, controller) { loading = false }
                } catch (failure: Throwable) {
                    runCatching { release() }
                    throw failure
                }
            }
        }
    }
    val view = created.getOrNull()
    LaunchedEffect(request.id, view) {
        if (view == null) controller.fail(request.id, "当前设备无法打开验证控件，请重试。")
    }
    if (view != null) {
        DisposableEffect(view, request.id) {
            controller.attachResource(request.id, view::release)
            onDispose { controller.detachResource(request.id); view.release() }
        }
        Box(Modifier.fillMaxWidth().height(190.dp), contentAlignment = Alignment.Center) {
            AndroidView(factory = { view }, modifier = Modifier.fillMaxWidth().height(190.dp), onRelease = { it.release() })
            if (loading) CircularProgressIndicator()
        }
    } else Box(Modifier.fillMaxWidth().height(190.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
}

private class TurnstileView(context: Context) : WebView(context) {
    private val nonce = UUID.randomUUID().toString().replace("-", "")
    private var channel: Array<WebMessagePort>? = null
    private var bridged = false
    private var released = false

    // Turnstile requires JS. The page has a nonce CSP, a restricted origin and no main-frame navigation.
    @SuppressLint("SetJavaScriptEnabled")
    fun initialize(request: CommentChallengeRequest, controller: CommentChallengeController, onReady: () -> Unit) {
        fun fail() { controller.fail(request.id, "验证暂时无法完成，请重试。") }

        setBackgroundColor(android.graphics.Color.TRANSPARENT)
        settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            setSupportZoom(false)
            cacheMode = WebSettings.LOAD_NO_CACHE
            safeBrowsingEnabled = true
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
        webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean = true
            override fun onPermissionRequest(request: PermissionRequest?) { request?.deny() }
        }
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, resource: WebResourceRequest): Boolean =
                resource.isForMainFrame || !isTurnstileResourceAllowed(resource.url.toString())

            override fun shouldInterceptRequest(view: WebView, resource: WebResourceRequest): WebResourceResponse? =
                if (isTurnstileResourceAllowed(resource.url.toString())) null else blockedResource()

            override fun onPageFinished(view: WebView, url: String?) {
                if (released || bridged) return
                if (url != BASE_URL) { fail(); return }
                try {
                    val ports = createWebMessageChannel()
                    channel = ports
                    ports[0].setWebMessageCallback(object : WebMessagePort.WebMessageCallback() {
                        override fun onMessage(port: WebMessagePort, message: WebMessage?) {
                            if (released) return
                            val data = message?.data ?: return
                            if (data.length > 12_288) { fail(); return }
                            try {
                                val result = JSONObject(data)
                                when (result.optString("type")) {
                                    "ready" -> onReady()
                                    "success" -> controller.complete(request.id, result.optString("token"))
                                    "expired" -> controller.fail(request.id, "验证已过期，请重试。")
                                    "error" -> fail()
                                }
                            } catch (_: Exception) { fail() }
                        }
                    })
                    postWebMessage(WebMessage(nonce, arrayOf(ports[1])), BASE_ORIGIN.toUri())
                    bridged = true
                } catch (_: Exception) { controller.fail(request.id, "当前设备不支持验证通信，请重试。") }
            }

            override fun onReceivedError(view: WebView, resource: WebResourceRequest, error: WebResourceError) {
                if (resource.isForMainFrame) fail()
            }

            override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
                handler.cancel()
                fail()
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                controller.fail(request.id, "验证控件已中断，请重试。")
                return true
            }
        }
        loadDataWithBaseURL(BASE_URL, turnstileHtml(request.siteKey, nonce), "text/html", "UTF-8", null)
    }

    fun release() {
        if (Looper.myLooper() != Looper.getMainLooper()) { Handler(Looper.getMainLooper()).post { release() }; return }
        if (released) return
        released = true
        channel?.forEach { runCatching { it.close() } }
        channel = null
        stopLoading()
        webChromeClient = null
        webViewClient = WebViewClient()
        (parent as? ViewGroup)?.removeView(this)
        removeAllViews()
        destroy()
    }

}

internal fun isTurnstileResourceAllowed(url: String): Boolean = runCatching {
    val uri = URI(url)
    uri.scheme.equals("https", ignoreCase = true) && uri.host.equals("challenges.cloudflare.com", ignoreCase = true) &&
        uri.port in setOf(-1, 443) && uri.userInfo == null
}.getOrDefault(false)

private fun blockedResource() = WebResourceResponse("text/plain", "UTF-8", 403, "Blocked", emptyMap(), ByteArrayInputStream(ByteArray(0)))

private fun turnstileHtml(siteKey: String, nonce: String): String = """
    <!doctype html><html><head><meta name="viewport" content="width=device-width,initial-scale=1">
    <meta http-equiv="Content-Security-Policy" content="default-src 'none'; script-src 'nonce-$nonce' https://challenges.cloudflare.com; frame-src https://challenges.cloudflare.com; connect-src https://challenges.cloudflare.com; style-src 'unsafe-inline'; img-src data: https://challenges.cloudflare.com; worker-src blob:; base-uri 'none'; form-action 'none'">
    <style>html,body{margin:0;background:transparent}body{display:flex;align-items:center;justify-content:center;min-height:180px}</style>
    <script nonce="$nonce">
      let channel=null;const queued=[];
      function report(message){if(channel){channel.postMessage(JSON.stringify(message))}else{queued.push(message)}}
      window.addEventListener('message',function(event){if(event.data!==${JSONObject.quote(nonce)}||!event.ports||event.ports.length!==1)return;channel=event.ports[0];for(const message of queued.splice(0)){report(message)}});
      function onTurnstileLoaded(){try{turnstile.render('#challenge',{sitekey:${JSONObject.quote(siteKey)},size:'compact',theme:'auto',callback:function(token){report({type:'success',token:token})},'expired-callback':function(){report({type:'expired'})},'error-callback':function(){report({type:'error'})}});report({type:'ready'})}catch(error){report({type:'error'})}}
    </script></head><body><div id="challenge"></div>
    <script nonce="$nonce">const api=document.createElement('script');api.nonce=${JSONObject.quote(nonce)};api.src='https://challenges.cloudflare.com/turnstile/v0/api.js?onload=onTurnstileLoaded&render=explicit';api.async=true;api.onerror=function(){report({type:'error'})};document.body.appendChild(api)</script>
    </body></html>
""".trimIndent()

private const val BASE_ORIGIN = "https://www.nicovideo.jp"
private const val BASE_URL = "$BASE_ORIGIN/"
