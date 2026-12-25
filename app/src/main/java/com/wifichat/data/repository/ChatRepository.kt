package com.wifichat.data.repository

import android.content.Context
import com.wifichat.data.db.ChatDatabase
import com.wifichat.data.db.MessageEntity
import com.wifichat.data.model.ChatMessageDto
import com.wifichat.data.model.LogEntry
import com.wifichat.data.model.ServerState
import com.wifichat.data.model.WsEvent
import com.wifichat.security.AesGcmCrypto
import com.wifichat.security.HostPreferences
import com.wifichat.security.RateLimiter
import com.wifichat.security.SessionManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/**
 * Single source of truth coordinating Room persistence, AES-256-GCM encryption at rest,
 * encrypted file storage, session/rate-limit state, live logs, and real-time event fan-out.
 */
class ChatRepository(context: Context) {
    private val appContext = context.applicationContext
    private val db = ChatDatabase.getInstance(appContext)
    private val dao = db.messageDao()

    val prefs = HostPreferences(appContext)
    val sessionManager = SessionManager()
    val rateLimiter = RateLimiter(maxFailures = 5, windowMillis = 60_000L)

    val hostClientId = "host-android"

    private val encryptedFilesDir = File(appContext.filesDir, "wifichat_files").apply {
        if (!exists()) mkdirs()
    }

    private val _wsEvents = MutableSharedFlow<WsEvent>(extraBufferCapacity = 128)
    val wsEvents: SharedFlow<WsEvent> = _wsEvents.asSharedFlow()

    private val _serverState = MutableStateFlow(ServerState(port = prefs.getPort()))
    val serverState: StateFlow<ServerState> = _serverState.asStateFlow()

    private val _logs = MutableStateFlow<List<LogEntry>>(emptyList())
    val logs: StateFlow<List<LogEntry>> = _logs.asStateFlow()

    fun observeMessages(): Flow<List<ChatMessageDto>> {
        return dao.observeActiveMessages().map { list ->
            list.map { decryptEntity(it) }
        }
    }

    suspend fun getAllMessages(): List<ChatMessageDto> = withContext(Dispatchers.IO) {
        dao.getActiveMessages().map { decryptEntity(it) }
    }

    suspend fun getMessageById(id: String): ChatMessageDto? = withContext(Dispatchers.IO) {
        dao.getById(id)?.let { decryptEntity(it) }
    }

    suspend fun createTextOrCodeMessage(
        senderId: String,
        senderLabel: String,
        type: String,
        content: String
    ): ChatMessageDto = withContext(Dispatchers.IO) {
        val safeType = if (type == "code") "code" else "text"
        val id = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val key = prefs.getEncryptionKey()
        val encryptedContent = AesGcmCrypto.encryptText(content, key)

        val entity = MessageEntity(
            id = id,
            senderId = senderId,
            senderLabel = senderLabel.ifBlank { "Client" }.take(32),
            type = safeType,
            content = encryptedContent,
            timestamp = now,
            editedAt = null,
            deleted = false
        )
        dao.insert(entity)

        val dto = entity.copy(content = content).toDto()
        _wsEvents.emit(WsEvent(event = "message_created", message = dto))
        addLog("INFO", "Message saved & broadcast (${dto.type}, ${content.toByteArray().size} B) from ${dto.senderLabel}")
        dto
    }

    suspend fun updateMessage(
        id: String,
        newContent: String,
        newType: String? = null
    ): ChatMessageDto? = withContext(Dispatchers.IO) {
        val existing = dao.getById(id) ?: return@withContext null
        if (existing.deleted || existing.type == "file") return@withContext null

        val resolvedType = when (newType) {
            "code", "text" -> newType
            else -> existing.type
        }
        val editedAt = System.currentTimeMillis()
        val encrypted = AesGcmCrypto.encryptText(newContent, prefs.getEncryptionKey())
        val updatedRows = dao.updateContent(id, encrypted, resolvedType, editedAt)
        if (updatedRows == 0) return@withContext null

        val dto = existing.copy(
            content = newContent,
            type = resolvedType,
            editedAt = editedAt
        ).toDto()
        _wsEvents.emit(WsEvent(event = "message_updated", message = dto))
        addLog("INFO", "Message updated ($id)")
        dto
    }

