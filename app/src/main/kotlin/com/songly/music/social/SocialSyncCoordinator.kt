package com.songly.music.social

import android.content.Context
import android.os.Build
import android.os.SystemClock
import com.songly.music.core.model.AudioSourceType
import com.songly.music.core.model.Track
import com.songly.music.playback.PlaybackCoordinator
import com.songly.music.source.api.SourceRegistry
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import timber.log.Timber

enum class SyncRole {
    NONE,
    HOST,
    GUEST
}

data class SocialFeedMessage(
    val id: String,
    val sender: String,
    val body: String,
    val isReaction: Boolean,
    val timestampMs: Long,
    val isSystem: Boolean = false
)

data class PendingJoinRequest(
    val senderId: String,
    val name: String,
    val requestedAtMs: Long
)

data class EndedPartyPrompt(
    val hostName: String,
    val reason: String,
    val closedByTimeout: Boolean = false
)

data class SocialSyncUiState(
    val role: SyncRole = SyncRole.NONE,
    val isConnected: Boolean = false,
    val isWaitingApproval: Boolean = false,
    val requireEntryApproval: Boolean = false,
    val allowParticipantControl: Boolean = false,
    val roomCode: String = "",
    val pairingPin: String = "",
    val hostName: String = "",
    val members: List<String> = emptyList(),
    val pendingJoinRequests: List<PendingJoinRequest> = emptyList(),
    val feed: List<SocialFeedMessage> = emptyList(),
    val estimatedDriftMs: Long = 0L,
    val networkRttMs: Long = 0L,
    val statusMessage: String? = null,
    val profile: SocialProfile = SocialProfile(),
    val isCheckingHandle: Boolean = false,
    val isRefreshingInbox: Boolean = false,
    val friends: List<FriendRecord> = emptyList(),
    val incomingRequests: List<IncomingFriendRequest> = emptyList(),
    val incomingInvites: List<IncomingPartyInvite> = emptyList(),
    val endedPartyPrompt: EndedPartyPrompt? = null
)

/**
 * Manages online Party Sync rooms, guest entry review, NTP clock tracking,
 * shared playback commands, and ECDSA-signed friend invites over MQTT/ntfy.
 */
