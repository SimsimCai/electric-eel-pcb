import ai.koog.http.client.ktor.KtorKoogHttpClient
import ai.koog.prompt.executor.clients.openai.OpenAIModels
import ai.koog.prompt.executor.clients.openai.base.models.OpenAITool
import ai.koog.prompt.executor.clients.openai.base.models.OpenAIToolFunction
import ai.koog.prompt.params.LLMParams
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import lab.rcprobe.BoardChatClient
import lab.rcprobe.boardModels
import lab.rcprobe.chatEndpoint
import org.json.JSONObject

/** Offline request serialization only. No user key, network call or plan quota. */
fun main() {
    val provider = "ark-plan"
    val name = boardModels.getValue(provider).second
    check(name == "ark-code-latest")
    check(chatEndpoint(provider) == "https://ark.cn-beijing.volces.com/api/plan/v3/chat/completions")
    HttpClient(OkHttp).use { http ->
        val client = BoardChatClient(provider,"offline-test-only",KtorKoogHttpClient.Factory(http))
        val method = client.javaClass.declaredMethods.single { it.name == "serializeProviderChatRequest" }
        method.isAccessible = true
        val model = OpenAIModels.Chat.GPT4o.copy(id = name)
        for (step in listOf("search_parts","simulate_design","revise_design","route_and_export",null)) {
            val tools = step?.let {
                listOf(OpenAITool(OpenAIToolFunction(it,"Probe",buildJsonObject { put("type","object") },null)))
            }
            val raw = method.invoke(client,emptyList<Any>(),model,tools,null,LLMParams(),false) as String
            val body = JSONObject(raw)
            check(body.getString("model") == name && "offline-test-only" !in raw)
            if (step != null) {
                check(body.getString("tool_choice") == "auto" && !body.getBoolean("parallel_tool_calls"))
                check(body.getJSONArray("tools").getJSONObject(0).getJSONObject("function").getString("name") == step)
            } else check(body.isNull("tool_choice") && body.isNull("tools"))
        }
    }
    println("PASS Agent Plan endpoint and five request bodies (offline)")
}
