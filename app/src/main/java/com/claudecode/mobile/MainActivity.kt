package com.claudecode.mobile

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.viewmodel.compose.viewModel
import com.claudecode.mobile.ui.Bg
import com.claudecode.mobile.ui.ChatScreen
import com.claudecode.mobile.ui.ChatViewModel
import com.claudecode.mobile.ui.ClaudeCodeTheme
import com.claudecode.mobile.ui.FilesScreen
import com.claudecode.mobile.ui.ItemKind
import com.claudecode.mobile.ui.OnSurfaceVariant
import com.claudecode.mobile.ui.Primary
import com.claudecode.mobile.ui.SettingsScreen
import com.claudecode.mobile.ui.SurfaceColor
import com.claudecode.mobile.ui.ToolStatus

class MainActivity : ComponentActivity() {

    private val notifPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { /* denied: run still works */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestNotificationPermissionOnce()
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT)
        )
        setContent {
            ClaudeCodeTheme {
                AppRoot()
            }
        }
    }

    /** Android 13+: asks once on first open. If denied, runs continue without a notification. */
    private fun requestNotificationPermissionOnce() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
        val prefs = getSharedPreferences("ui_prefs", MODE_PRIVATE)
        if (prefs.getBoolean("notif_asked", false)) return
        prefs.edit().putBoolean("notif_asked", true).apply()
        try {
            notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } catch (_: Exception) {
        }
    }
}

@Composable
private fun AppRoot() {
    val vm: ChatViewModel = viewModel()
    val context = LocalContext.current
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var showExitConfirm by remember { mutableStateOf(false) }

    val tabs = listOf(
        Triple("Chat", Icons.Default.Send, 0),
        Triple("Files", Icons.Default.List, 1),
        Triple("Settings", Icons.Default.Settings, 2)
    )

    // Two-step Back: from Files/Settings go to Chat first. At Chat, Back exits (confirm if a run is active).
    BackHandler(enabled = tab != 0 || vm.uiState.isRunning) {
        if (tab != 0) {
            tab = 0
        } else {
            showExitConfirm = true
        }
    }

    if (showExitConfirm) {
        AlertDialog(
            onDismissRequest = { showExitConfirm = false },
            title = { Text("App band karein?") },
            text = { Text("Agent abhi chal raha hai. App band karne par bhi run background me chalta rahega.") },
            confirmButton = {
                TextButton(onClick = {
                    showExitConfirm = false
                    (context as? Activity)?.finish()
                }) { Text("Exit") }
            },
            dismissButton = {
                TextButton(onClick = { showExitConfirm = false }) { Text("Cancel") }
            }
        )
    }

    Scaffold(
        modifier = Modifier.fillMaxSize().imePadding(),
        containerColor = Bg,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        bottomBar = {
            NavigationBar(containerColor = SurfaceColor) {
                tabs.forEach { (label, icon: ImageVector, index) ->
                    NavigationBarItem(
                        selected = tab == index,
                        onClick = { tab = index },
                        icon = { Icon(icon, contentDescription = label) },
                        label = { Text(label) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = Primary,
                            selectedTextColor = Primary,
                            indicatorColor = Primary.copy(alpha = 0.16f),
                            unselectedIconColor = OnSurfaceVariant,
                            unselectedTextColor = OnSurfaceVariant
                        )
                    )
                }
            }
        }
    ) { inner ->
        Box(Modifier.padding(inner).fillMaxSize()) {
            when (tab) {
                0 -> ChatScreen(vm, onOpenSettings = { tab = 2 })
                1 -> FilesScreen(
                    workspace = vm.workspace,
                    refreshTrigger = vm.uiState.items.count {
                        it.kind == ItemKind.TOOL && it.toolStatus != ToolStatus.RUNNING
                    }
                )
                else -> SettingsScreen(vm)
            }
        }
    }
}
