package com.example.security

import android.util.Base64
import org.bouncycastle.pqc.crypto.mlkem.MLKEMExtractor
import org.bouncycastle.pqc.crypto.mlkem.MLKEMGenerator
import org.bouncycastle.pqc.crypto.mlkem.MLKEMKeyGenerationParameters
import org.bouncycastle.pqc.crypto.mlkem.MLKEMKeyPairGenerator
import org.bouncycastle.pqc.crypto.mlkem.MLKEMParameters
import org.bouncycastle.pqc.crypto.mlkem.MLKEMPrivateKeyParameters
import org.bouncycastle.pqc.crypto.mlkem.MLKEMPublicKeyParameters
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Post-Quantum Wi-Fi Pairing Cryptography (`OURSAFE_PAIR_PQ_V2`).
 *
 * Combines **NIST FIPS 203 ML-KEM-1024** (Security Category 5) ephemeral key encapsulation
 * with a salted **PBKDF2-HMAC-SHA256** pairing PIN key via **RFC 5869 HKDF-SHA256** bound to
 * the full length-prefixed handshake transcript.
 *
 * Security properties:
 * - Passive LAN eavesdroppers (classical or future quantum computers) cannot perform offline
 *   brute-force guessing against the 6-digit pairing PIN because both the client MAC proof and
 *   the AES-256-GCM transport key require the ephemeral 256-bit ML-KEM-1024 shared secret.
 * - Mutual authentication: both Joiner (`clientProof`) and Host (`serverProof`) prove knowledge
 *   of the combined ML-KEM-1024 + PIN session key bound to the exact transcript.
 * - Uses Bouncy Castle's direct lightweight API to avoid any conflict with Android's built-in
 *   legacy JCA `"BC"` provider.
 */
