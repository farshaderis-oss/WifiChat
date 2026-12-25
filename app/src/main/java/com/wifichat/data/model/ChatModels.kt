package com.wifichat.data.model

import kotlinx.serialization.Serializable

@Serializable
data class FolderFileEntry(
    val fileId: String,
    val relativePath: String,
    val fileName: String,
    val size: Long,
    val mimeType: String
)

@Serializable
data class FolderManifest(
    val folderId: String,
    val folderName: String,
    val isBatch: Boolean = false,
    val totalFiles: Int,
    val totalSize: Long,
    val files: List<FolderFileEntry>
)

@Serializable
data class ChatMessageDto(
    val id: String,
    val senderId: String,
    val senderLabel: String,
    val type: String, // "text" | "code" | "file" | "folder"
    val content: String,
    val fileId: String? = null,
    val fileName: String? = null,
    val fileSize: Long? = null,
    val fileMimeType: String? = null,
    val timestamp: Long,
    val editedAt: Long? = null,
    val deleted: Boolean = false
)

@Serializable
data class LoginRequest(
    val password: String,
    val label: String? = null,
    val channel: String? = null // "LAN" | "Direct Public IP" | "Internet Tunnel" | "Relay Fallback"
)

@Serializable
data class PairingPendingResponse(
    val status: String = "pending_approval",
    val pairingId: String,
    val sasCode: String,
    val clientLabel: String,
    val channel: String,
    val expiresAt: Long
)

@Serializable
data class PairingStatusResponse(
    val status: String, // "pending" | "approved" | "rejected" | "expired"
    val token: String? = null,
    val clientId: String? = null,
    val clientLabel: String? = null,
    val channel: String? = null,
    val expiresAt: Long? = null
)

@Serializable
data class AuthStatusResponse(
    val authenticated: Boolean,
    val clientId: String? = null,
    val clientLabel: String? = null,
    val channel: String? = null
)

@Serializable
data class NetworkConfigResponse(
    val lanUrl: String,
    val publicUrl: String = "",
    val tunnelUrl: String,
    val relayUrl: String = "",
    val smartInviteUrl: String = "",
    val internetStatus: String = "LAN_ONLY",
    val portMappingProtocol: String = "NONE",
    val identityFingerprint: String = "",
    val pqcSuite: String,
    val version: String
)

@Serializable
data class CreateMessageRequest(
    val type: String = "text", // "text" | "code"
    val content: String,
    val senderLabel: String? = null
)

@Serializable
data class UpdateMessageRequest(
    val content: String,
    val type: String? = null
)

@Serializable
data class ErrorResponse(
    val error: String
)

@Serializable
data class WsEvent(
    val event: String,
    val message: ChatMessageDto? = null,
    val messageId: String? = null,
    val clientId: String? = null,
    val clientLabel: String? = null,
    val clientsCount: Int? = null,
    val detail: String? = null
)

@Serializable
data class WsClientPayload(
    val action: String, // "send_message" | "ping"
    val type: String = "text",
    val content: String = "",
    val senderLabel: String? = null
)

data class LogEntry(
    val timestamp: Long,
    val level: String,
    val message: String
)

data class UploadProgress(
    val label: String,
    val completedFiles: Int,
    val totalFiles: Int,
    val transferredBytes: Long = 0L,
    val totalBytes: Long = 0L
)

enum class InternetStatus(val label: String) {
    CHECKING("Checking network..."),
    LAN_ONLY("LAN Only"),
    DIRECT_PUBLIC_UPNP("Direct Public IP via UPnP"),
    DIRECT_PUBLIC_NATPMP("Direct Public IP via NAT-PMP"),
    BEHIND_CGNAT("Behind CGNAT (Carrier NAT)"),
    RELAY_FALLBACK("Relay Fallback Configured")
}

data class ReachabilityResult(
    val reachable: Boolean,
    val latencyMs: Long = 0L,
    val targetUrl: String = "",
    val diagnosis: String = ""
)

data class ServerState(
    val isRunning: Boolean = false,
    val ipAddress: String = "127.0.0.1",
    val port: Int = 8080,
    val connectedClients: Int = 0,
    val activeSessions: Int = 0,
    val tunnelUrl: String = "",
    val relayUrl: String = "",
    val publicIp: String = "",
    val routerWanIp: String = "",
    val upnpEnabled: Boolean = true,
    val portMappingActive: Boolean = false,
    val portMappingProtocol: String = "NONE",
    val portMappingDetail: String = "",
    val internetStatus: InternetStatus = InternetStatus.LAN_ONLY,
    val identityFingerprint: String = "",
    val smartInviteUrl: String = "",
    val reachability: ReachabilityResult? = null,
    val lastError: String? = null
) {
    val serverUrl: String
        get() = "http://$ipAddress:$port"

    val directPublicUrl: String
        get() = if (publicIp.isNotBlank() && portMappingActive) "http://$publicIp:$port" else ""

    val effectiveInternetUrl: String
        get() = when {
            tunnelUrl.isNotBlank() -> tunnelUrl
            directPublicUrl.isNotBlank() -> directPublicUrl
            relayUrl.isNotBlank() -> relayUrl
            else -> ""
        }
}
