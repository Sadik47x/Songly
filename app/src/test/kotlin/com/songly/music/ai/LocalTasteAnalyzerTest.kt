package com.songly.music.ai

import com.songly.music.core.database.entity.PlayEventEntity
import com.songly.music.core.database.entity.TrackStatsEntity
import com.songly.music.core.model.AudioSourceType
import com.songly.music.core.model.Track
import java.util.Calendar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalTasteAnalyzerTest {

    private fun track(id: String, title: String, artist: String, src: AudioSourceType = AudioSourceType.JIOSAAVN) = Track(
        id = id,
        title = title,
        artist = artist,
        sourceType = src,
        sourceUri = "songly://$id"
    )

    @Test
    fun `analyze ranks top artists tracks computes loyalty and filters exclusions`() {
        val tracks = listOf(
            track("1", "Kesariya", "Arijit Singh"),
            track("2", "Apna Bana Le", "Arijit Singh"),
            track("3", "Blinding Lights", "The Weeknd", AudioSourceType.YOUTUBE_MUSIC),
            track("4", "Hidden Song", "Excluded Artist")
        )
        val stats = listOf(
            TrackStatsEntity(tracks[0].normalizedKey, "1", playCount = 12, skipCount = 1, totalListenedMs = 45 * 60_000L, lastPlayedAtMs = 1000L),
            TrackStatsEntity(tracks[1].normalizedKey, "2", playCount = 7, skipCount = 0, totalListenedMs = 25 * 60_000L, lastPlayedAtMs = 1000L),
            TrackStatsEntity(tracks[2].normalizedKey, "3", playCount = 4, skipCount = 1, totalListenedMs = 14 * 60_000L, lastPlayedAtMs = 1000L),
            TrackStatsEntity(tracks[3].normalizedKey, "4", playCount = 20, skipCount = 0, totalListenedMs = 80 * 60_000L, lastPlayedAtMs = 1000L)
        )
        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 23)
        }
        val lateNightTs = cal.timeInMillis
        val events = listOf(
            PlayEventEntity(1, "1", lateNightTs, 240_000L, completed = true),
            PlayEventEntity(2, "2", lateNightTs, 220_000L, completed = true),
            PlayEventEntity(3, "3", lateNightTs, 200_000L, completed = true),
            PlayEventEntity(4, "1", lateNightTs, 15_000L, completed = false)
        )

        val summary = LocalTasteAnalyzer.analyze(
            tracks = tracks,
            stats = stats,
            events = events,
            excludedKeys = setOf(tracks[3].normalizedKey)
        )

        assertEquals(84L, summary.totalMinutesListened)
        assertEquals(23, summary.totalPlays)
        assertEquals(75, summary.loyaltyPercent)
        assertEquals("Midnight Voyager", summary.personaTitle)
        assertEquals("Arijit Singh", summary.topArtists.first().artist)
        assertEquals("Kesariya", summary.topTracks.first().track.title)
        assertFalse(summary.topTracks.any { it.track.id == "4" })
        assertTrue(summary.sourceBreakdown.any { it.label == "Mars 320k" })
    }

    @Test
    fun `MoodIntentParser weaves favorite artist into contextual weather prompt`() {
        val parsed = MoodIntentParser.parse("Rainy midnight drive", topArtists = listOf("Arijit Singh", "Pritam"))
        assertEquals("Rainy Day Acoustic & Soul", parsed.title)
        assertTrue(parsed.subtitle.contains("Arijit Singh"))
        assertTrue(parsed.searchQueries.any { it.contains("Arijit Singh") })
    }

    @Test
    fun `exact plays ignore short skips and preserve accurate seconds under 1 min`() {
        val t1 = track("t1", "Song One", "Artist One")
        val t2 = track("t2", "Skipped Song", "Artist Two")
        val stats = listOf(
            TrackStatsEntity(t1.normalizedKey, "t1", playCount = 0, skipCount = 1, totalListenedMs = 18_000L, lastPlayedAtMs = 1000L),
            TrackStatsEntity(t2.normalizedKey, "t2", playCount = 0, skipCount = 1, totalListenedMs = 12_000L, lastPlayedAtMs = 1000L)
        )
        val events = listOf(
            PlayEventEntity(1, "t1", 1000L, 18_000L, completed = false),
            PlayEventEntity(2, "t2", 2000L, 12_000L, completed = false)
        )
        val summary = LocalTasteAnalyzer.analyze(
            tracks = listOf(t1, t2),
            stats = stats,
            events = events,
            excludedKeys = emptySet()
        )
        assertEquals(0, summary.totalPlays)
        assertEquals(30L, summary.totalListenedSeconds)
        assertEquals(1L, summary.totalMinutesListened)
        assertEquals(2, summary.uniqueTracksCount)
    }
}
