package com.songly.music.playback

import com.songly.music.core.model.AudioSourceType
import org.junit.Assert.assertEquals
import org.junit.Test

class UriInferenceTest {

    @Test
    fun `inferTrackFromUri maps all SONGLY schemes accurately`() {
        val yt = UniversalPlaybackResolver.inferTrackFromUri("songly://yt/4NRXx6U8ABQ")
        val saavn = UniversalPlaybackResolver.inferTrackFromUri("songly://saavn/abc123")
        val mono = UniversalPlaybackResolver.inferTrackFromUri("songly://mono/9988")
        val navi = UniversalPlaybackResolver.inferTrackFromUri("songly://navidrome/track42")
        val addon = UniversalPlaybackResolver.inferTrackFromUri("songly://addon/srv1/item9")
        val match = UniversalPlaybackResolver.inferTrackFromUri("songly://match/in_12345")
        val local = UniversalPlaybackResolver.inferTrackFromUri("content://media/external/audio/media/5")

        assertEquals(AudioSourceType.YOUTUBE_MUSIC, yt.sourceType)
        assertEquals("yt_4NRXx6U8ABQ", yt.id)

        assertEquals(AudioSourceType.YOUTUBE_MUSIC, match.sourceType)
        assertEquals("match_in_12345", match.id)
        assertEquals("songly://match/in_12345", match.sourceUri)

        assertEquals(AudioSourceType.JIOSAAVN, saavn.sourceType)
        assertEquals("saavn_abc123", saavn.id)

        assertEquals(AudioSourceType.MONOCHROME, mono.sourceType)
        assertEquals("mono_9988", mono.id)

        assertEquals(AudioSourceType.NAVIDROME, navi.sourceType)
        assertEquals("navi_track42", navi.id)

        assertEquals(AudioSourceType.PLUGIN, addon.sourceType)
        assertEquals("ext_srv1_item9", addon.id)

        assertEquals(AudioSourceType.LOCAL, local.sourceType)
    }
}
