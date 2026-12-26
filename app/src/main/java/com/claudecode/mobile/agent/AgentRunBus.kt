package com.claudecode.mobile.agent

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

data class PendingApproval(val id: String, val toolName: String, val inputJson: String)

sealed interface RunEvent {
    data class TextDelta(val delta: String) : RunEvent
    data class ToolStart(val id: String, val name: String, val inputJson: String) : RunEvent
    data class ToolEnd(val id: String, val result: String, val isError: Boolean) : RunEvent
    data class Error(val message: String) : RunEvent
    data class Done(val stopped: Boolean) : RunEvent
}

/**
 * Shared bridge between [AgentRunService] (which owns the run) and the UI.
 * Lives in the process; durable state is in filesDir/chat.json.
 */
object AgentRunBus {
    private val _running = MutableStateFlow(false)
    val running = _running.asStateFlow()

    private val _events = MutableSharedFlow<RunEvent>(extraBufferCapacity = 256)
    val events = _events.asSharedFlow()

    private val _approval = MutableStateFlow<PendingApproval?>(null)
    val approval = _approval.asStateFlow()

    fun emit(event: RunEvent) {
        _events.tryEmit(event)
    }

    fun setRunning(value: Boolean) {
        _running.value = value
    }

    private val lock = Any()
    private var seq = 0
    private var pendingId: String? = null
    private var pending: CompletableDeferred<Boolean>? = null

    suspend fun awaitApproval(toolName: String, inputJson: String): Boolean {
        val deferred = CompletableDeferred<Boolean>()
        val id: String
        synchronized(lock) {
            id = "apr${++seq}"
            pendingId = id
            pending = deferred
        }
        _approval.value = PendingApproval(id, toolName, inputJson)
        try {
            return deferred.await()
        } finally {
            synchronized(lock) {
                if (pendingId == id) {
                    pendingId = null
                    pending = null
                }
            }
            if (_approval.value?.id == id) _approval.value = null
        }
    }

    fun answerApproval(id: String, allow: Boolean) {
        val deferred: CompletableDeferred<Boolean>?
        synchronized(lock) {
            deferred = if (pendingId == id) pending else null
        }
        deferred?.complete(allow)
    }

    fun cancelApproval() {
        val deferred: CompletableDeferred<Boolean>?
        synchronized(lock) {
            deferred = pending
            pending = null
            pendingId = null
        }
        deferred?.complete(false)
        _approval.value = null
    }
}
