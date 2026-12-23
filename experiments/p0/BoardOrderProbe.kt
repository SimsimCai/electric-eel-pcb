import lab.rcprobe.OrderBoard
import lab.rcprobe.boardMaterials
import lab.rcprobe.costFromPrices
import lab.rcprobe.orderHost
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** Offline JVM probe. Pass one or more archived *-live.zip files. No WebView or network. */
fun main(args: Array<String>) {
    require(args.isNotEmpty())
    check(orderHost("https://pcb.jlc.com/newOrder/?from=test#/pcb", true) == "pcb.jlc.com")
    check(orderHost("https://m.jlc.com/pcbm/?pcb_source=pc2mobile&clientType=WEB", true) == "m.jlc.com")
    check(orderHost("https://m.jlc.com/pages/web-view/index?url=unknown", true) == null)
    check(orderHost("https://m.jlc.com/pcbm/../account", true) == null)
    check(orderHost("https://member.jlc.com/pcbm/", true) == null)
    check(orderHost("https://g.alicdn.com/frontend-lib/frontend-lib/2.3.74/antidom.js") == null)
    check(orderHost("https://passport.jlc.com/") == "passport.jlc.com")
    check(orderHost("https://passport.jlc.com/newOrder/", true) == null)
    check(orderHost("https://pcb.jlc.com/newOrder/../account", true) == null)
    for (url in listOf("http://pcb.jlc.com/", "file:///private/data", "content://app/secret",
        "https://pcb.jlc.com@bad.invalid/", "https://bad.invalid@pcb.jlc.com/", "https://pcb.jlc.com.bad.invalid/",
        "https://pcb.jlc.com:8443/", "javascript:void(0)", "https://pcb.jlc.com\\@bad.invalid/", null)) {
        check(orderHost(url) == null)
    }
    val dir = Files.createTempDirectory("board-order").toFile()
    try {
        var previous: ByteArray? = null
        for (source in args) {
            val evidence = File(dir, "rc-probe.zip")
            val file = File(dir, "RC-P0-gerber.zip")
            val project = File(dir, "RC-P0.eprj3.zip")
            File(source).copyTo(evidence, overwrite = true)
            val turn = ZipFile(evidence).use { zip ->
                val report = JSONObject(zip.getInputStream(zip.getEntry("report.json")).bufferedReader().readText())
                val revision = report.getString("revision")
                project.writeBytes(zip.getInputStream(zip.getEntry("$revision/${project.name}")).readBytes())
                file.writeBytes(zip.getInputStream(zip.getEntry("$revision/${file.name}")).readBytes())
                JSONObject().put("status", "EXPORTED").put("revision", revision)
            }
            val board = OrderBoard(dir, turn)
            check(board.bytes.contentEquals(file.readBytes()) && board.stack.startsWith("2 层"))
            fun reject(reason: String) {
                try { OrderBoard(dir, turn) } catch (e: IllegalArgumentException) {
                    check(e.message?.startsWith(reason) == true) { "Expected $reason, got ${e.message}" }
                    return
                }
                error("Expected rejection: $reason")
            }
            turn.put("status", "HELD"); reject("此版本未放行")
            turn.put("status", "EXPORTED").put("revision", "0".repeat(64)); reject("版号不符")
            turn.put("revision", board.revision)
            val current = project.readBytes()
            project.writeBytes(previous?.takeUnless { it.contentEquals(current) } ?: (current + 0.toByte()))
            reject("工程包与本版验证记录不一致")
            project.writeBytes(current)
            previous = current

            turn.put("cost", JSONObject().put("priced", 0).put("lines", JSONArray()))
            OrderBoard(dir, turn)
            val bom = boardMaterials(project)
            val item = JSONObject().put("productCode", bom.keys.first()).put("productUnit", "个")
                .put("productPriceList", JSONArray("""[{"startPurchasedNumber":1,"productPrice":"0.1"}]"""))
            val cost = costFromPrices(bom, listOf(item), board.revision)
            turn.put("cost", cost)
            OrderBoard(dir, turn)
            cost.put("revision", "0".repeat(64)); reject("元件报价属于其他版本")
            cost.put("revision", board.revision)
            val lines = cost.getJSONArray("lines")
            val row = lines.getJSONObject(0)
            val code = row.getString("code")
            val refs = row.getJSONArray("refs")
            val ref = refs.getString(0)
            val wrongRow = "元件报价的料号、位号或数量与设计不符"
            row.put("code", "C000000"); reject(wrongRow)
            row.put("code", code)
            refs.put(0, lines.getJSONObject(1).getJSONArray("refs").getString(0)); reject(wrongRow)
            refs.put(0, ref)
            row.put("quantity", refs.length() + 1); reject(wrongRow)
            row.put("quantity", refs.length())
            lines.put(row); reject(wrongRow)
            lines.remove(lines.length() - 1)
            val last = lines.remove(lines.length() - 1)
            reject("元件报价缺少本版物料")
            lines.put(last)
            OrderBoard(dir, turn)

            file.appendText("foreign"); reject("打样包与本版验证记录不一致")
            // A byte match alone cannot authorize a bundle containing the report.
            val bytes = ByteArrayOutputStream()
            ZipOutputStream(bytes).use { out ->
                out.putNextEntry(ZipEntry("report.json"))
                out.write("{}".toByteArray())
            }
            file.writeBytes(bytes.toByteArray())
            ZipFile(source).use { zip ->
                ZipOutputStream(evidence.outputStream()).use { out ->
                    val files = listOf("circuit.json", "design.json", project.name, file.name)
                    for (path in listOf("report.json") + files.map { "${board.revision}/$it" }) {
                        out.putNextEntry(ZipEntry(path))
                        if (path.endsWith(file.name)) out.write(file.readBytes())
                        else zip.getInputStream(zip.getEntry(path)).use { it.copyTo(out) }
                    }
                }
            }
            reject("打样包缺少必要图层或包含其他文件")
            println("PASS $source · ${board.size} · ${board.stack} · ${bom.values.sumOf { it.size }} parts · 11 rejection cases")
        }
    } finally {
        dir.deleteRecursively()
    }
}
