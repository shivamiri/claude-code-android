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

    fun deleteFile(path: String): String {
        val file = resolve(path)
        if (!file.exists()) throw ToolError("File nahi mili: $path")
        if (file.isDirectory) throw ToolError("Ye folder hai, file nahi. Folders delete nahi hote: $path")
        if (!file.delete()) throw ToolError("File delete nahi ho payi: $path")
        return "Delete ho gayi: ${relative(file)}"
    }

    fun runCommand(command: String): String {
        if (command.isBlank()) throw ToolError("Command khali hai.")
        val process = ProcessBuilder("sh", "-c", command)
            .directory(canonicalRoot)
            .redirectErrorStream(true)
            .apply { environment()["HOME"] = canonicalRoot.path }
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
    }
}
