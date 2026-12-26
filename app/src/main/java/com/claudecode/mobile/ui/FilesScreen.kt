package com.claudecode.mobile.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.claudecode.mobile.agent.Workspace
import com.claudecode.mobile.agent.WorkspaceEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FilesScreen(workspace: Workspace, refreshTrigger: Int = 0, modifier: Modifier = Modifier) {
    var currentDir by rememberSaveable { mutableStateOf("") }
    var openFile by remember { mutableStateOf<String?>(null) }
    var entries by remember { mutableStateOf(listOf<WorkspaceEntry>()) }
    var refreshKey by remember { mutableIntStateOf(0) }

    // Reloads on tab entry, folder change, manual refresh, and after an agent tool step that writes.
    LaunchedEffect(currentDir, refreshKey, refreshTrigger) {
        entries = withContext(Dispatchers.IO) {
            runCatching { workspace.listEntries(currentDir) }.getOrDefault(emptyList())
        }
    }

    val file = openFile
    if (file != null) {
        FileViewerScreen(workspace, file) {
            openFile = null
            refreshKey++
        }
        return
    }

    BackHandler(enabled = currentDir.isNotEmpty()) {
        currentDir = parentOf(currentDir)
    }

    Column(modifier.fillMaxSize()) {
        TopAppBar(
            title = {
                Column {
                    Text("Files", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    Text(
                        if (currentDir.isEmpty()) "workspace" else "workspace/$currentDir",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            },
            navigationIcon = {
                if (currentDir.isNotEmpty()) {
                    IconButton(onClick = { currentDir = parentOf(currentDir) }) {
                        Icon(Icons.Default.ArrowBack, contentDescription = "Up")
                    }
                }
            },
            actions = {
                IconButton(onClick = { refreshKey++ }) {
                    Icon(Icons.Default.Refresh, contentDescription = "Refresh")
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = Bg)
        )

        if (entries.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                Text(
                    "Ye folder khali hai.\nChat mein agent se files banwane ko kaho.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = OnSurfaceVariant
                )
            }
        } else {
            LazyColumn(modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 12.dp)) {
                items(entries, key = { it.name }) { entry ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                if (entry.isDirectory) {
                                    currentDir = joinRel(currentDir, entry.name)
                                } else {
                                    openFile = joinRel(currentDir, entry.name)
                                }
                            }
                            .padding(horizontal = 16.dp, vertical = 13.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(if (entry.isDirectory) "📁" else "📄", fontSize = 16.sp)
                        Text(
                            entry.name,
                            modifier = Modifier.weight(1f),
                            color = OnBg,
                            fontSize = 15.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (!entry.isDirectory) {
                            Text(formatSize(entry.size), style = MaterialTheme.typography.labelSmall, color = OnSurfaceVariant)
                        }
                    }
                    HorizontalDivider(color = Outline.copy(alpha = 0.35f))
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FileViewerScreen(workspace: Workspace, path: String, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var content by remember { mutableStateOf("") }
    var loaded by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    var pendingBack by remember { mutableStateOf(false) }

    LaunchedEffect(path) {
        val result = withContext(Dispatchers.IO) { runCatching { workspace.readWholeText(path) } }
        result.onSuccess { content = it }.onFailure { error = it.message ?: "File padhi nahi ja saki" }
        loaded = true
    }

    fun save(exitAfter: Boolean) {
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { workspace.writeFile(path, content) }
            }
            result
                .onSuccess {
                    editing = false
                    notice = "Save ho gaya"
                    if (exitAfter) onBack()
                }
                .onFailure { notice = "Save nahi hua: ${it.message}" }
        }
    }

    fun requestBack() {
        if (editing) pendingBack = true else onBack()
    }

    BackHandler { requestBack() }

    if (pendingBack) {
        AlertDialog(
            onDismissRequest = { pendingBack = false },
            title = { Text("Changes save karein?") },
            text = { Text("Edit kiye hue changes save karein ya discard karein?") },
            confirmButton = {
                TextButton(onClick = { pendingBack = false; save(exitAfter = true) }) { Text("Save") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = { pendingBack = false; editing = false; onBack() }) { Text("Discard") }
                    TextButton(onClick = { pendingBack = false }) { Text("Cancel") }
                }
            }
        )
    }

    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = {
                Text(path, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 15.sp)
            },
            navigationIcon = {
                IconButton(onClick = { requestBack() }) {
                    Icon(Icons.Default.ArrowBack, contentDescription = "Back")
                }
            },
            actions = {
                if (loaded && error == null) {
                    if (editing) {
                        TextButton(onClick = { save(exitAfter = false) }) { Text("Save") }
                    } else {
                        TextButton(onClick = { editing = true; notice = null }) { Text("Edit") }
                    }
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = Bg)
        )

        notice?.let { Hint(it, Modifier.padding(horizontal = 14.dp)) }

        when {
            !loaded -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }

            error != null -> Box(
                Modifier.fillMaxSize().padding(16.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(error ?: "", color = MaterialTheme.colorScheme.error)
            }

            editing -> OutlinedTextField(
                value = content,
                onValueChange = { content = it },
                modifier = Modifier.fillMaxSize().padding(10.dp),
                textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 19.sp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = Primary,
                    unfocusedBorderColor = Outline,
                    cursorColor = Primary
                )
            )

            else -> Box(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(14.dp)
            ) {
                SelectionContainer {
                    Text(content, fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 19.sp, color = OnBg)
                }
            }
        }
    }
}

private fun joinRel(dir: String, name: String): String = if (dir.isEmpty()) name else "$dir/$name"

private fun parentOf(dir: String): String = dir.substringBeforeLast('/', "")

private fun formatSize(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "${bytes / 1024} KB"
    else -> String.format("%.1f MB", bytes / (1024.0 * 1024.0))
}
