package com.songly.music.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoCutMixMathTest {

    @Test
    fun `short tracks start cleanly at 0ms without skipping intro`() {
        val entry = AutoCutMixMath.computeHookEntryMs(durationMs = 50_000L, sliceDurationMs = 45_000L)
        assertEquals(0L, entry)
        assertEquals(45_000L, AutoCutMixMath.computeSegmentEndMs(50_000L, entry, 45_000L))
    }

    @Test
    fun `normal songs jump straight into hook while preserving full slice margin`() {
        val duration = 220_000L // 3:40
        val slice = 45_000L
        val entry = AutoCutMixMath.computeHookEntryMs(duration, slice)
        assertTrue(entry in 18_000L..46_000L)

        val end = AutoCutMixMath.computeSegmentEndMs(duration, entry, slice)
        assertEquals(entry + slice, end)
        assertTrue(end <= duration)
    }
}
