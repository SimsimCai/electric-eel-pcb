package lab.rcprobe

import android.content.Intent
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.widget.Toast
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.ArrayDeque

class LiveActivity : ProbeActivity() {
    override val pageQuery = "?chat"
    private val ui = java.util.concurrent.Executor { runOnUiThread(it) }.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + ui)
    private val history by lazy { ChatHistory(filesDir) }
    private val models by lazy { ModelSettings(this) }
    private val maxParts by lazy { assets.open("design-limits.json").bufferedReader().use { JSONObject(it.readText()).getInt("maxParts") } }
    private val priceMessages = mutableMapOf<String,String>()
    private val screen: ChatScreen by lazy {
        ChatScreen(this,history,::send,::settings,::saveArtifact,::requestPrice,priceMessages,maxParts) { models.model }
    }
    private lateinit var page: WebView
    private var nextId = 0
    @Volatile private var pending: Pair<Int, CompletableDeferred<JSONObject>>? = null
    private val queue = ArrayDeque<Pair<JSONObject,JSONObject>>()
    private var running = false
    private var ready = false
    private var saving: File? = null
    private val packages = listOf("RC-P0.eprj3.zip","RC-P0-gerber.zip")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        saving = savedInstanceState?.getString("exportFile")?.let { File(filesDir,it) }
        savedInstanceState?.getString("chat")?.let { id ->
            screen.select(history.chats.objects().find { it.getString("id")==id })
        }
    }
    override fun onSaveInstanceState(outState: Bundle) {
        saving?.let { outState.putString("exportFile",it.relativeTo(filesDir).path) }
        outState.putString("chat",screen.selected?.optString("id"))
        super.onSaveInstanceState(outState)
    }
    override fun showPage(page: WebView) = screen.mount(page)
    private fun settings() = models.open { screen.render() }
    override fun attachAgent(page: WebView) {
        this.page = page
        page.addJavascriptInterface(object {
            @JavascriptInterface fun ready() = runOnUiThread {
                ready = true
                val once = File(filesDir,"koog-once.json")
                if (once.exists()) {
                    val cfg = try { JSONObject(once.readText()) } finally { check(once.delete()) }
                    val provider = cfg.optString("provider",models.provider)
                    if (cfg.has("key")) models.sessionKey(provider,cfg.getString("key"))
                    if (cfg.has("lcscKey")) models.sessionKey("lcsc",cfg.getString("lcscKey"))
                    if (cfg.has("wish")) {
                        val chat = history.newChat(cfg.getString("wish"))
                        val turn = history.append(chat,cfg.getString("wish"),provider,cfg.getString("model"))
                        turn.put("legacyProbe",true).put("firstCap330",cfg.optBoolean("firstCap330"))
                        screen.begin(chat); queue.add(chat to turn)
                    }
                }
                runQueue()
            }
            @JavascriptInterface fun complete(id: Int, value: String, error: String) {
                val (expected, reply) = pending ?: return
                if (id != expected) return
                if (error.isEmpty()) reply.complete(JSONObject(value))
                else reply.completeExceptionally(IllegalStateException(error))
            }
        },"KoogBridge")
    }
    private suspend fun local(name: String, args: JSONObject): JSONObject = withContext(ui) {
        val id = ++nextId
        val reply = CompletableDeferred<JSONObject>()
        pending = id to reply
        try {
            page.evaluateJavascript("window.runEdaTool(" + id + "," + JSONObject.quote(name) + "," + args + ")",null)
            withTimeout(180_000L) { reply.await() }
        } finally { pending = null }
    }
    private fun send(existing: JSONObject?, wish: String): Boolean {
        if (models.key(models.provider).isBlank()) {
            Toast.makeText(this,"请先设置这个模型服务的 API Key",Toast.LENGTH_SHORT).show()
            settings()
            return false
        }
        val chat = existing ?: history.newChat(wish)
        val turn = history.append(chat,wish,models.provider,models.model)
        queue.add(chat to turn); screen.begin(chat); runQueue()
        return true
    }
    private fun runQueue() {
        if (!ready || running || queue.isEmpty()) return
        running = true
        scope.launch {
            try {
                while (queue.isNotEmpty()) {
                    val (chat,turn) = queue.remove()
                    runTurn(chat,turn)
                }
            } finally { running=false }
        }
    }
    private suspend fun runTurn(chat: JSONObject, turn: JSONObject) {
        val provider = turn.getString("provider")
        val key = models.key(provider)
        val receipt = JSONObject()
        fun progress(text: String) {
            turn.put("progress",text)
            if (screen.selected === chat) screen.render()
        }
        turn.put("status","RUNNING")
        progress("正在理解电路需求…"); history.save()
        val context = if (turn.optBoolean("legacyProbe")) null else history.context(chat,turn)
        try {
            local("begin_turn",JSONObject())
            try {
                val rev = withTimeout(240_000L) { withContext(Dispatchers.IO) {
                    runBoardAgent(provider,turn.getString("model"),key,turn.getString("wish"),
                        turn.optBoolean("firstCap330"),receipt,maxParts,context,models.key("lcsc")) { name,args ->
                        withContext(ui) {
                            progress(when(name) {
                                "apply_and_simulate","simulate_design" -> "正在本机运行电路仿真…"
                                "search_parts" -> "正在检索嘉立创器件目录…"
                                "route_and_export","preview_board" -> "正在布线并检查铜线连接…"
                                else -> "正在选择器件…"
                            })
                        }
                        val answer = local(name,args)
                        withContext(ui) {
                            if (name=="plan_design" && answer.has("contract")) {
                                turn.put("plan",answer)
                                progress("已锁定验收指标，正在选料…")
                            } else if (name=="simulate_design" && answer.has("readings")) {
                                val attempts = turn.optJSONArray("simulations") ?: JSONArray().also { turn.put("simulations",it) }
                                attempts.put(JSONObject(answer.toString()).put("arguments",args))
                                progress(if (answer.getBoolean("pass")) "本机仿真达标，准备布线…" else "已将未达标读数交给模型改板…")
                            }
                        }
                        answer
                    }
                } }
                receipt.put("revision",rev)
            } catch(e: Exception) {
                if (e is CancellationException && e !is TimeoutCancellationException) throw e
                receipt.put("error",safeError(e,key))
            }
            val result = local("finish",receipt)
            val folder = history.folder(turn)
            val names = if (result.getString("status") == "EXPORTED") packages + "rc-probe.zip" else listOf("rc-probe.zip")
            withContext(Dispatchers.IO) {
                check(folder.isDirectory || folder.mkdirs())
                for (name in names) File(cacheDir,name).copyTo(File(folder,name))
            }
            for (field in result.keys()) turn.put(field,result.get(field))
            turn.put("message",receipt.optString("error",receipt.optString("hold")))
        } catch(e: Exception) {
            if (e is CancellationException && e !is TimeoutCancellationException) throw e
            turn.put("status","FAILED").put("message",safeError(e,key))
        }
        history.save()
        if (screen.selected === chat) screen.render()
        if (turn.optString("status")=="EXPORTED" && models.key("lcsc").isNotBlank()) requestPrice(turn)
    }
    private fun requestPrice(turn: JSONObject) {
        val key = models.key("lcsc")
        if (key.isEmpty()) {
            models.open {
                if (models.key("lcsc").isNotBlank()) requestPrice(turn) else screen.render()
            }
            return
        }
        val id = turn.getString("id")
        if (priceMessages[id]=="正在查询元件价格…") return
        priceMessages[id]="正在查询元件价格…"
        screen.render()
        scope.launch {
            try {
                val project = File(history.folder(turn),"RC-P0.eprj3.zip")
                val revision = turn.getString("revision")
                val cost = withContext(Dispatchers.IO) { quoteBoard(project,revision,key) }
                turn.put("cost",cost)
                history.save()
                priceMessages.remove(id)
            } catch(e: Exception) {
                if (e is CancellationException) throw e
                priceMessages[id] = when (e) {
                    is java.io.IOException -> "查价失败，请检查网络后重试"
                    is IllegalStateException -> "查价失败 · " + safeError(e,key)
                    else -> "工程或商城数据无法解析（${e.javaClass.simpleName}）"
                }
            }
            screen.render()
        }
    }
    private fun safeError(error: Exception, key: String): String {
        val text = (error.message ?: error.javaClass.simpleName)
        return (if (key.isEmpty()) text else text.replace(key,"[redacted]")).take(700)
    }
    private fun saveArtifact(turn: JSONObject,name: String) {
        val file = File(history.folder(turn),name)
        if (!file.isFile) {
            Toast.makeText(this,"未找到本轮导出文件",Toast.LENGTH_SHORT).show()
            return
        }
        saving = file
        startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE); type="application/zip"; putExtra(Intent.EXTRA_TITLE,name)
        },40)
    }
    @Deprecated("Platform result API")
    override fun onActivityResult(requestCode: Int,resultCode: Int,data: Intent?) {
        super.onActivityResult(requestCode,resultCode,data)
        if (requestCode != 40) return
        val file=saving ?: return
        saving=null
        if(resultCode == RESULT_OK) {
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        requireNotNull(contentResolver.openOutputStream(requireNotNull(data?.data))).use { out ->
                            file.inputStream().use { it.copyTo(out) }
                        }
                    }
                    Toast.makeText(this@LiveActivity,"已保存 " + file.name,Toast.LENGTH_SHORT).show()
                } catch(e: java.io.IOException) {
                    Toast.makeText(this@LiveActivity,"保存失败：" + e.localizedMessage,Toast.LENGTH_LONG).show()
                }
            }
        }
    }
    @Deprecated("Handle navigation on existing API levels")
    override fun onBackPressed() {
        if (screen.closeDrawer()) return
        if (screen.selected != null) screen.select(null) else super.onBackPressed()
    }
    override fun onDestroy() {
        scope.cancel()
        page.removeJavascriptInterface("KoogBridge")
        page.destroy()
        super.onDestroy()
    }
}
