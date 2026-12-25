package com.wifichat.security

import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap

/**
 * In-memory cryptographically random session store with Mutual Device Pairing & Approval:
 * - Step 1: New client submits valid password -> creates PENDING pairing request with 6-digit SAS code
 *           derived from hybrid X25519 + ML-KEM-768 + HKDF-SHA256.
 * - Step 2: Host verifies the SAS code & clicks Approve -> promotes pairing into an active Session.
 * - Step 3: Host can inspect all approved devices and revoke any single device or all devices instantly.
 */
class SessionManager(
    private val ttlMillis: Long = 24L * 60L * 60L * 1000L, // 24 hours
    private val pairingTtlMillis: Long = 5L * 60L * 1000L // 5 minutes
) {
    data class Session(
        val token: String,
        val clientId: String,
        val clientLabel: String,
        val remoteIp: String,
        val channel: String, // "LAN" | "Internet Tunnel"
        val createdAt: Long,
        val expiresAt: Long
    )

    enum class PairingStatus { PENDING, APPROVED, REJECTED, EXPIRED }

    data class PairingRequest(
        val pairingId: String,
        val clientLabel: String,
        val remoteIp: String,
        val channel: String,
        val sasCode: String,
        val createdAt: Long,
        val expiresAt: Long,
        @Volatile var status: PairingStatus = PairingStatus.PENDING,
        @Volatile var issuedSession: Session? = null
    )

    private val secureRandom = SecureRandom()
    private val sessions = ConcurrentHashMap<String, Session>()
    private val pairings = ConcurrentHashMap<String, PairingRequest>()

    fun createPairingRequest(remoteIp: String, clientLabel: String, channel: String): PairingRequest {
        cleanupExpired()
        val idBytes = ByteArray(16)
        secureRandom.nextBytes(idBytes)
        val pairingId = Base64.getUrlEncoder().withoutPadding().encodeToString(idBytes)
        val safeLabel = clientLabel.ifBlank { "Web Client" }.take(32)
        val now = System.currentTimeMillis()
        val contextSalt = "$pairingId|$safeLabel|$remoteIp|$now".toByteArray(StandardCharsets.UTF_8)
        val sasCode = PostQuantumCryptoManager.generatePairingSas(contextSalt)

        val request = PairingRequest(
            pairingId = pairingId,
            clientLabel = safeLabel,
            remoteIp = remoteIp,
            channel = channel,
            sasCode = sasCode,
            createdAt = now,
            expiresAt = now + pairingTtlMillis
        )
        pairings[pairingId] = request
        return request
    }

    fun getPairing(pairingId: String): PairingRequest? {
        val req = pairings[pairingId] ?: return null
        if (System.currentTimeMillis() > req.expiresAt && req.status == PairingStatus.PENDING) {
            req.status = PairingStatus.EXPIRED
        }
        return req
    }

    fun listPendingPairings(): List<PairingRequest> {
        cleanupExpired()
        return pairings.values
            .filter { it.status == PairingStatus.PENDING }
            .sortedBy { it.createdAt }
    }

    fun approvePairing(pairingId: String): Session? {
        val req = getPairing(pairingId) ?: return null
        if (req.status != PairingStatus.PENDING) return null
        val session = createSession(
            remoteIp = req.remoteIp,
            clientLabel = req.clientLabel,
            channel = req.channel
        )
        req.issuedSession = session
        req.status = PairingStatus.APPROVED
        return session
    }

    fun rejectPairing(pairingId: String): Boolean {
        val req = getPairing(pairingId) ?: return false
        if (req.status != PairingStatus.PENDING) return false
        req.status = PairingStatus.REJECTED
        return true
    }

    fun createSession(
        remoteIp: String,
        clientLabel: String = "Web Client",
        channel: String = "LAN"
    ): Session {
        val tokenBytes = ByteArray(32)
        secureRandom.nextBytes(tokenBytes)
        val token = Base64.getUrlEncoder().withoutPadding().encodeToString(tokenBytes)

        val idBytes = ByteArray(6)
        secureRandom.nextBytes(idBytes)
        val clientId = "dev-" + idBytes.joinToString("") { "%02x".format(it) }

        val now = System.currentTimeMillis()
        val session = Session(
            token = token,
            clientId = clientId,
            clientLabel = clientLabel.ifBlank { "Web Client" }.take(32),
            remoteIp = remoteIp,
            channel = channel,
            createdAt = now,
            expiresAt = now + ttlMillis
        )
        sessions[token] = session
        return session
    }

    fun validate(token: String?): Session? {
        if (token.isNullOrBlank()) return null
        val session = sessions[token] ?: return null
        if (System.currentTimeMillis() > session.expiresAt) {
            sessions.remove(token)
            return null
        }
        return session
    }

    fun revoke(token: String?) {
        if (!token.isNullOrBlank()) {
            sessions.remove(token)
        }
    }

    fun revokeByClientId(clientId: String): Boolean {
        val match = sessions.entries.firstOrNull { it.value.clientId == clientId } ?: return false
        sessions.remove(match.key)
        return true
    }

    fun revokeAll(): Int {
        val count = sessions.size
        sessions.clear()
        pairings.values.filter { it.status == PairingStatus.PENDING }.forEach {
            it.status = PairingStatus.REJECTED
        }
        return count
    }

    fun listActiveSessions(): List<Session> {
        cleanupExpired()
        return sessions.values.sortedByDescending { it.createdAt }
    }

    fun activeCount(): Int {
        cleanupExpired()
        return sessions.size
    }

    private fun cleanupExpired() {
        val now = System.currentTimeMillis()
        sessions.entries.removeIf { it.value.expiresAt < now }
        pairings.entries.removeIf { now > it.value.expiresAt + 60_000L }
    }
}
