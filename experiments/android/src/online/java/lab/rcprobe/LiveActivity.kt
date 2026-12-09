package lab.rcprobe

import android.app.AlertDialog
import android.text.InputType
import android.util.Log
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.widget.EditText
import android.widget.LinearLayout
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.io.File

class LiveActivity : ProbeActivity() {
    override val pageQuery = "?live"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var page: WebView
    private var nextId = 0
    @Volatile private var pending: Pair<Int, CompletableDeferred<JSONObject>>? = null

    override fun attachAgent(page: WebView) {
        this.page = page
        page.addJavascriptInterface(object {
            @JavascriptInterface fun ready() = runOnUiThread { configure() }
            @JavascriptInterface fun complete(id: Int, value: String, error: String) {
                val (expected, reply) = pending ?: return
                if (id != expected) return
                if (error.isEmpty()) reply.complete(JSONObject(value))
                else reply.completeExceptionally(IllegalStateException(error))
            }
        }, "KoogBridge")
    }

    private suspend fun local(name: String, args: JSONObject): JSONObject {
        val id = ++nextId
        val reply = CompletableDeferred<JSONObject>()
        pending = id to reply
        try {
            runOnUiThread {
                page.evaluateJavascript("window.runEdaTool(" + id + "," + JSONObject.quote(name) + "," + args + ")", null)
            }
            return withTimeout(180_000L) { reply.await() }
        } finally {
            pending = null
        }
    }

    private fun configure() {
        val file = File(filesDir, "koog-once.json")
        if (file.isFile) {
            val config = try { JSONObject(file.readText()) } finally { check(file.delete()) }
            start(config)
            return
        }
        val fields = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun field(label: String, value: String = "") = EditText(this).apply {
            hint = label
            setText(value)
            fields.addView(this)
        }
        val wish = field("电路需求", "把 0–5V 信号缩到约 0–3V，低通截止约 100Hz")
        val provider = field("模型提供商（deepseek / openai）", "deepseek")
        val model = field("模型 ID", "deepseek-flash")
        val key = field("API Key").apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            isSaveEnabled = false
        }
        AlertDialog.Builder(this).setTitle("Koog 画 RC 板").setView(fields)
            .setNegativeButton("取消") { _, _ -> finish() }
            .setPositiveButton("开始") { _, _ ->
                val config = JSONObject().put("provider", provider.text.toString().trim())
                    .put("model", model.text.toString().trim()).put("wish", wish.text.toString())
                    .put("key", key.text.toString().trim())
                key.text.clear()
                start(config)
            }.show()
    }

    private fun start(config: JSONObject) {
        scope.launch {
            val key = config.remove("key") as String
            val receipt = JSONObject()
            try {
                require(key.isNotBlank()) { "Missing API key" }
                val id = withTimeout(240_000L) {
                    runBoardAgent(config.getString("provider"), config.getString("model"), key,
                        config.getString("wish"), config.optBoolean("firstCap330"), receipt, invokeLocal = ::local)
                }
                receipt.put("revision", id)
            } catch (e: Exception) {
                if (e is CancellationException && e !is TimeoutCancellationException) throw e
                val message = if (key.isBlank()) "Missing API key" else
                    (e.message ?: e.javaClass.simpleName).replace(key, "[redacted]").take(1200)
                receipt.put("error", message)
                Log.e("RcKoog", message)
            }
            local("finish", receipt)
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
