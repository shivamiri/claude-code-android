package com.claudecode.mobile.agent

import com.claudecode.mobile.data.ProviderConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.IOException
import kotlin.coroutines.coroutineContext

interface AgentEvents {
    fun onTextDelta(delta: String)
    fun onToolStart(id: String, name: String, inputJson: String)
    fun onToolEnd(id: String, result: String, isError: Boolean)
}

/**
 * The agent loop: send the conversation to the selected model, run the tools it asks for,
 * send the results back, and repeat until the model gives a final answer.
 */
class AgentEngine(
    private val tools: AgentTools,
    private val client: ChatClient,
    workspacePath: String
) {
    private val toolSpecs = tools.specs()

    private val systemPrompt = """
        You are a coding agent running inside an Android app on the user's phone. The user cannot open a terminal on the phone, so you do all file and command work with your tools.

        Environment:
        - Workspace folder on the phone: $workspacePath
        - All tool paths are relative to the workspace folder.
        - run_command runs sh -c in the workspace with a 20 second timeout. It is a small Android shell: common tools may be missing and you cannot install packages. If a command is not available, say so and use another way.
        - File writes and edits apply immediately. There is no git.

        Rules:
        - Read a file before you edit it.
        - Use edit_file for small changes, write_file for new files or full rewrites.
        - list_files before you guess file names.
        - Keep tool calls small. Do not dump large files.
        - When the work is done, give a short summary of what you changed and how the user can check it.
        - Reply in the language the user writes in (Hindi, Hinglish or English).
    """.trimIndent()

    /**
     * Runs one user turn, including all tool calls, on [messages].
     * [AgentEvents] callbacks are called on the calling thread (which should be a background thread);
     * the UI layer posts them to the main thread.
     */
    suspend fun run(
        config: ProviderConfig,
        messages: MutableList<ChatMessage>,
        userText: String,
        events: AgentEvents
    ) {
        appendUserText(messages, userText)
        var steps = 0
        try {
            while (true) {
                coroutineContext.ensureActive()
                if (steps >= MAX_STEPS) {
                    throw ChatApiException("Agent ne $MAX_STEPS steps mein kaam poora nahi kiya, isliye rok diya.")
                }
                steps++

                val request = messages.toList()
                val turn = try {
                    withContext(Dispatchers.IO) {
                        client.stream(
                            config = config,
                            system = systemPrompt,
                            history = request,
                            tools = toolSpecs,
                            onTextDelta = events::onTextDelta,
                            onThinkingDelta = {}
                        )
                    }
                } catch (e: IOException) {
                    coroutineContext.ensureActive()
                    throw ChatApiException("Internet se connect nahi ho paya. Network check karke phir try karo.")
                }

                messages.add(ChatMessage("assistant", turn.blocks))

                val toolUses = turn.blocks.filterIsInstance<Block.ToolUse>()
                if (toolUses.isEmpty()) break

                val results = ArrayList<Block>()
                for (toolUse in toolUses) {
                    coroutineContext.ensureActive()
                    events.onToolStart(toolUse.id, toolUse.name, compactJson(toolUse.input))
                    val (result, isError) = withContext(Dispatchers.IO) { tools.execute(toolUse.name, toolUse.input) }
                    events.onToolEnd(toolUse.id, result, isError)
                    results.add(
                        Block.ToolResult(
                            id = toolUse.id,
                            name = toolUse.name,
                            content = result,
                            isError = isError,
                            nativeId = toolUse.nativeId
                        )
                    )
                }
                messages.add(ChatMessage("user", results))
            }
        } catch (e: CancellationException) {
            repairPendingToolUse(messages)
            throw e
        } catch (e: Throwable) {
            repairPendingToolUse(messages)
            throw e
        }
    }

    /** Adds the user text. If the last message is already from the user, its text is appended there. */
    private fun appendUserText(messages: MutableList<ChatMessage>, text: String) {
        val last = messages.lastOrNull()
        if (last != null && last.role == "user") {
            messages[messages.lastIndex] = last.copy(blocks = last.blocks + Block.Text(text))
        } else {
            messages.add(ChatMessage("user", listOf(Block.Text(text))))
        }
    }

    /** If the last assistant message has tool calls without results, add error results so history stays valid. */
    private fun repairPendingToolUse(messages: MutableList<ChatMessage>) {
        val last = messages.lastOrNull() ?: return
        if (last.role != "assistant") return
        val pending = last.blocks.filterIsInstance<Block.ToolUse>()
        if (pending.isEmpty()) return
        messages.add(
            ChatMessage(
                "user",
                pending.map {
                    Block.ToolResult(
                        id = it.id,
                        name = it.name,
                        content = "Stopped before this tool finished.",
                        isError = true,
                        nativeId = it.nativeId
                    )
                }
            )
        )
    }

    private fun compactJson(input: org.json.JSONObject): String {
        val s = input.toString()
        return if (s.length > 400) s.take(400) + "…" else s
    }

    companion object {
        private const val MAX_STEPS = 25
    }
}
