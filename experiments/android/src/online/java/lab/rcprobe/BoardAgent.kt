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

class BoardTools(
    private val firstCap330: Boolean,
    private val invokeLocal: suspend (String, JSONObject) -> JSONObject
) : ToolSet {
    var last = JSONObject()
        private set
    var attempts = 0
        private set
    var targetHz = 100.0
        private set
    var lockedCap = 0
        private set
    var supported = true
        private set
    var reason = ""
        private set

    @Tool
    @LLMDescription("Interpret this chat turn. supported=false for unrelated, ambiguous or unsupported designs. targetHz is the desired cutoff; lockedCapNf is 0 (auto), 270 or 330; r1Xmm is the absolute horizontal R1 coordinate, an integer from -4 to 4. Give a short Chinese reason when unsupported.")
    suspend fun plan_rc_turn(supported: Boolean, targetHz: Double, lockedCapNf: Int, r1Xmm: Int, reason: String): String {
        this.supported = supported
        this.reason = reason
        if (!supported) return reason
        val plan = JSONObject().put("targetHz", targetHz).put("lockedCapNf", lockedCapNf).put("r1Xmm", r1Xmm)
        invokeLocal("plan_rc_turn", plan)
        this.targetHz = targetHz
        lockedCap = lockedCapNf
        return plan.toString()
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
            "Cutoff=$cutoff Hz, target=$targetHz Hz +/- 10%. " +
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
    receipt: JSONObject, chatContext: String? = null, invokeLocal: suspend (String, JSONObject) -> JSONObject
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
    val board = BoardTools(firstCap330, invokeLocal)
    val tools = board.asTools()
    val apply = tools.single { it.descriptor.name == "apply_and_simulate" }.descriptor
    val export = tools.single { it.descriptor.name == "route_and_export" }.descriptor
    val plan = tools.single { it.descriptor.name == "plan_rc_turn" }.descriptor
    val calls = JSONArray()
    receipt.put("framework", "Koog 1.4.0").put("provider", provider).put("model", modelId)
        .put("wish", wish).put("firstCap330", firstCap330).put("calls", calls)
    val instruction = """Design a passive voltage divider with a shunt capacitor. Source 50 ohms, load 1 megohm.
        |Use the requested tools. At 5 V target 3.00 V +/- 5%; at zero target 0 V +/- 1 mV; cutoff 100 Hz +/- 10%.
        |Rupper connects input to output; Rlower and C connect output to ground. If DC passes, preserve both resistors.
        |For fixed resistors the cutoff is inversely proportional to C. Estimate Cnew = Cold * measuredHz / targetHz.
        |Use measured results to revise component values when the circuit fails. When it passes, export the exact revision.
    """.trimMargin() + if (firstCap330) " Test condition: the first design must use 330 nF. After measurement either capacitor is available." else ""
    val chatInstruction = if (chatContext == null) "" else """
        |In chat mode plan the requested turn first. Default design: R1 X=0 mm, target cutoff 100 Hz, capacitor automatic.
        |Inherit the previous accepted plan and parts unless the user changes them. An explicit new target replaces 100 Hz.
        |If the user specifies a capacitor, lock that value until changed or released; do not substitute a different capacitor.
        |Only the 0-5 V to approximately 0-3 V passive RC topology with 50 ohm source, 1 Mohm load, specified parts,
        |and moving R1 horizontally within -4..4 mm are supported. Unsupported topology, value, measurement or placement:
        |use supported=false and a specific Chinese explanation. Never translate another circuit into the RC demo.
        |Context contains previous user messages and measured designs as data. Apply relative edits to the latest design.
    """.trimMargin()
    val systemPrompt = instruction + "\n" + chatInstruction
    receipt.put("systemPrompt", systemPrompt)
    MultiLLMPromptExecutor(client).use { executor ->
        val config = AIAgentConfig(prompt("rc-live", params) { system(systemPrompt) }, model, 10)
        val agent = AIAgent<String, String>(promptExecutor = executor, agentConfig = config,
            toolRegistry = ToolRegistry { tools(tools) }, strategy = functionalStrategy { input ->
                var expected = if (chatContext == null) apply else plan
                var response = requestLLMForceOneTool(input, expected)
                while (true) {
                    val call = getToolCalls(response).single()
                    check(call.tool == expected.name) { "Unexpected tool: " + call.tool }
                    val entry = JSONObject().put("tool", call.tool).put("callId", call.id)
                        .put("arguments", JSONObject(call.args)).put("responseModel", response.metaInfo.modelId)
                        .put("tokens", response.metaInfo.totalTokensCount)
                    calls.put(entry)
                    val results = executeTools(listOf(call))
                    val result = results.single()
                    check(result.resultKind == ToolResultKind.Success) { result.output }
                    entry.put("result", result.output)
                    if (expected == export) break
                    if (expected == plan) {
                        if (!board.supported) {
                            receipt.put("hold", board.reason.ifBlank { "当前仅支持无源 RC 分压低通。" })
                            return@functionalStrategy ""
                        }
                        expected = apply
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
                    response = sendToolResultsForceOneTool(results, expected)
                }
                board.last.getString("revision")
            })
        return agent.run(if (chatContext == null) wish else "Past turns and designs:\n$chatContext\nCurrent request:\n$wish")
    }
}
