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
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt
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
        val needMetering = isPrimaryMeteringDeck && dspController.isMeteringObserved

        // Zero-math pass-through when DSP features & Audio Lab meter are inactive (saves background CPU/battery)
        if (!snapshot.skipSilence &&
            !snapshot.loudnessNormalize &&
            !needMetering &&
            !eqOrBassActive &&
            !hasPreamp &&
            !hasSpatial &&
            !hasCrossmixFilter &&
            !hasVocalDuck &&
            !hasDubEcho &&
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

        // Fast pass-through if zero DSP processing enabled
        if (!eqOrBassActive && !hasPreamp && !hasSpatial && !hasCrossmixFilter &&
            !hasVocalDuck && !hasDubEcho && !snapshot.loudnessNormalize && fadeInRemainingFrames <= 0
        ) {
            val out = replaceOutputBuffer(remaining)
            out.put(inputBuffer)
            out.flip()
            emitMeter(chunkRms, frameCount, sampleRate)
            return
        }

        if (hasDubEcho) {
            ensureEchoBuffer(sampleRate)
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

        for (frame in 0 until frameCount) {
            val fadeScalar = if (fadeInRemainingFrames > 0) {
                val totalFade = (sampleRate * 0.025f).coerceAtLeast(32f)
                val progress = 1f - (fadeInRemainingFrames / totalFade)
                fadeInRemainingFrames--
                progress.coerceIn(0f, 1f)
            } else {
                1f
            }

            if (channels == 2 && (hasSpatial || hasDubEcho)) {
                val rawL = readSampleNormalized(inputBuffer, isFloat) * totalGain
                val rawR = readSampleNormalized(inputBuffer, isFloat) * totalGain
                var fL = processChannelFilters(0, rawL, snapshot.eqEnabled, hasCrossmixFilter, hasVocalDuck)
                var fR = processChannelFilters(1, rawR, snapshot.eqEnabled, hasCrossmixFilter, hasVocalDuck)
                if (hasSpatial) {
                    val mid = 0.5f * (fL + fR)
                    val side = 0.5f * (fL - fR) * width
                    fL = mid + side
                    fR = mid - side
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
            } else {
                for (ch in 0 until channels) {
                    val raw = readSampleNormalized(inputBuffer, isFloat) * totalGain
                    var processed = processChannelFilters(ch, raw, snapshot.eqEnabled, hasCrossmixFilter, hasVocalDuck)
                    if (hasDubEcho && ch == 0) {
                        processDubEchoStereo(processed, processed)
                        processed = echoOutL
                    }
                    val outSample = softLimit(processed * fadeScalar)
                    writeSampleNormalized(out, outSample, isFloat)
                    outSquareSum += outSample * outSample
                }
            }
        }

        out.flip()
        val processedRms = sqrt((outSquareSum / (frameCount * channels)).coerceAtLeast(0.0)).toFloat()
        emitMeter(processedRms, frameCount, sampleRate)
    }

    override fun onFlush() {
        resetFiltersState()
        resetEchoState()
        silentFrameRun = 0
        skippingSilence = false
        fadeInRemainingFrames = 0
    }

    override fun onReset() {
        resetFiltersState()
        resetEchoState()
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
    }

    private fun resetEchoState() {
        echoRing?.fill(0f)
        echoWriteFrame = 0
        echoLpL = 0f
        echoLpR = 0f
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

    private companion object {
        const val Q_DEFAULT = 1.41
        const val SILENCE_RMS_THRESHOLD = 0.0045f
    }
}
