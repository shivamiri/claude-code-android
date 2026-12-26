package com.claudecode.mobile.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Send
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.claudecode.mobile.agent.ModelInfo
import com.claudecode.mobile.agent.PendingApproval

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(vm: ChatViewModel, onOpenSettings: () -> Unit, modifier: Modifier = Modifier) {
    val state = vm.uiState
    val active = vm.activeConfig
    val listState = rememberLazyListState()
    val last = state.items.lastOrNull()
    var showModels by remember { mutableStateOf(false) }
    val atBottom by remember {
        derivedStateOf {
            val info = listState.layoutInfo
            val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: -1
            info.totalItemsCount == 0 || lastVisible >= info.totalItemsCount - 1
        }
    }

    // Auto-scroll only when the list is already at the bottom, and jump instead of animating.
    LaunchedEffect(state.items.size, last?.text?.length, last?.toolResult?.length, vm.pendingApproval?.id) {
        if (state.items.isNotEmpty() && atBottom) {
            val target = state.items.size - 1 + if (vm.pendingApproval != null) 1 else 0
            listState.scrollToItem(target)
        }
    }

    Column(modifier.fillMaxSize()) {
        TopAppBar(
            title = {
                Column(modifier = Modifier.clickable { showModels = true }) {
                    Text("Claude Code", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            active.model.ifBlank { "model set nahi hai" },
                            style = MaterialTheme.typography.labelSmall,
                            color = Primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        Icon(
                            Icons.Default.ArrowDropDown,
                            contentDescription = "Model switch karo",
                            tint = Primary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            },
            actions = {
                IconButton(onClick = vm::newChat, enabled = state.items.isNotEmpty() || state.isRunning) {
                    Icon(Icons.Default.Add, contentDescription = "New chat")
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = Bg)
        )

        if (active.apiKey.isBlank() || active.model.isBlank()) {
            Surface(
                color = Color(0xFF3A2A20),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)
            ) {
                Row(
                    modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        if (active.apiKey.isBlank()) "API key set nahi hai." else "Model set nahi hai.",
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color(0xFFFFD9C9)
                    )
                    TextButton(onClick = onOpenSettings) { Text("Settings") }
                }
            }
        }

        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (state.items.isEmpty()) {
                item { EmptyState() }
            }
            items(state.items, key = { it.id }) { item ->
                ChatItemView(item, assistantName = active.name, onContinue = vm::continueLast)
            }
            vm.pendingApproval?.let { approval ->
                item(key = "approval_${approval.id}") {
                    ApprovalCard(approval) { allow -> vm.answerApproval(approval.id, allow) }
                }
            }
        }

        InputBar(
            value = state.input,
            onValueChange = vm::onInputChange,
            isRunning = state.isRunning,
            onSend = vm::send,
            onStop = vm::stop
        )
    }

    if (showModels) {
        ModelSwitchSheet(
            models = vm.activeModels(),
            current = active.model,
            providerName = active.name,
            onSelect = {
                vm.switchModel(it)
                showModels = false
            },
            onDismiss = { showModels = false }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ModelSwitchSheet(
    models: List<ModelInfo>,
    current: String,
    providerName: String,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var query by remember { mutableStateOf("") }
    val filtered = remember(models, query) {
        val q = query.trim()
        if (q.isEmpty()) models else models.filter { it.id.contains(q, true) || it.label.contains(q, true) }
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = SurfaceColor
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text("Model switch karo", style = MaterialTheme.typography.titleMedium, color = OnBg, fontWeight = FontWeight.SemiBold)
            Text(providerName, style = MaterialTheme.typography.labelSmall, color = OnSurfaceVariant)
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                placeholder = { Text("Model search karo") },
                shape = RoundedCornerShape(12.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = Primary,
                    unfocusedBorderColor = Outline,
                    cursorColor = Primary,
                    focusedContainerColor = SurfaceColor,
                    unfocusedContainerColor = SurfaceColor
                )
            )
            if (filtered.isEmpty()) {
                Text(
                    if (models.isEmpty()) "Koi model save nahi hai. Settings tab mein key daal kar Models fetch karo."
                    else "Koi model match nahi hua.",
                    style = MaterialTheme.typography.bodySmall,
                    color = OnSurfaceVariant,
                    modifier = Modifier.padding(vertical = 12.dp)
                )
            } else {
                LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 380.dp)) {
                    items(filtered, key = { it.id }) { model ->
                        val isSelected = model.id == current
                        Column {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(if (isSelected) Primary.copy(alpha = 0.16f) else Color.Transparent)
                                    .clickable { onSelect(model.id) }
                                    .padding(horizontal = 4.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        model.label,
                                        color = OnBg,
                                        fontSize = 14.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (model.label != model.id) {
                                        Text(
                                            model.id,
                                            color = OnSurfaceVariant,
                                            fontSize = 11.sp,
                                            fontFamily = FontFamily.Monospace,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                                if (isSelected) {
                                    Text("✓", color = Primary, fontWeight = FontWeight.Bold)
                                }
                            }
                            HorizontalDivider(color = Outline.copy(alpha = 0.25f))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyState() {
    Column(
        modifier = Modifier.fillMaxWidth().padding(top = 80.dp, start = 16.dp, end = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(">_", fontFamily = FontFamily.Monospace, fontSize = 34.sp, color = Primary, fontWeight = FontWeight.Bold)
        Text("Apna coding agent.", style = MaterialTheme.typography.titleMedium, color = OnBg, fontWeight = FontWeight.SemiBold)
        Text(
            "Code likhwao, file banao, ya error theek karwao. Agent aapke workspace folder mein files bana aur badal sakta hai.",
            style = MaterialTheme.typography.bodyMedium,
            color = OnSurfaceVariant
        )
    }
}

@Composable
private fun ChatItemView(item: ChatItem, assistantName: String, onContinue: () -> Unit) {
    when (item.kind) {
        ItemKind.USER -> {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                Surface(
                    color = Primary,
                    shape = RoundedCornerShape(16.dp, 16.dp, 4.dp, 16.dp),
                    modifier = Modifier.widthIn(max = 320.dp)
                ) {
                    SelectionContainer {
                        Text(
                            item.text,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                            color = OnPrimary,
                            fontSize = 15.sp,
                            lineHeight = 21.sp
                        )
                    }
                }
            }
        }

        ItemKind.ASSISTANT -> {
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    assistantName,
                    style = MaterialTheme.typography.labelSmall,
                    color = Primary,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(bottom = 3.dp)
                )
                MarkdownText(item.text)
                if (item.interrupted) {
                    Surface(
                        color = SurfaceColor,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, Outline.copy(alpha = 0.6f)),
                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp)
                    ) {
                        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                            Text(
                                "Reply beech mein ruk gaya (app band ho gaya tha).",
                                style = MaterialTheme.typography.bodySmall,
                                color = OnSurfaceVariant
                            )
                            TextButton(
                                onClick = onContinue,
                                contentPadding = PaddingValues(horizontal = 0.dp, vertical = 0.dp)
                            ) { Text("Continue") }
                        }
                    }
                }
            }
        }

        ItemKind.TOOL -> ToolCard(item)

        ItemKind.ERROR -> {
            Surface(
                color = Color(0xFF3B2220),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, ErrorColor.copy(alpha = 0.5f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                SelectionContainer {
                    Text(
                        item.text,
                        modifier = Modifier.padding(12.dp),
                        color = Color(0xFFFFB4AB),
                        fontSize = 14.sp,
                        lineHeight = 20.sp
                    )
                }
            }
        }
    }
}

@Composable
private fun ToolCard(item: ChatItem) {
    val clipboard = LocalClipboardManager.current
    var expanded by rememberSaveable(item.id) { mutableStateOf(false) }
    val statusLabel = when (item.toolStatus) {
        ToolStatus.RUNNING -> "chal raha hai…"
        ToolStatus.DONE -> "ho gaya"
        ToolStatus.ERROR -> "error"
        ToolStatus.STOPPED -> "ruka"
    }
    val statusColor = when (item.toolStatus) {
        ToolStatus.RUNNING -> OnSurfaceVariant
        ToolStatus.DONE -> Primary
        ToolStatus.ERROR, ToolStatus.STOPPED -> ErrorColor
    }

    Surface(
        color = SurfaceColor,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, Outline.copy(alpha = 0.6f)),
        modifier = Modifier.fillMaxWidth().clickable { expanded = !expanded }
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("$ ", fontFamily = FontFamily.Monospace, color = Primary, fontWeight = FontWeight.Bold)
                Text(
                    item.toolName,
                    modifier = Modifier.weight(1f),
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold,
                    color = OnBg,
                    fontSize = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(statusLabel, style = MaterialTheme.typography.labelSmall, color = statusColor)
            }
            if (item.toolInput.isNotBlank() && item.toolInput != "{}") {
                Text(
                    item.toolInput,
                    modifier = Modifier.padding(top = 4.dp),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    color = OnSurfaceVariant,
                    maxLines = if (expanded) 8 else 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (expanded && item.toolResult.isNotBlank()) {
                HorizontalDivider(color = Outline.copy(alpha = 0.5f), modifier = Modifier.padding(vertical = 8.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(
                        onClick = { clipboard.setText(AnnotatedString(item.toolResult)) },
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp)
                    ) { Text("Copy", style = MaterialTheme.typography.labelSmall) }
                }
                SelectionContainer {
                    Text(
                        item.toolResult,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        color = if (item.toolStatus == ToolStatus.ERROR) Color(0xFFFFB4AB) else OnBg,
                        modifier = Modifier
                            .heightIn(max = 260.dp)
                            .verticalScroll(rememberScrollState())
                    )
                }
            }
        }
    }
}

@Composable
private fun InputBar(
    value: String,
    onValueChange: (String) -> Unit,
    isRunning: Boolean,
    onSend: () -> Unit,
    onStop: () -> Unit
) {
    Surface(color = Bg) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 10.dp, end = 10.dp, top = 6.dp, bottom = 8.dp),
            verticalAlignment = Alignment.Bottom
        ) {
            OutlinedTextField(
                value = value,
                onValueChange = onValueChange,
                modifier = Modifier.weight(1f),
                placeholder = { Text("Code likhwao ya sawal poochho…") },
                maxLines = 5,
                shape = RoundedCornerShape(22.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = Primary,
                    unfocusedBorderColor = Outline,
                    cursorColor = Primary,
                    focusedContainerColor = SurfaceColor,
                    unfocusedContainerColor = SurfaceColor
                )
            )
            Spacer(Modifier.width(8.dp))
            FilledIconButton(
                onClick = { if (isRunning) onStop() else onSend() },
                enabled = isRunning || value.isNotBlank(),
                modifier = Modifier.size(52.dp),
                shape = CircleShape,
                colors = IconButtonDefaults.filledIconButtonColors(
                    containerColor = Primary,
                    contentColor = OnPrimary,
                    disabledContainerColor = SurfaceHigh,
                    disabledContentColor = OnSurfaceVariant
                )
            ) {
                if (isRunning) {
                    Box(
                        modifier = Modifier
                            .size(14.dp)
                            .clip(RoundedCornerShape(3.dp))
                            .background(OnBg)
                    )
                } else {
                    Icon(Icons.Default.Send, contentDescription = "Send", modifier = Modifier.size(22.dp))
                }
            }
        }
    }
}

/** Shows plain text, with ``` code fences shown as monospace blocks. */
@Composable
fun MarkdownText(text: String, modifier: Modifier = Modifier) {
    val clipboard = LocalClipboardManager.current
    val parts = remember(text) { text.split("```") }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        parts.forEachIndexed { index, part ->
            if (part.isEmpty()) return@forEachIndexed
            if (index % 2 == 1) {
                val newline = part.indexOf('\n')
                val info = if (newline in 0 until 24) part.substring(0, newline).trim() else ""
                val isInfo = info.isNotEmpty() && info.all { it.isLetterOrDigit() || it in "+#-_." }
                val code = if (newline >= 0 && isInfo) part.substring(newline + 1) else part
                Surface(color = CodeBg, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
                    Column {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            TextButton(
                                onClick = { clipboard.setText(AnnotatedString(code.trimEnd())) },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                            ) { Text("Copy", style = MaterialTheme.typography.labelSmall) }
                        }
                        SelectionContainer {
                            Text(
                                code.trimEnd(),
                                fontFamily = FontFamily.Monospace,
                                fontSize = 13.sp,
                                lineHeight = 19.sp,
                                color = Color(0xFFEDE6DC),
                                modifier = Modifier
                                    .horizontalScroll(rememberScrollState())
                                    .padding(start = 12.dp, end = 12.dp, bottom = 12.dp)
                            )
                        }
                    }
                }
            } else {
                val plain = part.trim()
                if (plain.isNotEmpty()) {
                    SelectionContainer {
                        Text(plain, color = OnBg, fontSize = 15.sp, lineHeight = 22.sp)
                    }
                }
            }
        }
    }
}

/** In-chat approval card for destructive tools (delete_file, run_command, overwrite write_file). */
@Composable
private fun ApprovalCard(approval: PendingApproval, onAnswer: (Boolean) -> Unit) {
    Surface(
        color = SurfaceColor,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, Primary.copy(alpha = 0.7f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                "Permission chahiye",
                style = MaterialTheme.typography.titleSmall,
                color = OnBg,
                fontWeight = FontWeight.SemiBold
            )
            Text(approval.toolName, fontFamily = FontFamily.Monospace, color = Primary, fontSize = 13.sp)
            Text(
                approval.inputJson,
                fontFamily = FontFamily.Monospace,
                fontSize = 12.sp,
                color = OnSurfaceVariant,
                maxLines = 6,
                overflow = TextOverflow.Ellipsis
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { onAnswer(false) },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(10.dp),
                    colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                        containerColor = SurfaceHigh,
                        contentColor = OnBg
                    )
                ) { Text("Deny") }
                Button(
                    onClick = { onAnswer(true) },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(10.dp)
                ) { Text("Allow") }
            }
        }
    }
}
