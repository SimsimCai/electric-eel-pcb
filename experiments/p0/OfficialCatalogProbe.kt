import lab.rcprobe.LcscCatalog
import org.json.JSONArray
import org.json.JSONObject

/** Standalone Android MCP client for the read-only catalog experiment. */
fun main(args: Array<String>) {
    val key = checkNotNull(System.`in`.bufferedReader().readLine())
    val catalog = LcscCatalog(key)
    val definitions = catalog.definitions
    val search = definitions.getValue("search_components").getJSONObject("inputSchema")
    println(JSONObject().put("protocol",catalog.protocol).put("toolNames",JSONArray(definitions.keys.sorted()))
        .put("searchInputs",search.getJSONObject("properties").names()).put("required",search.optJSONArray("required")))
    val activeCodes = mutableSetOf<String>()
    for (term in args) {
        val query = JSONObject().put("keyword",term).put("original_query",term).put("page_size",8)
        val found = catalog.readTool("search_components",query).getJSONObject("searchResult")
        val rows = found.getJSONArray("productRecordList")
        val hits = JSONArray()
        for (i in 0 until rows.length()) {
            val item = rows.getJSONObject(i).getJSONObject("productVO")
            val hit = JSONObject().put("code",item.getString("productCode")).put("mpn",item.getString("productModel"))
            if (hit.getString("code") in setOf("C3030991","C179868")) activeCodes.add(hit.getString("code"))
            for (field in listOf("stockStatus","productGradePlateName","encapsulationModel")) {
                if (!item.isNull(field)) hit.put(field,item.getString(field))
            }
            hits.put(hit)
        }
        println(JSONObject().put("keyword",term).put("hits",hits).put("total",found.opt("totalCount")))
    }
    for (code in activeCodes) {
        val byCode = JSONObject().put("product_code",code)
        val detail = catalog.readTool("get_component_detail",byCode)
        val sheet = catalog.readTool("get_datasheet_info",byCode)
        val files = sheet.getJSONObject("files").getJSONArray("fileTypeVOList")
        val formats = JSONArray()
        for (i in 0 until files.length()) {
            val links = files.getJSONObject(i).getJSONArray("detailVOList")
            for (j in 0 until links.length()) {
                val file = links.getJSONObject(j)
                formats.put(JSONObject().put("suffix",file.optString("fileSuffix"))
                    .put("linkAvailable",listOf("urlSign","linkAddress","fileUrl").any { !file.isNull(it) && file.optString(it).isNotBlank() }))
            }
        }
        println(JSONObject().put("detail",code).put("mpn",detail.getJSONObject("productRecord").getString("productModel"))
            .put("parameterCount",detail.getJSONArray("paramList").length()).put("files",formats))
    }
}
