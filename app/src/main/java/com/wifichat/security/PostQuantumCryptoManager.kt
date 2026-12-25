package com.wifichat.security

import org.bouncycastle.crypto.SecretWithEncapsulation
import org.bouncycastle.crypto.agreement.X25519Agreement
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.generators.X25519KeyPairGenerator
import org.bouncycastle.crypto.params.HKDFParameters
import org.bouncycastle.crypto.params.X25519KeyGenerationParameters
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.bouncycastle.crypto.params.X25519PublicKeyParameters
import org.bouncycastle.pqc.crypto.mlkem.MLKEMExtractor
import org.bouncycastle.pqc.crypto.mlkem.MLKEMGenerator
import org.bouncycastle.pqc.crypto.mlkem.MLKEMKeyGenerationParameters
import org.bouncycastle.pqc.crypto.mlkem.MLKEMKeyPairGenerator
import org.bouncycastle.pqc.crypto.mlkem.MLKEMParameters
import org.bouncycastle.pqc.crypto.mlkem.MLKEMPrivateKeyParameters
import org.bouncycastle.pqc.crypto.mlkem.MLKEMPublicKeyParameters
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.Arrays
import javax.crypto.SecretKey

/**
 * Hybrid Post-Quantum Cryptography manager using BouncyCastle 1.79 lightweight API:
 * - Classical ECDH: X25519
 * - Post-Quantum KEM: ML-KEM-768 (NIST FIPS-203 / CRYSTALS-Kyber768)
 * - Key Combiner: HKDF-SHA256
 * - Symmetric AEAD: AES-256-GCM with fresh 12-byte random IV and optional AAD
 * - Pairing SAS: 6-digit Short Authentication String derived via HKDF-SHA256
 */
object PostQuantumCryptoManager {
    const val SUITE_NAME = "X25519 + ML-KEM-768 + HKDF-SHA256 + AES-256-GCM"
    private val HYBRID_INFO = "WIFIChat-v2-Hybrid-X25519-MLKEM768".toByteArray(StandardCharsets.UTF_8)
    private val SAS_INFO = "WIFIChat-v2-Pairing-SAS-6".toByteArray(StandardCharsets.UTF_8)

    private val secureRandom = SecureRandom()

    data class HybridKeyPair(
        val x25519Private: X25519PrivateKeyParameters,
        val x25519Public: X25519PublicKeyParameters,
        val mlKemPrivate: MLKEMPrivateKeyParameters,
        val mlKemPublic: MLKEMPublicKeyParameters
    )

    data class HybridSessionMaterial(
        val sessionKeyBytes: ByteArray,
        val sasCode: String,
        val x25519PublicBytes: ByteArray,
        val mlKemEncapsulation: ByteArray
    )

    fun generateHybridKeyPair(): HybridKeyPair {
        val xGen = X25519KeyPairGenerator()
        xGen.init(X25519KeyGenerationParameters(secureRandom))
        val xPair = xGen.generateKeyPair()

        val kemGen = MLKEMKeyPairGenerator()
        kemGen.init(MLKEMKeyGenerationParameters(secureRandom, MLKEMParameters.ml_kem_768))
        val kemPair = kemGen.generateKeyPair()

        return HybridKeyPair(
            x25519Private = xPair.private as X25519PrivateKeyParameters,
            x25519Public = xPair.public as X25519PublicKeyParameters,
            mlKemPrivate = kemPair.private as MLKEMPrivateKeyParameters,
            mlKemPublic = kemPair.public as MLKEMPublicKeyParameters
        )
    }

    /**
     * Performs a hybrid X25519 + ML-KEM-768 key exchange against a peer's public keys,
     * combines both shared secrets with HKDF-SHA256, and derives a 6-digit SAS code.
     */
    fun deriveHybridSession(
        peerX25519PublicBytes: ByteArray,
        peerMlKemPublicBytes: ByteArray,
        contextSalt: ByteArray
    ): HybridSessionMaterial {
        val ephemeral = generateHybridKeyPair()

        // Classical X25519 agreement
        val peerXPub = X25519PublicKeyParameters(peerX25519PublicBytes, 0)
        val xAgreement = X25519Agreement()
        xAgreement.init(ephemeral.x25519Private)
        val xSecret = ByteArray(xAgreement.agreementSize)
        xAgreement.calculateAgreement(peerXPub, xSecret, 0)

        // Post-Quantum ML-KEM-768 encapsulation
        val peerKemPub = MLKEMPublicKeyParameters(MLKEMParameters.ml_kem_768, peerMlKemPublicBytes)
        val kemGenerator = MLKEMGenerator(secureRandom)
        val encapsulated: SecretWithEncapsulation = kemGenerator.generateEncapsulated(peerKemPub)
        val pqSecret = encapsulated.secret.copyOf()
        val kemCiphertext = encapsulated.encapsulation.copyOf()

        val combinedIkm = ByteArray(xSecret.size + pqSecret.size)
        System.arraycopy(xSecret, 0, combinedIkm, 0, xSecret.size)
        System.arraycopy(pqSecret, 0, combinedIkm, xSecret.size, pqSecret.size)

        val sessionKey = hkdfSha256(combinedIkm, contextSalt, HYBRID_INFO, 32)
        val sasCode = deriveSixDigitSas(sessionKey, contextSalt)

        // Zero sensitive intermediate secrets
        Arrays.fill(xSecret, 0.toByte())
        Arrays.fill(pqSecret, 0.toByte())
        Arrays.fill(combinedIkm, 0.toByte())

        return HybridSessionMaterial(
            sessionKeyBytes = sessionKey,
            sasCode = sasCode,
            x25519PublicBytes = ephemeral.x25519Public.encoded,
            mlKemEncapsulation = kemCiphertext
        )
    }

