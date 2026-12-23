package lab.rcprobe

import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.widget.ArrayAdapter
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
    private val photos by lazy { PhotoInput(this,scope,models) }
    private val maxParts by lazy { assets.open("design-limits.json").bufferedReader().use { JSONObject(it.readText()).getInt("maxParts") } }
    private val priceMessages = mutableMapOf<String,String>()
    private val screen: ChatScreen by lazy {
        ChatScreen(this,history,{ chat,wish -> send(chat,wish) },::settings,::saveArtifact,::requestPrice,::sample,::choosePart,::guide,
            { accept -> photos.choose(false,accept) },{ turn -> BoardOrder(this,scope).show(history.folder(turn),turn) },
            { turn -> send(screen.selected,"保留达标部分，按实测偏差修复这块板。",turn.getJSONObject("frozenContract"),turn.getString("id")) },
            priceMessages,maxParts) { models.model }
    }
    private lateinit var page: WebView
    private var nextId = 0
    @Volatile private var pending: Pair<Int, CompletableDeferred<JSONObject>>? = null
    private val queue = ArrayDeque<Pair<JSONObject,JSONObject>>()
    private var running = false
    private var planJob: Job? = null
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
                if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0 && once.exists()) {
                    val cfg = try { JSONObject(once.readText()) } finally { check(once.delete()) }
                    val provider = cfg.optString("provider",models.provider)
                    require(provider!="ark-plan") { "Agent Plan 仅支持本人在界面交互设计" }
                    if (cfg.has("key")) models.sessionKey(provider,cfg.getString("key"))
                    if (!cfg.has("wish")) models.sessionModel(provider,cfg.optString("model"))
                    if (cfg.has("lcscKey")) models.sessionKey("lcsc",cfg.getString("lcscKey"))
                    if (cfg.has("wish")) {
                        val chat = history.newChat(cfg.getString("wish"))
                        val turn = history.append(chat,cfg.getString("wish"),provider,cfg.getString("model"))
                        if (cfg.has("frozenContract")) turn.put("frozenContract",cfg.getJSONObject("frozenContract"))
                        else turn.put("legacyProbe",true).put("firstCap330",cfg.optBoolean("firstCap330"))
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
    private fun send(existing: JSONObject?, wish: String, contract: JSONObject? = null, repairId: String? = null): Boolean {
        if (models.provider=="ark-plan" && (!ready || running)) {
            Toast.makeText(this,"请等当前操作完成，再发起 Agent Plan 设计",Toast.LENGTH_SHORT).show()
            return false
        }
        if (models.key(models.provider).isBlank()) {
            Toast.makeText(this,"请先设置这个模型服务的 API Key",Toast.LENGTH_SHORT).show()
            settings()
            return false
        }
        val chat = existing ?: history.newChat(wish)
        val turn = history.append(chat,wish,models.provider,models.model)
        if (contract!=null) turn.put("frozenContract",contract)
        if (repairId!=null) turn.put("repairId",repairId)
        queue.add(chat to turn); screen.begin(chat); runQueue()
        return true
    }
    private fun sample(name: String) {
        if (name=="monitor-100") {
            val challenge = assets.open("$name.json").bufferedReader().use { JSONObject(it.readText()) }
            AlertDialog.Builder(this).setTitle(challenge.getString("title")).setMessage(challenge.getString("wish"))
                .setPositiveButton("开始设计") { _,_ -> send(null,challenge.getString("wish"),challenge.getJSONObject("contract")) }
                .setNeutralButton("离线重算样板") { _,_ -> sample("hundred") }
                .setNegativeButton("取消",null).show()
            return
        }
        val title = when (name) {
            "triple" -> "三路滤波板 · 100 / 80 / 100 Hz"
            "mixed" -> "五接口监测板 · 三路滤波与两路指示灯"
            else -> "100 位号 · 独立设计样板"
        }
        val chat = history.newChat(title)
        val turn = history.append(chat,title,"sample","离线重算").put("sample",name)
        queue.add(chat to turn); screen.begin(chat); runQueue()
    }
    private suspend fun sourceArgs(turn: JSONObject) = withContext(Dispatchers.IO) {
        val archive = File(history.folder(turn),"rc-probe.zip")
        JSONObject().put("revision",turn.getString("revision"))
            .put("source",Base64.encodeToString(archive.readBytes(),Base64.NO_WRAP))
    }
    private fun choosePart(t: JSONObject) {
        val chat = screen.selected ?: return
        if (!ready || running) {
            Toast.makeText(this,"请等本轮计算完成",Toast.LENGTH_SHORT).show()
            return
        }
        running = true
        scope.launch {
            try {
                val choices = (t.optJSONArray("substitutions") ?:
                    local("list_substitutions",sourceArgs(t)).getJSONArray("substitutions")).objects()
                if (choices.isEmpty()) {
                    Toast.makeText(this@LiveActivity,"没有已核对的同值同焊盘替代料",Toast.LENGTH_LONG).show()
                    return@launch
                }
                val merchant = models.key("lcsc")
                val prices = if (merchant.isBlank()) emptyList() else try {
                    withContext(Dispatchers.IO) {
                        replacementPrices(File(history.folder(t),"RC-P0.eprj3.zip"),choices,merchant)
                    }
                } catch (e: java.io.IOException) {
                    List(choices.size) { "网络查价失败，可继续复验" }
                } catch (e: IllegalStateException) {
                    List(choices.size) { "查价失败 · "+safeError(e,merchant) }
                } catch (e: org.json.JSONException) {
                    List(choices.size) { "查价数据无法解析，可继续复验" }
                }
                val labels = choices.mapIndexed { i,c ->
                    c.getString("ref")+" · "+c.getString("footprint")+"\n"+
                        c.getString("from")+"  "+c.getString("fromParameters")+"\n→ "+
                        c.getString("code")+"  "+c.getString("parameters")+
                        prices.getOrNull(i)?.let { "\n"+it }.orEmpty()
                }
                AlertDialog.Builder(this@LiveActivity).setTitle("保留铜线，复验换料")
                    .setAdapter(ArrayAdapter(this@LiveActivity,android.R.layout.simple_list_item_1,labels)) { _,i ->
                        val c = choices[i]
                        val wish = c.getString("ref")+"　"+c.getString("from")+" → "+c.getString("code")
                        val turn = history.append(chat,wish,"local","本机换料")
                            .put("sourceId",t.getString("id")).put("replacement",c)
                        queue.add(chat to turn); screen.begin(chat); runQueue()
                    }.setNegativeButton("取消",null).show()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Toast.makeText(this@LiveActivity,"无法读取原板 · "+e.message,Toast.LENGTH_LONG).show()
            } finally { running=false; runQueue() }
        }
    }
    private fun guide(turn: JSONObject) {
        scope.launch {
            try {
                val manual = withContext(Dispatchers.IO) { BoardGuide.load(history.folder(turn),turn) }
                manual.show(this@LiveActivity,{ fill -> photos.choose(true,fill) }) { name -> saveArtifact(turn,name) }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Toast.makeText(this@LiveActivity,"无法读取接线数据 · "+e.message,Toast.LENGTH_LONG).show()
            }
        }
    }
    private fun runQueue() {
        if (!ready || running || queue.isEmpty()) return
        running = true
        scope.launch {
            try {
                while (queue.isNotEmpty()) {
                    val (chat,turn) = queue.remove()
                    if (turn.getString("provider")=="ark-plan") {
                        val job = launch { runTurn(chat,turn) }
                        planJob = job
                        job.join()
                        planJob = null
                        if (job.isCancelled) {
                            turn.put("status","FAILED").put("message","已暂停后台调用，请回到前台重新发送需求。")
                            history.save()
                            if (screen.selected === chat) screen.render()
                        }
                    } else runTurn(chat,turn)
                }
            } finally { running=false }
        }
    }
    private suspend fun runTurn(chat: JSONObject, turn: JSONObject) {
        val provider = turn.getString("provider")
        val key = models.key(provider)
        val receipt = JSONObject().put("provider",provider)
        fun progress(text: String) {
            turn.put("progress",text)
            if (screen.selected === chat) screen.render()
        }
        turn.put("status","RUNNING")
        progress(when (provider) {
            "sample" -> "正在本机重算归档样板…"
            "local" -> "正在复验换料后的容差与铜线…"
            else -> "正在理解电路需求…"
        }); history.save()
        val context = if (turn.optBoolean("legacyProbe")) null else history.context(chat,turn)
        val previousDesign = if (turn.has("repairId")) chat.getJSONArray("turns").objects()
            .single { it.getString("id")==turn.getString("repairId") }.getJSONArray("simulations").objects().last() else null
        try {
            local("begin_turn",JSONObject())
            try {
                val rev = when (provider) {
                    "sample" -> {
                        val input = assets.open(turn.getString("sample")+".json").bufferedReader().use { JSONObject(it.readText()) }
                        receipt.put("provider",provider).put("sourceRevision",input.getString("sourceRevision"))
                        local("plan_design",input.getJSONObject("plan"))
                        for (search in input.getJSONArray("searches").objects()) local("search_parts",search)
                        val sim = local("simulate_design",input.getJSONObject("design"))
                        check(sim.getBoolean("pass")) { "样板仿真未通过" }
                        progress("正在布线并核对制造文件…")
                        local("route_and_export",JSONObject().put("revision",sim.getString("revision")))
                        sim.getString("revision")
                    }
                    "local" -> {
                        val original = chat.getJSONArray("turns").objects().single { it.getString("id")==turn.getString("sourceId") }
                        val c = turn.getJSONObject("replacement")
                        val swap = local("substitute_part",sourceArgs(original).put("ref",c.getString("ref")).put("code",c.getString("code")))
                        receipt.put("provider",provider).put("hold",swap.opt("hold"))
                        swap.getString("revision")
                    }
                    else -> withTimeout(240_000L) {
                        withContext(Dispatchers.IO) {
                            runBoardAgent(provider,turn.getString("model"),key,turn.getString("wish"),
                                turn.optBoolean("firstCap330"),receipt,maxParts,context,models.key("lcsc"),
                                turn.optJSONObject("frozenContract"),previousDesign) { name,args ->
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
                                    if (name=="search_parts") {
                                        progress("模型正在设计电路与分配引脚…")
                                    } else if (name=="plan_design") {
                                        turn.put("plan",answer)
                                        progress("已锁定验收指标，正在选料…")
                                    } else if (name=="simulate_design") {
                                        val attempts = turn.optJSONArray("simulations") ?: JSONArray().also { turn.put("simulations",it) }
                                        attempts.put(JSONObject(answer.toString()).put("arguments",args))
                                        progress(if (answer.getBoolean("pass")) "本机仿真达标，准备布线…" else "已将未达标读数交给模型改板…")
                                    }
                                }
                                answer
                            }
                        }
                    }
                }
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
        if (provider in boardModels && turn.optString("status")=="EXPORTED" && models.key("lcsc").isNotBlank()) requestPrice(turn)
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
        var text = (error.message ?: error.javaClass.simpleName).substringAfter("failed to execute due to the error: ")
            .removePrefix("Error: ").removeSuffix("!")
        for (secret in listOf(key,models.key("lcsc"))) if (secret.isNotBlank()) text = text.replace(secret,"[redacted]")
        return text.replace(Regex("sk-[A-Za-z0-9_.*-]+"),"[redacted]").take(700)
    }
    private fun saveArtifact(turn: JSONObject,name: String) {
        val file = File(history.folder(turn),name)
        if (!file.isFile) {
            Toast.makeText(this,"未找到本轮导出文件",Toast.LENGTH_SHORT).show()
            return
        }
        scope.launch {
            if (name in packages) {
                val error = try {
                    withContext(Dispatchers.IO) { OrderBoard(history.folder(turn),turn) }
                    null
                } catch (_: java.io.IOException) {
                    "无法读取本版工程或打样包，请重新出板"
                } catch (_: org.json.JSONException) {
                    "打样记录不完整，请重新出板"
                } catch (e: IllegalArgumentException) {
                    e.message ?: "无法核对本版打样包"
                }
                if (error != null) {
                    Toast.makeText(this@LiveActivity,error,Toast.LENGTH_LONG).show()
                    return@launch
                }
            }
            saving = file
            startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type=if (file.extension=="html") "text/html" else "application/zip"
                putExtra(Intent.EXTRA_TITLE,name)
            },40)
        }
    }
    @Deprecated("Platform result API")
    override fun onActivityResult(requestCode: Int,resultCode: Int,data: Intent?) {
        super.onActivityResult(requestCode,resultCode,data)
        if (requestCode==60 || requestCode==61) return photos.result(requestCode,resultCode,data)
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
    override fun onStop() {
        planJob?.cancel()
        super.onStop()
    }
    override fun onDestroy() {
        scope.cancel()
        page.removeJavascriptInterface("KoogBridge")
        page.destroy()
        super.onDestroy()
    }
}
