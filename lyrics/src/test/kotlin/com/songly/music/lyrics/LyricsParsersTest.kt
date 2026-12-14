package com.songly.music.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsParsersTest {

    @Test
    fun `parseTtml extracts paragraph and word-level timings`() {
        val sample = """
            <tt xmlns="http://www.w3.org/ns/ttml">
              <body>
                <div>
                  <p begin="0:27.440" end="0:29.005">
                    <span begin="0:27.440" end="0:27.800">I've </span>
                    <span begin="0:27.800" end="0:28.300">been </span>
                    <span begin="0:28.300" end="0:29.005">waiting</span>
                  </p>
                </div>
              </body>
            </tt>
        """.trimIndent()

        val doc = LyricsParsers.parseTtml(sample, trackId = "yt_1", providerName = "Unison")
        assertNotNull(doc)
        assertTrue(doc!!.isSynced)
        assertEquals(1, doc.lines.size)
        assertEquals("I've been waiting", doc.lines[0].text)
        assertEquals(27_440L, doc.lines[0].startMs)
        assertEquals(3, doc.lines[0].words.size)
        assertEquals(27_800L, doc.lines[0].words[1].startMs)
    }

    @Test
    fun `parseLrc handles multi-timestamp and enhanced word tags`() {
        val sample = """
            [ti:Test]
            [00:10.50][00:40.00]Simple chorus line
            [00:15.00]<00:15.00>Hello <00:15.50>world
        """.trimIndent()

        val doc = LyricsParsers.parseLrc(sample, trackId = "t2", providerName = "LrcLib")
        assertNotNull(doc)
        assertEquals(3, doc!!.lines.size)
        assertEquals(10_500L, doc.lines[0].startMs)
        assertEquals(15_000L, doc.lines[1].startMs)
        assertEquals(2, doc.lines[1].words.size)
        assertEquals("Hello world", doc.lines[1].text)
        assertEquals(40_000L, doc.lines[2].startMs)
    }

    @Test
    fun `LyricsSyncEngine computes active line with offset and word progress`() {
        val sample = """
            [00:10.00]<00:10.00>One <00:11.00>Two
            [00:20.00]Second line
        """.trimIndent()
        val doc = LyricsParsers.parseLrc(sample, trackId = "t3", providerName = "LrcLib")!!

        val frame = LyricsSyncEngine.computeFrame(doc, positionMs = 10_000L, offsetMs = 500L)
        assertEquals(0, frame.activeLineIndex)
        assertEquals(1, frame.nextLineIndex)
        assertEquals(0.5f, LyricsSyncEngine.wordProgress(frame.activeLine!!, 0, frame.effectivePositionMs), 0.01f)
    }
}
