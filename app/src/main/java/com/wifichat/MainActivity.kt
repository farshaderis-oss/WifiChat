package com.wifichat

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Chat
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.core.content.ContextCompat
import com.wifichat.ui.ChatScreen
import com.wifichat.ui.HostSettingsScreen
import com.wifichat.ui.MainViewModel
import com.wifichat.ui.theme.AccentEmerald
import com.wifichat.ui.theme.WIFIChatTheme

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* Server runs regardless; notification shown if granted */ }

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestNotificationPermissionIfNeeded()

        setContent {
            val darkTheme by viewModel.darkTheme.collectAsState()
            val messages by viewModel.messages.collectAsState()
            val serverState by viewModel.serverState.collectAsState()
            val logs by viewModel.logs.collectAsState()
            val statusBanner by viewModel.statusBanner.collectAsState()
            val uploadProgress by viewModel.uploadProgress.collectAsState()
            val usingDefaultPwd by viewModel.usingDefaultPassword.collectAsState()

            val snackbarHostState = remember { SnackbarHostState() }
            var selectedTab by remember { mutableIntStateOf(0) }

            LaunchedEffect(statusBanner) {
                statusBanner?.let {
                    snackbarHostState.showSnackbar(it)
                    viewModel.dismissBanner()
                }
            }

            WIFIChatTheme(darkTheme = darkTheme) {
                Scaffold(
                    snackbarHost = { SnackbarHost(snackbarHostState) },
                    topBar = {
                        TopAppBar(
                            title = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Column {
                                        Text(
                                            text = "WIFIChat",
                                            fontWeight = FontWeight.Bold
                                        )
                                        Text(
                                            text = if (serverState.isRunning) {
                                                "● ${serverState.serverUrl} (${serverState.connectedClients} online)"
                                            } else {
                                                "○ Server offline"
                                            },
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (serverState.isRunning) {
                                                AccentEmerald
                                            } else {
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                            }
                                        )
                                    }
                                }
                            },
                            actions = {
                                IconButton(onClick = { viewModel.toggleTheme() }) {
                                    Icon(
                                        imageVector = if (darkTheme) Icons.Default.LightMode else Icons.Default.DarkMode,
                                        contentDescription = "Toggle theme"
                                    )
                                }
                            },
                            colors = TopAppBarDefaults.topAppBarColors(
                                containerColor = MaterialTheme.colorScheme.surface
                            )
                        )
                    },
                    bottomBar = {
                        NavigationBar {
                            NavigationBarItem(
                                selected = selectedTab == 0,
                                onClick = { selectedTab = 0 },
                                icon = { Icon(Icons.Default.Chat, contentDescription = "Chat") },
                                label = { Text("Chat") }
                            )
                            NavigationBarItem(
                                selected = selectedTab == 1,
                                onClick = { selectedTab = 1 },
                                icon = { Icon(Icons.Default.Settings, contentDescription = "Host") },
                                label = { Text("Host & Logs") }
                            )
                        }
                    }
                ) { innerPadding ->
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                    ) {
                        if (selectedTab == 0) {
                            ChatScreen(
                                messages = messages,
                                hostClientId = viewModel.repository.hostClientId,
                                darkTheme = darkTheme,
                                uploadProgress = uploadProgress,
                                parseFolderManifest = { json -> viewModel.repository.parseFolderManifest(json) },
                                onSend = viewModel::sendMessage,
                                onEdit = viewModel::editMessage,
                                onDelete = viewModel::deleteMessage,
                                onPickFiles = { uris -> viewModel.sendMultipleFilesFromUris(this@MainActivity, uris) },
                                onPickFolder = { uri -> viewModel.sendFolderFromTreeUri(this@MainActivity, uri) },
                                onCancelUpload = viewModel::cancelCurrentUpload,
                                onSaveFile = { fId, uri -> viewModel.exportDecryptedFile(this@MainActivity, fId, uri) },
                                onSaveFolderZip = { folderId, uri -> viewModel.exportFolderZip(this@MainActivity, folderId, uri) }
                            )
                        } else {
                            HostSettingsScreen(
                                serverState = serverState,
                                logs = logs,
                                usingDefaultPassword = usingDefaultPwd,
                                initialHostLabel = viewModel.repository.prefs.getHostLabel(),
                                onStartServer = viewModel::startServer,
                                onStopServer = viewModel::stopServer,
                                onRefreshIp = viewModel::refreshNetworkIp,
                                onUpdatePassword = viewModel::updatePassword,
                                onUpdatePort = viewModel::updatePort,
                                onUpdateHostLabel = viewModel::updateHostLabel,
                                onRevokeSessions = viewModel::revokeAllSessions,
                                onClearLogs = viewModel::clearLogs
                            )
                        }
                    }
                }
            }
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }
}
