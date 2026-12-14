package com.songly.music.playback

import com.songly.music.core.model.AudioSourceType
import com.songly.music.core.model.CrossmixMode
import com.songly.music.core.model.RepeatMode
import com.songly.music.core.model.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QueueManagerTest {

    private fun track(id: String) = Track(
        id = id,
        title = "Track $id",
        artist = "Artist",
        sourceType = AudioSourceType.LOCAL,
        sourceUri = "content://media/$id"
    )

    @Test
    fun `shuffle keeps active track at index 0 and restores original order`() {
        val manager = QueueManager()
        val list = listOf(track("1"), track("2"), track("3"), track("4"))
        manager.setQueue(list, startIndex = 2)

        assertTrue(manager.toggleShuffle())
        assertEquals("3", manager.state.value.currentTrack?.id)
        assertEquals(0, manager.state.value.currentIndex)
        assertEquals(4, manager.state.value.tracks.size)

        assertFalse(manager.toggleShuffle())
        assertEquals(list.map { it.id }, manager.state.value.tracks.map { it.id })
        assertEquals("3", manager.state.value.currentTrack?.id)
        assertEquals(2, manager.state.value.currentIndex)
    }

    @Test
    fun `snapshot save and restore preserves queue state`() {
        val manager = QueueManager()
        val list = listOf(track("a"), track("b"))
        manager.setQueue(list, startIndex = 1)
        manager.cycleRepeat()
        manager.saveSnapshot()

        manager.setQueue(listOf(track("flow_1")), startIndex = 0)
        assertEquals("flow_1", manager.state.value.currentTrack?.id)

        val restored = manager.restoreSnapshot()
        assertEquals(2, restored?.tracks?.size)
        assertEquals("b", manager.state.value.currentTrack?.id)
        assertEquals(RepeatMode.ALL, manager.state.value.repeatMode)
    }

    @Test
    fun `crossmix equal power curves stay within valid gain bounds`() {
        val mid = CrossmixMath.gainsAt(CrossmixMode.SMOOTH_BLEND, 0.5f)
        val power = mid.outgoing * mid.outgoing + mid.incoming * mid.incoming
        assertEquals(1.0f, power, 0.001f)
    }

    @Test
    fun `appendTracks deduplicates existing ids normalized keys and excluded songs`() {
        val manager = QueueManager()
        val seed = track("1")
        manager.setQueue(listOf(seed), startIndex = 0)

        val duplicateById = track("1")
        val duplicateByKey = Track(
            id = "yt_dup",
            title = "  track 1 ",
            artist = "ARTIST",
            sourceType = AudioSourceType.YOUTUBE_MUSIC,
            sourceUri = "yt_dup"
        )
        val blocked = Track(
            id = "blocked_1",
            title = "Skip Me",
            artist = "Blocked Artist",
            sourceType = AudioSourceType.YOUTUBE_MUSIC,
            sourceUri = "blocked_1"
        )
        val freshA = track("2")
        val freshB = track("3")

        val added = manager.appendTracks(
            candidates = listOf(duplicateById, duplicateByKey, blocked, freshA, freshB, track("2")),
            excludedKeys = setOf(blocked.normalizedKey)
        )

        assertEquals(listOf("2", "3"), added.map { it.id })
        assertEquals(listOf("1", "2", "3"), manager.state.value.tracks.map { it.id })
        assertEquals(0, manager.state.value.currentIndex)
    }

    @Test
    fun `moveItem reorders tracks and keeps active playing index synchronized`() {
        val manager = QueueManager()
        val list = listOf(track("1"), track("2"), track("3"), track("4"))
        manager.setQueue(list, startIndex = 1) // currently playing "2"

        // Move track below current above current ("4" -> index 0)
        manager.moveItem(fromIndex = 3, toIndex = 0)
        assertEquals(listOf("4", "1", "2", "3"), manager.state.value.tracks.map { it.id })
        assertEquals(2, manager.state.value.currentIndex)
        assertEquals("2", manager.state.value.currentTrack?.id)

        // Drag currently playing track ("2" from index 2 -> index 3)
        manager.moveItem(fromIndex = 2, toIndex = 3)
        assertEquals(listOf("4", "1", "3", "2"), manager.state.value.tracks.map { it.id })
        assertEquals(3, manager.state.value.currentIndex)
        assertEquals("2", manager.state.value.currentTrack?.id)
    }
}
