package com.songly.music.playback

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.core.app.NotificationManagerCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.songly.music.core.database.UserPreferencesRepository
import com.songly.music.core.database.dao.StatsDao
import com.songly.music.core.database.dao.TrackDao
import com.songly.music.core.database.entity.toDomain
import com.songly.music.core.model.AudioSourceType
import com.songly.music.core.model.Track
import dagger.hilt.android.AndroidEntryPoint
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.guava.future
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import timber.log.Timber

/**
 * Decoupled Media3 [MediaLibraryService] handling audio playback, dynamic stream resolution,
 * disk caching, play-stat telemetry, and Android Auto media browsing.
 */
@AndroidEntryPoint
class SonglyMediaService : MediaLibraryService() {

    @Inject lateinit var universalResolver: UniversalPlaybackResolver
    @Inject lateinit var okHttpClient: OkHttpClient
    @Inject lateinit var trackDao: TrackDao
    @Inject lateinit var statsDao: StatsDao
    @Inject lateinit var prefs: UserPreferencesRepository
    @Inject lateinit var dspController: DspController

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var deckA: CrossmixScheduler.Deck
    private lateinit var deckB: CrossmixScheduler.Deck
    private lateinit var activeDeck: CrossmixScheduler.Deck
    private lateinit var standbyDeck: CrossmixScheduler.Deck
    private lateinit var crossmixScheduler: CrossmixScheduler
    private lateinit var musicAudioAttributes: AudioAttributes

    private var mediaLibrarySession: MediaLibrarySession? = null
    private var simpleCache: SimpleCache? = null
    private var playersReleased: Boolean = false

    private var activeTrack: Track? = null
    private var activePlaySegmentStartMs: Long = 0L
    private var activeAccumulatedPlayMs: Long = 0L

    @OptIn(UnstableApi::class)
    override fun onCreate() {
        super.onCreate()

        // Remove legacy v1/v2 caches so partial 1 MiB preview entries from older clients don't linger
        File(cacheDir, "songly_audio_cache").takeIf { it.exists() }?.deleteRecursively()
        File(cacheDir, "songly_audio_cache_v2").takeIf { it.exists() }?.deleteRecursively()

        val activeCacheDir = File(cacheDir, "songly_audio_cache_v3")
        val cacheSizeBytes = 256L * 1024L * 1024L
        simpleCache = SimpleCache(
            activeCacheDir,
            LeastRecentlyUsedCacheEvictor(cacheSizeBytes),
            StandaloneDatabaseProvider(this)
        )

        val okHttpFactory = OkHttpDataSource.Factory(okHttpClient)
        val chunkedRemoteFactory = ChunkedStreamDataSource.Factory(okHttpFactory)
        val localFactory = DefaultDataSource.Factory(this, chunkedRemoteFactory)

        val resolvingFactory = ResolvingDataSource.Factory(localFactory) { dataSpec ->
            val rawUri = dataSpec.uri.toString()
            if (!rawUri.startsWith("songly://")) {
                return@Factory dataSpec
            }
            val resolved = resolveStreamWithHeadersSync(rawUri)
            val mergedHeaders = dataSpec.httpRequestHeaders.toMutableMap().apply {
                putAll(resolved.headers)
            }
            dataSpec.buildUpon()
                .setUri(Uri.parse(resolved.streamUrl))
                .setKey(rawUri)
                .setHttpRequestHeaders(mergedHeaders)
                .build()
        }
        val cacheFactory = CacheDataSource.Factory()
            .setCache(requireNotNull(simpleCache))
            .setUpstreamDataSourceFactory(resolvingFactory)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)

