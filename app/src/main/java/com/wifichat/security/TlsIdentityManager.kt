package com.wifichat.security

import android.content.Context
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.spec.ECGenParameterSpec
import java.util.Base64

/**
 * Generates and persists a stable EC P-256 host identity keypair inside Android Keystore-wrapped prefs
 * and exposes its human-readable SHA-256 fingerprint for pinning/verification over WAN or LAN.
 *
 * Note: Ktor's embedded CIO server engine does not support JVM `sslConnector` directly, so
 * WIFIChat enforces application-layer Hybrid PQC (X25519 + ML-KEM-768) + AES-256-GCM-AAD
 * encryption across both LAN and Internet connections without browser self-signed cert deadlocks.
 */
object TlsIdentityManager {
    private const val PREF_NAME = "wifichat_identity_prefs"
    private const val KEY_WRAPPED_PUB = "host_identity_pub_b64"
    private const val KEY_WRAPPED_PRIV = "host_identity_priv_wrapped"
    private const val KEY_FINGERPRINT = "host_identity_fingerprint"

    fun getOrCreateFingerprint(context: Context): String {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val existing = prefs.getString(KEY_FINGERPRINT, null)
        if (!existing.isNullOrBlank()) return existing

        val kpg = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }
        val pair = kpg.generateKeyPair()
        val pubEncoded = pair.public.encoded
        val privEncoded = pair.private.encoded
        val wrappedPriv = KeystoreManager.wrapKey(privEncoded)
        privEncoded.fill(0)

        val digest = MessageDigest.getInstance("SHA-256").digest(pubEncoded)
        val fingerprint = digest.take(12).joinToString(":") { "%02X".format(it) }

        prefs.edit()
            .putString(KEY_WRAPPED_PUB, Base64.getEncoder().encodeToString(pubEncoded))
            .putString(KEY_WRAPPED_PRIV, wrappedPriv)
            .putString(KEY_FINGERPRINT, fingerprint)
            .apply()

        return fingerprint
    }
}
