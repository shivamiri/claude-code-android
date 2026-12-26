package com.claudecode.mobile.agent

import org.json.JSONObject

/** One piece of a chat message, in a format that works for every provider. */
sealed class Block {
    data class Text(val text: String, val signature: String = "") : Block()
    data class Thinking(val text: String, val signature: String = "") : Block()
    data class RedactedThinking(val data: String) : Block()

    /** [signature] and [nativeId] are provider extras (Gemini) that must go back unchanged. */
    data class ToolUse(
        val id: String,
        val name: String,
        val input: JSONObject,
        val signature: String = "",
        val nativeId: String = ""
    ) : Block()

    data class ToolResult(
        val id: String,
        val name: String,
        val content: String,
        val isError: Boolean,
        val nativeId: String = ""
    ) : Block()
}

/** [role] is "user" or "assistant". */
data class ChatMessage(val role: String, val blocks: List<Block>)

data class ToolSpec(val name: String, val description: String, val inputSchema: JSONObject)

data class ModelInfo(val id: String, val label: String = id)

/** Result of one model turn. */
data class ChatResult(val blocks: List<Block>, val text: String)
