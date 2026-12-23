package lab.rcprobe

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.graphics.Bitmap
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.webkit.*
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import java.util.UUID
import java.util.zip.ZipFile

// The desktop site redirects Android browsers to the mobile PCB order form.
private const val ORDER_PAGE = "https://m.jlc.com/pcbm/?pcb_source=pc2mobile&clientType=WEB"
private val orderScripts = setOf(
    "https://g.alicdn.com/frontend-lib/frontend-lib/2.3.74/antidom.js",
    "https://o.alicdn.com/frontend-lib/common-lib/jquery.min.js",
    "https://res.wx.qq.com/open/js/jweixin-1.3.2.js"
)

internal fun orderHost(url: String?, upload: Boolean = false): String? {
    val uri = try { URI(url ?: return null) } catch (_: URISyntaxException) { return null }
    if (uri.scheme != "https" || uri.rawUserInfo != null || uri.port !in listOf(-1, 443)) return null
    val host = uri.host ?: return null
    if (upload) {
        val path = uri.normalize().rawPath.trimEnd('/')
        return host.takeIf { (it == "m.jlc.com" && path == "/pcbm") || (it == "pcb.jlc.com" && path == "/newOrder") }
    }
    return host.takeIf { it in setOf("m.jlc.com", "pcb.jlc.com", "passport.jlc.com", "member.jlc.com", "www.jlc.com") }
}

internal class OrderBoard(folder: File, turn: JSONObject) {
    val revision = turn.getString("revision")
    val filename = "PCB-${revision.take(12)}.zip"
    val size: String
    val stack: String
    val bytes: ByteArray

    init {
        require(turn.getString("status") == "EXPORTED" && revision.matches(Regex("[a-f0-9]{64}"))) { "此版本未放行" }
        ZipFile(File(folder, "rc-probe.zip")).use { zip ->
            fun read(name: String) = zip.getInputStream(requireNotNull(zip.getEntry(name)) { "缺少本版打样记录" })
                .use { it.readBytes() }
            val report = JSONObject(read("report.json").decodeToString())
            val checks = report.getJSONObject("board")
            require(report.getString("revision") == revision && report.getJSONObject("spice").getBoolean("pass") &&
                checks.getInt("errors") == 0 && checks.getInt("brokenErrors") > 0) { "版号不符或检查未通过" }
            val project = File(folder, "RC-P0.eprj3.zip")
            require(read("$revision/${project.name}").contentEquals(project.readBytes())) { "工程包与本版验证记录不一致" }
            val cost = turn.optJSONObject("cost")
            val lines = cost?.optJSONArray("lines")?.objects().orEmpty()
            if (cost != null && (lines.isNotEmpty() || cost.optInt("priced") > 0 || !cost.isNull("subtotalCny"))) {
                require(cost.optString("revision") == revision) { "元件报价属于其他版本，请刷新价格" }
                val parts = JSONObject(read("$revision/design.json").decodeToString()).getJSONArray("parts").objects()
                // The original four-part P0 records designators only. Its supplier codes live in the verified project.
                val bom = if (parts.all { !it.has("code") }) {
                    val placed = boardMaterials(project)
                    require(placed.values.flatten().sorted() == parts.map { it.getString("ref") }.sorted()) { "工程位号与设计不一致" }
                    placed
                } else parts.groupBy({ it.getString("code") }, { it.getString("ref") })
                val pending = bom.toMutableMap()
                for (line in lines) {
                    val refs = line.getJSONArray("refs")
                    val actual = (0 until refs.length()).map { refs.getString(it) }.sorted()
                    require(line.getInt("quantity") == actual.size && actual == pending.remove(line.getString("code"))?.sorted()) {
                        "元件报价的料号、位号或数量与设计不符，请刷新价格"
                    }
                }
                require(pending.isEmpty()) { "元件报价缺少本版物料，请刷新价格" }
            }
            val board = requireNotNull(JSONArray(read("$revision/circuit.json").decodeToString()).objects()
                .singleOrNull { it.optString("type") == "pcb_board" }) { "未找到唯一板框" }
            size = "${board.get("width")} × ${board.get("height")} mm"
            stack = "${board.getInt("num_layers")} 层 · ${board.getString("material").uppercase()} · 板厚 ${board.get("thickness")} mm"
            val name = "RC-P0-gerber.zip"
            bytes = read("$revision/$name")
            val gerber = File(folder, name)
            require(bytes.contentEquals(gerber.readBytes())) { "打样包与本版验证记录不一致" }
            ZipFile(gerber).use { cam ->
                val expected = setOf("F_Cu.gbr", "B_Cu.gbr", "Edge_Cuts.gbr", "drill-L1-L2.drl",
                    "F_Mask.gbr", "B_Mask.gbr", "F_SilkScreen.gbr", "B_SilkScreen.gbr", "F_Paste.gbr", "B_Paste.gbr")
                require(cam.size() == expected.size && cam.entries().asSequence().map { it.name }.toSet() == expected) {
                    "打样包缺少必要图层或包含其他文件"
                }
            }
        }
    }
}

