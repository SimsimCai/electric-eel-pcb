package lab.rcprobe

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.inputmethod.InputMethodManager
import android.widget.*
import org.json.JSONObject
import java.util.Locale
import kotlin.math.roundToInt

internal class ChatScreen(
    private val host: Activity, private val history: ChatHistory,
    private val send: (JSONObject?, String) -> Boolean, private val settings: () -> Unit,
    private val export: (JSONObject, String) -> Unit, private val price: (JSONObject) -> Unit,
    private val sample: (String) -> Unit, private val replace: (JSONObject) -> Unit, private val guide: (JSONObject) -> Unit,
    private val photo: ((String) -> Unit) -> Unit, private val order: (JSONObject) -> Unit, private val repair: (JSONObject) -> Unit,
    private val priceMessages: Map<String,String>, private val maxParts: Int, private val model: () -> String
) {
    private val dark = host.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    private fun color(light: String, night: String) = Color.parseColor(if (dark) night else light)
    private val paper = color("#FAFBF8", "#101815")
    private val surface = color("#FFFFFF", "#1D2825")
    private val ink = color("#182820", "#E7EEE9")
    private val dim = color("#52645B", "#B2C5BB")
    private val line = color("#D6E1D9", "#3B5046")
    private val accent = color("#006B5F", "#91DCCA")
    private val wash = color("#E1F2E9", "#22453B")
    private val root = FrameLayout(host)
    private val page = column()
    private val scroll = ScrollView(host).apply { isFillViewport = true }
    private val feed = column()
    private val composer = EditText(host)
    private val modelButton = label("", 13f, accent, true)
    private var drawer: FrameLayout? = null
    private var lastChat: JSONObject? = null
    var selected: JSONObject? = null
        private set
    private val drafts = mutableMapOf<String, String>()
    private val fill = -1
    private val wrap = -2
    private fun dp(n: Int) = (host.resources.displayMetrics.density * n).roundToInt()
    private fun size(n: Int) = if (n < 0) n else dp(n)
    private fun lp(w: Int = -1, h: Int = -2) = LinearLayout.LayoutParams(size(w), size(h))
    private fun column() = LinearLayout(host).apply { orientation = LinearLayout.VERTICAL }
    private fun row() = LinearLayout(host).apply { gravity = Gravity.CENTER_VERTICAL }
    private fun View.pad(l: Int, t: Int, r: Int, b: Int) = setPadding(dp(l), dp(t), dp(r), dp(b))
    private fun shape(c: Int, radius: Int, border: Boolean = false) = GradientDrawable().apply {
        setColor(c); cornerRadius = dp(radius).toFloat()
        if (border) setStroke(dp(1), line)
    }
    private fun label(value: String, sp: Float, c: Int = ink, medium: Boolean = false) = TextView(host).apply {
        text = value; textSize = sp; setTextColor(c); includeFontPadding = false
        if (medium) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private fun View.activate(bg: Int, radius: Int, click: () -> Unit) {
        background = RippleDrawable(ColorStateList.valueOf(0x22008065), shape(bg, radius), null)
        isFocusable = true; setOnClickListener { click() }
    }
    private fun icon(id: String, title: String, fg: Int, bg: Int, click: () -> Unit): View {
        val paths = when (id) {
            "menu" -> listOf(listOf(4,7,20,7), listOf(4,12,16,12), listOf(4,17,20,17))
            "new" -> listOf(listOf(12,4,12,20), listOf(4,12,20,12))
            "send" -> listOf(listOf(12,19,12,5), listOf(5,12,12,5,19,12))
            else -> listOf(listOf(6,6,18,18),listOf(18,6,6,18))
        }
        return object : View(host) {
            val brush = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = fg; strokeWidth = 1.8f; strokeCap = Paint.Cap.ROUND }
            override fun onDraw(c: Canvas) {
                val scale = resources.displayMetrics.density
                c.save(); c.translate(width/2f-12*scale,height/2f-12*scale); c.scale(scale,scale)
                for (p in paths) for (i in 0 until p.size-2 step 2)
                    c.drawLine(p[i].toFloat(), p[i+1].toFloat(), p[i+2].toFloat(), p[i+3].toFloat(), brush)
                c.restore()
            }
        }.apply { contentDescription = title; activate(bg, 24, click) }
    }
    private fun textButton(title: String, action: () -> Unit) = label(title, 15f, accent, true).apply {
        gravity = Gravity.CENTER_VERTICAL; minHeight = dp(48); pad(14,0,14,0); activate(wash, 16, action)
    }
    private fun hideKeyboard() {
        (host.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(composer.windowToken, 0)
        composer.clearFocus()
    }
    fun mount(engine: View) {
        root.setBackgroundColor(paper)
        host.window.statusBarColor = Color.TRANSPARENT
        host.window.navigationBarColor = paper
        host.window.decorView.systemUiVisibility = if (dark) 0 else View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            host.window.setDecorFitsSystemWindows(false)
            root.setOnApplyWindowInsetsListener { _, insets ->
                val b = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime() or WindowInsets.Type.displayCutout())
                root.setPadding(b.left,b.top,b.right,b.bottom)
                insets
            }
        }
        engine.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        engine.visibility = View.INVISIBLE
        root.addView(engine, FrameLayout.LayoutParams(1,1))
        page.isFocusableInTouchMode = true
        root.addView(page, FrameLayout.LayoutParams(fill,fill))
        val top = row().apply { pad(10,0,10,0) }
        top.addView(icon("menu","历史会话",ink,paper,::openDrawer), lp(48,48))
        top.addView(label("电鳗",18f,ink,true).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(0,wrap,1f))
        top.addView(icon("new","新建会话",ink,paper) { select(null) }, lp(48,48))
        page.addView(top, lp(fill,60))
        scroll.addView(feed); page.addView(scroll,LinearLayout.LayoutParams(fill,0,1f))
        val shell = column().apply { pad(14,4,14,10) }
        val box = column().apply { background = shape(surface,26,true); pad(12,4,8,6) }
        composer.apply {
            hint = "描述你想做的电路…"; setTextColor(ink); setHintTextColor(dim); textSize = 17f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            maxLines = 4; minHeight = dp(52); background = null; pad(6,8,4,4); isSaveEnabled = false
        }
        box.addView(composer,lp())
        val actions = row()
        modelButton.apply {
            gravity = Gravity.CENTER_VERTICAL; pad(10,0,10,0); activate(surface,16,settings)
            maxLines=1; ellipsize=android.text.TextUtils.TruncateAt.END
        }
        actions.addView(modelButton,LinearLayout.LayoutParams(0,dp(48),1f))
        actions.addView(label("识图",15f,accent,true).apply {
            gravity=Gravity.CENTER; pad(12,0,12,0)
            activate(surface,16) {
                hideKeyboard()
                photo { draft ->
                    if (composer.text.isNotBlank()) composer.append("\n")
                    composer.append(draft)
                    composer.requestFocus()
                    render()
                }
            }
        },lp(wrap,48))
        actions.addView(icon("send","发送需求",color("#FFFFFF","#00382F"),accent) {
            val wish = composer.text.toString().trim()
            if (wish.isNotEmpty() && send(selected,wish)) { composer.text.clear(); hideKeyboard() }
        },lp(48,48))
        box.addView(actions); shell.addView(box); page.addView(shell)
        host.setContentView(root); page.requestFocus(); render()
    }
    fun select(chat: JSONObject?) {
        drafts[selected?.optString("id").orEmpty()] = composer.text.toString()
        selected = chat; closeDrawer(); hideKeyboard()
        composer.setText(drafts[chat?.optString("id").orEmpty()].orEmpty())
        render()
    }
    fun begin(chat: JSONObject) {
        selected = chat
        drafts.remove("")
        render()
    }
    fun render() {
        modelButton.text = model() + "  ⌄"
        modelButton.contentDescription = "模型设置，" + model()
        feed.removeAllViews()
        val chat = selected
        if (chat == null) {
            val compact = host.resources.configuration.screenHeightDp < 520
            feed.gravity = Gravity.CENTER; feed.pad(24,if (compact) 0 else 16,24,if (compact) 0 else 24)
            if (!compact) {
                feed.addView(ImageView(host).apply {
                    setImageResource(R.drawable.electric_eel); scaleType = ImageView.ScaleType.FIT_CENTER
                    if (dark) setColorFilter(accent)
                },lp(96,96))
                feed.addView(label("鳗！What can I do！",29f,ink,true).apply { pad(0,12,0,8); gravity=Gravity.CENTER },lp())
                feed.addView(label("每块板最多 ${maxParts} 个器件，含接口",15f,dim).apply { gravity=Gravity.CENTER; pad(0,0,0,24) },lp())
            }
            feed.addView(textButton("挑战 100 位号  ↗") { sample("monitor-100") },lp(wrap,48))
            feed.addView(label("离线样板",13f,dim).apply { pad(0,if (compact) 4 else 20,0,8) })
            feed.addView(row().apply {
                addView(textButton("三路滤波") { sample("triple") })
                addView(textButton("五接口监测") { sample("mixed") },lp(wrap).apply { leftMargin=dp(8) })
            },lp(wrap))
        } else {
            feed.gravity = Gravity.TOP; feed.pad(16,8,16,8)
            for ((i, turn) in chat.getJSONArray("turns").objects().withIndex()) addTurn(turn, i+1)
            if (lastChat !== chat || !composer.hasFocus()) scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
        }
        lastChat = chat
    }
    private fun addTurn(t: JSONObject, n: Int) {
        val bubble = label(t.getString("wish"),16f).apply { background=shape(wash,18); pad(14,10,14,10) }
        feed.addView(bubble,lp(wrap).apply { gravity = Gravity.END; leftMargin=dp(30); topMargin=dp(14) })
        val result = column().apply { pad(4,18,4,14) }
        val measured = t.optJSONArray("simulations")?.objects()?.lastOrNull()
        val state = when(t.getString("status")) {
            "RUNNING" -> t.optString("progress","正在设计…")
            "QUEUED" -> "等待上一轮完成…"
            "EXPORTED" -> "仿真与板级检查通过"
            else -> t.optString("message","本轮未完成")
        }
        val version = t.optString("revision").takeIf { it.isNotBlank() }?.let { "  ·  "+it.take(10) }.orEmpty()
        result.addView(label("第 ${n} 轮  ·  " + t.getString("model")+version,12f,dim).apply { pad(0,0,0,7) })
        result.addView(label(eelReply(state),17f,ink,true))
        t.optJSONObject("substitution")?.takeIf { it.has("cornerCount") }?.let { swap ->
            val mode = if (swap.getString("cornerMode")=="independent") "独立" else "联合"
            val count = swap.getInt("cornerCount")
            val failed = swap.getInt("failedCorners")
            result.addView(label("${count} 组${mode}角点 · ${failed} 组超限",15f,if (failed==0) accent else ink))
        }
        val outputs = measured?.optJSONArray("outputs")
        val contract = t.optJSONObject("plan")?.optJSONObject("contract")
        if (contract!=null) {
            val source = contract.getJSONObject("source")
            val allLoads = contract.getJSONArray("loads").objects()
            val loads = if (allLoads.size>5) "${allLoads.size} 路" else allLoads.joinToString { it.getString("net")+" "+it.getDouble("ohms")+" Ω" }
            result.addView(label("锁定条件　"+source.getDouble("dcV")+" V · "+source.getDouble("resistanceOhm")+" Ω　负载 "+loads,13f,dim))
            val checks = contract.getJSONArray("checks").objects()
            val details = column()
            if (checks.size>10) {
                val passed = measured?.optJSONArray("readings")?.objects()?.count { it.getBoolean("pass") }
                val summary = if (passed==null) "${checks.size} 项验收指标" else "通过 $passed / ${checks.size} 项"
                details.visibility = View.GONE
                result.addView(textButton("$summary  ·  明细") {
                    details.visibility = if (details.visibility==View.GONE) View.VISIBLE else View.GONE
                },lp(wrap,48))
            }
            result.addView(details)
            for ((i,c) in checks.withIndex()) {
                val metric = if (c.getString("kind")=="dc_voltage") "直流电压 (V)" else c.getDouble("hz").toString()+" Hz 增益"
                val bounds = listOfNotNull(if (c.has("min")) "≥ "+c.getDouble("min") else null,
                    if (c.has("max")) "≤ "+c.getDouble("max") else null).joinToString("，")
                val values = t.optJSONArray("simulations")?.objects()?.mapNotNull { sim ->
                    sim.optJSONArray("readings")?.optJSONObject(i)?.let { reading ->
                        String.format(Locale.ROOT,"%.5g",reading.getDouble("value"))+if (reading.getBoolean("pass")) " ✓" else " ×"
                    }
                }.orEmpty()
                details.addView(label(c.getString("net")+" · "+metric+" "+bounds+
                    (if (values.isEmpty()) "" else "\n"+values.joinToString(" → ")),15f).apply { pad(0,6,0,2) })
            }
        } else if (measured != null && measured.has("type")) {
            val reading = if (measured.getString("type")=="led") {
                val powers = measured.getJSONArray("powers").objects().joinToString("  ") {
                    String.format(Locale.ROOT,"%s %.2f mW",it.getString("ref"),it.getDouble("mW"))
                }
                String.format(Locale.ROOT,"LED 电流 %.3f mA  ·  正向压降 %.3f V\n%s",
                    measured.getDouble("currentMa"),measured.getDouble("forwardV"),powers)
            } else String.format(Locale.ROOT,"导通压降 %.3f mV  ·  负载 %.3f mA\n关断电流 %.3f nA",
                measured.getDouble("dropV")*1000,measured.getDouble("onMa"),measured.getDouble("leakA")*1e9)
            result.addView(label(reading,16f).apply { pad(0,8,0,4) })
            if (measured.getString("type")=="switch_led") result.addView(label(String.format(Locale.ROOT,
                "状态灯　开 %.3f mA  ·  关 %.3f nA",measured.getDouble("currentMa"),measured.getDouble("offLedA")*1e9),16f))
        } else if (outputs != null) {
            for (o in outputs.objects()) {
                val dc = String.format(Locale.ROOT,"%.3f V",o.getDouble("full"))
                val cutoff = if (o.isNull("cutoff")) "" else String.format(Locale.ROOT,"  ·  %.2f Hz",o.getDouble("cutoff"))
                val range = o.optJSONArray("cornerCutoffHz")?.let {
                    String.format(Locale.ROOT,"\n容差范围 %.2f–%.2f Hz",it.getDouble(0),it.getDouble(1))
                }.orEmpty()
                result.addView(label(o.getString("net") + "  " + dc + cutoff + range,16f).apply { pad(0,8,0,4) })
            }
        } else if (measured != null) {
            val values = measured.getJSONObject("arguments")
            val dc = String.format(Locale.ROOT,"%.3f V",measured.getDouble("full"))
            val hz = String.format(Locale.ROOT,"%.2f Hz",measured.getDouble("cutoff"))
            result.addView(label("5 V 输入时输出  $dc\n低通截止频率  $hz",16f).apply { pad(0,10,0,6); setLineSpacing(dp(3).toFloat(),1f) })
            result.addView(label("R1 ${values.getInt("upperOhm")/1000} kΩ   R2 ${values.getInt("lowerOhm")/1000} kΩ   C1 ${values.getInt("capNf")} nF",13f,dim))
        }
        measured?.getJSONObject("arguments")?.optJSONArray("parts")?.let { parts ->
            val bom = parts.objects().groupBy { it.getString("code") }
            val items = if (parts.length()>20) "${parts.length()} 个位号 · ${bom.size} 种物料\n"+
                bom.entries.joinToString("   ") { (code,rows) -> "$code ×${rows.size}" }
            else parts.objects().joinToString("   ") { it.getString("ref")+" "+it.getString("code") }
            result.addView(label(items,13f,dim))
        }
        t.optJSONObject("preview")?.let {
            val parts = measured?.optJSONObject("arguments")?.optJSONArray("parts")
            val large = parts!=null && parts.length()>20
            if (large && parts!=null) {
                val pins = parts.objects().flatMap { p ->
                    val nets = p.getJSONArray("pins")
                    (0 until nets.length()).map(nets::getString)
                }
                val vias = it.getJSONArray("pads").length()-pins.size
                val size = "${it.get("width")} × ${it.get("height")} mm"
                result.addView(label("$size · ${pins.distinct().size} 网 · ${pins.size} 脚 · $vias 过孔",13f,dim))
                t.optJSONObject("layoutReview")?.takeIf { review -> review.optString("revision")==t.optString("revision") }?.let { review ->
                    val rounds = review.getJSONArray("rounds").objects()
                    val selected = rounds.single { r -> r.getString("name")==review.getString("selected") }
                    val span = if (selected===rounds.first()) "保留原版" else
                        "最大组内跨度 ${rounds.first().get("maxSpanMm")} → ${selected.get("maxSpanMm")} mm"
                    result.addView(textButton("布局对比　$span") {
                        val details = rounds.joinToString("\n\n") { r ->
                            val title = when (r.getString("name")) {
                                "original" -> "原版"
                                "aligned" -> "接口对齐"
                                else -> "接口朝内"
                            }
                            val prefix = if (r===selected) "已选 · " else ""
                            val measurements = if (r.has("maxSpanMm"))
                                "\n跨度 ${r.get("maxSpanMm")} mm · 走线 ${r.get("planarTraceMm")} mm · ${r.get("vias")} 过孔" else ""
                            val longer = r.optJSONArray("longerNets")?.takeIf { it.length()>0 }?.let { nets ->
                                "\n较原版变长　"+(0 until nets.length()).joinToString("、",transform=nets::getString)
                            }.orEmpty()
                            val reason = r.optString("rejected").replace("maxSpanMm","最大组内跨度")
                                .replace("meanMaxSpanMm","平均组内跨度").replace("planarTraceMm","总线长").replace("vias","过孔数")
                            "$prefix$title$measurements$longer"+if (reason.isEmpty()) "" else "\n$reason"
                        }
                        android.app.AlertDialog.Builder(host).setTitle("优先缩短组内接口距离")
                            .setMessage(details).setPositiveButton("完成",null).show()
                    },lp(wrap,48))
                }
            }
            result.addView(BoardPreview(host,it), lp(fill,if (large) 256 else 166).apply { topMargin=dp(8) })
        }
        if (t.has("frozenContract") && measured!=null && !measured.getBoolean("pass") &&
            t.optString("status") in setOf("FAILED","HELD")) {
            result.addView(textButton("修复未达标项") { repair(t) },lp(wrap,48))
        }
        if (t.optString("status") == "EXPORTED") {
            if (t.has("preview")) result.addView(row().apply {
                addView(textButton("接线与调试") { guide(t) })
                if (t.optJSONArray("substitutions")?.length()!=0)
                    addView(textButton("换料复验") { replace(t) },lp(wrap).apply { leftMargin=dp(8) })
            },lp().apply { topMargin=dp(8) })
            addCost(result,t)
            val links = row()
            links.addView(textButton("工程 ZIP") { export(t,"RC-P0.eprj3.zip") })
            links.addView(textButton("打样 ZIP") { export(t,"RC-P0-gerber.zip") }, lp(wrap).apply { leftMargin=dp(8) })
            result.addView(links)
        }
        feed.addView(result,lp())
    }
    private fun addCost(result: LinearLayout, turn: JSONObject) {
        val cost = turn.optJSONObject("cost")?.takeIf { it.optString("revision")==turn.optString("revision") }
        val message = priceMessages[turn.getString("id")]
        val lines = cost?.getJSONArray("lines")?.objects().orEmpty()
        val heading = when {
            cost==null -> "元件成本　待查询"
            cost.isNull("subtotalCny") -> "元件成本　暂无价格"
            else -> {
                val basis = if (cost.getBoolean("bulkReference")) "批量参考" else "按板上用量"
                val name = if (cost.getInt("priced")==lines.size) "元件成本" else "已知元件小计"
                "$name（$basis）　¥${cost.getString("subtotalCny")} / 板"
            }
        }
        result.addView(label(heading,16f,ink,true).apply { pad(0,12,0,4) })
        result.addView(textButton("PCB 报价与下单") { order(turn) },lp(wrap,48))
        if (message!=null) result.addView(label(message,13f,dim))
        val actions = row()
        if (cost!=null) actions.addView(textButton("价格明细") {
            val stamp = java.text.DateFormat.getDateTimeInstance().format(java.util.Date(cost.getLong("queriedAt")))
            val details = lines.joinToString("\n\n") { line ->
                val refs = line.getJSONArray("refs")
                val names = (0 until refs.length()).joinToString("、") { refs.getString(it) }
                val code = line.getString("code").ifEmpty { "无商城料号" }
                val part = "$names　$code　×${line.getInt("quantity")}"
                if (!line.has("unitCny")) "$part\n缺价" else {
                    val end = line.getInt("to")
                    val tier = if (end<0) "${line.getInt("from")} 个起" else "${line.getInt("from")}–$end 个"
                    val step = line.getInt("multiple")
                    val firstOrder = ((line.getInt("minimum")-1)/step+1)*step
                    "$part\n¥${line.getString("unitCny")}/个 × ${line.getInt("quantity")} = ¥${line.getString("amountCny")}\n" +
                        "价格档 $tier\n起订 $firstOrder 个，按 $step 个购买"
                }
            }
            val basis = if (cost.getBoolean("bulkReference")) "\n批量档折算，单块采购价待报价" else ""
            android.app.AlertDialog.Builder(host).setTitle("单板元件价格明细")
                .setMessage("立创商城 · $stamp$basis\n\n$details").setPositiveButton("完成",null).show()
        },lp(wrap,48))
        actions.addView(textButton(if (cost==null) "查询元件成本" else "刷新价格") { price(turn) },lp(wrap,48))
        result.addView(actions)
    }
    private fun openDrawer() {
        if (drawer != null) return
        hideKeyboard()
        val cover = FrameLayout(host).apply { setBackgroundColor(0x66000000); setOnClickListener { closeDrawer() } }
        val panel = column().apply { background=shape(surface,22); pad(14,14,14,16); isClickable=true }
        val header = row()
        header.addView(label("会话",24f,ink,true).apply { pad(10,0,0,0) },LinearLayout.LayoutParams(0,wrap,1f))
        header.addView(icon("close","关闭侧栏",ink,surface,::closeDrawer),lp(48,48)); panel.addView(header)
        panel.addView(textButton("＋  新建会话") { select(null) },lp().apply { topMargin=dp(14); bottomMargin=dp(14) })
        val list = column()
        for(chat in history.chats.objects().sortedByDescending { it.optLong("updated") }) {
            val turn = chat.getJSONArray("turns").objects().lastOrNull()
            val title = if (turn!=null && turn.has("frozenContract")) {
                val readings = turn.optJSONArray("simulations")?.objects()?.lastOrNull()?.optJSONArray("readings")?.objects()
                val count = turn.getJSONObject("frozenContract").optInt("partCount")
                (if (count>0) "$count 位号 · " else "固定指标 · ")+turn.getString("model")+(readings?.let { " · ${it.count { r -> r.getBoolean("pass") }}/${it.size}" }.orEmpty())
            } else chat.getString("title")
            list.addView(label(title,16f).apply {
                pad(12,6,10,6); minHeight=dp(52); gravity=Gravity.CENTER_VERTICAL; maxLines=2
                ellipsize=android.text.TextUtils.TruncateAt.END
                activate(if (selected === chat) wash else surface,14) { select(chat) }
            },lp())
        }
        if (list.childCount == 0) list.addView(label("暂无历史会话",14f,dim).apply { pad(12,12,0,0) })
        panel.addView(ScrollView(host).apply { addView(list) },LinearLayout.LayoutParams(fill,0,1f))
        panel.addView(textButton("模型设置") { closeDrawer(); settings() },lp())
        cover.addView(panel,FrameLayout.LayoutParams(minOf(dp(320),(root.width*0.85f).toInt()),fill,Gravity.START))
        page.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        root.addView(cover); drawer=cover
    }
    fun closeDrawer(): Boolean {
        val cover = drawer ?: return false
        root.removeView(cover); drawer=null
        page.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        return true
    }
}

// Add the voice at display time, including when reopening older chat records.
internal fun eelReply(message: String): String {
    val plain = message.trim().replace(Regex("""(^|(?<=[。！？!?…\n])\s*)鳗！"""), "$1")
    if (plain.isEmpty()) return "鳗！"
    val boundaries = Regex("""([。！？!?…]+[”’」』"']*|\.+(?=\s|$)|\n+)(\s*)(?=[^\s。！？!?…])""")
    return "鳗！" + boundaries.replace(plain) { it.value + "鳗！" }
}
