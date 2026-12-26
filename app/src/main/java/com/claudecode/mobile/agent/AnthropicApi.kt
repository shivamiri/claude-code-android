package com.claudecode.mobile.agent

import com.claudecode.mobile.agent.ChatHttp.JSON_MEDIA_TYPE
import com.claudecode.mobile.agent.ChatHttp.jsonBody
import com.claudecode.mobile.agent.ChatHttp.str
import com.claudecode.mobile.agent.ChatHttp.urlChecked
import com.claudecode.mobile.data.ProviderConfig
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

/** Anthropic Messages API (native): x-api-key header, /v1/messages with SSE. */
internal object AnthropicApi {
    private const val VERSION = "2026-10-21"
    private const val MAX_TOKENS = 16_000
    private const val TRUNCATED_NOTE = "\n\n⚠️ Reply token limit par kat gaya. \"continue\" likho to aage badhega."

    fun listModels(http: OkHttpClient, config: ProviderConfig): List<ModelInfo> {
        val out = ArrayList<ModelInfo>()
        var after: String? = null
        var pages = 0
        while (pages++ < 10) {
            val url = buildString {
                append(config.baseUrl).append("/v1/models?limit=1000")
                if (after != null) append("&after_id=").append(URLEncoder.encode(after, "UTF-8"))
            }
            val request = Request.Builder()
                .urlChecked(url)
                .header("x-api-key", config.apiKey)
                .header("anthropic-version", VERSION)
                .get()
                .build()
            val json = ChatHttp.call(http, request).jsonBody()
            val data = json.optJSONArray("data") ?: break
            for (i in 0 until data.length()) {
                val item = data.optJSONObject(i) ?: continue
                val id = item.str("id")
                if (id.isBlank()) continue
                out.add(ModelInfo(id, item.str("display_name").ifBlank { id }))
            }
            after = json.str("last_id").ifBlank { null }
            if (!json.optBoolean("has_more", false) || after == null) break
        }
        return out.distinctBy { it.id }
    }

