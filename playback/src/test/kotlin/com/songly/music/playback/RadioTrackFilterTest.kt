package com.songly.music.playback

import com.songly.music.core.model.AudioSourceType
import com.songly.music.core.model.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class RadioTrackFilterTest {

    private fun ytTrack(id: String, title: String, artist: String = "Arijit Singh", durationMs: Long = 220_000L) =
        Track(
            id = id,
            title = title,
            artist = artist,
            durationMs = durationMs,
            sourceType = AudioSourceType.YOUTUBE_MUSIC,
            sourceUri = id
        )

    @Test
    fun `filterCandidates drops slowed reverb ringtone and jukebox spam when seed is normal song`() {
        val seed = ytTrack("yt_seed", "Kesariya")
        val candidates = listOf(
            ytTrack("yt_seed", "Kesariya"),
            ytTrack("yt_1", "Apna Bana Le"),
            ytTrack("yt_2", "Kesariya (Slowed + Reverb)"),
            ytTrack("yt_3", "Malang Sajna", "Sachet Tandon • 18M views • 400K likes"),
            ytTrack("yt_4", "Best Arijit Audio Jukebox"),
            ytTrack("yt_5", "Kesariya Ringtone"),
            ytTrack("yt_6", "Tainu Khabar Nahi"),
            ytTrack("yt_7", "Main Rang Sharbaton Ka"),
            ytTrack("yt_8", "Shayad")
        )

        val filtered = RadioTrackFilter.filterCandidates(seed, candidates)
        val titles = filtered.map { it.title }
        assertEquals(
            listOf("Apna Bana Le", "Malang Sajna", "Tainu Khabar Nahi", "Main Rang Sharbaton Ka", "Shayad"),
            titles
        )
        assertEquals("Sachet Tandon", filtered[1].artist)
        assertFalse(titles.any { it.contains("Slowed") || it.contains("Ringtone") || it.contains("Jukebox") })
    }

    @Test
    fun `filterCandidates keeps slowed edits when seed itself is slowed`() {
        val seed = ytTrack("yt_seed", "Pasoori (Slowed + Reverb)")
        val candidates = listOf(
            ytTrack("yt_1", "Excuses (Slowed & Reverb)"),
            ytTrack("yt_2", "Iraaday")
        )

        val filtered = RadioTrackFilter.filterCandidates(seed, candidates, minimumPreferredCount = 1)
        assertEquals(listOf("yt_1", "yt_2"), filtered.map { it.id })
    }
}
