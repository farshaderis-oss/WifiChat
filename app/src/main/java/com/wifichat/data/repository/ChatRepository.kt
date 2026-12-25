package com.wifichat.data.repository

import android.content.Context
import com.wifichat.data.db.ChatDatabase
import com.wifichat.data.db.MessageEntity
import com.wifichat.data.model.ChatMessageDto
import com.wifichat.data.model.FolderFileEntry
import com.wifichat.data.model.FolderManifest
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
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.OutputStream
import java.util.UUID
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Single source of truth coordinating Room persistence, AES-256-GCM encryption at rest,
 * encrypted single/multi-file/folder storage, streaming ZIP export, session/rate-limit state,
 * live logs, and real-time WebSocket event fan-out.
 */
class ChatRepository(context: Context) {
    private val appContext = context.applicationContext
    private val db = ChatDatabase.getInstance(appContext)
    private val dao = db.messageDao()

    val prefs = HostPreferences(appContext)
    val sessionManager = SessionManager()
    val rateLimiter = RateLimiter(maxFailures = 5, windowMillis = 60_000L)

    val hostClientId = "host-android"

    companion object {
        const val MAX_SINGLE_FILE_BYTES = 50L * 1024L * 1024L // 50 MB per file
        const val MAX_FOLDER_TOTAL_BYTES = 200L * 1024L * 1024L // 200 MB per folder/batch
        const val MAX_FOLDER_FILES = 250
        const val MAX_FOLDER_DEPTH = 8
    }

    private val jsonCodec = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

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
        if (existing.deleted || existing.type == "file" || existing.type == "folder") {
            return@withContext null
        }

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