    fun stream(
        http: OkHttpClient,
        config: ProviderConfig,
        system: String,
        history: List<ChatMessage>,
        tools: List<ToolSpec>,
        onCall: (Call) -> Unit,
        onTextDelta: (String) -> Unit,
        onThinkingDelta: (String) -> Unit
    ): ChatResult {
        val toolArray = JSONArray()
        for (t in tools) {
            toolArray.put(
                JSONObject()
                    .put("name", t.name)
                    .put("description", t.description)
                    .put("input_schema", t.inputSchema)
            )
        }
        val body = JSONObject().apply {
            put("model", config.model)
            put("max_tokens", MAX_TOKENS)
            put("stream", true)
            put("system", system)
            put("tools", toolArray)
            put("messages", toMessages(history))
        }
        val request = Request.Builder()
            .urlChecked(config.baseUrl + "/v1/messages")
            .header("x-api-key", config.apiKey)
            .header("anthropic-version", VERSION)
            .header("content-type", "application/json")
            .post(body.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()
        val call = http.newCall(request)
        onCall(call)
        call.execute().use { response ->
            if (!response.isSuccessful) {
                val errorBody = try {
                    response.body?.string().orEmpty()
                } catch (e: Exception) {
                    ""
                }
                val retryAfter = response.header("Retry-After")?.trim()?.toLongOrNull()
                throw ChatApiException(ChatHttp.friendlyError(response.code, errorBody), response.code, retryAfter)
            }
            val responseBody = response.body ?: throw ChatApiException("Server se koi jawab nahi aaya.")
            val builders = sortedMapOf<Int, BlockBuilder>()
            val allText = StringBuilder()
            var stopReason: String? = null

            ChatHttp.readSse(responseBody) { json ->
                when (json.str("type")) {
                    "content_block_start" -> {
                        val index = json.optInt("index")
                        val cb = json.optJSONObject("content_block") ?: return@readSse
                        val b = BlockBuilder(cb.str("type"), cb.str("id"), cb.str("name"), cb)
                        val initialText = cb.str("text")
                        if (initialText.isNotEmpty()) {
                            b.text.append(initialText)
                            allText.append(initialText)
                            onTextDelta(initialText)
                        }
                        val initialThinking = cb.str("thinking")
                        if (initialThinking.isNotEmpty()) {
                            b.thinking.append(initialThinking)
                            onThinkingDelta(initialThinking)
                        }
                        val sig = cb.str("signature")
                        if (sig.isNotEmpty()) b.signature.append(sig)
                        builders[index] = b
                    }
                    "content_block_delta" -> {
                        val index = json.optInt("index")
                        val b = builders[index] ?: return@readSse
                        val delta = json.optJSONObject("delta") ?: return@readSse
                        when (delta.str("type")) {
                            "text_delta" -> {
                                val t = delta.str("text")
                                if (t.isNotEmpty()) {
                                    b.text.append(t)
                                    allText.append(t)
                                    onTextDelta(t)
                                }
                            }
                            "input_json_delta" -> b.json.append(delta.str("partial_json"))
                            "thinking_delta" -> {
                                val t = delta.str("thinking")
                                if (t.isNotEmpty()) {
                                    b.thinking.append(t)
                                    onThinkingDelta(t)
                                }
                            }
                            "signature_delta" -> b.signature.append(delta.str("signature"))
                        }
                    }
                    "message_delta" -> {
                        val reason = json.optJSONObject("delta")?.str("stop_reason").orEmpty()
                        if (reason.isNotEmpty()) stopReason = reason
                    }
                    "error" -> {
                        val msg = json.optJSONObject("error")?.str("message").orEmpty()
                        throw ChatApiException(msg.ifBlank { "API se error aaya." })
                    }
                }
            }

            val blocks = ArrayList<Block>()
            for (b in builders.values) {
                when (b.type) {
                    "text" -> if (b.text.isNotEmpty()) blocks.add(Block.Text(b.text.toString()))
                    "tool_use" -> blocks.add(Block.ToolUse(b.id, b.name, b.inputJson()))
                    "thinking" -> if (b.thinking.isNotEmpty() || b.signature.isNotEmpty()) {
                        blocks.add(Block.Thinking(b.thinking.toString(), b.signature.toString()))
                    }
                    "redacted_thinking" -> blocks.add(Block.RedactedThinking(b.initial.str("data")))
                }
            }
            if (stopReason == "max_tokens") {
                blocks.add(Block.Text(TRUNCATED_NOTE))
                allText.append(TRUNCATED_NOTE)
            }
            if (blocks.isEmpty() && stopReason == null) {
                throw ChatApiException("Jawab khali aaya. Phir se try karo.")
            }
            return ChatResult(blocks, allText.toString())
        }
    }

    private fun toMessages(history: List<ChatMessage>): JSONArray {
        val arr = JSONArray()
        for (msg in history) {
            val content = JSONArray()
            for (b in msg.blocks) {
                when (b) {
                    is Block.Text -> if (b.text.isNotEmpty()) {
                        content.put(JSONObject().put("type", "text").put("text", b.text))
                    }
                    is Block.Thinking -> content.put(
                        JSONObject().put("type", "thinking").put("thinking", b.text).put("signature", b.signature)
                    )
                    is Block.RedactedThinking -> content.put(
                        JSONObject().put("type", "redacted_thinking").put("data", b.data)
                    )
                    is Block.ToolUse -> content.put(
                        JSONObject().put("type", "tool_use").put("id", b.id).put("name", b.name).put("input", b.input)
                    )
                    is Block.ToolResult -> content.put(
                        JSONObject()
                            .put("type", "tool_result")
                            .put("tool_use_id", b.id)
                            .put("content", b.content)
                            .put("is_error", b.isError)
                    )
                }
            }
            if (content.length() == 0) continue
            arr.put(JSONObject().put("role", msg.role).put("content", content))
        }
        return arr
    }

    private class BlockBuilder(
        val type: String,
        val id: String,
        val name: String,
        val initial: JSONObject
    ) {
        val text = StringBuilder()
        val json = StringBuilder()
        val thinking = StringBuilder()
        val signature = StringBuilder()

        fun inputJson(): JSONObject = when {
            json.isNotBlank() -> try {
                JSONObject(json.toString())
            } catch (e: Exception) {
                JSONObject().put("__parse_error", json.toString())
            }
            else -> initial.optJSONObject("input") ?: JSONObject()
        }
    }
}
