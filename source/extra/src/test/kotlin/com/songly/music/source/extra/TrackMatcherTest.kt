package com.songly.music.source.extra

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackMatcherTest {

    @Test
    fun `matches same song ignoring official video tags`() {
        val score = TrackMatcher.scoreCandidate(
            targetTitle = "Kesariya (Official Video) [4K]",
            targetArtist = "Arijit Singh - Topic",
            targetDurationMs = 268_000L,
            candidateTitle = "Kesariya",
            candidateArtist = "Pritam, Arijit Singh",
            candidateDurationMs = 269_000L
        )
        assertNotNull(score)
        assertTrue(score!! >= 0.7)

        val featScore = TrackMatcher.scoreCandidate(
            targetTitle = "Tum Hi Ho (Official Music Video) (feat. Mithoon)",
            targetArtist = "Arijit Singh",
            targetDurationMs = 262_000L,
            candidateTitle = "Tum Hi Ho",
            candidateArtist = "Arijit Singh, Mithoon",
            candidateDurationMs = 262_000L
        )
        assertNotNull(featScore)
    }

    @Test
    fun `rejects candidate when duration differs drastically`() {
        val score = TrackMatcher.scoreCandidate(
            targetTitle = "Blinding Lights",
            targetArtist = "The Weeknd",
            targetDurationMs = 200_000L,
            candidateTitle = "Blinding Lights",
            candidateArtist = "The Weeknd",
            candidateDurationMs = 30_000L
        )
        assertNull(score)
    }

    @Test
    fun `rejects candidate from completely different artist`() {
        val score = TrackMatcher.scoreCandidate(
            targetTitle = "Hello",
            targetArtist = "Adele",
            targetDurationMs = 295_000L,
            candidateTitle = "Hello",
            candidateArtist = "Lionel Richie",
            candidateDurationMs = 295_000L
        )
        assertNull(score)
    }
}
