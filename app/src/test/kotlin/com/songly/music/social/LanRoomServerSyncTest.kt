package com.songly.music.social

import com.songly.music.core.model.AudioSourceType
import com.songly.music.core.model.Track
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LanRoomServerSyncTest {

    @Test
    fun `drift calculator seeks only when drift exceeds tolerance`() {
        val tight = SyncDriftCalculator.evaluate(
            remotePositionMs = 20_000L,
            remoteIsPlaying = true,
            remoteServerTimestampMs = 1_000L,
            estimatedServerOffsetMs = 0L,
            localNowMs = 1_200L,
            localPositionMs = 20_100L
        )
        assertFalse(tight.shouldSeek)
        assertEquals(20_200L, tight.targetPositionMs)
        assertEquals(1.0f, tight.recommendedSpeed, 0.001f)

        // Within deadband (< 105ms) keeps 1.0x at steady speed, while active elastic lock holds until <= 45ms
        val steadyInsideDeadband = SyncDriftCalculator.evaluate(
            remotePositionMs = 20_000L,
            remoteIsPlaying = true,
            remoteServerTimestampMs = 1_000L,
            estimatedServerOffsetMs = 0L,
            localNowMs = 1_200L,
            localPositionMs = 20_120L,
            currentPlaybackSpeed = 1.0f
        )
        assertEquals(1.0f, steadyInsideDeadband.recommendedSpeed, 0.001f)

        val elasticHeld = SyncDriftCalculator.evaluate(
            remotePositionMs = 20_000L,
            remoteIsPlaying = true,
            remoteServerTimestampMs = 1_000L,
            estimatedServerOffsetMs = 0L,
            localNowMs = 1_200L,
            localPositionMs = 20_120L,
            currentPlaybackSpeed = 1.018f
        )
        assertTrue(elasticHeld.recommendedSpeed > 1.0f)

        val drifted = SyncDriftCalculator.evaluate(
            remotePositionMs = 45_000L,
            remoteIsPlaying = true,
            remoteServerTimestampMs = 1_000L,
            estimatedServerOffsetMs = 0L,
            localNowMs = 1_500L,
            localPositionMs = 42_000L
        )
        assertTrue(drifted.shouldSeek)
        assertEquals(45_500L, drifted.targetPositionMs)

        // Outlier RTT sample > 2500ms does not override valid low-RTT clock offset
        val tracker = SyncClockTracker()
        val goodOffset = tracker.recordSample(clientSentMs = 100L, serverNowMs = 5_120L, clientRecvMs = 140L)
        assertEquals(5_000L, goodOffset)
        val afterOutlier = tracker.recordSample(clientSentMs = 1_000L, serverNowMs = 9_500L, clientRecvMs = 4_200L)
        assertEquals(5_000L, afterOutlier)
    }

    @Test
    fun `embedded websocket host verifies pin syncs welcome queue and relays reactions`() {
        val sampleTrack = Track(
            id = "saavn_1",
            title = "Kesariya",
            artist = "Arijit Singh",
            sourceType = AudioSourceType.JIOSAAVN,
            sourceUri = "songly://saavn/1"
        )
        val receivedMessages = mutableListOf<SyncEnvelope>()
        val welcomeLatch = CountDownLatch(1)
        val reactionLatch = CountDownLatch(1)

        val server = LanRoomServer(
            hostName = "HostPhone",
            roomCode = "SGL-1234",
            pairingPin = "654321",
            hostStateProvider = {
                SyncEnvelope(
                    type = "WELCOME",
                    queue = listOf(sampleTrack),
                    currentIndex = 0,
                    positionMs = 12_500L,
                    isPlaying = true
                )
            },
            onRemoteHandoff = {},
            onChatOrReaction = { receivedMessages += it },
            onMembersChanged = {}
        )

        val port = server.start(0)
        val client = OkHttpClient()
        try {
            // 1) Wrong PIN must fail
            val badLatch = CountDownLatch(1)
            var badAccepted = true
            client.newWebSocket(
                Request.Builder().url("ws://127.0.0.1:$port/ws").build(),
                object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        webSocket.send(SyncJson.encode(SyncEnvelope(type = "JOIN", name = "Rogue", pin = "000000")))
                    }

                    override fun onMessage(webSocket: WebSocket, text: String) {
                        val env = SyncJson.decodeOrNull(text) ?: return
                        if (env.type == "WELCOME") {
                            badAccepted = env.accepted
                            badLatch.countDown()
                        }
                    }
                }
            )
            assertTrue(badLatch.await(4, TimeUnit.SECONDS))
            assertFalse(badAccepted)

            // 2) Valid PIN receives WELCOME queue and relays reaction
            var welcomed: SyncEnvelope? = null
            var relayedEmoji = ""
            val ws = client.newWebSocket(
                Request.Builder().url("ws://127.0.0.1:$port/ws").build(),
                object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        webSocket.send(SyncJson.encode(SyncEnvelope(type = "JOIN", name = "Friend", pin = "654321")))
                    }

                    override fun onMessage(webSocket: WebSocket, text: String) {
                        val env = SyncJson.decodeOrNull(text) ?: return
                        if (env.type == "WELCOME" && env.accepted) {
                            welcomed = env
                            welcomeLatch.countDown()
                        } else if (env.type == "REACTION") {
                            relayedEmoji = env.emoji
                            reactionLatch.countDown()
                        }
                    }
                }
            )

            assertTrue(welcomeLatch.await(4, TimeUnit.SECONDS))
            assertEquals("SGL-1234", welcomed?.roomCode)
            assertEquals(1, welcomed?.queue?.size)
            assertEquals("Kesariya", welcomed?.queue?.firstOrNull()?.title)

            ws.send(SyncJson.encode(SyncEnvelope(type = "REACTION", emoji = "🔥")))
            assertTrue(reactionLatch.await(4, TimeUnit.SECONDS))
            assertEquals("🔥", relayedEmoji)
            assertEquals("🔥", receivedMessages.firstOrNull()?.emoji)
            ws.close(1000, "done")
        } finally {
            server.stop()
            client.dispatcher.executorService.shutdown()
        }
    }

    @Test
    fun `clock tracker isolates minimum-RTT sample and drift calculator guides elastic lock`() {
        val tracker = SyncClockTracker()
        // True server clock is +500ms ahead of client clock
        // Sample 1: clean 40ms symmetric RTT -> midpoint = 1520 -> offset = +500ms
        tracker.recordSample(clientSentMs = 1_000L, serverNowMs = 1_520L, clientRecvMs = 1_040L)
        assertEquals(500L, tracker.bestOffsetMs)

        // Sample 2: noisy 800ms asymmetric spike -> must NOT overwrite clean +500ms lock
        tracker.recordSample(clientSentMs = 2_000L, serverNowMs = 2_600L, clientRecvMs = 2_800L)
        assertEquals(500L, tracker.bestOffsetMs)

        // 120ms behind -> gentle pitch-locked catchup without hard seek
        val behind = SyncDriftCalculator.evaluate(
            remotePositionMs = 10_000L,
            remoteIsPlaying = true,
            remoteServerTimestampMs = 3_000L,
            estimatedServerOffsetMs = tracker.bestOffsetMs,
            localNowMs = 2_500L,
            localPositionMs = 9_880L
        )
        assertFalse(behind.shouldSeek)
        assertTrue(behind.recommendedSpeed > 1.0f)

        // 15ms drift -> locked at 1.0x
        val locked = SyncDriftCalculator.evaluate(
            remotePositionMs = 10_000L,
            remoteIsPlaying = true,
            remoteServerTimestampMs = 3_000L,
            estimatedServerOffsetMs = tracker.bestOffsetMs,
            localNowMs = 2_500L,
            localPositionMs = 9_985L
        )
        assertEquals(1.0f, locked.recommendedSpeed, 0.0001f)
    }
}
