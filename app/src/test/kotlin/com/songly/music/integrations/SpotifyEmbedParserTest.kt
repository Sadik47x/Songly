package com.songly.music.integrations

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class SpotifyEmbedParserTest {

    @Test
    fun `extractTarget supports share URLs embed URLs and uris`() {
        assertEquals(
            "playlist" to "37i9dQZF1DXcBWIGoYBM5M",
            SpotifyEmbedParser.extractTarget("https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M?si=abc123")
        )
        assertEquals(
            "album" to "4yP0hdKOZPNshxUOjY0cZj",
            SpotifyEmbedParser.extractTarget("spotify:album:4yP0hdKOZPNshxUOjY0cZj")
        )
    }

    @Test
    fun `parseEmbedHtml extracts playlist metadata and tracks cleanly`() {
        val sampleHtml = """
            <html><head><script id="__NEXT_DATA__" type="application/json">{
              "props":{"pageProps":{"state":{"data":{"entity":{
                "name":"Late Night Hindi",
                "coverArt":{"sources":[{"url":"https://i.scdn.co/image/cover.jpg"}]},
                "trackList":[
                  {"title":"Kesariya","subtitle":"Arijit Singh,\u00A0Pritam","duration":268000},
                  {"title":"Apna Bana Le","subtitle":"Sachin-Jigar","duration":261000}
                ]
              }}}}}
            }</script></head><body></body></html>
        """.trimIndent()

        val parsed = SpotifyEmbedParser.parseEmbedHtml(sampleHtml)
        assertNotNull(parsed)
        assertEquals("Late Night Hindi", parsed?.title)
        assertEquals(2, parsed?.tracks?.size)
        assertEquals("Arijit Singh, Pritam", parsed?.tracks?.first()?.artist)
        assertEquals(268000L, parsed?.tracks?.first()?.durationMs)
    }

    @Test
    fun `parsePathfinderPlaylistPage extracts totalCount artists and skips restricted items`() {
        val sampleJson = """
            {
              "data": {
                "playlistV2": {
                  "content": {
                    "totalCount": 245,
                    "items": [
                      {
                        "itemV2": {
                          "data": {
                            "name": "Tum Hi Ho",
                            "artists": { "items": [ { "profile": { "name": "Mithoon" } }, { "profile": { "name": "Arijit Singh" } } ] },
                            "trackDuration": { "totalMilliseconds": 262000 }
                          }
                        }
                      },
                      { "itemV2": { "data": { "__typename": "RestrictedContent" } } }
                    ]
                  }
                }
              }
            }
        """.trimIndent()

        val result = SpotifyEmbedParser.parsePathfinderPlaylistPage(sampleJson)
        assertNotNull(result)
        assertEquals(245, result?.first)
        assertEquals(1, result?.second?.size)
        assertEquals("Tum Hi Ho", result?.second?.first()?.title)
        assertEquals("Mithoon, Arijit Singh", result?.second?.first()?.artist)
        assertEquals(262000L, result?.second?.first()?.durationMs)
    }

    @Test
    fun `parseRestPlaylistPage and generateTotp produce valid outputs`() {
        val restJson = """
            {
              "total": 180,
              "items": [
                {
                  "track": {
                    "name": "Kun Faya Kun",
                    "artists": [ { "name": "A.R. Rahman" }, { "name": "Javed Ali" } ],
                    "duration_ms": 470000
                  }
                }
              ]
            }
        """.trimIndent()

        val parsed = SpotifyEmbedParser.parseRestPlaylistPage(restJson)
        assertNotNull(parsed)
        assertEquals(180, parsed?.first)
        assertEquals("Kun Faya Kun", parsed?.second?.first()?.title)
        assertEquals("A.R. Rahman, Javed Ali", parsed?.second?.first()?.artist)
        assertEquals(470000L, parsed?.second?.first()?.durationMs)

        val code = SpotifyEmbedParser.generateTotp("JBSWY3DPEHPK3PXP", 1_700_000_000L)
        assertEquals(6, code.length)
        assertEquals(true, code.all { it.isDigit() })
    }
}