        if (existing.type == "folder") {
            val manifest = parseManifestFromEntity(existing)
            manifest?.files?.forEach { entry ->
                deleteEncryptedFileQuietly(entry.fileId)
            }
        } else {
            existing.fileId?.let { deleteEncryptedFileQuietly(it) }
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
        File(encryptedFilesDir, "$fileId.enc").writeBytes(encryptedBytes)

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

    /**
     * Encrypts and stores one file belonging to a multi-file batch or folder upload.
     * Returns the FolderFileEntry metadata to include in the manifest.
     */
    suspend fun storeEncryptedBatchFile(
        rawRelativePath: String,
        originalFileName: String,
        mimeType: String,
        rawBytes: ByteArray
    ): FolderFileEntry = withContext(Dispatchers.IO) {
        val fileId = UUID.randomUUID().toString()
        val safeName = sanitizeFileName(originalFileName)
        val safeRelativePath = sanitizeRelativePath(rawRelativePath, safeName)
        val safeMime = mimeType.ifBlank { "application/octet-stream" }

        val encryptedBytes = AesGcmCrypto.encryptBytes(rawBytes, prefs.getEncryptionKey())
        File(encryptedFilesDir, "$fileId.enc").writeBytes(encryptedBytes)

        FolderFileEntry(
            fileId = fileId,
            relativePath = safeRelativePath,
            fileName = safeName,
            size = rawBytes.size.toLong(),
            mimeType = safeMime
        )
    }

    fun deleteEncryptedFileQuietly(fileId: String) {
        val safeId = fileId.replace(Regex("[^a-zA-Z0-9-]"), "")
        if (safeId.isBlank()) return
        val file = File(encryptedFilesDir, "$safeId.enc")
        if (file.exists()) {
            file.delete()
        }
    }

    /**
     * Persists the completed folder/batch manifest message in Room and broadcasts it via WS.
     */
    suspend fun finalizeFolderMessage(
        senderId: String,
        senderLabel: String,
        folderName: String,
        isBatch: Boolean,
        entries: List<FolderFileEntry>
    ): ChatMessageDto = withContext(Dispatchers.IO) {
        val folderId = UUID.randomUUID().toString()
        val messageId = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val cleanFolderName = sanitizeFileName(folderName).ifBlank {
            if (isBatch) "Files (${entries.size})" else "Folder"
        }
        val totalSize = entries.sumOf { it.size }

        val manifest = FolderManifest(
            folderId = folderId,
            folderName = cleanFolderName,
            isBatch = isBatch,
            totalFiles = entries.size,
            totalSize = totalSize,
            files = entries
        )
        val manifestJson = jsonCodec.encodeToString(manifest)
        val encryptedManifest = AesGcmCrypto.encryptText(manifestJson, prefs.getEncryptionKey())

        val entity = MessageEntity(
            id = messageId,
            senderId = senderId,
            senderLabel = senderLabel.ifBlank { "Client" }.take(32),
            type = "folder",
            content = encryptedManifest,
            fileId = folderId,
            fileName = cleanFolderName,
            fileSize = totalSize,
            fileMimeType = "application/zip",
            timestamp = now,
            editedAt = null,
            deleted = false
        )
        dao.insert(entity)

        val dto = entity.copy(content = manifestJson).toDto()
        _wsEvents.emit(WsEvent(event = "message_created", message = dto))
        addLog(
            "INFO",
            "${if (isBatch) "Batch" else "Folder"} stored ($cleanFolderName, ${entries.size} files, $totalSize B) from ${dto.senderLabel}"
        )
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

        val encFile = File(encryptedFilesDir, "$safeId.enc")
        if (!encFile.exists()) return@withContext null

        // Check standalone file message first
        val standalone = dao.getByFileId(safeId)
        if (standalone != null && standalone.type == "file") {
            val decrypted = AesGcmCrypto.decryptBytes(encFile.readBytes(), prefs.getEncryptionKey())
            return@withContext DecryptedFilePayload(
                fileName = standalone.fileName ?: "file.bin",
                mimeType = standalone.fileMimeType ?: "application/octet-stream",
                bytes = decrypted
            )
        }

        // Otherwise search inside active folder/batch manifests
        val folderMessages = dao.getActiveMessages().filter { it.type == "folder" }
        for (msg in folderMessages) {
            val manifest = parseManifestFromEntity(msg) ?: continue
            val entry = manifest.files.firstOrNull { it.fileId == safeId } ?: continue
            val decrypted = AesGcmCrypto.decryptBytes(encFile.readBytes(), prefs.getEncryptionKey())
            return@withContext DecryptedFilePayload(
                fileName = entry.fileName,
                mimeType = entry.mimeType,
                bytes = decrypted
            )
        }

        null
    }

    suspend fun loadFolderManifest(folderId: String): FolderManifest? = withContext(Dispatchers.IO) {
        val safeId = folderId.replace(Regex("[^a-zA-Z0-9-]"), "")
        if (safeId.isBlank()) return@withContext null
        val entity = dao.getByFileId(safeId) ?: return@withContext null
        if (entity.type != "folder" || entity.deleted) return@withContext null
        parseManifestFromEntity(entity)
    }

    /**
     * Streams a decrypted folder/batch directly into a ZIP OutputStream one file at a time
     * to keep memory usage bounded and prevent Zip Slip via sanitized relative paths.
     */
    suspend fun writeFolderZipToStream(
        folderId: String,
        outputStream: OutputStream
    ): FolderManifest? = withContext(Dispatchers.IO) {
        val manifest = loadFolderManifest(folderId) ?: return@withContext null
        val key = prefs.getEncryptionKey()
        val usedPaths = mutableSetOf<String>()

        ZipOutputStream(outputStream).use { zip ->
            zip.setLevel(Deflater.DEFAULT_COMPRESSION)
            for (entry in manifest.files) {
                val safeId = entry.fileId.replace(Regex("[^a-zA-Z0-9-]"), "")
                val encFile = File(encryptedFilesDir, "$safeId.enc")
                if (!encFile.exists()) continue

                val safePath = ensureUniqueZipPath(
                    sanitizeRelativePath(entry.relativePath, entry.fileName),
                    usedPaths
                )
                val decrypted = AesGcmCrypto.decryptBytes(encFile.readBytes(), key)

                val zipEntry = ZipEntry(safePath)
                zip.putNextEntry(zipEntry)
                zip.write(decrypted)
                zip.closeEntry()
            }
            zip.finish()
        }
        manifest
    }

    fun parseFolderManifest(jsonText: String): FolderManifest? {
        return try {
            jsonCodec.decodeFromString<FolderManifest>(jsonText)
        } catch (_: Exception) {
            null
        }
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

    private fun parseManifestFromEntity(entity: MessageEntity): FolderManifest? {
        return try {
            val plain = AesGcmCrypto.decryptText(entity.content, prefs.getEncryptionKey())
            jsonCodec.decodeFromString<FolderManifest>(plain)
        } catch (_: Exception) {
            null
        }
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

    fun sanitizeFileName(raw: String): String {
        val base = raw.substringAfterLast('/').substringAfterLast('\\').trim()
        val cleaned = base.replace(Regex("[\\r\\n\"<>|:*?\\u0000]"), "_")
            .trimEnd('.', ' ')
        return cleaned.ifBlank { "file_${System.currentTimeMillis()}.bin" }.take(120)
    }

    /**
     * Sanitizes a relative folder path against Path Traversal (../), null bytes,
     * Windows drive prefixes, and excessive nesting depth.
     */
    fun sanitizeRelativePath(rawPath: String, fallbackFileName: String): String {
        val normalized = rawPath
            .replace('\\', '/')
            .replace(Regex("^[a-zA-Z]:"), "")
            .trim()
            .trimStart('/')

        val segments = normalized
            .split('/')
            .map { seg ->
                seg.replace(Regex("[\\r\\n\"<>|:*?\\u0000]"), "_")
                    .trim()
                    .trimEnd('.', ' ')
                    .take(100)
            }
            .filter { it.isNotEmpty() && it != "." && it != ".." }
            .take(MAX_FOLDER_DEPTH + 1)

        return if (segments.isEmpty()) {
            sanitizeFileName(fallbackFileName)
        } else {
            segments.joinToString("/")
        }
    }

    private fun ensureUniqueZipPath(path: String, used: MutableSet<String>): String {
        if (used.add(path)) return path
        val dir = path.substringBeforeLast('/', "")
        val file = path.substringAfterLast('/')
        val base = file.substringBeforeLast('.', file)
        val ext = if ('.' in file) "." + file.substringAfterLast('.') else ""
        var counter = 2
        while (true) {
            val candidateName = "${base}_($counter)$ext"
            val candidate = if (dir.isEmpty()) candidateName else "$dir/$candidateName"
            if (used.add(candidate)) return candidate
            counter++
        }
    }
}
