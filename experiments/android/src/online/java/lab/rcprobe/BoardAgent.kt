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
import ai.koog.prompt.executor.clients.openai.OpenAILLMClient
import ai.koog.prompt.executor.clients.openai.OpenAIModels
import ai.koog.prompt.executor.llms.MultiLLMPromptExecutor
import ai.koog.prompt.params.LLMParams
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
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
    var lockedCap = 0
        private set
    var supported = true
        private set
    var reason = ""
        private set
    private var targets = JSONArray()
    private var circuitType = "rc"
    val usesMeasurements get() = circuitType=="measurements"
    var groupedOutputs = false
        private set
    private val foundKinds = mutableSetOf<String>()
    private val resistanceOhms = mutableMapOf<String,Double>()
    private val catalogParts = mutableMapOf<String,JSONObject>()
    private val official by lazy { LcscCatalog(catalogKey) }
    val hasSearchResults: Boolean
        get() = if (circuitType=="measurements") "pinheader" in foundKinds && foundKinds.size>1
        else "resistor" in foundKinds && "pinheader" in foundKinds &&
            (if (circuitType=="rc") targets.objects().none { it.getDouble("hz") > 0 } || "capacitor" in foundKinds
             else if (circuitType=="switch_led") "led" in foundKinds && "mosfet" in foundKinds else circuitType in foundKinds)

    @Tool
    @LLMDescription("Freeze the acceptance criteria before choosing parts. For explicit DC voltage and/or AC gain bounds use circuitType=measurements, outputsJson=[], zero lockedCapNf/r1Xmm, and contractJson={source:{net,dcV,resistanceOhm},loads:[{net,ohms}],checks:[{kind,net,hz?,min?,max?}]}. Kinds: dc_voltage (signed volts), ac_gain (linear magnitude relative to ideal source at hz). Preserve all requested bounds, including both signs for magnitude of DC. Legacy modes: rc outputsJson=[{net,volts,hz}], led or switch_led with targetMa, mosfet. For unsupported requests give a specific Chinese reason.")
    suspend fun plan_design(supported: Boolean, outputsJson: String, lockedCapNf: Int, r1Xmm: Int, reason: String,
                            @LLMDescription("Required JSON array of explicitly requested hardware. Object fields: kind (pinheader, led, mosfet, resistor, capacitor), integer count, optional net, optional NUMERIC value in ohms or farads for resistors/capacitors only. 100 nF is 1e-7. Use kind led for the catalog red LED and omit its value. Count is local to that one net. Use [] when no specific hardware was requested.") requiredPartsJson: String,
                            circuitType: String="rc", targetMa: Double=0.0, contractJson: String="{}"): String {
        this.supported = supported
        this.reason = reason
        if (!supported) return reason
        targets = JSONArray(outputsJson)
        val plan = JSONObject().put("outputs", targets).put("lockedCapNf", lockedCapNf).put("r1Xmm", r1Xmm)
            .put("circuitType",circuitType).put("targetMa",targetMa)
        if (circuitType=="measurements") plan.put("wish",wish).put("contract",JSONObject(contractJson).put("requiredParts",JSONArray(requiredPartsJson)))
        val frozen = invokeLocal("plan_design", plan)
        groupedOutputs = (frozen.optJSONObject("contract")?.optJSONArray("loads")?.length() ?: 0)>1
        this.circuitType = circuitType
        lockedCap = lockedCapNf
        return frozen.toString()
    }

    @Tool
    @LLMDescription("Search components. queriesJson is an array of {kind,min?,max?,code?,keyword?}. Kinds: led, mosfet, resistor, capacitor, pinheader. A keyword searches the live public index for any kind. Without a keyword, active categories look up a validated MPN and passive categories use bundled parts. Include needed passives and connector. Only eligible matches can enter a design. min/max are ohms or farads.")
    suspend fun search_parts(queriesJson: String): String {
        val queries = JSONArray(queriesJson)
        for (q in queries.objects()) {
            val term = q.optString("keyword").ifBlank { q.optString("code") }.ifBlank { when(q.getString("kind")) {
                "led" -> "150060RS75000"
                "mosfet" -> "CSD13381F4"
                else -> ""
            } }
            q.remove("online")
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
        return groups.objects().zip(queries.objects()).joinToString("\n") { (group, query) ->
            val kind = group.getString("kind")
            val parts = group.getJSONArray("candidates").objects()
            for (part in parts) catalogParts[part.getString("code")] = part
            if (parts.isNotEmpty()) foundKinds.add(kind)
            if (kind=="resistor") for (part in parts) resistanceOhms[part.getString("code")]=part.getDouble("value")
            kind + ": " + parts.joinToString(" | ") { part ->
                "${part.getString("code")} ${part.getString("mpn")} ${part.getString("parameters")} ${part.getString("footprint")} pins=${part.getJSONArray("pins")} roles=${part.optJSONArray("pinRoles") ?: ""}"
            }.ifEmpty {
                val hits = query.optJSONObject("online")?.getJSONArray("hits")
                if (hits == null) "no eligible matches; omit numeric bounds to list this category"
                else "no eligible matches; public candidates (unqualified): " +
                    hits.objects().joinToString { it.getString("code")+" "+it.getString("mpn") } +
                    ". Omit keyword and bounds to request the validated category."
            }
        } + if (groupedOutputs) "\nSend separate groups for outputs of different functions. Expand the full BOM within the part budget." else if (usesMeasurements) "\nBefore submitting a circuit, list a concise proposed BOM, pin roles and predicted DC/AC readings. Use catalog part numbers." else ""
    }

    @Tool
    @LLMDescription("Submit the design and run ngspice. partsJson is an array of objects {ref,code,pins}; use only C codes returned by search, with pins as net names in physical pin order from 1 upwards. Use 'in' for the single signal source, '0' for ground. All external nets need connector pins.")
    suspend fun simulate_design(partsJson: String): String = submitDesign { JSONArray(partsJson) }

    @Tool
    @LLMDescription("Design and simulate multiple outputs. branchesJson is an array of {outputs:[net names],parts:[{code,pins:[physical pin nets]}]}. For each output make ONE copy of the parts you choose for its function. Use @out in pins for that output, in and 0 for shared supply and ground. Give different functions their own groups. Include each output's connector and required real parts. No refs needed. Check sum of outputs.length times parts.length before submitting. Send all groups on a repair. No prewired circuit is provided.")
    suspend fun simulate_branches(branchesJson: String): String = submitDesign {
        val groups=JSONArray(branchesJson).objects()
        val counts=groups.map { g -> g.getJSONArray("outputs").length().toLong()*g.getJSONArray("parts").length() }
        require(counts.sum() in 1..maxParts.toLong()) {
            val allocation=groups.zip(counts).joinToString { (g,count)->g.getJSONArray("outputs").toString()+"="+count }
            "Branch allocation $allocation totals ${counts.sum()}, budget 1..$maxParts. Keep the required connector, capacitor and active device where requested. Check whether a biased nonlinear device already sets its node voltage before adding a separate divider."
        }
        val refs=mutableMapOf<String,Int>()
        val prefixes=mapOf("resistor" to "R","capacitor" to "C","led" to "D","mosfet" to "Q","pinheader" to "J")
        val parts=JSONArray()
        for (group in groups) {
            val outputs=group.getJSONArray("outputs")
            for (i in 0 until outputs.length()) for (p in group.getJSONArray("parts").objects()) {
                val code=p.getString("code")
                val item=requireNotNull(catalogParts[code]) { "Search and select an eligible catalog code: $code" }
                val prefix=prefixes.getValue(item.getString("kind"))
                val seq=(refs[prefix] ?: 0)+1
                refs[prefix]=seq
                val pins=p.getJSONArray("pins")
                val expanded=JSONArray((0 until pins.length()).map { j ->
                    val net=pins.getString(j)
                    if (net=="@out") outputs.getString(i) else net
                })
                parts.put(JSONObject().put("ref",prefix+seq).put("code",code).put("pins",expanded))
            }
        }
        parts
    }

    private suspend fun submitDesign(expand: ()->JSONArray): String {
        check(attempts < 3) { "Two repairs exhausted" }
        attempts++
        last = JSONObject()
        val submitted=expand()
        last = invokeLocal("simulate_design",JSONObject().put("parts",submitted))
        if (last.getBoolean("pass")) return last.toString()
        if (circuitType=="measurements") {
            val reverse=last.optJSONArray("ledBias")?.objects().orEmpty().filter { it.getDouble("forwardV")<=0 }
            val polarity=if (reverse.isEmpty()) "" else " Local DC found these LEDs reverse biased: "+reverse+
                ". For an indicator requested ON, correct its physical pin orientation and check series current limiting."
            if ((last.optJSONArray("estimatedOptions")?.length() ?: 0)>0)
                return "Local readings and estimated replacements for individual passive branches: "+last+polarity+
                    ". Choose one option for each failing passive branch and keep those branch connections. Estimates omit sibling loading. Fix other failing branches too; resubmit ALL groups for full ngspice verification."
            val choices = submitted.objects().map { row ->
                val p = catalogParts.getValue(row.getString("code"))
                val kind = p.getString("kind")
                JSONObject().put("ref",row.getString("ref")).put("pins",row.getJSONArray("pins"))
                    .put("current",p.getString("parameters")).put("options",JSONArray(catalogParts.values
                        .filter { it.getString("kind")==kind }.map { it.getString("code")+" "+it.getString("parameters") }))
            }
            return "Local ngspice readings and frozen bounds: "+last+polarity+". Design and available replacements: "+JSONArray(choices)+
                ". Estimate all measured quantities for your revised design, including source and load effects. Consider changing multiple values together if changing one part cannot meet all bounds. Submit the complete design."
        }
        if (circuitType=="switch_led" && last.getDouble("indicatorForwardV")<=0)
            return "Status LED is reverse-biased while GPIO is ON. Measurement and actual physical pin/net assignment: "+last+
                ". Connect its cathode pin to the drain and its anode pin to the series resistor from 5 V. Submit the corrected physical pin array."
        if (circuitType!="rc") return "Measured operating point failed: "+last+". Check the physical pin order and resistor value before submitting a repair."
        val feedback = last.getJSONArray("outputs").objects().zip(targets.objects()).joinToString("\n") { (actual, goal) ->
            val targetV=goal.getDouble("volts")
            if (targetV<5 && kotlin.math.abs(actual.getDouble("full")-targetV)>0.05*targetV) {
                val net=goal.getString("net")
                val upper=submitted.objects().singleOrNull { p ->
                    val pins=p.getJSONArray("pins")
                    p.getString("code") in resistanceOhms && (0 until pins.length()).map { pins.getString(it) }.toSet()==setOf("in",net)
                }
                val targetLower=upper?.let { resistanceOhms.getValue(it.getString("code"))*targetV/(5-targetV) }
                val choice=targetLower?.let { ohms -> resistanceOhms.minByOrNull { kotlin.math.abs(it.value-ohms) } }
                val hint=if (choice==null) "" else " With "+upper.getString("ref")+" between in and "+net+
                    " held fixed, the nearest lower resistor between "+net+" and ground is "+choice.key+" ("+choice.value+" ohms)."
                return@joinToString actual.toString()+" target "+goal+". DC is out of range."+hint+
                    " Changing capacitance cannot fix DC gain. Then select C for the new Rth and rerun simulation."
            }
            val scale = if (goal.getDouble("hz") > 0 && !actual.isNull("cutoff"))
                " To reach target, multiply this pole's Rth*C by " + actual.getDouble("cutoff")/goal.getDouble("hz") else ""
            actual.toString() + " target " + goal.toString() + scale
        }
        return "Measured by ngspice:\n$feedback. For a shunt capacitor with unchanged resistors, nearest catalog choices " +
            "sorted by the estimated target capacitance: " + last.getJSONArray("tuning") +
            ". Preserve working DC gains; verify the new choice by simulation."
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

internal suspend fun runBoardAgent(
    provider: String, modelId: String, key: String, wish: String, firstCap330: Boolean,
    receipt: JSONObject, maxParts: Int, chatContext: String? = null, catalogKey: String = "",
    invokeLocal: suspend (String, JSONObject) -> JSONObject
): String = HttpClient(OkHttp).use { http ->
    val deepSeek = provider == "deepseek"
    require(deepSeek || provider == "openai") { "Unknown provider" }
    val transport = KtorKoogHttpClient.Factory(http)
    val client = if (deepSeek) DeepSeekLLMClient(key, httpClientFactory = transport)
        else OpenAILLMClient(key, httpClientFactory = transport)
    val model = (if (deepSeek) DeepSeekModels.DeepSeekV4Flash else OpenAIModels.Chat.GPT4o).copy(id = modelId)
    val params = if (deepSeek) DeepSeekParams(temperature = 0.0, additionalProperties = mapOf(
        "thinking" to buildJsonObject { put("type", "disabled") }
    )) else LLMParams()
    val board = BoardTools(firstCap330,catalogKey,maxParts,wish,invokeLocal)
    val tools = board.asTools()
    var apply = tools.single { it.descriptor.name == if(chatContext==null) "apply_and_simulate" else "simulate_design" }.descriptor
    val export = tools.single { it.descriptor.name == "route_and_export" }.descriptor
    val plan = tools.single { it.descriptor.name == "plan_design" }.descriptor
    val search = tools.single { it.descriptor.name == "search_parts" }.descriptor
    val calls = JSONArray()
    receipt.put("framework", "Koog 1.4.0").put("provider", provider).put("model", modelId)
        .put("wish", wish).put("firstCap330", firstCap330).put("calls", calls)
    val instruction = """Design a passive voltage divider with a shunt capacitor. Source 50 ohms, load 1 megohm.
        |Use the requested tools. At 5 V target 3.00 V +/- 5%; at zero target 0 V +/- 1 mV; cutoff 100 Hz +/- 10%.
        |Rupper connects input to output; Rlower and C connect output to ground. If DC passes, preserve both resistors.
        |For fixed resistors the cutoff is inversely proportional to C. Estimate Cnew = Cold * measuredHz / targetHz.
        |Use measured results to revise component values when the circuit fails. When it passes, export the exact revision.
    """.trimMargin() + if (firstCap330) " Test condition: the first design must use 330 nF. After measurement either capacitor is available." else ""
    val systemPrompt = if (chatContext == null) instruction else """
        |You design small circuits by selecting real library components and specifying their physical pin nets.
        |Maximum $maxParts physical parts including connectors. Catalog: resistors, capacitors, 3-pin headers, red LED, N-MOSFET.
        |For wishes expressed as DC voltage and frequency-point gain limits, select measurements. Copy the stated source, loads, nodes and bounds into the contract. Ask for missing essential numeric information via supported=false.
        |Encode only the bounds the user gave. For "at most" omit the min field; for "at least" omit the max field. Never add a placeholder ceiling or a zero floor to an AC magnitude specification.
        |In the tool parameter requiredPartsJson list explicitly requested hardware as [{kind,count,net?,value?}]. A rule with net counts ONLY that node. For one component per output write count=1 in each individual node rule. A rule without net counts the whole board. Values are SI. A red indicator means a real LED on that branch. Include explicitly requested headers. Do not lock freely chosen parts.
        |Size each independent branch using its own DC and AC requirements. A purely resistive branch has the same linear gain at DC and AC. Include the effect of bias on nonlinear devices and the source shared by all branches. Component searches provide the physical pin order.
        |For an output intended to sit at a lit LED's forward voltage, the forward-biased LED itself establishes that voltage. A series current-limiting resistor sets the bias current (Vin minus Vf)/R. Use its small-signal impedance at that bias for AC. A separate supply divider isn't required to establish Vf. The anode is positive relative to the cathode; look up their physical pins.
        |Planning determines whether we can MEASURE the request. For explicit supported metrics freeze the contract before choosing devices or predicting feasibility. A nonlinear device has a DC operating point and a small-signal AC gain around it. Different outputs may perform different functions; count each branch separately. Confirm electrical feasibility by searching and simulating the design.
        |In measurements mode choose your own topology, search appropriate component categories without numeric filters first, then submit all physical pins. Keep ideal sources and loads outside the PCB. Use the local readings to revise your design when necessary. The divider design guidance below applies only to rc.
        |For led or mosfet require a 5 V supply (net 'in'), ground '0', one header with all three pins connected.
        |For LED use R in series with LED and use the ONLINE tool's physical K/A order; header can expose LED anode as test point on its third pin.
        |For MOSFET use a real 1k resistor from in to drain; gate is net 'gpio' driven by 0/3.3V; source is grounded. Header exposes in,0,gpio. The off-state supply current and current injected into the GPIO must each be <=1 uA.
        |For a load switch with a status light use switch_led. Search mosfet, led, resistor and pinheader. Connect one 1k from in to drain as the load. Add another 1k in series with the LED from in to the same drain, with its cathode toward the drain. Both branches must switch off together.
        |For both active modes search all three kinds together: the active device, resistor and pinheader. Omit keyword to query qualified vendor MPNs online.
        |The following divider instructions apply only to circuitType=rc.
        |One 0..5 V source with 50 ohms in series; each designated output sees a separate 1 Mohm load to ground.
        |Freeze the user's requested DC output at 5V input (5% tolerance, zero at 0V) and optional low-pass cutoff (10%) for EACH output.
        |If an essential numeric target is missing, request clarification via supported=false. Never silently drop an output.
        |Net names are lowercase letters/digits/underscore. Match exactly across the targets, connectors and components.
        |Use sequential integer reference numbers for each kind: R1, R2, R3, R4, C1, C2, J1, J2. Letter suffixes are invalid.
        |Search the available categories before selecting. Work out component ratios and RC time constants from actual catalog values.
        |For separately specified outputs, design each branch from its own Thevenin equivalent at its output.
        |For a loaded passive divider G=Rb/(Ra+Rb), Rth=Ra parallel Rb approximately, C=1/(2*pi*Rth*fc).
        |Two branches can share the low-impedance input and ground. A shared high-impedance INTERNAL divider introduces coupling;
        |prefer independent dividers for separately specified gains and poles. Do not assume an ideal buffer exists.
        |Budget two resistors, one capacitor and one header per independent low-pass divider output. Count every header in the board budget.
        |Choose the nearest actually available R and C using these calculations before the first measurement.
        |Prefer tighter tolerance when the value matches. The corner measurements also must pass. At 80 Hz use the 330 nF +/-5% part when available.
        |Physical connector pins are distinct. For each three-pin branch header prefer input, ground, branch output in that order.
        |Use measured outputs to repair values or connectivity without changing acceptance targets. Export only the passing revision.
        |In follow-ups inherit previous targets, graph and explicit locks unless changed. r1Xmm is a displacement from the default.
        |If a request is infeasible with these models, give the specific reason in Chinese.
    """.trimMargin()
    receipt.put("systemPrompt", systemPrompt)
    MultiLLMPromptExecutor(client).use { executor ->
        val config = AIAgentConfig(prompt("rc-live", params) { system(systemPrompt) }, model, 10)
        val agent = AIAgent<String, String>(promptExecutor = executor, agentConfig = config,
            toolRegistry = ToolRegistry { tools(tools) }, strategy = functionalStrategy { input ->
                var expected = if (chatContext == null) apply else plan
                var searches = 0
                var planCorrection = false
                llm.writeSession { this.tools = listOf(expected) }
                var response = requestLLMForceOneTool(input, expected)
                while (true) {
                    val call = getToolCalls(response).single()
                    check(call.tool == expected.name) { "Unexpected tool: " + call.tool }
                    if (expected==search) check(++searches<=3) { "本轮三次器件检索已用完，仍未形成可仿真的设计" }
                    val entry = JSONObject().put("tool", call.tool).put("callId", call.id)
                        .put("arguments", JSONObject(call.args)).put("responseModel", response.metaInfo.modelId)
                        .put("tokens", response.metaInfo.totalTokensCount)
                    calls.put(entry)
                    // These reflected tool parameters carry structured JSON as Kotlin strings.
                    val field = when (call.tool) {
                        "plan_design" -> "outputsJson"
                        "search_parts" -> "queriesJson"
                        "simulate_design" -> "partsJson"
                        "simulate_branches" -> "branchesJson"
                        else -> null
                    }
                    val rawArgs=JSONObject(call.args)
                    val array=field?.let { rawArgs.optJSONArray(it) }
                    if (array!=null) rawArgs.put(field,array.toString())
                    rawArgs.optJSONArray("requiredPartsJson")?.let { rawArgs.put("requiredPartsJson",it.toString()) }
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
                    if (result.resultKind != ToolResultKind.Success && chatContext!=null && expected==apply && board.attempts in 1..2) {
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
                        if (expected==apply && board.usesMeasurements && !board.groupedOutputs) {
                            llm.writeSession { this.tools = emptyList() }
                            val proposal=sendToolResults(results)
                            receipt.put("candidateProposal",proposal.textContent("\n"))
                            llm.writeSession { this.tools = listOf(apply) }
                            response=requestLLMForceOneTool("Submit the whole proposed circuit. Include all locked physical items. Measured results decide acceptance.",apply)
                            continue
                        }
                        llm.writeSession { this.tools = listOf(expected) }
                        response = sendToolResultsForceOneTool(results, expected)
                        continue
                    }
                    if (chatContext != null) {
                        val passed = board.last.getBoolean("pass")
                        val hold = when {
                            !passed && board.lockedCap != 0 -> "所选器件未达到本轮指标，已保留指定电容。"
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
                    expected = if (board.last.getBoolean("pass")) export else apply
                    llm.writeSession { this.tools = listOf(expected) }
                    response = sendToolResultsForceOneTool(results, expected)
                }
                board.last.getString("revision")
            })
        return agent.run(if (chatContext == null) wish else "Past turns and designs:\n$chatContext\nCurrent request:\n$wish")
    }
}
