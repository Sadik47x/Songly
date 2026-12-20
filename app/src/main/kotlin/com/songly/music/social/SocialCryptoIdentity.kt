package com.songly.music.social

import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
private data class RecoveryKeyBlob(
    val v: Int = 1,
    val iter: Int = 120_000,
    val salt: String,
    val iv: String,
    val ct: String
)

/**
 * Zero-backend ECDSA (secp256r1 / SHA256withECDSA) identity helper preventing `@handle`
 * hijacking, spoofed Friend Request / Remove / Party Invite envelopes, plus zero-knowledge
 * Recovery PIN encryption (`PBKDF2WithHmacSHA256` + `AES-256-GCM`).
 */
object SocialCryptoIdentity {

    private const val CURVE = "secp256r1"
    private const val SIG_ALGO = "SHA256withECDSA"
    private const val PBKDF2_ALGO = "PBKDF2WithHmacSHA256"
    private const val PBKDF2_ITERATIONS = 120_000
    private val secureRandom = SecureRandom()
    private val blobJsonCodec = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun generateKeyPair(): Pair<String, String> {
        val gen = KeyPairGenerator.getInstance("EC")
        gen.initialize(ECGenParameterSpec(CURVE))
        val pair = gen.generateKeyPair()
        val pubB64 = Base64.getEncoder().encodeToString(pair.public.encoded)
        val privB64 = Base64.getEncoder().encodeToString(pair.private.encoded)
        return pubB64 to privB64
    }

    fun signText(message: String, privateKeyPkcs8B64: String): String {
        if (privateKeyPkcs8B64.isBlank()) return ""
        return runCatching {
            val privBytes = Base64.getDecoder().decode(privateKeyPkcs8B64)
            val key = KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(privBytes))
            val sig = Signature.getInstance(SIG_ALGO)
            sig.initSign(key)
            sig.update(message.toByteArray(Charsets.UTF_8))
            Base64.getEncoder().encodeToString(sig.sign())
        }.getOrDefault("")
    }

    fun verifyText(message: String, signatureB64: String, publicKeyX509B64: String): Boolean {
        if (signatureB64.isBlank() || publicKeyX509B64.isBlank()) return false
        return runCatching {
            val pubBytes = Base64.getDecoder().decode(publicKeyX509B64)
            val sigBytes = Base64.getDecoder().decode(signatureB64)
            val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(pubBytes))
            val sig = Signature.getInstance(SIG_ALGO)
            sig.initVerify(key)
            sig.update(message.toByteArray(Charsets.UTF_8))
            sig.verify(sigBytes)
        }.getOrDefault(false)
    }

    fun encryptPrivateKeyWithPin(privateKeyPkcs8B64: String, rawPin: String): String {
        val pin = rawPin.trim()
        require(pin.length in 4..12) { "Recovery PIN must be 4-12 characters" }
        require(privateKeyPkcs8B64.isNotBlank()) { "Missing private key" }

        val salt = ByteArray(16).also { secureRandom.nextBytes(it) }
        val iv = ByteArray(12).also { secureRandom.nextBytes(it) }
        val aesKey = deriveAesKey(pin, salt, PBKDF2_ITERATIONS)

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, aesKey, GCMParameterSpec(128, iv))
        val ciphertext = cipher.doFinal(privateKeyPkcs8B64.toByteArray(Charsets.UTF_8))

        val enc = Base64.getEncoder()
        return blobJsonCodec.encodeToString(
            RecoveryKeyBlob.serializer(),
            RecoveryKeyBlob(
                v = 1,
                iter = PBKDF2_ITERATIONS,
                salt = enc.encodeToString(salt),
                iv = enc.encodeToString(iv),
                ct = enc.encodeToString(ciphertext)
            )
        )
    }

    fun decryptPrivateKeyWithPin(blobJson: String, rawPin: String): String? {
        val pin = rawPin.trim()
        if (pin.length !in 4..12 || blobJson.isBlank()) return null
        return runCatching {
            val obj = blobJsonCodec.decodeFromString(RecoveryKeyBlob.serializer(), blobJson)
            val iterations = obj.iter.coerceIn(10_000, 300_000)
            val dec = Base64.getDecoder()
            val salt = dec.decode(obj.salt)
            val iv = dec.decode(obj.iv)
            val ct = dec.decode(obj.ct)
            val aesKey = deriveAesKey(pin, salt, iterations)

            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, aesKey, GCMParameterSpec(128, iv))
            val plain = cipher.doFinal(ct).toString(Charsets.UTF_8)
            // Validate decoded PKCS8 key structure before accepting
            KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(dec.decode(plain)))
            plain
        }.getOrNull()
    }

    private fun deriveAesKey(pin: String, salt: ByteArray, iterations: Int): SecretKeySpec {
        val spec = PBEKeySpec(pin.toCharArray(), salt, iterations, 256)
        val factory = SecretKeyFactory.getInstance(PBKDF2_ALGO)
        val raw = factory.generateSecret(spec).encoded
        spec.clearPassword()
        return SecretKeySpec(raw, "AES")
    }

    fun claimSigningString(claim: HandleClaimPayload): String =
        "CLAIM|${claim.handle}|${claim.ownerId}|${claim.displayName}|${claim.claimedAtMs}"

    fun signClaim(claim: HandleClaimPayload, privateKeyB64: String): HandleClaimPayload =
        claim.copy(signatureB64 = signText(claimSigningString(claim), privateKeyB64))

    fun verifyClaim(claim: HandleClaimPayload): Boolean =
        verifyText(claimSigningString(claim), claim.signatureB64, claim.publicKeyB64)

    fun inboxSigningString(env: SocialInboxEnvelope): String =
        "${env.id}|${env.type}|${env.fromHandle}|${env.fromOwnerId}|${env.pin}|${env.sentAtMs}"

    fun signInbox(env: SocialInboxEnvelope, publicKeyB64: String, privateKeyB64: String): SocialInboxEnvelope {
        val withPub = env.copy(senderPubKeyB64 = publicKeyB64)
        return withPub.copy(signatureB64 = signText(inboxSigningString(withPub), privateKeyB64))
    }

    fun verifyInbox(env: SocialInboxEnvelope): Boolean =
        verifyText(inboxSigningString(env), env.signatureB64, env.senderPubKeyB64)
}