internal class BoardOrder(private val host: Activity, private val scope: CoroutineScope) {
    private fun message(text: String) = Toast.makeText(host, text, Toast.LENGTH_LONG).show()

    fun show(folder: File, turn: JSONObject) {
        scope.launch {
            val dir = File(host.cacheDir, "pcb-order/" + UUID.randomUUID())
            try {
                val board = withContext(Dispatchers.IO) {
                    val board = OrderBoard(folder, turn)
                    if (!dir.mkdirs()) throw IOException("Cannot prepare Gerber ZIP")
                    File(dir, board.filename).writeBytes(board.bytes)
                    board
                }
                val uri = FileProvider.getUriForFile(host, host.packageName + ".photos", File(dir, board.filename))
                open(board, uri)
            } catch (_: IOException) {
                message("无法读取或准备本版打样包，请重新出板")
            } catch (_: JSONException) {
                message("打样记录不完整，请重新出板")
            } catch (e: IllegalArgumentException) {
                message(e.message ?: "无法核对本版打样包")
            } finally {
                dir.deleteRecursively()
            }
        }
    }

    // The local EDA WebView owns the native tool bridges. Never navigate it to a remote site.
    private suspend fun open(board: OrderBoard, uri: Uri) {
        val window = Dialog(host, android.R.style.Theme_Material_Light_NoActionBar)
        val closed = CompletableDeferred<Unit>()
        val web = WebView(host)
        val root = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
        }
        val address = TextView(host).apply { gravity = Gravity.CENTER; textSize = 14f }
        val progress = ProgressBar(host, null, android.R.attr.progressBarStyleHorizontal)
        fun action(label: String, run: () -> Unit) = Button(host, null, android.R.attr.borderlessButtonStyle).apply {
            text = label
            setOnClickListener { run() }
        }
        val bar = LinearLayout(host).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(action("返回") { if (web.canGoBack()) web.goBack() else window.dismiss() })
            addView(address, LinearLayout.LayoutParams(0, -2, 1f))
            addView(action("关闭") { window.dismiss() })
        }
        val retry = action("网页未加载，重新打开计价页") { web.loadUrl(ORDER_PAGE) }.apply { visibility = View.GONE }
        root.addView(bar)
        root.addView(progress, LinearLayout.LayoutParams(-1, 6))
        root.addView(retry)
        root.addView(web, LinearLayout.LayoutParams(-1, 0, 1f))
        window.setContentView(root)
        window.setOnDismissListener { closed.complete(Unit) }
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = true
            displayZoomControls = false
        }
        var chooser: AlertDialog? = null
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (!request.isForMainFrame || orderHost(request.url.toString()) != null) return false
                message("当前仅支持嘉立创网页内操作")
                return true
            }

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val url = request.url
                val allowed = if (request.isForMainFrame) orderHost(url.toString()) != null
                    else (url.scheme == "https" && url.host?.endsWith(".jlc.com") == true) ||
                        (request.method == "GET" && url.toString() in orderScripts)
                return if (allowed) null else WebResourceResponse("text/plain", "UTF-8", 403, "Blocked", emptyMap(), null)
            }

            override fun onPageStarted(view: WebView, url: String, icon: Bitmap?) {
                chooser?.cancel()
                val domain = orderHost(url)
                if (domain == null) {
                    view.stopLoading()
                    window.dismiss()
                    return
                }
                address.text = "$domain\n${board.size}"
                retry.visibility = View.GONE
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) retry.visibility = View.VISIBLE
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(message: ConsoleMessage) = true

            override fun onProgressChanged(view: WebView, value: Int) {
                progress.progress = value
                progress.visibility = if (value == 100) View.GONE else View.VISIBLE
            }

            override fun onShowFileChooser(view: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
                val site = orderHost(view.url, upload = true)
                if (chooser != null || site == null || params.mode !in
                    listOf(FileChooserParams.MODE_OPEN, FileChooserParams.MODE_OPEN_MULTIPLE)) {
                    callback.onReceiveValue(null)
                    message("只能在嘉立创 PCB 计价页选择本版打样包")
                    return true
                }
                fun complete(selection: Array<Uri>?) {
                    if (chooser == null) return
                    chooser = null
                    callback.onReceiveValue(selection)
                }
                chooser = AlertDialog.Builder(host).setTitle("上传本版打样包到嘉立创？")
                    .setMessage("${board.filename}\n${board.size} · ${board.stack}\n\n仅向 $site 提供 Gerber ZIP。请在页面核对数量、工艺、收货信息和报价后自行提交订单。")
                    .setPositiveButton("确认上传") { _, _ ->
                        val approved = window.isShowing && orderHost(view.url, upload = true) == site
                        complete(if (approved) arrayOf(uri) else null)
                    }
                    .setNegativeButton("取消") { _, _ -> complete(null) }
                    .setOnCancelListener { complete(null) }
                    .show()
                return true
            }
        }
        try {
            window.show()
            web.loadUrl(ORDER_PAGE)
            closed.await()
        } finally {
            chooser?.cancel()
            window.dismiss()
            root.removeView(web)
            web.stopLoading()
            web.destroy()
        }
    }
}
