package com.claudecode.mobile.ui

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.claudecode.mobile.agent.AgentRunBus
import com.claudecode.mobile.agent.AgentRunService
import com.claudecode.mobile.agent.Block
import com.claudecode.mobile.agent.ChatClient
import com.claudecode.mobile.agent.ChatMessage
import com.claudecode.mobile.agent.ModelInfo
import com.claudecode.mobile.agent.PendingApproval
import com.claudecode.mobile.agent.RunEvent
import com.claudecode.mobile.agent.Workspace
import com.claudecode.mobile.data.ApiKind
import com.claudecode.mobile.data.ChatStore
import com.claudecode.mobile.data.ProviderConfig
import com.claudecode.mobile.data.Providers
import com.claudecode.mobile.data.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class ItemKind { USER, ASSISTANT, TOOL, ERROR }
enum class ToolStatus { RUNNING, DONE, ERROR, STOPPED }

data class ChatItem(
    val id: String,
    val kind: ItemKind,
    val text: String = "",
    val toolName: String = "",
    val toolInput: String = "",
    val toolResult: String = "",
    val toolStatus: ToolStatus = ToolStatus.RUNNING,
    val interrupted: Boolean = false
)

data class ChatUiState(
    val items: List<ChatItem> = emptyList(),
    val input: String = "",
    val isRunning: Boolean = false
)

class ChatViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application
    private val settings = Settings(application)
    val workspace = Workspace(application)
    private val client = ChatClient()

    /** UI-only mapping and run state. Saved history lives in ChatStore (filesDir/chat.json). */
    private val toolItemIds = mutableMapOf<String, String>()
    private var activeAssistantId: String? = null
    private var idCounter = 0L
    private var lastUserMessage = ""
    private val deltaBuffer = StringBuilder()
    private var flushScheduled = false

    var uiState by mutableStateOf(ChatUiState())
        private set

    var activeConfig by mutableStateOf(settings.activeConfig())
        private set

    var pendingApproval by mutableStateOf<PendingApproval?>(null)
        private set

    // ---------- Settings drafts (hoisted so typed input survives tab switches) ----------

    var draftProviderId by mutableStateOf(Providers.ALL.first().id)
    var draftProviderKey by mutableStateOf("")
    var draftProviderModel by mutableStateOf("")
    var draftCustomName by mutableStateOf("")
    var draftCustomUrl by mutableStateOf("")
    var draftCustomKind by mutableStateOf(ApiKind.OPENAI)
    var draftCustomKey by mutableStateOf("")
    var draftCustomModel by mutableStateOf("")

    val hasApiKey: Boolean
        get() = activeConfig.apiKey.isNotBlank()

    init {
        initDrafts()
        restoreChat()
        observeBus()
    }

    private fun initDrafts() {
        val preset = Providers.find(activePresetId().orEmpty()) ?: Providers.ALL.first()
        draftProviderId = preset.id
        draftProviderKey = settings.keyFor(preset.id)
        draftProviderModel = settings.modelFor(preset.id)
        draftCustomName = settings.customName
        draftCustomUrl = settings.customUrl
        draftCustomKind = settings.customKind
        draftCustomKey = settings.keyFor(Providers.CUSTOM_ID)
        draftCustomModel = settings.modelFor(Providers.CUSTOM_ID)
    }

    /** Loads the saved history and marks an interrupted run so the user can Continue. */
    private fun restoreChat() {
        val stored = ChatStore.load(app)
        lastUserMessage = stored.lastUser
        val restored = ArrayList<ChatItem>()
        for (msg in stored.messages) {
            if (msg.role == "assistant") {
                for (b in msg.blocks) {
                    when (b) {
                        is Block.Text -> if (b.text.isNotEmpty()) {
                            restored.add(ChatItem(nextId(), ItemKind.ASSISTANT, text = b.text))
                        }
                        is Block.ToolUse -> {
                            val itemId = nextId()
                            toolItemIds[b.id] = itemId
                            restored.add(
                                ChatItem(
                                    id = itemId,
                                    kind = ItemKind.TOOL,
                                    toolName = b.name,
                                    toolInput = compactJson(b.input),
                                    toolStatus = ToolStatus.RUNNING
                                )
                            )
                        }
                        else -> Unit
                    }
                }
            } else {
                for (b in msg.blocks) {
                    when (b) {
                        is Block.Text -> if (b.text.isNotEmpty()) {
                            restored.add(ChatItem(nextId(), ItemKind.USER, text = b.text))
                        }
                        is Block.ToolResult -> {
                            val itemId = toolItemIds.remove(b.id)
                            if (itemId != null) {
                                val idx = restored.indexOfFirst { it.id == itemId }
                                if (idx >= 0) {
                                    restored[idx] = restored[idx].copy(
                                        toolResult = b.content,
                                        toolStatus = if (b.isError) ToolStatus.ERROR else ToolStatus.DONE
                                    )
                                }
                            } else {
                                restored.add(
                                    ChatItem(
                                        id = nextId(),
                                        kind = ItemKind.TOOL,
                                        toolName = b.name,
                                        toolInput = "",
                                        toolResult = b.content,
                                        toolStatus = if (b.isError) ToolStatus.ERROR else ToolStatus.DONE
                                    )
                                )
                            }
                        }
                        else -> Unit
                    }
                }
            }
        }
        val stillRunning = AgentRunBus.running.value
        if (stored.running && !stillRunning) {
            for (i in restored.indices) {
                val it = restored[i]
                if (it.kind == ItemKind.TOOL && it.toolStatus == ToolStatus.RUNNING) {
                    restored[i] = it.copy(toolStatus = ToolStatus.STOPPED)
                }
            }
            val last = restored.lastOrNull()
            if (last != null && last.kind == ItemKind.ASSISTANT) {
                restored[restored.lastIndex] = last.copy(interrupted = true)
            } else {
                restored.add(ChatItem(nextId(), ItemKind.ASSISTANT, interrupted = true))
            }
        }
        uiState = uiState.copy(items = restored, isRunning = stillRunning)
    }

    private fun observeBus() {
        viewModelScope.launch {
            AgentRunBus.events.collect { event ->
                when (event) {
                    is RunEvent.TextDelta -> onTextDelta(event.delta)
                    is RunEvent.ToolStart -> onToolStart(event.id, event.name, event.inputJson)
                    is RunEvent.ToolEnd -> onToolEnd(event.id, event.result, event.isError)
                    is RunEvent.Error -> {
                        flushDeltas()
                        activeAssistantId = null
                        addError(event.message)
                    }
                    is RunEvent.Done -> {
                        flushDeltas()
                        activeAssistantId = null
                        pendingApproval = null
                        toolItemIds.clear()
                        uiState = uiState.copy(
                            items = uiState.items.map {
                                if (it.kind == ItemKind.TOOL && it.toolStatus == ToolStatus.RUNNING) {
                                    it.copy(toolStatus = ToolStatus.STOPPED)
                                } else {
                                    it
                                }
                            },
                            isRunning = false
                        )
                    }
                }
            }
        }
        viewModelScope.launch {
            AgentRunBus.running.collect { running ->
                if (uiState.isRunning != running) {
                    uiState = uiState.copy(isRunning = running)
                }
            }
        }
        viewModelScope.launch {
            AgentRunBus.approval.collect { pendingApproval = it }
        }
    }

    // ---------- Settings ----------

    fun activePresetId(): String? =
        settings.active.takeIf { it.startsWith("provider:") }?.removePrefix("provider:")

    fun providerKey(id: String): String = settings.keyFor(id)

    fun providerModel(id: String): String = settings.modelFor(id)

    fun customName(): String = settings.customName

    fun customUrl(): String = settings.customUrl

    fun customKind(): ApiKind = settings.customKind

    fun customKey(): String = settings.keyFor(Providers.CUSTOM_ID)

    fun customModel(): String = settings.modelFor(Providers.CUSTOM_ID)

    /** Switches the provider chip and loads that provider's saved key/model into the drafts. */
    fun selectDraftProvider(id: String) {
        val preset = Providers.find(id) ?: return
        draftProviderId = preset.id
        draftProviderKey = settings.keyFor(preset.id)
        draftProviderModel = settings.modelFor(preset.id)
    }

    fun clearProviderKeyDraft() {
        settings.setKeyFor(draftProviderId, "")
        draftProviderKey = ""
        activeConfig = settings.activeConfig()
    }

    fun clearCustomKeyDraft() {
        settings.setKeyFor(Providers.CUSTOM_ID, "")
        draftCustomKey = ""
        activeConfig = settings.activeConfig()
    }

    fun saveProvider(providerId: String, key: String, model: String) {
        settings.setKeyFor(providerId, key.trim())
        settings.setModelFor(providerId, model.trim())
        settings.active = "provider:$providerId"
        activeConfig = settings.activeConfig()
    }

    fun saveCustom(name: String, url: String, kind: ApiKind, key: String, model: String) {
        settings.customName = name.trim()
        settings.customKind = kind
        val base = Providers.normalizeBase(kind, url, "")
        settings.customUrl = base
        draftCustomUrl = base
        settings.setKeyFor(Providers.CUSTOM_ID, key.trim())
        settings.setModelFor(Providers.CUSTOM_ID, model.trim())
        settings.active = "custom"
        activeConfig = settings.activeConfig()
    }

    suspend fun fetchModels(config: ProviderConfig): List<ModelInfo> =
        withContext(Dispatchers.IO) { client.fetchModels(config) }

    /** Sends one small request with the given config; errors carry the provider's message. */
    suspend fun testConnection(config: ProviderConfig): String =
        withContext(Dispatchers.IO) { client.testConnection(config) }

    /** Saved model list for a provider id (or [Providers.CUSTOM_ID]). */
    fun modelsFor(providerId: String): List<ModelInfo> = settings.catalogFor(providerId)

    fun saveModelCatalog(providerId: String, models: List<ModelInfo>) {
        settings.setCatalogFor(providerId, models)
    }

    /** Saved model list for the active provider/endpoint. */
    fun activeModels(): List<ModelInfo> {
        val current = settings.active
        val id = if (current == "custom") Providers.CUSTOM_ID else current.removePrefix("provider:")
        return settings.catalogFor(id)
    }

    /** Switch the active model without going to Settings. */
    fun switchModel(modelId: String) {
        if (modelId.isBlank()) return
        val current = settings.active
        val id = if (current == "custom") Providers.CUSTOM_ID else current.removePrefix("provider:")
        settings.setModelFor(id, modelId)
        activeConfig = settings.activeConfig()
    }

    // ---------- Chat ----------

    fun onInputChange(value: String) {
        uiState = uiState.copy(input = value)
    }

    fun send() {
        sendText(uiState.input)
    }

    /** Starts a run for [raw]. Every run goes through AgentRunService (one code path). */
    fun sendText(raw: String) {
        val text = raw.trim()
        if (text.isEmpty() || uiState.isRunning) return
        val config = settings.activeConfig()
        if (config.apiKey.isBlank()) {
            addError("Pehle Settings tab kholo aur apni API key daalo.")
            return
        }
        if (config.model.isBlank()) {
            addError("Pehle Settings tab mein model select karo.")
            return
        }
        flushNow()
        activeAssistantId = null
        lastUserMessage = text
        uiState = uiState.copy(
            items = uiState.items.map { if (it.interrupted) it.copy(interrupted = false) else it } +
                ChatItem(nextId(), ItemKind.USER, text = text),
            input = "",
            isRunning = true
        )
        try {
            AgentRunService.start(app, text)
        } catch (e: Exception) {
            uiState = uiState.copy(isRunning = false)
            addError("Background run shuru nahi hua: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    fun stop() {
        if (!uiState.isRunning) return
        try {
            AgentRunService.stop(app, clear = false)
        } catch (_: Exception) {
        }
        toolItemIds.clear()
        activeAssistantId = null
        flushNow()
        pendingApproval = null
        uiState = uiState.copy(
            items = uiState.items.map {
                if (it.kind == ItemKind.TOOL && it.toolStatus == ToolStatus.RUNNING) {
                    it.copy(toolStatus = ToolStatus.STOPPED)
                } else {
                    it
                }
            },
            isRunning = false
        )
    }

    fun answerApproval(id: String, allow: Boolean) {
        AgentRunBus.answerApproval(id, allow)
    }

    /** Re-sends the last user message after an interrupted run. */
    fun continueLast() {
        val text = lastUserMessage.ifBlank {
            uiState.items.lastOrNull { it.kind == ItemKind.USER }?.text.orEmpty()
        }
        if (text.isBlank()) return
        sendText(text)
    }

    fun newChat() {
        if (uiState.isRunning) {
            try {
                AgentRunService.stop(app, clear = true)
            } catch (_: Exception) {
                ChatStore.clear(app)
            }
        } else {
            ChatStore.clear(app)
        }
        deltaBuffer.clear()
        flushScheduled = false
        toolItemIds.clear()
        activeAssistantId = null
        lastUserMessage = ""
        pendingApproval = null
        uiState = ChatUiState()
    }

    // ---------- Event rendering (buffered ~50 ms so streaming stays smooth) ----------

    private fun onTextDelta(delta: String) {
        deltaBuffer.append(delta)
        if (!flushScheduled) {
            flushScheduled = true
            viewModelScope.launch {
                delay(50)
                flushDeltas()
            }
        }
    }

    private fun flushDeltas() {
        flushScheduled = false
        if (deltaBuffer.isEmpty()) return
        val delta = deltaBuffer.toString()
        deltaBuffer.clear()
        val active = activeAssistantId
        if (active == null) {
            val newId = nextId()
            activeAssistantId = newId
            uiState = uiState.copy(items = uiState.items + ChatItem(newId, ItemKind.ASSISTANT, text = delta))
        } else {
            uiState = uiState.copy(
                items = uiState.items.map { if (it.id == active) it.copy(text = it.text + delta) else it }
            )
        }
    }

    private fun flushNow() {
        flushDeltas()
    }

    private fun onToolStart(id: String, name: String, inputJson: String) {
        flushNow()
        activeAssistantId = null
        val itemId = nextId()
        toolItemIds[id] = itemId
        uiState = uiState.copy(
            items = uiState.items + ChatItem(
                id = itemId,
                kind = ItemKind.TOOL,
                toolName = name,
                toolInput = inputJson,
                toolStatus = ToolStatus.RUNNING
            )
        )
    }

    private fun onToolEnd(id: String, result: String, isError: Boolean) {
        val itemId = toolItemIds.remove(id) ?: return
        uiState = uiState.copy(
            items = uiState.items.map {
                if (it.id == itemId) {
                    it.copy(
                        toolResult = result,
                        toolStatus = if (isError) ToolStatus.ERROR else ToolStatus.DONE
                    )
                } else {
                    it
                }
            }
        )
    }

    private fun addError(message: String) {
        uiState = uiState.copy(items = uiState.items + ChatItem(nextId(), ItemKind.ERROR, text = message))
    }

    private fun compactJson(input: org.json.JSONObject): String {
        val s = input.toString()
        return if (s.length > 400) s.take(400) + "…" else s
    }

    private fun nextId(): String = "i${++idCounter}"

    override fun onCleared() {
        // Do not stop the run here: the foreground service keeps it alive in the background.
        client.cancel()
        super.onCleared()
    }
}
