package com.songly.music.social

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import com.songly.music.BuildConfig
import com.songly.music.core.database.UserPreferencesRepository
import com.songly.music.core.database.dao.StatsDao
import com.songly.music.core.database.dao.TrackDao
import com.songly.music.core.database.entity.toDomain
import com.songly.music.core.model.AudioSourceType
import com.songly.music.core.model.Track
import com.songly.music.integrations.DeveloperTelemetry
import com.songly.music.integrations.RemoteConfigManager
import com.songly.music.playback.PlaybackCoordinator
import com.songly.music.playback.RadioTrackFilter
import com.songly.music.source.api.SourceRegistry
import dagger.hilt.android.qualifiers.ApplicationContext
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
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
import org.json.JSONArray
import org.json.JSONObject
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
    val requestedAtMs: Long,
    val senderHandle: String = ""
)

data class PendingQueueSuggestion(
    val id: String,
    val track: Track,
    val senderId: String,
    val senderName: String,
    val senderHandle: String = "",
    val requestedAtMs: Long
)

data class EndedPartyPrompt(
    val hostName: String,
    val reason: String,
    val closedByTimeout: Boolean = false
)

data class BlendPreview(
    val matchPercent: Int,
    val sharedArtists: List<String>,
    val vibeLabel: String
)

data class ActiveBlendSheetState(
    val title: String,
    val subtitle: String,
    val matchPercent: Int,
    val sharedArtists: List<String>,
    val tracks: List<Track>,
    val sourceTagsByTrackId: Map<String, String> = emptyMap()
)

data class PartyBannerEvent(
    val id: Long,
    val text: String,
    val isAccent: Boolean = false
)

data class SocialSyncUiState(
    val role: SyncRole = SyncRole.NONE,
    val isConnected: Boolean = false,
    val isWaitingApproval: Boolean = false,
    val requireEntryApproval: Boolean = false,
    val allowParticipantControl: Boolean = false,
    val allowGuestQueueSuggestions: Boolean = false,
    val roomCode: String = "",
    val pairingPin: String = "",
    val hostName: String = "",
    val members: List<String> = emptyList(),
    val roomMembers: List<RoomMemberInfo> = emptyList(),
    val inRoomHandles: Set<String> = emptySet(),
    val invitedFriendHandles: Set<String> = emptySet(),
    val pendingJoinRequests: List<PendingJoinRequest> = emptyList(),
    val pendingQueueSuggestions: List<PendingQueueSuggestion> = emptyList(),
    val queueRequesters: Map<String, String> = emptyMap(),
    val feed: List<SocialFeedMessage> = emptyList(),
    val estimatedDriftMs: Long = 0L,
    val networkRttMs: Long = 0L,
    val transportMode: String = "",
    val partyAudioOffsetMs: Int = 0,
    val topBannerEvent: PartyBannerEvent? = null,
    val statusMessage: String? = null,
    val profile: SocialProfile = SocialProfile(),
    val isCheckingHandle: Boolean = false,
    val isRefreshingInbox: Boolean = false,
    val handleMigrationConflict: Boolean = false,
    val friends: List<FriendRecord> = emptyList(),
    val incomingRequests: List<IncomingFriendRequest> = emptyList(),
    val incomingInvites: List<IncomingPartyInvite> = emptyList(),
    val endedPartyPrompt: EndedPartyPrompt? = null,
    val friendBlendMap: Map<String, BlendPreview> = emptyMap(),
    val roomBlendPreview: BlendPreview? = null,
    val isGeneratingBlend: Boolean = false,
    val activeBlendSheet: ActiveBlendSheetState? = null
)

/**
 * Manages online Party Sync rooms, guest entry review, NTP clock tracking,
 * shared playback commands, Wi-Fi Direct LAN shortcut, and ECDSA-signed friend invites.
 */
