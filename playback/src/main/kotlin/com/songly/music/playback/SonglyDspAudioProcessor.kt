package com.songly.music.playback

import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.AudioProcessor.UnhandledAudioFormatException
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import com.songly.music.core.model.CrossmixMode
import com.songly.music.core.model.DspSettingsSnapshot
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Per-deck Media3 PCM processor applying 10-band RBJ EQ, mid-side spatialization,
 * silence skipping, loudness leveling, safety limiting, crossmix DSP, and BPM tracking.
 */
@OptIn(UnstableApi::class)
class SonglyDspAudioProcessor(
    private val dspController: DspController
) : BaseAudioProcessor() {

    private val eqFilters = Array(10) { BiquadFilter() }
    private val subBassFilter = BiquadFilter()
    private val crossmixFilter = BiquadFilter()
    private val vocalDuckFilter = BiquadFilter()
    private val karaokeBassFilter = BiquadFilter(maxChannels = 2)
    private val bpmTracker = BeatBpmTracker()

    private var appliedSettings: DspSettingsSnapshot? = null
    private var appliedSampleRate: Int = -1

    @Volatile
    var isPrimaryMeteringDeck: Boolean = true

    @Volatile
    private var crossmixActive: Boolean = false

    @Volatile
    private var crossmixMode: CrossmixMode = CrossmixMode.SMOOTH_BLEND

    @Volatile
    private var crossmixIsOutgoing: Boolean = false

    @Volatile
    private var crossmixProgress: Float = 0f

    private var lastAppliedCrossmixKey: Long = -1L

    // Tempo-locked stereo Dub Echo state (allocated lazily only during DJ echo-out tails)
    private var echoRing: FloatArray? = null
    private var echoRingFrames: Int = 0
    private var echoWriteFrame: Int = 0
    private var echoLpL: Float = 0f
    private var echoLpR: Float = 0f
    private var echoDelayFrames: Int = 16_000
    private var echoFeedback: Float = 0f
    private var echoWetMix: Float = 0f
    private var echoDryLevel: Float = 1f
    private var echoFeedGain: Float = 1f
    private var echoOutL: Float = 0f
    private var echoOutR: Float = 0f

    // Lazy stereo hall reverb taps for Slowed + Reverb & 8D ambient space
    private var reverbRingL: FloatArray? = null
    private var reverbRingR: FloatArray? = null
    private var reverbRingSize: Int = 0
    private var reverbWriteIdx: Int = 0
    private var reverbLpL: Float = 0f
    private var reverbLpR: Float = 0f
    private var reverbOutL: Float = 0f
    private var reverbOutR: Float = 0f

    // 8D Orbit LFO phase & bass-glow tracker
    private var orbitPhaseRad: Float = 0f
    private var bassGlowLpState: Float = 0f
    private var bassMeterSamplesAccumulated: Int = 0
    private var bassMeterSumSquares: Double = 0.0

    // Envelope trackers
    private var normEnvelope = 0.18f
    private var normGain = 1.0f
    private var silentFrameRun = 0
    private var skippingSilence = false
    private var fadeInRemainingFrames = 0
    private var meterSamplesAccumulated = 0
    private var meterSumSquares = 0.0

    fun setCrossmixTransition(
        active: Boolean,
        mode: CrossmixMode = CrossmixMode.SMOOTH_BLEND,
        isOutgoing: Boolean = false,
        progress: Float = 0f
    ) {
        crossmixActive = active
        crossmixMode = mode
        crossmixIsOutgoing = isOutgoing
        crossmixProgress = progress.coerceIn(0f, 1f)
    }

    fun resetCrossmixTransition() {
        crossmixActive = false
        crossmixProgress = 0f
        crossmixFilter.configureIdentity()
        vocalDuckFilter.configureIdentity()
        echoWetMix = 0f
        echoDryLevel = 1f
        echoFeedGain = 1f
        echoFeedback = 0f
        resetEchoState()
        lastAppliedCrossmixKey = -1L
    }

    fun currentBpm(): Float = bpmTracker.detectedBpm

    fun isOnBeatWindow(nowRealtimeMs: Long = SystemClock.elapsedRealtime(), windowMs: Long = 130L): Boolean =
        bpmTracker.isOnBeatWindow(nowRealtimeMs, windowMs)

    fun resetBeatTracker() {
        bpmTracker.reset()
    }

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        val encoding = inputAudioFormat.encoding
        if (encoding != C.ENCODING_PCM_16BIT && encoding != C.ENCODING_PCM_FLOAT) {
            throw UnhandledAudioFormatException(inputAudioFormat)
        }
        appliedSampleRate = -1
        appliedSettings = null
        lastAppliedCrossmixKey = -1L
        return inputAudioFormat
    }

    override fun isActive(): Boolean = super.isActive()

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining <= 0) return

        val channels = inputAudioFormat.channelCount.coerceIn(1, 8)
        val sampleRate = inputAudioFormat.sampleRate.coerceAtLeast(8_000)
        val isFloat = inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT
        val bytesPerSample = if (isFloat) 4 else 2
        val bytesPerFrame = bytesPerSample * channels
        val frameCount = remaining / bytesPerFrame
        if (frameCount <= 0) {
            inputBuffer.position(inputBuffer.limit())
            return
        }

        val snapshot = dspController.state.value
        syncFiltersIfNeeded(snapshot, sampleRate)
        syncCrossmixFilterIfNeeded(sampleRate)

        // Freeze BPM tracking while crossmixing so echo delay length and filter timing never jitter mid-fade
        val trackBpm = !crossmixActive && dspController.isBpmTrackingNeeded()
        if (trackBpm) {
            feedBpmFromBuffer(inputBuffer, frameCount, channels, isFloat, sampleRate)
        }

        val eqOrBassActive = (snapshot.eqEnabled && eqFilters.any { !it.isBypassed }) || !subBassFilter.isBypassed
        val hasPreamp = abs(snapshot.preampDb) >= 0.05f
        val hasSpatial = channels == 2 && abs(snapshot.spatialWidth - 1.0f) >= 0.02f
        val hasCrossmixFilter = !crossmixFilter.isBypassed
        val hasVocalDuck = !vocalDuckFilter.isBypassed
        val hasDubEcho = echoWetMix > 0.005f || echoDryLevel < 0.995f
        val hasSlowedReverb = snapshot.slowedReverbEnabled
        val hasEightD = channels == 2 && snapshot.eightDEnabled
        val hasKaraoke = channels == 2 && snapshot.karaokeModeEnabled
        val needMetering = isPrimaryMeteringDeck && dspController.isMeteringObserved
        val needBassGlow = isPrimaryMeteringDeck && snapshot.beatGlowEnabled && dspController.isPlayerGlowObserved

        // Zero-math pass-through when DSP features & Audio Lab meter are inactive (saves background CPU/battery)
        if (!snapshot.skipSilence &&
            !snapshot.loudnessNormalize &&
            !needMetering &&
            !needBassGlow &&
            !eqOrBassActive &&
            !hasPreamp &&
            !hasSpatial &&
            !hasCrossmixFilter &&
            !hasVocalDuck &&
            !hasDubEcho &&
            !hasSlowedReverb &&
            !hasEightD &&
            !hasKaraoke &&
            fadeInRemainingFrames <= 0
        ) {
            val out = replaceOutputBuffer(remaining)
            out.put(inputBuffer)
            out.flip()
            return
        }

        // Compute chunk RMS once only when skipSilence / loudness / active metering actually needs it
        val chunkRms = if (snapshot.skipSilence || snapshot.loudnessNormalize || needMetering) {
            computeChunkRms(inputBuffer, frameCount, channels, isFloat)
        } else {
            0f
        }

        if (snapshot.skipSilence && !crossmixActive) {
            val triggerFrames = (sampleRate * 0.35f).toInt()
            if (chunkRms < SILENCE_RMS_THRESHOLD) {
                silentFrameRun += frameCount
                if (silentFrameRun > triggerFrames) {
                    skippingSilence = true
                    inputBuffer.position(inputBuffer.limit())
                    if (needMetering) {
                        dspController.publishAudioLevel(0f)
                    }
                    return
                }
            } else {
                if (skippingSilence) {
                    fadeInRemainingFrames = (sampleRate * 0.025f).toInt().coerceAtLeast(32)
                }
                silentFrameRun = 0
                skippingSilence = false
            }
        } else {
            silentFrameRun = 0
            skippingSilence = false
        }

        // Fast pass-through if zero audio-modifying DSP enabled
        if (!eqOrBassActive && !hasPreamp && !hasSpatial && !hasCrossmixFilter &&
            !hasVocalDuck && !hasDubEcho && !hasSlowedReverb && !hasEightD && !hasKaraoke &&
            !snapshot.loudnessNormalize && fadeInRemainingFrames <= 0
        ) {
            if (needBassGlow) {
                emitBassGlowFromBuffer(inputBuffer, frameCount, channels, isFloat, sampleRate)
            }
            val out = replaceOutputBuffer(remaining)
            out.put(inputBuffer)
            out.flip()
            emitMeter(chunkRms, frameCount, sampleRate)
            return
        }

        if (hasDubEcho) {
            ensureEchoBuffer(sampleRate)
        }
        if (hasSlowedReverb || hasEightD) {
            ensureReverbBuffer(sampleRate)
        }

        if (snapshot.loudnessNormalize) {
            normEnvelope = normEnvelope * 0.92f + chunkRms * 0.08f
            val targetGain = (0.20f / normEnvelope.coerceAtLeast(0.04f)).coerceIn(0.55f, 1.85f)
            normGain = normGain * 0.85f + targetGain * 0.15f
        } else {
            normGain = 1.0f
        }

        val preampLinear = if (hasPreamp) 10.0.pow(snapshot.preampDb / 20.0).toFloat() else 1.0f
        val totalGain = preampLinear * normGain
        val width = snapshot.spatialWidth

        val out = replaceOutputBuffer(remaining)
        var outSquareSum = 0.0
        var bassGlowSquareSum = 0.0
        val bassAlpha = (2.0 * PI * 135.0 / sampleRate).coerceIn(0.005, 0.25).toFloat()
        val orbitStepRad = (2.0 * PI * 0.14 / sampleRate).toFloat()
        val anyStereoVibe = channels == 2 && (hasSpatial || hasDubEcho || hasSlowedReverb || hasEightD || hasKaraoke)

        for (frame in 0 until frameCount) {
            val fadeScalar = if (fadeInRemainingFrames > 0) {
                val totalFade = (sampleRate * 0.025f).coerceAtLeast(32f)
                val progress = 1f - (fadeInRemainingFrames / totalFade)
                fadeInRemainingFrames--
                progress.coerceIn(0f, 1f)
            } else {
                1f
            }

            if (anyStereoVibe) {
                val rawL = readSampleNormalized(inputBuffer, isFloat) * totalGain
                val rawR = readSampleNormalized(inputBuffer, isFloat) * totalGain
                var fL = processChannelFilters(0, rawL, snapshot.eqEnabled, hasCrossmixFilter, hasVocalDuck)
                var fR = processChannelFilters(1, rawR, snapshot.eqEnabled, hasCrossmixFilter, hasVocalDuck)
                if (hasKaraoke) {
                    val mid = 0.5f * (fL + fR)
                    val side = 0.5f * (fL - fR) * 1.28f
                    val lowBass = karaokeBassFilter.processSample(0, mid)
                    val cleanedMid = lowBass + (mid - lowBass) * 0.14f
                    fL = cleanedMid + side
                    fR = cleanedMid - side
                }
                if (hasSpatial) {
                    val mid = 0.5f * (fL + fR)
                    val side = 0.5f * (fL - fR) * width
                    fL = mid + side
                    fR = mid - side
                }
                if (hasEightD) {
                    orbitPhaseRad += orbitStepRad
                    if (orbitPhaseRad >= (2.0 * PI).toFloat()) orbitPhaseRad -= (2.0 * PI).toFloat()
                    val pan01 = 0.5f + 0.5f * sin(orbitPhaseRad)
                    val theta = pan01 * (PI.toFloat() * 0.5f)
                    val orbitGainL = 0.32f + 0.80f * cos(theta)
                    val orbitGainR = 0.32f + 0.80f * sin(theta)
                    fL *= orbitGainL
                    fR *= orbitGainR
                }
                if (hasSlowedReverb || hasEightD) {
                    val wetAmt = when {
                        hasSlowedReverb && hasEightD -> 0.28f
                        hasSlowedReverb -> 0.24f
                        else -> 0.12f
                    }
                    processStereoHallReverb(fL, fR, sampleRate, wetAmt)
                    fL = reverbOutL
                    fR = reverbOutR
                }
                if (hasDubEcho) {
                    processDubEchoStereo(fL, fR)
                    fL = echoOutL
                    fR = echoOutR
                }
                val outL = softLimit(fL * fadeScalar)
                val outR = softLimit(fR * fadeScalar)
                writeSampleNormalized(out, outL, isFloat)
                writeSampleNormalized(out, outR, isFloat)
                outSquareSum += (outL * outL + outR * outR)
                if (needBassGlow) {
                    val mono = 0.5f * (outL + outR)
                    bassGlowLpState += bassAlpha * (mono - bassGlowLpState)
                    bassGlowSquareSum += bassGlowLpState * bassGlowLpState
                }
            } else {
                var monoSum = 0f
                for (ch in 0 until channels) {
                    val raw = readSampleNormalized(inputBuffer, isFloat) * totalGain
                    var processed = processChannelFilters(ch, raw, snapshot.eqEnabled, hasCrossmixFilter, hasVocalDuck)
                    if (hasSlowedReverb && ch == 0) {
                        processStereoHallReverb(processed, processed, sampleRate, 0.24f)
                        processed = reverbOutL
                    }
                    if (hasDubEcho && ch == 0) {
                        processDubEchoStereo(processed, processed)
                        processed = echoOutL
                    }
                    val outSample = softLimit(processed * fadeScalar)
                    writeSampleNormalized(out, outSample, isFloat)
                    outSquareSum += outSample * outSample
                    monoSum += outSample
                }
                if (needBassGlow) {
                    val mono = monoSum / channels
                    bassGlowLpState += bassAlpha * (mono - bassGlowLpState)
                    bassGlowSquareSum += bassGlowLpState * bassGlowLpState
                }
            }
        }

        out.flip()
        val processedRms = sqrt((outSquareSum / (frameCount * channels)).coerceAtLeast(0.0)).toFloat()
        emitMeter(processedRms, frameCount, sampleRate)
        if (needBassGlow) {
            val bassRms = sqrt((bassGlowSquareSum / frameCount).coerceAtLeast(0.0)).toFloat()
            emitBassMeter(bassRms, frameCount, sampleRate)
        }
    }

    override fun onFlush() {
        resetFiltersState()
        resetEchoState()
        resetReverbState()
        silentFrameRun = 0
        skippingSilence = false
        fadeInRemainingFrames = 0
    }

    override fun onReset() {
        resetFiltersState()
        resetEchoState()
        resetReverbState()
        bpmTracker.reset()
        appliedSampleRate = -1
        appliedSettings = null
        lastAppliedCrossmixKey = -1L
        echoWetMix = 0f
        echoDryLevel = 1f
        echoFeedGain = 1f
        echoFeedback = 0f
        silentFrameRun = 0
        skippingSilence = false
        fadeInRemainingFrames = 0
    }

    private fun resetFiltersState() {
        eqFilters.forEach { it.resetState() }
        subBassFilter.resetState()
        crossmixFilter.resetState()
        vocalDuckFilter.resetState()
        karaokeBassFilter.resetState()
        bassGlowLpState = 0f
    }

    private fun resetEchoState() {
        echoRing?.fill(0f)
        echoWriteFrame = 0
        echoLpL = 0f
        echoLpR = 0f
    }

    private fun resetReverbState() {
        reverbRingL?.fill(0f)
        reverbRingR?.fill(0f)
        reverbWriteIdx = 0
        reverbLpL = 0f
        reverbLpR = 0f
    }

    private fun processChannelFilters(
        channel: Int,
        sample: Float,
        eqEnabled: Boolean,
        hasCrossmixFilter: Boolean,
        hasVocalDuck: Boolean
    ): Float {
        var s = sample
        if (eqEnabled) {
            for (i in eqFilters.indices) {
                s = eqFilters[i].processSample(channel, s)
            }
        }
        s = subBassFilter.processSample(channel, s)
        if (hasCrossmixFilter) {
            s = crossmixFilter.processSample(channel, s)
        }
        if (hasVocalDuck) {
            s = vocalDuckFilter.processSample(channel, s)
        }
        return s
    }

    private fun syncFiltersIfNeeded(snapshot: DspSettingsSnapshot, sampleRate: Int) {
        if (snapshot == appliedSettings && sampleRate == appliedSampleRate) return
        appliedSettings = snapshot
        appliedSampleRate = sampleRate

        val freqs = DspSettingsSnapshot.EQ_FREQUENCIES_HZ
        for (i in eqFilters.indices) {
            val gain = if (snapshot.eqEnabled) snapshot.bandGainsDb.getOrElse(i) { 0f } else 0f
            eqFilters[i].configurePeaking(sampleRate, freqs[i].toDouble(), Q_DEFAULT, gain)
        }
        val bassDb = snapshot.bassBoostStrength * 9.0f
        subBassFilter.configureLowShelf(sampleRate, 85.0, bassDb)
        if (snapshot.karaokeModeEnabled) {
            karaokeBassFilter.configureLowPass(sampleRate, 235.0, 0.707)
        } else {
            karaokeBassFilter.configureIdentity()
        }
    }

    private fun syncCrossmixFilterIfNeeded(sampleRate: Int) {
        if (!crossmixActive) {
            if (lastAppliedCrossmixKey != 0L) {
                crossmixFilter.configureIdentity()
                vocalDuckFilter.configureIdentity()
                echoWetMix = 0f
                echoDryLevel = 1f
                echoFeedGain = 1f
                echoFeedback = 0f
                lastAppliedCrossmixKey = 0L
            }
            return
        }
        // Quantize progress to 50 steps to avoid redundant coefficient trigonometry per tiny buffer
        val step = (crossmixProgress * 50f).toInt().coerceIn(0, 50)
        val key = (crossmixMode.ordinal.toLong() shl 16) or (if (crossmixIsOutgoing) 0x100L else 0L) or step.toLong()
        if (key == lastAppliedCrossmixKey) return
        lastAppliedCrossmixKey = key

        val p = crossmixProgress
        val bpm = bpmTracker.detectedBpm.takeIf { it in 70f..175f } ?: 122f
        val dottedEighthSec = (0.75f * (60f / bpm)).coerceIn(0.24f, 0.62f)
        val clampedFrames = (sampleRate * dottedEighthSec).roundToInt().coerceIn(2_000, maxOf(2_000, sampleRate - 1))

        when (crossmixMode) {
            CrossmixMode.DJ_PRO_MIX -> {
                if (crossmixIsOutgoing) {
                    val hpfHz = 32.0 + 348.0 * p.toDouble().pow(1.2)
                    crossmixFilter.configureHighPass(sampleRate, hpfHz)
                    val duckDb = -9.0f * (p / 0.55f).coerceIn(0f, 1f)
                    vocalDuckFilter.configurePeaking(sampleRate, 1_450.0, 1.1, duckDb)
                    echoDelayFrames = clampedFrames
                    echoDryLevel = 1f
                    echoFeedGain = if (p < 0.78f) 1f else 0f
                    echoWetMix = ((p - 0.30f) / 0.70f).coerceIn(0f, 1f) * 0.42f
                    echoFeedback = 0.38f + 0.10f * p
                } else {
                    if (p < 0.48f) {
                        val shelfGainDb = -16f * (1f - (p / 0.48f))
                        crossmixFilter.configureLowShelf(sampleRate, 185.0, shelfGainDb)
                    } else {
                        crossmixFilter.configureIdentity()
                    }
                    vocalDuckFilter.configureIdentity()
                    echoWetMix = 0f
                    echoDryLevel = 1f
                    echoFeedGain = 1f
                    echoFeedback = 0f
                }
            }
            CrossmixMode.ECHO_DROP -> {
                if (crossmixIsOutgoing) {
                    val hpfHz = 45.0 * (15.0).pow(p.toDouble())
                    crossmixFilter.configureHighPass(sampleRate, hpfHz)
                    val duckDb = -6.5f * (p / 0.60f).coerceIn(0f, 1f)
                    vocalDuckFilter.configurePeaking(sampleRate, 1_500.0, 1.0, duckDb)
                    echoDelayFrames = clampedFrames
                    echoDryLevel = (1f - (p / 0.46f).coerceIn(0f, 1f))
                    echoFeedGain = if (p < 0.45f) 1f else 0f
                    echoWetMix = (p / 0.40f).coerceIn(0f, 1f) * 0.56f
                    echoFeedback = 0.52f
                } else {
                    if (p < 0.36f) {
                        val hpfHz = 180.0 * (1.0 - p / 0.36) + 35.0
                        crossmixFilter.configureHighPass(sampleRate, hpfHz)
                    } else {
                        crossmixFilter.configureIdentity()
                    }
                    vocalDuckFilter.configureIdentity()
                    echoWetMix = 0f
                    echoDryLevel = 1f
                    echoFeedGain = 1f
                    echoFeedback = 0f
                }
            }
            CrossmixMode.BASS_SWAP -> {
                val shelfGainDb = if (crossmixIsOutgoing) {
                    -18f * (p / 0.65f).coerceIn(0f, 1f)
                } else {
                    -18f * (1f - (p / 0.70f).coerceIn(0f, 1f))
                }
                crossmixFilter.configureLowShelf(sampleRate, 190.0, shelfGainDb)
                vocalDuckFilter.configureIdentity()
                echoWetMix = 0f
                echoDryLevel = 1f
                echoFeedGain = 1f
                echoFeedback = 0f
            }
            CrossmixMode.FILTER_SWEEP -> {
                if (crossmixIsOutgoing) {
                    val cutoff = 18_000.0 * (0.04).pow(p.toDouble())
                    crossmixFilter.configureLowPass(sampleRate, cutoff)
                } else {
                    val cutoff = 280.0 * (1.0 - p) + 25.0
                    if (p < 0.85f) {
                        crossmixFilter.configureHighPass(sampleRate, cutoff)
                    } else {
                        crossmixFilter.configureIdentity()
                    }
                }
                vocalDuckFilter.configureIdentity()
                echoWetMix = 0f
                echoDryLevel = 1f
                echoFeedGain = 1f
                echoFeedback = 0f
            }
            else -> {
                crossmixFilter.configureIdentity()
                vocalDuckFilter.configureIdentity()
                echoWetMix = 0f
                echoDryLevel = 1f
                echoFeedGain = 1f
                echoFeedback = 0f
            }
        }
    }

    private fun ensureEchoBuffer(sampleRate: Int) {
        val targetFrames = sampleRate.coerceAtLeast(8_000)
        if (echoRing == null || echoRingFrames != targetFrames) {
            echoRing = FloatArray(targetFrames * 2)
            echoRingFrames = targetFrames
            echoWriteFrame = 0
            echoLpL = 0f
            echoLpR = 0f
        }
    }

    private fun processDubEchoStereo(inL: Float, inR: Float) {
        val ring = echoRing
        val frames = echoRingFrames
        if (ring == null || frames <= 0) {
            echoOutL = inL * echoDryLevel
            echoOutR = inR * echoDryLevel
            return
        }
        val delay = echoDelayFrames.coerceIn(1, frames - 1)
        val readFrame = (echoWriteFrame - delay + frames) % frames
        val readIdx = readFrame * 2
        val rawDelL = ring[readIdx]
        val rawDelR = ring[readIdx + 1]

        // Warm analog tape damping inside feedback loop (~2.4kHz roll-off)
        echoLpL += 0.28f * (rawDelL - echoLpL)
        echoLpR += 0.28f * (rawDelR - echoLpR)

        val writeIdx = echoWriteFrame * 2
        // Subtle stereo ping-pong cross-feedback gives wide club depth without smearing kicks
        ring[writeIdx] = (inL * echoFeedGain + echoLpR * echoFeedback).coerceIn(-1.2f, 1.2f)
        ring[writeIdx + 1] = (inR * echoFeedGain + echoLpR * echoFeedback).coerceIn(-0.95f, 0.95f)
        echoWriteFrame = (echoWriteFrame + 1) % frames

        val totalMix = echoDryLevel + echoWetMix
        val normScale = if (totalMix > 1.0f) 0.92f / totalMix else 1.0f
        echoOutL = (inL * echoDryLevel + echoLpL * echoWetMix) * normScale
        echoOutR = (inR * echoDryLevel + echoLpR * echoWetMix) * normScale
    }

    private fun feedBpmFromBuffer(
        buf: ByteBuffer,
        frameCount: Int,
        channels: Int,
        isFloat: Boolean,
        sampleRate: Int
    ) {
        val basePos = buf.position()
        val nowMs = SystemClock.elapsedRealtime()
        val strideBytes = if (isFloat) 4 * channels else 2 * channels
        var frame = 0
        while (frame < frameCount) {
            val offset = basePos + frame * strideBytes
            val mono = if (isFloat) {
                if (channels >= 2) {
                    0.5f * (buf.getFloat(offset) + buf.getFloat(offset + 4))
                } else {
                    buf.getFloat(offset)
                }
            } else {
                if (channels >= 2) {
                    0.5f * ((buf.getShort(offset) + buf.getShort(offset + 2)) / 32768f)
                } else {
                    buf.getShort(offset) / 32768f
                }
            }
            bpmTracker.feedLowBandSample(mono, sampleRate, nowMs)
            frame++
        }
    }

    private fun computeChunkRms(buf: ByteBuffer, frameCount: Int, channels: Int, isFloat: Boolean): Float {
        val pos = buf.position()
        var sumSq = 0.0
        val sampleCount = frameCount * channels
        val stride = if (sampleCount > 512) 4 else 1
        var counted = 0
        var i = 0
        while (i < sampleCount) {
            val s = if (isFloat) buf.getFloat(pos + i * 4) else (buf.getShort(pos + i * 2) / 32768f)
            sumSq += s * s
            counted++
            i += stride
        }
        return if (counted > 0) sqrt(sumSq / counted).toFloat() else 0f
    }

    private fun readSampleNormalized(buf: ByteBuffer, isFloat: Boolean): Float =
        if (isFloat) buf.getFloat() else (buf.getShort() / 32768f)

    private fun writeSampleNormalized(buf: ByteBuffer, sample: Float, isFloat: Boolean) {
        if (isFloat) {
            buf.putFloat(sample)
        } else {
            val scaled = (sample * 32767f).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            buf.putShort(scaled.toShort())
        }
    }

    private fun softLimit(x: Float): Float {
        val absX = abs(x)
        return if (absX <= 0.88f) x else (0.88f + 0.115f * tanh((absX - 0.88f) / 0.115f)) * if (x >= 0f) 1f else -1f
    }

    private fun emitMeter(rms: Float, frameCount: Int, sampleRate: Int) {
        if (!isPrimaryMeteringDeck || !dspController.isMeteringObserved) return
        meterSamplesAccumulated += frameCount
        meterSumSquares += rms * rms * frameCount
        if (meterSamplesAccumulated >= (sampleRate / 24).coerceAtLeast(512)) {
            val blockRms = sqrt((meterSumSquares / meterSamplesAccumulated).coerceAtLeast(0.0)).toFloat()
            dspController.publishAudioLevel((blockRms * 2.4f).coerceIn(0f, 1f))
            meterSamplesAccumulated = 0
            meterSumSquares = 0.0
        }
    }

    private fun ensureReverbBuffer(sampleRate: Int) {
        // ~180ms ring buffer is enough for smooth diffuse hall early + late reflections without heavy RAM
        val targetFrames = (sampleRate / 5).coerceIn(4_000, 16_000)
        if (reverbRingL == null || reverbRingSize != targetFrames) {
            reverbRingL = FloatArray(targetFrames)
            reverbRingR = FloatArray(targetFrames)
            reverbRingSize = targetFrames
            reverbWriteIdx = 0
            reverbLpL = 0f
            reverbLpR = 0f
        }
    }

    private fun processStereoHallReverb(inL: Float, inR: Float, sampleRate: Int, wetMix: Float) {
        val ringL = reverbRingL
        val ringR = reverbRingR
        val size = reverbRingSize
        if (ringL == null || ringR == null || size <= 200) {
            reverbOutL = inL
            reverbOutR = inR
            return
        }
        val scale = sampleRate / 48_000f
        val tapA = (1381f * scale).roundToInt().coerceIn(64, size - 2)
        val tapB = (2111f * scale).roundToInt().coerceIn(64, size - 2)
        val tapC = (2971f * scale).roundToInt().coerceIn(64, size - 2)
        val tapD = (3797f * scale).roundToInt().coerceIn(64, size - 2)

        val rdAL = ringL[(reverbWriteIdx - tapA + size) % size]
        val rdBL = ringL[(reverbWriteIdx - tapB + size) % size]
        val rdCR = ringR[(reverbWriteIdx - tapC + size) % size]
        val rdDR = ringR[(reverbWriteIdx - tapD + size) % size]

        val rawWetL = 0.50f * rdAL + 0.50f * rdCR
        val rawWetR = 0.50f * rdBL + 0.50f * rdDR

        reverbLpL += 0.34f * (rawWetL - reverbLpL)
        reverbLpR += 0.34f * (rawWetR - reverbLpR)

        // Cross-coupled feedback gives gentle stereo shimmer without booming low frequencies
        ringL[reverbWriteIdx] = (inL * 0.78f + reverbLpR * 0.44f).coerceIn(-1.2f, 1.2f)
        ringR[reverbWriteIdx] = (inR * 0.78f + reverbLpL * 0.44f).coerceIn(-1.2f, 1.2f)
        reverbWriteIdx = (reverbWriteIdx + 1) % size

        val dry = 1f - wetMix * 0.35f
        reverbOutL = inL * dry + reverbLpL * wetMix
        reverbOutR = inR * dry + reverbLpR * wetMix
    }

    private fun emitBassGlowFromBuffer(
        buf: ByteBuffer,
        frameCount: Int,
        channels: Int,
        isFloat: Boolean,
        sampleRate: Int
    ) {
        val pos = buf.position()
        val strideBytes = if (isFloat) 4 * channels else 2 * channels
        val bassAlpha = (2.0 * PI * 135.0 / sampleRate).coerceIn(0.005, 0.25).toFloat()
        var sumSq = 0.0
        var f = 0
        while (f < frameCount) {
            val offset = pos + f * strideBytes
            val mono = if (isFloat) {
                if (channels >= 2) 0.5f * (buf.getFloat(offset) + buf.getFloat(offset + 4))
                else buf.getFloat(offset)
            } else {
                if (channels >= 2) 0.5f * ((buf.getShort(offset) + buf.getShort(offset + 2)) / 32768f)
                else buf.getShort(offset) / 32768f
            }
            bassGlowLpState += bassAlpha * (mono - bassGlowLpState)
            sumSq += bassGlowLpState * bassGlowLpState
            f++
        }
        val bassRms = sqrt((sumSq / frameCount).coerceAtLeast(0.0)).toFloat()
        emitBassMeter(bassRms, frameCount, sampleRate)
    }

    private fun emitBassMeter(rms: Float, frameCount: Int, sampleRate: Int) {
        if (!isPrimaryMeteringDeck || !dspController.isPlayerGlowObserved) return
        bassMeterSamplesAccumulated += frameCount
        bassMeterSumSquares += rms * rms * frameCount
        if (bassMeterSamplesAccumulated >= (sampleRate / 24).coerceAtLeast(512)) {
            val blockRms = sqrt((bassMeterSumSquares / bassMeterSamplesAccumulated).coerceAtLeast(0.0)).toFloat()
            dspController.publishBassLevel((blockRms * 3.85f).coerceIn(0f, 1f))
            bassMeterSamplesAccumulated = 0
            bassMeterSumSquares = 0.0
        }
    }

    private companion object {
        const val Q_DEFAULT = 1.41
        const val SILENCE_RMS_THRESHOLD = 0.0045f
    }
}
