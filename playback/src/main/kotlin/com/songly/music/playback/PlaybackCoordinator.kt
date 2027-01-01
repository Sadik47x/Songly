package com.songly.music.playback

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.songly.music.core.database.SonglySettings
import com.songly.music.core.database.UserPreferencesRepository
import com.songly.music.core.database.dao.StatsDao
import com.songly.music.core.database.dao.TrackDao
import com.songly.music.core.database.entity.toEntity
import com.songly.music.core.model.AudioSourceType
import com.songly.music.core.model.CrossmixMode
import com.songly.music.core.model.PlaybackUiState
import com.songly.music.core.model.RepeatMode
import com.songly.music.core.model.Track
import com.songly.music.source.api.SourceRegistry
import com.songly.music.source.extra.TrackMatcher
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber

/**
 * Single clean gateway between Jetpack Compose UI and [SonglyMediaService].
 */
@Singleton
class PlaybackCoordinator @Inject constructor(
    @ApplicationContext private val context: Context,
    private val queueManager: QueueManager,
    private val trackDao: TrackDao,
    private val statsDao: StatsDao,
    private val resolver: UniversalPlaybackResolver,
    private val downloadCoordinator: DownloadCoordinator,
    private val sourceRegistry: SourceRegistry,
    private val dspController: DspController,
    private val prefs: UserPreferencesRepository
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _uiState = MutableStateFlow(PlaybackUiState())
    val uiState: StateFlow<PlaybackUiState> = _uiState.asStateFlow()
    val autoCutMixConfig: StateFlow<AutoCutMixConfig> = dspController.autoCutMixConfig
    val crossmixTelemetry: StateFlow<CrossmixTelemetry> = dspController.crossmixTelemetry

    private var controller: MediaController? = null
    private var connectJob: Job? = null
    private var positionTickerJob: Job? = null
    private var sleepTimerJob: Job? = null
    private var radioFetchJob: Job? = null
    private var preResolveJob: Job? = null
    private var scheduledBeatPlayJob: Job? = null
    private var pendingPlaybackAction: (() -> Unit)? = null
    private var isUiVisible: Boolean = true
    private var isHighPrecisionTicker: Boolean = false
    private var queueGeneration: Long = 0L
    private var lastRadioAttemptSeedKey: String? = null
    private var lastRadioAttemptAtMs: Long = 0L
    private var lastPreResolvedTrackId: String? = null
    private var lastRecoveryKey: String? = null
    private var lastRecoveryAtMs: Long = 0L

    private data class RemoteSyncAnchor(
        val generation: Long,
        val targetIndex: Int,
        val anchorPosMs: Long,
        val anchoredAtElapsedMs: Long
    )

    data class UserPlaybackMutation(
        val seq: Long = 0L,
        val queueChanged: Boolean = false
    )

    private val _userMutation = MutableStateFlow(UserPlaybackMutation())
    val userMutation: StateFlow<UserPlaybackMutation> = _userMutation.asStateFlow()

    @Volatile
    private var isGuestControlLocked: Boolean = false

    @Volatile
    private var pendingRemoteAnchor: RemoteSyncAnchor? = null
    private var lastRemoteSeekAtElapsedMs: Long = 0L

    fun setGuestControlLocked(locked: Boolean) {
        isGuestControlLocked = locked
    }

    private fun recordUserMutation(queueChanged: Boolean) {
        _userMutation.update { prev ->
            UserPlaybackMutation(seq = prev.seq + 1L, queueChanged = queueChanged)
        }
    }

    private fun basePlaybackParameters(): PlaybackParameters {
        val slowed = dspController.state.value.slowedReverbEnabled
        return if (slowed) PlaybackParameters(0.85f, 0.86f) else PlaybackParameters(1.0f, 1.0f)
    }

    @Volatile
    var onTaskRemovedListener: (() -> Unit)? = null

    init {
        SonglyMediaService.onTaskRemovedShutdownCallback = {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                stopAllPlaybackOnTaskRemoved(fromService = true)
            } else {
                scope.launch { stopAllPlaybackOnTaskRemoved(fromService = true) }
            }
        }
        connectController()
        observeAudioBadges()
        observeCrossmixTelemetry()
        scope.launch {
            dspController.state
                .map { it.slowedReverbEnabled }
                .distinctUntilChanged()
                .collect {
                    val params = basePlaybackParameters()
                    controller?.takeIf { it.isConnected }?.let { mc ->
                        if (mc.playbackParameters != params) {
                            mc.playbackParameters = params
                        }
                    }
                }
        }
    }

    fun stopAllPlaybackOnTaskRemoved(fromService: Boolean = false) {
        runCatching { onTaskRemovedListener?.invoke() }
        connectJob?.cancel()
        connectJob = null
        positionTickerJob?.cancel()
        positionTickerJob = null
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        radioFetchJob?.cancel()
        radioFetchJob = null
        preResolveJob?.cancel()
        preResolveJob = null
        scheduledBeatPlayJob?.cancel()
        scheduledBeatPlayJob = null
        pendingPlaybackAction = null

        val mc = controller
        controller = null
        runCatching {
            mc?.removeListener(playerListener)
            mc?.playWhenReady = false
            mc?.stop()
            mc?.clearMediaItems()
            mc?.release()
        }
        _uiState.update { it.copy(isPlaying = false, isBuffering = false) }
        if (!fromService) {
            runCatching {
                context.stopService(Intent(context, SonglyMediaService::class.java))
            }
        }
    }

    private fun observeCrossmixTelemetry() {
        scope.launch {
            dspController.crossmixTelemetry.collect { telemetry ->
                _uiState.update {
                    it.copy(
                        isCrossfading = telemetry.isCrossfading,
                        crossfadeProgress = telemetry.crossfadeProgress,
                        isStandbyArmed = telemetry.isStandbyArmed,
                        activeDeckLabel = telemetry.activeDeckLabel
                    )
                }
            }
        }
    }

    private fun observeAudioBadges() {
        scope.launch {
            resolver.badgesByTrackId.collect { map ->
                val activeId = _uiState.value.currentTrack?.id ?: return@collect
                map[activeId]?.let { badge ->
                    _uiState.update { it.copy(activeAudioBadge = badge) }
                }
            }
        }
    }

    fun setUiVisible(visible: Boolean) {
        if (isUiVisible == visible) return
        isUiVisible = visible
        if (visible) {
            ensureConnected()
            controller?.let { syncFromPlayer(it) }
            updateTickerState()
        } else {
            positionTickerJob?.cancel()
            positionTickerJob = null
        }
    }

    fun setHighPrecisionTicker(enabled: Boolean) {
        if (isHighPrecisionTicker == enabled) return
        isHighPrecisionTicker = enabled
        updateTickerState()
    }

    fun ensureConnected() {
        val current = controller
        if (current != null && current.isConnected) return
        if (connectJob?.isActive == true) return
        connectController()
    }

    private fun connectController() {
        connectJob?.cancel()
        connectJob = scope.launch {
            runCatching {
                val token = SessionToken(
                    context,
                    ComponentName(context, SonglyMediaService::class.java)
                )
                MediaController.Builder(context, token)
                    .setListener(object : MediaController.Listener {
                        override fun onDisconnected(controller: MediaController) {
                            if (this@PlaybackCoordinator.controller === controller) {
                                this@PlaybackCoordinator.controller = null
                                positionTickerJob?.cancel()
                                positionTickerJob = null
                                _uiState.update { it.copy(isPlaying = false, isBuffering = false) }
                            }
                        }
                    })
                    .buildAsync()
                    .await()
            }.onSuccess { mediaController ->
                controller = mediaController
                mediaController.addListener(playerListener)
                applyRepeatModeToController(mediaController, queueManager.state.value.repeatMode)
                syncFromPlayer(mediaController)
                updateTickerState()
                pendingPlaybackAction?.invoke()
                pendingPlaybackAction = null
            }.onFailure {
                Timber.e(it, "Failed connecting MediaController")
            }
        }
    }

    fun playQueue(tracks: List<Track>, startIndex: Int = 0) {
        if (isGuestControlLocked) return
        dspController.setAutoCutMixConfig(AutoCutMixConfig(enabled = false))
        startQueueInternal(tracks, startIndex, markRadioActive = false, notifyUserMutation = true)
    }

    /**
     * Plays [tracks] in Smart DJ Auto-Cut mode: jumps past slow intros to each song's hook
     * and smoothly Bass-Swap mixes between dual ExoPlayer decks every [sliceSeconds].
     */
    fun playAutoCutMix(
        tracks: List<Track>,
        sliceSeconds: Int = 45,
        startIndex: Int = 0,
        mixMode: CrossmixMode = CrossmixMode.DJ_PRO_MIX
    ) {
        if (isGuestControlLocked || tracks.isEmpty()) return
        val sliceMs = sliceSeconds.coerceIn(20, 120) * 1_000L
        dspController.setAutoCutMixConfig(
            AutoCutMixConfig(
                enabled = true,
                sliceDurationMs = sliceMs,
                crossfadeMs = 5_000L,
                crossmixMode = mixMode
            )
        )
        val firstDuration = tracks.getOrNull(startIndex)?.durationMs ?: 0L
        val firstEntryMs = AutoCutMixMath.computeHookEntryMs(firstDuration, sliceMs)
        startQueueInternal(
            tracks = tracks,
            startIndex = startIndex,
            markRadioActive = false,
            startPositionMs = firstEntryMs,
            notifyUserMutation = true
        )
    }

    /**
     * Plays [seed] immediately and seeds an infinite similar-genre radio mix from it
     * instead of queuing unrelated search/feed items.
     */
    fun playRadio(seed: Track) {
        if (isGuestControlLocked) return
        dspController.setAutoCutMixConfig(AutoCutMixConfig(enabled = false))
        val cleanSeed = RadioTrackFilter.cleanTrackMetadata(seed)
        startQueueInternal(
            tracks = listOf(cleanSeed),
            startIndex = 0,
            markRadioActive = true,
            notifyUserMutation = true
        )
        maybeExtendInfiniteRadio(listOf(cleanSeed), 0)
    }

    fun playSingle(track: Track) = playQueue(listOf(track), 0)

    private fun startQueueInternal(
        tracks: List<Track>,
        startIndex: Int,
        markRadioActive: Boolean,
        startPositionMs: Long = 0L,
        notifyUserMutation: Boolean = false
    ) {
        if (tracks.isEmpty()) return
        scheduledBeatPlayJob?.cancel()
        scheduledBeatPlayJob = null
        queueGeneration += 1L
        radioFetchJob?.cancel()
        radioFetchJob = null
        lastRadioAttemptSeedKey = null
        lastRadioAttemptAtMs = 0L

        queueManager.setQueue(tracks, startIndex)
        val qState = queueManager.state.value
        val activeTrack = qState.tracks.getOrNull(qState.currentIndex)
        _uiState.update {
            it.copy(
                currentTrack = activeTrack,
                queue = qState.tracks,
                currentIndex = qState.currentIndex,
                positionMs = startPositionMs,
                durationMs = activeTrack?.durationMs ?: 0L,
                isPlaying = true,
                isBuffering = true,
                isRadioActive = markRadioActive,
                isRadioExtending = false
            )
        }
        scope.launch(Dispatchers.IO) {
            runCatching { trackDao.upsertAll(tracks.map { it.toEntity() }) }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            applyQueueToController(
                tracks = qState.tracks,
                startIndex = qState.currentIndex,
                playImmediately = true,
                startPositionMs = startPositionMs
            )
            if (notifyUserMutation) {
                recordUserMutation(queueChanged = true)
            }
        } else {
            scope.launch {
                applyQueueToController(
                    tracks = qState.tracks,
                    startIndex = qState.currentIndex,
                    playImmediately = true,
                    startPositionMs = startPositionMs
                )
                if (notifyUserMutation) {
                    recordUserMutation(queueChanged = true)
                }
            }
        }
    }

    fun playNext(track: Track) {
        if (isGuestControlLocked) return
        val wasEmpty = queueManager.state.value.tracks.isEmpty()
        queueManager.enqueueNext(track)
        if (wasEmpty) {
            playQueue(listOf(track), 0)
            return
        }
        scope.launch(Dispatchers.IO) {
            runCatching { trackDao.upsert(track.toEntity()) }
        }
        val mc = controller ?: return
        val insertIdx = (mc.currentMediaItemIndex + 1).coerceIn(0, mc.mediaItemCount)
        mc.addMediaItem(insertIdx, MediaItemMapper.toMediaItem(track))
        syncQueueSnapshot()
        recordUserMutation(queueChanged = true)
    }

    fun enqueueToEnd(track: Track) {
        if (isGuestControlLocked) return
        val wasEmpty = queueManager.state.value.tracks.isEmpty()
        if (wasEmpty) {
            playQueue(listOf(track), 0)
            return
        }
        val added = queueManager.appendTracks(listOf(track))
        if (added.isEmpty()) return
        scope.launch(Dispatchers.IO) {
            runCatching { trackDao.upsert(track.toEntity()) }
        }
        val mc = controller ?: return
        mc.addMediaItem(MediaItemMapper.toMediaItem(track))
        syncQueueSnapshot()
        recordUserMutation(queueChanged = true)
    }

    fun togglePlayPause() {
        if (isGuestControlLocked) return
        scheduledBeatPlayJob?.cancel()
        scheduledBeatPlayJob = null
        val mc = controller
        if (mc == null || !mc.isConnected) {
            ensureConnected()
            pendingPlaybackAction = { togglePlayPause() }
            return
        }
        if (mc.isPlaying || mc.playWhenReady) {
            mc.playWhenReady = false
            mc.pause()
        } else {
            if (mc.playbackState == Player.STATE_IDLE && mc.mediaItemCount > 0) {
                mc.prepare()
            }
            mc.play()
        }
        recordUserMutation(queueChanged = false)
    }

    fun pause() {
        pendingRemoteAnchor = null
        scheduledBeatPlayJob?.cancel()
        scheduledBeatPlayJob = null
        controller?.let { mc ->
            mc.playbackParameters = basePlaybackParameters()
            mc.volume = 1f
            mc.pause()
        }
    }

    fun setSleepTimerMinutes(minutes: Int) {
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        controller?.volume = 1f
        if (minutes <= 0) {
            _uiState.update { it.copy(sleepTimerRemainingMs = 0L, sleepAfterCurrentTrack = false) }
            return
        }
        val durationMs = minutes.coerceAtMost(240) * 60_000L
        val endRealtimeMs = SystemClock.elapsedRealtime() + durationMs
        _uiState.update { it.copy(sleepTimerRemainingMs = durationMs, sleepAfterCurrentTrack = false) }
        sleepTimerJob = scope.launch {
            while (isActive) {
                val remaining = (endRealtimeMs - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
                _uiState.update { it.copy(sleepTimerRemainingMs = remaining) }
                if (remaining == 0L) {
                    controller?.let { mc ->
                        mc.pause()
                        mc.volume = 1f
                    }
                    break
                }
                if (remaining <= 3_000L) {
                    val fadeVol = (remaining / 3_000f).coerceIn(0.05f, 1f)
                    controller?.volume = fadeVol
                }
                delay(1_000L)
            }
            sleepTimerJob = null
        }
    }

    fun setSleepAfterCurrentTrack(enabled: Boolean) {
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        controller?.volume = 1f
        _uiState.update { it.copy(sleepTimerRemainingMs = 0L, sleepAfterCurrentTrack = enabled) }
    }

    fun cancelSleepTimer() {
        setSleepTimerMinutes(0)
    }

    /**
     * Reads exact live player position directly on Main thread (accurate even when UI is backgrounded).
     */
    suspend fun livePositionSnapshot(): Triple<Int, Long, Boolean> =
        withContext(Dispatchers.Main.immediate) {
            val mc = controller
            if (mc != null && mc.isConnected) {
                Triple(
                    mc.currentMediaItemIndex.coerceAtLeast(0),
                    mc.currentPosition.coerceAtLeast(0L),
                    mc.isPlaying
                )
            } else {
                val snap = _uiState.value
                Triple(snap.currentIndex.coerceAtLeast(0), snap.positionMs.coerceAtLeast(0L), snap.isPlaying)
            }
        }

    suspend fun liveControlSnapshot(): Triple<Int, Long, Boolean> =
        withContext(Dispatchers.Main.immediate) {
            val mc = controller
            if (mc != null && mc.isConnected) {
                Triple(
                    mc.currentMediaItemIndex.coerceAtLeast(0),
                    mc.currentPosition.coerceAtLeast(0L),
                    mc.playWhenReady
                )
            } else {
                val snap = _uiState.value
                Triple(snap.currentIndex.coerceAtLeast(0), snap.positionMs.coerceAtLeast(0L), snap.isPlaying)
            }
        }

    fun currentLivePositionMs(): Long =
        controller?.takeIf { it.isConnected }?.currentPosition?.coerceAtLeast(0L) ?: _uiState.value.positionMs

    fun currentPlaybackSpeed(): Float =
        controller?.takeIf { it.isConnected }?.playbackParameters?.speed ?: 1.0f

    fun dismissMiniPlayer() {
        if (isGuestControlLocked) return
        dspController.setAutoCutMixConfig(AutoCutMixConfig(enabled = false))
        radioFetchJob?.cancel()
        radioFetchJob = null
        queueManager.setQueue(emptyList(), 0)
        val mc = controller
        runCatching {
            mc?.playWhenReady = false
            mc?.stop()
            mc?.clearMediaItems()
        }
        positionTickerJob?.cancel()
        positionTickerJob = null
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        mc?.volume = 1f
        _uiState.update {
            it.copy(
                currentTrack = null,
                queue = emptyList(),
                currentIndex = -1,
                isPlaying = false,
                isBuffering = false,
                positionMs = 0L,
                durationMs = 0L,
                sleepTimerRemainingMs = 0L,
                sleepAfterCurrentTrack = false,
                errorMessage = null
            )
        }
    }

    /**
     * Applies playback state received from a Listen Together host or LAN Handoff sender
     * without needlessly reloading when the same queue is already active.
     * Uses buffering-delay compensation on track load and elastic micro-speed lock for low drift.
     */
    fun applyRemoteSyncState(
        queue: List<Track>?,
        index: Int,
        positionMs: Long,
        shouldPlay: Boolean,
        speedHint: Float = 1.0f,
        allowHardSeek: Boolean = true,
        expectedTrackId: String? = null,
        executeAtLocalElapsedMs: Long = 0L
    ) {
        scheduledBeatPlayJob?.cancel()
        scheduledBeatPlayJob = null
        val waitBeatMs = if (shouldPlay && executeAtLocalElapsedMs > SystemClock.elapsedRealtime() + 20L) {
            (executeAtLocalElapsedMs - SystemClock.elapsedRealtime()).coerceIn(1L, 900L)
        } else {
            0L
        }
        val currentQueue = queueManager.state.value.tracks
        val incomingQueue = queue?.takeIf { it.isNotEmpty() }
        val resolvedStartIdx = if (incomingQueue != null && expectedTrackId != null) {
            incomingQueue.indexOfFirst { it.id == expectedTrackId }.takeIf { it >= 0 }
                ?: index.coerceIn(0, incomingQueue.lastIndex)
        } else {
            index
        }
        if (incomingQueue != null && incomingQueue.map { it.id } != currentQueue.map { it.id }) {
            queueGeneration += 1L
            val targetGen = queueGeneration
            val targetPos = positionMs.coerceAtLeast(0L)
            pendingRemoteAnchor = if (shouldPlay && waitBeatMs == 0L) {
                RemoteSyncAnchor(
                    generation = targetGen,
                    targetIndex = resolvedStartIdx.coerceIn(0, incomingQueue.lastIndex),
                    anchorPosMs = targetPos,
                    anchoredAtElapsedMs = SystemClock.elapsedRealtime()
                )
            } else {
                null
            }
            radioFetchJob?.cancel()
            queueManager.setQueue(incomingQueue, resolvedStartIdx)
            scope.launch {
                withContext(Dispatchers.IO) {
                    runCatching { trackDao.upsertAll(incomingQueue.map { it.toEntity() }) }
                }
                val qState = queueManager.state.value
                applyQueueToController(
                    tracks = qState.tracks,
                    startIndex = qState.currentIndex,
                    playImmediately = shouldPlay && waitBeatMs == 0L,
                    startPositionMs = targetPos,
                    preserveRemoteAnchor = true
                )
                if (waitBeatMs > 0L) {
                    scheduledBeatPlayJob = scope.launch {
                        delay(waitBeatMs)
                        val player = controller ?: return@launch
                        if (player.playbackState == Player.STATE_IDLE) player.prepare()
                        player.playWhenReady = true
                        player.play()
                    }
                }
            }
            return
        }

        val mc = controller ?: return
        var targetIdx = index.coerceIn(0, (mc.mediaItemCount - 1).coerceAtLeast(0))
        if (expectedTrackId != null && currentQueue.isNotEmpty()) {
            if (currentQueue.getOrNull(targetIdx)?.id != expectedTrackId) {
                val foundIdx = currentQueue.indexOfFirst { it.id == expectedTrackId }
                if (foundIdx >= 0 && foundIdx < mc.mediaItemCount) {
                    targetIdx = foundIdx
                }
            }
        }
        val targetPos = positionMs.coerceAtLeast(0L)
        if (mc.mediaItemCount > 0) {
            if (targetIdx != mc.currentMediaItemIndex) {
                pendingRemoteAnchor = if (shouldPlay && waitBeatMs == 0L) {
                    RemoteSyncAnchor(
                        generation = queueGeneration,
                        targetIndex = targetIdx,
                        anchorPosMs = targetPos,
                        anchoredAtElapsedMs = SystemClock.elapsedRealtime()
                    )
                } else {
                    null
                }
                lastRemoteSeekAtElapsedMs = SystemClock.elapsedRealtime()
                mc.playbackParameters = basePlaybackParameters()
                mc.seekTo(targetIdx, targetPos)
            } else if (!shouldPlay) {
                // Stop buffering/playing cleanly when Host pauses or plays audio outside Songly.
                pendingRemoteAnchor = null
                val baseParams = basePlaybackParameters()
                if (mc.playbackParameters != baseParams) {
                    mc.playbackParameters = baseParams
                }
            } else if (mc.playbackState != Player.STATE_READY) {
                if (pendingRemoteAnchor == null && waitBeatMs == 0L) {
                    pendingRemoteAnchor = RemoteSyncAnchor(
                        generation = queueGeneration,
                        targetIndex = targetIdx,
                        anchorPosMs = targetPos,
                        anchoredAtElapsedMs = SystemClock.elapsedRealtime()
                    )
                }
            } else {
                val nowElapsed = SystemClock.elapsedRealtime()
                val livePos = mc.currentPosition.coerceAtLeast(0L)
                val drift = kotlin.math.abs(livePos - targetPos)
                val elapsedSinceSeek = nowElapsed - lastRemoteSeekAtElapsedMs
                val seekCooldownElapsed = elapsedSinceSeek >= REMOTE_SEEK_COOLDOWN_MS
                val baseParams = basePlaybackParameters()
                val shouldExecuteHardSeek = (drift > REMOTE_HARD_SEEK_THRESHOLD_MS && seekCooldownElapsed && allowHardSeek) ||
                    (drift > 2_200L && seekCooldownElapsed) ||
                    (allowHardSeek && drift > 3_500L && elapsedSinceSeek >= 700L)
                if (shouldExecuteHardSeek) {
                    lastRemoteSeekAtElapsedMs = nowElapsed
                    if (mc.playbackParameters != baseParams) {
                        mc.playbackParameters = baseParams
                    }
                    mc.seekTo(targetPos)
                } else if (seekCooldownElapsed) {
                    val targetSpeed = (baseParams.speed * speedHint.coerceIn(0.95f, 1.05f)).coerceIn(0.75f, 1.15f)
                    if (kotlin.math.abs(mc.playbackParameters.speed - targetSpeed) >= 0.005f ||
                        kotlin.math.abs(mc.playbackParameters.pitch - baseParams.pitch) >= 0.005f
                    ) {
                        mc.playbackParameters = PlaybackParameters(targetSpeed, baseParams.pitch)
                    }
                }
            }
            if (shouldPlay && waitBeatMs > 0L) {
                mc.playWhenReady = false
                if (mc.playbackState == Player.STATE_IDLE) mc.prepare()
                scheduledBeatPlayJob = scope.launch {
                    delay(waitBeatMs)
                    val player = controller ?: return@launch
                    if (player.playbackState == Player.STATE_IDLE) player.prepare()
                    player.playWhenReady = true
                    player.play()
                }
            } else if (shouldPlay && (!mc.isPlaying || !mc.playWhenReady)) {
                if (mc.playbackState == Player.STATE_IDLE) mc.prepare()
                mc.playWhenReady = true
                mc.play()
            } else if (!shouldPlay && (mc.isPlaying || mc.playWhenReady)) {
                pendingRemoteAnchor = null
                val baseParams = basePlaybackParameters()
                if (mc.playbackParameters != baseParams) {
                    mc.playbackParameters = baseParams
                }
                mc.playWhenReady = false
                mc.pause()
            }
        }
    }

    fun seekTo(positionMs: Long) {
        if (isGuestControlLocked) return
        val clean = positionMs.coerceAtLeast(0L)
        controller?.seekTo(clean)
        _uiState.update { it.copy(positionMs = clean) }
        recordUserMutation(queueChanged = false)
    }

    fun skipNext() {
        if (isGuestControlLocked) return
        val mc = controller ?: return
        if (mc.hasNextMediaItem()) {
            mc.seekToNextMediaItem()
            recordUserMutation(queueChanged = false)
        }
    }

    fun skipPrevious() {
        if (isGuestControlLocked) return
        val mc = controller ?: return
        if (mc.currentPosition > 4_000L || !mc.hasPreviousMediaItem()) {
            mc.seekTo(0L)
        } else {
            mc.seekToPreviousMediaItem()
        }
        recordUserMutation(queueChanged = false)
    }

    fun selectQueueIndex(index: Int) {
        if (isGuestControlLocked) return
        val mc = controller ?: return
        if (index in 0 until mc.mediaItemCount) {
            mc.seekTo(index, 0L)
            mc.play()
            recordUserMutation(queueChanged = false)
        }
    }

    fun removeFromQueue(index: Int) {
        if (isGuestControlLocked) return
        queueManager.removeAt(index)
        val mc = controller ?: return
        if (index in 0 until mc.mediaItemCount) {
            mc.removeMediaItem(index)
        }
        syncQueueSnapshot()
        recordUserMutation(queueChanged = true)
    }

    fun moveQueueItem(fromIndex: Int, toIndex: Int) {
        if (isGuestControlLocked) return
        val size = queueManager.state.value.tracks.size
        if (fromIndex !in 0 until size || toIndex !in 0 until size || fromIndex == toIndex) return
        queueManager.moveItem(fromIndex, toIndex)
        val mc = controller ?: return
        if (fromIndex in 0 until mc.mediaItemCount && toIndex in 0 until mc.mediaItemCount) {
            mc.moveMediaItem(fromIndex, toIndex)
        }
        syncQueueSnapshot()
        recordUserMutation(queueChanged = true)
    }

    fun toggleShuffle() {
        if (isGuestControlLocked) return
        val enabled = queueManager.toggleShuffle()
        val qState = queueManager.state.value
        val activeTrack = qState.currentTrack
        val mc = controller
        val currentMcIdx = mc?.currentMediaItemIndex ?: -1
        val currentMediaId = if (mc != null && mc.isConnected && currentMcIdx in 0 until mc.mediaItemCount) {
            mc.getMediaItemAt(currentMcIdx).mediaId
        } else {
            null
        }
        if (mc != null && mc.isConnected && activeTrack != null && currentMediaId == activeTrack.id) {
            // In-place queue reorder around the currently playing item so audio never restarts/stutters.
            if (mc.mediaItemCount > currentMcIdx + 1) {
                mc.removeMediaItems(currentMcIdx + 1, mc.mediaItemCount)
            }
            if (currentMcIdx > 0) {
                mc.removeMediaItems(0, currentMcIdx)
            }
            if (qState.currentIndex > 0) {
                mc.addMediaItems(0, qState.tracks.subList(0, qState.currentIndex).map(MediaItemMapper::toMediaItem))
            }
            if (qState.currentIndex < qState.tracks.lastIndex) {
                mc.addMediaItems(
                    mc.mediaItemCount,
                    qState.tracks.subList(qState.currentIndex + 1, qState.tracks.size).map(MediaItemMapper::toMediaItem)
                )
            }
            syncQueueSnapshot()
        } else {
            val currentPos = mc?.currentPosition ?: 0L
            val wasPlaying = mc?.isPlaying ?: false
            applyQueueToController(qState.tracks, qState.currentIndex, wasPlaying, currentPos)
        }
        _uiState.update { it.copy(shuffleEnabled = enabled) }
        recordUserMutation(queueChanged = true)
    }

    fun cycleRepeat() {
        if (isGuestControlLocked) return
        val mode = queueManager.cycleRepeat()
        controller?.let { mc -> applyRepeatModeToController(mc, mode) }
        _uiState.update { it.copy(repeatMode = mode) }
        if (mode == RepeatMode.OFF) {
            controller?.let { mc ->
                maybeExtendInfiniteRadio(queueManager.state.value.tracks, mc.currentMediaItemIndex)
            }
        }
    }

    private fun applyRepeatModeToController(mc: Player, mode: RepeatMode) {
        val target = when (mode) {
            RepeatMode.OFF -> Player.REPEAT_MODE_OFF
            RepeatMode.ALL -> Player.REPEAT_MODE_ALL
            RepeatMode.ONE -> Player.REPEAT_MODE_ONE
        }
        if (mc.repeatMode != target) {
            mc.repeatMode = target
        }
    }

    fun updateCurrentTrackLiked(liked: Boolean) {
        val curr = _uiState.value.currentTrack ?: return
        val updated = curr.copy(isLiked = liked)
        scope.launch(Dispatchers.IO) {
            runCatching { trackDao.setLiked(curr.id, liked) }
            if (liked) {
                val settings = runCatching { prefs.settings.first() }.getOrDefault(SonglySettings())
                if (settings.autoDownloadLiked) {
                    downloadCoordinator.enqueueDownload(updated, isAutoDownload = true)
                }
            }
        }
        _uiState.update { state ->
            state.copy(
                currentTrack = updated,
                queue = state.queue.map { if (it.id == curr.id) updated else it }
            )
        }
    }

    private fun applyQueueToController(
        tracks: List<Track>,
        startIndex: Int,
        playImmediately: Boolean,
        startPositionMs: Long = 0L,
        preserveRemoteAnchor: Boolean = false
    ) {
        if (!preserveRemoteAnchor) {
            pendingRemoteAnchor = null
        }
        val mc = controller
        if (mc == null || !mc.isConnected) {
            ensureConnected()
            pendingPlaybackAction = {
                val latest = queueManager.state.value
                if (latest.tracks.isNotEmpty()) {
                    applyQueueToController(
                        latest.tracks,
                        latest.currentIndex,
                        playImmediately,
                        startPositionMs,
                        preserveRemoteAnchor
                    )
                }
            }
            return
        }
        mc.playbackParameters = basePlaybackParameters()
        applyRepeatModeToController(mc, queueManager.state.value.repeatMode)
        val items = tracks.map(MediaItemMapper::toMediaItem)
        mc.setMediaItems(items, startIndex.coerceAtLeast(0), startPositionMs)
        mc.prepare()
        mc.playWhenReady = playImmediately
        syncFromPlayer(mc)
    }

    private fun updateTickerState() {
        val mc = controller
        if (!isUiVisible || mc == null || !mc.isConnected || !mc.isPlaying) {
            positionTickerJob?.cancel()
            positionTickerJob = null
            return
        }
        if (positionTickerJob?.isActive == true) return
        positionTickerJob = scope.launch {
            while (isActive && isUiVisible) {
                val player = controller
                if (player == null || !player.isConnected || !player.isPlaying) {
                    break
                }
                _uiState.update {
                    it.copy(
                        positionMs = player.currentPosition.coerceAtLeast(0L),
                        durationMs = player.duration.takeIf { d -> d > 0L } ?: it.durationMs
                    )
                }
                delay(if (isHighPrecisionTicker) 100L else 320L)
            }
            positionTickerJob = null
        }
    }

    private fun syncQueueSnapshot() {
        val mc = controller ?: return
        val list = (0 until mc.mediaItemCount).map { idx ->
            MediaItemMapper.toTrack(mc.getMediaItemAt(idx))
        }
        _uiState.update {
            it.copy(
                queue = list,
                currentIndex = mc.currentMediaItemIndex,
                currentTrack = list.getOrNull(mc.currentMediaItemIndex)
            )
        }
    }

    private fun syncFromPlayer(mc: Player) {
        val list = (0 until mc.mediaItemCount).map { idx ->
            MediaItemMapper.toTrack(mc.getMediaItemAt(idx))
        }
        val activeIndex = mc.currentMediaItemIndex
        if (activeIndex >= 0 && activeIndex != queueManager.state.value.currentIndex) {
            queueManager.selectIndex(activeIndex)
        }
        val active = list.getOrNull(activeIndex)
        val badge = active?.let { resolver.badgesByTrackId.value[it.id] }
        val duration = mc.duration.takeIf { it > 0L } ?: active?.durationMs ?: 0L
        val preservedError = if (mc.playerError != null || mc.playbackState == Player.STATE_IDLE) {
            mc.playerError?.cause?.localizedMessage ?: mc.playerError?.localizedMessage ?: _uiState.value.errorMessage
        } else {
            null
        }
        _uiState.update {
            it.copy(
                currentTrack = active,
                queue = list,
                currentIndex = activeIndex,
                isPlaying = mc.isPlaying,
                isBuffering = mc.playbackState == Player.STATE_BUFFERING,
                positionMs = mc.currentPosition.coerceAtLeast(0L),
                durationMs = duration,
                shuffleEnabled = queueManager.state.value.shuffleEnabled,
                repeatMode = queueManager.state.value.repeatMode,
                activeAudioBadge = badge ?: it.activeAudioBadge?.takeIf { _ -> active?.id == it.currentTrack?.id },
                errorMessage = preservedError
            )
        }
        updateTickerState()
        maybeExtendInfiniteRadio(list, activeIndex)
        maybePreResolveNextTrack(list, activeIndex)
    }

    private fun maybePreResolveNextTrack(list: List<Track>, activeIndex: Int) {
        val next = list.getOrNull(activeIndex + 1) ?: return
        if (next.id == lastPreResolvedTrackId) return
        if (next.sourceUri.startsWith("content:") || next.sourceUri.startsWith("file:")) return
        lastPreResolvedTrackId = next.id
        preResolveJob?.cancel()
        preResolveJob = scope.launch(Dispatchers.IO) {
            delay(650L)
            runCatching { resolver.resolve(next) }
        }
    }

    private fun maybeExtendInfiniteRadio(list: List<Track>, activeIndex: Int) {
        if (list.isEmpty() || activeIndex !in list.indices) return
        if (queueManager.state.value.repeatMode != RepeatMode.OFF) return
        val remaining = list.lastIndex - activeIndex
        if (remaining > RADIO_PREFETCH_THRESHOLD) return
        if (radioFetchJob?.isActive == true) return

        val tailSeed = list.last()
        val attemptKey = "${tailSeed.id}|${list.size}"
        val now = System.currentTimeMillis()
        if (attemptKey == lastRadioAttemptSeedKey && (now - lastRadioAttemptAtMs) < RADIO_RETRY_COOLDOWN_MS) {
            return
        }

        val currentSeed = list.getOrNull(activeIndex)?.takeIf { it.id != tailSeed.id }
        triggerRadioExtend(
            generation = queueGeneration,
            primarySeed = tailSeed,
            fallbackSeed = currentSeed,
            attemptKey = attemptKey
        )
    }

    private fun triggerRadioExtend(
        generation: Long,
        primarySeed: Track,
        fallbackSeed: Track?,
        attemptKey: String
    ) {
        lastRadioAttemptSeedKey = attemptKey
        lastRadioAttemptAtMs = System.currentTimeMillis()
        _uiState.update { it.copy(isRadioExtending = true) }

        radioFetchJob = scope.launch {
            try {
                val existingSnapshot = queueManager.state.value.tracks
                val excludedKeys = withContext(Dispatchers.IO) {
                    runCatching { statsDao.observeExcludedKeys().first().toSet() }.getOrDefault(emptySet())
                }
                val candidates = withContext(Dispatchers.IO) {
                    var fetched = fetchSimilarTracksForSeed(primarySeed, existingSnapshot, excludedKeys)
                    if (fetched.size < 4 && fallbackSeed != null) {
                        val extra = fetchSimilarTracksForSeed(fallbackSeed, existingSnapshot + fetched, excludedKeys)
                        fetched = fetched + extra
                    }
                    if (fetched.isEmpty()) {
                        fetchFallbackArtistMix(fallbackSeed ?: primarySeed, existingSnapshot, excludedKeys)
                    } else {
                        fetched
                    }
                }

                if (generation != queueGeneration || candidates.isEmpty()) return@launch
                val added = queueManager.appendTracks(candidates, excludedKeys)
                if (added.isEmpty()) return@launch

                withContext(Dispatchers.IO) {
                    runCatching { trackDao.upsertAll(added.map { it.toEntity() }) }
                }

                val mc = controller
                if (mc != null && generation == queueGeneration) {
                    mc.addMediaItems(added.map(MediaItemMapper::toMediaItem))
                    syncQueueSnapshot()
                }
                _uiState.update { it.copy(isRadioActive = true) }
            } finally {
                if (generation == queueGeneration) {
                    _uiState.update { it.copy(isRadioExtending = false) }
                }
            }
        }
    }

    private suspend fun fetchSimilarTracksForSeed(
        seed: Track,
        existingTracks: List<Track>,
        excludedKeys: Set<String>
    ): List<Track> {
        val nativeCandidates = sourceRegistry.getSource(seed.sourceType)
            ?.getRadioNext(seed, RADIO_BATCH_SIZE)
            ?.getOrNull()
            .orEmpty()
        val filteredNative = RadioTrackFilter.filterCandidates(seed, nativeCandidates, existingTracks, excludedKeys)
        if (filteredNative.isNotEmpty()) return filteredNative

        // Echo-inspired cross-source bridging: resolve YT counterpart by metadata then seed RDAMVM mix.
        if (seed.sourceType != AudioSourceType.YOUTUBE_MUSIC) {
            val ytSource = sourceRegistry.getSource(AudioSourceType.YOUTUBE_MUSIC) ?: return emptyList()
            val query = buildCleanSearchQuery(seed)
            if (query.isNotBlank()) {
                val matches = ytSource.searchTracks(query, limit = 6).getOrDefault(emptyList())
                val bestMatch = pickBestRadioSeed(seed, matches)
                if (bestMatch != null) {
                    val ytRadio = ytSource.getRadioNext(bestMatch, RADIO_BATCH_SIZE).getOrDefault(emptyList())
                    val filteredYt = RadioTrackFilter.filterCandidates(seed, ytRadio, existingTracks, excludedKeys)
                    if (filteredYt.isNotEmpty()) return filteredYt
                }
            }
        }
        return emptyList()
    }

    private suspend fun fetchFallbackArtistMix(
        seed: Track,
        existingTracks: List<Track>,
        excludedKeys: Set<String>
    ): List<Track> {
        val cleanArtist = RadioTrackFilter.cleanTrackMetadata(seed).artist
            .takeUnless {
                it.isBlank() ||
                    it.equals("unknown", true) ||
                    it.equals("unknown artist", true) ||
                    it.equals("<unknown>", true)
            }
        val query = if (cleanArtist != null) "$cleanArtist top songs" else TrackMatcher.normalizeTitle(seed.title)
        if (query.isBlank()) return emptyList()

        for (type in listOf(AudioSourceType.YOUTUBE_MUSIC, AudioSourceType.JIOSAAVN)) {
            val hits = sourceRegistry.getSource(type)?.searchTracks(query, 20)?.getOrNull().orEmpty()
            val filtered = RadioTrackFilter.filterCandidates(
                seed = seed,
                candidates = hits,
                existingTracks = existingTracks,
                excludedKeys = excludedKeys,
                minimumPreferredCount = 1
            )
            if (filtered.isNotEmpty()) return filtered
        }
        return emptyList()
    }

    private fun pickBestRadioSeed(seed: Track, candidates: List<Track>): Track? {
        if (candidates.isEmpty()) return null
        return candidates.maxByOrNull { cand ->
            TrackMatcher.scoreCandidate(
                targetTitle = seed.title,
                targetArtist = seed.artist,
                targetDurationMs = seed.durationMs,
                candidateTitle = cand.title,
                candidateArtist = cand.artist,
                candidateDurationMs = cand.durationMs
            ) ?: 0.0
        } ?: candidates.firstOrNull()
    }

    private fun buildCleanSearchQuery(track: Track): String {
        val cleanTitle = TrackMatcher.normalizeTitle(track.title).ifBlank { track.title.trim() }
        val cleanArtist = RadioTrackFilter.cleanTrackMetadata(track).artist
            .takeUnless {
                it.isBlank() ||
                    it.equals("unknown", true) ||
                    it.equals("unknown artist", true) ||
                    it.equals("<unknown>", true) ||
                    it.equals("various artists", true)
            }
            ?.let { TrackMatcher.normalizeArtist(it).ifBlank { it } }
        return listOfNotNull(cleanTitle.takeIf { it.isNotBlank() }, cleanArtist).joinToString(" ")
    }

    private companion object {
        const val RADIO_PREFETCH_THRESHOLD = 3
        const val RADIO_BATCH_SIZE = 30
        const val RADIO_RETRY_COOLDOWN_MS = 20_000L
        const val REMOTE_SEEK_COOLDOWN_MS = 2_500L
        const val REMOTE_HARD_SEEK_THRESHOLD_MS = 750L
    }

    private val playerListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            val anchor = pendingRemoteAnchor
            if (anchor != null &&
                player.playbackState == Player.STATE_READY &&
                player.playWhenReady &&
                anchor.generation == queueGeneration &&
                player.currentMediaItemIndex == anchor.targetIndex
            ) {
                pendingRemoteAnchor = null
                val bufferingLagMs = (SystemClock.elapsedRealtime() - anchor.anchoredAtElapsedMs).coerceAtLeast(0L)
                if (bufferingLagMs in 250L..25_000L) {
                    lastRemoteSeekAtElapsedMs = SystemClock.elapsedRealtime()
                    player.seekTo(anchor.targetIndex, (anchor.anchorPosMs + bufferingLagMs).coerceAtLeast(0L))
                }
            }
            syncFromPlayer(player)
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO && _uiState.value.sleepAfterCurrentTrack) {
                controller?.pause()
                controller?.seekTo(0L)
                _uiState.update { it.copy(sleepAfterCurrentTrack = false) }
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            Timber.e(error, "ExoPlayer playback error")
            val mc = controller
            val active = _uiState.value.currentTrack
            val now = System.currentTimeMillis()
            val recoveryKey = if (active != null && mc != null) {
                "${active.id}|${mc.currentMediaItemIndex}"
            } else {
                null
            }
            val canAutoRecover = recoveryKey != null &&
                mc != null &&
                active != null &&
                mc.currentPosition > 3_000L &&
                (recoveryKey != lastRecoveryKey || now - lastRecoveryAtMs > 15_000L)

            if (canAutoRecover) {
                lastRecoveryKey = recoveryKey
                lastRecoveryAtMs = now
                val resumePositionMs = mc.currentPosition.coerceAtLeast(0L)
                val resumeIndex = mc.currentMediaItemIndex.coerceAtLeast(0)
                val gen = queueGeneration
                Timber.w("Attempting seamless stream recovery for ${active.id} at ${resumePositionMs}ms")
                scope.launch {
                    val recovered = withContext(Dispatchers.IO) {
                        resolver.invalidateCache(active.id)
                        runCatching { sourceRegistry.getSource(active.sourceType)?.onStreamRefused(active) }
                        resolver.resolve(active, bypassCache = true).isSuccess
                    }
                    val currentMc = controller
                    if (recovered && currentMc != null && gen == queueGeneration &&
                        currentMc.currentMediaItemIndex == resumeIndex
                    ) {
                        currentMc.seekTo(resumeIndex, resumePositionMs)
                        currentMc.prepare()
                        currentMc.playWhenReady = true
                    } else {
                        _uiState.update {
                            it.copy(
                                isPlaying = false,
                                isBuffering = false,
                                errorMessage = error.localizedMessage ?: "Playback failed"
                            )
                        }
                    }
                }
                return
            }

            _uiState.update {
                it.copy(
                    isPlaying = false,
                    isBuffering = false,
                    errorMessage = error.localizedMessage ?: "Playback failed"
                )
            }
        }
    }
}
