import org.json.JSONArray
import org.json.JSONObject
import java.net.URL
import javax.net.ssl.HttpsURLConnection

/** Standalone Android MCP client for the read-only catalog experiment. */
fun main(args: Array<String>) {
    val key = checkNotNull(System.`in`.bufferedReader().readLine())
    var session: String? = null
    var protocol = "2025-06-18"
    var sequence = 0
    fun call(method: String, params: JSONObject, notification: Boolean = false): JSONObject {
        val message = JSONObject().put("jsonrpc","2.0").put("method",method).put("params",params)
        if (!notification) message.put("id",++sequence)
        val connection = URL("https://agent.szlcsc.com/mcp").openConnection() as HttpsURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 15000
            connection.readTimeout = 30000
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.setRequestProperty("Content-Type","application/json")
            connection.setRequestProperty("Accept","application/json, text/event-stream")
            connection.setRequestProperty("Authorization","Bearer "+key)
            if (method != "initialize") connection.setRequestProperty("MCP-Protocol-Version",protocol)
            session?.let { connection.setRequestProperty("Mcp-Session-Id",it) }
            connection.outputStream.use { it.write(message.toString().toByteArray()) }
            check(connection.responseCode in 200..299) { "$method HTTP ${connection.responseCode}" }
            if (method == "initialize") session = connection.getHeaderField("Mcp-Session-Id")
            if (notification) return JSONObject()
            val reply = connection.inputStream.bufferedReader().use { input ->
                if (connection.contentType.orEmpty().startsWith("text/event-stream")) {
                    val data = mutableListOf<String>()
                    var result: JSONObject? = null
                    while (result == null) {
                        val line = input.readLine() ?: error("MCP stream ended before response $sequence")
                        if (line.startsWith("data:")) data.add(line.substring(5).trimStart())
                        if (line.isEmpty() && data.isNotEmpty()) {
                            val event = JSONObject(data.joinToString("\n"))
                            if (event.optInt("id",-1) == sequence) result = event
                            data.clear()
                        }
                    }
                    result
                } else JSONObject(input.readText())
            }
            check(reply.getInt("id") == sequence && !reply.has("error")) {
                "$method JSON-RPC error ${reply.optJSONObject("error")?.optInt("code")}"
            }
            return reply.getJSONObject("result")
        } finally {
            connection.disconnect()
        }
    }
    val init = call("initialize",JSONObject().put("protocolVersion",protocol)
        .put("capabilities",JSONObject()).put("skill_version","1.0.8")
        .put("clientInfo",JSONObject().put("name","android-eel-probe").put("version","1.0.8")))
    protocol = init.getString("protocolVersion")
    call("notifications/initialized",JSONObject(),true)
    val tools = call("tools/list",JSONObject()).getJSONArray("tools")
    val definitions = (0 until tools.length()).map { tools.getJSONObject(it) }.associateBy { it.getString("name") }
    val search = definitions.getValue("search_components").getJSONObject("inputSchema")
    println(JSONObject().put("protocol",protocol).put("toolNames",JSONArray(definitions.keys.sorted()))
        .put("searchInputs",search.getJSONObject("properties").names()).put("required",search.optJSONArray("required")))
    fun readTool(name: String, arguments: JSONObject): JSONObject {
        check(name in definitions)
        val result = call("tools/call",JSONObject().put("name",name).put("arguments",arguments))
        check(!result.optBoolean("isError")) { "$name tool error" }
        val payload = JSONObject(result.getJSONArray("content").getJSONObject(0).getString("text"))
        check(payload.getBoolean("ok")) { "$name service error ${payload.optInt("code")}" }
        return payload.getJSONObject("result")
    }
    val activeCodes = mutableSetOf<String>()
    for (term in args) {
        val query = JSONObject().put("keyword",term).put("original_query",term).put("page_size",8)
        val found = readTool("search_components",query).getJSONObject("searchResult")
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
        val detail = readTool("get_component_detail",byCode)
        val sheet = readTool("get_datasheet_info",byCode)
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
