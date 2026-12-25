package com.wifichat.security

import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Authenticated encryption helper using AES-256-GCM with fresh 12-byte random IVs
 * and optional Associated Authenticated Data (AAD) to prevent ciphertext tampering/swapping.
 *
 * Binary format: [12-byte IV][ciphertext + 16-byte GCM tag].
 * Text format:
 *   - v1 (legacy, no AAD): "enc:v1:" + Base64([IV][ciphertext + tag])
 *   - v2 (with AAD):       "enc:v2:" + Base64([IV][ciphertext + tag])
 */
object AesGcmCrypto {
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val IV_SIZE_BYTES = 12
    private const val TAG_SIZE_BITS = 128
    const val TEXT_PREFIX_V1 = "enc:v1:"
    const val TEXT_PREFIX_V2 = "enc:v2:"

    private val secureRandom = SecureRandom()

    fun keyFromBytes(keyBytes: ByteArray): SecretKey {
        require(keyBytes.size == 32) { "AES-256 requires a 32-byte key" }
        return SecretKeySpec(keyBytes, "AES")
    }

    fun deriveKey(password: String, saltBase64: String): SecretKey {
        val salt = Base64.getDecoder().decode(saltBase64)
        return keyFromBytes(PasswordHasher.deriveKeyBytes(password, salt))
    }

    fun encryptBytes(plaintext: ByteArray, key: SecretKey, aad: ByteArray? = null): ByteArray {
        val iv = ByteArray(IV_SIZE_BYTES)
        secureRandom.nextBytes(iv)

        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_SIZE_BITS, iv))
        if (aad != null && aad.isNotEmpty()) {
            cipher.updateAAD(aad)
        }
        val cipherBytes = cipher.doFinal(plaintext)

        val output = ByteArray(iv.size + cipherBytes.size)
        System.arraycopy(iv, 0, output, 0, iv.size)
        System.arraycopy(cipherBytes, 0, output, iv.size, cipherBytes.size)
        return output
    }

    fun decryptBytes(payload: ByteArray, key: SecretKey, aad: ByteArray? = null): ByteArray {
        require(payload.size > IV_SIZE_BYTES + (TAG_SIZE_BITS / 8)) {
            "Encrypted payload is too short"
        }
        val iv = payload.copyOfRange(0, IV_SIZE_BYTES)
        val cipherBytes = payload.copyOfRange(IV_SIZE_BYTES, payload.size)

        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_SIZE_BITS, iv))
        if (aad != null && aad.isNotEmpty()) {
            cipher.updateAAD(aad)
        }
        return cipher.doFinal(cipherBytes)
    }

    fun encryptText(plaintext: String, key: SecretKey, aad: ByteArray? = null): String {
        val encrypted = encryptBytes(plaintext.toByteArray(StandardCharsets.UTF_8), key, aad)
        val prefix = if (aad != null && aad.isNotEmpty()) TEXT_PREFIX_V2 else TEXT_PREFIX_V1
        return prefix + Base64.getEncoder().encodeToString(encrypted)
    }

    fun decryptText(encoded: String, key: SecretKey, aad: ByteArray? = null): String {
        return when {
            encoded.startsWith(TEXT_PREFIX_V2) -> {
                val payload = Base64.getDecoder().decode(encoded.removePrefix(TEXT_PREFIX_V2))
                String(decryptBytes(payload, key, aad), StandardCharsets.UTF_8)
            }
            encoded.startsWith(TEXT_PREFIX_V1) -> {
                val payload = Base64.getDecoder().decode(encoded.removePrefix(TEXT_PREFIX_V1))
                String(decryptBytes(payload, key, null), StandardCharsets.UTF_8)
            }
            else -> encoded
        }
    }
}
