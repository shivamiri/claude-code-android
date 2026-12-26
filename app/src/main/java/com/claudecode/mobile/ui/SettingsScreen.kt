package com.claudecode.mobile.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextFieldColors
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.claudecode.mobile.agent.ModelInfo
import com.claudecode.mobile.data.ApiKind
import com.claudecode.mobile.data.ProviderConfig
import com.claudecode.mobile.data.Providers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(vm: ChatViewModel, modifier: Modifier = Modifier) {
    val scope = rememberCoroutineScope()
    val active = vm.activeConfig

    // Draft fields live in the ViewModel, so a typed but unsaved key survives tab switches.
    val providerId = vm.draftProviderId
    val providerKey = vm.draftProviderKey
    val providerModel = vm.draftProviderModel
    var providerModels by remember { mutableStateOf(vm.modelsFor(providerId)) }
    var providerLoading by remember { mutableStateOf(false) }
    var providerTesting by remember { mutableStateOf(false) }
    var providerMessage by remember { mutableStateOf<String?>(null) }
    var providerMessageIsError by remember { mutableStateOf(false) }
    var providerSaved by remember { mutableStateOf(false) }
    val preset = Providers.find(providerId) ?: Providers.ALL.first()

    val customName = vm.draftCustomName
    val customUrl = vm.draftCustomUrl
    val customKind = vm.draftCustomKind
    val customKey = vm.draftCustomKey
    val customModel = vm.draftCustomModel
    var customModels by remember { mutableStateOf(vm.modelsFor(Providers.CUSTOM_ID)) }
    var customLoading by remember { mutableStateOf(false) }
    var customTesting by remember { mutableStateOf(false) }
    var customMessage by remember { mutableStateOf<String?>(null) }
    var customMessageIsError by remember { mutableStateOf(false) }
    var customSaved by remember { mutableStateOf(false) }

    Column(modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text("Settings", fontWeight = FontWeight.Bold, fontSize = 18.sp) },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = Bg)
        )
        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // ---------- Active config banner ----------
            Surface(
                color = SurfaceColor,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, Outline.copy(alpha = 0.5f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("Abhi active", style = MaterialTheme.typography.labelSmall, color = OnSurfaceVariant)
                    Text(active.name, color = OnBg, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                    Text(
                        if (active.model.isBlank()) "Model set nahi hai" else "${active.model} · ${active.kind.label}",
                        style = MaterialTheme.typography.bodySmall,
                        color = OnSurfaceVariant,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // ---------- Section 1: provider API key ----------
            SectionTitle("1. Provider API key")
            Hint("Provider select karo, uski key daalo, phir Models fetch karke model select karo. Koi bhi model: Gemini, Grok, OpenRouter, Claude, etc.")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Providers.ALL.forEach { item ->
                    FilterChip(
                        selected = providerId == item.id,
                        onClick = {
                            vm.selectDraftProvider(item.id)
                            providerModels = vm.modelsFor(item.id)
                            providerMessage = null
                            providerSaved = false
                        },
                        label = { Text(item.name, color = OnBg) }
                    )
                }
            }
            OutlinedTextField(
                value = providerKey,
                onValueChange = { vm.draftProviderKey = it; providerSaved = false },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("${preset.name} API key") },
                placeholder = { Text(preset.keyHint) },
                visualTransformation = PasswordVisualTransformation(),
                shape = RoundedCornerShape(12.dp),
                colors = fieldColors()
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Hint("Key is phone par encrypted save hoti hai. Kisi ke saath share na karo.", Modifier.weight(1f))
                if (providerKey.isNotEmpty()) {
                    TextButton(onClick = {
                        vm.clearProviderKeyDraft()
                        providerMessage = null
                        providerSaved = false
                    }) { Text("Clear key") }
                }
            }
            FetchModelsButton(
                loading = providerLoading,
                enabled = providerKey.isNotBlank(),
                onClick = {
                    providerLoading = true
                    providerMessage = null
                    providerSaved = false
                    val p = preset
                    val key = providerKey.trim()
                    scope.launch {
                        try {
                            val list = vm.fetchModels(ProviderConfig(p.name, p.kind, p.baseUrl, key, providerModel))
                            providerModels = list
                            vm.saveModelCatalog(p.id, list)
                            providerMessageIsError = false
                            providerMessage = "${list.size} models mile aur save ho gaye. Neeche se select karo."
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            providerModels = emptyList()
                            providerMessageIsError = true
                            providerMessage = e.message ?: "Models fetch nahi hue."
                        } finally {
                            providerLoading = false
                        }
                    }
                }
            )
            OutlinedButton(
                onClick = {
                    providerTesting = true
                    providerMessage = null
                    val p = preset
                    val key = providerKey.trim()
                    val model = providerModel.trim()
                    scope.launch {
                        try {
                            val msg = vm.testConnection(ProviderConfig(p.name, p.kind, p.baseUrl, key, model))
                            providerMessageIsError = false
                            providerMessage = msg
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            providerMessageIsError = true
                            providerMessage = "Test fail: ${e.message ?: e.javaClass.simpleName}"
                        } finally {
                            providerTesting = false
                        }
                    }
                },
                enabled = providerKey.isNotBlank() && providerModel.isNotBlank() && !providerTesting && !providerLoading,
                modifier = Modifier.fillMaxWidth().height(46.dp),
                shape = RoundedCornerShape(12.dp)
            ) {
                if (providerTesting) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = Primary)
                    Spacer(Modifier.width(8.dp))
                    Text("Test ho raha hai…")
                } else {
                    Text("Test connection")
                }
            }
            MessageText(providerMessage, providerMessageIsError)
            if (providerModels.isNotEmpty()) {
                ModelPicker(providerModels, providerModel) {
                    vm.draftProviderModel = it
                    providerSaved = false
                }
            }
            OutlinedTextField(
                value = providerModel,
                onValueChange = { vm.draftProviderModel = it; providerSaved = false },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("Model ID") },
                placeholder = { Text("Models fetch karo ya ID likho") },
                shape = RoundedCornerShape(12.dp),
                colors = fieldColors()
            )
            Button(
                onClick = {
                    vm.saveProvider(preset.id, providerKey, providerModel)
                    providerSaved = true
                },
                enabled = providerKey.isNotBlank() && providerModel.isNotBlank(),
                modifier = Modifier.fillMaxWidth().height(48.dp),
                shape = RoundedCornerShape(12.dp)
            ) {
                Text(if (providerSaved) "Save ho gaya ✓" else "Save karo", fontWeight = FontWeight.SemiBold)
            }

            HorizontalDivider(color = Outline.copy(alpha = 0.6f), modifier = Modifier.padding(vertical = 4.dp))

            // ---------- Section 2: custom endpoint ----------
            SectionTitle("2. Custom endpoint")
            Hint("Apna koi bhi endpoint add karo: naam, URL, key. Models wahi endpoint se auto fetch honge.")
            OutlinedTextField(
                value = customName,
                onValueChange = { vm.draftCustomName = it; customSaved = false },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("Name") },
                placeholder = { Text("Mera endpoint") },
                shape = RoundedCornerShape(12.dp),
                colors = fieldColors()
            )
            OutlinedTextField(
                value = customUrl,
                onValueChange = { vm.draftCustomUrl = it; customSaved = false },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("URL") },
                placeholder = { Text("https://api.example.com/v1") },
                shape = RoundedCornerShape(12.dp),
                colors = fieldColors()
            )
            Text("API type", style = MaterialTheme.typography.labelMedium, color = OnSurfaceVariant)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ApiKind.entries.forEach { kind ->
                    FilterChip(
                        selected = customKind == kind,
                        onClick = {
                            vm.draftCustomKind = kind
                            customMessage = null
                            customSaved = false
                        },
                        label = { Text(kind.label, color = OnBg) }
                    )
                }
            }
            Hint("OpenAI-compatible zyada tar endpoints ke liye hota hai (OpenRouter, local server, etc.). Anthropic ya Gemini format bhi choose kar sakte ho.")
            OutlinedTextField(
                value = customKey,
                onValueChange = { vm.draftCustomKey = it; customSaved = false },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("API key") },
                placeholder = { Text("sk-...") },
                visualTransformation = PasswordVisualTransformation(),
                shape = RoundedCornerShape(12.dp),
                colors = fieldColors()
            )
            if (customKey.isNotEmpty()) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = {
                        vm.clearCustomKeyDraft()
                        customMessage = null
                        customSaved = false
                    }) { Text("Clear key") }
                }
            }
            FetchModelsButton(
                loading = customLoading,
                enabled = customUrl.isNotBlank() && customKey.isNotBlank(),
                onClick = {
                    val base = Providers.normalizeBase(customKind, customUrl, "")
                    if (base.isBlank()) {
                        customMessageIsError = true
                        customMessage = "Pehle endpoint URL daalo."
                    } else if (customKey.isBlank()) {
                        customMessageIsError = true
                        customMessage = "Pehle API key daalo."
                    } else {
                        vm.draftCustomUrl = base
                        customLoading = true
                        customMessage = null
                        customSaved = false
                        val kind = customKind
                        val name = customName.trim().ifEmpty { Providers.CUSTOM_DEFAULT_NAME }
                        val key = customKey.trim()
                        scope.launch {
                            try {
                                val list = vm.fetchModels(ProviderConfig(name, kind, base, key, customModel))
                                customModels = list
                                vm.saveModelCatalog(Providers.CUSTOM_ID, list)
                                customMessageIsError = false
                                customMessage = "${list.size} models mile aur save ho gaye. Neeche se select karo."
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                customModels = emptyList()
                                customMessageIsError = true
                                customMessage = e.message ?: "Models fetch nahi hue."
                            } finally {
                                customLoading = false
                            }
                        }
                    }
                }
            )
            OutlinedButton(
                onClick = {
                    val base = Providers.normalizeBase(customKind, customUrl, "")
                    if (base.isBlank()) {
                        customMessageIsError = true
                        customMessage = "Pehle endpoint URL daalo."
                    } else {
                        vm.draftCustomUrl = base
                        customTesting = true
                        customMessage = null
                        val kind = customKind
                        val name = customName.trim().ifEmpty { Providers.CUSTOM_DEFAULT_NAME }
                        val key = customKey.trim()
                        val model = customModel.trim()
                        scope.launch {
                            try {
                                val msg = vm.testConnection(ProviderConfig(name, kind, base, key, model))
                                customMessageIsError = false
                                customMessage = msg
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                customMessageIsError = true
                                customMessage = "Test fail: ${e.message ?: e.javaClass.simpleName}"
                            } finally {
                                customTesting = false
                            }
                        }
                    }
                },
                enabled = customUrl.isNotBlank() && customKey.isNotBlank() && customModel.isNotBlank() &&
                    !customTesting && !customLoading,
                modifier = Modifier.fillMaxWidth().height(46.dp),
                shape = RoundedCornerShape(12.dp)
            ) {
                if (customTesting) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = Primary)
                    Spacer(Modifier.width(8.dp))
                    Text("Test ho raha hai…")
                } else {
                    Text("Test connection")
                }
            }
            MessageText(customMessage, customMessageIsError)
            if (customModels.isNotEmpty()) {
                ModelPicker(customModels, customModel) {
                    vm.draftCustomModel = it
                    customSaved = false
                }
            }
            OutlinedTextField(
                value = customModel,
                onValueChange = { vm.draftCustomModel = it; customSaved = false },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("Model ID") },
                placeholder = { Text("Models fetch karo ya ID likho") },
                shape = RoundedCornerShape(12.dp),
                colors = fieldColors()
            )
            Button(
                onClick = {
                    vm.draftCustomUrl = Providers.normalizeBase(customKind, customUrl, "")
                    vm.saveCustom(customName, vm.draftCustomUrl, customKind, customKey, customModel)
                    customSaved = true
                },
                enabled = customUrl.isNotBlank() && customKey.isNotBlank() && customModel.isNotBlank(),
                modifier = Modifier.fillMaxWidth().height(48.dp),
                shape = RoundedCornerShape(12.dp)
            ) {
                Text(if (customSaved) "Save ho gaya ✓" else "Save karo", fontWeight = FontWeight.SemiBold)
            }

            HorizontalDivider(color = Outline.copy(alpha = 0.6f), modifier = Modifier.padding(vertical = 4.dp))

            SectionTitle("Workspace folder")
            Text(
                vm.workspace.root.absolutePath,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = OnSurfaceVariant
            )
            Hint("Agent isi folder mein files banata aur badalta hai. Files tab se dekh sakte ho.")
        }
    }
}

