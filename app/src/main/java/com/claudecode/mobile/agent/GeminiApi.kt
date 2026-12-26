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

/** Google Gemini API (generativelanguage.googleapis.com), x-goog-api-key header, SSE streaming. */
internal object GeminiApi {
    private const val MAX_TOKENS = 16_000

    fun listModels(http: OkHttpClient, config: ProviderConfig): List<ModelInfo> {
        val out = ArrayList<ModelInfo>()
        var pageToken: String? = null
        var pages = 0
        while (pages++ < 10) {
            val url = buildString {
                append(config.baseUrl).append("/v1beta/models?pageSize=1000")
                if (pageToken != null) append("&pageToken=").append(URLEncoder.encode(pageToken, "UTF-8"))
            }
            val request = Request.Builder()
                .urlChecked(url)
                .header("x-goog-api-key", config.apiKey)
                .get()
                .build()
            val json = ChatHttp.call(http, request).jsonBody()
            val models = json.optJSONArray("models") ?: break
            for (i in 0 until models.length()) {
                val item = models.optJSONObject(i) ?: continue
                val methods = item.optJSONArray("supportedGenerationMethods")
                if (methods != null && !contains(methods, "generateContent")) continue
                val id = item.str("name").removePrefix("models/")
                if (id.isBlank()) continue
                val lower = id.lowercase()
                if (listOf("embedding", "aqa", "imagen", "veo", "lyria", "-tts", "native-audio").any { lower.contains(it) }) continue
                out.add(ModelInfo(id, item.str("displayName").ifBlank { id }))
            }
            pageToken = json.str("nextPageToken").ifBlank { null }
            if (pageToken == null) break
        }
        if (out.isEmpty()) {
            throw ChatApiException("Is key se koi Gemini model nahi mila. Model ID haath se likh sakte ho.")
        }
        return out.distinctBy { it.id }
    }

