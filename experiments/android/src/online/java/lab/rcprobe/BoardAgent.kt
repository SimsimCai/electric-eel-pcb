package lab.rcprobe

import ai.koog.agents.core.agent.AIAgent
import ai.koog.agents.core.agent.config.AIAgentConfig
import ai.koog.agents.core.agent.functionalStrategy
import ai.koog.agents.core.environment.ToolResultKind
import ai.koog.agents.core.tools.ToolRegistry
import ai.koog.agents.core.tools.annotations.LLMDescription
import ai.koog.agents.core.tools.annotations.Tool
import ai.koog.agents.core.tools.reflect.ToolSet
import ai.koog.http.client.ktor.KtorKoogHttpClient
import ai.koog.prompt.dsl.prompt
import ai.koog.prompt.executor.clients.deepseek.DeepSeekLLMClient
import ai.koog.prompt.executor.clients.deepseek.DeepSeekModels
import ai.koog.prompt.executor.clients.deepseek.DeepSeekParams
import ai.koog.prompt.executor.clients.openai.OpenAIModels
import ai.koog.prompt.executor.llms.MultiLLMPromptExecutor
import ai.koog.prompt.params.LLMParams
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpResponseValidator
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.URL
import java.net.URLEncoder
import javax.net.ssl.HttpsURLConnection

