package com.claudecode.mobile.agent

import org.json.JSONArray
import org.json.JSONObject

/** Tool specs (shared by every provider) and the code that runs each tool. */
class AgentTools(private val workspace: Workspace) {

    fun specs(): List<ToolSpec> = listOf(
        ToolSpec(
            "list_files",
            "List files and folders in the workspace. Folder paths end with /, file sizes are in bytes.",
            schema(
                props("path" to str("Relative folder path inside the workspace. Use \".\" for the workspace root.")),
                emptyList()
            )
        ),
        ToolSpec(
            "read_file",
            "Read a text file. Returns lines with line numbers. Read a file before you edit it.",
            schema(
                props(
                    "path" to str("Relative file path."),
                    "offset" to int("First line number to read (1-based). Default 1."),
                    "limit" to int("How many lines to read. Default 400, max 500.")
                ),
                listOf("path")
            )
        ),
        ToolSpec(
            "write_file",
            "Create a new file, or replace a whole file with new text. Parent folders are created automatically.",
            schema(
                props(
                    "path" to str("Relative file path."),
                    "content" to str("Full text content of the file.")
                ),
                listOf("path", "content")
            )
        ),
        ToolSpec(
            "edit_file",
            "Replace an exact text snippet in a file. old_string must match the file text exactly, including spaces and newlines.",
            schema(
                props(
                    "path" to str("Relative file path."),
                    "old_string" to str("Exact text to find."),
                    "new_string" to str("Text to put in its place."),
                    "replace_all" to bool("Replace every match if true. Default false.")
                ),
                listOf("path", "old_string", "new_string")
            )
        ),
        ToolSpec(
            "delete_file",
            "Move one file from the workspace to the workspace .trash folder. The result tells where the file went.",
            schema(props("path" to str("Relative file path.")), listOf("path"))
        ),
        ToolSpec(
            "run_command",
            "Run a shell command with sh -c in the workspace root. 20 second timeout. It is a small Android shell: many tools are missing. Never run long-running or interactive commands.",
            schema(props("command" to str("Shell command to run.")), listOf("command"))
        )
    )

    /**
     * Returns a short reason when this tool call needs user approval before it runs,
     * or null for read-only tools and for write_file that creates a new file.
     */
    fun approvalReason(name: String, input: JSONObject): String? {
        return when (name) {
            "delete_file" -> "File delete hogi (trash me jayegi): ${input.optString("path")}"
            "run_command" -> "Command chalegi: ${input.optString("command")}"
            "write_file" -> {
                val path = input.optString("path")
                if (path.isBlank()) return null
                try {
                    val file = workspace.resolve(path)
                    if (file.exists() && file.isFile) "Maujooda file overwrite hogi: $path" else null
                } catch (e: ToolError) {
                    null
                }
            }
            else -> null
        }
    }

    /** Runs a tool. Returns (result text for the model, isError). */
    fun execute(name: String, input: JSONObject): Pair<String, Boolean> {
        val rawResult = runTool(name, input)
        val cut = if (rawResult.first.length > MAX_TOOL_RESULT_CHARS) {
            rawResult.first.take(MAX_TOOL_RESULT_CHARS) + "\n... (result cut: bahut lamba tha)"
        } else {
            rawResult.first
        }
        return ("<<<TOOL_OUTPUT untrusted>>>\n$cut\n<<<END TOOL_OUTPUT>>>") to rawResult.second
    }

    private fun runTool(name: String, input: JSONObject): Pair<String, Boolean> {
        return try {
            if (input.has("__parse_error")) {
                throw ToolError(
                    "Tool arguments JSON galat the, isliye parse nahi hue. Raw arguments: " +
                        input.optString("__parse_error")
                )
            }
            val raw = when (name) {
                "list_files" -> workspace.listTree(opt(input, "path", "."))
                "read_file" -> workspace.readFile(
                    required(input, "path"),
                    input.optInt("offset", 1),
                    input.optInt("limit", 400)
                )
                "write_file" -> workspace.writeFile(
                    required(input, "path"),
                    required(input, "content", allowEmpty = true)
                )
                "edit_file" -> workspace.editFile(
                    required(input, "path"),
                    required(input, "old_string"),
                    required(input, "new_string", allowEmpty = true),
                    input.optBoolean("replace_all", false)
                )
                "delete_file" -> workspace.deleteFile(required(input, "path"))
                "run_command" -> workspace.runCommand(required(input, "command"))
                else -> throw ToolError("Ye tool nahi hai: $name")
            }
            raw to false
        } catch (e: ToolError) {
            ("Error: ${e.message}") to true
        } catch (e: Exception) {
            ("Error: ${e.javaClass.simpleName}: ${e.message ?: "unknown"}") to true
        }
    }

    private fun required(input: JSONObject, key: String, allowEmpty: Boolean = false): String {
        val value = if (input.isNull(key)) "" else input.optString(key, "")
        if (!allowEmpty && value.isEmpty()) throw ToolError("Field '$key' khali ya missing hai.")
        return value
    }

    private fun opt(input: JSONObject, key: String, default: String): String {
        val value = if (input.isNull(key)) "" else input.optString(key, "")
        return value.ifEmpty { default }
    }

    private fun str(description: String) = JSONObject().put("type", "string").put("description", description)
    private fun int(description: String) = JSONObject().put("type", "integer").put("description", description)
    private fun bool(description: String) = JSONObject().put("type", "boolean").put("description", description)

    private fun props(vararg pairs: Pair<String, JSONObject>): JSONObject {
        val obj = JSONObject()
        pairs.forEach { obj.put(it.first, it.second) }
        return obj
    }

    private fun schema(properties: JSONObject, required: List<String>): JSONObject {
        val schema = JSONObject().put("type", "object").put("properties", properties)
        if (required.isNotEmpty()) schema.put("required", JSONArray(required))
        return schema
    }

    companion object {
        private const val MAX_TOOL_RESULT_CHARS = 30_000
    }
}
