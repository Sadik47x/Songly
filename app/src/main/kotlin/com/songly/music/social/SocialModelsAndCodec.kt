package com.songly.music.social

import java.security.MessageDigest
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
enum class FriendStatus {
    PENDING_OUTGOING,
    ACCEPTED
}

@Serializable
data class SocialProfile(
    val handle: String = "",
    val displayName: String = "",
    val ownerId: String = "",
    val publicKeyB64: String = "",
    val privateKeyB64: String = "",
    val notificationsEnabled: Boolean = true,
    val hasRecoveryPin: Boolean = false,
    val nextHandleChangeAvailableAtMs: Long = 0L,
    val migratedToD1: Boolean = false
)

@Serializable
data class FriendRecord(
    val handle: String,
    val displayName: String,
    val status: FriendStatus = FriendStatus.ACCEPTED,
    val addedAtMs: Long = 0L,
    val publicKeyB64: String = "",
    val activePartyPin: String = "",
    val activeTrackTitle: String = "",
    val activeInviteAtMs: Long = 0L,
    val tasteSignatureJson: String = ""
)

@Serializable
data class IncomingFriendRequest(
    val fromHandle: String,
    val fromDisplayName: String,
    val fromPublicKeyB64: String = "",
    val receivedAtMs: Long
)

@Serializable
data class IncomingPartyInvite(
    val inviteId: String,
    val hostHandle: String,
    val hostDisplayName: String,
    val pin: String,
    val inviteToken: String = "",
    val trackTitle: String = "",
    val trackArtist: String = "",
    val receivedAtMs: Long
)

@Serializable
data class HandleClaimPayload(
    val handle: String,
    val ownerId: String,
    val displayName: String,
    val publicKeyB64: String = "",
    val signatureB64: String = "",
    val claimedAtMs: Long
)

@Serializable
data class SocialInboxEnvelope(
    val id: String = "",
    val type: String, // FRIEND_REQUEST, FRIEND_ACCEPT, FRIEND_REMOVE, HANDLE_RENAME, PARTY_INVITE, TASTE_SHARE
    val fromHandle: String = "",
    val previousHandle: String = "",
    val fromDisplayName: String = "",
    val fromOwnerId: String = "",
    val senderPubKeyB64: String = "",
    val signatureB64: String = "",
    val pin: String = "",
    val inviteToken: String = "",
    val trackTitle: String = "",
    val trackArtist: String = "",
    val tasteSignatureJson: String = "",
    val sentAtMs: Long = 0L
)

@Serializable
data class SocialPersistedState(
    val profile: SocialProfile = SocialProfile(),
    val friends: List<FriendRecord> = emptyList(),
    val incomingRequests: List<IncomingFriendRequest> = emptyList(),
    val incomingInvites: List<IncomingPartyInvite> = emptyList(),
    val processedEnvelopeIds: List<String> = emptyList()
)

object SocialJson {
    val codec: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun encodePersisted(state: SocialPersistedState): String =
        codec.encodeToString(SocialPersistedState.serializer(), state)

    fun decodePersistedOrNull(raw: String): SocialPersistedState? =
        runCatching { codec.decodeFromString(SocialPersistedState.serializer(), raw) }.getOrNull()

    fun encodeInbox(env: SocialInboxEnvelope): String =
        codec.encodeToString(SocialInboxEnvelope.serializer(), env)

    fun decodeInboxOrNull(raw: String): SocialInboxEnvelope? =
        runCatching { codec.decodeFromString(SocialInboxEnvelope.serializer(), raw) }.getOrNull()

    fun encodeHandleClaim(claim: HandleClaimPayload): String =
        codec.encodeToString(HandleClaimPayload.serializer(), claim)

    fun decodeHandleClaimOrNull(raw: String): HandleClaimPayload? =
        runCatching { codec.decodeFromString(HandleClaimPayload.serializer(), raw) }.getOrNull()
}

object SocialHandleHelper {
    private val HANDLE_REGEX = Regex("^[a-z0-9_]{3,20}$")

    fun normalizeHandle(raw: String): String =
        raw.trim().removePrefix("@").lowercase()

    fun filterTyping(raw: String): String =
        raw.removePrefix("@")
            .lowercase()
            .filter { it in 'a'..'z' || it in '0'..'9' || it == '_' }
            .take(20)

    fun isValidHandle(raw: String): Boolean =
        HANDLE_REGEX.matches(normalizeHandle(raw))

    fun handleClaimNtfyTopic(handle: String): String =
        "songly_handle_v1_${sha256Prefix("handle:" + normalizeHandle(handle))}"

    fun inboxMqttTopic(handle: String): String =
        "songly/inbox/v1/${sha256Prefix("inbox:" + normalizeHandle(handle))}"

    fun inboxNtfyTopic(handle: String): String =
        "songly_inbox_v1_${sha256Prefix("inbox:" + normalizeHandle(handle))}"

    private fun sha256Prefix(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(input.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.take(24)
    }
}
