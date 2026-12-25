package com.wifichat.security

import android.content.Context
import android.content.SharedPreferences
import java.security.SecureRandom
import java.util.Arrays
import java.util.Base64
import javax.crypto.SecretKey

/**
 * Hardened host configuration store for WIFIChat v3.0:
 * - Password stored ONLY as salted PBKDF2-HMAC-SHA256 hash.
 * - Master AES-256 key wrapped inside Android Keystore (KeystoreManager).
 * - Stores built-in internet settings: UPnP/NAT-PMP auto port-forwarding toggle,
 *   optional DDNS/Public/Relay URL, and FLAG_SECURE preference.
 */
class HostPreferences(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("wifichat_host_prefs", Context.MODE_PRIVATE)

    companion object {
        const val DEFAULT_PORT = 8080
        const val DEFAULT_PASSWORD = "wifichat1234"
        const val DEFAULT_HOST_LABEL = "Host (Android)"

        private const val KEY_PORT = "server_port"
        private const val KEY_HOST_LABEL = "host_label"
        private const val KEY_TUNNEL_URL = "internet_tunnel_url"
        private const val KEY_UPNP_ENABLED = "upnp_auto_forward_enabled"
        private const val KEY_RELAY_URL = "builtin_relay_url"
        private const val KEY_FLAG_SECURE = "flag_secure_enabled"
        private const val KEY_PWD_HASH = "pwd_hash"
        private const val KEY_PWD_SALT = "pwd_salt"
        private const val KEY_PWD_ITERS = "pwd_iters"
        private const val KEY_MASTER_KEY_LEGACY = "master_aes_key_b64"
        private const val KEY_MASTER_KEY_WRAPPED = "master_aes_key_wrapped_v2"
    }

    init {
        if (!prefs.contains(KEY_PWD_HASH)) {
            setPassword(DEFAULT_PASSWORD)
        }
        ensureWrappedMasterKey()
    }

    private fun ensureWrappedMasterKey() {
        if (prefs.contains(KEY_MASTER_KEY_WRAPPED)) return

        val legacy = prefs.getString(KEY_MASTER_KEY_LEGACY, null)
        val rawBytes = if (legacy != null) {
            Base64.getDecoder().decode(legacy)
        } else {
            ByteArray(32).also { SecureRandom().nextBytes(it) }
        }

        val wrapped = KeystoreManager.wrapKey(rawBytes)
        prefs.edit()
            .putString(KEY_MASTER_KEY_WRAPPED, wrapped)
            .remove(KEY_MASTER_KEY_LEGACY)
            .apply()
        Arrays.fill(rawBytes, 0.toByte())
    }

    fun getPort(): Int = prefs.getInt(KEY_PORT, DEFAULT_PORT).coerceIn(1024, 65535)

    fun setPort(port: Int) {
        prefs.edit().putInt(KEY_PORT, port.coerceIn(1024, 65535)).apply()
    }

    fun getHostLabel(): String = prefs.getString(KEY_HOST_LABEL, DEFAULT_HOST_LABEL) ?: DEFAULT_HOST_LABEL

    fun setHostLabel(label: String) {
        prefs.edit().putString(KEY_HOST_LABEL, label.trim().ifBlank { DEFAULT_HOST_LABEL }.take(32)).apply()
    }

    /** Custom DDNS, public HTTPS reverse proxy, or direct internet URL (no third-party app required). */
    fun getTunnelUrl(): String = prefs.getString(KEY_TUNNEL_URL, "") ?: ""

    fun setTunnelUrl(url: String) {
        val cleaned = url.trim().trimEnd('/')
        prefs.edit().putString(KEY_TUNNEL_URL, cleaned).apply()
    }

    /** Optional built-in WebSocket relay endpoint for carriers behind CGNAT. */
    fun getRelayUrl(): String = prefs.getString(KEY_RELAY_URL, "") ?: ""

    fun setRelayUrl(url: String) {
        val cleaned = url.trim().trimEnd('/')
        prefs.edit().putString(KEY_RELAY_URL, cleaned).apply()
    }

    fun isUpnpEnabled(): Boolean = prefs.getBoolean(KEY_UPNP_ENABLED, true)

    fun setUpnpEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_UPNP_ENABLED, enabled).apply()
    }

    fun isFlagSecureEnabled(): Boolean = prefs.getBoolean(KEY_FLAG_SECURE, true)

    fun setFlagSecureEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_FLAG_SECURE, enabled).apply()
    }

    fun setPassword(newPassword: String) {
        require(newPassword.length >= 4) { "Password must be at least 4 characters long" }
        val hashed = PasswordHasher.hashPassword(newPassword)
        prefs.edit()
            .putString(KEY_PWD_HASH, hashed.hashBase64)
            .putString(KEY_PWD_SALT, hashed.saltBase64)
            .putInt(KEY_PWD_ITERS, hashed.iterations)
            .apply()
    }

    fun verifyPassword(candidate: String): Boolean {
        val hash = prefs.getString(KEY_PWD_HASH, null) ?: return false
        val salt = prefs.getString(KEY_PWD_SALT, null) ?: return false
        val iters = prefs.getInt(KEY_PWD_ITERS, 100_000)
        return PasswordHasher.verifyPassword(
            candidate,
            PasswordHasher.HashedPassword(hash, salt, iters)
        )
    }

    fun getEncryptionKey(): SecretKey {
        ensureWrappedMasterKey()
        val wrapped = prefs.getString(KEY_MASTER_KEY_WRAPPED, null)
            ?: error("Wrapped master AES key is missing")
        val bytes = KeystoreManager.unwrapKey(wrapped)
        return try {
            AesGcmCrypto.keyFromBytes(bytes)
        } finally {
            Arrays.fill(bytes, 0.toByte())
        }
    }

    fun isUsingDefaultPassword(): Boolean = verifyPassword(DEFAULT_PASSWORD)
}
