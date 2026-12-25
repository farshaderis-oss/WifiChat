package com.wifichat.security

import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap

/**
 * In-memory cryptographically random session store with expiration and instant revocation.
 */
class SessionManager(
    private val ttlMillis: Long = 24L * 60L * 60L * 1000L // 24 hours
) {
    data class Session(
        val token: String,
        val clientId: String,
        val clientLabel: String,
        val remoteIp: String,
        val createdAt: Long,
        val expiresAt: Long
    )

    private val secureRandom = SecureRandom()
    private val sessions = ConcurrentHashMap<String, Session>()

    fun createSession(remoteIp: String, clientLabel: String = "Web Client"): Session {
        val tokenBytes = ByteArray(32)
        secureRandom.nextBytes(tokenBytes)
        val token = Base64.getUrlEncoder().withoutPadding().encodeToString(tokenBytes)

        val idBytes = ByteArray(6)
        secureRandom.nextBytes(idBytes)
        val clientId = "web-" + idBytes.joinToString("") { "%02x".format(it) }

        val now = System.currentTimeMillis()
        val session = Session(
            token = token,
            clientId = clientId,
            clientLabel = clientLabel.ifBlank { "Web Client" }.take(32),
            remoteIp = remoteIp,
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

    fun revokeAll(): Int {
        val count = sessions.size
        sessions.clear()
        return count
    }

    fun activeCount(): Int {
        val now = System.currentTimeMillis()
        sessions.entries.removeIf { it.value.expiresAt < now }
        return sessions.size
    }
}
