package com.songly.music.social

import com.songly.music.core.model.AudioSourceType
import com.songly.music.core.model.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncSecurityTest {

    @Test
    fun `room E2EE cipher roundtrips with matching PIN and rejects wrong PIN or tampering`() {
        val env = SyncEnvelope(
            type = "QUEUE_UPDATE",
            senderId = "host_1",
            hostName = "Sadik",
            pin = "k7m9p2",
            queue = listOf(
                Track(
                    id = "yt_abc",
                    title = "Night Drive",
                    artist = "Test",
                    sourceType = AudioSourceType.YOUTUBE_MUSIC,
                    sourceUri = "songly://yt/abc"
                )
            ),
            isPlaying = true,
            serverNowMs = 1_700_000_000_000L
        )
        val sealed = SyncJson.encodeSealed(env, "k7m9p2")
        assertTrue(sealed.startsWith("ENC1:"))
        assertFalse("Ciphertext must not leak plaintext titles", sealed.contains("Night Drive"))

        val decrypted = SyncJson.decodeSealedOrNull(sealed, " K7M9P2 ")
        assertNotNull(decrypted)
        assertEquals("Night Drive", decrypted?.queue?.firstOrNull()?.title)

        // Wrong PIN fails AES-GCM authentication
        assertNull(SyncJson.decodeSealedOrNull(sealed, "000000"))
        // Unencrypted spoofed packet is rejected
        assertNull(SyncJson.decodeSealedOrNull(SyncJson.encode(env), "k7m9p2"))

        val endEnv = SyncEnvelope(
            type = "HOST_ENDED",
            senderId = "host_1",
            hostName = "Sadik",
            text = "Host ended the party"
        )
        val sealedEnd = SyncJson.encodeSealed(endEnv, "k7m9p2")
        assertEquals("HOST_ENDED", SyncJson.decodeSealedOrNull(sealedEnd, "k7m9p2")?.type)
    }

    @Test
    fun `ECDSA identity signs claims and inbox envelopes and rejects handle spoofing`() {
        val (pubA, privA) = SocialCryptoIdentity.generateKeyPair()
        val (pubB, _) = SocialCryptoIdentity.generateKeyPair()

        val claim = SocialCryptoIdentity.signClaim(
            HandleClaimPayload(
                handle = "sadik_music",
                ownerId = "owner_a",
                displayName = "Sadik",
                publicKeyB64 = pubA,
                claimedAtMs = 1_700_000_000_000L
            ),
            privateKeyB64 = privA
        )
        assertTrue(SocialCryptoIdentity.verifyClaim(claim))
        assertFalse(SocialCryptoIdentity.verifyClaim(claim.copy(handle = "other_user")))
        assertFalse(SocialCryptoIdentity.verifyClaim(claim.copy(publicKeyB64 = pubB)))

        val signedEnv = SocialCryptoIdentity.signInbox(
            SocialInboxEnvelope(
                id = "env_1",
                type = "FRIEND_REMOVE",
                fromHandle = "sadik_music",
                fromOwnerId = "owner_a",
                sentAtMs = 1_700_000_000_000L
            ),
            publicKeyB64 = pubA,
            privateKeyB64 = privA
        )
        assertTrue(SocialCryptoIdentity.verifyInbox(signedEnv))
        // Tampered sender handle or wrong key fails signature check
        assertFalse(SocialCryptoIdentity.verifyInbox(signedEnv.copy(fromHandle = "victim")))
        assertFalse(SocialCryptoIdentity.verifyInbox(signedEnv.copy(senderPubKeyB64 = pubB)))
    }

    @Test
    fun `fitQueueWindow preserves active track within compact relay payload budget`() {
        val full = (0 until 20).map { idx ->
            Track(
                id = "yt_$idx",
                title = "Track Title $idx With Extra Text",
                artist = "Artist Name $idx",
                artworkUrl = "https://i.ytimg.com/vi/track$idx/hqdefault.jpg",
                sourceType = AudioSourceType.YOUTUBE_MUSIC,
                sourceUri = "songly://yt/track$idx"
            )
        }
        val (window, adjIdx) = SyncJson.fitQueueWindow(full, currentIndex = 12, maxTracks = 6)
        assertEquals(6, window.size)
        assertEquals("yt_12", window[adjIdx].id)

        val sealed = SyncJson.encodeSealed(
            SyncEnvelope(
                type = "QUEUE_UPDATE",
                senderId = "host_1",
                admittedIds = listOf("guest_a", "guest_b"),
                queue = window,
                currentIndex = adjIdx
            ),
            pin = "777"
        )
        assertTrue("Sealed packet must fit under ntfy 4KB text limit (was ${sealed.length})", sealed.length < 3800)
        val decoded = SyncJson.decodeSealedOrNull(sealed, "777")
        assertNotNull(decoded)
        assertEquals(listOf("guest_a", "guest_b"), decoded?.admittedIds)
        assertEquals("yt_12", decoded?.queue?.getOrNull(decoded.currentIndex)?.id)
    }

    @Test
    fun `sealed envelope preserves memberInfos, actionId ack, and drift offset calculation`() {
        val env = SyncEnvelope(
            type = "SYNC_STATE",
            senderId = "host_1",
            senderHandle = "sadik_07",
            memberInfos = listOf(
                RoomMemberInfo(senderId = "host_1", displayName = "Sadik", handle = "sadik_07", isHost = true),
                RoomMemberInfo(senderId = "g_2", displayName = "Amina", handle = "amina_x", isHost = false)
            ),
            actionId = "g_2_14",
            ackActionId = "g_2_14",
            executeAtServerMs = 1_700_000_001_000L
        )
        val sealed = SyncJson.encodeSealed(env, "928374")
        val decoded = SyncJson.decodeSealedOrNull(sealed, "928374")
        assertNotNull(decoded)
        assertEquals("sadik_07", decoded?.senderHandle)
        assertEquals("g_2_14", decoded?.ackActionId)
        assertEquals(2, decoded?.memberInfos?.size)
        assertEquals("amina_x", decoded?.memberInfos?.last()?.handle)

        val decision = SyncDriftCalculator.evaluate(
            remotePositionMs = 10_000L,
            remoteIsPlaying = true,
            remoteServerTimestampMs = 1_700_000_000_000L,
            estimatedServerOffsetMs = 0L,
            localNowMs = 1_700_000_000_100L,
            localPositionMs = 10_100L,
            audioOutputOffsetMs = 120L
        )
        assertEquals(10_220L, decision.targetPositionMs)
        assertEquals(120L, decision.driftMs)
    }

    @Test
    fun `recovery pin encrypts private key zero-knowledge and rejects wrong pin`() {
        val (pub, priv) = SocialCryptoIdentity.generateKeyPair()
        val encryptedBlob = SocialCryptoIdentity.encryptPrivateKeyWithPin(priv, "492018")
        assertTrue(encryptedBlob.contains("\"ct\""))
        assertTrue(!encryptedBlob.contains(priv))

        val restored = SocialCryptoIdentity.decryptPrivateKeyWithPin(encryptedBlob, "492018")
        assertEquals(priv, restored)

        val sig = SocialCryptoIdentity.signText("RESTORE|sadik_07", restored!!)
        assertTrue(SocialCryptoIdentity.verifyText("RESTORE|sadik_07", sig, pub))

        val wrong = SocialCryptoIdentity.decryptPrivateKeyWithPin(encryptedBlob, "000000")
        assertEquals(null, wrong)
    }
}
