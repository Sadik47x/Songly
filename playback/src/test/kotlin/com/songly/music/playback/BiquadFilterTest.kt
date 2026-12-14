package com.songly.music.playback

import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BiquadFilterTest {

    private fun rmsOfFilteredSine(filter: BiquadFilter, freqHz: Double, sampleRate: Int = 48_000): Float {
        filter.resetState()
        val totalSamples = sampleRate / 2 // 500ms steady-state measurement
        var sumSq = 0.0
        val warmUp = sampleRate / 10
        for (n in 0 until totalSamples) {
            val sample = (0.25 * sin(2.0 * PI * freqHz * n / sampleRate)).toFloat()
            val out = filter.processSample(0, sample)
            if (n >= warmUp) {
                sumSq += out * out
            }
        }
        val measured = totalSamples - warmUp
        return sqrt(sumSq / measured).toFloat()
    }

    @Test
    fun `peaking EQ boosts target frequency while leaving distant frequencies flat`() {
        val filter = BiquadFilter()
        filter.configurePeaking(sampleRate = 48_000, centerFreqHz = 60.0, q = 1.41, gainDb = 9.0f)
        assertFalse(filter.isBypassed)

        val boosted60 = rmsOfFilteredSine(filter, 60.0)
        val unaffected8k = rmsOfFilteredSine(filter, 8_000.0)
        val rawSineRms = (0.25 / sqrt(2.0)).toFloat()

        // +9dB ~ 2.82x linear gain
        assertTrue("Expected significant boost at 60Hz, got $boosted60 vs $rawSineRms", boosted60 > rawSineRms * 2.4f)
        assertEquals(rawSineRms, unaffected8k, 0.01f)
    }

    @Test
    fun `low pass filter attenuates high frequencies cleanly during crossmix sweep`() {
        val filter = BiquadFilter()
        filter.configureLowPass(sampleRate = 48_000, cutoffHz = 800.0)

        val low150 = rmsOfFilteredSine(filter, 150.0)
        val high10k = rmsOfFilteredSine(filter, 10_000.0)
        val rawSineRms = (0.25 / sqrt(2.0)).toFloat()

        assertEquals(rawSineRms, low150, 0.015f)
        assertTrue("Expected heavy attenuation at 10kHz, got $high10k", high10k < rawSineRms * 0.05f)
    }
}