@Singleton
class SocialSyncCoordinator @Inject constructor(
    @ApplicationContext private val context: Context,
    private val playbackCoordinator: PlaybackCoordinator,
    private val okHttpClient: OkHttpClient,
    private val sourceRegistry: SourceRegistry,
    private val notificationManager: SocialNotificationManager
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val prefs = context.getSharedPreferences("songly_social", Context.MODE_PRIVATE)
    private val ntfyJson = Json { ignoreUnknownKeys = true }

    private var persisted: SocialPersistedState = loadOrCreatePersistedState()
    private val stateLock = Any()

    private val _uiState = MutableStateFlow(buildInitialUiState())
    val uiState: StateFlow<SocialSyncUiState> = _uiState.asStateFlow()
    val playbackState: StateFlow<com.songly.music.core.model.PlaybackUiState> = playbackCoordinator.uiState

    private var onlineRelay: OnlinePinRelaySession? = null
    private val roomStateLock = Any()
    private val onlineMembers = LinkedHashSet<String>()
    private val admittedGuestIds = LinkedHashSet<String>()
    private val confirmedGuestIds = LinkedHashSet<String>()
    private val invitedTokens = LinkedHashSet<String>()
    private val localSenderId: String = UUID.randomUUID().toString().take(12)
    private var hostBroadcastJob: Job? = null
    private var guestControlObserverJob: Job? = null
    private var pingJob: Job? = null
    private val clockTracker = SyncClockTracker()
    @Volatile
    private var estimatedClockOffsetMs: Long = 0L
    @Volatile
    private var lastHostSignalElapsedMs: Long = 0L
    @Volatile
    private var joinedOnlineAtElapsedMs: Long = 0L
    @Volatile
    private var lastAppliedSyncServerMs: Long = 0L
    @Volatile
    private var lastSyncQueueReqAtElapsedMs: Long = 0L
    @Volatile
    private var pendingJoinInviteToken: String = ""
    @Volatile
    private var localParticipantName: String = ""

    private var inboxWs: WebSocket? = null
    private var inboxKeepAliveJob: Job? = null
    private var inboxShutdownJob: Job? = null
    private var activeInboxTopic: String? = null
    private var isAppForeground: Boolean = false
    private var isSocialUiOpen: Boolean = false

    init {
        playbackCoordinator.onTaskRemovedListener = {
            if (_uiState.value.role == SyncRole.HOST) {
                leaveOrStop()
            }
        }
        observePlaybackForInboxLifecycle()
    }

    fun defaultDeviceName(): String =
        Build.MODEL?.takeIf { it.isNotBlank() } ?: "Songly Phone"

    private fun myDisplayLabel(): String =
        localParticipantName.ifBlank {
            persisted.profile.displayName.ifBlank {
                persisted.profile.handle.ifBlank { defaultDeviceName() }
            }
        }

    private fun syncLockStateToPlayer() {
        val s = _uiState.value
        playbackCoordinator.setGuestControlLocked(
            s.role == SyncRole.GUEST && s.isConnected && !s.allowParticipantControl
        )
    }

    fun hasNotificationPermission(): Boolean = notificationManager.hasNotificationPermission()

    fun setAppForeground(foreground: Boolean) {
        isAppForeground = foreground
        evaluateInboxConnectionLifecycle(triggerCatchupPoll = foreground)
        if (!foreground && _uiState.value.role == SyncRole.NONE && !playbackCoordinator.uiState.value.isPlaying) {
            scheduleInboxShutdown()
        }
    }

    fun setSocialUiOpen(open: Boolean) {
        isSocialUiOpen = open
        evaluateInboxConnectionLifecycle(triggerCatchupPoll = open)
    }

    fun clearStatusMessage() {
        _uiState.update { it.copy(statusMessage = null) }
    }

    fun dismissEndedPartyPrompt() {
        _uiState.update { it.copy(endedPartyPrompt = null) }
    }

    fun startOwnPartyFromCurrent(): String {
        dismissEndedPartyPrompt()
        val existing = _uiState.value
        if (existing.role == SyncRole.HOST && existing.pairingPin.isNotBlank()) {
            return existing.pairingPin
        }
        val myName = persisted.profile.displayName.ifBlank {
            persisted.profile.handle.ifBlank { defaultDeviceName() }
        }
        val pin = Random.nextInt(100_000, 999_999).toString()
        startOnlineParty(customPin = pin, displayName = myName)
        return pin
    }

    fun setRequireEntryApproval(require: Boolean) {
        _uiState.update { state ->
            state.copy(
                requireEntryApproval = require,
                statusMessage = if (require) {
                    "Host review ON — you'll approve or decline every entry"
                } else {
                    "Open entry — friends with the PIN join directly"
                }
            )
        }
    }

    fun setAllowParticipantControl(allow: Boolean) {
        _uiState.update { state ->
            state.copy(
                allowParticipantControl = allow,
                statusMessage = if (allow) {
                    "Participants can now control music playback"
                } else {
                    "Host-only music control active"
                }
            )
        }
        val state = _uiState.value
        val relay = onlineRelay
        if (state.role == SyncRole.HOST && relay != null) {
            val p = playbackCoordinator.uiState.value
            sendRoomEnvelope(
                SyncEnvelope(
                    type = "ROOM_SETTINGS",
                    senderId = localSenderId,
                    hostName = state.hostName,
                    pin = state.pairingPin,
                    roomCode = state.roomCode,
                    currentIndex = p.currentIndex.coerceAtLeast(0),
                    positionMs = p.positionMs,
                    isPlaying = p.isPlaying,
                    allowParticipantControl = allow,
                    serverNowMs = System.currentTimeMillis()
                ),
                relay = relay
            )
            appendFeed(
                SyncEnvelope(
                    type = "CHAT",
                    hostName = state.hostName.ifBlank { "Host" },
                    text = if (allow) "allowed participants to control music" else "switched to Host-only controls",
                    serverNowMs = System.currentTimeMillis()
                )
            )
        }
    }

    fun approveJoinRequest(senderId: String) {
        val state = _uiState.value
        if (state.role != SyncRole.HOST) return
        val req = state.pendingJoinRequests.firstOrNull { it.senderId == senderId } ?: return
        notificationManager.cancelEntryApprovalNotification(senderId)
        val (updatedMembers, admittedSnapshot) = synchronized(roomStateLock) {
            admittedGuestIds.add(req.senderId)
            confirmedGuestIds.remove(req.senderId)
            onlineMembers.add(req.name)
            onlineMembers.toList() to admittedGuestIds.toList()
        }
        val remainingPending = state.pendingJoinRequests.filterNot { it.senderId == senderId }
        _uiState.update {
            it.copy(
                members = updatedMembers,
                pendingJoinRequests = remainingPending,
                statusMessage = "Allowed ${req.name} into the party"
            )
        }
        val p = playbackCoordinator.uiState.value
        val pin = state.pairingPin
        val hostLabel = state.hostName
        val sendWelcomePacket = {
            sendRoomEnvelope(
                SyncEnvelope(
                    type = "WELCOME",
                    senderId = localSenderId,
                    targetSenderId = req.senderId,
                    roomCode = state.roomCode,
                    hostName = hostLabel,
                    pin = pin,
                    members = updatedMembers,
                    admittedIds = admittedSnapshot,
                    currentIndex = p.currentIndex.coerceAtLeast(0),
                    positionMs = p.positionMs,
                    isPlaying = p.isPlaying,
                    allowParticipantControl = _uiState.value.allowParticipantControl,
                    serverNowMs = System.currentTimeMillis(),
                    accepted = true
                ),
                pin = pin
            )
        }
        // Send compact WELCOME immediately (< 500B so MQTT + ntfy both deliver reliably)
        sendWelcomePacket()
        sendRoomEnvelope(
            SyncEnvelope(
                type = "MEMBERS",
                senderId = localSenderId,
                members = updatedMembers,
                admittedIds = admittedSnapshot
            ),
            pin = pin
        )
        if (p.queue.isNotEmpty()) {
            val (windowQueue, windowIdx) = SyncJson.fitQueueWindow(p.queue, p.currentIndex)
            sendRoomEnvelope(
                SyncEnvelope(
                    type = "QUEUE_UPDATE",
                    senderId = localSenderId,
                    targetSenderId = req.senderId,
                    hostName = hostLabel,
                    pin = pin,
                    roomCode = state.roomCode,
                    queue = windowQueue,
                    currentIndex = windowIdx,
                    positionMs = p.positionMs,
                    isPlaying = p.isPlaying,
                    allowParticipantControl = state.allowParticipantControl,
                    admittedIds = admittedSnapshot,
                    serverNowMs = System.currentTimeMillis()
                ),
                pin = pin
            )
        }
        // Confirm admission with brief retries until guest's PING confirms arrival
        scope.launch {
            for (waitMs in listOf(900L, 2_200L)) {
                delay(waitMs)
                val current = _uiState.value
                if (current.role != SyncRole.HOST || current.pairingPin != pin) break
                val stillWaitingConfirm = synchronized(roomStateLock) {
                    req.senderId in admittedGuestIds && req.senderId !in confirmedGuestIds
                }
                if (!stillWaitingConfirm) break
                sendWelcomePacket()
            }
        }
    }

    fun declineJoinRequest(senderId: String) {
        val state = _uiState.value
        if (state.role != SyncRole.HOST) return
        val req = state.pendingJoinRequests.firstOrNull { it.senderId == senderId } ?: return
        notificationManager.cancelEntryApprovalNotification(senderId)
        synchronized(roomStateLock) {
            admittedGuestIds.remove(req.senderId)
            confirmedGuestIds.remove(req.senderId)
        }
        _uiState.update {
            it.copy(
                pendingJoinRequests = it.pendingJoinRequests.filterNot { r -> r.senderId == senderId },
                statusMessage = "Declined ${req.name}'s entry request"
            )
        }
        sendRoomEnvelope(
            SyncEnvelope(
                type = "WELCOME",
                senderId = localSenderId,
                targetSenderId = req.senderId,
                roomCode = state.roomCode,
                hostName = state.hostName,
                accepted = false,
                error = "Host declined your entry request"
            )
        )
    }

    // Shared room controls (host always permitted; guest gated by room setting)

    fun toggleRoomPlayPause() {
        val state = _uiState.value
        if (state.role == SyncRole.HOST || (state.role == SyncRole.GUEST && state.isConnected && state.allowParticipantControl)) {
            playbackCoordinator.togglePlayPause()
        }
    }

    fun skipRoomNext() {
        val state = _uiState.value
        if (state.role == SyncRole.HOST || (state.role == SyncRole.GUEST && state.isConnected && state.allowParticipantControl)) {
            playbackCoordinator.skipNext()
        }
    }

    fun skipRoomPrevious() {
        val state = _uiState.value
        if (state.role == SyncRole.HOST || (state.role == SyncRole.GUEST && state.isConnected && state.allowParticipantControl)) {
            playbackCoordinator.skipPrevious()
        }
    }

    fun seekRoomTo(positionMs: Long) {
        val state = _uiState.value
        if (state.role == SyncRole.HOST || (state.role == SyncRole.GUEST && state.isConnected && state.allowParticipantControl)) {
            playbackCoordinator.seekTo(positionMs)
        }
    }

    fun setNotificationsEnabled(enabled: Boolean) {
        synchronized(stateLock) {
            persisted = persisted.copy(
                profile = persisted.profile.copy(notificationsEnabled = enabled)
            )
            savePersistedLocked()
        }
        publishSocialCollections(
            status = if (enabled) "Friend & Party alerts enabled" else "Friend & Party alerts paused"
        )
        if (!enabled) {
            notificationManager.cancelAllNotifications()
        }
        evaluateInboxConnectionLifecycle(triggerCatchupPoll = enabled)
    }

    fun claimUsername(rawHandle: String, rawDisplayName: String) {
        val cleanHandle = SocialHandleHelper.normalizeHandle(rawHandle)
        if (!SocialHandleHelper.isValidHandle(cleanHandle)) {
            _uiState.update {
                it.copy(statusMessage = "Username must be 3-20 chars (letters a-z, digits 0-9, or _)")
            }
            return
        }
        val cleanName = rawDisplayName.trim().ifBlank {
            persisted.profile.displayName.ifBlank { cleanHandle }
        }
        val myProfile = persisted.profile
        val myOwnerId = myProfile.ownerId.ifBlank { UUID.randomUUID().toString() }
        val (myPub, myPriv) = if (myProfile.publicKeyB64.isNotBlank() && myProfile.privateKeyB64.isNotBlank()) {
            myProfile.publicKeyB64 to myProfile.privateKeyB64
        } else {
            SocialCryptoIdentity.generateKeyPair()
        }

        _uiState.update { it.copy(isCheckingHandle = true, statusMessage = "Checking @$cleanHandle availability…") }
        scope.launch {
            val claimTopic = SocialHandleHelper.handleClaimNtfyTopic(cleanHandle)
            val existingClaims = pollHandleClaims(claimTopic)
            val conflict = existingClaims.firstOrNull { claim ->
                claim.handle == cleanHandle && (
                    (claim.publicKeyB64.isNotBlank() && claim.publicKeyB64 != myPub && SocialCryptoIdentity.verifyClaim(claim)) ||
                        (claim.ownerId.isNotBlank() && claim.ownerId != myOwnerId && claim.publicKeyB64.isBlank())
                    )
            }
            if (conflict != null) {
                _uiState.update {
                    it.copy(
                        isCheckingHandle = false,
                        statusMessage = "@$cleanHandle is already taken! Try @${cleanHandle}_${Random.nextInt(10, 99)}"
                    )
                }
                return@launch
            }

            val signedClaim = SocialCryptoIdentity.signClaim(
                HandleClaimPayload(
                    handle = cleanHandle,
                    ownerId = myOwnerId,
                    displayName = cleanName,
                    publicKeyB64 = myPub,
                    claimedAtMs = System.currentTimeMillis()
                ),
                privateKeyB64 = myPriv
            )
            val payload = SocialJson.encodeHandleClaim(signedClaim)
            val published = postNtfyMessage(claimTopic, payload)
            synchronized(stateLock) {
                persisted = persisted.copy(
                    profile = persisted.profile.copy(
                        handle = cleanHandle,
                        displayName = cleanName,
                        ownerId = myOwnerId,
                        publicKeyB64 = myPub,
                        privateKeyB64 = myPriv
                    )
                )
                savePersistedLocked()
            }
            closeInboxSocket()
            _uiState.update { it.copy(isCheckingHandle = false) }
            publishSocialCollections(
                status = if (published) {
                    "Unique username @$cleanHandle claimed!"
                } else {
                    "Saved @$cleanHandle locally (offline — will sync once online)"
                }
            )
            evaluateInboxConnectionLifecycle(triggerCatchupPoll = true)
        }
    }

    fun sendFriendRequest(rawTargetHandle: String) {
        val myProfile = persisted.profile
        if (myProfile.handle.isBlank()) {
            _uiState.update { it.copy(statusMessage = "Claim your @username first before adding friends") }
            return
        }
        val targetHandle = SocialHandleHelper.normalizeHandle(rawTargetHandle)
        if (!SocialHandleHelper.isValidHandle(targetHandle)) {
            _uiState.update { it.copy(statusMessage = "Enter a valid friend username (e.g. rahul_07)") }
            return
        }
        if (targetHandle == myProfile.handle) {
            _uiState.update { it.copy(statusMessage = "You can't add yourself as a friend") }
            return
        }
        val existing = persisted.friends.firstOrNull { it.handle == targetHandle }
        if (existing != null && existing.status == FriendStatus.ACCEPTED) {
            _uiState.update { it.copy(statusMessage = "@$targetHandle is already in your Friends list") }
            return
        }

        _uiState.update { it.copy(statusMessage = "Sending friend request to @$targetHandle…") }
        scope.launch {
            val resolvedClaim = pollHandleClaims(SocialHandleHelper.handleClaimNtfyTopic(targetHandle))
                .lastOrNull {
                    it.handle == targetHandle && (it.publicKeyB64.isBlank() || SocialCryptoIdentity.verifyClaim(it))
                }
            val resolvedDisplayName = resolvedClaim?.displayName?.takeIf { it.isNotBlank() } ?: "@$targetHandle"
            val resolvedPubKey = resolvedClaim?.publicKeyB64.orEmpty()

            val envelope = SocialInboxEnvelope(
                id = UUID.randomUUID().toString(),
                type = "FRIEND_REQUEST",
                fromHandle = myProfile.handle,
                fromDisplayName = myProfile.displayName.ifBlank { myProfile.handle },
                fromOwnerId = myProfile.ownerId,
                sentAtMs = System.currentTimeMillis()
            )
            val sent = deliverInboxEnvelope(targetHandle, envelope)
            synchronized(stateLock) {
                val updated = persisted.friends.filterNot { it.handle == targetHandle } + FriendRecord(
                    handle = targetHandle,
                    displayName = resolvedDisplayName,
                    status = FriendStatus.PENDING_OUTGOING,
                    addedAtMs = System.currentTimeMillis(),
                    publicKeyB64 = resolvedPubKey
                )
                persisted = persisted.copy(friends = updated)
                savePersistedLocked()
            }
            publishSocialCollections(
                status = if (sent) {
                    "Friend request sent to @$targetHandle"
                } else {
                    "Couldn't reach relay — check internet connection"
                }
            )
        }
    }

    fun acceptFriendRequest(rawHandle: String) {
        val handle = SocialHandleHelper.normalizeHandle(rawHandle)
        val req = persisted.incomingRequests.firstOrNull { it.fromHandle == handle }
        val displayName = req?.fromDisplayName?.takeIf { it.isNotBlank() } ?: "@$handle"
        notificationManager.cancelFriendRequestNotification(handle)

        synchronized(stateLock) {
            val existingPubKey = persisted.friends.firstOrNull { it.handle == handle }?.publicKeyB64.orEmpty()
            val newFriend = FriendRecord(
                handle = handle,
                displayName = displayName,
                status = FriendStatus.ACCEPTED,
                addedAtMs = System.currentTimeMillis(),
                publicKeyB64 = req?.fromPublicKeyB64?.takeIf { it.isNotBlank() } ?: existingPubKey
            )
            persisted = persisted.copy(
                friends = (persisted.friends.filterNot { it.handle == handle } + newFriend)
                    .sortedByDescending { it.addedAtMs },
                incomingRequests = persisted.incomingRequests.filterNot { it.fromHandle == handle }
            )
            savePersistedLocked()
        }
        publishSocialCollections(status = "$displayName (@$handle) added to Friends!")

        val me = persisted.profile
        if (me.handle.isNotBlank()) {
            scope.launch {
                deliverInboxEnvelope(
                    targetHandle = handle,
                    envelope = SocialInboxEnvelope(
                        id = UUID.randomUUID().toString(),
                        type = "FRIEND_ACCEPT",
                        fromHandle = me.handle,
                        fromDisplayName = me.displayName.ifBlank { me.handle },
                        fromOwnerId = me.ownerId,
                        sentAtMs = System.currentTimeMillis()
                    )
                )
            }
        }
    }

    fun declineFriendRequest(rawHandle: String) {
        val handle = SocialHandleHelper.normalizeHandle(rawHandle)
        notificationManager.cancelFriendRequestNotification(handle)
        synchronized(stateLock) {
            persisted = persisted.copy(
                incomingRequests = persisted.incomingRequests.filterNot { it.fromHandle == handle }
            )
            savePersistedLocked()
        }
        publishSocialCollections()
    }

    fun removeFriend(rawHandle: String) {
        val handle = SocialHandleHelper.normalizeHandle(rawHandle)
        synchronized(stateLock) {
            persisted = persisted.copy(
                friends = persisted.friends.filterNot { it.handle == handle }
            )
            savePersistedLocked()
        }
        publishSocialCollections(status = "Removed @$handle from Friends")

        val me = persisted.profile
        if (me.handle.isNotBlank()) {
            scope.launch {
                deliverInboxEnvelope(
                    targetHandle = handle,
                    envelope = SocialInboxEnvelope(
                        id = UUID.randomUUID().toString(),
                        type = "FRIEND_REMOVE",
                        fromHandle = me.handle,
                        sentAtMs = System.currentTimeMillis()
                    )
                )
            }
        }
    }

    fun inviteFriendToParty(rawHandle: String) {
        val targetHandle = SocialHandleHelper.normalizeHandle(rawHandle)
        val me = persisted.profile
        if (me.handle.isBlank()) {
            _uiState.update { it.copy(statusMessage = "Set your @username first so friends recognize your invite") }
            return
        }
        val myName = me.displayName.ifBlank { me.handle }
        val pinToShare = if (_uiState.value.role == SyncRole.HOST && _uiState.value.pairingPin.isNotBlank()) {
            _uiState.value.pairingPin
        } else {
            val generatedPin = Random.nextInt(100_000, 999_999).toString()
            startOnlineParty(customPin = generatedPin, displayName = myName)
            generatedPin
        }
        val inviteToken = UUID.randomUUID().toString().replace("-", "").take(10)
        synchronized(roomStateLock) { invitedTokens.add(inviteToken) }

        val track = playbackCoordinator.uiState.value.currentTrack
        _uiState.update { it.copy(statusMessage = "Sending party invite to @$targetHandle…") }
        scope.launch {
            val sent = deliverInboxEnvelope(
                targetHandle = targetHandle,
                envelope = SocialInboxEnvelope(
                    id = UUID.randomUUID().toString(),
                    type = "PARTY_INVITE",
                    fromHandle = me.handle,
                    fromDisplayName = myName,
                    pin = pinToShare,
                    inviteToken = inviteToken,
                    trackTitle = track?.title.orEmpty(),
                    trackArtist = track?.artist.orEmpty(),
                    sentAtMs = System.currentTimeMillis()
                )
            )
            _uiState.update {
                it.copy(
                    statusMessage = if (sent) {
                        "Invited @$targetHandle! Party PIN: $pinToShare"
                    } else {
                        "Party live (PIN: $pinToShare), but invite alert failed — check internet"
                    }
                )
            }
        }
    }

    fun joinFromInvite(invite: IncomingPartyInvite) {
        dismissInvite(invite.inviteId, invite.hostHandle)
        val myName = persisted.profile.displayName.ifBlank {
            persisted.profile.handle.ifBlank { defaultDeviceName() }
        }
        joinOnlineParty(invite.pin, myName, inviteToken = invite.inviteToken)
    }

    fun dismissInvite(inviteId: String, hostHandle: String = "") {
        if (hostHandle.isNotBlank()) {
            notificationManager.cancelPartyInviteNotification(hostHandle)
        }
        synchronized(stateLock) {
            persisted = persisted.copy(
                incomingInvites = persisted.incomingInvites.filterNot { it.inviteId == inviteId }
            )
            savePersistedLocked()
        }
        publishSocialCollections()
    }

    fun handleNotificationLaunchAction(
        action: String?,
        friendHandle: String?,
        partyPin: String?,
        inviteId: String?
    ) {
        when (action) {
            SocialNotificationManager.ACTION_ACCEPT_FRIEND -> {
                if (!friendHandle.isNullOrBlank()) {
                    acceptFriendRequest(friendHandle)
                }
            }
            SocialNotificationManager.ACTION_JOIN_PARTY -> {
                if (!inviteId.isNullOrBlank()) {
                    persisted.incomingInvites.firstOrNull { it.inviteId == inviteId }?.let { inv ->
                        joinFromInvite(inv)
                        return
                    }
                }
                if (!partyPin.isNullOrBlank()) {
                    val myName = persisted.profile.displayName.ifBlank {
                        persisted.profile.handle.ifBlank { defaultDeviceName() }
                    }
                    joinOnlineParty(partyPin, myName)
                }
            }
        }
    }

    fun refreshInboxNow() {
        val handle = persisted.profile.handle
        if (handle.isBlank()) return
        _uiState.update { it.copy(isRefreshingInbox = true) }
        scope.launch {
            pollInboxFromNtfy(handle)
            _uiState.update { it.copy(isRefreshingInbox = false) }
        }
    }

    fun startOnlineParty(customPin: String, displayName: String = "") {
        val cleanPin = customPin.trim().ifBlank { Random.nextInt(100_000, 999_999).toString() }
        if (cleanPin.length < 3) {
            _uiState.update { it.copy(statusMessage = "Set a PIN with at least 3 characters (6+ recommended)") }
            return
        }
        val savedRequireApproval = _uiState.value.requireEntryApproval
        val savedAllowParticipant = _uiState.value.allowParticipantControl
        leaveOrStop()
        val hostTitle = displayName.trim().ifBlank {
            persisted.profile.displayName.ifBlank {
                persisted.profile.handle.ifBlank { defaultDeviceName() }
            }
        }
        val topic = SyncPinHelper.onlineTopicForPin(cleanPin)
        val initialMembers = synchronized(roomStateLock) {
            onlineMembers.clear()
            onlineMembers.add("$hostTitle (Host)")
            admittedGuestIds.clear()
            confirmedGuestIds.clear()
            onlineMembers.toList()
        }

        _uiState.update {
            it.copy(
                role = SyncRole.HOST,
                isConnected = false,
                isWaitingApproval = false,
                requireEntryApproval = savedRequireApproval,
                allowParticipantControl = savedAllowParticipant,
                roomCode = "PIN $cleanPin",
                pairingPin = cleanPin,
                hostName = hostTitle,
                members = initialMembers,
                pendingJoinRequests = emptyList(),
                feed = emptyList(),
                estimatedDriftMs = 0L,
                networkRttMs = 0L,
                statusMessage = "Connecting online party (PIN: $cleanPin)…"
            )
        }

        val relay = OnlinePinRelaySession(
            okHttpClient = okHttpClient,
            topic = topic,
            scope = scope,
            onReady = {
                _uiState.update {
                    it.copy(
                        isConnected = true,
                        statusMessage = "Party live! Review incoming entries & share PIN \"$cleanPin\"."
                    )
                }
                startOnlineHostBroadcast(hostTitle, cleanPin)
            },
            onEnvelopeJson = { raw ->
                val env = SyncJson.decodeSealedOrNull(raw, cleanPin) ?: return@OnlinePinRelaySession
                if (env.senderId == localSenderId) return@OnlinePinRelaySession
                handleOnlineHostEnvelope(env, hostTitle, cleanPin)
            },
            onError = { err ->
                _uiState.update {
                    it.copy(isConnected = false, statusMessage = "Online sync interrupted: $err")
                }
            }
        )
        onlineRelay = relay
        relay.connect()
    }

    fun joinOnlineParty(pin: String, guestName: String = "", inviteToken: String = "") {
        val cleanPin = pin.trim()
        if (cleanPin.length < 3) {
            _uiState.update { it.copy(statusMessage = "Enter the Party PIN (3+ chars) to join") }
            return
        }
        leaveOrStop()
        pendingJoinInviteToken = inviteToken.trim()
        val myName = guestName.trim().ifBlank {
            persisted.profile.displayName.ifBlank {
                persisted.profile.handle.ifBlank { defaultDeviceName() }
            }
        }
        localParticipantName = myName
        val topic = SyncPinHelper.onlineTopicForPin(cleanPin)

        _uiState.update {
            it.copy(
                role = SyncRole.GUEST,
                isConnected = false,
                isWaitingApproval = true,
                allowParticipantControl = false,
                roomCode = "PIN $cleanPin",
                pairingPin = cleanPin,
                hostName = myName,
                members = emptyList(),
                pendingJoinRequests = emptyList(),
                feed = emptyList(),
                estimatedDriftMs = 0L,
                networkRttMs = 0L,
                statusMessage = "Requesting entry to party PIN \"$cleanPin\"…"
            )
        }

        val relay = OnlinePinRelaySession(
            okHttpClient = okHttpClient,
            topic = topic,
            scope = scope,
            onReady = {
                sendOnlineJoinAndPingLoop(myName, cleanPin)
            },
            onEnvelopeJson = { raw ->
                val env = SyncJson.decodeSealedOrNull(raw, cleanPin) ?: return@OnlinePinRelaySession
                if (env.senderId == localSenderId) return@OnlinePinRelaySession
                handleOnlineGuestEnvelope(env, myName, cleanPin)
            },
            onError = { err ->
                _uiState.update {
                    it.copy(isConnected = false, isWaitingApproval = false, statusMessage = "Disconnected: $err")
                }
            }
        )
        onlineRelay = relay
        relay.connect()
    }

    fun sendReaction(emoji: String) {
        val current = _uiState.value
        val relay = onlineRelay ?: return
        if (!current.isConnected) return
        val sender = myDisplayLabel()
        val env = SyncEnvelope(
            type = "REACTION",
            senderId = localSenderId,
            emoji = emoji,
            hostName = sender,
            serverNowMs = System.currentTimeMillis()
        )
        appendFeed(env)
        sendRoomEnvelope(env, relay = relay)
    }

    fun sendChat(message: String) {
        val clean = message.trim()
        val current = _uiState.value
        val relay = onlineRelay ?: return
        if (clean.isBlank() || !current.isConnected) return
        val sender = myDisplayLabel()
        val env = SyncEnvelope(
            type = "CHAT",
            senderId = localSenderId,
            text = clean,
            hostName = sender,
            serverNowMs = System.currentTimeMillis()
        )
        appendFeed(env)
        sendRoomEnvelope(env, relay = relay)
    }

    fun leaveOrStop() = leaveOrStopInternal(notifyPeer = true, pauseGuestPlayer = true)

    private fun leaveOrStopInternal(notifyPeer: Boolean, pauseGuestPlayer: Boolean) {
        val prevState = _uiState.value
        val prevRelay = onlineRelay
        if (notifyPeer && prevRelay != null && prevState.role == SyncRole.HOST) {
            sendRoomEnvelope(
                SyncEnvelope(
                    type = "HOST_ENDED",
                    senderId = localSenderId,
                    hostName = prevState.hostName.ifBlank { defaultDeviceName() },
                    text = "Host ended the party",
                    serverNowMs = System.currentTimeMillis()
                ),
                relay = prevRelay,
                pin = prevState.pairingPin
            )
        } else if (prevState.role == SyncRole.GUEST) {
            val guestDisplay = localParticipantName.ifBlank {
                persisted.profile.displayName.ifBlank {
                    persisted.profile.handle.ifBlank { defaultDeviceName() }
                }
            }
            if (notifyPeer && prevRelay != null && prevState.isConnected) {
                sendRoomEnvelope(
                    SyncEnvelope(
                        type = "LEAVE",
                        senderId = localSenderId,
                        name = guestDisplay
                    ),
                    relay = prevRelay,
                    pin = prevState.pairingPin
                )
            }
            if (pauseGuestPlayer && prevState.isConnected) {
                mainScope.launch { playbackCoordinator.pause() }
            }
        }
        prevState.pendingJoinRequests.forEach { req ->
            notificationManager.cancelEntryApprovalNotification(req.senderId)
        }
        hostBroadcastJob?.cancel()
        hostBroadcastJob = null
        guestControlObserverJob?.cancel()
        guestControlObserverJob = null
        pingJob?.cancel()
        pingJob = null
        playbackCoordinator.setGuestControlLocked(false)
        prevRelay?.close()
        onlineRelay = null
        synchronized(roomStateLock) {
            onlineMembers.clear()
            admittedGuestIds.clear()
            confirmedGuestIds.clear()
            invitedTokens.clear()
        }
        clockTracker.reset()
        estimatedClockOffsetMs = 0L
        lastHostSignalElapsedMs = 0L
        joinedOnlineAtElapsedMs = 0L
        lastAppliedSyncServerMs = 0L
        lastSyncQueueReqAtElapsedMs = 0L
        pendingJoinInviteToken = ""
        localParticipantName = ""
        _uiState.update {
            it.copy(
                role = SyncRole.NONE,
                isConnected = false,
                isWaitingApproval = false,
                roomCode = "",
                pairingPin = "",
                hostName = "",
                members = emptyList(),
                pendingJoinRequests = emptyList(),
                feed = emptyList(),
                estimatedDriftMs = 0L,
                networkRttMs = 0L,
                statusMessage = null
            )
        }
    }

    private fun startOnlineHostBroadcast(hostName: String, pin: String) {
        hostBroadcastJob?.cancel()
        hostBroadcastJob = scope.launch {
            var lastTrackId: String? = null
            var lastQueueIds: List<String> = emptyList()
            var lastSentWindowIds: Set<String> = emptySet()
            var lastPlaying: Boolean? = null
            var lastAllowControl: Boolean? = null
            var lastSentPosMs = 0L
            var lastTickSentAt = 0L

            while (isActive && onlineRelay != null && _uiState.value.role == SyncRole.HOST) {
                val p = playbackCoordinator.uiState.value
                val (liveIndex, livePosMs, livePlaying) = playbackCoordinator.livePositionSnapshot()
                val allowCtrl = _uiState.value.allowParticipantControl
                val currIds = p.queue.map { it.id }
                val activeTrack = p.queue.getOrNull(liveIndex) ?: p.currentTrack
                val activeTrackId = activeTrack?.id
                val now = System.currentTimeMillis()
                val elapsed = (now - lastTickSentAt).coerceAtLeast(0L)
                val expectedPos = if (lastPlaying == true) lastSentPosMs + elapsed else lastSentPosMs
                val userSeeked = lastTickSentAt > 0L && abs(livePosMs - expectedPos) > 650L
                val movedOutsideSentWindow = activeTrackId != null && activeTrackId !in lastSentWindowIds

                val admittedSnapshot = synchronized(roomStateLock) { admittedGuestIds.toList() }
                if ((currIds != lastQueueIds || movedOutsideSentWindow) && currIds.isNotEmpty()) {
                    lastQueueIds = currIds
                    lastTrackId = activeTrackId
                    lastPlaying = livePlaying
                    lastAllowControl = allowCtrl
                    lastSentPosMs = livePosMs
                    lastTickSentAt = now
                    val (windowQueue, windowIdx) = SyncJson.fitQueueWindow(p.queue, liveIndex, maxTracks = 8)
                    lastSentWindowIds = windowQueue.map { it.id }.toSet()
                    sendRoomEnvelope(
                        SyncEnvelope(
                            type = "QUEUE_UPDATE",
                            senderId = localSenderId,
                            hostName = hostName,
                            pin = pin,
                            roomCode = "PIN $pin",
                            queue = windowQueue,
                            activeTrack = activeTrack,
                            currentIndex = windowIdx,
                            positionMs = livePosMs,
                            isPlaying = livePlaying,
                            allowParticipantControl = allowCtrl,
                            admittedIds = admittedSnapshot,
                            serverNowMs = now
                        ),
                        pin = pin
                    )
                } else if (activeTrackId != lastTrackId ||
                    livePlaying != lastPlaying ||
                    allowCtrl != lastAllowControl ||
                    userSeeked ||
                    (now - lastTickSentAt) >= if (livePlaying) 1_800L else 5_000L
                ) {
                    lastTrackId = activeTrackId
                    lastPlaying = livePlaying
                    lastAllowControl = allowCtrl
                    lastSentPosMs = livePosMs
                    lastTickSentAt = now
                    sendRoomEnvelope(
                        SyncEnvelope(
                            type = "SYNC_STATE",
                            senderId = localSenderId,
                            hostName = hostName,
                            pin = pin,
                            roomCode = "PIN $pin",
                            activeTrack = activeTrack,
                            currentIndex = liveIndex,
                            positionMs = livePosMs,
                            isPlaying = livePlaying,
                            allowParticipantControl = allowCtrl,
                            admittedIds = admittedSnapshot,
                            serverNowMs = now
                        ),
                        pin = pin
                    )
                }
                delay(if (livePlaying) 450L else 1_000L)
            }
        }
    }

    private fun handleOnlineHostEnvelope(env: SyncEnvelope, hostTitle: String, pin: String) {
        when (env.type) {
            "JOIN" -> {
                val guestId = env.senderId.ifBlank { env.name }
                val guestName = env.name.trim().ifBlank { "Friend" }
                val state = _uiState.value

                val hasValidInvite = env.inviteToken.isNotBlank() &&
                    synchronized(roomStateLock) { env.inviteToken in invitedTokens }
                val alreadyAdmitted = !state.requireEntryApproval || hasValidInvite ||
                    synchronized(roomStateLock) { guestId in admittedGuestIds }

                if (alreadyAdmitted) {
                    val (memberList, admittedSnapshot) = synchronized(roomStateLock) {
                        admittedGuestIds.add(guestId)
                        onlineMembers.add(guestName)
                        onlineMembers.toList() to admittedGuestIds.toList()
                    }
                    _uiState.update {
                        it.copy(
                            members = memberList,
                            pendingJoinRequests = it.pendingJoinRequests.filterNot { r -> r.senderId == guestId },
                            statusMessage = if (hasValidInvite) {
                                "$guestName joined via invite!"
                            } else {
                                "$guestName joined your party!"
                            }
                        )
                    }
                    val p = playbackCoordinator.uiState.value
                    val now = System.currentTimeMillis()
                    sendRoomEnvelope(
                        SyncEnvelope(
                            type = "WELCOME",
                            senderId = localSenderId,
                            targetSenderId = guestId,
                            roomCode = "PIN $pin",
                            hostName = hostTitle,
                            pin = pin,
                            members = memberList,
                            admittedIds = admittedSnapshot,
                            activeTrack = p.currentTrack,
                            currentIndex = p.currentIndex.coerceAtLeast(0),
                            positionMs = p.positionMs,
                            isPlaying = p.isPlaying,
                            allowParticipantControl = state.allowParticipantControl,
                            serverNowMs = now,
                            accepted = true
                        ),
                        pin = pin
                    )
                    if (p.queue.isNotEmpty()) {
                        val (windowQueue, windowIdx) = SyncJson.fitQueueWindow(p.queue, p.currentIndex, maxTracks = 8)
                        sendRoomEnvelope(
                            SyncEnvelope(
                                type = "QUEUE_UPDATE",
                                senderId = localSenderId,
                                targetSenderId = guestId,
                                roomCode = "PIN $pin",
                                hostName = hostTitle,
                                pin = pin,
                                queue = windowQueue,
                                activeTrack = p.currentTrack,
                                currentIndex = windowIdx,
                                positionMs = p.positionMs,
                                isPlaying = p.isPlaying,
                                allowParticipantControl = state.allowParticipantControl,
                                admittedIds = admittedSnapshot,
                                serverNowMs = now
                            ),
                            pin = pin
                        )
                    }
                } else {
                    val alreadyPending = state.pendingJoinRequests.any { it.senderId == guestId }
                    if (!alreadyPending) {
                        val req = PendingJoinRequest(
                            senderId = guestId,
                            name = guestName,
                            requestedAtMs = System.currentTimeMillis()
                        )
                        _uiState.update {
                            it.copy(
                                pendingJoinRequests = it.pendingJoinRequests + req,
                                statusMessage = "$guestName wants to join — tap Allow or Decline"
                            )
                        }
                        if (persisted.profile.notificationsEnabled) {
                            notificationManager.showEntryApprovalNotification(
                                senderId = guestId,
                                guestName = guestName,
                                pin = pin
                            )
                        }
                    }
                    sendRoomEnvelope(
                        SyncEnvelope(
                            type = "JOIN_PENDING",
                            senderId = localSenderId,
                            targetSenderId = guestId,
                            hostName = hostTitle,
                            roomCode = "PIN $pin"
                        ),
                        pin = pin
                    )
                }
            }
            "SYNC_REQ" -> {
                val guestId = env.senderId.ifBlank { return }
                val state = _uiState.value
                val isAdmitted = synchronized(roomStateLock) {
                    !state.requireEntryApproval || guestId in admittedGuestIds
                }
                if (!isAdmitted) return
                val p = playbackCoordinator.uiState.value
                if (p.queue.isEmpty()) return
                val admittedSnapshot = synchronized(roomStateLock) { admittedGuestIds.toList() }
                val (windowQueue, windowIdx) = SyncJson.fitQueueWindow(p.queue, p.currentIndex, maxTracks = 8)
                sendRoomEnvelope(
                    SyncEnvelope(
                        type = "QUEUE_UPDATE",
                        senderId = localSenderId,
                        targetSenderId = guestId,
                        roomCode = "PIN $pin",
                        hostName = hostTitle,
                        pin = pin,
                        queue = windowQueue,
                        activeTrack = p.currentTrack,
                        currentIndex = windowIdx,
                        positionMs = p.positionMs,
                        isPlaying = p.isPlaying,
                        allowParticipantControl = state.allowParticipantControl,
                        admittedIds = admittedSnapshot,
                        serverNowMs = System.currentTimeMillis()
                    ),
                    pin = pin
                )
            }
            "LEAVE" -> {
                val state = _uiState.value
                val allowedSender = synchronized(roomStateLock) {
                    !state.requireEntryApproval || env.senderId in admittedGuestIds
                }
                if (!allowedSender) return
                val leftName = env.name.trim().ifBlank { "A member" }
                val (memberList, admittedSnapshot) = synchronized(roomStateLock) {
                    if (env.senderId.isNotBlank()) {
                        admittedGuestIds.remove(env.senderId)
                        confirmedGuestIds.remove(env.senderId)
                    }
                    onlineMembers.remove(leftName)
                    onlineMembers.toList() to admittedGuestIds.toList()
                }
                val noticeText = "$leftName left the room"
                val noticeEnv = SyncEnvelope(
                    type = "ROOM_NOTICE",
                    senderId = localSenderId,
                    hostName = leftName,
                    text = noticeText,
                    serverNowMs = System.currentTimeMillis()
                )
                appendFeed(noticeEnv)
                _uiState.update {
                    it.copy(
                        members = memberList,
                        statusMessage = noticeText
                    )
                }
                sendRoomEnvelope(
                    SyncEnvelope(
                        type = "MEMBERS",
                        senderId = localSenderId,
                        members = memberList,
                        admittedIds = admittedSnapshot
                    ),
                    pin = pin
                )
                sendRoomEnvelope(noticeEnv, pin = pin)
            }
            "CLIENT_CONTROL" -> {
                val state = _uiState.value
                if (!state.allowParticipantControl) return
                val guestId = env.senderId.ifBlank { return }
                val isAdmitted = synchronized(roomStateLock) {
                    !state.requireEntryApproval || guestId in admittedGuestIds
                }
                if (!isAdmitted) return

                val actor = env.hostName.ifBlank { "Friend" }
                appendFeed(
                    SyncEnvelope(
                        type = "CHAT",
                        hostName = actor,
                        text = if (env.queue.isNotEmpty()) {
                            "queued ${env.activeTrack?.title ?: env.queue.getOrNull(env.currentIndex)?.title ?: "music"}"
                        } else if (env.isPlaying) {
                            "started playback"
                        } else {
                            "paused music"
                        },
                        serverNowMs = System.currentTimeMillis()
                    )
                )
                scope.launch {
                    val sanitizedQueue = if (env.queue.isNotEmpty()) {
                        env.queue.map { track ->
                            if (track.sourceType == AudioSourceType.LOCAL) {
                                bridgeLocalTrackToOnline(track)
                            } else {
                                track
                            }
                        }
                    } else {
                        null
                    }
                    mainScope.launch {
                        playbackCoordinator.applyRemoteSyncState(
                            queue = sanitizedQueue,
                            index = env.currentIndex,
                            positionMs = env.positionMs,
                            shouldPlay = env.isPlaying,
                            expectedTrackId = env.activeTrack?.id
                        )
                    }
                }
            }
            "PING" -> {
                val isAdmitted = synchronized(roomStateLock) {
                    if (env.senderId.isNotBlank() && env.senderId in admittedGuestIds) {
                        confirmedGuestIds.add(env.senderId)
                    }
                    !_uiState.value.requireEntryApproval || env.senderId in admittedGuestIds
                }
                if (!isAdmitted) return
                sendRoomEnvelope(
                    SyncEnvelope(
                        type = "PONG",
                        senderId = localSenderId,
                        targetSenderId = env.senderId,
                        clientSentMs = env.clientSentMs,
                        serverNowMs = System.currentTimeMillis()
                    ),
                    pin = pin
                )
            }
            "REACTION", "CHAT" -> {
                val isAdmitted = synchronized(roomStateLock) {
                    !_uiState.value.requireEntryApproval || env.senderId in admittedGuestIds
                }
                if (!isAdmitted) return
                appendFeed(env)
            }
        }
    }

    private fun sendRoomEnvelope(
        env: SyncEnvelope,
        relay: OnlinePinRelaySession? = onlineRelay,
        pin: String = _uiState.value.pairingPin
    ) {
        val targetPin = pin.ifBlank { return }
        val mirrorReliable = env.type != "SYNC_STATE" && env.type != "PING" && env.type != "PONG"
        relay?.send(SyncJson.encodeSealed(env, targetPin), mirrorReliable = mirrorReliable)
    }

    private fun sendOnlineJoinAndPingLoop(myName: String, pin: String) {
        pingJob?.cancel()
        pingJob = scope.launch {
            while (isActive && onlineRelay != null && _uiState.value.role == SyncRole.GUEST) {
                val s = _uiState.value
                if (!s.isConnected) {
                    sendRoomEnvelope(
                        SyncEnvelope(
                            type = "JOIN",
                            senderId = localSenderId,
                            name = myName,
                            pin = pin,
                            inviteToken = pendingJoinInviteToken,
                            clientSentMs = System.currentTimeMillis()
                        ),
                        pin = pin
                    )
                } else {
                    sendRoomEnvelope(
                        SyncEnvelope(
                            type = "PING",
                            senderId = localSenderId,
                            clientSentMs = System.currentTimeMillis()
                        ),
                        pin = pin
                    )
                    if (lastHostSignalElapsedMs > 0L &&
                        (SystemClock.elapsedRealtime() - lastHostSignalElapsedMs) > HOST_TIMEOUT_MS
                    ) {
                        val closedHost = s.hostName.ifBlank { "Host" }
                        handleHostRoomEnded(
                            hostTitle = closedHost,
                            reason = "$closedHost closed the app or went offline — party ended.",
                            byTimeout = true
                        )
                        break
                    }
                }
                delay(if (s.isConnected) 2_000L else 2_400L)
            }
        }
    }

    private fun handleOnlineGuestEnvelope(env: SyncEnvelope, myName: String, pin: String) {
        // Fallback auto-admission: if WELCOME dropped on the network, Host's admittedIds list inside
        // subsequent SYNC_STATE / QUEUE_UPDATE / MEMBERS frames promotes this Guest immediately.
        if (!_uiState.value.isConnected &&
            env.type in setOf("SYNC_STATE", "QUEUE_UPDATE", "MEMBERS", "ROOM_SETTINGS") &&
            localSenderId in env.admittedIds
        ) {
            lastHostSignalElapsedMs = SystemClock.elapsedRealtime()
            if (joinedOnlineAtElapsedMs == 0L) joinedOnlineAtElapsedMs = lastHostSignalElapsedMs
            val hostLabel = env.hostName.ifBlank { "Host" }
            _uiState.update {
                it.copy(
                    isConnected = true,
                    isWaitingApproval = false,
                    hostName = hostLabel,
                    allowParticipantControl = env.allowParticipantControl,
                    roomCode = "PIN $pin",
                    members = env.members.ifEmpty { listOf("$hostLabel (Host)", myName) },
                    statusMessage = "Synced online with $hostLabel"
                )
            }
            if (env.queue.isEmpty() && playbackCoordinator.uiState.value.queue.isEmpty()) {
                sendRoomEnvelope(
                    SyncEnvelope(
                        type = "JOIN",
                        senderId = localSenderId,
                        name = myName,
                        pin = pin,
                        clientSentMs = System.currentTimeMillis()
                    ),
                    pin = pin
                )
            }
            startGuestControlObserverIfNeeded()
            syncLockStateToPlayer()
            triggerClockCalibrationBurst(pin)
        }

        when (env.type) {
            "JOIN_PENDING" -> {
                if (env.targetSenderId.isNotBlank() && env.targetSenderId != localSenderId) return
                lastHostSignalElapsedMs = SystemClock.elapsedRealtime()
                if (!_uiState.value.isConnected) {
                    _uiState.update {
                        it.copy(
                            isWaitingApproval = true,
                            statusMessage = "Waiting for ${env.hostName.ifBlank { "Host" }} to allow your entry…"
                        )
                    }
                }
            }
            "WELCOME" -> {
                if (env.targetSenderId.isNotBlank() && env.targetSenderId != localSenderId) return
                if (!env.accepted) {
                    val errText = env.error ?: "Host declined your entry request"
                    leaveOrStop()
                    _uiState.update { it.copy(statusMessage = errText) }
                    return
                }
                lastHostSignalElapsedMs = SystemClock.elapsedRealtime()
                if (joinedOnlineAtElapsedMs == 0L) joinedOnlineAtElapsedMs = lastHostSignalElapsedMs
                val hostLabel = env.hostName.ifBlank { "Host" }
                _uiState.update {
                    it.copy(
                        isConnected = true,
                        isWaitingApproval = false,
                        hostName = hostLabel,
                        allowParticipantControl = env.allowParticipantControl,
                        roomCode = "PIN $pin",
                        members = env.members.ifEmpty { listOf("$hostLabel (Host)", myName) },
                        statusMessage = "Synced online with $hostLabel"
                    )
                }
                applyRemoteOnlineSynced(env, includeQueue = env.queue.isNotEmpty())
                startGuestControlObserverIfNeeded()
                syncLockStateToPlayer()
                triggerClockCalibrationBurst(pin)
            }
            "ROOM_SETTINGS" -> {
                if (!_uiState.value.isConnected) return
                lastHostSignalElapsedMs = SystemClock.elapsedRealtime()
                _uiState.update {
                    it.copy(
                        allowParticipantControl = env.allowParticipantControl,
                        statusMessage = if (env.allowParticipantControl) {
                            "Host enabled shared music control"
                        } else {
                            "Host switched to Host-only control"
                        }
                    )
                }
                startGuestControlObserverIfNeeded()
                syncLockStateToPlayer()
            }
            "QUEUE_UPDATE" -> {
                if (!_uiState.value.isConnected) return
                lastHostSignalElapsedMs = SystemClock.elapsedRealtime()
                _uiState.update { it.copy(allowParticipantControl = env.allowParticipantControl) }
                syncLockStateToPlayer()
                applyRemoteOnlineSynced(env, includeQueue = true)
            }
            "SYNC_STATE" -> {
                if (!_uiState.value.isConnected) return
                lastHostSignalElapsedMs = SystemClock.elapsedRealtime()
                _uiState.update { it.copy(allowParticipantControl = env.allowParticipantControl) }
                syncLockStateToPlayer()
                applyRemoteOnlineSynced(env, includeQueue = false)
            }
            "MEMBERS" -> if (_uiState.value.isConnected) {
                lastHostSignalElapsedMs = SystemClock.elapsedRealtime()
                _uiState.update { it.copy(members = env.members) }
            }
            "PONG" -> {
                if (env.targetSenderId.isNotBlank() && env.targetSenderId != localSenderId) return
                lastHostSignalElapsedMs = SystemClock.elapsedRealtime()
                estimatedClockOffsetMs = clockTracker.recordSample(
                    clientSentMs = env.clientSentMs,
                    serverNowMs = env.serverNowMs,
                    clientRecvMs = System.currentTimeMillis()
                )
                _uiState.update { it.copy(networkRttMs = clockTracker.bestRttMs) }
            }
            "HOST_ENDED" -> {
                val closedHost = env.hostName.ifBlank { _uiState.value.hostName.ifBlank { "Host" } }
                handleHostRoomEnded(
                    hostTitle = closedHost,
                    reason = "$closedHost ended the party.",
                    byTimeout = false
                )
            }
            "REACTION", "CHAT", "ROOM_NOTICE" -> if (_uiState.value.isConnected) appendFeed(env)
        }
    }

    private fun triggerClockCalibrationBurst(pin: String) {
        scope.launch {
            repeat(3) {
                val s = _uiState.value
                if (s.role != SyncRole.GUEST || !s.isConnected || s.pairingPin != pin) return@launch
                sendRoomEnvelope(
                    SyncEnvelope(
                        type = "PING",
                        senderId = localSenderId,
                        clientSentMs = System.currentTimeMillis()
                    ),
                    pin = pin
                )
                delay(300L)
            }
        }
    }

    private fun handleHostRoomEnded(hostTitle: String, reason: String, byTimeout: Boolean) {
        if (_uiState.value.role != SyncRole.GUEST) return
        mainScope.launch { playbackCoordinator.pause() }
        leaveOrStopInternal(notifyPeer = false, pauseGuestPlayer = false)
        _uiState.update {
            it.copy(
                endedPartyPrompt = EndedPartyPrompt(
                    hostName = hostTitle,
                    reason = reason,
                    closedByTimeout = byTimeout
                ),
                statusMessage = reason
            )
        }
    }

    private fun startGuestControlObserverIfNeeded() {
        guestControlObserverJob?.cancel()
        val state = _uiState.value
        if (state.role != SyncRole.GUEST || !state.isConnected || !state.allowParticipantControl) {
            return
        }
        guestControlObserverJob = scope.launch {
            var lastSeenSeq = playbackCoordinator.userMutation.value.seq
            playbackCoordinator.userMutation.collect { mutation ->
                if (mutation.seq <= lastSeenSeq) return@collect
                lastSeenSeq = mutation.seq
                val current = _uiState.value
                if (current.role != SyncRole.GUEST || !current.isConnected || !current.allowParticipantControl) {
                    return@collect
                }
                val p = playbackCoordinator.uiState.value
                val (liveIdx, livePos, livePlay) = playbackCoordinator.liveControlSnapshot()
                val activeTrack = p.queue.getOrNull(liveIdx) ?: p.currentTrack
                val (windowQueue, windowIdx) = SyncJson.fitQueueWindow(p.queue, liveIdx, maxTracks = 8)
                sendGuestControlPacket(
                    includeQueue = mutation.queueChanged,
                    queue = windowQueue,
                    activeTrack = activeTrack,
                    index = if (mutation.queueChanged) windowIdx else liveIdx,
                    positionMs = livePos,
                    isPlaying = livePlay
                )
            }
        }
    }

    private fun sendGuestControlPacket(
        includeQueue: Boolean,
        queue: List<Track>,
        activeTrack: Track?,
        index: Int,
        positionMs: Long,
        isPlaying: Boolean
    ) {
        val state = _uiState.value
        if (state.role != SyncRole.GUEST || !state.isConnected || !state.allowParticipantControl) return
        sendRoomEnvelope(
            SyncEnvelope(
                type = "CLIENT_CONTROL",
                senderId = localSenderId,
                hostName = myDisplayLabel(),
                pin = state.pairingPin,
                roomCode = state.roomCode,
                queue = if (includeQueue) queue else emptyList(),
                activeTrack = activeTrack,
                currentIndex = index,
                positionMs = positionMs,
                isPlaying = isPlaying,
                serverNowMs = System.currentTimeMillis()
            )
        )
    }

    private fun applyRemoteOnlineSynced(env: SyncEnvelope, includeQueue: Boolean) {
        if (!includeQueue && env.serverNowMs > 0L && env.serverNowMs < lastAppliedSyncServerMs) {
            return
        }
        if (env.serverNowMs > 0L) {
            lastAppliedSyncServerMs = env.serverNowMs
        }
        scope.launch {
            val hostTrack = env.activeTrack
            val currentPlayerState = playbackCoordinator.uiState.value
            val currentPlayerQueueIds = currentPlayerState.queue.map { it.id }.toSet()
            val needsTrackRecoveryQueue = !includeQueue &&
                hostTrack != null &&
                hostTrack.id !in currentPlayerQueueIds

            val rawQueueToApply: List<Track>? = when {
                includeQueue && env.queue.isNotEmpty() -> env.queue
                needsTrackRecoveryQueue && hostTrack != null -> {
                    val nowElapsed = SystemClock.elapsedRealtime()
                    if (nowElapsed - lastSyncQueueReqAtElapsedMs >= 1_800L) {
                        lastSyncQueueReqAtElapsedMs = nowElapsed
                        sendRoomEnvelope(
                            SyncEnvelope(
                                type = "SYNC_REQ",
                                senderId = localSenderId,
                                pin = _uiState.value.pairingPin
                            )
                        )
                    }
                    listOf(hostTrack)
                }
                else -> null
            }

            val sanitizedQueue: List<Track>? = rawQueueToApply?.map { track ->
                if (track.sourceType == AudioSourceType.LOCAL) {
                    bridgeLocalTrackToOnline(track)
                } else {
                    track
                }
            }
            val expectedTrack = sanitizedQueue?.firstOrNull { it.id == hostTrack?.id }
                ?: if (hostTrack?.sourceType == AudioSourceType.LOCAL) bridgeLocalTrackToOnline(hostTrack) else hostTrack

            mainScope.launch {
                val liveLocalPos = playbackCoordinator.currentLivePositionMs()
                val currentSpeed = playbackCoordinator.currentPlaybackSpeed()
                val drift = SyncDriftCalculator.evaluate(
                    remotePositionMs = env.positionMs,
                    remoteIsPlaying = env.isPlaying,
                    remoteServerTimestampMs = env.serverNowMs,
                    estimatedServerOffsetMs = estimatedClockOffsetMs,
                    localNowMs = System.currentTimeMillis(),
                    localPositionMs = liveLocalPos,
                    currentPlaybackSpeed = currentSpeed
                )
                val calibrationReady = clockTracker.sampleCount > 0 ||
                    (joinedOnlineAtElapsedMs > 0L && (SystemClock.elapsedRealtime() - joinedOnlineAtElapsedMs) > 1_200L)
                _uiState.update { it.copy(estimatedDriftMs = drift.driftMs) }
                playbackCoordinator.applyRemoteSyncState(
                    queue = sanitizedQueue,
                    index = if (needsTrackRecoveryQueue) 0 else env.currentIndex,
                    positionMs = drift.targetPositionMs,
                    shouldPlay = env.isPlaying,
                    speedHint = drift.recommendedSpeed,
                    allowHardSeek = calibrationReady,
                    expectedTrackId = expectedTrack?.id
                )
            }
        }
    }

    private suspend fun bridgeLocalTrackToOnline(track: Track): Track {
        val query = listOf(track.title, track.artist).filter { it.isNotBlank() }.joinToString(" ")
        if (query.isBlank()) return track
        val ytMatch = sourceRegistry.getSource(AudioSourceType.YOUTUBE_MUSIC)
            ?.searchTracks(query, limit = 1)
            ?.getOrNull()
            ?.firstOrNull()
        return ytMatch ?: track
    }

    private fun appendFeed(env: SyncEnvelope) {
        val text = if (env.type == "REACTION") env.emoji else env.text
        if (text.isBlank()) return
        val item = SocialFeedMessage(
            id = "${env.serverNowMs}_${Random.nextInt(1000, 9999)}",
            sender = env.hostName.ifBlank { "Member" },
            body = text,
            isReaction = env.type == "REACTION",
            timestampMs = env.serverNowMs,
            isSystem = env.type == "ROOM_NOTICE"
        )
        _uiState.update { state ->
            state.copy(feed = (state.feed + item).takeLast(40))
        }
    }

    // Friends inbox lifecycle (connects sockets only while playing or inbox is visible)

    private fun observePlaybackForInboxLifecycle() {
        scope.launch {
            playbackCoordinator.uiState
                .map { it.isPlaying }
                .distinctUntilChanged()
                .collect { playing ->
                    evaluateInboxConnectionLifecycle(triggerCatchupPoll = playing)
                }
        }
    }

    private fun evaluateInboxConnectionLifecycle(triggerCatchupPoll: Boolean) {
        val profile = persisted.profile
        val activeNeed = profile.handle.isNotBlank() &&
            profile.notificationsEnabled &&
            (isAppForeground || isSocialUiOpen || playbackCoordinator.uiState.value.isPlaying)

        if (activeNeed) {
            inboxShutdownJob?.cancel()
            inboxShutdownJob = null
            ensureInboxMqttConnected(profile.handle)
            if (triggerCatchupPoll) {
                scope.launch { pollInboxFromNtfy(profile.handle) }
            }
        } else {
            scheduleInboxShutdown()
        }
    }

    private fun scheduleInboxShutdown() {
        if (inboxWs == null || inboxShutdownJob?.isActive == true) return
        inboxShutdownJob = scope.launch {
            delay(8_000L)
            val profile = persisted.profile
            val stillNeeded = profile.handle.isNotBlank() &&
                profile.notificationsEnabled &&
                (isAppForeground || isSocialUiOpen || playbackCoordinator.uiState.value.isPlaying)
            if (!stillNeeded) {
                closeInboxSocket()
            }
        }
    }

    private fun ensureInboxMqttConnected(handle: String) {
        val topic = SocialHandleHelper.inboxMqttTopic(handle)
        if (inboxWs != null && activeInboxTopic == topic) return
        closeInboxSocket()
        activeInboxTopic = topic

        val req = Request.Builder()
            .url(EMQX_WSS_URL)
            .header("Sec-WebSocket-Protocol", "mqtt")
            .build()

        inboxWs = okHttpClient.newWebSocket(
            req,
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    val cid = "sgl_in_${UUID.randomUUID().toString().take(8)}"
                    webSocket.send(MqttWsCodec.encodeConnect(cid, keepAliveSec = 45).toByteString())
                }

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    for (pkt in MqttWsCodec.decodePackets(bytes.toByteArray())) {
                        when (pkt) {
                            is MqttWsCodec.Packet.ConnAck -> {
                                if (pkt.returnCode == 0) {
                                    webSocket.send(MqttWsCodec.encodeSubscribe(1, topic).toByteString())
                                }
                            }
                            is MqttWsCodec.Packet.SubAck -> {
                                inboxKeepAliveJob?.cancel()
                                inboxKeepAliveJob = scope.launch {
                                    while (isActive && inboxWs === webSocket) {
                                        delay(40_000L)
                                        webSocket.send(MqttWsCodec.encodePingReq().toByteString())
                                    }
                                }
                            }
                            is MqttWsCodec.Packet.Publish -> {
                                handleIncomingSocialPayload(pkt.payloadUtf8, notifyUser = true)
                            }
                            MqttWsCodec.Packet.PingResp -> Unit
                        }
                    }
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    if (inboxWs === webSocket) {
                        inboxKeepAliveJob?.cancel()
                        inboxWs = null
                    }
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    if (inboxWs === webSocket) {
                        inboxKeepAliveJob?.cancel()
                        inboxWs = null
                    }
                }
            }
        )
    }

    private fun closeInboxSocket() {
        inboxKeepAliveJob?.cancel()
        inboxKeepAliveJob = null
        activeInboxTopic = null
        val ws = inboxWs
        inboxWs = null
        if (ws != null) {
            runCatching { ws.send(MqttWsCodec.encodeDisconnect().toByteString()) }
            runCatching { ws.close(1000, "Idle shutdown") }
        }
    }

    private fun pollHandleClaims(claimTopic: String): List<HandleClaimPayload> {
        return runCatching {
            val req = Request.Builder()
                .url("https://ntfy.sh/$claimTopic/json?poll=1")
                .build()
            val raw = okHttpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return emptyList()
                resp.body?.string().orEmpty()
            }
            raw.lineSequence()
                .filter { it.isNotBlank() }
                .mapNotNull { line ->
                    val obj = runCatching { ntfyJson.parseToJsonElement(line) as? JsonObject }.getOrNull()
                    if (obj?.get("event")?.jsonPrimitive?.contentOrNull == "message") {
                        obj["message"]?.jsonPrimitive?.contentOrNull?.let(SocialJson::decodeHandleClaimOrNull)
                    } else {
                        null
                    }
                }
                .toList()
        }.getOrDefault(emptyList())
    }

    private fun postNtfyMessage(topic: String, body: String): Boolean =
        runCatching {
            val req = Request.Builder()
                .url("https://ntfy.sh/$topic")
                .post(body.toRequestBody("text/plain; charset=utf-8".toMediaType()))
                .build()
            okHttpClient.newCall(req).execute().use { it.isSuccessful }
        }.getOrDefault(false)

    private fun pollInboxFromNtfy(handle: String) {
        val topic = SocialHandleHelper.inboxNtfyTopic(handle)
        val raw = runCatching {
            val req = Request.Builder().url("https://ntfy.sh/$topic/json?poll=1").build()
            okHttpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return
                resp.body?.string().orEmpty()
            }
        }.getOrNull() ?: return

        val now = System.currentTimeMillis()
        raw.lineSequence()
            .filter { it.isNotBlank() }
            .forEach { line ->
                val obj = runCatching { ntfyJson.parseToJsonElement(line) as? JsonObject }.getOrNull() ?: return@forEach
                if (obj["event"]?.jsonPrimitive?.contentOrNull == "message") {
                    val msg = obj["message"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                    val env = SocialJson.decodeInboxOrNull(msg) ?: return@forEach
                    val isFreshForNotify = env.type != "PARTY_INVITE" || (now - env.sentAtMs) <= 2 * 3_600_000L
                    if (isFreshForNotify) {
                        handleIncomingSocialPayload(msg, notifyUser = persisted.profile.notificationsEnabled)
                    }
                }
            }
    }

    private fun deliverInboxEnvelope(targetHandle: String, envelope: SocialInboxEnvelope): Boolean {
        val profile = persisted.profile
        val signed = if (profile.publicKeyB64.isNotBlank() && profile.privateKeyB64.isNotBlank()) {
            SocialCryptoIdentity.signInbox(
                envelope.copy(fromOwnerId = envelope.fromOwnerId.ifBlank { profile.ownerId }),
                publicKeyB64 = profile.publicKeyB64,
                privateKeyB64 = profile.privateKeyB64
            )
        } else {
            envelope
        }
        val payload = SocialJson.encodeInbox(signed)
        val ntfyOk = postNtfyMessage(SocialHandleHelper.inboxNtfyTopic(targetHandle), payload)
        val mqttOk = publishOneShotMqtt(SocialHandleHelper.inboxMqttTopic(targetHandle), payload)
        return ntfyOk || mqttOk
    }

    private fun publishOneShotMqtt(topic: String, payload: String): Boolean {
        return runCatching {
            val latch = java.util.concurrent.CountDownLatch(1)
            var sentOk = false
            val req = Request.Builder()
                .url(EMQX_WSS_URL)
                .header("Sec-WebSocket-Protocol", "mqtt")
                .build()
            val ws = okHttpClient.newWebSocket(
                req,
                object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        val cid = "sgl_tx_${UUID.randomUUID().toString().take(8)}"
                        webSocket.send(MqttWsCodec.encodeConnect(cid, keepAliveSec = 15).toByteString())
                    }

                    override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                        for (pkt in MqttWsCodec.decodePackets(bytes.toByteArray())) {
                            if (pkt is MqttWsCodec.Packet.ConnAck) {
                                if (pkt.returnCode == 0) {
                                    webSocket.send(MqttWsCodec.encodePublish(topic, payload).toByteString())
                                    sentOk = true
                                }
                                webSocket.send(MqttWsCodec.encodeDisconnect().toByteString())
                                webSocket.close(1000, "Sent")
                                latch.countDown()
                            }
                        }
                    }

                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                        latch.countDown()
                    }
                }
            )
            latch.await(4, java.util.concurrent.TimeUnit.SECONDS)
            if (!sentOk) ws.cancel()
            sentOk
        }.getOrDefault(false)
    }

    private fun handleIncomingSocialPayload(rawJson: String, notifyUser: Boolean) {
        val env = SocialJson.decodeInboxOrNull(rawJson) ?: return
        val fromHandle = SocialHandleHelper.normalizeHandle(env.fromHandle)
        if (fromHandle.isBlank() || fromHandle == persisted.profile.handle) return
        if (!SocialCryptoIdentity.verifyInbox(env)) {
            Timber.w("Rejected unsigned/forged inbox envelope from @$fromHandle (${env.type})")
            return
        }

        val envId = env.id.ifBlank { "${env.type}_${fromHandle}_${env.sentAtMs}" }
        var shouldNotifyRequest: IncomingFriendRequest? = null
        var shouldNotifyAccept: Pair<String, String>? = null
        var shouldNotifyInvite: IncomingPartyInvite? = null

        synchronized(stateLock) {
            if (envId in persisted.processedEnvelopeIds) return
            // Pin peer public key on first contact (TOFU) so attackers cannot spoof friend actions
            val pinnedKey = persisted.friends.firstOrNull { it.handle == fromHandle }?.publicKeyB64.orEmpty()
            if (pinnedKey.isNotBlank() && pinnedKey != env.senderPubKeyB64) {
                Timber.w("Rejected inbox envelope from @$fromHandle due to key mismatch")
                return
            }
            val seen = (persisted.processedEnvelopeIds + envId).takeLast(200)
            persisted = persisted.copy(processedEnvelopeIds = seen)

            when (env.type) {
                "FRIEND_REQUEST" -> {
                    val alreadyFriend = persisted.friends.any {
                        it.handle == fromHandle && it.status == FriendStatus.ACCEPTED
                    }
                    if (!alreadyFriend) {
                        val req = IncomingFriendRequest(
                            fromHandle = fromHandle,
                            fromDisplayName = env.fromDisplayName.ifBlank { fromHandle },
                            fromPublicKeyB64 = env.senderPubKeyB64,
                            receivedAtMs = env.sentAtMs.takeIf { it > 0L } ?: System.currentTimeMillis()
                        )
                        val updatedReqs = persisted.incomingRequests.filterNot { it.fromHandle == fromHandle } + req
                        persisted = persisted.copy(incomingRequests = updatedReqs)
                        if (notifyUser) shouldNotifyRequest = req
                    }
                }
                "FRIEND_ACCEPT" -> {
                    val friendName = env.fromDisplayName.ifBlank { "@$fromHandle" }
                    val updatedFriends = persisted.friends.filterNot { it.handle == fromHandle } + FriendRecord(
                        handle = fromHandle,
                        displayName = friendName,
                        status = FriendStatus.ACCEPTED,
                        addedAtMs = System.currentTimeMillis(),
                        publicKeyB64 = env.senderPubKeyB64
                    )
                    persisted = persisted.copy(
                        friends = updatedFriends.sortedByDescending { it.addedAtMs },
                        incomingRequests = persisted.incomingRequests.filterNot { it.fromHandle == fromHandle }
                    )
                    if (notifyUser) shouldNotifyAccept = fromHandle to friendName
                }
                "FRIEND_REMOVE" -> {
                    persisted = persisted.copy(
                        friends = persisted.friends.filterNot { it.handle == fromHandle },
                        incomingRequests = persisted.incomingRequests.filterNot { it.fromHandle == fromHandle }
                    )
                }
                "PARTY_INVITE" -> {
                    if (env.pin.isNotBlank()) {
                        val inv = IncomingPartyInvite(
                            inviteId = envId,
                            hostHandle = fromHandle,
                            hostDisplayName = env.fromDisplayName.ifBlank { "@$fromHandle" },
                            pin = env.pin,
                            inviteToken = env.inviteToken,
                            trackTitle = env.trackTitle,
                            trackArtist = env.trackArtist,
                            receivedAtMs = env.sentAtMs.takeIf { it > 0L } ?: System.currentTimeMillis()
                        )
                        val updatedInvites = (persisted.incomingInvites.filterNot { it.hostHandle == fromHandle } + inv)
                            .takeLast(12)
                        val updatedFriends = persisted.friends.map { f ->
                            if (f.handle == fromHandle) {
                                f.copy(
                                    status = FriendStatus.ACCEPTED,
                                    publicKeyB64 = f.publicKeyB64.ifBlank { env.senderPubKeyB64 },
                                    activePartyPin = env.pin,
                                    activeTrackTitle = env.trackTitle,
                                    activeInviteAtMs = inv.receivedAtMs
                                )
                            } else {
                                f
                            }
                        }
                        persisted = persisted.copy(
                            incomingInvites = updatedInvites,
                            friends = updatedFriends
                        )
                        if (notifyUser) shouldNotifyInvite = inv
                    }
                }
            }
            savePersistedLocked()
        }

        publishSocialCollections()
        if (persisted.profile.notificationsEnabled) {
            shouldNotifyRequest?.let(notificationManager::showFriendRequestNotification)
            shouldNotifyAccept?.let { (h, name) -> notificationManager.showFriendAcceptedNotification(h, name) }
            shouldNotifyInvite?.let(notificationManager::showPartyInviteNotification)
        }
    }

    private fun publishSocialCollections(status: String? = null) {
        val snap = persisted
        _uiState.update { state ->
            state.copy(
                profile = snap.profile,
                friends = snap.friends,
                incomingRequests = snap.incomingRequests,
                incomingInvites = snap.incomingInvites,
                statusMessage = status ?: state.statusMessage
            )
        }
    }

    private fun loadOrCreatePersistedState(): SocialPersistedState {
        val raw = prefs.getString("state_json", null)
        val decoded = raw?.let(SocialJson::decodePersistedOrNull) ?: SocialPersistedState()
        val (pub, priv) = if (decoded.profile.publicKeyB64.isNotBlank() && decoded.profile.privateKeyB64.isNotBlank()) {
            decoded.profile.publicKeyB64 to decoded.profile.privateKeyB64
        } else {
            SocialCryptoIdentity.generateKeyPair()
        }
        val ensuredProfile = decoded.profile.copy(
            ownerId = decoded.profile.ownerId.ifBlank { UUID.randomUUID().toString() },
            displayName = decoded.profile.displayName.ifBlank { defaultDeviceName() },
            publicKeyB64 = pub,
            privateKeyB64 = priv
        )
        val updated = decoded.copy(profile = ensuredProfile)
        if (updated != decoded || raw == null) {
            prefs.edit().putString("state_json", SocialJson.encodePersisted(updated)).apply()
        }
        return updated
    }

    private fun savePersistedLocked() {
        prefs.edit().putString("state_json", SocialJson.encodePersisted(persisted)).apply()
    }

    private fun buildInitialUiState(): SocialSyncUiState = SocialSyncUiState(
        profile = persisted.profile,
        friends = persisted.friends,
        incomingRequests = persisted.incomingRequests,
        incomingInvites = persisted.incomingInvites
    )

    companion object {
        private const val EMQX_WSS_URL = "wss://broker.emqx.io:8084/mqtt"
        private const val HOST_TIMEOUT_MS = 14_000L
    }
}
