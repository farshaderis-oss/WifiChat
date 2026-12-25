package com.wifichat.ui

import android.app.Application
import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.wifichat.WIFIChatApp
import com.wifichat.data.model.ChatMessageDto
import com.wifichat.data.model.FolderFileEntry
import com.wifichat.data.model.LogEntry
import com.wifichat.data.model.ServerState
import com.wifichat.data.model.UploadProgress
import com.wifichat.data.repository.ChatRepository
import com.wifichat.network.NetworkUtils
import com.wifichat.security.SessionManager
import com.wifichat.service.ChatServerService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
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
    val pendingPairings: StateFlow<List<SessionManager.PairingRequest>> = repository.pendingPairings
    val approvedDevices: StateFlow<List<SessionManager.Session>> = repository.approvedDevices
    val pqcSelfTestPassed: StateFlow<Boolean?> = repository.pqcSelfTestPassed

    private val _darkTheme = MutableStateFlow(true)
    val darkTheme: StateFlow<Boolean> = _darkTheme.asStateFlow()

    private val _flagSecureEnabled = MutableStateFlow(repository.prefs.isFlagSecureEnabled())
    val flagSecureEnabled: StateFlow<Boolean> = _flagSecureEnabled.asStateFlow()

    private val _statusBanner = MutableStateFlow<String?>(null)
    val statusBanner: StateFlow<String?> = _statusBanner.asStateFlow()

    private val _uploadProgress = MutableStateFlow<UploadProgress?>(null)
    val uploadProgress: StateFlow<UploadProgress?> = _uploadProgress.asStateFlow()

    private val _usingDefaultPassword = MutableStateFlow(repository.prefs.isUsingDefaultPassword())
    val usingDefaultPassword: StateFlow<Boolean> = _usingDefaultPassword.asStateFlow()

    private var activeUploadJob: Job? = null

    init {
        refreshNetworkIp()
        viewModelScope.launch(Dispatchers.IO) {
            repository.runPqcSelfTest()
        }
    }

    fun toggleTheme() {
        _darkTheme.value = !_darkTheme.value
    }

    fun setFlagSecure(enabled: Boolean) {
        repository.prefs.setFlagSecureEnabled(enabled)
        _flagSecureEnabled.value = enabled
        showBanner(if (enabled) "FLAG_SECURE enabled (screenshots blocked)" else "FLAG_SECURE disabled")
    }

    fun runPqcSelfTest() {
        viewModelScope.launch(Dispatchers.IO) {
            val ok = repository.runPqcSelfTest()
            showBanner(if (ok) "PQC Hybrid Self-Test PASSED" else "PQC Self-Test FAILED")
        }
    }

    fun approvePairing(pairingId: String) {
        val session = repository.approvePairing(pairingId)
        if (session != null) {
            showBanner("Approved: ${session.clientLabel} (${session.channel})")
        }
    }

    fun rejectPairing(pairingId: String) {
        if (repository.rejectPairing(pairingId)) {
            showBanner("Pairing request rejected")
        }
    }

    fun revokeDevice(clientId: String) {
        viewModelScope.launch {
            repository.revokeDevice(clientId)
            showBanner("Device session revoked")
        }
    }

    fun updateTunnelUrl(url: String) {
        val trimmed = url.trim().trimEnd('/')
        if (trimmed.isNotEmpty() && !trimmed.startsWith("https://") && !trimmed.startsWith("http://")) {
            showBanner("Internet/DDNS URL must start with https:// or http://")
            return
        }
        repository.prefs.setTunnelUrl(trimmed)
        repository.updateServerState { it.copy(tunnelUrl = trimmed) }
        repository.addLog("INFO", "Custom Internet/DDNS URL updated: ${trimmed.ifBlank { "(cleared)" }}")
        viewModelScope.launch { repository.discoverAndConfigureInternet() }
        showBanner(if (trimmed.isBlank()) "Internet URL cleared" else "Internet URL saved")
    }

    fun updateRelayUrl(url: String) {
        val trimmed = url.trim().trimEnd('/')
        if (trimmed.isNotEmpty() && !trimmed.startsWith("https://") && !trimmed.startsWith("http://") && !trimmed.startsWith("wss://")) {
            showBanner("Relay URL must start with https://, http://, or wss://")
            return
        }
        repository.prefs.setRelayUrl(trimmed)
        repository.updateServerState { it.copy(relayUrl = trimmed) }
        repository.addLog("INFO", "Optional Relay URL updated: ${trimmed.ifBlank { "(cleared)" }}")
        viewModelScope.launch { repository.discoverAndConfigureInternet() }
        showBanner(if (trimmed.isBlank()) "Relay URL cleared" else "Relay URL saved")
    }

    fun toggleUpnpAutoForward(enabled: Boolean) {
        repository.prefs.setUpnpEnabled(enabled)
        repository.updateServerState { it.copy(upnpEnabled = enabled) }
        viewModelScope.launch {
            repository.discoverAndConfigureInternet()
        }
        showBanner(if (enabled) "UPnP/NAT-PMP auto port-forward enabled" else "UPnP/NAT-PMP disabled")
    }

    fun refreshInternetDiscovery() {
        viewModelScope.launch {
            repository.discoverAndConfigureInternet()
            showBanner("Network & Public IP refreshed")
        }
    }

    fun testExternalConnectivity() {
        viewModelScope.launch {
            val res = repository.testExternalConnectivity()
            showBanner(if (res.reachable) "External OK (${res.latencyMs}ms)" else "External unreachable — see diagnosis")
        }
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
        repository.updateServerState {
            it.copy(
                ipAddress = ip,
                port = repository.prefs.getPort(),
                tunnelUrl = repository.prefs.getTunnelUrl()
            )
        }
        repository.refreshPairingAndSessionLists()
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

    fun cancelCurrentUpload() {
        activeUploadJob?.cancel()
        activeUploadJob = null
        _uploadProgress.value = null
        showBanner("Upload canceled")
    }

    fun sendMultipleFilesFromUris(context: Context, uris: List<Uri>) {
        if (uris.isEmpty()) return
        if (uris.size > ChatRepository.MAX_FOLDER_FILES) {
            showBanner("Max ${ChatRepository.MAX_FOLDER_FILES} files per batch")
            return
        }

        activeUploadJob?.cancel()
        activeUploadJob = viewModelScope.launch {
            val storedEntries = mutableListOf<FolderFileEntry>()
            try {
                if (uris.size == 1) {
                    val uri = uris.first()
                    _uploadProgress.value = UploadProgress("Encrypting file...", 0, 1)
                    val (fileName, mimeType, bytes) = withContext(Dispatchers.IO) {
                        readUriBytes(context.contentResolver, uri)
                    }
                    repository.saveEncryptedFileAndCreateMessage(
                        senderId = repository.hostClientId,
                        senderLabel = repository.prefs.getHostLabel(),
                        originalFileName = fileName,
                        mimeType = mimeType,
                        rawBytes = bytes
                    )
                    showBanner("Encrypted & sent: $fileName")
                } else {
                    var totalBytes = 0L
                    _uploadProgress.value = UploadProgress("Sending ${uris.size} files...", 0, uris.size)
                    withContext(Dispatchers.IO) {
                        for ((index, uri) in uris.withIndex()) {
                            ensureActive()
                            val (fileName, mimeType, bytes) = readUriBytes(context.contentResolver, uri)
                            totalBytes += bytes.size.toLong()
                            if (totalBytes > ChatRepository.MAX_FOLDER_TOTAL_BYTES) {
                                throw IllegalArgumentException("Batch exceeds 200 MB limit")
                            }
                            val entry = repository.storeEncryptedBatchFile(
                                rawRelativePath = fileName,
                                originalFileName = fileName,
                                mimeType = mimeType,
                                rawBytes = bytes
                            )
                            storedEntries.add(entry)
                            _uploadProgress.value = UploadProgress(
                                label = "Encrypting ${index + 1}/${uris.size}: $fileName",
                                completedFiles = index + 1,
                                totalFiles = uris.size,
                                transferredBytes = totalBytes
                            )
                        }
                    }
                    repository.finalizeFolderMessage(
                        senderId = repository.hostClientId,
                        senderLabel = repository.prefs.getHostLabel(),
                        folderName = "Selected Files (${storedEntries.size})",
                        isBatch = true,
                        entries = storedEntries
                    )
                    showBanner("Sent ${storedEntries.size} files")
                }
            } catch (_: CancellationException) {
                storedEntries.forEach { repository.deleteEncryptedFileQuietly(it.fileId) }
            } catch (e: Exception) {
                storedEntries.forEach { repository.deleteEncryptedFileQuietly(it.fileId) }
                repository.addLog("ERROR", "Upload failed: ${e.message}")
                showBanner("Upload error: ${e.message}")
            } finally {
                _uploadProgress.value = null
                activeUploadJob = null
            }
        }
    }

    fun sendFolderFromTreeUri(context: Context, treeUri: Uri) {
        activeUploadJob?.cancel()
        activeUploadJob = viewModelScope.launch {
            val storedEntries = mutableListOf<FolderFileEntry>()
            try {
                val rootDoc = DocumentFile.fromTreeUri(context, treeUri)
                    ?: throw IllegalStateException("Cannot access selected folder")
                val rootName = rootDoc.name?.takeIf { it.isNotBlank() } ?: "SharedFolder"

                _uploadProgress.value = UploadProgress("Scanning $rootName...", 0, 1)

                val collected = mutableListOf<Pair<String, DocumentFile>>()
                withContext(Dispatchers.IO) {
                    collectFolderFiles(
                        doc = rootDoc,
                        currentPath = rootName,
                        depth = 0,
                        out = collected
                    )
                }

                if (collected.isEmpty()) {
                    throw IllegalStateException("Selected folder is empty")
                }

                var totalBytes = 0L
                val totalCount = collected.size
                _uploadProgress.value = UploadProgress("Sending $rootName (0/$totalCount)", 0, totalCount)

                withContext(Dispatchers.IO) {
                    val resolver = context.contentResolver
                    for ((index, pair) in collected.withIndex()) {
                        ensureActive()
                        val (relPath, fileDoc) = pair
                        val fileName = fileDoc.name ?: "file_${index + 1}.bin"
                        val mimeType = fileDoc.type ?: resolver.getType(fileDoc.uri) ?: "application/octet-stream"
                        val bytes = resolver.openInputStream(fileDoc.uri)?.use { it.readBytes() }
                            ?: throw IllegalStateException("Cannot read $fileName")
                        if (bytes.size.toLong() > ChatRepository.MAX_SINGLE_FILE_BYTES) {
                            throw IllegalArgumentException("'$fileName' exceeds 50 MB limit")
                        }
                        totalBytes += bytes.size.toLong()
                        if (totalBytes > ChatRepository.MAX_FOLDER_TOTAL_BYTES) {
                            throw IllegalArgumentException("Folder exceeds 200 MB limit")
                        }

                        val entry = repository.storeEncryptedBatchFile(
                            rawRelativePath = relPath,
                            originalFileName = fileName,
                            mimeType = mimeType,
                            rawBytes = bytes
                        )
                        storedEntries.add(entry)
                        _uploadProgress.value = UploadProgress(
                            label = "$rootName (${index + 1}/$totalCount)",
                            completedFiles = index + 1,
                            totalFiles = totalCount,
                            transferredBytes = totalBytes
                        )
                    }
                }

                repository.finalizeFolderMessage(
                    senderId = repository.hostClientId,
                    senderLabel = repository.prefs.getHostLabel(),
                    folderName = rootName,
                    isBatch = false,
                    entries = storedEntries
                )
                showBanner("Sent folder '$rootName' (${storedEntries.size} files)")
            } catch (_: CancellationException) {
                storedEntries.forEach { repository.deleteEncryptedFileQuietly(it.fileId) }
            } catch (e: Exception) {
                storedEntries.forEach { repository.deleteEncryptedFileQuietly(it.fileId) }
                repository.addLog("ERROR", "Folder upload failed: ${e.message}")
                showBanner("Folder error: ${e.message}")
            } finally {
                _uploadProgress.value = null
                activeUploadJob = null
            }
        }
    }

    private fun collectFolderFiles(
        doc: DocumentFile,
        currentPath: String,
        depth: Int,
        out: MutableList<Pair<String, DocumentFile>>
    ) {
        if (depth > ChatRepository.MAX_FOLDER_DEPTH) return
        if (out.size >= ChatRepository.MAX_FOLDER_FILES) {
            throw IllegalArgumentException("Folder exceeds ${ChatRepository.MAX_FOLDER_FILES} files limit")
        }
        val children = doc.listFiles()
        for (child in children) {
            val name = child.name ?: continue
            val childPath = "$currentPath/$name"
            if (child.isDirectory) {
                collectFolderFiles(child, childPath, depth + 1, out)
            } else if (child.isFile) {
                if (out.size >= ChatRepository.MAX_FOLDER_FILES) {
                    throw IllegalArgumentException("Folder exceeds ${ChatRepository.MAX_FOLDER_FILES} files limit")
                }
                out.add(childPath to child)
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

    fun exportFolderZip(context: Context, folderId: String, targetUri: Uri) {
        viewModelScope.launch {
            try {
                val manifest = withContext(Dispatchers.IO) {
                    val out = context.contentResolver.openOutputStream(targetUri)
                        ?: throw IllegalStateException("Cannot write ZIP file")
                    repository.writeFolderZipToStream(folderId, out)
                } ?: throw IllegalStateException("Folder not found")
                showBanner("Saved ZIP: ${manifest.folderName}.zip")
            } catch (e: Exception) {
                repository.addLog("ERROR", "ZIP export failed: ${e.message}")
                showBanner("ZIP export failed: ${e.message}")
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

    private fun readUriBytes(resolver: ContentResolver, uri: Uri): Triple<String, String, ByteArray> {
        val name = queryFileName(resolver, uri) ?: "file_${System.currentTimeMillis()}"
        val mime = resolver.getType(uri) ?: "application/octet-stream"
        val data = resolver.openInputStream(uri)?.use { it.readBytes() }
            ?: throw IllegalStateException("Cannot open selected file")
        if (data.size.toLong() > ChatRepository.MAX_SINGLE_FILE_BYTES) {
            throw IllegalArgumentException("'$name' exceeds 50 MB limit")
        }
        return Triple(name, mime, data)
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
