package com.claudecode.mobile.agent

import com.claudecode.mobile.data.ApiKind
import com.claudecode.mobile.data.ProviderConfig
import okhttp3.Call
import okhttp3.OkHttpClient
import java.io.IOException
import java.util.concurrent.TimeUnit

class ChatApiException(
    message: String,
    val httpCode: Int? = null,
    val retryAfterSeconds: Long? = null
) : Exception(message)

/**
 * Talks to every supported provider (Anthropic, Gemini, OpenAI-compatible and custom endpoints).
 * Blocking: call from a background thread.
 */
class ChatClient {

    private val http = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(300, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .callTimeout(360, TimeUnit.SECONDS)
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

    /** Sends one small chat request to check the endpoint/key/model. Returns the short reply. */
    fun testConnection(config: ProviderConfig): String {
        if (config.baseUrl.isBlank()) throw ChatApiException("Pehle endpoint URL daalo.")
        if (config.apiKey.isBlank()) throw ChatApiException("Pehle API key daalo.")
        if (config.model.isBlank()) throw ChatApiException("Pehle model daalo.")
        val result = stream(
            config = config,
            system = "Connection test. Reply with OK only.",
            history = listOf(ChatMessage("user", listOf(Block.Text("ping")))),
            tools = emptyList(),
            onTextDelta = {},
            onThinkingDelta = {}
        )
        val reply = result.text.trim()
        return "Connection theek hai. Model ne jawab diya: " + reply.take(80).ifBlank { "(khali)" }
    }

    /** Retries 429/5xx up to 2 times (1s, 3s or Retry-After), only before any text reached the UI. */
    fun stream(
        config: ProviderConfig,
        system: String,
        history: List<ChatMessage>,
        tools: List<ToolSpec>,
        onTextDelta: (String) -> Unit,
        onThinkingDelta: (String) -> Unit
    ): ChatResult {
        val onCall: (Call) -> Unit = { activeCall = it }
        var attempt = 0
        while (true) {
            var emitted = false
            val safeText: (String) -> Unit = { emitted = true; onTextDelta(it) }
            val safeThinking: (String) -> Unit = { emitted = true; onThinkingDelta(it) }
            try {
                return when (config.kind) {
                    ApiKind.ANTHROPIC -> AnthropicApi.stream(http, config, system, history, tools, onCall, safeText, safeThinking)
                    ApiKind.OPENAI -> OpenAiApi.stream(http, config, system, history, tools, onCall, safeText, safeThinking)
                    ApiKind.GEMINI -> GeminiApi.stream(http, config, system, history, tools, onCall, safeText, safeThinking)
                }
            } catch (e: ChatApiException) {
                val code = e.httpCode
                val retryable = code == 429 || (code != null && code in 500..599)
                if (!retryable || emitted || attempt >= RETRY_DELAYS_MS.size) throw e
                val waitMs = e.retryAfterSeconds?.let { seconds ->
                    if (seconds > 0) minOf(seconds, 30L) * 1000L else null
                } ?: RETRY_DELAYS_MS[attempt]
                attempt++
                try {
                    Thread.sleep(waitMs)
                } catch (ie: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw ChatApiException("Request cancel ho gayi.")
                }
            } finally {
                activeCall = null
            }
        }
    }

    companion object {
        private val RETRY_DELAYS_MS = longArrayOf(1000L, 3000L)
    }
}
