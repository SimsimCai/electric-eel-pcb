package lab.rcprobe

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.math.BigDecimal
import java.util.zip.ZipFile

/** Read placed instances, including older exports whose chat receipt omitted supplier codes. */
internal fun boardMaterials(project: File): Map<String,List<String>> = ZipFile(project).use { zip ->
    val devices = mutableMapOf<String,String>()
    val refs = linkedMapOf<String,String>()
    val deviceOf = mutableMapOf<String,String>()
    val board = zip.entries().asSequence().single { it.name.endsWith(".epcb2") }
    var doc = ""
    var uuid = ""
    zip.getInputStream(board).bufferedReader().useLines { lines ->
        for (line in lines) {
            val record = line.substringBefore("||")
            fun body() = JSONObject(line.substringAfter("||").removeSuffix("|"))
            when {
                record.startsWith("{\"type\":\"DOCHEAD\"") -> {
                    val header = body()
                    doc = header.getString("docType")
                    uuid = header.getString("uuid")
                }
                doc == "DEVICE" && record.startsWith("{\"type\":\"META\"") -> {
                    devices[uuid] = body().getJSONObject("attributes").optString("Supplier Part")
                }
                doc == "PCB" && record.startsWith("{\"type\":\"ATTR\"") -> {
                    val attr = body()
                    when (attr.getString("key")) {
                        "Designator" -> refs[attr.getString("parentId")] = attr.getString("value")
                        "Device" -> deviceOf[attr.getString("parentId")] = attr.getString("value")
                    }
                }
            }
        }
    }
    check(refs.isNotEmpty()) { "工程缺少位号" }
    refs.entries.groupBy({ devices[deviceOf[it.key]].orEmpty() },{ it.value })
}

internal fun quoteBoard(project: File, revision: String, key: String): JSONObject {
    val bom = boardMaterials(project)
    val codes = bom.keys.filter { it.matches(Regex("C[0-9]+")) }
    val records = if (codes.isEmpty()) emptyList() else LcscCatalog(key)
        .readTool("get_component_details_list",JSONObject().put("product_codes",JSONArray(codes)))
        .getJSONArray("items").objects().map { it.getJSONObject("productRecord") }
    return costFromPrices(bom,records,revision)
}

internal fun replacementPrices(project: File, choices: List<JSONObject>, key: String): List<String> {
    if (choices.isEmpty()) return emptyList()
    val original = boardMaterials(project)
    val codes = (original.keys + choices.map { it.getString("code") }).filter { it.matches(Regex("C[0-9]+")) }
    val records = LcscCatalog(key).readTool("get_component_details_list",JSONObject().put("product_codes",JSONArray(codes)))
        .getJSONArray("items").objects().map { it.getJSONObject("productRecord") }
    val before = costFromPrices(original,records,"")
    fun amount(cost: JSONObject): String {
        val missing = cost.getJSONArray("lines").length() - cost.getInt("priced")
        return if (missing > 0) "${missing}项缺价" else "¥" + cost.getString("subtotalCny")
    }
    return choices.map { choice ->
        val ref = choice.getString("ref")
        val from = choice.getString("from")
        val code = choice.getString("code")
        require(ref in original[from].orEmpty()) { "工程与换料位号不一致：$ref" }
        val bom = original.toMutableMap()
        val rest = original.getValue(from) - ref
        if (rest.isEmpty()) bom.remove(from) else bom[from] = rest
        bom[code] = bom[code].orEmpty() + ref
        val after = costFromPrices(bom,records,"")
        val basis = if (before.getBoolean("bulkReference") || after.getBoolean("bulkReference")) "批量参考" else "按板用量"
        "整板元件（$basis）${amount(before)} → ${amount(after)}"
    }
}

internal fun costFromPrices(bom: Map<String,List<String>>, records: List<JSONObject>, revision: String): JSONObject {
    val byCode = records.associateBy { it.getString("productCode") }
    val lines = JSONArray()
    var subtotal = BigDecimal.ZERO
    var priced = 0
    var bulk = false
    for ((code,refs) in bom) {
        val qty = refs.size
        val line = JSONObject().put("code",code).put("refs",JSONArray(refs)).put("quantity",qty)
        lines.put(line)
        val item = byCode[code] ?: continue
        if (item.optString("productUnit") !in setOf("个","只","颗","片","件")) continue
        val tiers = item.optJSONArray("productPriceList")?.objects().orEmpty().filter {
            val price = it.optString("productPrice").toBigDecimalOrNull()
            price != null && price.signum()>0 && it.optInt("startPurchasedNumber")>0
        }.sortedBy { it.getInt("startPurchasedNumber") }
        fun covers(tier: JSONObject): Boolean {
            val end = tier.optInt("endPurchasedNumber",-1)
            return qty>=tier.getInt("startPurchasedNumber") && (end<0 || qty<=end)
        }
        val tier = tiers.lastOrNull(::covers) ?: tiers.firstOrNull() ?: continue
        val unit = tier.getString("productPrice").toBigDecimal()
        val minimum = item.optInt("minBuyNumber",1).coerceAtLeast(1)
        val multiple = item.optInt("theRatio",1).coerceAtLeast(1)
        val reference = !covers(tier) || qty<minimum || qty%multiple!=0
        val amount = unit * qty.toBigDecimal()
        line.put("unitCny",unit.toPlainString()).put("amountCny",amount.toPlainString())
            .put("from",tier.getInt("startPurchasedNumber")).put("to",tier.optInt("endPurchasedNumber",-1))
            .put("minimum",minimum).put("multiple",multiple).put("bulkReference",reference)
        subtotal += amount
        priced++
        bulk = bulk || reference
    }
    return JSONObject().put("revision",revision).put("queriedAt",System.currentTimeMillis())
        .put("currency","CNY").put("lines",lines).put("priced",priced).put("bulkReference",bulk)
        .put("subtotalCny",if (priced>0) subtotal.toPlainString() else JSONObject.NULL)
}
