package com.claudecode.mobile.agent

import android.content.Context
import java.io.File
import java.util.concurrent.TimeUnit

class ToolError(message: String) : Exception(message)

data class WorkspaceEntry(val name: String, val isDirectory: Boolean, val size: Long)

/**
 * The agent's working folder on the phone:
 * Android/data/com.claudecode.mobile/files/workspace
 *
 * All tool paths are relative to this folder. Paths outside it are rejected.
 */
class Workspace(context: Context) {

    val root: File = File(context.getExternalFilesDir(null) ?: context.filesDir, "workspace").apply { mkdirs() }
    private val canonicalRoot: File = root.canonicalFile
    private val rootPrefix: String = canonicalRoot.path + File.separator

    fun resolve(path: String): File {
        val cleaned = path.trim().replace('\\', '/').ifEmpty { "." }
        if (cleaned.startsWith("/") || cleaned.contains(':')) {
            throw ToolError("Workspace ke andar relative path use karo. Absolute path band hai: $path")
        }
        val file = File(canonicalRoot, cleaned).canonicalFile
        if (file != canonicalRoot && !file.path.startsWith(rootPrefix)) {
            throw ToolError("Path workspace ke bahar hai: $path")
        }
        return file
    }

    fun relative(file: File): String {
        val canonical = file.canonicalFile
        if (canonical == canonicalRoot) return "."
        return canonical.path.removePrefix(rootPrefix)
    }

    // ---------- For the Files tab ----------

