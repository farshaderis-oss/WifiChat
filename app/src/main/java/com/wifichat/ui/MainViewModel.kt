package com.wifichat.ui

import android.app.Application
import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.wifichat.WIFIChatApp
import com.wifichat.data.model.ChatMessageDto
import com.wifichat.data.model.LogEntry
import com.wifichat.data.model.ServerState
import com.wifichat.network.NetworkUtils
import com.wifichat.service.ChatServerService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as WIFIChatApp
    val repository = app.repository

    val messages: StateFlow<List<ChatMessageDto>> = repository.observeMessages()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val serverState: StateFlow<ServerState> = repository.serverState
    val logs: StateFlow<List<LogEntry>> = repository.logs

    private val _darkTheme = MutableStateFlow(true)
    val darkTheme: StateFlow<Boolean> = _darkTheme.asStateFlow()

    private val _statusBanner = MutableStateFlow<String?>(null)
    val statusBanner: StateFlow<String?> = _statusBanner.asStateFlow()

    private val _usingDefaultPassword = MutableStateFlow(repository.prefs.isUsingDefaultPassword())
    val usingDefaultPassword: StateFlow<Boolean> = _usingDefaultPassword.asStateFlow()

    init {
        refreshNetworkIp()
    }

    fun toggleTheme() {
        _darkTheme.value = !_darkTheme.value
    }

    fun startServer() {
        ChatServerService.start(app)
        refreshNetworkIp()
    }

    fun stopServer() {
        ChatServerService.stop(app)
    }

    fun restartServer() {
        ChatServerService.restart(app)
        refreshNetworkIp()
    }

    fun refreshNetworkIp() {
        val ip = NetworkUtils.getLocalIpv4Address()
        repository.updateServerState { it.copy(ipAddress = ip, port = repository.prefs.getPort()) }
    }

    fun sendMessage(content: String, type: String) {
        if (content.isEmpty()) return
        viewModelScope.launch {
            repository.createTextOrCodeMessage(
                senderId = repository.hostClientId,
                senderLabel = repository.prefs.getHostLabel(),
                type = type,
                content = content
            )
        }
    }

    fun editMessage(id: String, newContent: String, type: String) {
        if (newContent.isEmpty()) return
        viewModelScope.launch {
            val updated = repository.updateMessage(id, newContent, type)
            if (updated == null) {
                showBanner("Unable to edit message")
            }
        }
    }

    fun deleteMessage(id: String) {
        viewModelScope.launch {
            repository.deleteMessage(id)
        }
    }

    fun sendFileFromUri(context: Context, uri: Uri) {
        viewModelScope.launch {
            try {
                val (fileName, mimeType, bytes) = withContext(Dispatchers.IO) {
                    val resolver = context.contentResolver
                    val name = queryFileName(resolver, uri) ?: "file_${System.currentTimeMillis()}"
                    val mime = resolver.getType(uri) ?: "application/octet-stream"
                    val data = resolver.openInputStream(uri)?.use { it.readBytes() }
                        ?: throw IllegalStateException("Cannot open selected file")
                    if (data.size > 50 * 1024 * 1024) {
                        throw IllegalArgumentException("File exceeds 50 MB limit")
                    }
                    Triple(name, mime, data)
                }
                repository.saveEncryptedFileAndCreateMessage(
                    senderId = repository.hostClientId,
                    senderLabel = repository.prefs.getHostLabel(),
                    originalFileName = fileName,
                    mimeType = mimeType,
                    rawBytes = bytes
                )
                showBanner("Encrypted & sent: $fileName")
            } catch (e: Exception) {
                repository.addLog("ERROR", "File upload failed: ${e.message}")
                showBanner("File error: ${e.message}")
            }
        }
    }

    fun exportDecryptedFile(context: Context, fileId: String, targetUri: Uri) {
        viewModelScope.launch {
            try {
                val payload = repository.loadDecryptedFile(fileId)
                    ?: throw IllegalStateException("File not found")
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(targetUri)?.use { out ->
                        out.write(payload.bytes)
                    } ?: throw IllegalStateException("Cannot write destination file")
                }
                showBanner("Saved: ${payload.fileName}")
            } catch (e: Exception) {
                repository.addLog("ERROR", "File save failed: ${e.message}")
                showBanner("Save failed: ${e.message}")
            }
        }
    }

    fun updatePassword(newPassword: String) {
        if (newPassword.length < 4) {
            showBanner("Password must be at least 4 characters")
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            repository.prefs.setPassword(newPassword)
            _usingDefaultPassword.value = repository.prefs.isUsingDefaultPassword()
            repository.addLog("INFO", "Host password hash updated (PBKDF2-HMAC-SHA256)")
            showBanner("Password updated successfully")
        }
    }

    fun updatePort(portText: String) {
        val port = portText.toIntOrNull()
        if (port == null || port !in 1024..65535) {
            showBanner("Port must be between 1024 and 65535")
            return
        }
        repository.prefs.setPort(port)
        repository.updateServerState { it.copy(port = port) }
        repository.addLog("INFO", "Configured server port: $port")
        if (serverState.value.isRunning) {
            restartServer()
            showBanner("Port changed to $port (restarting server)")
        } else {
            showBanner("Port saved: $port")
        }
    }

    fun updateHostLabel(label: String) {
        repository.prefs.setHostLabel(label)
        showBanner("Host label updated")
    }

    fun revokeAllSessions() {
        viewModelScope.launch {
            repository.revokeAllSessions()
            showBanner("All client sessions revoked")
        }
    }

    fun clearLogs() {
        repository.clearLogs()
    }

    fun dismissBanner() {
        _statusBanner.value = null
    }

    private fun showBanner(msg: String) {
        _statusBanner.value = msg
    }

    private fun queryFileName(resolver: ContentResolver, uri: Uri): String? {
        return try {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) cursor.getString(idx) else null
                } else null
            }
        } catch (_: Exception) {
            null
        }
    }
}