@Composable
private fun FetchModelsButton(loading: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        enabled = enabled && !loading,
        modifier = Modifier.fillMaxWidth().height(46.dp),
        shape = RoundedCornerShape(12.dp),
        colors = ButtonDefaults.buttonColors(containerColor = SurfaceHigh, contentColor = OnBg)
    ) {
        if (loading) {
            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = Primary)
            Spacer(Modifier.width(8.dp))
            Text("Models aa rahe hain…")
        } else {
            Text("Models fetch karo")
        }
    }
}

@Composable
private fun MessageText(message: String?, isError: Boolean) {
    if (message.isNullOrBlank()) return
    Text(
        message,
        style = MaterialTheme.typography.bodySmall,
        color = if (isError) Color(0xFFFFB4AB) else OnSurfaceVariant,
        lineHeight = 18.sp
    )
}

@Composable
private fun ModelPicker(models: List<ModelInfo>, selected: String, onSelect: (String) -> Unit) {
    var query by remember { mutableStateOf("") }
    val filtered = remember(models, query) {
        val q = query.trim()
        if (q.isEmpty()) models else models.filter { it.id.contains(q, true) || it.label.contains(q, true) }
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            placeholder = { Text("Model search karo") },
            shape = RoundedCornerShape(12.dp),
            colors = fieldColors()
        )
        Surface(
            color = SurfaceColor,
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, Outline.copy(alpha = 0.6f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            if (filtered.isEmpty()) {
                Text(
                    "Koi model match nahi hua.",
                    modifier = Modifier.padding(12.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = OnSurfaceVariant
                )
            } else {
                LazyColumn(modifier = Modifier.fillMaxWidth().height(200.dp)) {
                    items(filtered, key = { it.id }) { model ->
                        val isSelected = model.id == selected
                        Column {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(if (isSelected) Primary.copy(alpha = 0.16f) else Color.Transparent)
                                    .clickable { onSelect(model.id) }
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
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
private fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleSmall, color = OnBg, fontWeight = FontWeight.SemiBold)
}

@Composable
fun Hint(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        modifier = modifier,
        style = MaterialTheme.typography.bodySmall,
        color = OnSurfaceVariant,
        lineHeight = 18.sp
    )
}

@Composable
private fun fieldColors(): TextFieldColors = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = Primary,
    unfocusedBorderColor = Outline,
    cursorColor = Primary,
    focusedLabelColor = Primary,
    unfocusedLabelColor = OnSurfaceVariant,
    focusedContainerColor = SurfaceColor,
    unfocusedContainerColor = SurfaceColor,
    focusedTextColor = OnBg,
    unfocusedTextColor = OnBg
)
