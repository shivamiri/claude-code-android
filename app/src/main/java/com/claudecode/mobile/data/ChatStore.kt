package com.claudecode.mobile.data

import android.content.Context
import com.claudecode.mobile.agent.Block
import com.claudecode.mobile.agent.ChatMessage
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class StoredChat(
    val messages: List<ChatMessage> = emptyList(),
    val running: Boolean = false,
    val lastUser: String = ""
)

/** Saves the provider-neutral chat history to filesDir/chat.json so it survives process death. */
object ChatStore {
    private const val FILE_NAME = "chat.json"

    private fun file(context: Context): File = File(context.filesDir, FILE_NAME)

    @Synchronized
    fun load(context: Context): StoredChat {
        val f = file(context)
        if (!f.isFile) return StoredChat()
        return try {
            val root = JSONObject(f.readText())
            val arr = root.optJSONArray("messages") ?: return StoredChat()
            val messages = ArrayList<ChatMessage>()
            for (i in 0 until arr.length()) {
                val m = arr.optJSONObject(i) ?: continue
                val role = m.optString("role")
                if (role != "user" && role != "assistant") continue
                val blocks = ArrayList<Block>()
                val barr = m.optJSONArray("blocks")
                if (barr != null) {
                    for (j in 0 until barr.length()) {
                        val b = barr.optJSONObject(j) ?: continue
                        when (b.optString("type")) {
                            "text" -> blocks.add(Block.Text(b.optString("text"), b.optString("signature")))
                            "thinking" -> blocks.add(Block.Thinking(b.optString("text"), b.optString("signature")))
                            "redacted_thinking" -> blocks.add(Block.RedactedThinking(b.optString("data")))
                            "tool_use" -> blocks.add(
                                Block.ToolUse(
                                    id = b.optString("id"),
                                    name = b.optString("name"),
                                    input = try {
                                        JSONObject(b.optString("input", "{}"))
                                    } catch (e: Exception) {
                                        JSONObject()
                                    },
                                    signature = b.optString("signature"),
                                    nativeId = b.optString("nativeId")
                                )
                            )
                            "tool_result" -> blocks.add(
                                Block.ToolResult(
                                    id = b.optString("id"),
                                    name = b.optString("name"),
                                    content = b.optString("content"),
                                    isError = b.optBoolean("isError", false),
                                    nativeId = b.optString("nativeId")
                                )
                            )
                        }
                    }
                }
                if (blocks.isNotEmpty()) messages.add(ChatMessage(role, blocks))
            }
            StoredChat(
                messages = messages,
                running = root.optBoolean("running", false),
                lastUser = root.optString("lastUser")
            )
        } catch (e: Exception) {
            StoredChat()
        }
    }

    @Synchronized
    fun save(context: Context, messages: List<ChatMessage>, running: Boolean, lastUser: String) {
        try {
            val arr = JSONArray()
            for (msg in messages) {
                val bArr = JSONArray()
                for (b in msg.blocks) {
                    val o = JSONObject()
                    when (b) {
                        is Block.Text -> o.put("type", "text").put("text", b.text).put("signature", b.signature)
                        is Block.Thinking -> o.put("type", "thinking").put("text", b.text).put("signature", b.signature)
                        is Block.RedactedThinking -> o.put("type", "redacted_thinking").put("data", b.data)
                        is Block.ToolUse -> o.put("type", "tool_use").put("id", b.id).put("name", b.name)
                            .put("input", b.input.toString()).put("signature", b.signature).put("nativeId", b.nativeId)
                        is Block.ToolResult -> o.put("type", "tool_result").put("id", b.id).put("name", b.name)
                            .put("content", b.content).put("isError", b.isError).put("nativeId", b.nativeId)
                    }
                    bArr.put(o)
                }
                arr.put(JSONObject().put("role", msg.role).put("blocks", bArr))
            }
            val root = JSONObject()
                .put("running", running)
                .put("lastUser", lastUser)
                .put("messages", arr)
            val f = file(context)
            val tmp = File(f.parentFile, "$FILE_NAME.tmp")
            tmp.writeText(root.toString())
            if (!tmp.renameTo(f)) {
                f.writeText(root.toString())
                tmp.delete()
            }
        } catch (e: Exception) {
            // Saving history must never crash the app or the agent run.
        }
    }

    @Synchronized
    fun clear(context: Context) {
        file(context).delete()
        File(context.filesDir, "$FILE_NAME.tmp").delete()
    }
}
