package com.songly.music.social

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TasteBlendAndPinTest {

    @Test
    fun `friend blend computes match percent shared artists and interleaved seeds`() {
        val mine = TasteSignature(
            ownerHandle = "sadik",
            topArtists = listOf("Arijit Singh", "Pritam", "AP Dhillon", "The Weeknd"),
            topTrackKeys = listOf("kesariya::arijit singh", "starboy::the weeknd"),
            vibeTags = listOf("Hindi", "Chill")
        )
        val friendHighOverlap = TasteSignature(
            ownerHandle = "ananya",
            topArtists = listOf("Arijit Singh", "Pritam", "Shreya Ghoshal", "Atif Aslam"),
            topTrackKeys = listOf("kesariya::arijit singh", "jeene laga hoon::atif aslam"),
            vibeTags = listOf("Hindi", "Romantic")
        )
        val friendLowOverlap = TasteSignature(
            ownerHandle = "rohan",
            topArtists = listOf("Metallica", "Linkin Park"),
            topTrackKeys = listOf("numb::linkin park"),
            vibeTags = listOf("Rock")
        )

        val highBlend = TasteBlendEngine.computeFriendBlend(mine, friendHighOverlap)
        val lowBlend = TasteBlendEngine.computeFriendBlend(mine, friendLowOverlap)

        assertNotNull(highBlend)
        assertNotNull(lowBlend)
        assertTrue(highBlend!!.matchPercent > lowBlend!!.matchPercent)
        assertTrue(highBlend.sharedArtists.contains("Arijit Singh"))
        assertTrue(highBlend.sharedArtists.contains("Pritam"))
        assertTrue(highBlend.seedArtists.contains("Atif Aslam"))
        assertTrue(highBlend.seedArtists.contains("AP Dhillon"))

        val encoded = TasteBlendEngine.encode(mine)
        val decoded = TasteBlendEngine.decodeOrNull(encoded)
        assertEquals(mine.ownerHandle, decoded?.ownerHandle)
        assertEquals(mine.topArtists, decoded?.topArtists)
    }

    @Test
    fun `room blend distributes seeds across multiple participants`() {
        val a = TasteSignature(ownerHandle = "a", topArtists = listOf("Arijit Singh", "Pritam"))
        val b = TasteSignature(ownerHandle = "b", topArtists = listOf("Karan Aujla", "Diljit Dosanjh"))
        val c = TasteSignature(ownerHandle = "c", topArtists = listOf("Arijit Singh", "The Weeknd"))

        val room = TasteBlendEngine.computeRoomBlend(listOf(a, b, c))
        assertNotNull(room)
        assertTrue(room!!.matchPercent in 48..98)
        assertTrue(room.sharedArtists.contains("Arijit Singh"))
        assertTrue(room.seedArtists.any { it.equals("Karan Aujla", true) })
        assertTrue(room.seedArtists.any { it.equals("The Weeknd", true) })
    }

    @Test
    fun `recovery pin encryption roundtrip and handle rename signature verification`() {
        val (pub, priv) = SocialCryptoIdentity.generateKeyPair()
        val blob = SocialCryptoIdentity.encryptPrivateKeyWithPin(priv, "246810")
        assertEquals(priv, SocialCryptoIdentity.decryptPrivateKeyWithPin(blob, "246810"))
        assertNull(SocialCryptoIdentity.decryptPrivateKeyWithPin(blob, "000000"))

        val renameEnv = SocialCryptoIdentity.signInbox(
            SocialInboxEnvelope(
                id = "env_rename_1",
                type = "HANDLE_RENAME",
                fromHandle = "sadik_new",
                previousHandle = "sadik_old",
                fromDisplayName = "Sadik",
                fromOwnerId = "owner_1",
                sentAtMs = 1_700_000_000_000L
            ),
            publicKeyB64 = pub,
            privateKeyB64 = priv
        )
        assertTrue(SocialCryptoIdentity.verifyInbox(renameEnv))
        assertFalse(SocialCryptoIdentity.verifyInbox(renameEnv.copy(fromHandle = "attacker")))
    }
}
