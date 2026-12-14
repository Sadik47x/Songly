package com.songly.music.playback

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BeatBpmTrackerTest {

    @Test
    fun `detects 120 bpm synthetic low-band kick pulse train`() {
        val tracker = BeatBpmTracker()
        val sampleRate = 44_100
        val totalSeconds = 5
        val totalSamples = sampleRate * totalSeconds
        val beatIntervalSamples = sampleRate / 2 // 500ms -> 120 BPM

        for (i in 0 until totalSamples) {
            val phaseInBeat = i % beatIntervalSamples
            val tSec = phaseInBeat.toDouble() / sampleRate.toDouble()
            // Damped 95Hz kick impulse decaying cleanly over ~90ms
            val kick = if (tSec < 0.14) {
                (0.85 * exp(-tSec * 28.0) * sin(2.0 * PI * 95.0 * tSec)).toFloat()
            } else {
                0f
            }
            val nowMs = (i * 1_000L) / sampleRate
            tracker.feedLowBandSample(kick, sampleRate, nowMs)
        }

        val bpm = tracker.detectedBpm
        assertTrue("Expected ~120 BPM, got $bpm", bpm in 116f..124f)
        assertTrue(
            "Expected downbeat prediction window on next 500ms beat",
            tracker.isOnBeatWindow(tracker.lastBeatRealtimeMs + 500L, windowMs = 90L)
        )
    }

    @Test
    fun `computeTempoMatch aligns close tempos and octave multiples cleanly`() {
        val close = BeatBpmTracker.computeTempoMatch(120f, 125f)
        assertTrue(close.canBeatMatch)
        assertEquals(0.96f, close.initialSpeed, 0.005f)

        val octave = BeatBpmTracker.computeTempoMatch(64f, 128f)
        assertTrue(octave.canBeatMatch)
        assertEquals(1.0f, octave.initialSpeed, 0.005f)
    }

    @Test
    fun `computeTempoMatch rejects extreme tempo clashes for echo drop fallback`() {
        val clash = BeatBpmTracker.computeTempoMatch(88f, 136f)
        assertFalse(clash.canBeatMatch)
        assertEquals(1f, clash.initialSpeed, 0.001f)

        val unknown = BeatBpmTracker.computeTempoMatch(0f, 124f)
        assertFalse(unknown.canBeatMatch)
    }
}
