package lab.rcprobe

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.util.Base64
import android.util.Log
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewAssetLoader
import java.io.File

class ProbeActivity : Activity() {
    private val evidence get() = File(cacheDir, "rc-probe.zip")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        evidence.delete()
        val loader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this)).build()
        val page = WebView(this)
        page.settings.javaScriptEnabled = true
        page.settings.allowFileAccess = false
        page.settings.allowContentAccess = false
        page.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
                val response = loader.shouldInterceptRequest(request.url)
                if (response == null) {
                    Log.w("RcProbe", "BLOCKED " + request.url.host)
                    return WebResourceResponse("text/plain", "UTF-8", 403, "Blocked", emptyMap(), null)
                }
                if (request.url.path?.endsWith(".mjs") == true) response.mimeType = "application/javascript"
                return response
            }
        }
        page.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(message: ConsoleMessage): Boolean {
                Log.i("RcProbe", message.message().take(500) + " @" + message.lineNumber())
                return true
            }
        }
        page.addJavascriptInterface(object {
            @JavascriptInterface fun record(base64: String) {
                evidence.writeBytes(Base64.decode(base64, Base64.DEFAULT))
                Log.i("RcProbe", "EVIDENCE " + evidence.length())
            }
            @JavascriptInterface fun save() = runOnUiThread {
                startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "application/zip"
                    putExtra(Intent.EXTRA_TITLE, "rc-probe-evidence.zip")
                }, 1)
            }
        }, "Probe")
        setContentView(page)
        page.loadUrl("https://appassets.androidplatform.net/assets/index.html")
    }

    @Deprecated("Platform activity result used by the probe")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 1 && resultCode == RESULT_OK) {
            contentResolver.openOutputStream(requireNotNull(data?.data))!!.use { output ->
                evidence.inputStream().use { it.copyTo(output) }
            }
        }
    }
}