        val routingFactory = DataSource.Factory {
            val cacheDs = cacheFactory.createDataSource()
            val localDs = localFactory.createDataSource()
            object : DataSource {
                private var delegate: DataSource? = null
                override fun addTransferListener(transferListener: androidx.media3.datasource.TransferListener) {
                    cacheDs.addTransferListener(transferListener)
                    localDs.addTransferListener(transferListener)
                }

                override fun open(dataSpec: androidx.media3.datasource.DataSpec): Long {
                    val scheme = dataSpec.uri.scheme
                    val chosen = if (scheme == "content" || scheme == "file") localDs else cacheDs
                    delegate = chosen
                    return chosen.open(dataSpec)
                }

                override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
                    delegate?.read(buffer, offset, length) ?: C.RESULT_END_OF_INPUT

                override fun getUri(): Uri? = delegate?.uri

                override fun getResponseHeaders(): Map<String, List<String>> =
                    delegate?.responseHeaders ?: emptyMap()

                override fun close() {
                    delegate?.close()
                    delegate = null
                }
            }
        }

        musicAudioAttributes = AudioAttributes.Builder()
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .setUsage(C.USAGE_MEDIA)
            .build()

        val dspA = SonglyDspAudioProcessor(dspController).apply { isPrimaryMeteringDeck = true }
        val dspB = SonglyDspAudioProcessor(dspController).apply { isPrimaryMeteringDeck = false }

        deckA = CrossmixScheduler.Deck(
            label = "Deck A",
            player = buildExoPlayer(dspA, routingFactory, handleAudioFocus = true),
            dsp = dspA
        )
        deckB = CrossmixScheduler.Deck(
            label = "Deck B",
            player = buildExoPlayer(dspB, routingFactory, handleAudioFocus = false),
            dsp = dspB
        )
        activeDeck = deckA
        standbyDeck = deckB

        activeDeck.player.addListener(playbackStatsListener)

        crossmixScheduler = CrossmixScheduler(
            scope = mainScope,
            dspController = dspController,
            activeDeckProvider = { activeDeck },
            standbyDeckProvider = { standbyDeck },
            onOutgoingCompleted = { completedTrack ->
                flushListenStatsForTrack(completedTrack, completed = true)
            },
            onDecksSwapped = { newPrimary, oldOutgoing ->
                swapPrimaryDeck(newPrimary, oldOutgoing)
            }
        )

