package com.songly.music.playback

import com.songly.music.core.model.CrossmixMode

data class AutoCutMixConfig(
    val enabled: Boolean = false,
    val sliceDurationMs: Long = 45_000L,
    val crossfadeMs: Long = 5_000L,
    val crossmixMode: CrossmixMode = CrossmixMode.DJ_PRO_MIX
)

/**
 * Pure hook-entry & highlight-cut calculator for Smart DJ Auto-Cut Mixing.
 */
object AutoCutMixMath {

    fun computeHookEntryMs(durationMs: Long, sliceDurationMs: Long): Long {
        if (durationMs <= 0L || sliceDurationMs <= 0L) return 0L
        if (durationMs <= sliceDurationMs + 18_000L) return 0L
        val raw = (durationMs * 0.22f).toLong().coerceIn(18_000L, 46_000L)
        val latestSafeStart = (durationMs - sliceDurationMs - 4_000L).coerceAtLeast(0L)
        return raw.coerceAtMost(latestSafeStart)
    }

    fun computeSegmentEndMs(durationMs: Long, entryStartMs: Long, sliceDurationMs: Long): Long {
        if (durationMs <= 0L) return 0L
        return (entryStartMs.coerceAtLeast(0L) + sliceDurationMs).coerceAtMost(durationMs)
    }
}
