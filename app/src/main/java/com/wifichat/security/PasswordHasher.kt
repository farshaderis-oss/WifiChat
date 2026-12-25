package com.wifichat.security

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * Salted PBKDF2-HMAC-SHA256 password hashing helper.
 * Never stores or logs plaintext passwords.
 */
object PasswordHasher {
    private const val ALGORITHM = "PBKDF2WithHmacSHA256"
    private const val ITERATIONS = 100_000
    private const val SALT_BYTES = 16
    private const val KEY_LENGTH_BITS = 256

    private val secureRandom = SecureRandom()

    data class HashedPassword(
        val hashBase64: String,
        val saltBase64: String,
        val iterations: Int = ITERATIONS
    )

    fun hashPassword(password: String): HashedPassword {
        val salt = ByteArray(SALT_BYTES)
        secureRandom.nextBytes(salt)
        val hash = pbkdf2(password.toCharArray(), salt, ITERATIONS, KEY_LENGTH_BITS)
        return HashedPassword(
            hashBase64 = Base64.getEncoder().encodeToString(hash),
            saltBase64 = Base64.getEncoder().encodeToString(salt),
            iterations = ITERATIONS
        )
    }

    fun verifyPassword(password: String, expected: HashedPassword): Boolean {
        return try {
            val salt = Base64.getDecoder().decode(expected.saltBase64)
            val expectedHash = Base64.getDecoder().decode(expected.hashBase64)
            val actualHash = pbkdf2(
                password.toCharArray(),
                salt,
                expected.iterations,
                expectedHash.size * 8
            )
            MessageDigest.isEqual(expectedHash, actualHash)
        } catch (_: Exception) {
            false
        }
    }

    fun deriveKeyBytes(password: String, salt: ByteArray, iterations: Int = ITERATIONS): ByteArray {
        return pbkdf2(password.toCharArray(), salt, iterations, KEY_LENGTH_BITS)
    }

    fun randomSalt(): ByteArray {
        val salt = ByteArray(SALT_BYTES)
        secureRandom.nextBytes(salt)
        return salt
    }

    private fun pbkdf2(
        chars: CharArray,
        salt: ByteArray,
        iterations: Int,
        keyLengthBits: Int
    ): ByteArray {
        val spec = PBEKeySpec(chars, salt, iterations, keyLengthBits)
        return try {
            SecretKeyFactory.getInstance(ALGORITHM).generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }
}