class BoardTools(
    private val firstCap330: Boolean,
    private val catalogKey: String,
    private val maxParts: Int,
    private val wish: String,
    private val invokeLocal: suspend (String, JSONObject) -> JSONObject
) : ToolSet {
    var last = JSONObject()
        private set
    var attempts = 0
        private set
    var supported = true
        private set
    var reason = ""
        private set
    var groupedOutputs = false
        private set
    var hasSearchResults = false
        private set
    var lockedCap = false
        private set
    private var activeKinds = emptySet<String>()
    private val requiredKinds = mutableSetOf("pinheader")
    private val catalogParts = mutableMapOf<String,JSONObject>()
    private lateinit var lastParts: JSONArray
    private val official by lazy { LcscCatalog(catalogKey) }

    @Tool
    @LLMDescription("""Freeze requirements. Use default contractJson for DC voltage or AC gain, even with active parts. Only these explicit measurements have alternate formats. Preserve the protocol on follow-ups.
        {circuitType:"rc",outputs:[{net,volts,hz}],lockedCapNf:0,r1Xmm:0} measures low-pass cutoff Hz and full-scale volts per distinct net. Source in sweeps 0 to 5 V with 50 ohms and 1 megohm per output. Record C1 locks in nF and cumulative R1 shift in mm (right positive, -4 to 4).
        {circuitType:"led",targetMa} measures one LED forward current at 5 V. {circuitType:"mosfet"} measures 0/3.3 V GPIO switching of a physical 1 kilohm load at 5 V. {circuitType:"switch_led",targetMa} adds one status LED switching with that load.
        For missing or unsupported requirements set supported=false, give a precise question or reason in Chinese and pass {} for contractJson.""")
    suspend fun plan_design(supported: Boolean, reason: String,
        @LLMDescription("JSON object {source:{net,dcV,resistanceOhm},loads:[{net,ohms}],checks:[{kind,net,hz?,min?,max?}],requiredParts?:[{kind,count,net?,value?,exact?}],partCount?,ports?:[[net names]],portGroups?:[[load nets]],fixedPortNets?:[net names]}. Checks measure signed dc_voltage in V or linear ac_gain relative to the ideal source at hz. Include only user-required hardware. A rule with net counts that node only, otherwise it counts the board. Use ohms or farads for required passive values. partCount is an exact board total and ports specifies separate connectors in physical pin order. On boards over 20 parts, group outputs the user wants near each other. fixedPortNets keeps matching connectors at their initial auto-placed positions during optimization.")
        contractJson: String): String {
        this.supported = supported
        this.reason = reason
        if (!supported) return reason
        val spec = JSONObject(contractJson)
        val protocol = spec.optString("circuitType","measurements")
        val plan = when (protocol) {
            "measurements" -> JSONObject().put("circuitType",protocol).put("wish",wish).put("contract",spec)
            "rc" -> spec.apply {
                if (!has("lockedCapNf")) put("lockedCapNf",0)
                if (!has("r1Xmm")) put("r1Xmm",0)
            }
            else -> spec
        }
        val frozen = invokeLocal("plan_design",plan)
        if (protocol=="measurements") {
            val contract = frozen.getJSONObject("contract")
            requiredKinds += contract.optJSONArray("requiredParts")?.objects().orEmpty().map { it.getString("kind") }
            groupedOutputs = contract.optInt("partCount")>1 || contract.getJSONArray("loads").length()>1 ||
                contract.getJSONArray("checks").objects().map { it.getString("net") }.distinct().size>1
            return frozen.toString()
        }
        if (protocol=="rc") {
            groupedOutputs = frozen.getJSONArray("outputs").length()>1
            lockedCap = frozen.getDouble("lockedCapNf")>0
            if (lockedCap) requiredKinds += "capacitor"
            return "$frozen\nAllow 1 mV at zero, 5% error at full scale, 10% on the -3 dB cutoff. " +
                "Provide a separate three-pin connector for in, 0 and each output. Preserve locked values and positions."
        }
        activeKinds = if (protocol=="switch_led") setOf("mosfet","led") else setOf(protocol)
        requiredKinds += activeKinds + "resistor"
        return "$frozen\nBench ports: in (5 V), 0" + (if (protocol=="led") "" else ", gpio (control)") +
            ". Reserve testprobe and testlamp. LED target tolerance is 10%, resistor power limit 100 mW. " +
            "For switching, check on-state load current within 0.1 mA, voltage drop and off-state leakage. " +
            "Search by category without keywords. This bench automatically verifies active devices online."
    }

    @Tool
    @LLMDescription("Search a batch of parts using queriesJson=[{kind,min?,max?,code?,keyword?}]. Supported kinds: pinheader, resistor, capacitor, led, mosfet. No keyword means the approved local catalog. An optional keyword searches a public index and returns only exact catalog matches as eligible parts. Numeric bounds use ohms and farads. Include the connector. Set more=true to request another batch before simulation. All eligible parts found this turn remain available.")
    suspend fun search_parts(queriesJson: String, more: Boolean=false): String {
        val previousSize = catalogParts.size
        val queries = JSONArray(queriesJson)
        for (q in queries.objects()) {
            q.remove("online")
            val kind = q.getString("kind")
            var term = q.optString("keyword").ifBlank { q.optString("code") }
            if (term.isEmpty() && kind in activeKinds) {
                val local = invokeLocal("search_parts",JSONObject().put("queries",JSONArray().put(q)))
                val candidate = local.getJSONArray("groups").getJSONObject(0).getJSONArray("candidates").optJSONObject(0)
                check(candidate!=null) { "器件目录验证失败：$kind 没有可用于工作点测量的本地候选。" }
                term = candidate.getString("mpn")
            }
            if (term.isEmpty()) continue
            require(term.length<=80) { "器件关键词过长" }
            val hits = withContext(Dispatchers.IO) {
                if (catalogKey.isNotBlank()) {
                    val rows=official.readTool("search_components",JSONObject().put("keyword",term)
                        .put("original_query",term).put("page_size",8)).getJSONObject("searchResult")
                        .getJSONArray("productRecordList")
                    return@withContext JSONArray(rows.objects().map {
                        val item=it.getJSONObject("productVO")
                        JSONObject().put("code",item.getString("productCode")).put("mpn",item.getString("productModel"))
                            .put("package",item.optString("encapsulationModel"))
                    })
                }
                val url = URL("https://jlcsearch.tscircuit.com/api/search?q="+URLEncoder.encode(term,"UTF-8")+"&limit=8")
                val connection = url.openConnection() as HttpsURLConnection
                connection.connectTimeout=12000
                connection.readTimeout=12000
                try {
                    check(connection.responseCode==200) { "在线器件索引 HTTP "+connection.responseCode }
                    val body=connection.inputStream.bufferedReader().use { it.readText() }
                    JSONArray(JSONObject(body).getJSONArray("components").objects().map {
                        JSONObject().put("code","C"+it.getLong("lcsc")).put("mpn",it.getString("mfr")).put("package",it.optString("package"))
                    })
                } finally { connection.disconnect() }
            }
            q.put("online",JSONObject().put("source",if(catalogKey.isBlank()) "jlcsearch.tscircuit.com" else "agent.szlcsc.com")
                .put("keyword",term).put("hits",hits))
        }
        val groups = invokeLocal("search_parts",JSONObject().put("queries",queries)).getJSONArray("groups")
        val result = groups.objects().zip(queries.objects()).joinToString("\n") { (group, query) ->
            val kind = group.getString("kind")
            val parts = group.getJSONArray("candidates").objects()
            check(kind !in activeKinds || parts.isNotEmpty()) { "器件目录验证失败：$kind 在线料号和型号未与本地候选精确匹配。" }
            for (part in parts) catalogParts[part.getString("code")] = part
            kind + ": " + parts.joinToString(" | ") { part ->
                "${part.getString("code")} ${part.getString("mpn")} ${part.getString("parameters")} ${part.getString("footprint")} pins=${part.getJSONArray("pins")} roles=${part.optJSONArray("pinRoles") ?: ""}"
            }.ifEmpty {
                val hits = query.optJSONObject("online")?.getJSONArray("hits")
                if (hits == null) "no eligible matches; omit numeric bounds to list this category"
                else "no eligible matches; public candidates (unqualified): " +
                    hits.objects().joinToString { it.getString("code")+" "+it.getString("mpn") } +
                    ". Omit keyword and bounds to request the validated category."
            }
        }
        val missing = (requiredKinds + queries.objects().map { it.getString("kind") }) -
            catalogParts.values.map { it.getString("kind") }.toSet()
        hasSearchResults = missing.isEmpty() && (!more || catalogParts.size==previousSize)
        val next = when {
            !hasSearchResults -> "Search again without value filters. Categories without eligible parts: " + missing.joinToString().ifEmpty { "none" }
            groupedOutputs -> "DRAFT STAGE. Simulation and export are automatic later. Provide an unverified proposed netlist now. " +
                "Return only a JSON array of {outputs:[all equivalent output names],parts:[{code,pins:[net names in order]}]}. " +
                "One group per distinct requirement. Use @out itself both on the external connector AND the corresponding circuit terminals. " +
                "Use unique intermediate names with suffix _@out for internal nodes. Never repeat the parts within a group. " +
                "Calculate loaded transfer functions, bias and expanded part count before writing the array."
            else -> "Draft a netlist now. Calculate the loaded response, check return paths, then give only a JSON array of {ref,code,pins}. Every net including ground (string 0) must join at least two physical pins. Total budget including connectors: $maxParts."
        }
        return result + "\nAvailable codes across batches: " + catalogParts.keys.joinToString() + "\n" + next
    }

    @Tool
    @LLMDescription("Submit the complete physical netlist for ngspice. partsJson=[{ref,code,pins}], each pins array lists net names in physical pin number order. Use only eligible codes from the current searches. Prefix refs by kind (R,C,D,Q,J), followed by positive integers.")
    suspend fun simulate_design(partsJson: String): String = submitDesign { JSONArray(partsJson) }

    @Tool
    @LLMDescription("Simulate the WHOLE board. branchesJson is a JSON string of groups, e.g. [{\"outputs\":[\"x1\",\"x2\"],\"parts\":[{\"code\":\"C...\",\"pins\":[\"mid_@out\",\"@out\"]}]}]. Each pins array is flat strings, pin 1 first. Include ALL functional components and connectors in one call. Use one group per distinct function. Each part repeats once per output, substituting @out anywhere in a net name. Omit outputs for shared circuitry. Refs are generated. Resubmit all groups on repairs.")
    suspend fun simulate_branches(branchesJson: String): String = submitDesign {
        val groups=JSONArray(branchesJson).objects()
        val counts=groups.map { g -> (g.optJSONArray("outputs")?.length() ?: 0).coerceAtLeast(1).toLong()*g.getJSONArray("parts").length() }
        require(counts.sum() in 1..maxParts.toLong()) {
            "Expanded groups $counts total ${counts.sum()}, budget 1..$maxParts including connectors. Keep all required hardware."
        }
        val refs=mutableMapOf<String,Int>()
        val prefixes=mapOf("resistor" to "R","capacitor" to "C","led" to "D","mosfet" to "Q","pinheader" to "J")
        val parts=JSONArray()
        for (group in groups) {
            val outputs=group.optJSONArray("outputs")
            val rows=group.getJSONArray("parts").objects()
            for (i in 0 until (outputs?.length() ?: 0).coerceAtLeast(1)) for (p in rows) {
                val code=p.getString("code")
                val item=requireNotNull(catalogParts[code]) { "Search and select an eligible catalog code: $code" }
                val prefix=prefixes.getValue(item.getString("kind"))
                val seq=(refs[prefix] ?: 0)+1
                refs[prefix]=seq
                val pins=p.getJSONArray("pins")
                val expanded=JSONArray((0 until pins.length()).map { j ->
                    val net=pins.getString(j)
                    if (outputs==null || outputs.length()==0) net else net.replace("@out",outputs.getString(i))
                })
                parts.put(JSONObject().put("ref",prefix+seq).put("code",code).put("pins",expanded))
            }
        }
        parts
    }

    @Tool
    @LLMDescription("Change only the defective physical parts on the last measured board. editsJson is a JSON array of {ref,pins?,code?}. For changed connections give the complete flat list of literal net names in physical pin order. Copy real references and net names, no placeholders. Unlisted parts remain unchanged. The entire board will be measured again.")
    suspend fun revise_design(editsJson: String): String = submitDesign {
        val parts = JSONArray(lastParts.toString())
        val byRef = parts.objects().associateBy { it.getString("ref") }
        for (edit in JSONArray(editsJson).objects()) {
            val ref = edit.getString("ref")
            val part = requireNotNull(byRef[ref]) { "Unknown designator: $ref" }
            if (edit.has("pins")) part.put("pins",edit.getJSONArray("pins"))
            if (edit.has("code")) part.put("code",edit.getString("code"))
        }
        parts
    }

    private suspend fun submitDesign(expand: ()->JSONArray): String {
        check(attempts < 3) { "Two repairs exhausted" }
        attempts++
        last = JSONObject()
        val submitted=expand()
        last = invokeLocal("simulate_design",JSONObject().put("parts",submitted))
        lastParts = submitted
        if (last.getBoolean("pass")) return last.toString()
        val readings = last.optJSONArray("readings") ?: last.optJSONArray("outputs")
            ?: return "ngspice operating point: $last. Compare with the frozen limits and resubmit the complete netlist."
        val failed = readings.objects().filterNot { it.getBoolean("pass") }
        val nets = failed.map { it.getString("net") }.toSet()
        val affected = submitted.objects().filter { row ->
            val pins = row.getJSONArray("pins")
            (0 until pins.length()).any { pins.getString(it) in nets }
        }.map { row ->
            val roles = catalogParts.getValue(row.getString("code")).optJSONArray("pinRoles")
            JSONObject(row.toString()).put("pinRoles",roles)
        }
        val bias = last.optJSONArray("ledBias")?.objects()?.filter { it.getString("anode") in nets || it.getString("cathode") in nets }
        val estimates = last.optJSONArray("estimatedOptions")
        return "ngspice failed checks with frozen bounds: " + JSONArray(failed) +
            ". Physical pins on these nets: " + JSONArray(affected) +
            (if (bias.isNullOrEmpty()) "" else ". Signed forward bias (A minus K), check polarity: "+JSONArray(bias)) +
            (if (estimates == null || estimates.length()==0) "" else ". Catalog substitutions estimated for this topology only, verify in ngspice: "+estimates) +
            ". Revise the parts or connections without changing the requirements."
    }

    @Tool
    @LLMDescription("Apply an RC design and measure it. Resistors in ohms: 10000 or 15000; capacitance in nF: 270 or 330.")
    suspend fun apply_and_simulate(upperOhm: Int, lowerOhm: Int, capNf: Int): String {
        check(attempts < 3) { "Two repairs exhausted" }
        check(!firstCap330 || attempts > 0 || capNf == 330) { "The first trial must use 330 nF" }
        attempts++
        val args = JSONObject().put("upperOhm", upperOhm).put("lowerOhm", lowerOhm).put("capNf", capNf)
        last = invokeLocal("apply_and_simulate", args)
        val full = last.getDouble("full")
        val cutoff = last.getDouble("cutoff")
        return "Rupper=$upperOhm ohm, Rlower=$lowerOhm ohm, C=$capNf nF. " +
            "DC full scale=$full V, required 2.85..3.15 V, DC in range=${full in 2.85..3.15}. " +
            "Cutoff=$cutoff Hz, target=100 Hz +/- 10%. " +
            "Zero=${last.getDouble("zero")} V. Overall pass=${last.getBoolean("pass")}. Revision=${last.getString("revision")}"
    }

    @Tool
    @LLMDescription("Route, check and export the most recently measured passing design. Copy its full revision verbatim.")
    suspend fun route_and_export(revision: String): String {
        check(last.optBoolean("pass") && revision == last.getString("revision")) { "Stale or failing revision" }
        return invokeLocal("route_and_export", JSONObject().put("revision", revision)).toString()
    }
}

