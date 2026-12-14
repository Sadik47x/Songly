package com.songly.music.playback

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Lightweight, allocation-free low-band onset & autocorrelation BPM detector running on 50Hz (~20ms)
 * kick-energy hops from [SonglyDspAudioProcessor].
 */
class BeatBpmTracker {

    data class TempoMatchPlan(
        val canBeatMatch: Boolean,
        val initialSpeed: Float,
        val targetBpm: Float
    )

    private val ring = FloatArray(HISTORY_HOPS)
    private var ringPos = 0
    private var totalHops = 0
    private var samplesAccumulated = 0
    private var lpSample = 0.0f
    private var hopSumSq = 0.0
    private var prevHopRms = 0f
    private var fluxMean = 0.01f

    @Volatile
    var detectedBpm: Float = 0f
        private set

    @Volatile
    var lastBeatRealtimeMs: Long = 0L
        private set

    fun feedLowBandSample(monoSample: Float, sampleRate: Int, nowRealtimeMs: Long) {
        // Simple 1-pole LPF isolating ~40..170Hz kick & bass energy cleanly
        val alpha = if (sampleRate > 0) (1_050f / sampleRate.toFloat()).coerceIn(0.012f, 0.06f) else 0.025f
        lpSample += alpha * (monoSample - lpSample)
        hopSumSq += (lpSample * lpSample).toDouble()
        samplesAccumulated += 1

        val samplesPerHop = (sampleRate / HOP_RATE_HZ).coerceAtLeast(256)
        if (samplesAccumulated >= samplesPerHop) {
            val rms = kotlin.math.sqrt(hopSumSq / samplesAccumulated).toFloat()
            val flux = max(0f, rms - prevHopRms * 0.85f)
            prevHopRms = rms

            ring[ringPos] = flux
            ringPos = (ringPos + 1) % HISTORY_HOPS
            totalHops += 1

            fluxMean = fluxMean * 0.94f + flux * 0.06f
            if (flux > max(fluxMean * 1.65f, 0.008f) && (nowRealtimeMs - lastBeatRealtimeMs) >= 270L) {
                lastBeatRealtimeMs = nowRealtimeMs
            }

            if (totalHops >= MIN_HOPS_FOR_BPM && totalHops % ESTIMATE_EVERY_HOPS == 0) {
                estimateTempoFromFlux()
            }

            samplesAccumulated = 0
            hopSumSq = 0.0
        }
    }

    fun isOnBeatWindow(nowRealtimeMs: Long, windowMs: Long = 110L): Boolean {
        val last = lastBeatRealtimeMs
        if (last <= 0L) return false
        val bpm = detectedBpm
        if ((nowRealtimeMs - last) <= windowMs) return true
        if (bpm in 70f..170f) {
            val beatMs = (60_000f / bpm)
            val elapsed = (nowRealtimeMs - last).toFloat()
            val mod = elapsed % beatMs
            return mod <= windowMs || (beatMs - mod) <= windowMs
        }
        return false
    }

    fun reset() {
        ring.fill(0f)
        ringPos = 0
        totalHops = 0
        samplesAccumulated = 0
        lpSample = 0f
        hopSumSq = 0.0
        prevHopRms = 0f
        fluxMean = 0.01f
        detectedBpm = 0f
        lastBeatRealtimeMs = 0L
    }

    private fun estimateTempoFromFlux() {
        val count = minOf(totalHops, HISTORY_HOPS)
        val ordered = FloatArray(count)
        val start = if (totalHops >= HISTORY_HOPS) ringPos else 0
        for (i in 0 until count) {
            ordered[i] = ring[(start + i) % HISTORY_HOPS]
        }

        // Lags 18..40 at 50Hz => 75..166.7 BPM
        var bestLag = -1
        var bestScore = -1.0
        for (lag in 18..40) {
            var corr = 0.0
            val pairs = count - lag
            if (pairs <= 10) continue
            for (i in lag until count) {
                corr += ordered[i].toDouble() * ordered[i - lag].toDouble()
            }
            val norm = corr / pairs.toDouble()
            // Subtle preference for 95..138 BPM natural dance/pop zone over half/double-time artifacts
            val candidateBpm = (HOP_RATE_HZ * 60f) / lag.toFloat()
            val prior = if (candidateBpm in 92f..138f) 1.08 else 1.0
            val weighted = norm * prior
            if (weighted > bestScore) {
                bestScore = weighted
                bestLag = lag
            }
        }
        if (bestLag > 0 && bestScore > 1e-6) {
            var rawBpm = (HOP_RATE_HZ * 60f) / bestLag.toFloat()
            while (rawBpm < 80f) rawBpm *= 2f
            while (rawBpm > 158f) rawBpm /= 2f
            detectedBpm = if (detectedBpm <= 0f) {
                rawBpm.roundToInt().toFloat()
            } else {
                ((detectedBpm * 0.65f + rawBpm * 0.35f)).roundToInt().toFloat()
            }
        }
    }

    companion object {
        private const val HOP_RATE_HZ = 50
        private const val HISTORY_HOPS = 200 // 4 seconds
        private const val MIN_HOPS_FOR_BPM = 110 // ~2.2 seconds
        private const val ESTIMATE_EVERY_HOPS = 10 // every ~200ms

        /**
         * Resolves harmonic octaves (e.g., 64 vs 128 BPM) and determines if a safe pitch-locked
         * speed stretch (+/- 8%) aligns beats cleanly, or whether Echo-Out Drop should be used instead.
         */
        fun computeTempoMatch(outgoingBpm: Float, incomingBpm: Float): TempoMatchPlan {
            if (outgoingBpm !in 60f..190f || incomingBpm !in 60f..190f) {
                return TempoMatchPlan(canBeatMatch = false, initialSpeed = 1f, targetBpm = outgoingBpm)
            }
            val octaves = listOf(incomingBpm, incomingBpm * 2f, incomingBpm / 2f)
                .filter { it in 60f..190f }
            val closestIn = octaves.minByOrNull { abs(it - outgoingBpm) } ?: incomingBpm
            val ratio = (outgoingBpm / closestIn)
            return if (ratio in 0.92f..1.08f) {
                TempoMatchPlan(
                    canBeatMatch = true,
                    initialSpeed = ratio.coerceIn(0.92f, 1.08f),
                    targetBpm = outgoingBpm
                )
            } else {
                TempoMatchPlan(canBeatMatch = false, initialSpeed = 1f, targetBpm = incomingBpm)
            }
        }
    }
}
