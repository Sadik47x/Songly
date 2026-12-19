package com.songly.music.source.innertube

import com.songly.music.core.model.AudioQualityTier
import com.songly.music.core.model.AudioSourceType
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class InnerTubeParsersTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `parseDurationMs handles mm_ss and hh_mm_ss`() {
        assertEquals(222_000L, InnerTubeParsers.parseDurationMs("3:42"))
        assertEquals(3_665_000L, InnerTubeParsers.parseDurationMs("1:01:05"))
        assertEquals(0L, InnerTubeParsers.parseDurationMs(null))
    }

    @Test
    fun `parseSearchTracks extracts track metadata from InnerTube JSON`() {
        val sample = """
            {
              "contents": {
                "tabbedSearchResultsRenderer": {
                  "tabs": [{
                    "tabRenderer": {
                      "content": {
                        "sectionListRenderer": {
                          "contents": [{
                            "musicShelfRenderer": {
                              "contents": [{
                                "musicResponsiveListItemRenderer": {
                                  "playlistItemData": { "videoId": "dQw4w9WgXcQ" },
                                  "flexColumns": [
                                    {
                                      "musicResponsiveListItemFlexColumnRenderer": {
                                        "text": { "runs": [{ "text": "Never Gonna Give You Up" }] }
                                      }
                                    },
                                    {
                                      "musicResponsiveListItemFlexColumnRenderer": {
                                        "text": {
                                          "runs": [
                                            { "text": "Song" },
                                            { "text": " • " },
                                            { "text": "Rick Astley" },
                                            { "text": " • " },
                                            { "text": "Whenever You Need Somebody" },
                                            { "text": " • " },
                                            { "text": "3:33" }
                                          ]
                                        }
                                      }
                                    }
                                  ]
                                }
                              }]
                            }
                          }]
                        }
                      }
                    }
                  }]
                }
              }
            }
        """.trimIndent()

        val tracks = InnerTubeParsers.parseSearchTracks(json.parseToJsonElement(sample), limit = 10)
        assertEquals(1, tracks.size)
        val first = tracks.first()
        assertEquals("yt_dQw4w9WgXcQ", first.id)
        assertEquals("Never Gonna Give You Up", first.title)
        assertEquals("Rick Astley", first.artist)
        assertEquals("Whenever You Need Somebody", first.album)
        assertEquals(213_000L, first.durationMs)
        assertEquals(AudioSourceType.YOUTUBE_MUSIC, first.sourceType)
    }

    @Test
    fun `extractBestAudioStream picks closest matching audio tier`() {
        val playerPayload = """
            {
              "streamingData": {
                "expiresInSeconds": "21600",
                "adaptiveFormats": [
                  { "mimeType": "video/mp4; codecs=\"avc1\"", "bitrate": 800000, "url": "https://example.com/v" },
                  { "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"", "bitrate": 128000, "contentLength": "2048000", "url": "https://example.com/a128" },
                  { "mimeType": "audio/webm; codecs=\"opus\"", "bitrate": 320000, "contentLength": "4274783", "url": "https://example.com/a320" }
                ]
              }
            }
        """.trimIndent()

        val extracted = InnerTubeParsers.extractBestAudioStreamWithLength(
            json.parseToJsonElement(playerPayload),
            qualityTier = AudioQualityTier.HIGH
        )
        assertNotNull(extracted)
        assertEquals("https://example.com/a320", extracted!!.streamInfo.streamUrl)
        assertEquals(320, extracted.streamInfo.bitrateKbps)
        assertEquals(4274783L, extracted.contentLength)
    }

    @Test
    fun `parseChartPlaylists extracts live chart playlist browseIds`() {
        val sample = """
            {
              "contents": {
                "singleColumnBrowseResultsRenderer": {
                  "tabs": [{
                    "tabRenderer": {
                      "content": {
                        "sectionListRenderer": {
                          "contents": [{
                            "musicCarouselShelfRenderer": {
                              "contents": [
                                {
                                  "musicTwoRowItemRenderer": {
                                    "title": { "runs": [{ "text": "Daily Top Music Videos - India" }] },
                                    "navigationEndpoint": {
                                      "browseEndpoint": { "browseId": "VLPL4fGSI1pDJn5oibdgJt8Hy0-dr2B7kSs2" }
                                    }
                                  }
                                },
                                {
                                  "musicTwoRowItemRenderer": {
                                    "title": { "runs": [{ "text": "Trending 20 India" }] },
                                    "navigationEndpoint": {
                                      "browseEndpoint": { "browseId": "VLOLAK5uy_lSTp1DIuzZBUyee3kDsXwPgP25WdfwB40" }
                                    }
                                  }
                                },
                                {
                                  "musicTwoRowItemRenderer": {
                                    "title": { "runs": [{ "text": "Non-playlist channel" }] },
                                    "navigationEndpoint": {
                                      "browseEndpoint": { "browseId": "UC123456" }
                                    }
                                  }
                                }
                              ]
                            }
                          }]
                        }
                      }
                    }
                  }]
                }
              }
            }
        """.trimIndent()

        val refs = InnerTubeParsers.parseChartPlaylists(json.parseToJsonElement(sample))
        assertEquals(2, refs.size)
        assertEquals("Daily Top Music Videos - India", refs[0].title)
        assertEquals("VLPL4fGSI1pDJn5oibdgJt8Hy0-dr2B7kSs2", refs[0].browseId)
        assertEquals("Trending 20 India", refs[1].title)
        assertEquals("VLOLAK5uy_lSTp1DIuzZBUyee3kDsXwPgP25WdfwB40", refs[1].browseId)
    }

    @Test
    fun `parseSearchResponse extracts Top Card and DidYouMean correction`() {
        val sample = """
            {
              "contents": {
                "tabbedSearchResultsRenderer": {
                  "tabs": [{
                    "tabRenderer": {
                      "content": {
                        "sectionListRenderer": {
                          "contents": [
                            {
                              "itemSectionRenderer": {
                                "contents": [{
                                  "didYouMeanRenderer": {
                                    "correctedQuery": { "runs": [{ "text": "arijit" }, { "text": " singh tum hi ho" }] }
                                  }
                                }]
                              }
                            },
                            {
                              "musicCardShelfRenderer": {
                                "title": { "runs": [{ "text": "Tum Hi Ho" }] },
                                "subtitle": { "runs": [{ "text": "Song" }, { "text": " • " }, { "text": "Arijit Singh" }, { "text": " • " }, { "text": "4:22" }] },
                                "onTap": { "watchEndpoint": { "videoId": "fsiPzT50ZiM" } }
                              }
                            }
                          ]
                        }
                      }
                    }
                  }]
                }
              }
            }
        """.trimIndent()

        val parsed = InnerTubeParsers.parseSearchResponse(json.parseToJsonElement(sample), limit = 10)
        assertEquals("arijit singh tum hi ho", parsed.didYouMeanQuery)
        assertEquals(1, parsed.tracks.size)
        assertEquals("yt_fsiPzT50ZiM", parsed.tracks[0].id)
        assertEquals("Tum Hi Ho", parsed.tracks[0].title)
        assertEquals("Arijit Singh", parsed.tracks[0].artist)
        assertEquals(262_000L, parsed.tracks[0].durationMs)
    }

    @Test
    fun `parseMusicSearchSuggestions extracts query hints and direct tracks`() {
        val sample = """
            {
              "contents": [{
                "searchSuggestionsSectionRenderer": {
                  "contents": [
                    {
                      "searchSuggestionRenderer": {
                        "suggestion": { "runs": [{ "text": "wo jo tha khwab sa atif aslam" }] }
                      }
                    },
                    {
                      "musicResponsiveListItemRenderer": {
                        "playlistItemData": { "videoId": "kL2UG7bNoGA" },
                        "flexColumns": [
                          { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Jaane De" }] } } },
                          { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Song" }, { "text": " • " }, { "text": "Atif Aslam" }, { "text": " • " }, { "text": "4:12" }] } } }
                        ]
                      }
                    }
                  ]
                }
              }]
            }
        """.trimIndent()

        val parsed = InnerTubeParsers.parseMusicSearchSuggestions(json.parseToJsonElement(sample))
        assertEquals(listOf("wo jo tha khwab sa atif aslam"), parsed.queries)
        assertEquals(1, parsed.directTracks.size)
        assertEquals("Jaane De", parsed.directTracks[0].title)
        assertEquals("Atif Aslam", parsed.directTracks[0].artist)
    }

    @Test
    fun `parseSearchResponse extracts full showingResultsFor endpoint query`() {
        val sample = """
            {
              "contents": {
                "sectionListRenderer": {
                  "contents": [{
                    "itemSectionRenderer": {
                      "contents": [{
                        "showingResultsForRenderer": {
                          "correctedQuery": {
                            "runs": [
                              { "text": "blinding" },
                              { "text": " " },
                              { "text": "lights" }
                            ]
                          },
                          "correctedQueryEndpoint": {
                            "searchEndpoint": { "query": "blinding lights weekend" }
                          }
                        }
                      }]
                    }
                  }]
                }
              }
            }
        """.trimIndent()

        val parsed = InnerTubeParsers.parseSearchResponse(json.parseToJsonElement(sample), limit = 5)
        assertEquals("blinding lights weekend", parsed.didYouMeanQuery)
    }
}