class PostQuantumPairingCrypto(
    private val secureRandom: SecureRandom = SecureRandom()
) {
    data class EphemeralKemKeyPair(
        val encapsulationKeyBase64: String,
        val privateKey: MLKEMPrivateKeyParameters
    )

    data class EncapsulationResult(
        val ciphertextBase64: String,
        val sharedSecret: ByteArray
    )

    data class PairingSessionKeys(
        val clientMacKey: ByteArray,
        val serverMacKey: ByteArray,
        val aeadKeyBytes: ByteArray,
        val transcriptHashHex: String
    ) {
        val aeadKeyBase64: String
            get() = Base64.encodeToString(aeadKeyBytes, Base64.NO_WRAP)

        fun wipe() {
            clientMacKey.fill(0)
            serverMacKey.fill(0)
            aeadKeyBytes.fill(0)
        }
    }

    fun generateEphemeralKeyPair(): EphemeralKemKeyPair {
        val generator = MLKEMKeyPairGenerator()
        generator.init(MLKEMKeyGenerationParameters(secureRandom, MLKEMParameters.ml_kem_1024))
        val pair = generator.generateKeyPair()
        val pub = pair.public as MLKEMPublicKeyParameters
        val priv = pair.private as MLKEMPrivateKeyParameters
        val encodedEk = pub.encoded
        require(encodedEk.size == ML_KEM_1024_EK_BYTES) {
            "Unexpected ML-KEM-1024 public key length: ${encodedEk.size}"
        }
        return EphemeralKemKeyPair(
            encapsulationKeyBase64 = Base64.encodeToString(encodedEk, Base64.NO_WRAP),
            privateKey = priv
        )
    }

    fun encapsulate(encapsulationKeyBase64: String): EncapsulationResult {
        val ekBytes = runCatching { Base64.decode(encapsulationKeyBase64, Base64.NO_WRAP) }.getOrNull()
            ?: throw IllegalArgumentException("Malformed ML-KEM-1024 public key.")
        require(ekBytes.size == ML_KEM_1024_EK_BYTES) {
            "Invalid ML-KEM-1024 public key size (${ekBytes.size} bytes)."
        }
        val pubParams = MLKEMPublicKeyParameters(MLKEMParameters.ml_kem_1024, ekBytes)
        val kemGen = MLKEMGenerator(secureRandom)
        val secretWithEncap = kemGen.generateEncapsulated(pubParams)
        val ciphertext = secretWithEncap.encapsulation
        val sharedSecret = secretWithEncap.secret.copyOf()
        require(ciphertext.size == ML_KEM_1024_CT_BYTES && sharedSecret.size == ML_KEM_SHARED_SECRET_BYTES) {
            "Unexpected ML-KEM-1024 encapsulation output size."
        }
        return EncapsulationResult(
            ciphertextBase64 = Base64.encodeToString(ciphertext, Base64.NO_WRAP),
            sharedSecret = sharedSecret
        )
    }

    fun decapsulate(privateKey: MLKEMPrivateKeyParameters, ciphertextBase64: String): ByteArray {
        val ctBytes = runCatching { Base64.decode(ciphertextBase64, Base64.NO_WRAP) }.getOrNull()
            ?: throw IllegalArgumentException("Malformed ML-KEM-1024 ciphertext.")
        require(ctBytes.size == ML_KEM_1024_CT_BYTES) {
            "Invalid ML-KEM-1024 ciphertext size (${ctBytes.size} bytes)."
        }
        val extractor = MLKEMExtractor(privateKey)
        val sharedSecret = extractor.extractSecret(ctBytes)
        require(sharedSecret.size == ML_KEM_SHARED_SECRET_BYTES) {
            "Unexpected ML-KEM-1024 shared secret size."
        }
        return sharedSecret
    }

    /**
     * Length-prefixed SHA-256 transcript digest binding every handshake parameter,
     * including the ephemeral ML-KEM-1024 encapsulation key and ciphertext.
     */
    fun computeTranscriptHash(
        hostDeviceId: String,
        hostNonce: String,
        clientNonce: String,
        saltBase64: String,
        kemEkBase64: String,
        kemCtBase64: String
    ): ByteArray {
        val out = ByteArrayOutputStream()
        fun writePart(part: String) {
            val bytes = part.toByteArray(Charsets.UTF_8)
            out.write(ByteBuffer.allocate(4).putInt(bytes.size).array())
            out.write(bytes)
        }
        writePart(PROTOCOL_DOMAIN)
        writePart(KEM_ALGORITHM_ID)
        writePart(hostDeviceId)
        writePart(hostNonce)
        writePart(clientNonce)
        writePart(saltBase64)
        writePart(kemEkBase64)
        writePart(kemCtBase64)
        return MessageDigest.getInstance("SHA-256").digest(out.toByteArray())
    }

    /**
     * Combines the 256-bit ML-KEM-1024 shared secret and 256-bit PBKDF2 PIN key using
     * RFC 5869 HKDF-SHA256 salted by the transcript hash to derive separate domain-bound keys
     * for client authentication, server authentication, and AES-256-GCM transport encryption.
     */
    fun derivePairingSessionKeys(
        kemSharedSecret: ByteArray,
        pinKeyBase64: String,
        transcriptHash: ByteArray
    ): PairingSessionKeys {
        require(kemSharedSecret.size == ML_KEM_SHARED_SECRET_BYTES) { "Invalid KEM shared secret length" }
        val pinKeyBytes = Base64.decode(pinKeyBase64, Base64.NO_WRAP)
        require(pinKeyBytes.size == 32) { "Invalid PIN key length" }
        val ikm = ByteArray(kemSharedSecret.size + pinKeyBytes.size)
        System.arraycopy(kemSharedSecret, 0, ikm, 0, kemSharedSecret.size)
        System.arraycopy(pinKeyBytes, 0, ikm, kemSharedSecret.size, pinKeyBytes.size)
        return try {
            val prk = hkdfExtract(salt = transcriptHash, ikm = ikm)
            try {
                val clientMacKey = hkdfExpand(prk, INFO_CLIENT_MAC, 32)
                val serverMacKey = hkdfExpand(prk, INFO_SERVER_MAC, 32)
                val aeadKey = hkdfExpand(prk, INFO_AEAD_KEY, 32)
                val transcriptHex = transcriptHash.joinToString("") { "%02x".format(it) }
                PairingSessionKeys(
                    clientMacKey = clientMacKey,
                    serverMacKey = serverMacKey,
                    aeadKeyBytes = aeadKey,
                    transcriptHashHex = transcriptHex
                )
            } finally {
                prk.fill(0)
            }
        } finally {
            pinKeyBytes.fill(0)
            ikm.fill(0)
        }
    }

    fun computeMacBase64(macKey: ByteArray, transcriptHash: ByteArray): String {
        val mac = Mac.getInstance(HMAC_SHA256)
        mac.init(SecretKeySpec(macKey, HMAC_SHA256))
        val tag = mac.doFinal(transcriptHash)
        return Base64.encodeToString(tag, Base64.NO_WRAP)
    }

    private fun hkdfExtract(salt: ByteArray, ikm: ByteArray): ByteArray {
        val effectiveSalt = if (salt.isEmpty()) ByteArray(32) else salt
        val mac = Mac.getInstance(HMAC_SHA256)
        mac.init(SecretKeySpec(effectiveSalt, HMAC_SHA256))
        return mac.doFinal(ikm)
    }

    private fun hkdfExpand(prk: ByteArray, info: ByteArray, length: Int): ByteArray {
        require(length in 1..(255 * 32)) { "Invalid HKDF length" }
        val mac = Mac.getInstance(HMAC_SHA256)
        val result = ByteArray(length)
        var t = ByteArray(0)
        var offset = 0
        var counter = 1
        while (offset < length) {
            mac.init(SecretKeySpec(prk, HMAC_SHA256))
            mac.update(t)
            mac.update(info)
            mac.update(counter.toByte())
            t = mac.doFinal()
            val toCopy = minOf(t.size, length - offset)
            System.arraycopy(t, 0, result, offset, toCopy)
            offset += toCopy
            counter++
        }
        t.fill(0)
        return result
    }

    companion object {
        const val PROTOCOL_VERSION = 2
        const val PROTOCOL_DOMAIN = "OURSAFE_PAIR_PQ_V2"
        const val KEM_ALGORITHM_ID = "ML-KEM-1024"
        const val ML_KEM_1024_EK_BYTES = 1568
        const val ML_KEM_1024_CT_BYTES = 1568
        const val ML_KEM_SHARED_SECRET_BYTES = 32

        private const val HMAC_SHA256 = "HmacSHA256"
        private val INFO_CLIENT_MAC = "oursafe-pq-v2-client-mac".toByteArray(Charsets.UTF_8)
        private val INFO_SERVER_MAC = "oursafe-pq-v2-server-mac".toByteArray(Charsets.UTF_8)
        private val INFO_AEAD_KEY = "oursafe-pq-v2-aead-key".toByteArray(Charsets.UTF_8)
    }
}
