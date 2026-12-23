package lab.rcprobe

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.zip.ZipFile

internal data class GuidePin(val id: String, val net: String, val x: Float, val y: Float) {
    val ref = id.substringBefore('.')
    val label = if (net == "0") "GND" else net.uppercase(Locale.ROOT)
    override fun toString() = "$label   ·   $id"
}

private fun number(value: Double) = String.format(Locale.ROOT, "%.6f", value).trimEnd('0').trimEnd('.')
private fun escape(text: String) = text.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;")

internal class BoardGuide private constructor(
    private val revision: String, val geometry: JSONObject, design: JSONObject, private val spice: JSONObject,
    val pins: List<GuidePin>, private val voltage: Map<String,Double>
) {
    companion object {
        const val FILENAME = "电鳗-使用说明书.html"

        fun load(folder: File, turn: JSONObject): BoardGuide {
            val guide = ZipFile(File(folder, "rc-probe.zip")).use { zip ->
                fun read(name: String) = zip.getInputStream(requireNotNull(zip.getEntry(name)) { "归档缺少 $name" })
                    .bufferedReader().use { it.readText() }
                val report = JSONObject(read("report.json"))
                val revision = report.getString("revision")
                val spice = report.getJSONObject("spice")
                val physical = JSONObject(read("$revision/physical.json"))
                require(turn.getString("status") == "EXPORTED" && revision == turn.getString("revision") &&
                    spice.getBoolean("pass") && report.getJSONObject("board").getInt("errors") == 0 &&
                    physical.getJSONArray("errors").length() == 0) { "工程版本不符或未通过检查" }
                val pins = physical.getJSONArray("pins").objects().map {
                    GuidePin(it.getString("pin"), it.getString("net"), it.getDouble("x").toFloat(), it.getDouble("y").toFloat())
                }
                // RC uses the last point of its DC sweep. For switches use the ON run, never AC phasors.
                val dc = if (!spice.has("type")) JSONObject(read("$revision/dc.json"))
                    else JSONArray(read("$revision/op.json")).objects().lastOrNull { it.getString("dataType") == "real" }
                val volts = dc?.getJSONArray("data")?.objects().orEmpty().filter { it.getString("type") == "voltage" }
                    .associate { column ->
                        val values = column.getJSONArray("values")
                        column.getString("name").lowercase().removePrefix("v(").removeSuffix(")") to values.getDouble(values.length()-1)
                    } + ("0" to 0.0)
                BoardGuide(revision, turn.getJSONObject("preview"), JSONObject(read("$revision/design.json")), spice, pins, volts)
            }
            File(folder, FILENAME).writeText(guide.html())
            return guide
        }
    }

    private val bench = design.getJSONObject("testbench")
    private val parts = design.getJSONArray("parts").objects().associateBy { it.getString("ref") }
    private val contract = bench.optJSONObject("contract")
    private val source = contract?.getJSONObject("source")
    private val input = source?.getString("net") ?: "in"
    private val outputs = bench.optJSONArray("outputs")?.objects().orEmpty()
    private val readings = spice.optJSONArray("readings")?.objects().orEmpty()
    private val headers = pins.filter { parts.getValue(it.ref).getString("kind") == "pinheader" }
    private val grounds = headers.filter { it.net == "0" }
    // On nets without a header prefer a passive terminal over the fine-pitch MOSFET.
    private val internalPins = pins.filter { p -> headers.none { it.net == p.net } }
        .sortedBy { parts.getValue(it.ref).has("modelPins") }.distinctBy { it.net }
    val probes = (headers + internalPins).sortedWith(compareBy({ it.net == "0" }, { it.net == input }, { it.net }, { it.id }))
    fun ground(pin: GuidePin) = grounds.firstOrNull { it.ref == pin.ref } ?: grounds.first()

    val conditions = buildList {
        val v = source?.getDouble("dcV") ?: bench.getDouble("fullScale")
        add("${input.uppercase()} 信号源 ${number(v)} V")
        val ohms = source?.getDouble("resistanceOhm") ?: bench.optDouble("sourceOhm", 0.0)
        if (ohms > 0) add("源阻抗 ${number(ohms)} Ω")
        if (bench.has("gateVolts")) add("GPIO 置 ${number(bench.getDouble("gateVolts"))} V")
        if (bench.has("sourceOhm")) add("各路负载 ${number(bench.getDouble("loadOhm"))} Ω")
        for ((ohm, loads) in contract?.getJSONArray("loads")?.objects().orEmpty().groupBy { it.getDouble("ohms") }) {
            val names = loads.joinToString("、") { it.getString("net").uppercase() }
            add("$names 负载 ${number(ohm)} Ω")
        }
    }.joinToString(" · ")

    val notes = buildList {
        val mismatched = headers.filter { it.net.matches(Regex("out[0-9]+")) && it.ref.drop(1) != it.net.drop(3) }
        if (mismatched.isNotEmpty()) add("提示 · 接口编号与输出序号不同，" + mismatched.joinToString("，") { "${it.label} 在 ${it.id}" })
        if (internalPins.isNotEmpty()) add("提示 · " + internalPins.joinToString { it.label } + " 未引至排针，需确认焊盘可测性")
        val labels = geometry.getJSONArray("labels")
        val missing = parts.keys - (0 until labels.length()).map { labels.getJSONArray(it).getString(0) }.toSet()
        if (missing.isNotEmpty()) add("提示 · 预览缺少位号 " + missing.joinToString())
    }

    private fun bounds(net: String): Pair<Double?,Double?> {
        val goal = outputs.firstOrNull { it.getString("net") == net }?.getDouble("volts")
        if (goal != null) return goal * 0.95 to goal * 1.05
        val checks = readings.filter { it.getString("net") == net && it.getString("kind") == "dc_voltage" }
        return checks.filter { it.has("min") }.maxOfOrNull { it.getDouble("min") } to
            checks.filter { it.has("max") }.minOfOrNull { it.getDouble("max") }
    }

    fun expected(pin: GuidePin): String {
        val v = voltage[pin.net] ?: return "直流未测"
        val (low, high) = bounds(pin.net)
        val target = when {
            low != null && high != null -> " · 目标 ${number(low)}–${number(high)} V"
            low != null -> " · 目标 ≥ ${number(low)} V"
            high != null -> " · 目标 ≤ ${number(high)} V"
            else -> ""
        }
        return "仿真 ${number(v)} V$target"
    }

    fun compare(pin: GuidePin, measured: Double): String {
        val v = voltage[pin.net] ?: return "本轮没有该节点的直流仿真数据"
        val (low, high) = bounds(pin.net)
        val difference = "与仿真相差 ${number(kotlin.math.abs(measured - v))} V"
        val verdict = when {
            high != null && measured > high -> "直流偏高"
            low != null && measured < low -> "直流偏低"
            low != null || high != null -> return "直流在目标范围内，$difference"
            else -> "$difference，未设直流限值"
        }
        val connected = pins.filter { it.net == pin.net && it !in headers }
        val led = connected.firstOrNull { parts.getValue(it.ref).getString("kind") == "led" }
        val check = when {
            pin.net == input || pin.net == "gpio" -> "核对输入源、共地与接线"
            pin.net == "0" -> "核对地线和表笔参考点"
            led != null && measured > v -> "检查 ${led.ref} 是否反装、虚焊或开路"
            led != null -> "检查 ${led.ref} 两端有无焊桥及限流电阻是否装错"
            else -> "核对负载与 " + connected.joinToString { it.id } + " 的焊点和元件值"
        }
        return "$verdict。先确认测试条件，再断电$check。"
    }

    private fun principles() = buildList {
        if (spice.has("onMa")) add("GPIO 驱动 MOSFET 切换负载，表内直流读数对应导通状态。")
        for ((ref, p) in parts) {
            val nets = p.getJSONArray("pins")
            when (p.getString("kind")) {
                "capacitor" -> {
                    val a = nets.getString(0)
                    val b = nets.getString(1)
                    if (a == "0" || b == "0") add("$ref 在 ${(if (a == "0") b else a).uppercase()} 与地之间旁路高频信号。")
                    else add("$ref 隔离 ${a.uppercase()} 与 ${b.uppercase()} 之间该支路的直流。")
                }
                "led" -> {
                    val anode = p.getJSONArray("modelPins").getInt(0)
                    val net = nets.getString(anode-1)
                    add("$ref 阳极接 ${net.uppercase()}，正向电流使指示灯发光。")
                }
            }
        }
    }

    private fun diagram() = buildString {
        val w = geometry.getDouble("width")
        val h = geometry.getDouble("height")
        append("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="${-w/2} ${-h/2} $w $h" role="img" aria-label="顶视接线图"><rect x="${-w/2}" y="${-h/2}" width="$w" height="$h" fill="#10463f"/>""")
        val segments = geometry.getJSONArray("segments")
        for (i in 0 until segments.length()) {
            val s = segments.getJSONArray(i)
            val color = if (s.getString(5) == "top") "#96954a" else "#467d91"
            append("""<line x1="${s.getDouble(0)}" y1="${-s.getDouble(1)}" x2="${s.getDouble(2)}" y2="${-s.getDouble(3)}" stroke="$color" stroke-width="${s.getDouble(4)}"/>""")
        }
        for (p in pins) {
            if (p in headers) {
                append("""<circle cx="${p.x}" cy="${-p.y}" r="1.04" fill="#ffdc92"/><text x="${p.x}" y="${-p.y+0.45}" text-anchor="middle" font-size="1.35">${escape(p.id.substringAfter('.'))}</text>""")
            } else append("""<circle cx="${p.x}" cy="${-p.y}" r="0.28" fill="#d7b77c"/>""")
        }
        for ((ref, group) in headers.groupBy { it.ref }) {
            append("""<text x="${group.map { it.x }.average()}" y="${-group.first().y-1.5}" text-anchor="middle" fill="white" font-size="1.65">${escape(ref)}</text>""")
        }
        append("</svg>")
    }

    private fun html() = buildString {
        append("""<!doctype html><html lang="zh-CN"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
            <title>电鳗 · 板卡说明书</title><style>
            body{font:16px/1.6 system-ui,sans-serif;margin:auto;max-width:900px;padding:20px;color:#163a34;background:#fbfcfa}
            h1{font-size:24px} h2{font-size:18px} small{overflow-wrap:anywhere} table,svg{width:100%}
            table{border-collapse:collapse;overflow-wrap:anywhere} th,td{text-align:left;padding:6px;border-bottom:1px solid #ceded9}
            </style><body><h1>电鳗 · 板卡说明书</h1><small>工程 ${escape(revision)}</small>
            <h2>顶视接线图</h2>${diagram()}<p>${escape(conditions)}</p>""")
        for (note in notes) append("<p>${escape(note)}</p>")
        val principles = principles()
        if (principles.isNotEmpty()) append("<h2>工作原理</h2><p>${escape(principles.joinToString(""))}</p>")
        append("<h2>直流测试</h2><p>先断电核对接线，按上方条件接入信号源与负载。用直流电压档对地测量。</p>")
        append("<table><tr><th>信号</th><th>测点</th><th>地</th><th>预期读数</th></tr>")
        for (p in probes.filter { it.net != "0" }) {
            append("<tr><td>${escape(p.label)}</td><td>${escape(p.id)}</td><td>${escape(ground(p).id)}</td><td>${expected(p)}</td></tr>")
        }
        append("</table>")
        for (r in readings.filter { it.getString("kind") == "ac_gain" }) {
            append("<p>${escape(r.getString("net").uppercase())} · ${number(r.getDouble("hz"))} Hz 对理想源增益 ${number(r.getDouble("value"))}</p>")
        }
        for (o in spice.optJSONArray("outputs")?.objects().orEmpty()) if (!o.isNull("cutoff")) {
            append("<p>${escape(o.getString("net").uppercase())} · 截止频率 ${number(o.getDouble("cutoff"))} Hz</p>")
        }
        if (spice.has("currentMa")) append("<p>LED 电流 ${number(spice.getDouble("currentMa"))} mA</p>")
        if (spice.has("onMa")) append("<p>导通负载电流 ${number(spice.getDouble("onMa"))} mA</p>")
        append("<h2>物料与引脚</h2><table><tr><th>位号</th><th>料号 / 型号</th><th>规格</th><th>物理脚序</th></tr>")
        for ((ref, p) in parts) {
            val spec = when (p.getString("kind")) {
                "resistor" -> "${number(p.getDouble("value"))} Ω"
                "capacitor" -> "${number(p.getDouble("value")*1e9)} nF"
                "led" -> "LED · A/K 脚 " + p.getJSONArray("modelPins").join("/")
                "mosfet" -> "MOS · D/G/S 脚 " + p.getJSONArray("modelPins").join("/")
                else -> "排针"
            }
            val tolerance = if (p.has("tolerance")) " ±${number(100*p.getDouble("tolerance"))}%" else ""
            val nets = pins.filter { it.ref == ref }.joinToString(" · ") { it.id.substringAfter('.') + " " + it.label }
            append("<tr><td>${escape(ref)}</td><td>${escape(p.optString("code","—"))}<br>${escape(p.optString("mpn"))}</td>")
            append("<td>${escape(spec+tolerance)}<br>${escape(p.optString("footprint"))}</td><td>${escape(nets)}</td></tr>")
        }
        append("</table><p>读数来自本版仿真。装配、温漂和实物性能待测，接线示意图不用于加工。</p></body></html>")
    }
}
