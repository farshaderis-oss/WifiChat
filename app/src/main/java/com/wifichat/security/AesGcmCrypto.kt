package com.wifichat.security

import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Authenticated encryption helper using AES-256-GCM with fresh 12-byte random IVs.
 * Binary format: [12-byte IV][ciphertext + 16-byte GCM tag].
 * Text format:   "enc:v1:" + Base64([IV][ciphertext + tag]).
 */
object AesGcmCrypto {
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val IV_SIZE_BYTES = 12
    private const val TAG_SIZE_BITS = 128
    const val TEXT_PREFIX = "enc:v1:"

    private val secureRandom = SecureRandom()

    fun keyFromBytes(keyBytes: ByteArray): SecretKey {
        require(keyBytes.size == 32) { "AES-256 requires a 32-byte key" }
        return SecretKeySpec(keyBytes, "AES")
    }

    fun deriveKey(password: String, saltBase64: String): SecretKey {
        val salt = Base64.getDecoder().decode(saltBase64)
        return keyFromBytes(PasswordHasher.deriveKeyBytes(password, salt))
    }

    fun encryptBytes(plaintext: ByteArray, key: SecretKey): ByteArray {
        val iv = ByteArray(IV_SIZE_BYTES)
        secureRandom.nextBytes(iv)

        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_SIZE_BITS, iv))
        val cipherBytes = cipher.doFinal(plaintext)

        val output = ByteArray(iv.size + cipherBytes.size)
        System.arraycopy(iv, 0, output, 0, iv.size)
        System.arraycopy(cipherBytes, 0, output, iv.size, cipherBytes.size)
        return output
    }

    fun decryptBytes(payload: ByteArray, key: SecretKey): ByteArray {
        require(payload.size > IV_SIZE_BYTES + (TAG_SIZE_BITS / 8)) {
            "Encrypted payload is too short"
        }
        val iv = payload.copyOfRange(0, IV_SIZE_BYTES)
        val cipherBytes = payload.copyOfRange(IV_SIZE_BYTES, payload.size)

        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_SIZE_BITS, iv))
        return cipher.doFinal(cipherBytes)
    }

    fun encryptText(plaintext: String, key: SecretKey): String {
        val encrypted = encryptBytes(plaintext.toByteArray(StandardCharsets.UTF_8), key)
        return TEXT_PREFIX + Base64.getEncoder().encodeToString(encrypted)
    }

    fun decryptText(encoded: String, key: SecretKey): String {
        if (!encoded.startsWith(TEXT_PREFIX)) {
            return encoded
        }
        val payload = Base64.getDecoder().decode(encoded.removePrefix(TEXT_PREFIX))
        val decrypted = decryptBytes(payload, key)
        return String(decrypted, StandardCharsets.UTF_8)
    }
}