@Singleton
class SocialSyncCoordinator @Inject constructor(
    @ApplicationContext private val context: Context,
    private val playbackCoordinator: PlaybackCoordinator,
    private val okHttpClient: OkHttpClient,
    private val sourceRegistry: SourceRegistry,
    private val notificationManager: SocialNotificationManager,
    private val prefsRepo: UserPreferencesRepository,
    private val lanDiscoveryManager: LanDiscoveryManager,
    private val remoteConfigManager: RemoteConfigManager,
    private val developerTelemetry: DeveloperTelemetry,
    private val statsDao: StatsDao,
    private val trackDao: TrackDao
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
    private var lanServer: LanRoomServer? = null
    private var lanHostPort: Int = 0
    @Volatile
    private var lanActivePeerCount: Int = 0
    private var lanClientWs: LanWebSocketClient? = null
    private val lanAttemptedEndpoints = LinkedHashSet<String>()
    private val queueRequestersMutable = LinkedHashMap<String, String>()
    private var lanDiscoveryJob: Job? = null
    private var lanPingJob: Job? = null
    @Volatile
    private var lanClientReady: Boolean = false
    private val roomStateLock = Any()
    private val onlineMembers = LinkedHashSet<String>()
    private val roomMemberMap = LinkedHashMap<String, RoomMemberInfo>()
    private val roomMemberTasteMap = LinkedHashMap<String, TasteSignature>()
    @Volatile
    private var myTasteSignature: TasteSignature? = null
    private val admittedGuestIds = LinkedHashSet<String>()
    private val confirmedGuestIds = LinkedHashSet<String>()
    private val invitedTokens = LinkedHashSet<String>()
    private val invitedHandlesMutable = LinkedHashSet<String>()
    private val hostBroadcastWakeSignal = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
    private val localSenderId: String = UUID.randomUUID().toString().take(12)
    private val deviceHashHex: String by lazy {
        val androidId = runCatching {
            Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
        }.getOrNull().orEmpty()
        val seed = androidId.ifBlank { persisted.profile.ownerId.ifBlank { defaultDeviceName() } }
        MessageDigest.getInstance("SHA-256")
            .digest("songly:dev:$seed".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }
    private var hostBroadcastJob: Job? = null
    private var guestControlObserverJob: Job? = null
    private var pingJob: Job? = null
    private var bannerClearJob: Job? = null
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
    @Volatile
    private var pendingGuestActionId: String? = null
    @Volatile
    private var guestControlGraceUntilElapsedMs: Long = 0L
    @Volatile
    private var lastAckActionId: String = ""
    @Volatile
    private var partyAudioOffsetCacheMs: Int = 0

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
        scope.launch {
            prefsRepo.settings
                .map { it.partyAudioOffsetMs }
                .distinctUntilChanged()
                .collect { offsetMs ->
                    partyAudioOffsetCacheMs = offsetMs
                    _uiState.update { it.copy(partyAudioOffsetMs = offsetMs) }
                }
        }
        scope.launch {
            _uiState
                .map { it.role != SyncRole.NONE && it.isConnected }
                .distinctUntilChanged()
                .collect { inActiveParty ->
                    developerTelemetry.setPartySyncActive(inActiveParty)
                }
        }
        migrateExistingHandleToD1IfNeeded()
        observeAndShareLocalTaste()
    }

    private fun observeAndShareLocalTaste() {
        scope.launch {
            while (isActive) {
                refreshLocalTasteSnapshot(shareIfChanged = persisted.profile.handle.isNotBlank())
                delay(45_000L)
            }
        }
    }

    private suspend fun refreshLocalTasteSnapshot(shareIfChanged: Boolean) {
        val topPlayed = runCatching { statsDao.observeTopPlayedTracks(18).first().map { it.toDomain() } }.getOrDefault(emptyList())
        val liked = runCatching { trackDao.observeLiked().first().take(18).map { it.toDomain() } }.getOrDefault(emptyList())
        val recent = runCatching { statsDao.observeRecentlyPlayed(15).first().map { it.toDomain() } }.getOrDefault(emptyList())
        val pool = (topPlayed + liked + recent)
            .map(RadioTrackFilter::cleanTrackMetadata)
            .filter { it.title.isNotBlank() && it.artist.isNotBlank() && !it.artist.equals("Unknown Artist", true) }

        val artistCounts = LinkedHashMap<String, Int>()
        val artistCanonical = LinkedHashMap<String, String>()
        pool.forEachIndexed { idx, track ->
            val primary = track.artist.split(",", "&", "feat.", "ft.", ignoreCase = true).first().trim()
            val key = primary.lowercase()
            if (primary.isNotBlank()) {
                artistCanonical.putIfAbsent(key, primary)
                artistCounts[key] = (artistCounts[key] ?: 0) + if (idx < 10) 2 else 1
            }
        }
        val topArtists = artistCounts.entries
            .sortedByDescending { it.value }
            .mapNotNull { artistCanonical[it.key] }
            .take(8)
        val topKeys = pool.distinctBy { it.normalizedKey }.take(10).map { it.normalizedKey }
        val textBlob = pool.joinToString(" ") { "${it.title} ${it.artist}".lowercase() }
        val vibeTags = buildList {
            if (textBlob.contains("arijit") || textBlob.contains("pritam") || textBlob.contains("romantic") || textBlob.contains("bollywood")) add("Hindi")
            if (textBlob.contains("punjabi") || textBlob.contains("diljit") || textBlob.contains("ap dhillon") || textBlob.contains("karan aujla")) add("Punjabi")
            if (textBlob.contains("bangla") || textBlob.contains("bengali") || textBlob.contains("tahsan")) add("Bangla")
            if (textBlob.contains("bhojpuri") || textBlob.contains("pawan singh") || textBlob.contains("khesari")) add("Bhojpuri")
            if (textBlob.contains("lofi") || textBlob.contains("chill") || textBlob.contains("acoustic")) add("Chill")
            if (textBlob.contains("weeknd") || textBlob.contains("pop") || textBlob.contains("dua lipa")) add("Pop")
            if (isEmpty() && topArtists.isNotEmpty()) add("Mixed Hits")
        }.take(3)

        val sig = TasteSignature(
            ownerHandle = persisted.profile.handle,
            topArtists = topArtists,
            topTrackKeys = topKeys,
            vibeTags = vibeTags,
            updatedAtMs = System.currentTimeMillis()
        )
        myTasteSignature = sig
        if (sig.topArtists.isNotEmpty()) {
            synchronized(roomStateLock) {
                if (_uiState.value.role != SyncRole.NONE) {
                    roomMemberTasteMap[localSenderId] = sig
                }
            }
        }
        recomputeBlendPreviews()

        if (shareIfChanged && sig.topArtists.isNotEmpty() && persisted.profile.handle.isNotBlank()) {
            val encoded = TasteBlendEngine.encode(sig)
            val digest = MessageDigest.getInstance("SHA-256")
                .digest("${sig.ownerHandle}|${sig.topArtists.joinToString(",")}|${sig.topTrackKeys.take(4).joinToString(",")}".toByteArray())
                .joinToString("") { "%02x".format(it) }
                .take(16)
            val prevDigest = prefs.getString("last_taste_digest", "").orEmpty()
            if (digest != prevDigest) {
                val me = persisted.profile
                val targets = persisted.friends.filter { it.status == FriendStatus.ACCEPTED }.take(8)
                if (targets.isNotEmpty()) {
                    targets.forEach { friend ->
                        deliverInboxEnvelope(
                            targetHandle = friend.handle,
                            envelope = SocialInboxEnvelope(
                                id = UUID.randomUUID().toString(),
                                type = "TASTE_SHARE",
                                fromHandle = me.handle,
                                fromDisplayName = me.displayName.ifBlank { me.handle },
                                tasteSignatureJson = encoded,
                                sentAtMs = System.currentTimeMillis()
                            )
                        )
                    }
                    prefs.edit().putString("last_taste_digest", digest).apply()
                }
            }
        }
    }

    private fun currentTasteJson(): String {
        val sig = myTasteSignature ?: return ""
        if (sig.topArtists.isEmpty()) return ""
        return TasteBlendEngine.encode(sig.copy(ownerHandle = persisted.profile.handle))
    }

    private fun snapshotRoomTasteMap(): Map<String, String> = synchronized(roomStateLock) {
        roomMemberTasteMap.mapValues { (_, sig) -> TasteBlendEngine.encode(sig) }
    }

    private fun recomputeBlendPreviews() {
        val mine = myTasteSignature
        val friendsSnap = persisted.friends
        val fMap = LinkedHashMap<String, BlendPreview>()
        friendsSnap.forEach { f ->
            val peerSig = TasteBlendEngine.decodeOrNull(f.tasteSignatureJson)
            val comp = TasteBlendEngine.computeFriendBlend(mine, peerSig)
            if (comp != null) {
                fMap[f.handle.lowercase()] = BlendPreview(
                    matchPercent = comp.matchPercent,
                    sharedArtists = comp.sharedArtists,
                    vibeLabel = comp.vibeLabel
                )
            }
        }
        val roomComp = synchronized(roomStateLock) {
            val allSigs = roomMemberTasteMap.values.toList()
            if (allSigs.size >= 2) TasteBlendEngine.computeRoomBlend(allSigs) else null
        }
        val roomPreview = roomComp?.let {
            BlendPreview(it.matchPercent, it.sharedArtists, it.vibeLabel)
        }
        _uiState.update { curr ->
            curr.copy(
                friendBlendMap = fMap,
                roomBlendPreview = roomPreview
            )
        }
    }

    fun dismissBlendSheet() {
        _uiState.update { it.copy(activeBlendSheet = null) }
    }

    fun openFriendBlend(rawHandle: String) {
        val handle = SocialHandleHelper.normalizeHandle(rawHandle)
        val friend = persisted.friends.firstOrNull { it.handle == handle } ?: return
        val friendSig = TasteBlendEngine.decodeOrNull(friend.tasteSignatureJson)
        if (friendSig == null || friendSig.topArtists.isEmpty()) {
            _uiState.update {
                it.copy(statusMessage = "${friend.displayName.ifBlank { "@$handle" }} hasn't synced taste yet — ask them to open Songly once.")
            }
            return
        }
        _uiState.update { it.copy(isGeneratingBlend = true, statusMessage = "Building Blend with @$handle…") }
        scope.launch {
            if (myTasteSignature == null || myTasteSignature?.topArtists.isNullOrEmpty()) {
                refreshLocalTasteSnapshot(shareIfChanged = false)
            }
            val mine = myTasteSignature
            val blendComp = TasteBlendEngine.computeFriendBlend(mine, friendSig)
            val yt = sourceRegistry.getSource(AudioSourceType.YOUTUBE_MUSIC)
            val saavn = sourceRegistry.getSource(AudioSourceType.JIOSAAVN)
            val myArtists = mine?.topArtists.orEmpty().take(3)
            val peerArtists = friendSig.topArtists.take(3)
            val sharedNorm = blendComp?.sharedArtists.orEmpty().map { it.lowercase() }.toSet()

            val myList = mutableListOf<Track>()
            val peerList = mutableListOf<Track>()
            coroutineScope {
                val myJobs = myArtists.map { artist ->
                    async {
                        val tracks = yt?.searchTracks("$artist hit songs", limit = 8)?.getOrNull().orEmpty()
                        artist to tracks
                    }
                }
                val peerJobs = peerArtists.map { artist ->
                    async {
                        val ytTracks = yt?.searchTracks("$artist hit songs", limit = 8)?.getOrNull().orEmpty()
                        val pool = if (ytTracks.size < 3) {
                            ytTracks + saavn?.searchTracks(artist, limit = 6)?.getOrNull().orEmpty()
                        } else ytTracks
                        artist to pool
                    }
                }
                myJobs.forEach { myList.addAll(it.await().second) }
                peerJobs.forEach { peerList.addAll(it.await().second) }
            }

            val finalTracks = mutableListOf<Track>()
            val tagMap = LinkedHashMap<String, String>()
            val seenKeys = HashSet<String>()
            val peerLabel = friend.displayName.ifBlank { "@$handle" }
            val maxLen = maxOf(myList.size, peerList.size)
            for (i in 0 until maxLen) {
                if (finalTracks.size >= 18) break
                myList.getOrNull(i)?.let(RadioTrackFilter::cleanTrackMetadata)?.let { t ->
                    if (seenKeys.add(t.normalizedKey)) {
                        val primaryArt = t.artist.split(",", "&").first().trim().lowercase()
                        val tag = if (primaryArt in sharedNorm) "Both Love" else "For You"
                        tagMap[t.id] = tag
                        finalTracks.add(t)
                    }
                }
                if (finalTracks.size >= 18) break
                peerList.getOrNull(i)?.let(RadioTrackFilter::cleanTrackMetadata)?.let { t ->
                    if (seenKeys.add(t.normalizedKey)) {
                        val primaryArt = t.artist.split(",", "&").first().trim().lowercase()
                        val tag = if (primaryArt in sharedNorm) "Both Love" else "For @$handle"
                        tagMap[t.id] = tag
                        finalTracks.add(t)
                    }
                }
            }

            if (finalTracks.isEmpty()) {
                _uiState.update {
                    it.copy(isGeneratingBlend = false, statusMessage = "Couldn't build Blend tracks right now")
                }
                return@launch
            }
            val pct = blendComp?.matchPercent ?: 75
            _uiState.update {
                it.copy(
                    isGeneratingBlend = false,
                    statusMessage = null,
                    activeBlendSheet = ActiveBlendSheetState(
                        title = "You + $peerLabel Blend",
                        subtitle = blendComp?.vibeLabel ?: "Shared taste mix",
                        matchPercent = pct,
                        sharedArtists = blendComp?.sharedArtists.orEmpty(),
                        tracks = finalTracks,
                        sourceTagsByTrackId = tagMap
                    )
                )
            }
        }
    }

    fun playBlendTracks(tracks: List<Track>, startIndex: Int = 0) {
        if (tracks.isEmpty()) return
        val state = _uiState.value
        if (state.role == SyncRole.GUEST && state.isConnected && !state.allowParticipantControl) {
            _uiState.update { it.copy(statusMessage = "Only Host can start a new queue in this locked Party") }
            return
        }
        mainScope.launch {
            playbackCoordinator.playQueue(tracks, startIndex.coerceIn(0, tracks.lastIndex))
        }
        dismissBlendSheet()
    }

    fun playPartyRoomBlend() {
        val state = _uiState.value
        if (state.role == SyncRole.NONE || !state.isConnected) return
        val allSigs = synchronized(roomStateLock) {
            myTasteSignature?.takeIf { it.topArtists.isNotEmpty() }?.let { roomMemberTasteMap[localSenderId] = it }
            roomMemberTasteMap.entries.map { (id, sig) -> id to sig }
        }.filter { it.second.topArtists.isNotEmpty() }

        if (allSigs.isEmpty()) {
            _uiState.update { it.copy(statusMessage = "Play a few songs first so room members share taste signatures") }
            return
        }
        if (state.role == SyncRole.GUEST && !state.allowParticipantControl && !state.allowGuestQueueSuggestions) {
            _uiState.update { it.copy(statusMessage = "Host controls playback & queue suggestions in this room") }
            return
        }

        _uiState.update { it.copy(isGeneratingBlend = true, statusMessage = "Mixing Party Room Blend…") }
        scope.launch {
            val blendComp = TasteBlendEngine.computeRoomBlend(allSigs.map { it.second })
            val seeds = blendComp?.seedArtists.orEmpty().ifEmpty { allSigs.flatMap { it.second.topArtists }.distinct().take(5) }
            val yt = sourceRegistry.getSource(AudioSourceType.YOUTUBE_MUSIC)
            val perSeedTracks = coroutineScope {
                seeds.map { artist ->
                    async {
                        artist to yt?.searchTracks("$artist popular songs", limit = 6)?.getOrNull().orEmpty()
                    }
                }.map { it.await() }
            }

            val blended = mutableListOf<Track>()
            val seen = HashSet<String>()
            val requesterLabels = LinkedHashMap<String, String>()
            val maxDepth = perSeedTracks.maxOfOrNull { it.second.size } ?: 0
            for (d in 0 until maxDepth) {
                if (blended.size >= 18) break
                for ((seedArtist, tracks) in perSeedTracks) {
                    val t = tracks.getOrNull(d)?.let(RadioTrackFilter::cleanTrackMetadata) ?: continue
                    if (seen.add(t.normalizedKey)) {
                        blended.add(t)
                        val owner = allSigs.firstOrNull { (_, sig) ->
                            sig.topArtists.any { it.equals(seedArtist, ignoreCase = true) }
                        }?.second?.ownerHandle?.takeIf { it.isNotBlank() }?.let { "@$it" }
                        requesterLabels[t.id] = owner ?: "Room Blend"
                        if (blended.size >= 18) break
                    }
                }
            }

            if (blended.isEmpty()) {
                _uiState.update { it.copy(isGeneratingBlend = false, statusMessage = "Couldn't load Room Blend right now") }
                return@launch
            }

            val pct = blendComp?.matchPercent ?: 80
            if (state.role == SyncRole.HOST || state.allowParticipantControl) {
                synchronized(roomStateLock) {
                    queueRequestersMutable.putAll(requesterLabels)
                }
                _uiState.update {
                    it.copy(
                        isGeneratingBlend = false,
                        queueRequesters = synchronized(roomStateLock) { queueRequestersMutable.toMap() },
                        statusMessage = "Playing Room Blend (${pct}% taste match)"
                    )
                }
                emitTopBanner("Playing Room Blend · ${pct}% taste match", isAccent = true)
                mainScope.launch {
                    playbackCoordinator.playQueue(blended, 0)
                }
            } else {
                // Guest with Queue Suggestions enabled suggests top 2 blended tracks cleanly
                blended.take(2).forEach { suggestTrackToParty(it) }
                _uiState.update {
                    it.copy(
                        isGeneratingBlend = false,
                        statusMessage = "Suggested 2 Room Blend picks to Host!"
                    )
                }
            }
        }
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

    fun dismissTopBanner() {
        bannerClearJob?.cancel()
        bannerClearJob = null
        _uiState.update { it.copy(topBannerEvent = null) }
    }

    fun setPartyAudioOffsetMs(offsetMs: Int) {
        val clamped = offsetMs.coerceIn(-250, 250)
        partyAudioOffsetCacheMs = clamped
        _uiState.update { it.copy(partyAudioOffsetMs = clamped) }
        scope.launch { prefsRepo.setPartyAudioOffsetMs(clamped) }
    }

    private fun emitTopBanner(text: String, isAccent: Boolean = false) {
        if (text.isBlank()) return
        val event = PartyBannerEvent(id = System.nanoTime(), text = text, isAccent = isAccent)
        _uiState.update { it.copy(topBannerEvent = event) }
        bannerClearJob?.cancel()
        bannerClearJob = scope.launch {
            delay(3_600L)
            _uiState.update { curr ->
                if (curr.topBannerEvent?.id == event.id) curr.copy(topBannerEvent = null) else curr
            }
        }
    }

    private fun putRoomMemberDedupLocked(info: RoomMemberInfo) {
        val normHandle = SocialHandleHelper.normalizeHandle(info.handle)
        val idKey = info.senderId.ifBlank { normHandle.ifBlank { info.displayName } }
        if (normHandle.isNotBlank()) {
            roomMemberMap.entries.removeAll { (existingKey, existingInfo) ->
                existingKey != idKey &&
                    SocialHandleHelper.normalizeHandle(existingInfo.handle) == normHandle
            }
        }
        roomMemberMap[idKey] = info
    }

    private fun syncInRoomStateLocked(
        list: List<RoomMemberInfo>? = null
    ): Triple<List<String>, List<RoomMemberInfo>, Set<String>> {
        if (list != null) {
            roomMemberMap.clear()
            list.forEach { info ->
                putRoomMemberDedupLocked(info)
            }
        } else {
            val snapshot = roomMemberMap.values.toList()
            roomMemberMap.clear()
            snapshot.forEach { info ->
                putRoomMemberDedupLocked(info)
            }
        }
        onlineMembers.clear()
        roomMemberMap.values.forEach { info ->
            val label = if (info.isHost && !info.displayName.endsWith("(Host)")) {
                "${info.displayName} (Host)"
            } else {
                info.displayName
            }
            if (label.isNotBlank()) onlineMembers.add(label)
        }
        val handles = roomMemberMap.values
            .mapNotNull { info -> SocialHandleHelper.normalizeHandle(info.handle).takeIf { it.isNotBlank() } }
            .toSet()
        invitedHandlesMutable.removeAll(handles)
        return Triple(onlineMembers.toList(), roomMemberMap.values.toList(), handles)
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
            val bannerMsg = if (allow) "Everyone can now control playback" else "Host-only control is active"
            emitTopBanner(bannerMsg, isAccent = allow)
            sendRoomEnvelope(
                SyncEnvelope(
                    type = "ROOM_SETTINGS",
                    senderId = localSenderId,
                    senderHandle = persisted.profile.handle,
                    hostName = state.hostName,
                    pin = state.pairingPin,
                    roomCode = state.roomCode,
                    currentIndex = p.currentIndex.coerceAtLeast(0),
                    positionMs = p.positionMs,
                    isPlaying = p.isPlaying,
                    allowParticipantControl = allow,
                    allowGuestQueueSuggestions = state.allowGuestQueueSuggestions,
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

    fun setAllowGuestQueueSuggestions(allow: Boolean) {
        _uiState.update { state ->
            state.copy(
                allowGuestQueueSuggestions = allow,
                statusMessage = if (allow) {
                    "Guests can now suggest & add songs to the queue"
                } else {
                    "Guest queue suggestions paused"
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
                    senderHandle = persisted.profile.handle,
                    hostName = state.hostName,
                    pin = state.pairingPin,
                    roomCode = state.roomCode,
                    currentIndex = p.currentIndex.coerceAtLeast(0),
                    positionMs = p.positionMs,
                    isPlaying = p.isPlaying,
                    allowParticipantControl = state.allowParticipantControl,
                    allowGuestQueueSuggestions = allow,
                    serverNowMs = System.currentTimeMillis()
                ),
                relay = relay
            )
        }
    }

    suspend fun searchTracksForPartyQueue(query: String): List<Track> = withContext(Dispatchers.IO) {
        val q = query.trim()
        if (q.length < 2) return@withContext emptyList()
        sourceRegistry.getSource(AudioSourceType.YOUTUBE_MUSIC)
            ?.searchTracksSmart(q, limit = 15)
            ?.getOrNull()
            ?.tracks
            .orEmpty()
    }

    fun suggestTrackToParty(track: Track) {
        val state = _uiState.value
        if (state.role == SyncRole.NONE || !state.isConnected) return
        if (state.role == SyncRole.HOST || state.allowParticipantControl) {
            playbackCoordinator.enqueueToEnd(track)
            _uiState.update { it.copy(statusMessage = "Added \"${track.title}\" to party queue") }
            return
        }
        if (!state.allowGuestQueueSuggestions) {
            _uiState.update { it.copy(statusMessage = "Host hasn't enabled guest queue suggestions") }
            return
        }
        val requesterName = myDisplayLabel()
        val requesterHandle = persisted.profile.handle
        sendRoomEnvelope(
            SyncEnvelope(
                type = "QUEUE_SUGGEST",
                senderId = localSenderId,
                senderHandle = requesterHandle,
                hostName = requesterName,
                pin = state.pairingPin,
                roomCode = state.roomCode,
                activeTrack = track,
                serverNowMs = System.currentTimeMillis()
            )
        )
        _uiState.update {
            it.copy(statusMessage = "Sent \"${track.title}\" to ${state.hostName.ifBlank { "Host" }} for queue")
        }
    }

    fun approveQueueSuggestion(suggestionId: String, playNext: Boolean) {
        val state = _uiState.value
        if (state.role != SyncRole.HOST) return
        val item = state.pendingQueueSuggestions.firstOrNull { it.id == suggestionId } ?: return
        val tag = item.senderHandle.takeIf { it.isNotBlank() }?.let { "@$it" } ?: item.senderName
        synchronized(roomStateLock) {
            queueRequestersMutable[item.track.id] = tag
        }
        if (playNext) {
            playbackCoordinator.playNext(item.track)
        } else {
            playbackCoordinator.enqueueToEnd(item.track)
        }
        val remaining = state.pendingQueueSuggestions.filterNot { it.id == suggestionId }
        val reqSnap = synchronized(roomStateLock) { queueRequestersMutable.toMap() }
        emitTopBanner("Added $tag's pick: ${item.track.title}", isAccent = true)
        appendFeed(
            SyncEnvelope(
                type = "ROOM_NOTICE",
                senderId = localSenderId,
                hostName = tag,
                text = "added \"${item.track.title}\" via $tag",
                serverNowMs = System.currentTimeMillis()
            )
        )
        _uiState.update {
            it.copy(
                pendingQueueSuggestions = remaining,
                queueRequesters = reqSnap,
                statusMessage = "Added \"${item.track.title}\" (requested by $tag)"
            )
        }
        hostBroadcastWakeSignal.tryEmit(Unit)
    }

    fun declineQueueSuggestion(suggestionId: String) {
        val state = _uiState.value
        if (state.role != SyncRole.HOST) return
        val item = state.pendingQueueSuggestions.firstOrNull { it.id == suggestionId } ?: return
        _uiState.update {
            it.copy(
                pendingQueueSuggestions = it.pendingQueueSuggestions.filterNot { s -> s.id == suggestionId },
                statusMessage = "Declined \"${item.track.title}\""
            )
        }
    }

    fun approveJoinRequest(senderId: String) {
        val state = _uiState.value
        if (state.role != SyncRole.HOST) return
        val req = state.pendingJoinRequests.firstOrNull { it.senderId == senderId } ?: return
        notificationManager.cancelEntryApprovalNotification(senderId)
        val (updatedMembers, roomInfos, inRoomHandlesSnapshot, admittedSnapshot, invitedSnapshot) = synchronized(roomStateLock) {
            admittedGuestIds.add(req.senderId)
            confirmedGuestIds.remove(req.senderId)
            putRoomMemberDedupLocked(
                RoomMemberInfo(
                    senderId = req.senderId,
                    displayName = req.name,
                    handle = req.senderHandle.ifBlank {
                        req.name.removePrefix("@").takeIf { it != req.name }.orEmpty()
                    },
                    isHost = false
                )
            )
            val (m, r, h) = syncInRoomStateLocked()
            SyncRoomSnapshot(m, r, h, admittedGuestIds.toList(), invitedHandlesMutable.toSet())
        }
        val remainingPending = state.pendingJoinRequests.filterNot { it.senderId == senderId }
        emitTopBanner("${req.name} joined the party", isAccent = true)
        _uiState.update {
            it.copy(
                members = updatedMembers,
                roomMembers = roomInfos,
                inRoomHandles = inRoomHandlesSnapshot,
                invitedFriendHandles = invitedSnapshot,
                pendingJoinRequests = remainingPending,
                statusMessage = "Allowed ${req.name} into the party"
            )
        }
                    val p = playbackCoordinator.uiState.value
                    val pin = state.pairingPin
                    val hostLabel = state.hostName
                    val tasteSnap = snapshotRoomTasteMap()
                    val sendWelcomePacket = {
                        sendRoomEnvelope(
                            SyncEnvelope(
                                type = "WELCOME",
                                senderId = localSenderId,
                                senderHandle = persisted.profile.handle,
                                targetSenderId = req.senderId,
                                roomCode = state.roomCode,
                                hostName = hostLabel,
                                pin = pin,
                                members = updatedMembers,
                                memberInfos = roomInfos,
                                admittedIds = admittedSnapshot,
                                memberTasteMap = tasteSnap,
                                currentIndex = p.currentIndex.coerceAtLeast(0),
                                positionMs = p.positionMs,
                                isPlaying = p.isPlaying,
                                allowParticipantControl = _uiState.value.allowParticipantControl,
                                allowGuestQueueSuggestions = _uiState.value.allowGuestQueueSuggestions,
                                lanPort = lanHostPort,
                                lanHosts = if (lanHostPort > 0) LanRoomServer.findAllLanIpv4Addresses() else emptyList(),
                                queueRequesters = synchronized(roomStateLock) { queueRequestersMutable.toMap() },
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
                            senderHandle = persisted.profile.handle,
                            members = updatedMembers,
                            memberInfos = roomInfos,
                            admittedIds = admittedSnapshot,
                            memberTasteMap = tasteSnap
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

    private sealed interface D1ClaimOutcome {
        data class Success(
            val nextChangeAvailableAtMs: Long,
            val hasRecoveryBlob: Boolean
        ) : D1ClaimOutcome

        data class Cooldown(
            val nextChangeAvailableAtMs: Long,
            val message: String
        ) : D1ClaimOutcome

        data class Error(
            val code: String,
            val message: String,
            val isMigrationCollision: Boolean = false
        ) : D1ClaimOutcome

        data class NetworkError(val message: String) : D1ClaimOutcome
    }

    private data class D1LookupResult(
        val exists: Boolean,
        val handle: String,
        val displayName: String,
        val publicKeyB64: String,
        val hasRecoveryBlob: Boolean
    )

    private fun handleApiBaseUrl(): String =
        remoteConfigManager.config.value.handleApiBaseUrl.trim().trimEnd('/')
            .ifBlank { BuildConfig.HANDLE_API_BASE_URL.trim().trimEnd('/') }

    private fun formatRemainingCooldown(remainingMs: Long): String {
        val totalMinutes = ((remainingMs.coerceAtLeast(60_000L)) / 60_000L).toInt()
        val hours = totalMinutes / 60
        val mins = totalMinutes % 60
        return when {
            hours > 0 && mins > 0 -> "${hours}h ${mins}m"
            hours > 0 -> "${hours}h"
            else -> "${mins.coerceAtLeast(1)}m"
        }
    }

    private fun migrateExistingHandleToD1IfNeeded() {
        val profile = persisted.profile
        if (profile.handle.isBlank() || profile.migratedToD1) return
        val cleanHandle = SocialHandleHelper.normalizeHandle(profile.handle)
        if (!SocialHandleHelper.isValidHandle(cleanHandle)) return

        scope.launch {
            delay(1_200L)
            val outcome = postHandleClaimToD1(
                handle = cleanHandle,
                ownerId = profile.ownerId.ifBlank { UUID.randomUUID().toString() },
                displayName = profile.displayName.ifBlank { cleanHandle },
                publicKeyB64 = profile.publicKeyB64,
                privateKeyB64 = profile.privateKeyB64,
                mode = "migration"
            )
            when (outcome) {
                is D1ClaimOutcome.Success -> {
                    synchronized(stateLock) {
                        persisted = persisted.copy(
                            profile = persisted.profile.copy(
                                migratedToD1 = true,
                                hasRecoveryPin = persisted.profile.hasRecoveryPin || outcome.hasRecoveryBlob
                            )
                        )
                        savePersistedLocked()
                    }
                    publishSocialCollections()
                }
                is D1ClaimOutcome.Error -> {
                    if (outcome.code == "taken" || outcome.isMigrationCollision) {
                        _uiState.update {
                            it.copy(
                                handleMigrationConflict = true,
                                statusMessage = "Another account claimed @$cleanHandle first — pick a free new @username in Profile once."
                            )
                        }
                    }
                }
                else -> Unit // Retry quietly on next launch if offline
            }
        }
    }

    private fun postHandleClaimToD1(
        handle: String,
        ownerId: String,
        displayName: String,
        publicKeyB64: String,
        privateKeyB64: String,
        encryptedRecoveryBlob: String = "",
        mode: String = "claim"
    ): D1ClaimOutcome {
        val base = handleApiBaseUrl()
        if (!base.startsWith("https://")) {
            return D1ClaimOutcome.NetworkError("Handle registry URL missing.")
        }
        val signedClaim = SocialCryptoIdentity.signClaim(
            HandleClaimPayload(
                handle = handle,
                ownerId = ownerId,
                displayName = displayName,
                publicKeyB64 = publicKeyB64,
                claimedAtMs = System.currentTimeMillis()
            ),
            privateKeyB64 = privateKeyB64
        )
        val bodyJson = JSONObject().apply {
            put("handle", signedClaim.handle)
            put("ownerId", signedClaim.ownerId)
            put("displayName", signedClaim.displayName)
            put("publicKeyB64", signedClaim.publicKeyB64)
            put("signatureB64", signedClaim.signatureB64)
            put("claimedAtMs", signedClaim.claimedAtMs)
            put("deviceHash", deviceHashHex)
            if (encryptedRecoveryBlob.isNotBlank()) {
                put("encryptedRecoveryBlob", encryptedRecoveryBlob)
            }
            put("mode", mode)
        }.toString()

        return runCatching {
            val req = Request.Builder()
                .url("$base/handles/claim")
                .header("Accept", "application/json")
                .header("User-Agent", "Songly-Android/${BuildConfig.VERSION_NAME}")
                .post(bodyJson.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            okHttpClient.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                val obj = runCatching { JSONObject(raw) }.getOrNull() ?: JSONObject()
                when {
                    resp.isSuccessful && obj.optBoolean("ok", false) -> {
                        D1ClaimOutcome.Success(
                            nextChangeAvailableAtMs = obj.optLong("nextChangeAvailableAtMs", 0L),
                            hasRecoveryBlob = obj.optBoolean("hasRecoveryBlob", false)
                        )
                    }
                    resp.code == 429 || obj.optString("error") == "cooldown" -> {
                        D1ClaimOutcome.Cooldown(
                            nextChangeAvailableAtMs = obj.optLong("nextChangeAvailableAtMs", 0L),
                            message = obj.optString(
                                "message",
                                "You can change your @username once every 24 hours."
                            )
                        )
                    }
                    resp.code in 400..499 -> {
                        D1ClaimOutcome.Error(
                            code = obj.optString("error", "rejected"),
                            message = obj.optString("message", "Could not register @$handle."),
                            isMigrationCollision = obj.optBoolean("isMigrationCollision", false)
                        )
                    }
                    else -> D1ClaimOutcome.NetworkError("Registry temporarily unavailable (${resp.code}).")
                }
            }
        }.getOrElse {
            D1ClaimOutcome.NetworkError("Couldn't reach Songly handle server — check your internet.")
        }
    }

    private fun lookupHandleInD1(handle: String): D1LookupResult? {
        val base = handleApiBaseUrl()
        if (!base.startsWith("https://")) return null
        val enc = URLEncoder.encode(handle, "UTF-8")
        return runCatching {
            val req = Request.Builder()
                .url("$base/handles/lookup?handle=$enc")
                .header("Accept", "application/json")
                .header("User-Agent", "Songly-Android/${BuildConfig.VERSION_NAME}")
                .get()
                .build()
            okHttpClient.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                val obj = JSONObject(raw)
                if (!resp.isSuccessful || !obj.optBoolean("ok", false)) return@use null
                D1LookupResult(
                    exists = obj.optBoolean("exists", false),
                    handle = obj.optString("handle", handle),
                    displayName = obj.optString("displayName", ""),
                    publicKeyB64 = obj.optString("publicKeyB64", ""),
                    hasRecoveryBlob = obj.optBoolean("hasRecoveryBlob", false)
                )
            }
        }.getOrNull()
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
        val nowMs = System.currentTimeMillis()
        val isHandleRename = myProfile.handle.isNotBlank() && cleanHandle != myProfile.handle
        if (isHandleRename && !_uiState.value.handleMigrationConflict && myProfile.nextHandleChangeAvailableAtMs > nowMs) {
            val remaining = formatRemainingCooldown(myProfile.nextHandleChangeAvailableAtMs - nowMs)
            _uiState.update {
                it.copy(statusMessage = "Username locks for 24h after each change — wait $remaining before renaming.")
            }
            return
        }

        val myOwnerId = myProfile.ownerId.ifBlank { UUID.randomUUID().toString() }
        val (myPub, myPriv) = if (myProfile.publicKeyB64.isNotBlank() && myProfile.privateKeyB64.isNotBlank()) {
            myProfile.publicKeyB64 to myProfile.privateKeyB64
        } else {
            SocialCryptoIdentity.generateKeyPair()
        }
        val claimMode = if (_uiState.value.handleMigrationConflict) "migration_free" else "claim"

        _uiState.update { it.copy(isCheckingHandle = true, statusMessage = "Claiming @$cleanHandle globally…") }
        scope.launch {
            when (val outcome = postHandleClaimToD1(
                handle = cleanHandle,
                ownerId = myOwnerId,
                displayName = cleanName,
                publicKeyB64 = myPub,
                privateKeyB64 = myPriv,
                mode = claimMode
            )) {
                is D1ClaimOutcome.Success -> {
                    synchronized(stateLock) {
                        persisted = persisted.copy(
                            profile = persisted.profile.copy(
                                handle = cleanHandle,
                                displayName = cleanName,
                                ownerId = myOwnerId,
                                publicKeyB64 = myPub,
                                privateKeyB64 = myPriv,
                                hasRecoveryPin = persisted.profile.hasRecoveryPin || outcome.hasRecoveryBlob,
                                nextHandleChangeAvailableAtMs = outcome.nextChangeAvailableAtMs,
                                migratedToD1 = true
                            )
                        )
                        savePersistedLocked()
                    }
                    // Also publish to legacy ntfy topic in background so v1.0.4 peers can still resolve cleanly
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
                    runCatching {
                        postNtfyMessage(
                            SocialHandleHelper.handleClaimNtfyTopic(cleanHandle),
                            SocialJson.encodeHandleClaim(signedClaim)
                        )
                    }
                    closeInboxSocket()
                    _uiState.update { it.copy(isCheckingHandle = false, handleMigrationConflict = false) }
                    publishSocialCollections(
                        status = if (isHandleRename || myProfile.handle.isBlank()) {
                            "Permanent username @$cleanHandle claimed! Locks for 24 hours."
                        } else {
                            "Display name updated for @$cleanHandle!"
                        }
                    )
                    if (myProfile.handle.isNotBlank() &&
                        (cleanHandle != myProfile.handle || cleanName != myProfile.displayName)
                    ) {
                        broadcastHandleRenameToFriends(
                            oldHandle = myProfile.handle,
                            newHandle = cleanHandle,
                            newDisplayName = cleanName,
                            ownerId = myOwnerId
                        )
                    }
                    evaluateInboxConnectionLifecycle(triggerCatchupPoll = true)
                }
                is D1ClaimOutcome.Cooldown -> {
                    synchronized(stateLock) {
                        persisted = persisted.copy(
                            profile = persisted.profile.copy(
                                nextHandleChangeAvailableAtMs = outcome.nextChangeAvailableAtMs
                            )
                        )
                        savePersistedLocked()
                    }
                    _uiState.update { it.copy(isCheckingHandle = false) }
                    publishSocialCollections(status = outcome.message)
                }
                is D1ClaimOutcome.Error -> {
                    val suggestion = if (outcome.code == "taken") {
                        " Try @${cleanHandle}_${Random.nextInt(10, 99)}"
                    } else {
                        ""
                    }
                    _uiState.update {
                        it.copy(
                            isCheckingHandle = false,
                            statusMessage = outcome.message + suggestion
                        )
                    }
                }
                is D1ClaimOutcome.NetworkError -> {
                    _uiState.update {
                        it.copy(isCheckingHandle = false, statusMessage = outcome.message)
                    }
                }
            }
        }
    }

    fun setRecoveryPin(rawPin: String) {
        val pin = rawPin.trim()
        val myProfile = persisted.profile
        if (myProfile.handle.isBlank() || myProfile.privateKeyB64.isBlank()) {
            _uiState.update { it.copy(statusMessage = "Claim your @username first before setting a Recovery PIN.") }
            return
        }
        if (pin.length !in 4..12) {
            _uiState.update { it.copy(statusMessage = "Recovery PIN must be 4-12 characters.") }
            return
        }

        _uiState.update { it.copy(isCheckingHandle = true, statusMessage = "Encrypting Recovery PIN locally…") }
        scope.launch {
            val encryptedBlob = runCatching {
                SocialCryptoIdentity.encryptPrivateKeyWithPin(myProfile.privateKeyB64, pin)
            }.getOrNull()
            if (encryptedBlob.isNullOrBlank()) {
                _uiState.update { it.copy(isCheckingHandle = false, statusMessage = "Could not encrypt key with PIN.") }
                return@launch
            }
            when (val outcome = postHandleClaimToD1(
                handle = myProfile.handle,
                ownerId = myProfile.ownerId,
                displayName = myProfile.displayName.ifBlank { myProfile.handle },
                publicKeyB64 = myProfile.publicKeyB64,
                privateKeyB64 = myProfile.privateKeyB64,
                encryptedRecoveryBlob = encryptedBlob,
                mode = "claim"
            )) {
                is D1ClaimOutcome.Success -> {
                    synchronized(stateLock) {
                        persisted = persisted.copy(
                            profile = persisted.profile.copy(
                                hasRecoveryPin = true,
                                migratedToD1 = true
                            )
                        )
                        savePersistedLocked()
                    }
                    _uiState.update { it.copy(isCheckingHandle = false) }
                    publishSocialCollections(
                        status = "Recovery PIN backed up! Keep your PIN safe to restore @${myProfile.handle} anytime."
                    )
                }
                is D1ClaimOutcome.Error -> {
                    _uiState.update { it.copy(isCheckingHandle = false, statusMessage = outcome.message) }
                }
                is D1ClaimOutcome.Cooldown -> {
                    _uiState.update { it.copy(isCheckingHandle = false, statusMessage = outcome.message) }
                }
                is D1ClaimOutcome.NetworkError -> {
                    _uiState.update { it.copy(isCheckingHandle = false, statusMessage = outcome.message) }
                }
            }
        }
    }

    fun restoreUsernameWithPin(rawHandle: String, rawPin: String) {
        val cleanHandle = SocialHandleHelper.normalizeHandle(rawHandle)
        val cleanPin = rawPin.trim()
        if (!SocialHandleHelper.isValidHandle(cleanHandle)) {
            _uiState.update { it.copy(statusMessage = "Enter a valid @username to restore.") }
            return
        }
        if (cleanPin.length !in 4..12) {
            _uiState.update { it.copy(statusMessage = "Enter your 4-12 character Recovery PIN.") }
            return
        }
        val base = handleApiBaseUrl()
        if (!base.startsWith("https://")) {
            _uiState.update { it.copy(statusMessage = "Handle server unavailable.") }
            return
        }

        _uiState.update { it.copy(isCheckingHandle = true, statusMessage = "Fetching backup for @$cleanHandle…") }
        scope.launch {
            val encHandle = URLEncoder.encode(cleanHandle, "UTF-8")
            val fetchJson = runCatching {
                val req = Request.Builder()
                    .url("$base/handles/restore?handle=$encHandle")
                    .header("Accept", "application/json")
                    .header("User-Agent", "Songly-Android/${BuildConfig.VERSION_NAME}")
                    .get()
                    .build()
                okHttpClient.newCall(req).execute().use { resp ->
                    resp.code to (resp.body?.string().orEmpty())
                }
            }.getOrNull()

            if (fetchJson == null) {
                _uiState.update { it.copy(isCheckingHandle = false, statusMessage = "Couldn't reach server — check your internet.") }
                return@launch
            }
            val (code, rawBody) = fetchJson
            val obj = runCatching { JSONObject(rawBody) }.getOrNull() ?: JSONObject()
            if (code == 404 || !obj.optBoolean("ok", false)) {
                _uiState.update {
                    it.copy(isCheckingHandle = false, statusMessage = obj.optString("message", "@$cleanHandle not found."))
                }
                return@launch
            }
            val blob = obj.optString("encryptedRecoveryBlob", "")
            if (blob.isBlank()) {
                _uiState.update {
                    it.copy(isCheckingHandle = false, statusMessage = "@$cleanHandle doesn't have a Recovery PIN set.")
                }
                return@launch
            }
            val decryptedPriv = SocialCryptoIdentity.decryptPrivateKeyWithPin(blob, cleanPin)
            if (decryptedPriv.isNullOrBlank()) {
                _uiState.update {
                    it.copy(isCheckingHandle = false, statusMessage = "Incorrect Recovery PIN for @$cleanHandle.")
                }
                return@launch
            }

            val restoredPub = obj.optString("publicKeyB64", "")
            val restoredDisplayName = obj.optString("displayName", cleanHandle).ifBlank { cleanHandle }
            val proofProbe = SocialCryptoIdentity.signText("RESTORE|$cleanHandle", decryptedPriv)
            if (!SocialCryptoIdentity.verifyText("RESTORE|$cleanHandle", proofProbe, restoredPub)) {
                _uiState.update {
                    it.copy(isCheckingHandle = false, statusMessage = "Recovered key did not match @$cleanHandle identity.")
                }
                return@launch
            }

            val restoredOwnerId = persisted.profile.ownerId.ifBlank { UUID.randomUUID().toString() }
            when (val outcome = postHandleClaimToD1(
                handle = cleanHandle,
                ownerId = restoredOwnerId,
                displayName = restoredDisplayName,
                publicKeyB64 = restoredPub,
                privateKeyB64 = decryptedPriv,
                encryptedRecoveryBlob = blob,
                mode = "restore"
            )) {
                is D1ClaimOutcome.Success -> {
                    synchronized(stateLock) {
                        persisted = persisted.copy(
                            profile = persisted.profile.copy(
                                handle = cleanHandle,
                                displayName = restoredDisplayName,
                                ownerId = restoredOwnerId,
                                publicKeyB64 = restoredPub,
                                privateKeyB64 = decryptedPriv,
                                hasRecoveryPin = true,
                                nextHandleChangeAvailableAtMs = outcome.nextChangeAvailableAtMs,
                                migratedToD1 = true
                            )
                        )
                        savePersistedLocked()
                    }
                    closeInboxSocket()
                    _uiState.update { it.copy(isCheckingHandle = false, handleMigrationConflict = false) }
                    publishSocialCollections(status = "Welcome back @$cleanHandle! Account restored on this device.")
                    evaluateInboxConnectionLifecycle(triggerCatchupPoll = true)
                }
                is D1ClaimOutcome.Error -> {
                    _uiState.update { it.copy(isCheckingHandle = false, statusMessage = outcome.message) }
                }
                is D1ClaimOutcome.Cooldown -> {
                    _uiState.update { it.copy(isCheckingHandle = false, statusMessage = outcome.message) }
                }
                is D1ClaimOutcome.NetworkError -> {
                    _uiState.update { it.copy(isCheckingHandle = false, statusMessage = outcome.message) }
                }
            }
        }
    }

    private fun broadcastHandleRenameToFriends(
        oldHandle: String,
        newHandle: String,
        newDisplayName: String,
        ownerId: String
    ) {
        val accepted = synchronized(stateLock) {
            persisted.friends.filter { it.status == FriendStatus.ACCEPTED }
        }
        if (accepted.isEmpty()) return
        scope.launch {
            accepted.forEach { friend ->
                deliverInboxEnvelope(
                    targetHandle = friend.handle,
                    envelope = SocialInboxEnvelope(
                        id = UUID.randomUUID().toString(),
                        type = "HANDLE_RENAME",
                        fromHandle = newHandle,
                        previousHandle = oldHandle,
                        fromDisplayName = newDisplayName.ifBlank { newHandle },
                        fromOwnerId = ownerId,
                        pin = oldHandle,
                        sentAtMs = System.currentTimeMillis()
                    )
                )
            }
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
            val d1Lookup = lookupHandleInD1(targetHandle)
            val legacyClaim = if (d1Lookup == null || !d1Lookup.exists) {
                pollHandleClaims(SocialHandleHelper.handleClaimNtfyTopic(targetHandle))
                    .lastOrNull {
                        it.handle == targetHandle && (it.publicKeyB64.isBlank() || SocialCryptoIdentity.verifyClaim(it))
                    }
            } else {
                null
            }
            if (d1Lookup != null && !d1Lookup.exists && legacyClaim == null) {
                _uiState.update {
                    it.copy(statusMessage = "No user found with @$targetHandle — check spelling or ask them to claim it first.")
                }
                return@launch
            }
            val resolvedDisplayName = d1Lookup?.takeIf { it.exists }?.displayName?.takeIf { it.isNotBlank() }
                ?: legacyClaim?.displayName?.takeIf { it.isNotBlank() }
                ?: "@$targetHandle"
            val resolvedPubKey = d1Lookup?.takeIf { it.exists }?.publicKeyB64?.takeIf { it.isNotBlank() }
                ?: legacyClaim?.publicKeyB64.orEmpty()

            val envelope = SocialInboxEnvelope(
                id = UUID.randomUUID().toString(),
                type = "FRIEND_REQUEST",
                fromHandle = myProfile.handle,
                fromDisplayName = myProfile.displayName.ifBlank { myProfile.handle },
                fromOwnerId = myProfile.ownerId,
                tasteSignatureJson = currentTasteJson(),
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
                        tasteSignatureJson = currentTasteJson(),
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
        if (targetHandle in _uiState.value.inRoomHandles) {
            _uiState.update { it.copy(statusMessage = "@$targetHandle is already in your room") }
            return
        }
        val myName = me.displayName.ifBlank { me.handle }
        val activeState = _uiState.value
        val pinToShare = if (activeState.role != SyncRole.NONE && activeState.isConnected && activeState.pairingPin.isNotBlank()) {
            activeState.pairingPin
        } else {
            val generatedPin = Random.nextInt(100_000, 999_999).toString()
            startOnlineParty(customPin = generatedPin, displayName = myName)
            generatedPin
        }
        val inviteToken = UUID.randomUUID().toString().replace("-", "").take(10)
        val invitedSnap = synchronized(roomStateLock) {
            invitedTokens.add(inviteToken)
            invitedHandlesMutable.add(targetHandle)
            invitedHandlesMutable.toSet()
        }

        val track = playbackCoordinator.uiState.value.currentTrack
        _uiState.update {
            it.copy(
                invitedFriendHandles = invitedSnap,
                statusMessage = "Sending party invite to @$targetHandle…"
            )
        }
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
                    tasteSignatureJson = currentTasteJson(),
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
        val myHandle = persisted.profile.handle
        val topic = SyncPinHelper.onlineTopicForPin(cleanPin)
        val (initialMembers, initialInfos, initialHandles) = synchronized(roomStateLock) {
            onlineMembers.clear()
            roomMemberMap.clear()
            roomMemberTasteMap.clear()
            admittedGuestIds.clear()
            confirmedGuestIds.clear()
            myTasteSignature?.takeIf { it.topArtists.isNotEmpty() }?.let { sig ->
                roomMemberTasteMap[localSenderId] = sig.copy(ownerHandle = myHandle)
            }
            roomMemberMap[localSenderId] = RoomMemberInfo(
                senderId = localSenderId,
                displayName = hostTitle,
                handle = myHandle,
                isHost = true
            )
            onlineMembers.add("$hostTitle (Host)")
            syncInRoomStateLocked()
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
                roomMembers = initialInfos,
                inRoomHandles = initialHandles,
                invitedFriendHandles = emptySet(),
                pendingJoinRequests = emptyList(),
                feed = emptyList(),
                estimatedDriftMs = 0L,
                networkRttMs = 0L,
                transportMode = "Connecting…",
                statusMessage = "Connecting online party (PIN: $cleanPin)…"
            )
        }

        startLanHostServer(hostTitle, cleanPin, myHandle)

        val relay = OnlinePinRelaySession(
            okHttpClient = okHttpClient,
            topic = topic,
            scope = scope,
            cloudflareWssBaseUrl = remoteConfigManager.config.value.syncRelayWssUrl,
            clientId = localSenderId,
            isHostRole = true,
            onEdgePong = { sentMs, serverMs ->
                clockTracker.recordSample(sentMs, serverMs, System.currentTimeMillis())
                _uiState.update { curr ->
                    curr.copy(
                        networkRttMs = clockTracker.bestRttMs,
                        transportMode = onlineRelay?.currentTransportLabel().orEmpty().ifBlank { curr.transportMode }
                    )
                }
            },
            onReady = {
                _uiState.update {
                    it.copy(
                        isConnected = true,
                        transportMode = onlineRelay?.currentTransportLabel().orEmpty().ifBlank { "Cloud Relay" },
                        statusMessage = "Party live! Share PIN \"$cleanPin\" or invite friends inside the room."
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
                roomMembers = emptyList(),
                inRoomHandles = emptySet(),
                invitedFriendHandles = emptySet(),
                pendingJoinRequests = emptyList(),
                feed = emptyList(),
                estimatedDriftMs = 0L,
                networkRttMs = 0L,
                transportMode = "Connecting…",
                statusMessage = "Requesting entry to party PIN \"$cleanPin\"…"
            )
        }

        startLanGuestFastLane(myName, cleanPin)

        val relay = OnlinePinRelaySession(
            okHttpClient = okHttpClient,
            topic = topic,
            scope = scope,
            cloudflareWssBaseUrl = remoteConfigManager.config.value.syncRelayWssUrl,
            clientId = localSenderId,
            isHostRole = false,
            onEdgePong = { sentMs, serverMs ->
                estimatedClockOffsetMs = clockTracker.recordSample(sentMs, serverMs, System.currentTimeMillis())
                _uiState.update { curr ->
                    curr.copy(
                        networkRttMs = clockTracker.bestRttMs,
                        transportMode = if (lanClientReady) "Wi-Fi Direct" else onlineRelay?.currentTransportLabel().orEmpty()
                    )
                }
            },
            onReady = {
                _uiState.update {
                    it.copy(
                        transportMode = if (lanClientReady) "Wi-Fi Direct" else onlineRelay?.currentTransportLabel().orEmpty()
                    )
                }
                sendOnlineJoinAndPingLoop(myName, cleanPin)
            },
            onEnvelopeJson = { raw ->
                val env = SyncJson.decodeSealedOrNull(raw, cleanPin) ?: return@OnlinePinRelaySession
                if (env.senderId == localSenderId) return@OnlinePinRelaySession
                handleOnlineGuestEnvelope(env, myName, cleanPin)
            },
            onError = { err ->
                if (!lanClientReady) {
                    _uiState.update {
                        it.copy(isConnected = false, isWaitingApproval = false, statusMessage = "Disconnected: $err")
                    }
                }
            }
        )
        onlineRelay = relay
        relay.connect()
    }

    fun sendReaction(emoji: String) {
        val current = _uiState.value
        val relay = onlineRelay
        if (!current.isConnected || (relay == null && !lanClientReady)) return
        val sender = myDisplayLabel()
        val env = SyncEnvelope(
            type = "REACTION",
            senderId = localSenderId,
            senderHandle = persisted.profile.handle,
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
        val relay = onlineRelay
        if (clean.isBlank() || !current.isConnected || (relay == null && !lanClientReady)) return
        val sender = myDisplayLabel()
        val env = SyncEnvelope(
            type = "CHAT",
            senderId = localSenderId,
            senderHandle = persisted.profile.handle,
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
        if (notifyPeer && (prevRelay != null || lanClientReady || lanServer != null) && prevState.role == SyncRole.HOST) {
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
            if (notifyPeer && (prevRelay != null || lanClientReady) && prevState.isConnected) {
                sendRoomEnvelope(
                    SyncEnvelope(
                        type = "LEAVE",
                        senderId = localSenderId,
                        senderHandle = persisted.profile.handle,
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
        lanPingJob?.cancel()
        lanPingJob = null
        lanDiscoveryJob?.cancel()
        lanDiscoveryJob = null
        bannerClearJob?.cancel()
        bannerClearJob = null
        runCatching { lanDiscoveryManager.unregisterHost() }
        runCatching { lanDiscoveryManager.stopDiscovery() }
        runCatching { lanServer?.stop() }
        lanServer = null
        lanHostPort = 0
        lanActivePeerCount = 0
        runCatching { lanClientWs?.close() }
        lanClientWs = null
        lanClientReady = false
        lanAttemptedEndpoints.clear()
        playbackCoordinator.setGuestControlLocked(false)
        prevRelay?.close()
        onlineRelay = null
        synchronized(roomStateLock) {
            onlineMembers.clear()
            roomMemberMap.clear()
            roomMemberTasteMap.clear()
            admittedGuestIds.clear()
            confirmedGuestIds.clear()
            invitedTokens.clear()
            invitedHandlesMutable.clear()
            queueRequestersMutable.clear()
        }
        recomputeBlendPreviews()
        clockTracker.reset()
        estimatedClockOffsetMs = 0L
        lastHostSignalElapsedMs = 0L
        joinedOnlineAtElapsedMs = 0L
        lastAppliedSyncServerMs = 0L
        lastSyncQueueReqAtElapsedMs = 0L
        pendingJoinInviteToken = ""
        localParticipantName = ""
        pendingGuestActionId = null
        guestControlGraceUntilElapsedMs = 0L
        lastAckActionId = ""
        _uiState.update {
            it.copy(
                role = SyncRole.NONE,
                isConnected = false,
                isWaitingApproval = false,
                allowParticipantControl = false,
                allowGuestQueueSuggestions = false,
                roomCode = "",
                pairingPin = "",
                hostName = "",
                members = emptyList(),
                roomMembers = emptyList(),
                inRoomHandles = emptySet(),
                invitedFriendHandles = emptySet(),
                pendingJoinRequests = emptyList(),
                pendingQueueSuggestions = emptyList(),
                queueRequesters = emptyMap(),
                feed = emptyList(),
                estimatedDriftMs = 0L,
                networkRttMs = 0L,
                transportMode = "",
                topBannerEvent = null,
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
            var lastAckBroadcasted = ""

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
                val ackNow = lastAckActionId
                val ackPending = ackNow.isNotBlank() && ackNow != lastAckBroadcasted

                val (admittedSnapshot, memberInfosSnapshot, reqSnapshot) = synchronized(roomStateLock) {
                    Triple(
                        admittedGuestIds.toList(),
                        roomMemberMap.values.toList(),
                        queueRequestersMutable.toMap()
                    )
                }
                val allowSuggest = _uiState.value.allowGuestQueueSuggestions
                val lanIpsNow = if (lanHostPort > 0) LanRoomServer.findAllLanIpv4Addresses() else emptyList()
                if ((currIds != lastQueueIds || movedOutsideSentWindow) && currIds.isNotEmpty()) {
                    lastQueueIds = currIds
                    lastTrackId = activeTrackId
                    lastPlaying = livePlaying
                    lastAllowControl = allowCtrl
                    lastSentPosMs = livePosMs
                    lastTickSentAt = now
                    lastAckBroadcasted = ackNow
                    val (windowQueue, windowIdx) = SyncJson.fitQueueWindow(p.queue, liveIndex, maxTracks = 8)
                    lastSentWindowIds = windowQueue.map { it.id }.toSet()
                    sendRoomEnvelope(
                        SyncEnvelope(
                            type = "QUEUE_UPDATE",
                            senderId = localSenderId,
                            senderHandle = persisted.profile.handle,
                            hostName = hostName,
                            pin = pin,
                            roomCode = "PIN $pin",
                            queue = windowQueue,
                            activeTrack = activeTrack,
                            currentIndex = windowIdx,
                            positionMs = livePosMs,
                            isPlaying = livePlaying,
                            allowParticipantControl = allowCtrl,
                            allowGuestQueueSuggestions = allowSuggest,
                            lanPort = lanHostPort,
                            lanHosts = lanIpsNow,
                            queueRequesters = reqSnapshot,
                            memberInfos = memberInfosSnapshot,
                            admittedIds = admittedSnapshot,
                            ackActionId = ackNow,
                            serverNowMs = now
                        ),
                        pin = pin
                    )
                } else if (activeTrackId != lastTrackId ||
                    livePlaying != lastPlaying ||
                    allowCtrl != lastAllowControl ||
                    userSeeked ||
                    ackPending ||
                    (now - lastTickSentAt) >= if (livePlaying) 1_800L else 5_000L
                ) {
                    lastTrackId = activeTrackId
                    lastPlaying = livePlaying
                    lastAllowControl = allowCtrl
                    lastSentPosMs = livePosMs
                    lastTickSentAt = now
                    lastAckBroadcasted = ackNow
                    sendRoomEnvelope(
                        SyncEnvelope(
                            type = "SYNC_STATE",
                            senderId = localSenderId,
                            senderHandle = persisted.profile.handle,
                            hostName = hostName,
                            pin = pin,
                            roomCode = "PIN $pin",
                            activeTrack = activeTrack,
                            currentIndex = liveIndex,
                            positionMs = livePosMs,
                            isPlaying = livePlaying,
                            allowParticipantControl = allowCtrl,
                            allowGuestQueueSuggestions = allowSuggest,
                            lanPort = lanHostPort,
                            lanHosts = lanIpsNow,
                            queueRequesters = reqSnapshot,
                            memberInfos = memberInfosSnapshot,
                            admittedIds = admittedSnapshot,
                            ackActionId = ackNow,
                            serverNowMs = now
                        ),
                        pin = pin
                    )
                }
                withTimeoutOrNull(if (livePlaying) 450L else 1_000L) {
                    hostBroadcastWakeSignal.first()
                }
            }
        }
    }

    private fun handleOnlineHostEnvelope(env: SyncEnvelope, hostTitle: String, pin: String) {
        when (env.type) {
            "JOIN" -> {
                val guestId = env.senderId.ifBlank { env.name }
                val guestName = env.name.trim().ifBlank { "Friend" }
                val guestHandle = SocialHandleHelper.normalizeHandle(env.senderHandle)
                val state = _uiState.value

                val hasValidInvite = env.inviteToken.isNotBlank() &&
                    synchronized(roomStateLock) { env.inviteToken in invitedTokens }
                val alreadyAdmitted = !state.requireEntryApproval || hasValidInvite ||
                    synchronized(roomStateLock) { guestId in admittedGuestIds }

                if (alreadyAdmitted) {
                    val wasAlreadyMember = synchronized(roomStateLock) { guestId in roomMemberMap }
                    val (memberList, roomInfos, inRoomHandlesSnap, admittedSnapshot, invitedSnap) = synchronized(roomStateLock) {
                        admittedGuestIds.add(guestId)
                        TasteBlendEngine.decodeOrNull(env.senderTasteJson)?.let { gSig ->
                            if (gSig.topArtists.isNotEmpty()) {
                                roomMemberTasteMap[guestId] = gSig
                            }
                        }
                        putRoomMemberDedupLocked(
                            RoomMemberInfo(
                                senderId = guestId,
                                displayName = guestName,
                                handle = guestHandle,
                                isHost = false
                            )
                        )
                        val (m, r, h) = syncInRoomStateLocked()
                        SyncRoomSnapshot(m, r, h, admittedGuestIds.toList(), invitedHandlesMutable.toSet())
                    }
                    recomputeBlendPreviews()
                    if (!wasAlreadyMember) {
                        emitTopBanner(
                            if (hasValidInvite) "$guestName joined via invite" else "$guestName joined the party",
                            isAccent = true
                        )
                    }
                    _uiState.update {
                        it.copy(
                            members = memberList,
                            roomMembers = roomInfos,
                            inRoomHandles = inRoomHandlesSnap,
                            invitedFriendHandles = invitedSnap,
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
                    val lanIpsNow = if (lanHostPort > 0) LanRoomServer.findAllLanIpv4Addresses() else emptyList()
                    val reqSnap = synchronized(roomStateLock) { queueRequestersMutable.toMap() }
                    val tasteSnap = snapshotRoomTasteMap()
                    sendRoomEnvelope(
                        SyncEnvelope(
                            type = "WELCOME",
                            senderId = localSenderId,
                            senderHandle = persisted.profile.handle,
                            targetSenderId = guestId,
                            roomCode = "PIN $pin",
                            hostName = hostTitle,
                            pin = pin,
                            members = memberList,
                            memberInfos = roomInfos,
                            admittedIds = admittedSnapshot,
                            activeTrack = p.currentTrack,
                            currentIndex = p.currentIndex.coerceAtLeast(0),
                            positionMs = p.positionMs,
                            isPlaying = p.isPlaying,
                            allowParticipantControl = state.allowParticipantControl,
                            allowGuestQueueSuggestions = state.allowGuestQueueSuggestions,
                            lanPort = lanHostPort,
                            lanHosts = lanIpsNow,
                            queueRequesters = reqSnap,
                            memberTasteMap = tasteSnap,
                            serverNowMs = now,
                            accepted = true
                        ),
                        pin = pin
                    )
                    if (!wasAlreadyMember) {
                        sendRoomEnvelope(
                            SyncEnvelope(
                                type = "MEMBERS",
                                senderId = localSenderId,
                                senderHandle = persisted.profile.handle,
                                members = memberList,
                                memberInfos = roomInfos,
                                admittedIds = admittedSnapshot,
                                memberTasteMap = tasteSnap
                            ),
                            pin = pin
                        )
                    }
                    if (p.queue.isNotEmpty()) {
                        val (windowQueue, windowIdx) = SyncJson.fitQueueWindow(p.queue, p.currentIndex, maxTracks = 8)
                        sendRoomEnvelope(
                            SyncEnvelope(
                                type = "QUEUE_UPDATE",
                                senderId = localSenderId,
                                senderHandle = persisted.profile.handle,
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
                                memberInfos = roomInfos,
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
                            requestedAtMs = System.currentTimeMillis(),
                            senderHandle = guestHandle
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
                val (memberList, roomInfos, inRoomHandlesSnap, admittedSnapshot, invitedSnap) = synchronized(roomStateLock) {
                    if (env.senderId.isNotBlank()) {
                        admittedGuestIds.remove(env.senderId)
                        confirmedGuestIds.remove(env.senderId)
                        roomMemberMap.remove(env.senderId)
                    }
                    onlineMembers.remove(leftName)
                    val (m, r, h) = syncInRoomStateLocked()
                    SyncRoomSnapshot(m, r, h, admittedGuestIds.toList(), invitedHandlesMutable.toSet())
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
                emitTopBanner(noticeText, isAccent = false)
                _uiState.update {
                    it.copy(
                        members = memberList,
                        roomMembers = roomInfos,
                        inRoomHandles = inRoomHandlesSnap,
                        invitedFriendHandles = invitedSnap,
                        statusMessage = noticeText
                    )
                }
                sendRoomEnvelope(
                    SyncEnvelope(
                        type = "MEMBERS",
                        senderId = localSenderId,
                        senderHandle = persisted.profile.handle,
                        members = memberList,
                        memberInfos = roomInfos,
                        admittedIds = admittedSnapshot,
                        memberTasteMap = snapshotRoomTasteMap()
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
                val songTitle = env.activeTrack?.title ?: env.queue.getOrNull(env.currentIndex)?.title
                val controlText = when {
                    env.queue.isNotEmpty() || songTitle != null -> "played ${songTitle ?: "a track"}"
                    env.isPlaying -> "resumed playback"
                    else -> "paused music"
                }
                emitTopBanner("$actor $controlText", isAccent = true)
                appendFeed(
                    SyncEnvelope(
                        type = "CHAT",
                        hostName = actor,
                        text = controlText,
                        serverNowMs = System.currentTimeMillis()
                    )
                )
                if (env.actionId.isNotBlank()) {
                    lastAckActionId = env.actionId
                }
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
                        hostBroadcastWakeSignal.tryEmit(Unit)
                    }
                }
            }
            "QUEUE_SUGGEST" -> {
                val state = _uiState.value
                if (!state.allowGuestQueueSuggestions) return
                val guestId = env.senderId.ifBlank { return }
                val isAdmitted = synchronized(roomStateLock) {
                    !state.requireEntryApproval || guestId in admittedGuestIds
                }
                if (!isAdmitted) return
                val song = env.activeTrack ?: return
                val senderName = env.hostName.ifBlank { "Friend" }
                val senderHandle = SocialHandleHelper.normalizeHandle(env.senderHandle)
                val itemId = "${guestId}_${song.id}_${env.serverNowMs}"
                val suggestion = PendingQueueSuggestion(
                    id = itemId,
                    track = song,
                    senderId = guestId,
                    senderName = senderName,
                    senderHandle = senderHandle,
                    requestedAtMs = env.serverNowMs.takeIf { it > 0L } ?: System.currentTimeMillis()
                )
                val alreadyPending = state.pendingQueueSuggestions.any {
                    it.track.id == song.id && it.senderId == guestId
                }
                if (!alreadyPending) {
                    val tag = senderHandle.takeIf { it.isNotBlank() }?.let { "@$it" } ?: senderName
                    emitTopBanner("$tag suggested ${song.title}", isAccent = true)
                    _uiState.update {
                        it.copy(
                            pendingQueueSuggestions = (it.pendingQueueSuggestions + suggestion).takeLast(12),
                            statusMessage = "$tag suggested \"${song.title}\" — tap Play Next or Add Queue"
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
        if (_uiState.value.role == SyncRole.HOST) {
            lanServer?.broadcast(env)
        } else if (lanClientReady) {
            lanClientWs?.sendSealed(env)
        }
        relay?.send(SyncJson.encodeSealed(env, targetPin), mirrorReliable = mirrorReliable)
    }

    private fun sendOnlineJoinAndPingLoop(myName: String, pin: String) {
        pingJob?.cancel()
        pingJob = scope.launch {
            while (isActive && (onlineRelay != null || lanClientReady) && _uiState.value.role == SyncRole.GUEST) {
                val s = _uiState.value
                if (!s.isConnected) {
                    sendRoomEnvelope(
                        SyncEnvelope(
                            type = "JOIN",
                            senderId = localSenderId,
                            senderHandle = persisted.profile.handle,
                            name = myName,
                            pin = pin,
                            inviteToken = pendingJoinInviteToken,
                            senderTasteJson = currentTasteJson(),
                            clientSentMs = System.currentTimeMillis()
                        ),
                        pin = pin
                    )
                } else {
                    val nowSent = System.currentTimeMillis()
                    val edgePinged = !lanClientReady && (onlineRelay?.sendPingPacket(nowSent) == true)
                    if (!edgePinged) {
                        sendRoomEnvelope(
                            SyncEnvelope(
                                type = "PING",
                                senderId = localSenderId,
                                clientSentMs = nowSent
                            ),
                            pin = pin
                        )
                    }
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
            val (memberList, roomInfos, inRoomHandlesSnap, invitedSnap) = updateGuestMembers(
                env,
                fallbackHost = hostLabel,
                myName = myName
            )
            _uiState.update {
                it.copy(
                    isConnected = true,
                    isWaitingApproval = false,
                    hostName = hostLabel,
                    allowParticipantControl = env.allowParticipantControl,
                    allowGuestQueueSuggestions = env.allowGuestQueueSuggestions,
                    queueRequesters = env.queueRequesters,
                    roomCode = "PIN $pin",
                    members = memberList,
                    roomMembers = roomInfos,
                    inRoomHandles = inRoomHandlesSnap,
                    invitedFriendHandles = invitedSnap,
                    statusMessage = "Synced online with $hostLabel"
                )
            }
            tryDirectLanUpgradeFromHost(env.lanHosts, env.lanPort, myName, pin)
            emitTopBanner("Connected to $hostLabel's room", isAccent = true)
            if (env.queue.isEmpty() && playbackCoordinator.uiState.value.queue.isEmpty()) {
                sendRoomEnvelope(
                    SyncEnvelope(
                        type = "JOIN",
                        senderId = localSenderId,
                        senderHandle = persisted.profile.handle,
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
                val (memberList, roomInfos, inRoomHandlesSnap, invitedSnap) = updateGuestMembers(
                    env,
                    fallbackHost = hostLabel,
                    myName = myName
                )
                _uiState.update {
                    it.copy(
                        isConnected = true,
                        isWaitingApproval = false,
                        hostName = hostLabel,
                        allowParticipantControl = env.allowParticipantControl,
                        allowGuestQueueSuggestions = env.allowGuestQueueSuggestions,
                        queueRequesters = env.queueRequesters,
                        roomCode = "PIN $pin",
                        members = memberList,
                        roomMembers = roomInfos,
                        inRoomHandles = inRoomHandlesSnap,
                        invitedFriendHandles = invitedSnap,
                        statusMessage = "Synced online with $hostLabel"
                    )
                }
                emitTopBanner("Joined $hostLabel's room", isAccent = true)
                tryDirectLanUpgradeFromHost(env.lanHosts, env.lanPort, myName, pin)
                applyRemoteOnlineSynced(env, includeQueue = env.queue.isNotEmpty())
                startGuestControlObserverIfNeeded()
                syncLockStateToPlayer()
                triggerClockCalibrationBurst(pin)
            }
            "ROOM_SETTINGS" -> {
                if (!_uiState.value.isConnected) return
                lastHostSignalElapsedMs = SystemClock.elapsedRealtime()
                val prevAllow = _uiState.value.allowParticipantControl
                _uiState.update {
                    it.copy(
                        allowParticipantControl = env.allowParticipantControl,
                        allowGuestQueueSuggestions = env.allowGuestQueueSuggestions,
                        statusMessage = when {
                            env.allowParticipantControl != prevAllow && env.allowParticipantControl ->
                                "Host enabled shared music control"
                            env.allowParticipantControl != prevAllow ->
                                "Host switched to Host-only control"
                            env.allowGuestQueueSuggestions ->
                                "You can now suggest songs to the queue"
                            else -> "Guest queue suggestions turned off"
                        }
                    )
                }
                if (prevAllow != env.allowParticipantControl) {
                    emitTopBanner(
                        if (env.allowParticipantControl) {
                            "You can now control playback!"
                        } else {
                            "Host switched to Host-only control"
                        },
                        isAccent = env.allowParticipantControl
                    )
                }
                startGuestControlObserverIfNeeded()
                syncLockStateToPlayer()
            }
            "QUEUE_UPDATE" -> {
                if (!_uiState.value.isConnected) return
                lastHostSignalElapsedMs = SystemClock.elapsedRealtime()
                val guestUpdate = updateGuestMembersIfPresent(env)
                _uiState.update { curr ->
                    curr.copy(
                        allowParticipantControl = env.allowParticipantControl,
                        allowGuestQueueSuggestions = env.allowGuestQueueSuggestions,
                        queueRequesters = if (env.queueRequesters.isNotEmpty()) env.queueRequesters else curr.queueRequesters,
                        members = guestUpdate?.first ?: curr.members,
                        roomMembers = guestUpdate?.second ?: curr.roomMembers,
                        inRoomHandles = guestUpdate?.third ?: curr.inRoomHandles
                    )
                }
                tryDirectLanUpgradeFromHost(env.lanHosts, env.lanPort, myName, pin)
                syncLockStateToPlayer()
                applyRemoteOnlineSynced(env, includeQueue = true)
            }
            "SYNC_STATE" -> {
                if (!_uiState.value.isConnected) return
                lastHostSignalElapsedMs = SystemClock.elapsedRealtime()
                val guestUpdate = updateGuestMembersIfPresent(env)
                _uiState.update { curr ->
                    curr.copy(
                        allowParticipantControl = env.allowParticipantControl,
                        allowGuestQueueSuggestions = env.allowGuestQueueSuggestions,
                        queueRequesters = if (env.queueRequesters.isNotEmpty()) env.queueRequesters else curr.queueRequesters,
                        members = guestUpdate?.first ?: curr.members,
                        roomMembers = guestUpdate?.second ?: curr.roomMembers,
                        inRoomHandles = guestUpdate?.third ?: curr.inRoomHandles
                    )
                }
                tryDirectLanUpgradeFromHost(env.lanHosts, env.lanPort, myName, pin)
                syncLockStateToPlayer()
                applyRemoteOnlineSynced(env, includeQueue = false)
            }
            "MEMBERS" -> if (_uiState.value.isConnected) {
                lastHostSignalElapsedMs = SystemClock.elapsedRealtime()
                val (memberList, roomInfos, inRoomHandlesSnap, invitedSnap) = updateGuestMembers(
                    env,
                    fallbackHost = _uiState.value.hostName.ifBlank { "Host" },
                    myName = myName
                )
                _uiState.update {
                    it.copy(
                        members = memberList,
                        roomMembers = roomInfos,
                        inRoomHandles = inRoomHandlesSnap,
                        invitedFriendHandles = invitedSnap
                    )
                }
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
            "ROOM_NOTICE" -> if (_uiState.value.isConnected) {
                emitTopBanner(env.text, isAccent = false)
                appendFeed(env)
            }
            "REACTION", "CHAT" -> if (_uiState.value.isConnected) appendFeed(env)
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
                val actionId = "${localSenderId}_${mutation.seq}"
                pendingGuestActionId = actionId
                guestControlGraceUntilElapsedMs = SystemClock.elapsedRealtime() + 2_200L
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
                    isPlaying = livePlay,
                    actionId = actionId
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
        isPlaying: Boolean,
        actionId: String = ""
    ) {
        val state = _uiState.value
        if (state.role != SyncRole.GUEST || !state.isConnected || !state.allowParticipantControl) return
        sendRoomEnvelope(
            SyncEnvelope(
                type = "CLIENT_CONTROL",
                senderId = localSenderId,
                senderHandle = persisted.profile.handle,
                hostName = myDisplayLabel(),
                pin = state.pairingPin,
                roomCode = state.roomCode,
                queue = if (includeQueue) queue else emptyList(),
                activeTrack = activeTrack,
                currentIndex = index,
                positionMs = positionMs,
                isPlaying = isPlaying,
                actionId = actionId,
                serverNowMs = System.currentTimeMillis()
            )
        )
    }

    private fun applyRemoteOnlineSynced(env: SyncEnvelope, includeQueue: Boolean) {
        val pendingAct = pendingGuestActionId
        if (pendingAct != null) {
            if (env.ackActionId == pendingAct) {
                pendingGuestActionId = null
                guestControlGraceUntilElapsedMs = 0L
            } else if (SystemClock.elapsedRealtime() < guestControlGraceUntilElapsedMs) {
                return
            } else {
                pendingGuestActionId = null
            }
        }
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
                    currentPlaybackSpeed = currentSpeed,
                    audioOutputOffsetMs = partyAudioOffsetCacheMs.toLong()
                )
                val executeAtLocalElapsedMs = if (env.isPlaying && env.executeAtServerMs > 0L) {
                    val serverNowEst = System.currentTimeMillis() + estimatedClockOffsetMs
                    val waitMs = (env.executeAtServerMs - serverNowEst).coerceIn(0L, 900L)
                    if (waitMs > 25L) SystemClock.elapsedRealtime() + waitMs else 0L
                } else {
                    0L
                }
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
                    expectedTrackId = expectedTrack?.id,
                    executeAtLocalElapsedMs = executeAtLocalElapsedMs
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
        val now = System.currentTimeMillis()
        // Poll Cloudflare Edge inbox alongside legacy ntfy catchup so invites never miss regardless of relay
        pollCloudflareInbox(handle, now)
        val raw = runCatching {
            val req = Request.Builder().url("https://ntfy.sh/$topic/json?poll=1").build()
            okHttpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return
                resp.body?.string().orEmpty()
            }
        }.getOrNull() ?: return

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
        val d1Ok = postD1InboxMessage(targetHandle, signed.id, payload)
        val cfOk = postCloudflareInboxMessage(targetHandle, payload)
        val ntfyOk = postNtfyMessage(SocialHandleHelper.inboxNtfyTopic(targetHandle), payload)
        val mqttOk = publishOneShotMqtt(SocialHandleHelper.inboxMqttTopic(targetHandle), payload)
        return d1Ok || cfOk || ntfyOk || mqttOk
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

        val prevHandleForRename = if (env.type == "HANDLE_RENAME") {
            SocialHandleHelper.normalizeHandle(env.previousHandle.ifBlank { env.pin })
        } else {
            ""
        }
        val envId = env.id.ifBlank { "${env.type}_${fromHandle}_${env.sentAtMs}" }
        var shouldNotifyRequest: IncomingFriendRequest? = null
        var shouldNotifyAccept: Pair<String, String>? = null
        var shouldNotifyInvite: IncomingPartyInvite? = null
        var renameNoticeText: String? = null

        synchronized(stateLock) {
            if (envId in persisted.processedEnvelopeIds) return
            // Pin peer public key on first contact (TOFU) so attackers cannot spoof friend actions or renames
            val existingFriend = if (env.type == "HANDLE_RENAME") {
                persisted.friends.firstOrNull {
                    (prevHandleForRename.isNotBlank() && it.handle == prevHandleForRename) ||
                        (it.publicKeyB64.isNotBlank() && it.publicKeyB64 == env.senderPubKeyB64)
                }
            } else {
                persisted.friends.firstOrNull { it.handle == fromHandle }
            }
            val pinnedKey = existingFriend?.publicKeyB64.orEmpty()
            if (pinnedKey.isNotBlank() && pinnedKey != env.senderPubKeyB64) {
                Timber.w("Rejected inbox envelope from @$fromHandle due to key mismatch")
                return
            }
            val seen = (persisted.processedEnvelopeIds + envId).takeLast(200)
            persisted = persisted.copy(processedEnvelopeIds = seen)

            when (env.type) {
                "HANDLE_RENAME" -> {
                    if (existingFriend != null && pinnedKey.isNotBlank() && pinnedKey == env.senderPubKeyB64) {
                        val oldHandle = existingFriend.handle
                        val newDisplay = env.fromDisplayName.ifBlank { existingFriend.displayName }.ifBlank { fromHandle }
                        val updatedFriends = persisted.friends
                            .filterNot { it.handle == oldHandle || it.handle == fromHandle } +
                            existingFriend.copy(handle = fromHandle, displayName = newDisplay)
                        val updatedInvites = persisted.incomingInvites.map { inv ->
                            if (inv.hostHandle == oldHandle) inv.copy(hostHandle = fromHandle, hostDisplayName = newDisplay) else inv
                        }
                        val updatedReqs = persisted.incomingRequests.map { r ->
                            if (r.fromHandle == oldHandle) r.copy(fromHandle = fromHandle, fromDisplayName = newDisplay) else r
                        }
                        persisted = persisted.copy(
                            friends = updatedFriends.sortedByDescending { it.addedAtMs },
                            incomingInvites = updatedInvites,
                            incomingRequests = updatedReqs
                        )
                        if (oldHandle != fromHandle) {
                            renameNoticeText = "@$oldHandle changed username to @$fromHandle"
                        }
                    }
                }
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
                    val prevTaste = persisted.friends.firstOrNull { it.handle == fromHandle }?.tasteSignatureJson.orEmpty()
                    val updatedFriends = persisted.friends.filterNot { it.handle == fromHandle } + FriendRecord(
                        handle = fromHandle,
                        displayName = friendName,
                        status = FriendStatus.ACCEPTED,
                        addedAtMs = System.currentTimeMillis(),
                        publicKeyB64 = env.senderPubKeyB64,
                        tasteSignatureJson = env.tasteSignatureJson.ifBlank { prevTaste }
                    )
                    persisted = persisted.copy(
                        friends = updatedFriends.sortedByDescending { it.addedAtMs },
                        incomingRequests = persisted.incomingRequests.filterNot { it.fromHandle == fromHandle }
                    )
                    if (notifyUser) shouldNotifyAccept = fromHandle to friendName
                }
                "TASTE_SHARE" -> {
                    if (env.tasteSignatureJson.isNotBlank()) {
                        val updatedFriends = persisted.friends.map { f ->
                            if (f.handle == fromHandle && f.status == FriendStatus.ACCEPTED) {
                                f.copy(tasteSignatureJson = env.tasteSignatureJson)
                            } else {
                                f
                            }
                        }
                        persisted = persisted.copy(friends = updatedFriends)
                    }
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
                                    activeInviteAtMs = inv.receivedAtMs,
                                    tasteSignatureJson = env.tasteSignatureJson.ifBlank { f.tasteSignatureJson }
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

        publishSocialCollections(status = renameNoticeText)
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
        recomputeBlendPreviews()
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

    private data class SyncRoomSnapshot(
        val members: List<String>,
        val roomMembers: List<RoomMemberInfo>,
        val inRoomHandles: Set<String>,
        val admittedIds: List<String>,
        val invitedHandles: Set<String>
    )

    private data class GuestMemberSnapshot(
        val members: List<String>,
        val roomMembers: List<RoomMemberInfo>,
        val inRoomHandles: Set<String>,
        val invitedHandles: Set<String>
    )

    private fun updateGuestMembers(
        env: SyncEnvelope,
        fallbackHost: String,
        myName: String
    ): GuestMemberSnapshot {
        val (m, r, h, invited) = synchronized(roomStateLock) {
            if (env.memberTasteMap.isNotEmpty()) {
                env.memberTasteMap.forEach { (id, jsonStr) ->
                    TasteBlendEngine.decodeOrNull(jsonStr)?.let { sig ->
                        if (sig.topArtists.isNotEmpty()) roomMemberTasteMap[id] = sig
                    }
                }
            }
            myTasteSignature?.takeIf { it.topArtists.isNotEmpty() }?.let { sig ->
                roomMemberTasteMap[localSenderId] = sig.copy(ownerHandle = persisted.profile.handle)
            }
            val snapTuple = if (env.memberInfos.isNotEmpty()) {
                syncInRoomStateLocked(env.memberInfos)
            } else {
                onlineMembers.clear()
                onlineMembers.addAll(env.members.ifEmpty { listOf("$fallbackHost (Host)", myName) })
                roomMemberMap.clear()
                roomMemberMap["host"] = RoomMemberInfo(
                    senderId = env.senderId,
                    displayName = fallbackHost,
                    handle = SocialHandleHelper.normalizeHandle(env.senderHandle),
                    isHost = true
                )
                syncInRoomStateLocked()
            }
            snapTuple.let { (mm, rr, hh) -> GuestMemberSnapshot(mm, rr, hh, invitedHandlesMutable.toSet()) }
        }
        recomputeBlendPreviews()
        return GuestMemberSnapshot(m, r, h, invited)
    }

    private fun updateGuestMembersIfPresent(env: SyncEnvelope): Triple<List<String>, List<RoomMemberInfo>, Set<String>>? {
        if (env.memberInfos.isEmpty() && env.members.isEmpty()) return null
        val hostFallback = env.hostName.ifBlank { _uiState.value.hostName.ifBlank { "Host" } }
        val snap = updateGuestMembers(env, fallbackHost = hostFallback, myName = myDisplayLabel())
        return Triple(snap.members, snap.roomMembers, snap.inRoomHandles)
    }

    private fun lanServicePinTag(pin: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("songly:lan-pin:${pin.trim().uppercase()}".toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.take(8)
    }

    private fun startLanHostServer(hostTitle: String, cleanPin: String, myHandle: String) {
        runCatching { lanServer?.stop() }
        val server = LanRoomServer(
            hostName = hostTitle,
            roomCode = "PIN $cleanPin",
            pairingPin = cleanPin,
            hostHandle = myHandle,
            hostSenderId = localSenderId,
            hostStateProvider = {
                val p = playbackCoordinator.uiState.value
                SyncEnvelope(
                    type = "WELCOME",
                    senderId = localSenderId,
                    senderHandle = persisted.profile.handle,
                    roomCode = "PIN $cleanPin",
                    hostName = hostTitle,
                    pin = cleanPin,
                    members = _uiState.value.members,
                    memberInfos = _uiState.value.roomMembers,
                    admittedIds = synchronized(roomStateLock) { admittedGuestIds.toList() },
                    queue = SyncJson.fitQueueWindow(p.queue, p.currentIndex, maxTracks = 8).first,
                    activeTrack = p.currentTrack,
                    currentIndex = p.currentIndex.coerceAtLeast(0),
                    positionMs = p.positionMs,
                    isPlaying = p.isPlaying,
                    allowParticipantControl = _uiState.value.allowParticipantControl,
                    allowGuestQueueSuggestions = _uiState.value.allowGuestQueueSuggestions,
                    queueRequesters = synchronized(roomStateLock) { queueRequestersMutable.toMap() },
                    memberTasteMap = snapshotRoomTasteMap(),
                    lanPort = lanHostPort,
                    lanHosts = if (lanHostPort > 0) LanRoomServer.findAllLanIpv4Addresses() else emptyList(),
                    serverNowMs = System.currentTimeMillis(),
                    accepted = true
                )
            },
            onRemoteHandoff = {},
            onChatOrReaction = { env ->
                appendFeed(env)
                onlineRelay?.send(SyncJson.encodeSealed(env, cleanPin), mirrorReliable = true)
            },
            onMembersChanged = {},
            onClientControl = { env ->
                handleOnlineHostEnvelope(env, hostTitle, cleanPin)
            },
            onActiveLanPeersChanged = { count ->
                lanActivePeerCount = count
                _uiState.update { curr ->
                    curr.copy(
                        transportMode = if (count > 0) {
                            "Wi-Fi Direct"
                        } else {
                            onlineRelay?.currentTransportLabel().orEmpty().ifBlank { "Cloud Relay" }
                        }
                    )
                }
            }
        )
        lanServer = server
        val port = runCatching { server.start(preferredPort = 0) }.getOrDefault(0)
        lanHostPort = port
        if (port > 0) {
            lanDiscoveryManager.registerHost("SONGLY_${lanServicePinTag(cleanPin)}", port)
        }
    }

    private fun startLanGuestFastLane(myName: String, cleanPin: String) {
        val targetPrefix = "SONGLY_${lanServicePinTag(cleanPin)}"
        lanDiscoveryManager.startDiscovery()
        lanDiscoveryJob?.cancel()
        lanDiscoveryJob = scope.launch {
            lanDiscoveryManager.devices.collect { devices ->
                if (lanClientReady || lanClientWs != null || _uiState.value.role != SyncRole.GUEST) return@collect
                val match = devices.firstOrNull { it.serviceName.startsWith(targetPrefix) } ?: return@collect
                connectLanGuestSocket(match.hostAddress, match.port, myName, cleanPin)
            }
        }
    }

    private fun tryDirectLanUpgradeFromHost(
        hostLanIps: List<String>,
        hostLanPort: Int,
        myName: String,
        cleanPin: String
    ) {
        if (lanClientReady || lanClientWs != null || _uiState.value.role != SyncRole.GUEST) return
        if (hostLanPort !in 1..65_535) return

        val candidates = LinkedHashSet<String>()
        hostLanIps.filter { LanWebSocketClient.isPrivateLanIpv4(it) }.forEach { candidates.add(it) }
        LanWebSocketClient.localGatewayProbeIps(context).forEach { candidates.add(it) }

        val targetIp = candidates.firstOrNull { ip ->
            "${ip}:${hostLanPort}" !in lanAttemptedEndpoints
        } ?: return
        connectLanGuestSocket(targetIp, hostLanPort, myName, cleanPin)
    }

    private fun connectLanGuestSocket(hostIp: String, port: Int, myName: String, cleanPin: String) {
        if (lanClientReady || lanClientWs != null) return
        val key = "$hostIp:$port"
        if (!lanAttemptedEndpoints.add(key)) return

        val client = LanWebSocketClient(
            hostIp = hostIp,
            port = port,
            pin = cleanPin,
            scope = scope,
            onOpen = { sockClient ->
                sockClient.sendSealed(
                    SyncEnvelope(
                        type = "JOIN",
                        senderId = localSenderId,
                        senderHandle = persisted.profile.handle,
                        name = myName,
                        pin = cleanPin,
                        inviteToken = pendingJoinInviteToken,
                        senderTasteJson = currentTasteJson(),
                        clientSentMs = System.currentTimeMillis()
                    )
                )
            },
            onMessage = { raw ->
                val env = SyncJson.decodeSealedOrNull(raw, cleanPin)
                    ?: SyncJson.decodeOrNull(raw)
                    ?: return@LanWebSocketClient
                if (env.type == "WELCOME" && env.accepted) {
                    lanClientReady = true
                    _uiState.update { it.copy(transportMode = "Wi-Fi Direct") }
                    lanPingJob?.cancel()
                    lanPingJob = scope.launch {
                        while (isActive && lanClientReady && _uiState.value.role == SyncRole.GUEST) {
                            lanClientWs?.sendSealed(
                                SyncEnvelope(
                                    type = "PING",
                                    senderId = localSenderId,
                                    clientSentMs = System.currentTimeMillis()
                                )
                            )
                            delay(1_500L)
                        }
                    }
                }
                handleOnlineGuestEnvelope(env, myName, cleanPin)
            },
            onClosedOrFailed = {
                lanClientReady = false
                lanPingJob?.cancel()
                lanClientWs = null
                _uiState.update { curr ->
                    curr.copy(transportMode = onlineRelay?.currentTransportLabel().orEmpty())
                }
            }
        )
        lanClientWs = client
        client.connect()
    }

    private fun cloudflareHttpRelayBase(): String? {
        val raw = remoteConfigManager.config.value.syncRelayWssUrl.trim().trimEnd('/')
        return when {
            raw.startsWith("wss://") -> "https://" + raw.removePrefix("wss://")
            raw.startsWith("https://") -> raw
            else -> null
        }
    }

    private fun postD1InboxMessage(targetHandle: String, messageId: String, payload: String): Boolean {
        val base = handleApiBaseUrl()
        if (!base.startsWith("https://")) return false
        val jsonBody = JSONObject().apply {
            put("targetHandle", targetHandle)
            put("messageId", messageId.ifBlank { UUID.randomUUID().toString() })
            put("payloadJson", payload)
        }.toString()
        return runCatching {
            val req = Request.Builder()
                .url("$base/inbox")
                .header("Accept", "application/json")
                .header("User-Agent", "Songly-Android/${BuildConfig.VERSION_NAME}")
                .post(jsonBody.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            okHttpClient.newCall(req).execute().use { it.isSuccessful }
        }.getOrDefault(false)
    }

    private fun pollD1Inbox(handle: String, nowMs: Long) {
        val base = handleApiBaseUrl()
        if (!base.startsWith("https://")) return
        val enc = URLEncoder.encode(handle, "UTF-8")
        val bodyStr = runCatching {
            val req = Request.Builder()
                .url("$base/inbox?handle=$enc")
                .header("Accept", "application/json")
                .header("User-Agent", "Songly-Android/${BuildConfig.VERSION_NAME}")
                .get()
                .build()
            okHttpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                resp.body?.string()
            }
        }.getOrNull() ?: return

        val ackIds = ArrayList<String>()
        runCatching {
            val root = JSONObject(bodyStr)
            if (!root.optBoolean("ok", false)) return
            val arr = root.optJSONArray("messages") ?: return
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val id = item.optString("id", "")
                val msg = item.optString("payloadJson", "")
                if (id.isNotBlank()) ackIds += id
                val env = SocialJson.decodeInboxOrNull(msg) ?: continue
                val fresh = env.type != "PARTY_INVITE" || (nowMs - env.sentAtMs) <= 2 * 3_600_000L
                if (fresh) {
                    handleIncomingSocialPayload(msg, notifyUser = persisted.profile.notificationsEnabled)
                }
            }
        }
        if (ackIds.isNotEmpty()) {
            runCatching {
                val ackJson = JSONObject().apply {
                    put("action", "ack")
                    put("handle", handle)
                    put("ids", JSONArray(ackIds))
                }.toString()
                val req = Request.Builder()
                    .url("$base/inbox")
                    .post(ackJson.toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .build()
                okHttpClient.newCall(req).execute().close()
            }
        }
    }

    private fun postCloudflareInboxMessage(targetHandle: String, payload: String): Boolean {
        val base = cloudflareHttpRelayBase() ?: return false
        val topicHash = SocialHandleHelper.inboxNtfyTopic(targetHandle)
        return runCatching {
            val req = Request.Builder()
                .url("$base/inbox/$topicHash")
                .post(payload.toRequestBody("text/plain; charset=utf-8".toMediaType()))
                .build()
            okHttpClient.newCall(req).execute().use { it.isSuccessful }
        }.getOrDefault(false)
    }

    private fun pollCloudflareInbox(handle: String, nowMs: Long) {
        pollD1Inbox(handle, nowMs)
        val base = cloudflareHttpRelayBase() ?: return
        val topicHash = SocialHandleHelper.inboxNtfyTopic(handle)
        val raw = runCatching {
            val req = Request.Builder().url("$base/inbox/$topicHash").get().build()
            okHttpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                resp.body?.string()
            }
        }.getOrNull() ?: return
        raw.lineSequence()
            .filter { it.isNotBlank() }
            .forEach { msg ->
                val env = SocialJson.decodeInboxOrNull(msg) ?: return@forEach
                val fresh = env.type != "PARTY_INVITE" || (nowMs - env.sentAtMs) <= 2 * 3_600_000L
                if (fresh) {
                    handleIncomingSocialPayload(msg, notifyUser = persisted.profile.notificationsEnabled)
                }
            }
    }

    companion object {
        private const val EMQX_WSS_URL = "wss://broker.emqx.io:8084/mqtt"
        private const val HOST_TIMEOUT_MS = 14_000L
    }
}
