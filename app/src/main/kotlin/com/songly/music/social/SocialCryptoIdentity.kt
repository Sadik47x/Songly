package com.songly.music.social

import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/**
 * Zero-backend ECDSA (secp256r1 / SHA256withECDSA) identity helper preventing `@handle`
 * hijacking and spoofed Friend Request / Remove / Party Invite envelopes.
 */
object SocialCryptoIdentity {

    private const val CURVE = "secp256r1"
    private const val SIG_ALGO = "SHA256withECDSA"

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