        mainScope.launch {
            prefs.settings.collect { settings ->
                crossmixScheduler.updateSettings(settings.crossmixMode, settings.crossfadeSeconds)
                syncAudioOffloadPolicy()
            }
        }
        mainScope.launch {
            dspController.state.collect { dsp ->
                syncAudioOffloadPolicy()
                val baseParams = if (dsp.slowedReverbEnabled) {
                    PlaybackParameters(0.85f, 0.86f)
                } else {
                    PlaybackParameters(1.0f, 1.0f)
                }
                if (activeDeck.player.playbackParameters != baseParams) {
                    activeDeck.player.playbackParameters = baseParams
                }
            }
        }
        mainScope.launch {
            dspController.playerGlowObserved.collect {
                syncAudioOffloadPolicy()
            }
        }
        mainScope.launch {
            dspController.autoCutMixConfig.collect { cfg ->
                if (cfg.enabled) {
                    crossmixScheduler.onPlaybackStateOrQueueChanged()
                }
                syncAudioOffloadPolicy()
            }
        }

        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)?.apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val sessionActivity = launchIntent?.let {
            PendingIntent.getActivity(
                this,
                0,
                it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        setMediaNotificationProvider(
            DefaultMediaNotificationProvider.Builder(this)
                .build()
                .apply {
                    setSmallIcon(R.drawable.ic_songly_notification)
                }
        )

        mediaLibrarySession = MediaLibrarySession.Builder(this, activeDeck.player, libraryCallback)
            .apply { if (sessionActivity != null) setSessionActivity(sessionActivity) }
            .build()
    }

    @OptIn(UnstableApi::class)
    private fun syncAudioOffloadPolicy() {
        val dsp = dspController.state.value
        val autoMix = dspController.autoCutMixConfig.value.enabled
        val dspNeeded = dsp.eqEnabled ||
            kotlin.math.abs(dsp.preampDb) >= 0.05f ||
            dsp.bassBoostStrength >= 0.02f ||
            kotlin.math.abs(dsp.spatialWidth - 1.0f) >= 0.02f ||
            dsp.loudnessNormalize ||
            dsp.skipSilence ||
            dsp.slowedReverbEnabled ||
            dsp.eightDEnabled ||
            dsp.karaokeModeEnabled ||
            autoMix ||
            dspController.isMeteringObserved ||
            (dsp.beatGlowEnabled && dspController.isPlayerGlowObserved)
        val offloadMode = if (dspNeeded) {
            TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_DISABLED
        } else {
            TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED
        }
        val offloadPrefs = TrackSelectionParameters.AudioOffloadPreferences.Builder()
            .setAudioOffloadMode(offloadMode)
            .setIsGaplessSupportRequired(false)
            .build()
        val player = activeDeck.player
        if (player.trackSelectionParameters.audioOffloadPreferences != offloadPrefs) {
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .setAudioOffloadPreferences(offloadPrefs)
                .build()
        }
    }

    @OptIn(UnstableApi::class)
    private fun buildExoPlayer(
        dspProcessor: SonglyDspAudioProcessor,
        routingFactory: DataSource.Factory,
        handleAudioFocus: Boolean
    ): ExoPlayer {
        val renderersFactory = object : DefaultRenderersFactory(this) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean
            ): AudioSink {
                return DefaultAudioSink.Builder(context)
                    .setAudioProcessors(arrayOf(dspProcessor))
                    .setEnableFloatOutput(enableFloatOutput)
                    .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                    .build()
            }
        }
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                /* minBufferMs = */ 30_000,
                /* maxBufferMs = */ 90_000,
                /* bufferForPlaybackMs = */ 1_500,
                /* bufferForPlaybackAfterRebufferMs = */ 3_000
            )
            .setBackBuffer(15_000, false)
            .setPrioritizeTimeOverSizeThresholds(false)
            .build()

        return ExoPlayer.Builder(this, renderersFactory)
            .setMediaSourceFactory(DefaultMediaSourceFactory(routingFactory))
            .setLoadControl(loadControl)
            .setAudioAttributes(musicAudioAttributes, handleAudioFocus)
            .setHandleAudioBecomingNoisy(handleAudioFocus)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
    }

    @OptIn(UnstableApi::class)
    private fun swapPrimaryDeck(
        newPrimary: CrossmixScheduler.Deck,
        oldOutgoing: CrossmixScheduler.Deck
    ) {
        oldOutgoing.player.removeListener(playbackStatsListener)
        oldOutgoing.player.setAudioAttributes(musicAudioAttributes, false)
        oldOutgoing.player.setHandleAudioBecomingNoisy(false)
        oldOutgoing.player.stop()
        oldOutgoing.player.clearMediaItems()
        oldOutgoing.player.volume = 1f

        activeDeck = newPrimary
        standbyDeck = oldOutgoing

        newPrimary.player.setAudioAttributes(musicAudioAttributes, true)
        newPrimary.player.setHandleAudioBecomingNoisy(true)
        newPrimary.player.playbackParameters = if (dspController.state.value.slowedReverbEnabled) {
            PlaybackParameters(0.85f, 0.86f)
        } else {
            PlaybackParameters(1.0f, 1.0f)
        }
        newPrimary.player.addListener(playbackStatsListener)

        activeTrack = newPrimary.player.currentMediaItem?.let(MediaItemMapper::toTrack)
        activeAccumulatedPlayMs = 0L
        activePlaySegmentStartMs = if (newPrimary.player.isPlaying && activeTrack != null) {
            SystemClock.elapsedRealtime()
        } else {
            0L
        }
        mediaLibrarySession?.setPlayer(newPrimary.player)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? =
        mediaLibrarySession

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Stop & release audio immediately on Close All / swipe from Recents while letting
        // Home / Screen-off background playback continue uninterrupted.
        releasePlaybackImmediately()
        onTaskRemovedShutdownCallback?.invoke()
        super.onTaskRemoved(rootIntent)
        stopSelf()
    }

    @OptIn(UnstableApi::class)
    private fun releasePlaybackImmediately() {
        flushCurrentListenStats(completed = false)
        dspController.publishAudioLevel(0f)
        if (!playersReleased) {
            playersReleased = true
            runCatching {
                if (::crossmixScheduler.isInitialized) {
                    crossmixScheduler.release()
                }
                if (::activeDeck.isInitialized) {
                    activeDeck.player.removeListener(playbackStatsListener)
                    activeDeck.player.volume = 0f
                    activeDeck.player.playWhenReady = false
                    activeDeck.player.stop()
                    activeDeck.player.clearMediaItems()
                    activeDeck.player.release()
                }
                if (::standbyDeck.isInitialized) {
                    standbyDeck.player.removeListener(playbackStatsListener)
                    standbyDeck.player.volume = 0f
                    standbyDeck.player.playWhenReady = false
                    standbyDeck.player.stop()
                    standbyDeck.player.clearMediaItems()
                    standbyDeck.player.release()
                }
            }
        }
        runCatching {
            mediaLibrarySession?.release()
            mediaLibrarySession = null
        }
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        runCatching { NotificationManagerCompat.from(this).cancelAll() }
    }

    @OptIn(UnstableApi::class)
    override fun onDestroy() {
        releasePlaybackImmediately()
        runCatching {
            simpleCache?.release()
            simpleCache = null
        }
        mainScope.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun resolveStreamWithHeadersSync(uriString: String) =
        runBlocking {
            val stubTrack = universalResolver.inferTrackFromUri(uriString)
            universalResolver.resolve(stubTrack).getOrElse { err ->
                throw java.io.IOException(err.message ?: "Stream unavailable", err)
            }.streamInfo
        }

    private val playbackStatsListener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            val completed = reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO
            flushCurrentListenStats(completed = completed)
            activeTrack = mediaItem?.let(MediaItemMapper::toTrack)
            activeAccumulatedPlayMs = 0L
            activePlaySegmentStartMs = if (activeDeck.player.isPlaying && activeTrack != null) {
                SystemClock.elapsedRealtime()
            } else {
                0L
            }
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK) {
                crossmixScheduler.onManualDiscontinuityOrQueueMutation()
            }
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int
        ) {
            if (reason == Player.DISCONTINUITY_REASON_SEEK ||
                reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT ||
                reason == Player.DISCONTINUITY_REASON_SKIP ||
                reason == Player.DISCONTINUITY_REASON_REMOVE
            ) {
                crossmixScheduler.onManualDiscontinuityOrQueueMutation()
            }
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (!playWhenReady) {
                crossmixScheduler.cancelAndReset()
                dspController.publishAudioLevel(0f)
            } else {
                crossmixScheduler.onPlaybackStateOrQueueChanged()
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying) {
                beginOrResumePlayTimer()
                crossmixScheduler.onPlaybackStateOrQueueChanged()
            } else {
                pausePlayTimer()
                crossmixScheduler.onPlaybackPausedOrIdle()
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_READY) {
                crossmixScheduler.onPlaybackStateOrQueueChanged()
            } else if (playbackState == Player.STATE_ENDED || playbackState == Player.STATE_IDLE) {
                crossmixScheduler.onPlaybackPausedOrIdle()
            }
        }

        override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
            if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) {
                if (activeDeck.player.mediaItemCount == 0) {
                    crossmixScheduler.onManualDiscontinuityOrQueueMutation()
                } else {
                    crossmixScheduler.onPlaybackStateOrQueueChanged()
                }
            }
        }

        override fun onRepeatModeChanged(repeatMode: Int) {
            if (repeatMode == Player.REPEAT_MODE_ONE) {
                crossmixScheduler.cancelAndReset()
            } else {
                crossmixScheduler.onManualDiscontinuityOrQueueMutation()
            }
        }
    }

    private fun beginOrResumePlayTimer() {
        if (activeTrack != null && activePlaySegmentStartMs == 0L) {
            activePlaySegmentStartMs = SystemClock.elapsedRealtime()
        }
    }

    private fun pausePlayTimer() {
        val started = activePlaySegmentStartMs
        if (started > 0L) {
            activeAccumulatedPlayMs += (SystemClock.elapsedRealtime() - started).coerceAtLeast(0L)
            activePlaySegmentStartMs = 0L
        }
    }

    private fun consumeExactListenedMs(): Long {
        pausePlayTimer()
        val total = activeAccumulatedPlayMs.coerceAtLeast(0L)
        activeAccumulatedPlayMs = 0L
        return total
    }

    private fun flushCurrentListenStats(completed: Boolean) {
        val track = activeTrack ?: return
        activeTrack = null
        val listenedMs = consumeExactListenedMs()
        recordListenStats(track, listenedMs, completed)
    }

    private fun flushListenStatsForTrack(track: Track, completed: Boolean) {
        val listenedMs = if (activeTrack?.id == track.id) {
            activeTrack = null
            consumeExactListenedMs()
        } else {
            0L
        }
        recordListenStats(track, listenedMs, completed)
    }

    private fun recordListenStats(track: Track, rawListenedMs: Long, completed: Boolean) {
        val maxReasonableMs = if (track.durationMs > 0L) {
            maxOf(track.durationMs * 2L, 600_000L)
        } else {
            3_600_000L
        }
        val listenedMs = rawListenedMs.coerceIn(0L, maxReasonableMs)
        if (listenedMs < 2_000L) return
        val wasSkipped = !completed && listenedMs < 20_000L
        serviceScope.launch(NonCancellable) {
            runCatching {
                statsDao.recordListen(
                    trackId = track.id,
                    normalizedKey = track.normalizedKey,
                    listenedMs = listenedMs,
                    completed = completed,
                    wasSkipped = wasSkipped
                )
            }.onFailure { Timber.w(it, "Failed saving listen stats") }
        }
    }

    private val libraryCallback = object : MediaLibrarySession.Callback {
        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<MediaItem>> {
            val root = MediaItem.Builder()
                .setMediaId(ROOT_ID)
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle("Songly")
                        .setIsBrowsable(true)
                        .setIsPlayable(false)
                        .build()
                )
                .build()
            return Futures.immediateFuture(LibraryResult.ofItem(root, params))
        }

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> =
            serviceScope.future {
                val items = when (parentId) {
                    ROOT_ID -> listOf(
                        browsableNode(NODE_RECENT, "Recently Played"),
                        browsableNode(NODE_LIKED, "Liked Songs"),
                        browsableNode(NODE_LOCAL, "On Device")
                    )
                    NODE_RECENT -> statsDao.observeRecentlyPlayed(25).first()
                        .map { MediaItemMapper.toMediaItem(it.toDomain()) }
                    NODE_LIKED -> trackDao.observeLiked().first()
                        .map { MediaItemMapper.toMediaItem(it.toDomain()) }
                    NODE_LOCAL -> trackDao.observeBySource(AudioSourceType.LOCAL.name).first()
                        .map { MediaItemMapper.toMediaItem(it.toDomain()) }
                    else -> emptyList()
                }
                LibraryResult.ofItemList(ImmutableList.copyOf(items), params)
            }
    }

    private fun browsableNode(id: String, title: String): MediaItem =
        MediaItem.Builder()
            .setMediaId(id)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setIsBrowsable(true)
                    .setIsPlayable(false)
                    .build()
            )
            .build()

    companion object {
        private const val ROOT_ID = "songly_root"
        private const val NODE_RECENT = "songly_recent"
        private const val NODE_LIKED = "songly_liked"
        private const val NODE_LOCAL = "songly_local"

        @Volatile
        internal var onTaskRemovedShutdownCallback: (() -> Unit)? = null
    }
}