    suspend fun deleteMessage(id: String): Boolean = withContext(Dispatchers.IO) {
        val existing = dao.getById(id) ?: return@withContext false
        if (existing.deleted) return@withContext false

        val deletedAt = System.currentTimeMillis()
        dao.softDelete(id, deletedAt)

        existing.fileId?.let { fileId ->
            val file = File(encryptedFilesDir, "$fileId.enc")
            if (file.exists()) file.delete()
        }

        _wsEvents.emit(WsEvent(event = "message_deleted", messageId = id))
        addLog("INFO", "Message deleted ($id)")
        true
    }

    suspend fun saveEncryptedFileAndCreateMessage(
        senderId: String,
        senderLabel: String,
        originalFileName: String,
        mimeType: String,
        rawBytes: ByteArray
    ): ChatMessageDto = withContext(Dispatchers.IO) {
        val fileId = UUID.randomUUID().toString()
        val messageId = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val sanitizedName = sanitizeFileName(originalFileName)
        val safeMime = mimeType.ifBlank { "application/octet-stream" }
        val key = prefs.getEncryptionKey()

        val encryptedBytes = AesGcmCrypto.encryptBytes(rawBytes, key)
        val outFile = File(encryptedFilesDir, "$fileId.enc")
        outFile.writeBytes(encryptedBytes)

        val encryptedCaption = AesGcmCrypto.encryptText(sanitizedName, key)
        val entity = MessageEntity(
            id = messageId,
            senderId = senderId,
            senderLabel = senderLabel.ifBlank { "Client" }.take(32),
            type = "file",
            content = encryptedCaption,
            fileId = fileId,
            fileName = sanitizedName,
            fileSize = rawBytes.size.toLong(),
            fileMimeType = safeMime,
            timestamp = now,
            editedAt = null,
            deleted = false
        )
        dao.insert(entity)

        val dto = entity.copy(content = sanitizedName).toDto()
        _wsEvents.emit(WsEvent(event = "message_created", message = dto))
        addLog("INFO", "Encrypted file stored (${dto.fileName}, ${dto.fileSize} B) from ${dto.senderLabel}")
        dto
    }

    data class DecryptedFilePayload(
        val fileName: String,
        val mimeType: String,
        val bytes: ByteArray
    )

    suspend fun loadDecryptedFile(fileId: String): DecryptedFilePayload? = withContext(Dispatchers.IO) {
        val safeId = fileId.replace(Regex("[^a-zA-Z0-9-]"), "")
        if (safeId.isBlank()) return@withContext null

        val entity = dao.getByFileId(safeId) ?: return@withContext null
        val encFile = File(encryptedFilesDir, "$safeId.enc")
        if (!encFile.exists()) return@withContext null

        val decrypted = AesGcmCrypto.decryptBytes(encFile.readBytes(), prefs.getEncryptionKey())
        DecryptedFilePayload(
            fileName = entity.fileName ?: "file.bin",
            mimeType = entity.fileMimeType ?: "application/octet-stream",
            bytes = decrypted
        )
    }

    suspend fun revokeAllSessions() {
        val count = sessionManager.revokeAll()
        updateServerState { it.copy(activeSessions = 0) }
        _wsEvents.emit(WsEvent(event = "session_revoked", detail = "All sessions revoked by host"))
        addLog("WARN", "Revoked all active sessions ($count)")
    }

    fun updateServerState(transform: (ServerState) -> ServerState) {
        _serverState.update(transform)
    }

    fun addLog(level: String, message: String) {
        val entry = LogEntry(
            timestamp = System.currentTimeMillis(),
            level = level,
            message = message
        )
        _logs.update { current ->
            (current + entry).takeLast(200)
        }
    }

    fun clearLogs() {
        _logs.value = emptyList()
    }

    private fun decryptEntity(entity: MessageEntity): ChatMessageDto {
        val plain = try {
            AesGcmCrypto.decryptText(entity.content, prefs.getEncryptionKey())
        } catch (_: Exception) {
            "[Decryption error]"
        }
        return entity.copy(content = plain).toDto()
    }

    private fun MessageEntity.toDto(): ChatMessageDto = ChatMessageDto(
        id = id,
        senderId = senderId,
        senderLabel = senderLabel,
        type = type,
        content = content,
        fileId = fileId,
        fileName = fileName,
        fileSize = fileSize,
        fileMimeType = fileMimeType,
        timestamp = timestamp,
        editedAt = editedAt,
        deleted = deleted
    )

    private fun sanitizeFileName(raw: String): String {
        val base = raw.substringAfterLast('/').substringAfterLast('\\').trim()
        val cleaned = base.replace(Regex("[\\r\\n\"<>|:*?]"), "_")
        return cleaned.ifBlank { "file_${System.currentTimeMillis()}.bin" }.take(120)
    }
}
