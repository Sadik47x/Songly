package com.songly.music.playback

import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.songly.music.core.model.CrossmixMode
import com.songly.music.core.model.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import timber.log.Timber
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Coordinates dual-deck pre-arming, smooth DSP/equal-power crossfade transitions,
 * and atomic [MediaLibrarySession] deck swaps inside [SonglyMediaService].
 */
@OptIn(UnstableApi::class)
class CrossmixScheduler(
    private val scope: CoroutineScope,
    private val dspController: DspController,
    private val activeDeckProvider: () -> Deck,
    private val standbyDeckProvider: () -> Deck,
    private val onOutgoingCompleted: (Track) -> Unit,
    private val onDecksSwapped: (newPrimary: Deck, oldOutgoing: Deck) -> Unit
) {

    data class Deck(
        val label: String,
        val player: ExoPlayer,
        val dsp: SonglyDspAudioProcessor
    )

    private var mode: CrossmixMode = CrossmixMode.SMOOTH_BLEND
    private var crossfadeDurationMs: Long = 0L

    private var watcherJob: Job? = null
    private var fadeJob: Job? = null

    private var standbyPreparedForIndex: Int = C.INDEX_UNSET
    private var standbyPreparedMediaId: String? = null
    private var isStandbyPreparingOrArmed: Boolean = false
    private var lastAttemptedFailKey: String? = null
    private var activeSegmentStartMs: Long = 0L
    private var armedSegmentStartMs: Long = 0L
    private var autoSkippedMediaId: String? = null
    private var lastPublishedMode: CrossmixMode = CrossmixMode.DJ_PRO_MIX
    private var currentTransitionNote: String = ""

    fun updateSettings(mode: CrossmixMode, durationSeconds: Float) {
        this.mode = mode
        val ms = if (mode == CrossmixMode.OFF) {
            0L
        } else {
            (durationSeconds * 1000f).toLong().coerceIn(0L, 12_000L)
        }
        this.crossfadeDurationMs = ms
        val autoCut = dspController.autoCutMixConfig.value
        if (!autoCut.enabled && ms < MIN_CROSSFADE_MS) {
            cancelAndReset()
        } else if (watcherJob?.isActive != true) {
            startWatcher()
        }
        publishTelemetry(isCrossfading = fadeJob?.isActive == true, progress = 0f)
    }

    fun startWatcher() {
        if (watcherJob?.isActive == true) return
        val autoCut = dspController.autoCutMixConfig.value
        if (!autoCut.enabled && (crossfadeDurationMs < MIN_CROSSFADE_MS || mode == CrossmixMode.OFF)) return
        watcherJob = scope.launch {
            while (isActive) {
                if (fadeJob?.isActive == true) {
                    delay(250L)
                    continue
                }
                val nextDelay = evaluateTick()
                if (nextDelay < 0L) {
                    // Nothing left to watch until playback starts or a next track is added.
                    break
                }
                delay(nextDelay)
            }
            watcherJob = null
        }
    }

    fun onPlaybackStateOrQueueChanged() {
        val autoCut = dspController.autoCutMixConfig.value
        if (autoCut.enabled || (crossfadeDurationMs >= MIN_CROSSFADE_MS && mode != CrossmixMode.OFF)) {
            startWatcher()
        }
    }

    fun onPlaybackPausedOrIdle() {
        watcherJob?.cancel()
        watcherJob = null
        if (!activeDeckProvider().player.playWhenReady) {
            cancelAndReset()
        }
    }

    fun onManualDiscontinuityOrQueueMutation() {
        val activePlayer = activeDeckProvider().player
        activeSegmentStartMs = activePlayer.currentPosition.coerceAtLeast(0L)
        autoSkippedMediaId = activePlayer.currentMediaItem?.mediaId
        cancelAndReset()
        onPlaybackStateOrQueueChanged()
    }

    fun cancelAndReset() {
        fadeJob?.cancel()
        fadeJob = null
        resetStandbyAndFilters()
        publishTelemetry(isCrossfading = false, progress = 0f)
    }

    fun release() {
        watcherJob?.cancel()
        watcherJob = null
        fadeJob?.cancel()
        fadeJob = null
    }

    /**
     * Evaluates crossmix timing once and returns the optimal adaptive sleep duration (ms),
     * or -1L to pause the watcher loop completely when idle/single-track so background CPU sleeps.
     */
    private fun evaluateTick(): Long {
        val autoCut = dspController.autoCutMixConfig.value
        val activeMode = if (autoCut.enabled) autoCut.crossmixMode else mode
        lastPublishedMode = activeMode
        val fadeMs = if (autoCut.enabled) {
            autoCut.crossfadeMs.coerceIn(MIN_CROSSFADE_MS, 10_000L)
        } else {
            crossfadeDurationMs
        }
        if (fadeMs < MIN_CROSSFADE_MS || activeMode == CrossmixMode.OFF) return -1L

        val primary = activeDeckProvider()
        val standby = standbyDeckProvider()
        val p = primary.player

        if (!p.isPlaying || p.playbackState != Player.STATE_READY) {
            if (isStandbyPreparingOrArmed && !p.playWhenReady) {
                resetStandbyAndFilters()
            }
            return -1L
        }

        val durationMs = p.duration
        if (durationMs == C.TIME_UNSET || durationMs <= fadeMs + MIN_REMAINING_SAFETY_MS) {
            return IDLE_LONG_SLEEP_MS
        }

        val currMediaId = p.currentMediaItem?.mediaId
        if (autoCut.enabled && currMediaId != null && currMediaId != autoSkippedMediaId) {
            autoSkippedMediaId = currMediaId
            val currentPos = p.currentPosition.coerceAtLeast(0L)
            if (currentPos < 2_500L) {
                val entry = AutoCutMixMath.computeHookEntryMs(durationMs, autoCut.sliceDurationMs)
                if (entry > 2_500L) {
                    activeSegmentStartMs = entry
                    p.seekTo(entry)
                    return 300L
                }
            }
            activeSegmentStartMs = currentPos
        }

        if (p.repeatMode == Player.REPEAT_MODE_ONE) {
            if (isStandbyPreparingOrArmed) resetStandbyAndFilters()
            return -1L
        }

        val nextIdx = p.nextMediaItemIndex
        val currIdx = p.currentMediaItemIndex
        if (nextIdx == C.INDEX_UNSET || nextIdx == currIdx) {
            if (isStandbyPreparingOrArmed) resetStandbyAndFilters()
            return -1L
        }

        val nextItem = p.getMediaItemAt(nextIdx)
        val effectiveEndMs = if (autoCut.enabled) {
            AutoCutMixMath.computeSegmentEndMs(durationMs, activeSegmentStartMs, autoCut.sliceDurationMs)
        } else {
            durationMs
        }
        val remainingMs = (effectiveEndMs - p.currentPosition).coerceAtLeast(0L)
        val leadTimeMs = (fadeMs + 6_000L).coerceAtLeast(8_500L)

        // If standby was prepared for a stale item, reset it cleanly.
        if (isStandbyPreparingOrArmed &&
            (standbyPreparedForIndex != nextIdx || standbyPreparedMediaId != nextItem.mediaId)
        ) {
            resetStandbyAndFilters()
        }

        val failKey = "${nextIdx}_${nextItem.mediaId}"

        // Pre-arm standby player before fade window arrives (seeking ahead of hook when Auto-Cut Mix is active!).
        if (!isStandbyPreparingOrArmed &&
            failKey != lastAttemptedFailKey &&
            remainingMs <= leadTimeMs &&
            remainingMs > fadeMs
        ) {
            armStandbyDeck(primary, standby, nextIdx, nextItem, autoCut)
        }

        // Silent pre-roll (~2.4s before fade) so Standby's DSP detects incoming BPM before becoming audible.
        if (isStandbyPreparingOrArmed &&
            autoCut.enabled &&
            remainingMs <= fadeMs + SILENT_PRE_ROLL_MS &&
            remainingMs > 120L &&
            standby.player.playbackState == Player.STATE_READY &&
            !standby.player.playWhenReady
        ) {
            standby.player.volume = 0f
            standby.player.playWhenReady = true
        }

        // Trigger crossfade right on Deck A's beat kick transient (with 360ms fallback guarantee).
        if (isStandbyPreparingOrArmed &&
            remainingMs <= fadeMs &&
            remainingMs > 120L
        ) {
            val sPlayer = standby.player
            when {
                sPlayer.playerError != null -> {
                    Timber.w(sPlayer.playerError, "Standby pre-arm error; falling back to gapless transition")
                    lastAttemptedFailKey = failKey
                    resetStandbyAndFilters()
                }
                sPlayer.playbackState == Player.STATE_READY -> {
                    val onBeat = !autoCut.enabled ||
                        remainingMs <= (fadeMs - 360L) ||
                        primary.dsp.currentBpm() <= 0f ||
                        primary.dsp.isOnBeatWindow(SystemClock.elapsedRealtime(), 130L)
                    if (onBeat) {
                        startCrossfadeTransition(primary, standby, fadeMs, activeMode)
                        return 250L
                    }
                    return TICK_BEAT_CHECK_MS
                }
            }
        }

        if (autoCut.enabled && primary.dsp.currentBpm() > 0f) {
            publishTelemetry(isCrossfading = false, progress = 0f)
        }

        val untilLeadMs = remainingMs - leadTimeMs
        return when {
            remainingMs <= fadeMs + SILENT_PRE_ROLL_MS -> TICK_BEAT_CHECK_MS
            autoCut.enabled && primary.dsp.currentBpm() <= 0f -> 1_200L
            untilLeadMs > 1_200L -> (untilLeadMs - 600L).coerceIn(1_000L, MAX_ADAPTIVE_SLEEP_MS)
            else -> TICK_INTERVAL_MS
        }
    }

    private fun armStandbyDeck(
        primary: Deck,
        standby: Deck,
        nextIdx: Int,
        nextItem: MediaItem,
        autoCut: AutoCutMixConfig
    ) {
        val count = primary.player.mediaItemCount
        if (nextIdx !in 0 until count) return
        val items = (0 until count).map { primary.player.getMediaItemAt(it) }
        val nextDurationMs = MediaItemMapper.toTrack(nextItem).durationMs
        val entryMs = if (autoCut.enabled) {
            AutoCutMixMath.computeHookEntryMs(nextDurationMs, autoCut.sliceDurationMs)
        } else {
            0L
        }
        val prepareAtMs = if (autoCut.enabled) {
            (entryMs - SILENT_PRE_ROLL_MS).coerceAtLeast(0L)
        } else {
            entryMs
        }

        standby.dsp.resetCrossmixTransition()
        standby.dsp.resetBeatTracker()
        standby.dsp.isPrimaryMeteringDeck = false
        standby.player.volume = 0f
        standby.player.playWhenReady = false
        standby.player.playbackParameters = PlaybackParameters.DEFAULT
        standby.player.repeatMode = primary.player.repeatMode
        standby.player.setMediaItems(items, nextIdx, prepareAtMs)
        standby.player.prepare()

        armedSegmentStartMs = entryMs
        standbyPreparedForIndex = nextIdx
        standbyPreparedMediaId = nextItem.mediaId
        isStandbyPreparingOrArmed = true
        currentTransitionNote = if (autoCut.enabled) "Pre-cueing standby hook..." else ""
        publishTelemetry(isCrossfading = false, progress = 0f)
    }

    private fun startCrossfadeTransition(
        outgoing: Deck,
        incoming: Deck,
        fadeMs: Long,
        activeMode: CrossmixMode
    ) {
        if (fadeJob?.isActive == true) return
        isStandbyPreparingOrArmed = false
        val outgoingMedia = outgoing.player.currentMediaItem
        val outgoingTrack = outgoingMedia?.let(MediaItemMapper::toTrack)

        val bpmA = outgoing.dsp.currentBpm()
        val bpmB = incoming.dsp.currentBpm()
        val tempoMatch = if (activeMode == CrossmixMode.DJ_PRO_MIX || activeMode == CrossmixMode.BASS_SWAP) {
            BeatBpmTracker.computeTempoMatch(bpmA, bpmB)
        } else {
            BeatBpmTracker.TempoMatchPlan(canBeatMatch = false, initialSpeed = 1f, targetBpm = bpmB)
        }
        val resolvedMode = if (
            activeMode == CrossmixMode.DJ_PRO_MIX &&
            bpmA > 0f &&
            bpmB > 0f &&
            !tempoMatch.canBeatMatch
        ) {
            CrossmixMode.ECHO_DROP
        } else {
            activeMode
        }
        lastPublishedMode = resolvedMode
        currentTransitionNote = formatTransitionNote(bpmA, bpmB, resolvedMode, tempoMatch)

        fadeJob = scope.launch {
            var swappedSuccessfully = false
            try {
                incoming.player.volume = 0f
                var appliedIncomingSpeed = if (tempoMatch.canBeatMatch && abs(tempoMatch.initialSpeed - 1f) >= 0.008f) {
                    val locked = tempoMatch.initialSpeed.coerceIn(0.92f, 1.08f)
                    incoming.player.playbackParameters = PlaybackParameters(locked)
                    locked
                } else {
                    incoming.player.playbackParameters = PlaybackParameters.DEFAULT
                    1f
                }
                incoming.player.play()
                val startMs = SystemClock.elapsedRealtime()

                while (isActive) {
                    if (!outgoing.player.playWhenReady || outgoing.player.playbackState == Player.STATE_ENDED) {
                        if (!outgoing.player.playWhenReady) return@launch
                        break
                    }
                    if (incoming.player.playerError != null) {
                        Timber.w(incoming.player.playerError, "Incoming crossmix deck failed mid-fade")
                        return@launch
                    }

                    val elapsed = SystemClock.elapsedRealtime() - startMs
                    val t = (elapsed.toFloat() / fadeMs.toFloat()).coerceIn(0f, 1f)
                    val gains = CrossmixMath.gainsAt(resolvedMode, t)

                    // Hold beat-matched speed locked while both decks overlap so ExoPlayer's Sonic time-stretcher
                    // never reallocates/crackles every 33ms; restore 1.0x in at most 2 quiet late steps once outgoing fades out.
                    if (tempoMatch.canBeatMatch && abs(tempoMatch.initialSpeed - 1f) >= 0.008f) {
                        val targetSpeed = when {
                            t >= 0.94f -> 1f
                            t >= 0.80f -> 1f + (tempoMatch.initialSpeed - 1f) * 0.45f
                            else -> tempoMatch.initialSpeed
                        }.coerceIn(0.92f, 1.08f)
                        if (kotlin.math.abs(targetSpeed - appliedIncomingSpeed) >= 0.008f) {
                            appliedIncomingSpeed = targetSpeed
                            incoming.player.playbackParameters = if (targetSpeed == 1f) {
                                PlaybackParameters.DEFAULT
                            } else {
                                PlaybackParameters(targetSpeed)
                            }
                        }
                    }

                    val overlapDuck = if (resolvedMode == CrossmixMode.OFF) {
                        1f
                    } else {
                        1f - 0.14f * (4f * t * (1f - t))
                    }
                    outgoing.player.volume = (gains.outgoing * overlapDuck).coerceIn(0f, 1f)
                    incoming.player.volume = (gains.incoming * overlapDuck).coerceIn(0f, 1f)
                    outgoing.dsp.setCrossmixTransition(true, resolvedMode, isOutgoing = true, progress = t)
                    incoming.dsp.setCrossmixTransition(true, resolvedMode, isOutgoing = false, progress = t)

                    publishTelemetry(isCrossfading = true, progress = t)
                    if (t >= 1f) break
                    delay(FADE_STEP_MS)
                }

                // Append any late infinite-radio tracks added to outgoing timeline while crossfading.
                val outCount = outgoing.player.mediaItemCount
                val inCount = incoming.player.mediaItemCount
                if (outCount > inCount) {
                    val trailing = (inCount until outCount).map { outgoing.player.getMediaItemAt(it) }
                    incoming.player.addMediaItems(trailing)
                }
                incoming.player.repeatMode = outgoing.player.repeatMode
                incoming.player.playbackParameters = PlaybackParameters.DEFAULT
                outgoing.player.playbackParameters = PlaybackParameters.DEFAULT

                outgoing.dsp.resetCrossmixTransition()
                incoming.dsp.resetCrossmixTransition()
                outgoing.dsp.isPrimaryMeteringDeck = false
                incoming.dsp.isPrimaryMeteringDeck = true
                incoming.player.volume = 1f

                outgoingTrack?.let(onOutgoingCompleted)
                activeSegmentStartMs = armedSegmentStartMs
                autoSkippedMediaId = incoming.player.currentMediaItem?.mediaId
                swappedSuccessfully = true
                currentTransitionNote = ""
                onDecksSwapped(incoming, outgoing)
            } finally {
                if (!swappedSuccessfully) {
                    outgoing.dsp.resetCrossmixTransition()
                    incoming.dsp.resetCrossmixTransition()
                    outgoing.player.volume = 1f
                    outgoing.player.playbackParameters = PlaybackParameters.DEFAULT
                    incoming.player.stop()
                    incoming.player.clearMediaItems()
                    incoming.player.volume = 1f
                    incoming.player.playbackParameters = PlaybackParameters.DEFAULT
                    currentTransitionNote = ""
                }
                standbyPreparedForIndex = C.INDEX_UNSET
                standbyPreparedMediaId = null
                isStandbyPreparingOrArmed = false
                publishTelemetry(isCrossfading = false, progress = 0f)
            }
        }
    }

    private fun resetStandbyAndFilters() {
        val active = activeDeckProvider()
        val standby = standbyDeckProvider()
        active.dsp.resetCrossmixTransition()
        active.dsp.isPrimaryMeteringDeck = true
        active.player.volume = 1f
        active.player.playbackParameters = PlaybackParameters.DEFAULT

        standby.dsp.resetCrossmixTransition()
        standby.dsp.isPrimaryMeteringDeck = false
        standby.player.stop()
        standby.player.clearMediaItems()
        standby.player.volume = 1f
        standby.player.playbackParameters = PlaybackParameters.DEFAULT

        standbyPreparedForIndex = C.INDEX_UNSET
        standbyPreparedMediaId = null
        isStandbyPreparingOrArmed = false
        currentTransitionNote = ""
    }

    private fun formatTransitionNote(
        bpmA: Float,
        bpmB: Float,
        mode: CrossmixMode,
        plan: BeatBpmTracker.TempoMatchPlan
    ): String {
        val a = bpmA.roundToInt()
        val b = bpmB.roundToInt()
        val modeLabel = when (mode) {
            CrossmixMode.DJ_PRO_MIX -> "Pro Club Mix"
            CrossmixMode.ECHO_DROP -> "Echo-Out Drop"
            CrossmixMode.FILTER_SWEEP -> "Filter Sweep"
            CrossmixMode.BASS_SWAP -> "Bass Swap"
            CrossmixMode.SMOOTH_BLEND -> "Smooth Blend"
            CrossmixMode.CHILL_DROP -> "Chill Drop"
            CrossmixMode.OFF -> "Direct Cut"
        }
        return when {
            mode == CrossmixMode.ECHO_DROP && a > 0 && b > 0 -> "Echo-Out Drop ($a -> $b BPM)"
            mode == CrossmixMode.ECHO_DROP -> "Echo-Out Drop Sweep"
            plan.canBeatMatch && a > 0 && b > 0 -> "Beat Sync $a <-> $b BPM"
            a > 0 -> "$modeLabel ($a BPM)"
            else -> "$modeLabel Active"
        }
    }

    private fun publishTelemetry(isCrossfading: Boolean, progress: Float) {
        val primary = activeDeckProvider()
        val standby = standbyDeckProvider()
        val autoCut = dspController.autoCutMixConfig.value
        val activeBpm = primary.dsp.currentBpm().roundToInt().coerceAtLeast(0)
        val standbyBpm = standby.dsp.currentBpm().roundToInt().coerceAtLeast(0)
        val note = when {
            currentTransitionNote.isNotBlank() -> currentTransitionNote
            !isCrossfading && isStandbyPreparingOrArmed && standby.player.playbackState == Player.STATE_READY ->
                if (standbyBpm > 0) "Cue ready • ~$standbyBpm BPM" else "Cue ready • Mixing soon"
            autoCut.enabled && activeBpm > 0 -> "Locked $activeBpm BPM"
            else -> ""
        }
        dspController.publishCrossmixTelemetry(
            CrossmixTelemetry(
                isCrossfading = isCrossfading,
                crossfadeProgress = progress,
                isStandbyArmed = !isCrossfading && isStandbyPreparingOrArmed &&
                    standby.player.playbackState == Player.STATE_READY,
                activeDeckLabel = primary.label,
                activeMode = if (isCrossfading) lastPublishedMode else if (autoCut.enabled) autoCut.crossmixMode else mode,
                activeBpm = activeBpm,
                standbyBpm = standbyBpm,
                transitionNote = note
            )
        )
    }

    private companion object {
        const val TICK_INTERVAL_MS = 200L
        const val TICK_BEAT_CHECK_MS = 60L
        const val SILENT_PRE_ROLL_MS = 2_400L
        const val MAX_ADAPTIVE_SLEEP_MS = 12_000L
        const val IDLE_LONG_SLEEP_MS = 8_000L
        const val FADE_STEP_MS = 33L
        const val MIN_CROSSFADE_MS = 500L
        const val MIN_REMAINING_SAFETY_MS = 4_000L
    }
}
