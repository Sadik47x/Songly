package com.songly.music.playback

import com.songly.music.core.model.CrossmixMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CrossmixMathTest {

    @Test
    fun `all crossmix modes start at full outgoing zero incoming and end swapped`() {
        CrossmixMode.entries.filter { it != CrossmixMode.OFF }.forEach { mode ->
            val start = CrossmixMath.gainsAt(mode, 0f)
            assertEquals("$mode start outgoing", 1f, start.outgoing, 0.001f)
            assertEquals("$mode start incoming", 0f, start.incoming, 0.001f)

            val end = CrossmixMath.gainsAt(mode, 1f)
            assertEquals("$mode end outgoing", 0f, end.outgoing, 0.001f)
            assertEquals("$mode end incoming", 1f, end.incoming, 0.001f)

            val mid = CrossmixMath.gainsAt(mode, 0.5f)
            assertTrue("$mode mid outgoing > 0", mid.outgoing > 0.25f)
            assertTrue("$mode mid incoming > 0", mid.incoming > 0.25f)
        }
    }

    @Test
    fun `off mode holds full outgoing until end`() {
        val almostEnd = CrossmixMath.gainsAt(CrossmixMode.OFF, 0.99f)
        assertEquals(1f, almostEnd.outgoing, 0.001f)
        assertEquals(0f, almostEnd.incoming, 0.001f)
    }

    @Test
    fun `fx crossmix modes maintain non-clipping dual-deck headroom across sweep`() {
        listOf(
            CrossmixMode.BASS_SWAP,
            CrossmixMode.DJ_PRO_MIX,
            CrossmixMode.ECHO_DROP,
            CrossmixMode.FILTER_SWEEP,
            CrossmixMode.CHILL_DROP
        ).forEach { mode ->
            for (step in 0..20) {
                val t = step / 20f
                val gains = CrossmixMath.gainsAt(mode, t)
                val sum = gains.outgoing + gains.incoming
                assertTrue("$mode headroom exceeded at t=$t (sum=$sum)", sum <= 1.005f)
            }
        }
    }
}
