package com.songly.music.core.model

import org.junit.Assert.assertEquals
import org.junit.Test

class TrackTest {

    @Test
    fun `normalizedKey trims and lowercases title and artist`() {
        val track = Track(
            id = "yt_123",
            title = "  Blinding Lights ",
            artist = " The Weeknd ",
            durationMs = 200_040L,
            sourceType = AudioSourceType.YOUTUBE_MUSIC,
            sourceUri = "songly://yt/123"
        )
        assertEquals("blinding lights|the weeknd", track.normalizedKey)
        assertEquals("3:20", track.formattedDuration)
    }

    @Test
    fun `formattedDuration pads seconds and clamps zero`() {
        val zeroTrack = Track(
            id = "1",
            title = "Intro",
            artist = "Artist",
            durationMs = 0L,
            sourceType = AudioSourceType.LOCAL,
            sourceUri = "content://media/1"
        )
        val shortTrack = zeroTrack.copy(durationMs = 65_000L)

        assertEquals("0:00", zeroTrack.formattedDuration)
        assertEquals("1:05", shortTrack.formattedDuration)
    }

    @Test
    fun `chartRegions resolves auto and explicit region codes cleanly`() {
        assertEquals("IN", ChartRegions.resolveEffectiveCode("AUTO", "in"))
        assertEquals("IN", ChartRegions.resolveEffectiveCode("", "zz"))
        assertEquals("US", ChartRegions.resolveEffectiveCode("us", "IN"))
        assertEquals("GLOBAL", ChartRegions.resolveEffectiveCode("global", "IN"))
        assertEquals("Bangladesh", ChartRegions.find("BD").displayName)
    }

    @Test
    fun `artworkUrlUpgrader rewrites Google, MZStatic, Saavn, and ytimg URLs cleanly`() {
        assertEquals(
            "https://lh3.googleusercontent.com/abc=w1200-h1200-l95-rj",
            ArtworkUrlUpgrader.upgrade("https://lh3.googleusercontent.com/abc=w226-h226-l90-rj")
        )
        assertEquals(
            "https://is1-ssl.mzstatic.com/image/thumb/100x100bb/1200x1200bb.jpg",
            ArtworkUrlUpgrader.upgrade("https://is1-ssl.mzstatic.com/image/thumb/100x100bb/100x100bb.jpg")
        )
        assertEquals(
            "https://c.saavncdn.com/123/song_500x500.jpg",
            ArtworkUrlUpgrader.upgrade("https://c.saavncdn.com/123/song_150x150.jpg")
        )
        val ytCandidates = ArtworkUrlUpgrader.candidateUrls("https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg")
        assertEquals("https://i.ytimg.com/vi/dQw4w9WgXcQ/maxresdefault.jpg", ytCandidates[0])
        assertEquals("https://i.ytimg.com/vi/dQw4w9WgXcQ/hq720.jpg", ytCandidates[1])
        assertEquals("https://i.ytimg.com/vi/dQw4w9WgXcQ/sddefault.jpg", ytCandidates[2])
        assertEquals("https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg", ytCandidates[3])
    }
}
