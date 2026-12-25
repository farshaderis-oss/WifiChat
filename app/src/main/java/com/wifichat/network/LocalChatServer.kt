package com.wifichat.network

import android.content.Context
import com.wifichat.data.model.AuthStatusResponse
import com.wifichat.data.model.ChatMessageDto
import com.wifichat.data.model.CreateMessageRequest
import com.wifichat.data.model.ErrorResponse
import com.wifichat.data.model.FolderFileEntry
import com.wifichat.data.model.LoginRequest
import com.wifichat.data.model.NetworkConfigResponse
import com.wifichat.data.model.PairingPendingResponse
import com.wifichat.data.model.PairingStatusResponse
import com.wifichat.data.model.UpdateMessageRequest
import com.wifichat.data.model.WsClientPayload
import com.wifichat.data.model.WsEvent
import com.wifichat.data.repository.ChatRepository
import com.wifichat.security.PostQuantumCryptoManager
import com.wifichat.security.SessionManager
import io.ktor.http.ContentDisposition
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.PartData
import io.ktor.http.content.forEachPart
import io.ktor.http.content.streamProvider
import io.ktor.http.withCharset
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.call
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.cio.CIOApplicationEngine
import io.ktor.server.engine.embeddedServer
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.defaultheaders.DefaultHeaders
import io.ktor.server.plugins.origin
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.request.header
import io.ktor.server.request.receive
import io.ktor.server.request.receiveMultipart
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondOutputStream
import io.ktor.server.response.respondText
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.routing
import io.ktor.server.websocket.DefaultWebSocketServerSession
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.pingPeriod
import io.ktor.server.websocket.timeout
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap

/**
 * Embedded Ktor CIO HTTP + WebSocket server bound strictly to 0.0.0.0.
 * v2 adds hardened security headers (CSP), network config endpoint,
 * Mutual Device Pairing & Approval with 6-digit SAS code (X25519 + ML-KEM-768),
 * and targeted per-device WebSocket revocation.
 */
