package com.songly.music.playback

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * High-precision Direct Form II Transposed RBJ second-order IIR biquad filter.
 * Uses Double coefficients and state to eliminate sub-bass limit cycles at 32-64 Hz.
 */
class BiquadFilter(maxChannels: Int = 8) {

    private var b0 = 1.0
    private var b1 = 0.0
    private var b2 = 0.0
    private var a1 = 0.0
    private var a2 = 0.0

    private val z1 = DoubleArray(maxChannels)
    private val z2 = DoubleArray(maxChannels)

    @Volatile
    var isBypassed: Boolean = true
        private set

    fun configureIdentity() {
        b0 = 1.0
        b1 = 0.0
        b2 = 0.0
        a1 = 0.0
        a2 = 0.0
        isBypassed = true
        resetState()
    }

    fun configurePeaking(sampleRate: Int, centerFreqHz: Double, q: Double, gainDb: Float) {
        if (sampleRate <= 0 || abs(gainDb) < 0.05f || centerFreqHz >= sampleRate * 0.48) {
            configureIdentity()
            return
        }
        val a = 10.0.pow(gainDb / 40.0)
        val omega = 2.0 * PI * centerFreqHz / sampleRate
        val sn = sin(omega)
        val cs = cos(omega)
        val alpha = sn / (2.0 * q.coerceAtLeast(0.1))

        val rawB0 = 1.0 + alpha * a
        val rawB1 = -2.0 * cs
        val rawB2 = 1.0 - alpha * a
        val rawA0 = 1.0 + alpha / a
        val rawA1 = -2.0 * cs
        val rawA2 = 1.0 - alpha / a

        setNormalized(rawB0, rawB1, rawB2, rawA0, rawA1, rawA2)
    }

    fun configureLowShelf(sampleRate: Int, freqHz: Double, gainDb: Float, slope: Double = 0.85) {
        if (sampleRate <= 0 || abs(gainDb) < 0.05f) {
            configureIdentity()
            return
        }
        val a = 10.0.pow(gainDb / 40.0)
        val omega = 2.0 * PI * freqHz / sampleRate
        val sn = sin(omega)
        val cs = cos(omega)
        val alpha = (sn / 2.0) * sqrt((a + 1.0 / a) * (1.0 / slope - 1.0) + 2.0)
        val beta = 2.0 * sqrt(a) * alpha

        val rawB0 = a * ((a + 1.0) - (a - 1.0) * cs + beta)
        val rawB1 = 2.0 * a * ((a - 1.0) - (a + 1.0) * cs)
        val rawB2 = a * ((a + 1.0) - (a - 1.0) * cs - beta)
        val rawA0 = (a + 1.0) + (a - 1.0) * cs + beta
        val rawA1 = -2.0 * ((a - 1.0) + (a + 1.0) * cs)
        val rawA2 = (a + 1.0) + (a - 1.0) * cs - beta

        setNormalized(rawB0, rawB1, rawB2, rawA0, rawA1, rawA2)
    }

    fun configureLowPass(sampleRate: Int, cutoffHz: Double, q: Double = 0.707) {
        if (sampleRate <= 0 || cutoffHz >= sampleRate * 0.45) {
            configureIdentity()
            return
        }
        val clamped = cutoffHz.coerceIn(40.0, sampleRate * 0.45)
        val omega = 2.0 * PI * clamped / sampleRate
        val sn = sin(omega)
        val cs = cos(omega)
        val alpha = sn / (2.0 * q)

        val rawB0 = (1.0 - cs) / 2.0
        val rawB1 = 1.0 - cs
        val rawB2 = (1.0 - cs) / 2.0
        val rawA0 = 1.0 + alpha
        val rawA1 = -2.0 * cs
        val rawA2 = 1.0 - alpha

        setNormalized(rawB0, rawB1, rawB2, rawA0, rawA1, rawA2)
    }

    fun configureHighPass(sampleRate: Int, cutoffHz: Double, q: Double = 0.707) {
        if (sampleRate <= 0 || cutoffHz <= 20.0) {
            configureIdentity()
            return
        }
        val clamped = cutoffHz.coerceIn(20.0, sampleRate * 0.45)
        val omega = 2.0 * PI * clamped / sampleRate
        val sn = sin(omega)
        val cs = cos(omega)
        val alpha = sn / (2.0 * q)

        val rawB0 = (1.0 + cs) / 2.0
        val rawB1 = -(1.0 + cs)
        val rawB2 = (1.0 + cs) / 2.0
        val rawA0 = 1.0 + alpha
        val rawA1 = -2.0 * cs
        val rawA2 = 1.0 - alpha

        setNormalized(rawB0, rawB1, rawB2, rawA0, rawA1, rawA2)
    }

    fun processSample(channel: Int, input: Float): Float {
        if (isBypassed || channel !in z1.indices) return input
        val x = input.toDouble()
        val y = b0 * x + z1[channel]
        val nextZ1 = b1 * x - a1 * y + z2[channel]
        val nextZ2 = b2 * x - a2 * y
        z1[channel] = if (abs(nextZ1) < 1e-18) 0.0 else nextZ1
        z2[channel] = if (abs(nextZ2) < 1e-18) 0.0 else nextZ2
        return y.toFloat()
    }

    fun resetState() {
        z1.fill(0.0)
        z2.fill(0.0)
    }

    private fun setNormalized(rawB0: Double, rawB1: Double, rawB2: Double, rawA0: Double, rawA1: Double, rawA2: Double) {
        if (abs(rawA0) < 1e-12) {
            configureIdentity()
            return
        }
        if (isBypassed) {
            resetState()
        }
        b0 = rawB0 / rawA0
        b1 = rawB1 / rawA0
        b2 = rawB2 / rawA0
        a1 = rawA1 / rawA0
        a2 = rawA2 / rawA0
        isBypassed = false
    }
}