// Losslessly group identical channel requirements for the model. The simulator always receives the expanded contract.
private fun groupedBrief(contract: JSONObject): String {
    val groups = linkedMapOf<String,MutableList<String>>()
    for (load in contract.getJSONArray("loads").objects()) {
        val net = load.getString("net")
        fun rules(field: String) = contract.getJSONArray(field).objects().filter { it.getString("net")==net }
            .map { JSONObject(it.toString()).apply { remove("net") } }
        val ports = contract.getJSONArray("ports")
        val pins = (0 until ports.length()).map { i -> ports.getJSONArray(i) }
            .map { p -> (0 until p.length()).map { p.getString(it) } }.single { net in it }
        val group = JSONObject().put("loadOhms",load.getDouble("ohms"))
            .put("connectorPins",JSONArray(pins.map { if (it==net) "@out" else it }))
            .put("checks",JSONArray(rules("checks"))).put("requiredParts",JSONArray(rules("requiredParts")))
        groups.getOrPut(group.toString()) { mutableListOf() }.add(net)
    }
    return JSONObject().put("source",contract.getJSONObject("source")).put("partCount",contract.getInt("partCount"))
        .put("groups",JSONArray(groups.map { (spec,nets) -> JSONObject(spec).put("outputs",JSONArray(nets)) })).toString()
}

