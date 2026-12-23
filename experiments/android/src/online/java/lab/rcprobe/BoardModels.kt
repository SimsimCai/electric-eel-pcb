package lab.rcprobe

import ai.koog.http.client.ktor.KtorKoogHttpClient
import ai.koog.prompt.executor.clients.openai.OpenAIChatParams
import ai.koog.prompt.executor.clients.openai.OpenAIClientSettings
import ai.koog.prompt.executor.clients.openai.OpenAILLMClient
import ai.koog.prompt.executor.clients.openai.base.models.OpenAIMessage
import ai.koog.prompt.executor.clients.openai.base.models.OpenAITool
import ai.koog.prompt.executor.clients.openai.base.models.OpenAIToolChoice
import ai.koog.prompt.llm.LLModel
import ai.koog.prompt.params.LLMParams
import kotlinx.serialization.json.JsonPrimitive

internal val boardModels = mapOf(
    "deepseek" to ("DeepSeek" to "deepseek-flash"),
    "bailian" to ("阿里百炼 · 北京" to "qwen3.7-plus"),
    "ark-plan" to ("火山方舟 Agent Plan" to "ark-code-latest"),
    "openai" to ("OpenAI" to "gpt-6-luna"),
    "anthropic" to ("Claude" to "claude-sonnet-5-6")
)

private fun chatSettings(provider: String) = when (provider) {
    "bailian" -> OpenAIClientSettings(baseUrl = "https://dashscope.aliyuncs.com",
        chatCompletionsPath = "compatible-mode/v1/chat/completions")
    "ark-plan" -> OpenAIClientSettings(baseUrl = "https://ark.cn-beijing.volces.com",
        chatCompletionsPath = "api/plan/v3/chat/completions")
    "openai" -> OpenAIClientSettings()
    "anthropic" -> OpenAIClientSettings(baseUrl = "https://api.anthropic.com")
    else -> error("不支持的兼容接口：$provider")
}

internal fun chatEndpoint(provider: String) = with(chatSettings(provider)) { "$baseUrl/$chatCompletionsPath" }

internal class BoardChatClient(
    private val provider: String, key: String, transport: KtorKoogHttpClient.Factory
) : OpenAILLMClient(key, chatSettings(provider), httpClientFactory = transport) {
    override fun serializeProviderChatRequest(
        messages: List<OpenAIMessage>, model: LLModel, tools: List<OpenAITool>?,
        toolChoice: OpenAIToolChoice?, params: LLMParams, stream: Boolean
    ): String {
        val hasTool = !tools.isNullOrEmpty()
        // Sonnet 5.6 rejects forced function names. Only the expected function is exposed.
        val choice = when {
            !hasTool -> null
            provider == "anthropic" || provider == "ark-plan" -> OpenAIToolChoice.Auto
            else -> toolChoice
        }
        val options = when {
            provider == "bailian" -> mapOf("enable_thinking" to JsonPrimitive(false))
            // Chat Completions requires "none" on tool turns. The separate design proposal has no tools.
            provider == "openai" && model.id.startsWith("gpt-6-luna") ->
                mapOf("reasoning_effort" to JsonPrimitive(if (hasTool) "none" else "medium"))
            else -> emptyMap()
        }
        val chat = OpenAIChatParams(parallelToolCalls = if (hasTool) false else null, additionalProperties = options)
        return super.serializeProviderChatRequest(messages, model, tools, choice, chat, stream)
    }
}
