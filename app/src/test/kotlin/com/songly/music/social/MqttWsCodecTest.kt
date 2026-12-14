package com.songly.music.social

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MqttWsCodecTest {

    @Test
    fun `mqtt publish encodes and decodes large payloads across coalesced frames`() {
        val largeJson = "{\"type\":\"QUEUE_UPDATE\",\"blob\":\"${"a".repeat(20_000)}\"}"
        val topic = "songly/party/v1/abc123def456"

        val connAck = byteArrayOf(0x20, 0x02, 0x00, 0x00)
        val subAck = byteArrayOf(0x90.toByte(), 0x03, 0x00, 0x01, 0x00)
        val publish = MqttWsCodec.encodePublish(topic, largeJson)

        val decoded = MqttWsCodec.decodePackets(connAck + subAck + publish)
        assertEquals(3, decoded.size)
        assertEquals(MqttWsCodec.Packet.ConnAck(0), decoded[0])
        assertEquals(MqttWsCodec.Packet.SubAck(1), decoded[1])

        val pub = decoded[2] as MqttWsCodec.Packet.Publish
        assertEquals(topic, pub.topic)
        assertEquals(largeJson, pub.payloadUtf8)
    }

    @Test
    fun `pin hashing produces deterministic normalized topic without exposing raw pin`() {
        val t1 = SyncPinHelper.onlineTopicForPin("  8899ab ")
        val t2 = SyncPinHelper.onlineTopicForPin("8899AB")
        assertEquals(t1, t2)
        assertTrue(t1.startsWith("songly/party/v1/"))
        assertTrue(!t1.contains("8899"))
    }

    @Test
    fun `social handle normalization validation and non-leaking inbox topics work cleanly`() {
        assertEquals("sadik_07", SocialHandleHelper.normalizeHandle("  @Sadik_07 "))
        assertTrue(SocialHandleHelper.isValidHandle("@Sadik_07"))
        assertTrue(!SocialHandleHelper.isValidHandle("ab"))
        assertTrue(!SocialHandleHelper.isValidHandle("bad user!"))
        assertEquals("sadik_07", SocialHandleHelper.filterTyping("@Sadik_07!"))
        assertEquals("sadik07", SocialHandleHelper.filterTyping("@Sadik-07!"))

        val t1 = SocialHandleHelper.inboxMqttTopic("@Sadik_07")
        val t2 = SocialHandleHelper.inboxMqttTopic("sadik_07")
        assertEquals(t1, t2)
        assertTrue(t1.startsWith("songly/inbox/v1/"))
        assertTrue(!t1.contains("sadik"))

        val ntfy1 = SocialHandleHelper.inboxNtfyTopic("sadik_07")
        assertTrue(ntfy1.startsWith("songly_inbox_v1_"))
        assertTrue(!ntfy1.contains("sadik"))
    }

    @Test
    fun `social persisted state and retain publish packet round-trip cleanly`() {
        val state = SocialPersistedState(
            profile = SocialProfile(handle = "sadik_07", displayName = "Sadik", ownerId = "o1", notificationsEnabled = true),
            friends = listOf(FriendRecord(handle = "rahul", displayName = "Rahul", status = FriendStatus.ACCEPTED, addedAtMs = 123L))
        )
        val encoded = SocialJson.encodePersisted(state)
        val decoded = SocialJson.decodePersistedOrNull(encoded)
        assertEquals(state, decoded)

        val retainedFrame = MqttWsCodec.encodePublish("songly/handles/v1/abc", "{\"ok\":1}", retain = true)
        assertEquals(0x31, retainedFrame[0].toInt() and 0xFF)
        val pub = MqttWsCodec.decodePackets(retainedFrame).single() as MqttWsCodec.Packet.Publish
        assertEquals("{\"ok\":1}", pub.payloadUtf8)
    }
}