internal suspend fun runBoardAgent(
    provider: String, modelId: String, key: String, wish: String, firstCap330: Boolean,
    receipt: JSONObject, maxParts: Int, chatContext: String? = null, catalogKey: String = "",
    frozenContract: JSONObject? = null,
    previousDesign: JSONObject? = null,
    invokeLocal: suspend (String, JSONObject) -> JSONObject
): String = HttpClient(OkHttp) {
    // Koog 1.4.0 can leave metaInfo.modelId empty even when the API returned a model.
    HttpResponseValidator {
        validateResponse { response ->
            if (response.status.isSuccess()) {
                receipt.put("responseModel", JSONObject(response.bodyAsText()).getString("model"))
            }
        }
    }
}.use { http ->
    val deepSeek = provider == "deepseek"
    val transport = KtorKoogHttpClient.Factory(http)
    val client = if (deepSeek) DeepSeekLLMClient(key, httpClientFactory = transport)
        else BoardChatClient(provider, key, transport)
    val model = (if (deepSeek) DeepSeekModels.DeepSeekV4Flash else OpenAIModels.Chat.GPT4o).copy(id = modelId)
    val params = if (deepSeek) DeepSeekParams(temperature = 0.0, additionalProperties = mapOf(
        "thinking" to buildJsonObject { put("type", "disabled") }
    )) else LLMParams()
    val legacy = chatContext == null && frozenContract == null
    val board = BoardTools(firstCap330,catalogKey,maxParts,wish,invokeLocal)
    val tools = board.asTools()
    var apply = tools.single { it.descriptor.name == if(legacy) "apply_and_simulate" else "simulate_design" }.descriptor
    val export = tools.single { it.descriptor.name == "route_and_export" }.descriptor
    val plan = tools.single { it.descriptor.name == "plan_design" }.descriptor
    val search = tools.single { it.descriptor.name == "search_parts" }.descriptor
    val calls = JSONArray()
    receipt.put("framework", "Koog 1.4.0").put("provider", provider).put("model", modelId)
        .put("wish", wish).put("firstCap330", firstCap330).put("calls", calls)
    if (frozenContract != null) {
        receipt.put("frozenContract", frozenContract)
        board.plan_design(true, "", frozenContract.toString())
    }
    val revise = tools.single { it.descriptor.name=="revise_design" }.descriptor
    val previousFeedback = previousDesign?.let { prior ->
        receipt.put("repairFrom",prior.getString("revision"))
        val parts = prior.getJSONObject("arguments").getJSONArray("parts")
        val categories = listOf("pinheader","resistor","capacitor","led","mosfet")
        val options = board.search_parts(JSONArray(categories.map { JSONObject().put("kind",it) }).toString())
        val feedback = board.simulate_design(parts.toString())
        apply = revise
        "$options\nCurrent measured board:\n$feedback"
    }
    val instruction = """Design a passive voltage divider with a shunt capacitor. Source 50 ohms, load 1 megohm.
        |Use the requested tools. At 5 V target 3.00 V +/- 5%; at zero target 0 V +/- 1 mV; cutoff 100 Hz +/- 10%.
        |Rupper connects input to output; Rlower and C connect output to ground. If DC passes, preserve both resistors.
        |For fixed resistors the cutoff is inversely proportional to C. Estimate Cnew = Cold * measuredHz / targetHz.
        |Use measured results to revise component values when the circuit fails. When it passes, export the exact revision.
    """.trimMargin() + if (firstCap330) " Test condition: the first design must use 330 nF. After measurement either capacitor is available." else ""
    val systemPrompt = if (legacy) instruction else """
        |Design your own circuit from the requested behavior. Maximum $maxParts physical components including connectors.
        |If a frozen contract is supplied, it is binding. Otherwise freeze a measurement contract before selecting a topology. Keep all source and load conditions, measured nodes, numerical bounds, and explicit hardware constraints. For follow-ups preserve previous requirements unless the user changes them.
        |Represent DC magnitude limits as signed bounds. Do not add an opposite bound to one-sided specifications. Never silently replace an unsupported measurement with another one.
        |Use the local catalog for eligible hardware. Query all needed categories together without numeric bounds first, including pinheader, with more=false. Only returned eligible codes can be placed. Read pin numbers and roles before assigning nets.
        |Use 0 as ground. Other nets must start with a lowercase letter, use only lowercase letters, digits or underscores, be at most 16 characters and avoid gnd. Name the input in unless specified.
        |Omit requiredParts, partCount and ports unless the user explicitly fixes them. Choose connector pin assignments after checking the catalog.
        |Connect the named source, ground and all external load nodes to physical connector pins. Keep testbench sources and loads off the PCB. Use identical names for connected nets.
        |Choose all parts and physical pin connections. Sum the size of each group times its repetitions including every connector. Meet partCount exactly when specified. Each ports entry requires a separate connector with those pins in order. Preserve distinct internal nets where necessary.
        |Use local measurements to revise the complete design. Only export a passing revision, copying its revision ID exactly.
    """.trimMargin()
    val instructions = systemPrompt + "\nWhen a tool is available, call that tool exactly once. Batch independent part searches in queriesJson."
    receipt.put("systemPrompt", instructions)
        .put("toolChoice", if (provider=="anthropic" || provider=="ark-plan") "auto" else "named")
        .put("startedAtMs", System.currentTimeMillis())
    val started = System.nanoTime()
    MultiLLMPromptExecutor(client).use { executor ->
        val config = AIAgentConfig(prompt("rc-live", params) { system(instructions) }, model, 10)
        val agent = AIAgent<String, String>(promptExecutor = executor, agentConfig = config,
            toolRegistry = ToolRegistry { tools(tools) }, strategy = functionalStrategy { input ->
                var expected = when {
                    legacy -> apply
                    previousFeedback != null -> if (board.last.getBoolean("pass")) export else revise
                    frozenContract != null -> search
                    else -> plan
                }
                var searches = 0
                var planCorrection = false
                llm.writeSession { this.tools = listOf(expected) }
                var response = requestLLMForceOneTool(input, expected)
                while (true) {
                    val requested = getToolCalls(response)
                    check(requested.size == 1) { "需要一次 ${expected.name} 调用，收到 ${requested.size} 次" }
                    val call = requested.single()
                    check(call.tool == expected.name) { "Unexpected tool: " + call.tool }
                    if (expected==search) check(++searches<=3) { "本轮三次器件检索已用完，仍未形成可仿真的设计" }
                    val entry = JSONObject().put("tool", call.tool).put("callId", call.id)
                        .put("arguments", JSONObject(call.args)).put("responseModel", receipt.getString("responseModel"))
                        .put("tokens", response.metaInfo.totalTokensCount)
                        .put("elapsedMs", (System.nanoTime()-started)/1_000_000)
                    calls.put(entry)
                    // These reflected tool parameters carry structured JSON as Kotlin strings.
                    val field = when (call.tool) {
                        "search_parts" -> "queriesJson"
                        "simulate_design" -> "partsJson"
                        "simulate_branches" -> "branchesJson"
                        "revise_design" -> "editsJson"
                        else -> null
                    }
                    val rawArgs=JSONObject(call.args)
                    val array=field?.let { rawArgs.optJSONArray(it) }
                    if (array!=null) rawArgs.put(field,array.toString())
                    rawArgs.optJSONObject("contractJson")?.let { rawArgs.put("contractJson",it.toString()) }
                    val executable = call.copy(args=rawArgs.toString())
                    val results = executeTools(listOf(executable))
                    val result = results.single()
                    entry.put("result", result.output)
                    if (result.resultKind != ToolResultKind.Success && expected==plan && !planCorrection) {
                        planCorrection=true
                        response=sendToolResultsForceOneTool(results,plan)
                        continue
                    }
                    if (result.resultKind != ToolResultKind.Success && !legacy && expected==apply && board.attempts in 1..2) {
                        response=sendToolResultsForceOneTool(results,apply)
                        continue
                    }
                    check(result.resultKind == ToolResultKind.Success) { result.output }
                    if (expected == export) break
                    if (expected == plan) {
                        if (!board.supported) {
                            receipt.put("hold", board.reason.ifBlank { "请求超出当前器件及测试台范围。" })
                            return@functionalStrategy ""
                        }
                        expected = search
                        llm.writeSession { this.tools = listOf(expected) }
                        response = sendToolResultsForceOneTool(results, expected)
                        continue
                    }
                    if (expected == search) {
                        if (board.groupedOutputs) apply=tools.single { it.descriptor.name=="simulate_branches" }.descriptor
                        expected = if (board.hasSearchResults) apply else search
                        if (expected==apply) {
                            llm.writeSession { this.tools = emptyList() }
                            sendToolResults(results)
                            llm.writeSession { this.tools = listOf(apply) }
                            val submit = if (board.groupedOutputs)
                                "Submit your proposed array as branchesJson, correcting any errors. Every connection uses the exact same name on both sides: connector @out must connect to functional part pins named @out. Match all part counts and physical pin roles."
                            else "Submit your proposed array as partsJson, correcting any errors. Use the catalog's physical pin order and frozen names."
                            response=requestLLMForceOneTool(submit,apply)
                            continue
                        }
                        llm.writeSession { this.tools = listOf(expected) }
                        response = sendToolResultsForceOneTool(results, expected)
                        continue
                    }
                    if (!legacy) {
                        val passed = board.last.getBoolean("pass")
                        val hold = when {
                            !passed && board.lockedCap -> "所选器件未达到本轮指标，已保留指定电容。"
                            !passed && board.attempts >= 3 -> "已用完两轮自动修复，实测值仍超出目标。"
                            passed && !board.last.getBoolean("canExport") -> "仿真达标。该器件组合还没有验证过的嘉立创原生样板。"
                            else -> null
                        }
                        if (hold != null) {
                            val rev = board.last.getString("revision")
                            receipt.put("hold", hold)
                            invokeLocal("preview_board", JSONObject().put("revision", rev))
                            break
                        }
                    }
                    if (!board.last.getBoolean("pass") && board.attempts >= 3) error("Two repairs exhausted")
                    if (frozenContract!=null && !board.last.getBoolean("pass")) apply = revise
                    expected = if (board.last.getBoolean("pass")) export else apply
                    llm.writeSession { this.tools = listOf(expected) }
                    response = sendToolResultsForceOneTool(results, expected)
                }
                board.last.getString("revision")
            })
        return agent.run(when {
            previousFeedback!=null -> "Repair this board, retaining its working sections. $wish\n$previousFeedback"
            frozenContract != null -> "Design brief:\n$wish\nFrozen contract:\n" +
                if (frozenContract.has("ports") && frozenContract.has("partCount") && frozenContract.has("requiredParts"))
                    groupedBrief(frozenContract) else frozenContract.toString()
            legacy -> wish
            else -> "Past turns and designs:\n$chatContext\nCurrent request:\n$wish"
        })
    }
}
