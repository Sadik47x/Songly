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
}
