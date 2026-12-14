package com.songly.music.playback

import androidx.media3.common.C
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChunkedStreamDataSourceTest {

    @Test
    fun `extractClen parses content length from googlevideo URL`() {
        val url = "https://rr1---sn.googlevideo.com/videoplayback?expire=1234&clen=4274783&itag=251"
        assertEquals(4274783L, ChunkedStreamDataSource.extractClen(url))
        assertNull(ChunkedStreamDataSource.extractClen("https://aac.saavncdn.com/song_320.mp4"))
    }

    @Test
    fun `planChunkOffsets splits unbounded request into bounded chunks`() {
        val chunks = ChunkedStreamDataSource.planChunkOffsets(
            totalBytes = 1000L,
            startPosition = 0L,
            requestedLength = C.LENGTH_UNSET.toLong(),
            chunkBytes = 400L
        )
        assertEquals(listOf(0L to 400L, 400L to 400L, 800L to 200L), chunks)
    }
}
