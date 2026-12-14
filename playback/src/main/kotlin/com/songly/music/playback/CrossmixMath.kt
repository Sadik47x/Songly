package com.songly.music.playback

import com.songly.music.core.model.CrossmixMode
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

/**
 * Pure math helpers for Smart DJ / Crossmix transition envelopes.
 */
object CrossmixMath {

    data class GainPair(
        val outgoing: Float,
        val incoming: Float
    )

    /**
     * Computes outgoing and incoming gain in 0f..1f for normalized transition progress [t].
     * Preserves exact equal-power trigonometry for [CrossmixMode.SMOOTH_BLEND], and shapes
     * multi-band/FX curves cleanly for overlap mixing.
     */
    fun gainsAt(mode: CrossmixMode, t: Float): GainPair {
        val p = t.coerceIn(0f, 1f)
        return when (mode) {
            CrossmixMode.OFF -> GainPair(
                outgoing = if (p < 1f) 1f else 0f,
                incoming = if (p < 1f) 0f else 1f
            )
            CrossmixMode.SMOOTH_BLEND -> GainPair(
                outgoing = cos(p * (PI / 2.0)).toFloat().coerceIn(0f, 1f),
                incoming = sin(p * (PI / 2.0)).toFloat().coerceIn(0f, 1f)
            )
            CrossmixMode.BASS_SWAP -> applyMixHeadroom(
                GainPair(
                    outgoing = (1f - p.pow(1.35f)).coerceIn(0f, 1f),
                    incoming = p.pow(0.70f).coerceIn(0f, 1f)
                ),
                p
            )
            CrossmixMode.DJ_PRO_MIX -> {
                val outG = if (p < 0.85f) cos((p / 0.85f) * (PI / 2.0)).toFloat() else 0f
                val inG = if (p < 0.12f) {
                    (p / 0.12f) * 0.28f
                } else {
                    0.28f + 0.72f * ((p - 0.12f) / 0.88f).pow(0.65f)
                }
                applyMixHeadroom(
                    GainPair(
                        outgoing = outG.coerceIn(0f, 1f),
                        incoming = inG.coerceIn(0f, 1f)
                    ),
                    p
                )
            }
            CrossmixMode.ECHO_DROP -> {
                val outTail = if (p < 0.92f) (1f - (p / 0.92f).pow(1.65f)) else 0f
                val inDrop = if (p < 0.36f) {
                    0.18f * (p / 0.36f)
                } else {
                    0.18f + 0.82f * ((p - 0.36f) / 0.64f).pow(0.55f)
                }
                applyMixHeadroom(
                    GainPair(
                        outgoing = outTail.coerceIn(0f, 1f),
                        incoming = inDrop.coerceIn(0f, 1f)
                    ),
                    p
                )
            }
            CrossmixMode.FILTER_SWEEP -> applyMixHeadroom(
                GainPair(
                    outgoing = cos(p * (PI / 2.0)).toFloat().coerceIn(0f, 1f),
                    incoming = p.pow(0.60f).coerceIn(0f, 1f)
                ),
                p
            )
            CrossmixMode.CHILL_DROP -> GainPair(
                outgoing = (1f - p).pow(1.25f).coerceIn(0f, 1f),
                incoming = p.pow(1.25f).coerceIn(0f, 1f)
            )
        }
    }

    private fun applyMixHeadroom(raw: GainPair, p: Float): GainPair {
        val sum = raw.outgoing + raw.incoming
        if (sum <= 0.98f) return raw
        val overlapBell = 4f * p * (1f - p)
        val targetCeiling = 1f - 0.04f * overlapBell
        if (sum <= targetCeiling) return raw
        val scale = targetCeiling / sum
        return GainPair(
            outgoing = (raw.outgoing * scale).coerceIn(0f, 1f),
            incoming = (raw.incoming * scale).coerceIn(0f, 1f)
        )
    }
}