    private fun contains(arr: JSONArray, value: String): Boolean {
        for (i in 0 until arr.length()) {
            if (arr.optString(i) == value) return true
        }
        return false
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
        val contents = JSONArray()
        for (msg in history) {
            val parts = JSONArray()
            if (msg.role == "assistant") {
                for (b in msg.blocks) {
                    when (b) {
                        is Block.Text -> if (b.text.isNotEmpty()) {
                            val part = JSONObject().put("text", b.text)
                            if (b.signature.isNotEmpty()) part.put("thoughtSignature", b.signature)
                            parts.put(part)
                        }
                        is Block.ToolUse -> {
                            val part = JSONObject().put(
                                "functionCall",
                                JSONObject().put("name", b.name).put("args", b.input)
                            )
                            if (b.signature.isNotEmpty()) part.put("thoughtSignature", b.signature)
                            parts.put(part)
                        }
                        else -> Unit
                    }
                }
                if (parts.length() > 0) contents.put(JSONObject().put("role", "model").put("parts", parts))
            } else {
                for (b in msg.blocks) {
                    when (b) {
                        is Block.Text -> if (b.text.isNotEmpty()) {
                            val part = JSONObject().put("text", b.text)
                            if (b.signature.isNotEmpty()) part.put("thoughtSignature", b.signature)
                            parts.put(part)
                        }
                        is Block.ToolResult -> {
                            val response = JSONObject()
                            if (b.isError) response.put("error", b.content) else response.put("result", b.content)
                            val fr = JSONObject()
                                .put("name", b.name.ifBlank { "tool" })
                                .put("response", response)
                            if (b.nativeId.isNotBlank()) fr.put("id", b.nativeId)
                            parts.put(JSONObject().put("functionResponse", fr))
                        }
                        else -> Unit
                    }
                }
                if (parts.length() > 0) contents.put(JSONObject().put("role", "user").put("parts", parts))
            }
        }
        val body = JSONObject().apply {
            put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system))))
            put("contents", contents)
            if (tools.isNotEmpty()) {
                val decls = JSONArray()
                for (t in tools) {
                    decls.put(
                        JSONObject()
                            .put("name", t.name)
                            .put("description", t.description)
                            .put("parameters", sanitizeSchema(t.inputSchema))
                    )
                }
                put("tools", JSONArray().put(JSONObject().put("functionDeclarations", decls)))
            }
            put("generationConfig", JSONObject().put("maxOutputTokens", MAX_TOKENS))
        }
        val modelPath = URLEncoder.encode(config.model.removePrefix("models/"), "UTF-8")
        val url = config.baseUrl + "/v1beta/models/" + modelPath + ":streamGenerateContent?alt=sse"
        val request = Request.Builder()
            .urlChecked(url)
            .header("x-goog-api-key", config.apiKey)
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
            var textSignature = ""
            val toolUses = ArrayList<Block.ToolUse>()
            var callCounter = 0
            var finishReason: String? = null

            ChatHttp.readSse(responseBody) { json ->
                val err = json.optJSONObject("error")
                if (err != null) {
                    val msg = err.str("message")
                    throw ChatApiException(msg.ifBlank { "API se error aaya." })
                }
                val blockReason = json.optJSONObject("promptFeedback")?.str("blockReason").orEmpty()
                if (blockReason.isNotEmpty()) {
                    throw ChatApiException("Gemini ne request block kar di ($blockReason).")
                }
                val candidates = json.optJSONArray("candidates") ?: return@readSse
                val cand = candidates.optJSONObject(0) ?: return@readSse
                cand.str("finishReason").takeIf { it.isNotEmpty() }?.let { finishReason = it }
                val parts = cand.optJSONObject("content")?.optJSONArray("parts") ?: return@readSse
                for (i in 0 until parts.length()) {
                    val part = parts.optJSONObject(i) ?: continue
                    val sig = part.str("thoughtSignature")
                    if (part.optBoolean("thought", false)) {
                        val t = part.str("text")
                        if (t.isNotEmpty()) onThinkingDelta(t)
                        continue
                    }
                    val fc = part.optJSONObject("functionCall")
                    if (fc != null) {
                        val name = fc.str("name")
                        if (name.isNotBlank()) {
                            val nativeId = fc.str("id")
                            val id = nativeId.ifBlank { "gemini_call_${++callCounter}" }
                            toolUses.add(
                                Block.ToolUse(
                                    id = id,
                                    name = name,
                                    input = fc.optJSONObject("args") ?: JSONObject(),
                                    signature = sig,
                                    nativeId = nativeId
                                )
                            )
                        }
                        continue
                    }
                    val t = part.str("text")
                    if (t.isNotEmpty()) {
                        if (textSignature.isEmpty() && sig.isNotEmpty()) textSignature = sig
                        text.append(t)
                        onTextDelta(t)
                    }
                }
            }

            val blocks = ArrayList<Block>()
            if (text.isNotEmpty()) blocks.add(Block.Text(text.toString(), textSignature))
            blocks.addAll(toolUses)
            if (finishReason == "MAX_TOKENS" && blocks.isNotEmpty()) {
                val note = "\n\n⚠️ Reply token limit par kat gaya. \"continue\" likho to aage badhega."
                blocks.add(Block.Text(note))
                text.append(note)
            }
            if (blocks.isEmpty()) {
                when (finishReason) {
                    "MAX_TOKENS" -> throw ChatApiException("Model ne token limit mein jawab poora nahi kiya. Chhota sawal try karo.")
                    "SAFETY", "RECITATION", "PROHIBITED_CONTENT", "BLOCKLIST", "SPII" ->
                        throw ChatApiException("Gemini ne jawab block kar di ($finishReason).")
                }
                throw ChatApiException("Jawab khali aaya. Phir se try karo.")
            }
            return ChatResult(blocks, text.toString())
        }
    }

    /** Gemini accepts only a subset of JSON Schema in function parameters. */
    private fun sanitizeSchema(schema: JSONObject): JSONObject {
        val out = JSONObject()
        for (key in listOf("type", "description", "enum", "nullable")) {
            if (schema.has(key) && !schema.isNull(key)) out.put(key, schema.get(key))
        }
        val props = schema.optJSONObject("properties")
        if (props != null) {
            val clean = JSONObject()
            val keys = props.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                clean.put(k, sanitizeSchema(props.optJSONObject(k) ?: JSONObject()))
            }
            out.put("properties", clean)
        }
        val req = schema.optJSONArray("required")
        if (req != null) out.put("required", req)
        val items = schema.optJSONObject("items")
        if (items != null) out.put("items", sanitizeSchema(items))
        return out
    }
}
