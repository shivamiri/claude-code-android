package com.claudecode.mobile.agent

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.claudecode.mobile.MainActivity
import com.claudecode.mobile.R
import com.claudecode.mobile.data.ChatStore
import com.claudecode.mobile.data.Settings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Started foreground service that owns one agent run, so the run keeps going when the
 * activity is backgrounded or destroyed. Publishes events through [AgentRunBus].
 */
class AgentRunService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val client = ChatClient()
    private lateinit var workspace: Workspace
    private var job: Job? = null
    private var running = false

    @Volatile
    private var clearOnCancel = false
    private var lastUser = ""
    private var pendingStart: String? = null

    override fun onCreate() {
        super.onCreate()
        workspace = Workspace(applicationContext)
        createChannel()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val text = intent.getStringExtra(EXTRA_MESSAGE).orEmpty()
                if (running) {
                    // Old run is still stopping (for example right after New chat): start this one as soon as it ends.
                    pendingStart = text
                    AgentRunBus.cancelApproval()
                    client.cancel()
                    job?.cancel()
                    return START_NOT_STICKY
                }
                running = true
                clearOnCancel = false
                startForegroundCompat("Waiting for model...")
                AgentRunBus.setRunning(true)
                job = scope.launch { runAgent(text) }
            }

            ACTION_STOP, ACTION_CLEAR -> {
                clearOnCancel = intent.action == ACTION_CLEAR
                if (clearOnCancel) ChatStore.clear(applicationContext)
                AgentRunBus.cancelApproval()
                client.cancel()
                val active = job?.isActive == true
                job?.cancel()
                if (!active) finishRun()
            }

            else -> stopSelf()
        }
        return START_NOT_STICKY
    }

    private suspend fun runAgent(userText: String) {
        val ctx = applicationContext
        val settings = Settings(ctx)
        val config = settings.activeConfig()
        val stored = ChatStore.load(ctx)
        val messages = stored.messages.toMutableList()
        lastUser = userText.ifBlank { stored.lastUser }
        val engine = AgentEngine(AgentTools(workspace), client, workspace.root.absolutePath)

        val events = object : AgentEvents {
            override fun onTextDelta(delta: String) {
                AgentRunBus.emit(RunEvent.TextDelta(delta))
            }

            override fun onToolStart(id: String, name: String, inputJson: String) {
                updateNotification(stepLabel(name))
                AgentRunBus.emit(RunEvent.ToolStart(id, name, inputJson))
            }

            override fun onToolEnd(id: String, result: String, isError: Boolean) {
                updateNotification("Waiting for model...")
                AgentRunBus.emit(RunEvent.ToolEnd(id, result, isError))
            }

            override suspend fun requestApproval(toolName: String, inputJson: String): Boolean {
                updateNotification("Tool approval ka intezaar...")
                val ok = AgentRunBus.awaitApproval(toolName, inputJson)
                updateNotification(if (ok) stepLabel(toolName) else "Waiting for model...")
                return ok
            }

            override fun onMessagesChanged(messages: List<ChatMessage>) {
                ChatStore.save(ctx, messages, running = true, lastUser = lastUser)
            }
        }

        try {
            engine.run(config, messages, userText, events)
            ChatStore.save(ctx, messages, running = false, lastUser = lastUser)
            AgentRunBus.emit(RunEvent.Done(stopped = false))
        } catch (e: CancellationException) {
            if (clearOnCancel) {
                ChatStore.clear(ctx)
            } else {
                ChatStore.save(ctx, messages, running = false, lastUser = lastUser)
            }
            AgentRunBus.emit(RunEvent.Done(stopped = true))
            throw e
        } catch (e: ChatApiException) {
            ChatStore.save(ctx, messages, running = false, lastUser = lastUser)
            AgentRunBus.emit(RunEvent.Error(e.message ?: "API error"))
            AgentRunBus.emit(RunEvent.Done(stopped = true))
        } catch (e: Exception) {
            ChatStore.save(ctx, messages, running = false, lastUser = lastUser)
            AgentRunBus.emit(RunEvent.Error("Kuch galat ho gaya: ${e.message ?: e.javaClass.simpleName}"))
            AgentRunBus.emit(RunEvent.Done(stopped = true))
        } finally {
            withContext(NonCancellable) { finishRun() }
        }
    }

    private fun finishRun() {
        AgentRunBus.cancelApproval()
        running = false
        job = null
        val next = pendingStart
        pendingStart = null
        if (next != null) {
            clearOnCancel = false
            running = true
            startForegroundCompat("Waiting for model...")
            AgentRunBus.setRunning(true)
            job = scope.launch { runAgent(next) }
            return
        }
        AgentRunBus.setRunning(false)
        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (_: Exception) {
        }
        stopSelf()
    }

    private fun stepLabel(toolName: String): String = when (toolName) {
        "read_file" -> "Reading file..."
        "write_file" -> "Writing file..."
        "edit_file" -> "Editing file..."
        "list_files" -> "Listing files..."
        "delete_file" -> "Deleting file..."
        "run_command" -> "Running command..."
        else -> "Running $toolName..."
    }

    private fun createChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(CHANNEL_ID, "Agent run", NotificationManager.IMPORTANCE_LOW)
        channel.description = "Agent chalne par dikhne wali notification"
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(text: String): Notification {
        val open = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val openPending = PendingIntent.getActivity(
            this, 0, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stop = Intent(this, AgentRunService::class.java).setAction(ACTION_STOP)
        val stopPending = PendingIntent.getService(
            this, 1, stop, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("Agent working")
            .setContentText(text)
            .setContentIntent(openPending)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, "Stop", stopPending)
            .build()
    }

    private fun startForegroundCompat(text: String) {
        val notification = buildNotification(text)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun updateNotification(text: String) {
        try {
            val manager = getSystemService(NotificationManager::class.java) ?: return
            manager.notify(NOTIFICATION_ID, buildNotification(text))
        } catch (_: Exception) {
            // Notification permission denied: the run still continues without a visible notification.
        }
    }

    override fun onDestroy() {
        AgentRunBus.cancelApproval()
        AgentRunBus.setRunning(false)
        running = false
        client.cancel()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "agent_run"
        private const val NOTIFICATION_ID = 4201
        const val ACTION_START = "com.claudecode.mobile.action.AGENT_START"
        const val ACTION_STOP = "com.claudecode.mobile.action.AGENT_STOP"
        const val ACTION_CLEAR = "com.claudecode.mobile.action.AGENT_CLEAR"
        const val EXTRA_MESSAGE = "message"

        fun start(context: Context, text: String) {
            val intent = Intent(context, AgentRunService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_MESSAGE, text)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context, clear: Boolean = false) {
            val intent = Intent(context, AgentRunService::class.java)
                .setAction(if (clear) ACTION_CLEAR else ACTION_STOP)
            context.startService(intent)
        }
    }
}
