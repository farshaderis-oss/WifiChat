package com.wifichat.security

import android.content.Context
import android.content.SharedPreferences
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.SecretKey

/**
 * Stores host configuration safely:
 * - Password is stored ONLY as salted PBKDF2 hash.
 * - Encryption key for messages & files at rest is stored as a randomly generated 256-bit key
 *   (and can also be re-derived when needed) so existing messages remain readable after password rotation.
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
        private const val KEY_PWD_HASH = "pwd_hash"
        private const val KEY_PWD_SALT = "pwd_salt"
        private const val KEY_PWD_ITERS = "pwd_iters"
        private const val KEY_MASTER_KEY = "master_aes_key_b64"
    }

    init {
        if (!prefs.contains(KEY_PWD_HASH)) {
            setPassword(DEFAULT_PASSWORD)
        }
        if (!prefs.contains(KEY_MASTER_KEY)) {
            val keyBytes = ByteArray(32)
            SecureRandom().nextBytes(keyBytes)
            prefs.edit()
                .putString(KEY_MASTER_KEY, Base64.getEncoder().encodeToString(keyBytes))
                .apply()
        }
    }

    fun getPort(): Int = prefs.getInt(KEY_PORT, DEFAULT_PORT).coerceIn(1024, 65535)

    fun setPort(port: Int) {
        prefs.edit().putInt(KEY_PORT, port.coerceIn(1024, 65535)).apply()
    }

    fun getHostLabel(): String = prefs.getString(KEY_HOST_LABEL, DEFAULT_HOST_LABEL) ?: DEFAULT_HOST_LABEL

    fun setHostLabel(label: String) {
        prefs.edit().putString(KEY_HOST_LABEL, label.trim().ifBlank { DEFAULT_HOST_LABEL }.take(32)).apply()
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
        val encoded = prefs.getString(KEY_MASTER_KEY, null)
            ?: error("Master AES key is missing")
        val bytes = Base64.getDecoder().decode(encoded)
        return AesGcmCrypto.keyFromBytes(bytes)
    }

    fun isUsingDefaultPassword(): Boolean = verifyPassword(DEFAULT_PASSWORD)
}
