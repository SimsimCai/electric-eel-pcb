import lab.rcprobe.boardMaterials
import lab.rcprobe.costFromPrices
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Run under Android with the original four-part P0 project as the only argument. */
fun main(args: Array<String>) {
    val legacy = boardMaterials(File(args.single()))
    check(legacy == mapOf("C3872443" to listOf("C1"), "C49257" to listOf("J1"),
        "C25804" to listOf("R1"), "C22809" to listOf("R2")))
    val tiers = JSONArray("""[
        {"startPurchasedNumber":1,"endPurchasedNumber":4,"productPrice":"0.0235"},
        {"startPurchasedNumber":5,"endPurchasedNumber":-1,"productPrice":"0.0111"}]""")
    val item = JSONObject().put("productCode","C25804").put("productUnit","个")
        .put("minBuyNumber",1).put("theRatio",1).put("productPriceList",tiers)
    fun quote(count: Int) = costFromPrices(mapOf("C25804" to (1..count).map { "R$it" }),listOf(item),"test")
    check(quote(4).getString("subtotalCny") == "0.0940")
    check(quote(5).let { !it.getBoolean("bulkReference") && it.getString("subtotalCny") == "0.0555" })
    item.put("theRatio",5)
    check(quote(4).getBoolean("bulkReference"))
    val partial = costFromPrices(legacy,listOf(item),"p0")
    check(partial.getInt("priced") == 1 && partial.getString("subtotalCny") == "0.0235")
    val lines = partial.getJSONArray("lines")
    check((0 until lines.length()).map { lines.getJSONObject(it) }
        .filter { !it.has("unitCny") }.map { it.getString("code") }.toSet() ==
        setOf("C3872443","C49257","C22809"))
    item.put("productUnit","卷")
    check(quote(1).let { it.getInt("priced") == 0 && it.isNull("subtotalCny") })
    check(costFromPrices(legacy,emptyList(),"empty").isNull("subtotalCny"))
    println("PASS legacy P0 BOM, quantity tiers, decimal sums, order multiple, partial and absent prices, unit mismatch")
}
