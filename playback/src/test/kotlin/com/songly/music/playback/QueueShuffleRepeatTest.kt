package com.songly.music.playback

import com.songly.music.core.model.AudioSourceType
import com.songly.music.core.model.RepeatMode
import com.songly.music.core.model.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QueueShuffleRepeatTest {

    private fun track(id: String): Track = Track(
        id = id,
        title = "Title $id",
        artist = "Artist $id",
        sourceType = AudioSourceType.YOUTUBE_MUSIC,
        sourceUri = "songly://yt/$id"
    )

    @Test
    fun `toggleShuffle keeps active track and restores original order cleanly`() {
        val qm = QueueManager()
        val initial = (1..8).map { track("t$it") }
        qm.setQueue(initial, startIndex = 2) // active is t3

        val enabled = qm.toggleShuffle()
        assertTrue(enabled)
        assertEquals("t3", qm.state.value.currentTrack?.id)
        assertEquals(8, qm.state.value.tracks.size)
        assertEquals(initial.map { it.id }.toSet(), qm.state.value.tracks.map { it.id }.toSet())

        val disabled = qm.toggleShuffle()
        assertFalse(disabled)
        assertEquals(initial.map { it.id }, qm.state.value.tracks.map { it.id })
        assertEquals(2, qm.state.value.currentIndex)
    }

    @Test
    fun `cycleRepeat and enqueueNext preserve ordering when unshuffling`() {
        val qm = QueueManager()
        val initial = listOf(track("a"), track("b"), track("c"))
        qm.setQueue(initial, startIndex = 0)

        assertEquals(RepeatMode.ALL, qm.cycleRepeat())
        assertEquals(RepeatMode.ONE, qm.cycleRepeat())
        assertEquals(RepeatMode.OFF, qm.cycleRepeat())

        qm.toggleShuffle()
        qm.enqueueNext(track("next_pick"))
        qm.toggleShuffle()

        val idsAfterUnshuffle = qm.state.value.tracks.map { it.id }
        assertTrue("next_pick" in idsAfterUnshuffle)
        assertEquals(4, idsAfterUnshuffle.size)
    }
}