class LocalChatServer(
    private val context: Context,
    private val repository: ChatRepository
) {
    companion object {
        const val SESSION_COOKIE_NAME = "wifichat_session"
        private const val MAX_TEXT_BYTES = 5 * 1024 * 1024
    }

    private val jsonCodec = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = false
    }

    private var serverEngine: CIOApplicationEngine? = null
    private var serverScope: CoroutineScope? = null
    private var broadcastJob: Job? = null

    private val activeSockets = ConcurrentHashMap<String, Pair<SessionManager.Session, DefaultWebSocketServerSession>>()

    @Synchronized
    fun start(port: Int) {
        if (serverEngine != null) return

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        serverScope = scope

        val ip = NetworkUtils.getLocalIpv4Address()
        repository.updateServerState {
            it.copy(
                isRunning = false,
                ipAddress = ip,
                port = port,
                tunnelUrl = repository.prefs.getTunnelUrl(),
                lastError = null
            )
        }

        // Run live PQC self-test on server boot
        scope.launch {
            repository.runPqcSelfTest()
        }

        try {
            val engine = embeddedServer(CIO, host = "0.0.0.0", port = port) {
                install(DefaultHeaders) {
                    header("X-Content-Type-Options", "nosniff")
                    header("X-Frame-Options", "DENY")
                    header("Referrer-Policy", "no-referrer")
                    header("Cache-Control", "no-store")
                    header(
                        "Content-Security-Policy",
                        "default-src 'self'; connect-src 'self' ws: wss: http: https:; style-src 'self' 'unsafe-inline'; script-src 'self'; img-src 'self' data: blob:; object-src 'none'; frame-ancestors 'none'"
                    )
                }

                install(ContentNegotiation) {
                    json(jsonCodec)
                }

                install(StatusPages) {
                    exception<Throwable> { call, cause ->
                        repository.addLog("ERROR", "Server error: ${cause.message ?: cause::class.simpleName}")
                        if (!call.response.isCommitted) {
                            call.respond(
                                HttpStatusCode.InternalServerError,
                                ErrorResponse("Internal server error")
                            )
                        }
                    }
                }

                install(WebSockets) {
                    pingPeriod = Duration.ofSeconds(15)
                    timeout = Duration.ofSeconds(30)
                    maxFrameSize = 16L * 1024L * 1024L
                    masking = false
                }

                routing {
                    // Static Web Client assets
                    get("/") {
                        serveAsset(call, "web/index.html", ContentType.Text.Html.withCharset(Charsets.UTF_8))
                    }
                    get("/style.css") {
                        serveAsset(call, "web/style.css", ContentType.Text.CSS.withCharset(Charsets.UTF_8))
                    }
                    get("/app.js") {
                        serveAsset(
                            call,
                            "web/app.js",
                            ContentType.Application.JavaScript.withCharset(Charsets.UTF_8)
                        )
                    }

                    // Public health & network metadata endpoints (no secrets)
                    get("/api/health") {
                        val st = repository.serverState.value
                        call.respond(
                            mapOf(
                                "status" to "ok",
                                "version" to "3.0.0",
                                "internetStatus" to st.internetStatus.name,
                                "portMapping" to st.portMappingProtocol,
                                "clients" to activeSockets.size.toString()
                            )
                        )
                    }

                    get("/api/config/network") {
                        val currentIp = NetworkUtils.getLocalIpv4Address()
                        val st = repository.serverState.value
                        call.respond(
                            NetworkConfigResponse(
                                lanUrl = "http://$currentIp:$port",
                                publicUrl = st.directPublicUrl,
                                tunnelUrl = repository.prefs.getTunnelUrl(),
                                relayUrl = repository.prefs.getRelayUrl(),
                                smartInviteUrl = st.smartInviteUrl,
                                internetStatus = st.internetStatus.name,
                                portMappingProtocol = st.portMappingProtocol,
                                identityFingerprint = st.identityFingerprint,
                                pqcSuite = PostQuantumCryptoManager.SUITE_NAME,
                                version = "3.0.0"
                            )
                        )
                    }

                    // Authentication & Mutual Device Pairing
                    get("/api/auth/me") {
                        val session = resolveSession(call)
                        if (session == null) {
                            call.respond(HttpStatusCode.Unauthorized, AuthStatusResponse(authenticated = false))
                            return@get
                        }
                        call.respond(
                            AuthStatusResponse(
                                authenticated = true,
                                clientId = session.clientId,
                                clientLabel = session.clientLabel,
                                channel = session.channel
                            )
                        )
                    }

                    post("/api/auth/login") {
                        val remoteIp = call.request.origin.remoteHost
                        if (repository.rateLimiter.isBlocked(remoteIp)) {
                            val retry = repository.rateLimiter.retryAfterSeconds(remoteIp)
                            call.response.header(HttpHeaders.RetryAfter, retry.toString())
                            repository.addLog("WARN", "Rate-limited login attempt from $remoteIp")
                            call.respond(
                                HttpStatusCode.TooManyRequests,
                                ErrorResponse("Too many failed attempts. Try again in ${retry}s.")
                            )
                            return@post
                        }

                        val req = try {
                            call.receive<LoginRequest>()
                        } catch (_: Exception) {
                            call.respond(HttpStatusCode.BadRequest, ErrorResponse("Invalid JSON request"))
                            return@post
                        }

                        if (!repository.prefs.verifyPassword(req.password)) {
                            repository.rateLimiter.recordFailure(remoteIp)
                            repository.addLog("WARN", "Failed login attempt from $remoteIp")
                            call.respond(HttpStatusCode.Unauthorized, ErrorResponse("Invalid password"))
                            return@post
                        }

                        repository.rateLimiter.recordSuccess(remoteIp)
                        val detectedChannel = detectChannel(call, req.channel)
                        val pairing = repository.createPairingRequest(
                            remoteIp = remoteIp,
                            clientLabel = req.label ?: "Web Client",
                            channel = detectedChannel
                        )

                        call.respond(
                            HttpStatusCode.Accepted,
                            PairingPendingResponse(
                                status = "pending_approval",
                                pairingId = pairing.pairingId,
                                sasCode = pairing.sasCode,
                                clientLabel = pairing.clientLabel,
                                channel = pairing.channel,
                                expiresAt = pairing.expiresAt
                            )
                        )
                    }

                    get("/api/auth/pairing/{id}") {
                        val pairingId = call.parameters["id"].orEmpty()
                        val req = repository.sessionManager.getPairing(pairingId)
                        if (req == null) {
                            call.respond(HttpStatusCode.NotFound, PairingStatusResponse(status = "expired"))
                            return@get
                        }
                        when (req.status) {
                            SessionManager.PairingStatus.PENDING -> {
                                call.respond(PairingStatusResponse(status = "pending"))
                            }
                            SessionManager.PairingStatus.APPROVED -> {
                                val session = req.issuedSession
                                if (session == null) {
                                    call.respond(PairingStatusResponse(status = "expired"))
                                    return@get
                                }
                                call.response.cookies.append(
                                    name = SESSION_COOKIE_NAME,
                                    value = session.token,
                                    httpOnly = true,
                                    path = "/",
                                    maxAge = 86400L,
                                    extensions = mapOf("SameSite" to "Lax")
                                )
                                call.respond(
                                    PairingStatusResponse(
                                        status = "approved",
                                        token = session.token,
                                        clientId = session.clientId,
                                        clientLabel = session.clientLabel,
                                        channel = session.channel,
                                        expiresAt = session.expiresAt
                                    )
                                )
                            }
                            SessionManager.PairingStatus.REJECTED -> {
                                call.respond(HttpStatusCode.Forbidden, PairingStatusResponse(status = "rejected"))
                            }
                            SessionManager.PairingStatus.EXPIRED -> {
                                call.respond(HttpStatusCode.Gone, PairingStatusResponse(status = "expired"))
                            }
                        }
                    }

                    post("/api/auth/logout") {
                        val token = extractToken(call)
                        repository.sessionManager.revoke(token)
                        repository.refreshPairingAndSessionLists()
                        call.response.cookies.append(
                            name = SESSION_COOKIE_NAME,
                            value = "",
                            httpOnly = true,
                            path = "/",
                            maxAge = 0L,
                            extensions = mapOf("SameSite" to "Lax")
                        )
                        call.respond(mapOf("status" to "logged_out"))
                    }

                    // Messages REST API (protected)
                    get("/api/messages") {
                        if (requireAuth(call) == null) return@get
                        val messages: List<ChatMessageDto> = repository.getAllMessages()
                        call.respond(messages)
                    }

                    post("/api/messages") {
                        val session = requireAuth(call) ?: return@post
                        val req = try {
                            call.receive<CreateMessageRequest>()
                        } catch (_: Exception) {
                            call.respond(HttpStatusCode.BadRequest, ErrorResponse("Invalid message payload"))
                            return@post
                        }

                        if (req.content.isEmpty()) {
                            call.respond(HttpStatusCode.BadRequest, ErrorResponse("Message content cannot be empty"))
                            return@post
                        }
                        if (req.content.toByteArray(StandardCharsets.UTF_8).size > MAX_TEXT_BYTES) {
                            call.respond(HttpStatusCode.PayloadTooLarge, ErrorResponse("Message exceeds 5 MB limit"))
                            return@post
                        }

                        val created = repository.createTextOrCodeMessage(
                            senderId = session.clientId,
                            senderLabel = req.senderLabel ?: session.clientLabel,
                            type = req.type,
                            content = req.content
                        )
                        call.respond(HttpStatusCode.Created, created)
                    }

                    put("/api/messages/{id}") {
                        if (requireAuth(call) == null) return@put
                        val id = call.parameters["id"].orEmpty()
                        val req = try {
                            call.receive<UpdateMessageRequest>()
                        } catch (_: Exception) {
                            call.respond(HttpStatusCode.BadRequest, ErrorResponse("Invalid update payload"))
                            return@put
                        }

                        if (req.content.isEmpty()) {
                            call.respond(HttpStatusCode.BadRequest, ErrorResponse("Content cannot be empty"))
                            return@put
                        }
                        if (req.content.toByteArray(StandardCharsets.UTF_8).size > MAX_TEXT_BYTES) {
                            call.respond(HttpStatusCode.PayloadTooLarge, ErrorResponse("Message exceeds 5 MB limit"))
                            return@put
                        }

                        val updated = repository.updateMessage(id, req.content, req.type)
                        if (updated == null) {
                            call.respond(HttpStatusCode.NotFound, ErrorResponse("Message not found or not editable"))
                            return@put
                        }
                        call.respond(updated)
                    }

                    delete("/api/messages/{id}") {
                        if (requireAuth(call) == null) return@delete
                        val id = call.parameters["id"].orEmpty()
                        val deleted = repository.deleteMessage(id)
                        if (!deleted) {
                            call.respond(HttpStatusCode.NotFound, ErrorResponse("Message not found"))
                            return@delete
                        }
                        call.respond(mapOf("deleted" to id))
                    }

                    // Single File Upload (protected)
                    post("/api/files/upload") {
                        val session = requireAuth(call) ?: return@post
                        val multipart = call.receiveMultipart()
                        var fileName = "upload.bin"
                        var mimeType = "application/octet-stream"
                        var senderLabel = session.clientLabel
                        val buffer = ByteArrayOutputStream()
                        var fileReceived = false
                        var tooLarge = false

                        multipart.forEachPart { part ->
                            when (part) {
                                is PartData.FormItem -> {
                                    if (part.name == "senderLabel" && part.value.isNotBlank()) {
                                        senderLabel = part.value.take(32)
                                    }
                                }
                                is PartData.FileItem -> {
                                    fileReceived = true
                                    fileName = part.originalFileName ?: "upload.bin"
                                    mimeType = part.contentType?.toString() ?: "application/octet-stream"
                                    part.streamProvider().use { input ->
                                        val chunk = ByteArray(16 * 1024)
                                        var total = 0L
                                        while (true) {
                                            val read = input.read(chunk)
                                            if (read == -1) break
                                            total += read
                                            if (total > ChatRepository.MAX_SINGLE_FILE_BYTES) {
                                                tooLarge = true
                                                break
                                            }
                                            buffer.write(chunk, 0, read)
                                        }
                                    }
                                }
                                else -> Unit
                            }
                            part.dispose()
                        }

                        if (tooLarge) {
                            call.respond(
                                HttpStatusCode.PayloadTooLarge,
                                ErrorResponse("File exceeds 50 MB limit")
                            )
                            return@post
                        }
                        if (!fileReceived) {
                            call.respond(HttpStatusCode.BadRequest, ErrorResponse("No file provided"))
                            return@post
                        }

                        val created = repository.saveEncryptedFileAndCreateMessage(
                            senderId = session.clientId,
                            senderLabel = senderLabel,
                            originalFileName = fileName,
                            mimeType = mimeType,
                            rawBytes = buffer.toByteArray()
                        )
                        call.respond(HttpStatusCode.Created, created)
                    }

                    // Multi-file & Full Folder Upload (protected)
                    post("/api/files/upload-batch") {
                        val session = requireAuth(call) ?: return@post
                        val multipart = call.receiveMultipart()
                        var senderLabel = session.clientLabel
                        var folderName = ""
                        var isBatch = false
                        val relativePaths = mutableListOf<String>()
                        val storedEntries = mutableListOf<FolderFileEntry>()
                        var fileIndex = 0
                        var totalFolderBytes = 0L
                        var errorMessage: String? = null
                        var errorStatus = HttpStatusCode.BadRequest

                        try {
                            multipart.forEachPart { part ->
                                if (errorMessage != null) {
                                    part.dispose()
                                    return@forEachPart
                                }
                                when (part) {
                                    is PartData.FormItem -> {
                                        when (part.name) {
                                            "senderLabel" -> if (part.value.isNotBlank()) senderLabel = part.value.take(32)
                                            "folderName" -> if (part.value.isNotBlank()) folderName = part.value
                                            "isBatch" -> isBatch = part.value.equals("true", ignoreCase = true)
                                            "relativePath" -> relativePaths.add(part.value)
                                            "relativePaths" -> {
                                                try {
                                                    val parsed = jsonCodec.decodeFromString<List<String>>(part.value)
                                                    relativePaths.clear()
                                                    relativePaths.addAll(parsed)
                                                } catch (_: Exception) {
                                                }
                                            }
                                        }
                                    }
                                    is PartData.FileItem -> {
                                        if (storedEntries.size >= ChatRepository.MAX_FOLDER_FILES) {
                                            errorStatus = HttpStatusCode.PayloadTooLarge
                                            errorMessage = "Too many files (max ${ChatRepository.MAX_FOLDER_FILES})"
                                            part.dispose()
                                            return@forEachPart
                                        }

                                        val originalName = part.originalFileName ?: "file_${fileIndex + 1}.bin"
                                        val mimeType = part.contentType?.toString() ?: "application/octet-stream"
                                        val rawRelPath = relativePaths.getOrNull(fileIndex) ?: originalName
                                        fileIndex++

                                        val buffer = ByteArrayOutputStream()
                                        var fileBytes = 0L
                                        var exceeded = false
                                        part.streamProvider().use { input ->
                                            val chunk = ByteArray(16 * 1024)
                                            while (true) {
                                                val read = input.read(chunk)
                                                if (read == -1) break
                                                fileBytes += read
                                                totalFolderBytes += read
                                                if (fileBytes > ChatRepository.MAX_SINGLE_FILE_BYTES) {
                                                    errorStatus = HttpStatusCode.PayloadTooLarge
                                                    errorMessage = "File '$originalName' exceeds 50 MB limit"
                                                    exceeded = true
                                                    break
                                                }
                                                if (totalFolderBytes > ChatRepository.MAX_FOLDER_TOTAL_BYTES) {
                                                    errorStatus = HttpStatusCode.PayloadTooLarge
                                                    errorMessage = "Total upload exceeds 200 MB limit"
                                                    exceeded = true
                                                    break
                                                }
                                                buffer.write(chunk, 0, read)
                                            }
                                        }

                                        if (!exceeded) {
                                            val entry = repository.storeEncryptedBatchFile(
                                                rawRelativePath = rawRelPath,
                                                originalFileName = originalName,
                                                mimeType = mimeType,
                                                rawBytes = buffer.toByteArray()
                                            )
                                            storedEntries.add(entry)
                                        }
                                    }
                                    else -> Unit
                                }
                                part.dispose()
                            }
                        } catch (e: Exception) {
                            errorStatus = HttpStatusCode.InternalServerError
                            errorMessage = e.message ?: "Batch upload failed"
                        }

                        if (errorMessage != null) {
                            storedEntries.forEach { repository.deleteEncryptedFileQuietly(it.fileId) }
                            call.respond(errorStatus, ErrorResponse(errorMessage!!))
                            return@post
                        }

                        if (storedEntries.isEmpty()) {
                            call.respond(HttpStatusCode.BadRequest, ErrorResponse("No files uploaded"))
                            return@post
                        }

                        val derivedFolderName = folderName.ifBlank {
                            if (isBatch) {
                                "Selected Files (${storedEntries.size})"
                            } else {
                                storedEntries.first().relativePath.substringBefore('/').ifBlank { "Folder" }
                            }
                        }

                        val created = repository.finalizeFolderMessage(
                            senderId = session.clientId,
                            senderLabel = senderLabel,
                            folderName = derivedFolderName,
                            isBatch = isBatch,
                            entries = storedEntries
                        )
                        call.respond(HttpStatusCode.Created, created)
                    }

                    // Single File Download
                    get("/api/files/download/{id}") {
                        if (requireAuth(call) == null) return@get
                        val fileId = call.parameters["id"].orEmpty()
                        val payload = repository.loadDecryptedFile(fileId)
                        if (payload == null) {
                            call.respond(HttpStatusCode.NotFound, ErrorResponse("File not found"))
                            return@get
                        }
                        val encodedName = URLEncoder.encode(payload.fileName, "UTF-8").replace("+", "%20")
                        call.response.header(
                            HttpHeaders.ContentDisposition,
                            ContentDisposition.Attachment
                                .withParameter(ContentDisposition.Parameters.FileName, payload.fileName)
                                .toString() + "; filename*=UTF-8''$encodedName"
                        )
                        val contentType = try {
                            ContentType.parse(payload.mimeType)
                        } catch (_: Exception) {
                            ContentType.Application.OctetStream
                        }
                        call.respondBytes(payload.bytes, contentType)
                    }

                    // Streaming ZIP Download for Folders & Multi-file Batches
                    get("/api/folders/{folderId}/zip") {
                        if (requireAuth(call) == null) return@get
                        val folderId = call.parameters["folderId"].orEmpty()
                        val manifest = repository.loadFolderManifest(folderId)
                        if (manifest == null) {
                            call.respond(HttpStatusCode.NotFound, ErrorResponse("Folder not found"))
                            return@get
                        }
                        val zipBase = repository.sanitizeFileName(manifest.folderName)
                            .ifBlank { "wifichat_folder" }
                        val zipFileName = if (zipBase.lowercase().endsWith(".zip")) zipBase else "$zipBase.zip"
                        val encodedName = URLEncoder.encode(zipFileName, "UTF-8").replace("+", "%20")

                        call.response.header(
                            HttpHeaders.ContentDisposition,
                            ContentDisposition.Attachment
                                .withParameter(ContentDisposition.Parameters.FileName, zipFileName)
                                .toString() + "; filename*=UTF-8''$encodedName"
                        )

                        call.respondOutputStream(ContentType.parse("application/zip")) {
                            repository.writeFolderZipToStream(folderId, this)
                        }
                    }

                    // WebSocket endpoint (protected)
                    webSocket("/ws") {
                        val session = resolveSession(call)
                        if (session == null) {
                            close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "Unauthorized"))
                            return@webSocket
                        }

                        val socketKey = "${session.clientId}-${System.nanoTime()}"
                        activeSockets[socketKey] = session to this
                        updateClientMetrics()
                        repository.addLog("INFO", "WS connected: ${session.clientLabel} [${session.channel}] (${activeSockets.size} online)")

                        try {
                            send(
                                Frame.Text(
                                    jsonCodec.encodeToString(
                                        WsEvent(
                                            event = "connected",
                                            clientId = session.clientId,
                                            clientLabel = session.clientLabel,
                                            clientsCount = activeSockets.size
                                        )
                                    )
                                )
                            )

                            for (frame in incoming) {
                                if (frame !is Frame.Text) continue
                                if (repository.sessionManager.validate(session.token) == null) {
                                    close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "Session revoked"))
                                    break
                                }
                                val raw = frame.readText()
                                val payload = try {
                                    jsonCodec.decodeFromString<WsClientPayload>(raw)
                                } catch (_: Exception) {
                                    send(
                                        Frame.Text(
                                            jsonCodec.encodeToString(
                                                WsEvent(event = "error", detail = "Malformed WS payload")
                                            )
                                        )
                                    )
                                    continue
                                }

                                when (payload.action) {
                                    "ping" -> {
                                        send(
                                            Frame.Text(
                                                jsonCodec.encodeToString(
                                                    WsEvent(event = "pong", clientsCount = activeSockets.size)
                                                )
                                            )
                                        )
                                    }
                                    "send_message" -> {
                                        if (payload.content.isNotEmpty()) {
                                            repository.createTextOrCodeMessage(
                                                senderId = session.clientId,
                                                senderLabel = payload.senderLabel ?: session.clientLabel,
                                                type = payload.type,
                                                content = payload.content
                                            )
                                        }
                                    }
                                }
                            }
                        } catch (_: Exception) {
                        } finally {
                            activeSockets.remove(socketKey)
                            updateClientMetrics()
                            repository.addLog(
                                "INFO",
                                "WS disconnected: ${session.clientLabel} (${activeSockets.size} online)"
                            )
                        }
                    }
                }
            }

            engine.start(wait = false)
            serverEngine = engine

            broadcastJob = scope.launch {
                repository.wsEvents.collectLatest { event ->
                    broadcastEvent(event)
                }
            }

            repository.updateServerState {
                it.copy(
                    isRunning = true,
                    ipAddress = ip,
                    port = port,
                    connectedClients = activeSockets.size,
                    activeSessions = repository.sessionManager.activeCount(),
                    lastError = null
                )
            }
            repository.addLog("INFO", "Ktor CIO v2 listening on http://$ip:$port (bound to 0.0.0.0)")
        } catch (e: Exception) {
            repository.updateServerState {
                it.copy(isRunning = false, lastError = e.message ?: "Failed to start server")
            }
            repository.addLog("ERROR", "Server start failed: ${e.message}")
            stop()
        }
    }

    @Synchronized
    fun stop() {
        broadcastJob?.cancel()
        broadcastJob = null

        val socketsCopy = activeSockets.values.toList()
        activeSockets.clear()
        serverScope?.launch {
            socketsCopy.forEach { (_, socket) ->
                try {
                    socket.close(CloseReason(CloseReason.Codes.GOING_AWAY, "Server stopped"))
                } catch (_: Exception) {
                }
            }
        }

        try {
            serverEngine?.stop(gracePeriodMillis = 500, timeoutMillis = 1500)
        } catch (_: Exception) {
        }
        serverEngine = null
        serverScope?.cancel()
        serverScope = null

        repository.updateServerState {
            it.copy(isRunning = false, connectedClients = 0)
        }
        repository.addLog("INFO", "Ktor CIO server stopped")
    }

    fun refreshIpAddress(): String {
        val ip = NetworkUtils.getLocalIpv4Address()
        repository.updateServerState { it.copy(ipAddress = ip) }
        return ip
    }

    private suspend fun broadcastEvent(event: WsEvent) {
        val encoded = jsonCodec.encodeToString(event)
        val entries = activeSockets.entries.toList()

        if (event.event == "session_revoked") {
            val targetId = event.clientId
            entries.forEach { (key, pair) ->
                if (targetId == null || pair.first.clientId == targetId) {
                    try {
                        pair.second.send(Frame.Text(encoded))
                        pair.second.close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "Session revoked"))
                    } catch (_: Exception) {
                    } finally {
                        activeSockets.remove(key)
                    }
                }
            }
            updateClientMetrics()
            return
        }

        entries.forEach { (key, pair) ->
            try {
                pair.second.send(Frame.Text(encoded))
            } catch (_: Exception) {
                activeSockets.remove(key)
            }
        }
        updateClientMetrics()
    }

    private fun updateClientMetrics() {
        repository.updateServerState {
            it.copy(
                connectedClients = activeSockets.size,
                activeSessions = repository.sessionManager.activeCount()
            )
        }
    }

    private fun detectChannel(call: ApplicationCall, hint: String?): String {
        if (hint.equals("Internet Tunnel", ignoreCase = true)) return "Internet Tunnel"
        val cfHeader = call.request.header("CF-Connecting-IP")
        val forwardedProto = call.request.header("X-Forwarded-Proto")
        return if (!cfHeader.isNullOrBlank() || forwardedProto.equals("https", ignoreCase = true)) {
            "Internet Tunnel"
        } else {
            "LAN"
        }
    }

    private suspend fun serveAsset(call: ApplicationCall, assetPath: String, contentType: ContentType) {
        try {
            val bytes = context.assets.open(assetPath).use { it.readBytes() }
            call.respondBytes(bytes, contentType)
        } catch (_: Exception) {
            call.respondText("Asset not found: $assetPath", ContentType.Text.Plain, HttpStatusCode.NotFound)
        }
    }

    private fun extractToken(call: ApplicationCall): String? {
        val cookieToken = call.request.cookies[SESSION_COOKIE_NAME]
        if (!cookieToken.isNullOrBlank()) return cookieToken

        val authHeader = call.request.header(HttpHeaders.Authorization)
        if (!authHeader.isNullOrBlank() && authHeader.startsWith("Bearer ", ignoreCase = true)) {
            return authHeader.substring(7).trim()
        }

        return call.request.queryParameters["token"]?.takeIf { it.isNotBlank() }
    }

    private fun resolveSession(call: ApplicationCall): SessionManager.Session? {
        return repository.sessionManager.validate(extractToken(call))
    }

    private suspend fun requireAuth(call: ApplicationCall): SessionManager.Session? {
        val session = resolveSession(call)
        if (session == null) {
            call.respond(HttpStatusCode.Unauthorized, ErrorResponse("Authentication required"))
            return null
        }
        return session
    }
}
