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

/**
 * OpenAI-compatible Chat Completions API. Used by Grok, OpenRouter, DeepSeek, Groq,
 * Mistral, OpenAI and most custom endpoints.
 */
internal object OpenAiApi {

    fun listModels(http: OkHttpClient, config: ProviderConfig): List<ModelInfo> {
        val list = try {
            fetchModelList(http, config, config.baseUrl)
        } catch (e: ChatApiException) {
            // Some providers serve /models at the host root, not under /v1 (e.g. DeepSeek).
            if (e.httpCode == 404 && config.baseUrl.endsWith("/v1")) {
                fetchModelList(http, config, config.baseUrl.removeSuffix("/v1"))
            } else {
                throw e
            }
        }
        return list.distinctBy { it.id }.sortedBy { it.id.lowercase() }
    }

    private fun fetchModelList(http: OkHttpClient, config: ProviderConfig, base: String): List<ModelInfo> {
        val request = Request.Builder()
            .urlChecked(base + "/models")
            .header("Authorization", "Bearer ${config.apiKey}")
            .get()
            .build()
        val json = ChatHttp.call(http, request).jsonBody()
        val array = json.optJSONArray("data") ?: json.optJSONArray("models")
        val out = ArrayList<ModelInfo>()
        if (array != null) {
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                val id = item.str("id").ifBlank { item.str("name") }
                if (id.isBlank()) continue
                val name = item.str("name")
                out.add(ModelInfo(id, if (name.isNotBlank() && name != id) name else id))
            }
        }
        if (out.isEmpty()) {
            throw ChatApiException("Is endpoint se koi model nahi mila. Model ID haath se likh sakte ho.")
        }
        return out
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
        val messages = JSONArray()
        if (system.isNotBlank()) {
            messages.put(JSONObject().put("role", "system").put("content", system))
        }
        for (msg in history) {
            if (msg.role == "assistant") {
                val text = msg.blocks.filterIsInstance<Block.Text>().joinToString("") { it.text }
                val toolUses = msg.blocks.filterIsInstance<Block.ToolUse>()
                if (text.isEmpty() && toolUses.isEmpty()) continue
                val o = JSONObject().put("role", "assistant")
                o.put("content", if (text.isNotEmpty()) text else JSONObject.NULL)
                if (toolUses.isNotEmpty()) {
                    val calls = JSONArray()
                    for (tu in toolUses) {
                        calls.put(
                            JSONObject()
                                .put("id", tu.id)
                                .put("type", "function")
                                .put(
                                    "function",
                                    JSONObject().put("name", tu.name).put("arguments", tu.input.toString())
                                )
                        )
                    }
                    o.put("tool_calls", calls)
                }
                messages.put(o)
            } else {
                val results = msg.blocks.filterIsInstance<Block.ToolResult>()
                val text = msg.blocks.filterIsInstance<Block.Text>().joinToString("") { it.text }
                for (r in results) {
                    messages.put(
                        JSONObject()
                            .put("role", "tool")
                            .put("tool_call_id", r.id)
                            .put("content", r.content)
                    )
                }
                if (text.isNotEmpty() || results.isEmpty()) {
                    messages.put(JSONObject().put("role", "user").put("content", text))
                }
            }
        }
        val body = JSONObject().apply {
            put("model", config.model)
            put("stream", true)
            put("messages", messages)
            if (tools.isNotEmpty()) {
                val toolArray = JSONArray()
                for (t in tools) {
                    toolArray.put(
                        JSONObject()
                            .put("type", "function")
                            .put(
                                "function",
                                JSONObject()
                                    .put("name", t.name)
                                    .put("description", t.description)
                                    .put("parameters", t.inputSchema)
                            )
                    )
                }
                put("tools", toolArray)
                put("tool_choice", "auto")
            }
        }
        val request = Request.Builder()
            .urlChecked(config.baseUrl + "/chat/completions")
            .header("Authorization", "Bearer ${config.apiKey}")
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
            val text = StringBuilder()
            val calls = sortedMapOf<Int, ToolCallBuilder>()
            var finishReason: String? = null

            ChatHttp.readSse(responseBody) { json ->
                val err = json.opt("error")
                if (err != null && err != JSONObject.NULL) {
                    val msg = when (err) {
                        is JSONObject -> err.str("message")
                        is String -> err
                        else -> ""
                    }
                    if (msg.isNotBlank()) throw ChatApiException(msg)
                }
                val choices = json.optJSONArray("choices") ?: return@readSse
                if (choices.length() == 0) return@readSse
                val choice = choices.optJSONObject(0) ?: return@readSse
                choice.str("finish_reason").takeIf { it.isNotEmpty() }?.let { finishReason = it }
                val delta = choice.optJSONObject("delta") ?: choice.optJSONObject("message") ?: return@readSse
                val content = delta.str("content")
                if (content.isNotEmpty()) {
                    text.append(content)
                    onTextDelta(content)
                }
                val reasoning = delta.str("reasoning").ifEmpty { delta.str("reasoning_content") }
                if (reasoning.isNotEmpty()) onThinkingDelta(reasoning)
                val toolCalls = delta.optJSONArray("tool_calls")
                if (toolCalls != null) {
                    for (i in 0 until toolCalls.length()) {
                        val tc = toolCalls.optJSONObject(i) ?: continue
                        val index = tc.optInt("index", i)
                        val b = calls.getOrPut(index) { ToolCallBuilder() }
                        val id = tc.str("id")
                        if (id.isNotEmpty()) b.id = id
                        val fn = tc.optJSONObject("function")
                        if (fn != null) {
                            val name = fn.str("name")
                            if (name.isNotEmpty()) b.name.append(name)
                            val args = fn.str("arguments")
                            if (args.isNotEmpty()) b.args.append(args)
                        }
                    }
                }
            }

            val blocks = ArrayList<Block>()
            if (text.isNotEmpty()) blocks.add(Block.Text(text.toString()))
            for (b in calls.values) {
                if (b.name.isBlank()) continue
                blocks.add(
                    Block.ToolUse(
                        id = b.id.ifBlank { "call_${blocks.size}" },
                        name = b.name.toString(),
                        input = parseArgs(b.args.toString())
                    )
                )
            }
            if (finishReason == "length" && blocks.isNotEmpty()) {
                val note = "\n\n⚠️ Reply token limit par kat gaya. \"continue\" likho to aage badhega."
                blocks.add(Block.Text(note))
                text.append(note)
            }
            if (blocks.isEmpty()) {
                if (finishReason == "length") {
                    throw ChatApiException("Model ne token limit mein jawab poora nahi kiya. Chhota sawal try karo.")
                }
                throw ChatApiException("Jawab khali aaya. Phir se try karo.")
            }
            return ChatResult(blocks, text.toString())
        }
    }

    private fun parseArgs(raw: String): JSONObject {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return JSONObject()
        return try {
            JSONObject(trimmed)
        } catch (e: Exception) {
            JSONObject().put("__parse_error", trimmed)
        }
    }

    private class ToolCallBuilder {
        var id: String = ""
        val name = StringBuilder()
        val args = StringBuilder()
    }
}
