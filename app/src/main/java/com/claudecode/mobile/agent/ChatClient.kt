package com.claudecode.mobile.agent

import com.claudecode.mobile.data.ApiKind
import com.claudecode.mobile.data.ProviderConfig
import okhttp3.Call
import okhttp3.OkHttpClient
import java.io.IOException
import java.util.concurrent.TimeUnit

class ChatApiException(message: String, val httpCode: Int? = null) : Exception(message)

/**
 * Talks to every supported provider (Anthropic, Gemini, OpenAI-compatible and custom endpoints).
 * Blocking: call from a background thread.
 */
class ChatClient {

    private val http = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(300, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var activeCall: Call? = null

    fun cancel() {
        activeCall?.cancel()
    }

    fun fetchModels(config: ProviderConfig): List<ModelInfo> {
        if (config.baseUrl.isBlank()) throw ChatApiException("Pehle endpoint URL daalo.")
        if (config.apiKey.isBlank()) throw ChatApiException("Pehle API key daalo.")
        return try {
            when (config.kind) {
                ApiKind.ANTHROPIC -> AnthropicApi.listModels(http, config)
                ApiKind.OPENAI -> OpenAiApi.listModels(http, config)
                ApiKind.GEMINI -> GeminiApi.listModels(http, config)
            }
        } catch (e: ChatApiException) {
            throw e
        } catch (e: IOException) {
            throw ChatApiException("Internet se connect nahi ho paya. Network check karke phir try karo.")
        }
    }

    fun stream(
        config: ProviderConfig,
        system: String,
        history: List<ChatMessage>,
        tools: List<ToolSpec>,
        onTextDelta: (String) -> Unit,
        onThinkingDelta: (String) -> Unit
    ): ChatResult {
        val onCall: (Call) -> Unit = { activeCall = it }
        try {
            return when (config.kind) {
                ApiKind.ANTHROPIC -> AnthropicApi.stream(http, config, system, history, tools, onCall, onTextDelta, onThinkingDelta)
                ApiKind.OPENAI -> OpenAiApi.stream(http, config, system, history, tools, onCall, onTextDelta, onThinkingDelta)
                ApiKind.GEMINI -> GeminiApi.stream(http, config, system, history, tools, onCall, onTextDelta, onThinkingDelta)
            }
        } finally {
            activeCall = null
        }
    }
}