    fun listEntries(relDir: String): List<WorkspaceEntry> {
        val dir = resolve(relDir.ifEmpty { "." })
        if (!dir.isDirectory) return emptyList()
        val children = dir.listFiles()?.filter { !it.name.startsWith(".") } ?: emptyList()
        return children
            .sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() }))
            .map { WorkspaceEntry(it.name, it.isDirectory, if (it.isFile) it.length() else 0L) }
    }

    fun readWholeText(path: String): String {
        val file = resolve(path)
        if (!file.isFile) throw ToolError("File nahi mili: $path")
        if (file.length() > MAX_EDITOR_BYTES) {
            throw ToolError("File bahut badi hai (${file.length()} bytes). Editor sirf ${MAX_EDITOR_BYTES / 1024} KB tak kholta hai.")
        }
        return file.readText()
    }

    // ---------- For the agent tools ----------

    fun listTree(relPath: String): String {
        val start = resolve(relPath.ifBlank { "." })
        if (!start.exists()) throw ToolError("File ya folder nahi mila: $relPath")
        if (start.isFile) return "f ${relative(start)} (${start.length()} bytes)"

        val sb = StringBuilder()
        var count = 0

        fun walk(dir: File, depth: Int) {
            if (depth > MAX_TREE_DEPTH) return
            val children = dir.listFiles()
                ?.filter { !it.name.startsWith(".") }
                ?.sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() }))
                ?: return
            for (child in children) {
                if (count >= MAX_TREE_ENTRIES) {
                    sb.append("... (list cut: sirf $MAX_TREE_ENTRIES entries dikhayi gayi)\n")
                    return
                }
                val rel = relative(child)
                if (child.isDirectory) {
                    sb.append("d ").append(rel).append("/\n")
                    count++
                    walk(child, depth + 1)
                } else {
                    sb.append("f ").append(rel).append(" (").append(child.length()).append(" bytes)\n")
                    count++
                }
            }
        }

        walk(start, 0)
        return if (sb.isEmpty()) "(folder khali hai)" else sb.toString().trimEnd()
    }

    fun readFile(path: String, offset: Int, limit: Int): String {
        val file = resolve(path)
        if (!file.exists()) throw ToolError("File nahi mili: $path")
        if (!file.isFile) throw ToolError("Ye file nahi hai: $path")
        if (file.length() > MAX_READ_BYTES) {
            throw ToolError("File bahut badi hai (${file.length()} bytes). offset/limit se hissa padho ya run_command se head/tail chalao.")
        }
        val text = file.readText()
        if (text.contains('\u0000')) throw ToolError("Ye binary file lagti hai: $path")
        val lines = text.split('\n')
        val start = offset.coerceAtLeast(1) - 1
        if (start >= lines.size) return "(file mein sirf ${lines.size} lines hain)"
        val count = limit.coerceIn(1, MAX_READ_LINES)
        val end = minOf(lines.size, start + count)
        val sb = StringBuilder()
        for (i in start until end) {
            sb.append(String.format("%5d\t", i + 1)).append(lines[i]).append('\n')
        }
        if (end < lines.size) {
            sb.append("... ").append(lines.size - end).append(" lines aur hain; offset=").append(end + 1).append(" se padho")
        }
        return sb.toString().trimEnd()
    }

    fun writeFile(path: String, content: String): String {
        val file = resolve(path)
        if (file == canonicalRoot) throw ToolError("File path do, folder nahi.")
        if (file.isDirectory) throw ToolError("Ye ek folder hai: $path")
        file.parentFile?.mkdirs()
        file.writeText(content)
        return "File save ho gayi: ${relative(file)} (${content.length} chars, ${file.length()} bytes)"
    }

    fun editFile(path: String, oldString: String, newString: String, replaceAll: Boolean): String {
        val file = resolve(path)
        if (!file.exists()) throw ToolError("File nahi mili: $path")
        if (!file.isFile) throw ToolError("Ye file nahi hai: $path")
        if (oldString.isEmpty()) throw ToolError("old_string khali nahi ho sakta.")
        val text = file.readText()
        val occurrences = countOccurrences(text, oldString)
        when {
            occurrences == 0 -> throw ToolError("old_string file mein nahi mila. File dobara padho aur exact text do.")
            occurrences > 1 && !replaceAll -> throw ToolError("old_string $occurrences jagah mila. Thoda bada unique text do, ya replace_all=true karo.")
        }
        val updated = if (replaceAll) text.replace(oldString, newString) else text.replaceFirst(oldString, newString)
        file.writeText(updated)
        return "Edit ho gaya: ${relative(file)} ($occurrences match badle)"
    }

    /** Moves the file to <workspace>/.trash/<timestamp>/ instead of deleting it for good. */
    fun deleteFile(path: String): String {
        val file = resolve(path)
        if (!file.exists()) throw ToolError("File nahi mili: $path")
        if (file.isDirectory) throw ToolError("Ye folder hai, file nahi. Folders delete nahi hote: $path")
        val rel = relative(file)
        val stamp = System.currentTimeMillis().toString()
        val trashDir = File(File(canonicalRoot, ".trash"), stamp)
        val target = File(trashDir, rel)
        target.parentFile?.mkdirs()
        val moved = file.renameTo(target) || run {
            try {
                file.copyTo(target, overwrite = true)
                file.delete()
            } catch (_: Exception) {
                false
            }
        }
        if (!moved) throw ToolError("File trash me nahi bheji ja payi: $path")
        return "Delete ho gayi: $rel (trash me: .trash/$stamp/$rel)"
    }

    fun runCommand(command: String): String {
        if (command.isBlank()) throw ToolError("Command khali hai.")
        validateCommand(command)
        val process = ProcessBuilder("sh", "-c", command)
            .directory(canonicalRoot)
            .redirectErrorStream(true)
            .apply {
                environment()["HOME"] = canonicalRoot.path
                environment()["PATH"] = "/system/bin:/vendor/bin:/product/bin:/system/xbin"
            }
            .start()

        val out = StringBuilder()
        val reader = Thread {
            try {
                process.inputStream.bufferedReader().use { r ->
                    val buf = CharArray(1024)
                    while (true) {
                        val n = r.read(buf)
                        if (n < 0) break
                        if (out.length < MAX_OUTPUT_CHARS) {
                            out.append(buf, 0, minOf(n, MAX_OUTPUT_CHARS - out.length))
                        }
                    }
                }
            } catch (_: Exception) {
                // stream closed
            }
        }
        reader.isDaemon = true
        reader.start()

        val finished = process.waitFor(COMMAND_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        if (!finished) {
            process.destroyForcibly()
            reader.join(300)
            throw ToolError("Command ${COMMAND_TIMEOUT_SECONDS} second mein poora nahi hua, isliye band kar diya.")
        }
        reader.join(1000)
        val exitCode = process.exitValue()
        val output = out.toString().trimEnd()
        val tail = if (out.length >= MAX_OUTPUT_CHARS) "\n... (output cut)" else ""
        return "exit_code: $exitCode\n" + (if (output.isEmpty()) "(no output)" else output) + tail
    }

    /**
     * run_command hardening: only workspace-relative paths, no "..", "~", $HOME or absolute paths,
     * no command substitution, and only allowlisted commands/builtins.
     */
    private fun validateCommand(command: String) {
        if (command.contains("..")) throw ToolError("'..' path band hai. Workspace ke andar relative path use karo.")
        if (command.contains('~')) throw ToolError("'~' (home) path band hai. Workspace ke andar relative path use karo.")
        if (command.contains("\$HOME") || command.contains("\${HOME}")) {
            throw ToolError("\$HOME use karna band hai. Workspace ke andar relative path use karo.")
        }
        if (command.contains('`') || command.contains("\$(") || command.contains("$'") || command.contains("$\"")) {
            throw ToolError("Command substitution (\$(...) ya backticks) allowed nahi hai.")
        }
        if (ABSOLUTE_PATH.containsMatchIn(command)) {
            throw ToolError("Absolute path band hai. Sirf workspace ke andar relative path use karo.")
        }
        val segments = splitSegments(command)
        if (segments.none { it.isNotBlank() }) throw ToolError("Command khali hai.")
        for (segment in segments) {
            val tokens = tokenize(segment)
            if (tokens.isEmpty()) continue
            for (token in tokens) {
                if (TOKEN_ABSOLUTE_PATH.containsMatchIn(token)) {
                    throw ToolError("Absolute path band hai. Sirf workspace ke andar relative path use karo.")
                }
                if (token == "~" || token.startsWith("~/") || token.contains("..")) {
                    throw ToolError("Workspace ke bahar ka path band hai: $token")
                }
            }
            var index = 0
            while (index < tokens.size && ENV_ASSIGN.matches(tokens[index])) index++
            if (index >= tokens.size) continue
            val name = tokens[index]
            if (name.contains('/')) throw ToolError("Command ko path se nahi, sirf naam se chalao: $name")
            if (name !in ALLOWED_COMMANDS) {
                throw ToolError("Ye command allowed nahi hai: $name. Allowed commands: ${ALLOWED_COMMANDS.sorted().joinToString(", ")}")
            }
            val args = tokens.drop(index + 1)
            if (name == "find" && args.any { it in FORBIDDEN_FIND_ARGS }) {
                throw ToolError("find me -exec / -execdir / -ok allowed nahi hai.")
            }
            if (name == "cd") {
                val target = args.firstOrNull()
                if (target != null && target.contains(':')) throw ToolError("cd me ye path allowed nahi hai: $target")
            }
        }
    }

    /** Splits on ; && || | and newlines, ignoring separators inside quotes. */
    private fun splitSegments(command: String): List<String> {
        val out = ArrayList<String>()
        val current = StringBuilder()
        var quote: Char? = null
        var i = 0
        while (i < command.length) {
            val c = command[i]
            if (quote != null) {
                current.append(c)
                if (c == quote) quote = null
                i++
                continue
            }
            when {
                c == '\'' || c == '"' -> {
                    quote = c
                    current.append(c)
                    i++
                }
                c == ';' || c == '\n' -> {
                    out.add(current.toString())
                    current.clear()
                    i++
                }
                c == '|' -> {
                    out.add(current.toString())
                    current.clear()
                    if (i + 1 < command.length && command[i + 1] == '|') i++
                    i++
                }
                c == '&' && i + 1 < command.length && command[i + 1] == '&' -> {
                    out.add(current.toString())
                    current.clear()
                    i += 2
                }
                else -> {
                    current.append(c)
                    i++
                }
            }
        }
        out.add(current.toString())
        return out
    }

    private fun tokenize(segment: String): List<String> {
        val out = ArrayList<String>()
        val current = StringBuilder()
        var quote: Char? = null
        var hasToken = false
        for (c in segment) {
            if (quote != null) {
                if (c == quote) {
                    quote = null
                } else {
                    current.append(c)
                }
                hasToken = true
                continue
            }
            when {
                c == '\'' || c == '"' -> {
                    quote = c
                    hasToken = true
                }
                c.isWhitespace() -> {
                    if (hasToken) {
                        out.add(current.toString())
                        current.clear()
                        hasToken = false
                    }
                }
                else -> {
                    current.append(c)
                    hasToken = true
                }
            }
        }
        if (hasToken) out.add(current.toString())
        return out
    }

    private fun countOccurrences(text: String, needle: String): Int {
        var count = 0
        var from = 0
        while (true) {
            val index = text.indexOf(needle, from)
            if (index < 0) break
            count++
            from = index + needle.length
        }
        return count
    }

    companion object {
        private const val MAX_TREE_DEPTH = 4
        private const val MAX_TREE_ENTRIES = 250
        private const val MAX_READ_BYTES = 512 * 1024L
        private const val MAX_READ_LINES = 500
        private const val MAX_EDITOR_BYTES = 300 * 1024L
        private const val MAX_OUTPUT_CHARS = 24_000
        private const val COMMAND_TIMEOUT_SECONDS = 20L

        private val ABSOLUTE_PATH = Regex("(^|[\\s=<>|;&(])/")
        private val TOKEN_ABSOLUTE_PATH = Regex("(^|[=<>:])/")
        private val ENV_ASSIGN = Regex("^[A-Za-z_][A-Za-z0-9_]*=.*")

        private val ALLOWED_COMMANDS = setOf(
            "ls", "cat", "head", "tail", "grep", "find", "wc", "mkdir", "cp", "mv", "rm", "echo",
            "printf", "pwd", "cd", "true", "false", "test", "[", "export", "unset", ":"
        )
        private val FORBIDDEN_FIND_ARGS = setOf("-exec", "-execdir", "-ok", "-okdir")
    }
}