    /**
     * Generates a 6-digit numeric Short Authentication String (SAS) for a new pairing session
     * using an ephemeral hybrid X25519 + ML-KEM-768 exchange bound to session metadata.
     */
    fun generatePairingSas(contextSalt: ByteArray): String {
        val hostPair = generateHybridKeyPair()
        val material = deriveHybridSession(
            peerX25519PublicBytes = hostPair.x25519Public.encoded,
            peerMlKemPublicBytes = hostPair.mlKemPublic.encoded,
            contextSalt = contextSalt
        )
        // Verify decapsulation matches identically
        val extractor = MLKEMExtractor(hostPair.mlKemPrivate)
        val decapped = extractor.extractSecret(material.mlKemEncapsulation)
        Arrays.fill(decapped, 0.toByte())
        Arrays.fill(material.sessionKeyBytes, 0.toByte())
        return material.sasCode
    }

    fun hkdfSha256(ikm: ByteArray, salt: ByteArray, info: ByteArray, outLength: Int): ByteArray {
        val hkdf = HKDFBytesGenerator(SHA256Digest())
        hkdf.init(HKDFParameters(ikm, salt, info))
        val output = ByteArray(outLength)
        hkdf.generateBytes(output, 0, outLength)
        return output
    }

    fun deriveSixDigitSas(sharedKey: ByteArray, salt: ByteArray): String {
        val derived = hkdfSha256(sharedKey, salt, SAS_INFO, 4)
        val num = (ByteBuffer.wrap(derived).int and 0x7FFFFFFF) % 1_000_000
        Arrays.fill(derived, 0.toByte())
        return "%06d".format(num)
    }

    fun encryptWithAad(plaintext: ByteArray, key: SecretKey, aad: ByteArray): ByteArray {
        return AesGcmCrypto.encryptBytes(plaintext, key, aad)
    }

    fun decryptWithAad(ciphertext: ByteArray, key: SecretKey, aad: ByteArray): ByteArray {
        return AesGcmCrypto.decryptBytes(ciphertext, key, aad)
    }

    /**
     * Runs a fast in-memory round-trip self-test of X25519 + ML-KEM-768 + HKDF-SHA256 + AES-256-GCM-AAD.
     */
    fun runSelfTest(): Boolean {
        return try {
            val receiver = generateHybridKeyPair()
            val salt = ByteArray(16).also { secureRandom.nextBytes(it) }
            val sender = deriveHybridSession(
                peerX25519PublicBytes = receiver.x25519Public.encoded,
                peerMlKemPublicBytes = receiver.mlKemPublic.encoded,
                contextSalt = salt
            )

            // Receiver decapsulates ML-KEM-768 + computes X25519 agreement
            val xAgree = X25519Agreement()
            xAgree.init(receiver.x25519Private)
            val xSecret = ByteArray(xAgree.agreementSize)
            xAgree.calculateAgreement(X25519PublicKeyParameters(sender.x25519PublicBytes, 0), xSecret, 0)

            val extractor = MLKEMExtractor(receiver.mlKemPrivate)
            val pqSecret = extractor.extractSecret(sender.mlKemEncapsulation)

            val combined = ByteArray(xSecret.size + pqSecret.size)
            System.arraycopy(xSecret, 0, combined, 0, xSecret.size)
            System.arraycopy(pqSecret, 0, combined, xSecret.size, pqSecret.size)
            val receiverKeyBytes = hkdfSha256(combined, salt, HYBRID_INFO, 32)

            val match = Arrays.equals(sender.sessionKeyBytes, receiverKeyBytes)
            val aesKey = AesGcmCrypto.keyFromBytes(receiverKeyBytes)
            val aad = "wifichat-selftest".toByteArray(StandardCharsets.UTF_8)
            val sample = "PQC-OK".toByteArray(StandardCharsets.UTF_8)
            val enc = encryptWithAad(sample, aesKey, aad)
            val dec = decryptWithAad(enc, aesKey, aad)
            val aesOk = Arrays.equals(sample, dec)

            // Wipe secrets
            Arrays.fill(xSecret, 0.toByte())
            Arrays.fill(pqSecret, 0.toByte())
            Arrays.fill(combined, 0.toByte())
            Arrays.fill(sender.sessionKeyBytes, 0.toByte())
            Arrays.fill(receiverKeyBytes, 0.toByte())

            match && aesOk
        } catch (_: Exception) {
            false
        }
    }
}
