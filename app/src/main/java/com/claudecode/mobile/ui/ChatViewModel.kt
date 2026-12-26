package com.claudecode.mobile.ui

import android.app.Application
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.claudecode.mobile.agent.AgentEngine
import com.claudecode.mobile.agent.AgentEvents
import com.claudecode.mobile.agent.AgentTools
import com.claudecode.mobile.agent.Block
import com.claudecode.mobile.agent.ChatApiException
import com.claudecode.mobile.agent.ChatClient
import com.claudecode.mobile.agent.ChatMessage
import com.claudecode.mobile.agent.ModelInfo
import com.claudecode.mobile.agent.Workspace
import com.claudecode.mobile.data.ApiKind
import com.claudecode.mobile.data.ProviderConfig
import com.claudecode.mobile.data.Providers
import com.claudecode.mobile.data.Settings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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
    val toolStatus: ToolStatus = ToolStatus.RUNNING
)

data class ChatUiState(
    val items: List<ChatItem> = emptyList(),
    val input: String = "",
    val isRunning: Boolean = false
)

class ChatViewModel(application: Application) : AndroidViewModel(application) {

    private val settings = Settings(application)
    val workspace = Workspace(application)
    private val client = ChatClient()
    private val engine = AgentEngine(AgentTools(workspace), client, workspace.root.absolutePath)

    /** Full conversation history, provider-neutral. Only touched on the main thread. */
    private val apiMessages = mutableListOf<ChatMessage>()
    private val main = Handler(Looper.getMainLooper())
    private val toolItemIds = mutableMapOf<String, String>()
    private var activeAssistantId: String? = null
    private var idCounter = 0L
    private var runId = 0
    private var job: Job? = null

    var uiState by mutableStateOf(ChatUiState())
        private set

    var activeConfig by mutableStateOf(settings.activeConfig())
        private set

    val hasApiKey: Boolean
        get() = activeConfig.apiKey.isNotBlank()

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

    fun saveProvider(providerId: String, key: String, model: String) {
        settings.setKeyFor(providerId, key.trim())
        settings.setModelFor(providerId, model.trim())
        settings.active = "provider:$providerId"
        activeConfig = settings.activeConfig()
    }

    fun saveCustom(name: String, url: String, kind: ApiKind, key: String, model: String) {
        settings.customName = name.trim()
        settings.customKind = kind
        settings.customUrl = Providers.normalizeBase(kind, url, "")
        settings.setKeyFor(Providers.CUSTOM_ID, key.trim())
        settings.setModelFor(Providers.CUSTOM_ID, model.trim())
        settings.active = "custom"
        activeConfig = settings.activeConfig()
    }

    suspend fun fetchModels(config: ProviderConfig): List<ModelInfo> =
        withContext(Dispatchers.IO) { client.fetchModels(config) }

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
        val text = uiState.input.trim()
        if (text.isEmpty() || uiState.isRunning) return
        val config = settings.activeConfig()
        if (config.apiKey.isBlank()) {
            uiState = uiState.copy(
                items = uiState.items + ChatItem(nextId(), ItemKind.ERROR, text = "Pehle Settings tab kholo aur apni API key daalo.")
            )
            return
        }
        if (config.model.isBlank()) {
            uiState = uiState.copy(
                items = uiState.items + ChatItem(nextId(), ItemKind.ERROR, text = "Pehle Settings tab mein model select karo.")
            )
            return
        }

        val myRun = ++runId
        uiState = uiState.copy(
            items = uiState.items + ChatItem(nextId(), ItemKind.USER, text = text),
            input = "",
            isRunning = true
        )
        activeAssistantId = null

        val events = object : AgentEvents {
            override fun onTextDelta(delta: String) = post(myRun) {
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

            override fun onToolStart(id: String, name: String, inputJson: String) = post(myRun) {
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

            override fun onToolEnd(id: String, result: String, isError: Boolean) = post(myRun) {
                val itemId = toolItemIds.remove(id) ?: return@post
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
        }

        job = viewModelScope.launch {
            try {
                engine.run(config, apiMessages, text, events)
            } catch (e: CancellationException) {
                // stop() already updated the UI
            } catch (e: ChatApiException) {
                post(myRun) {
                    activeAssistantId = null
                    uiState = uiState.copy(
                        items = uiState.items + ChatItem(nextId(), ItemKind.ERROR, text = e.message ?: "API error")
                    )
                }
            } catch (e: Exception) {
                post(myRun) {
                    activeAssistantId = null
                    uiState = uiState.copy(
                        items = uiState.items + ChatItem(
                            nextId(),
                            ItemKind.ERROR,
                            text = "Kuch galat ho gaya: ${e.message ?: e.javaClass.simpleName}"
                        )
                    )
                }
            } finally {
                if (myRun == runId) {
                    post(myRun) {
                        activeAssistantId = null
                        uiState = uiState.copy(isRunning = false)
                    }
                }
            }
        }
    }

    fun stop() {
        if (!uiState.isRunning) return
        runId++
        client.cancel()
        job?.cancel()
        toolItemIds.clear()
        activeAssistantId = null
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

    fun newChat() {
        if (uiState.isRunning) stop()
        runId++
        job = null
        apiMessages.clear()
        toolItemIds.clear()
        activeAssistantId = null
        uiState = ChatUiState()
    }

    private fun post(forRun: Int, block: () -> Unit) {
        main.post {
            if (forRun == runId) block()
        }
    }

    private fun nextId(): String = "i${++idCounter}"

    override fun onCleared() {
        client.cancel()
        super.onCleared()
    }
}
