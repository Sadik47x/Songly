package com.songly.music.social

import java.io.ByteArrayOutputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import timber.log.Timber

/**
 * Pure Kotlin MQTT 3.1.1 binary packet codec for WebSocket transports (no heavy Paho/Netty deps).
 */
object MqttWsCodec {

    sealed interface Packet {
        data class ConnAck(val returnCode: Int) : Packet
        data class SubAck(val packetId: Int) : Packet
        data class Publish(val topic: String, val payloadUtf8: String) : Packet
        data object PingResp : Packet
    }

    fun encodeConnect(clientId: String, keepAliveSec: Int = 30): ByteArray {
        val vh = byteArrayOf(
            0x00, 0x04, 'M'.code.toByte(), 'Q'.code.toByte(), 'T'.code.toByte(), 'T'.code.toByte(),
            0x04, // Protocol level 4 (MQTT 3.1.1)
            0x02, // Clean session
            ((keepAliveSec shr 8) and 0xFF).toByte(),
            (keepAliveSec and 0xFF).toByte()
        )
        val cidBytes = encodeUtf8String(clientId)
        val bodySize = vh.size + cidBytes.size
        val out = ByteArrayOutputStream(bodySize + 5)
        out.write(0x10)
        writeRemainingLength(out, bodySize)
        out.write(vh)
        out.write(cidBytes)
        return out.toByteArray()
    }

    fun encodeSubscribe(packetId: Int, topic: String): ByteArray {
        val topicBytes = encodeUtf8String(topic)
        val bodySize = 2 + topicBytes.size + 1
        val out = ByteArrayOutputStream(bodySize + 5)
        out.write(0x82)
        writeRemainingLength(out, bodySize)
        out.write((packetId shr 8) and 0xFF)
        out.write(packetId and 0xFF)
        out.write(topicBytes)
        out.write(0x00) // QoS 0
        return out.toByteArray()
    }

    fun encodePublish(topic: String, payloadUtf8: String, retain: Boolean = false): ByteArray {
        val topicBytes = encodeUtf8String(topic)
        val payloadBytes = payloadUtf8.toByteArray(Charsets.UTF_8)
        val bodySize = topicBytes.size + payloadBytes.size
        val out = ByteArrayOutputStream(bodySize + 6)
        out.write(if (retain) 0x31 else 0x30) // PUBLISH QoS 0
        writeRemainingLength(out, bodySize)
        out.write(topicBytes)
        out.write(payloadBytes)
        return out.toByteArray()
    }

    fun encodePingReq(): ByteArray = byteArrayOf(0xC0.toByte(), 0x00)

    fun encodeDisconnect(): ByteArray = byteArrayOf(0xE0.toByte(), 0x00)

    fun decodePackets(data: ByteArray): List<Packet> {
        val list = mutableListOf<Packet>()
        var idx = 0
        while (idx < data.size) {
            val header = data[idx].toInt() and 0xFF
            idx += 1
            var multiplier = 1
            var remainingLen = 0
            var bytesRead = 0
            while (idx < data.size && bytesRead < 4) {
                val encoded = data[idx].toInt() and 0xFF
                idx += 1
                bytesRead += 1
                remainingLen += (encoded and 0x7F) * multiplier
                if ((encoded and 0x80) == 0) break
                multiplier *= 128
            }
            if (remainingLen < 0 || idx + remainingLen > data.size) break
            val end = idx + remainingLen
            val type = header ushr 4

            when (type) {
                2 -> if (remainingLen >= 2) {
                    list += Packet.ConnAck(returnCode = data[idx + 1].toInt() and 0xFF)
                }
                3 -> if (remainingLen >= 2) {
                    val qos = (header ushr 1) and 0x03
                    val topicLen = ((data[idx].toInt() and 0xFF) shl 8) or (data[idx + 1].toInt() and 0xFF)
                    var cursor = idx + 2
                    if (cursor + topicLen <= end) {
                        val topic = String(data, cursor, topicLen, Charsets.UTF_8)
                        cursor += topicLen
                        if (qos > 0) cursor += 2 // Skip QoS 1/2 packet id
                        if (cursor <= end) {
                            val payload = String(data, cursor, end - cursor, Charsets.UTF_8)
                            list += Packet.Publish(topic = topic, payloadUtf8 = payload)
                        }
                    }
                }
                9 -> if (remainingLen >= 2) {
                    val pid = ((data[idx].toInt() and 0xFF) shl 8) or (data[idx + 1].toInt() and 0xFF)
                    list += Packet.SubAck(packetId = pid)
                }
                13 -> list += Packet.PingResp
            }
            idx = end
        }
        return list
    }

    private fun encodeUtf8String(value: String): ByteArray {
        val raw = value.toByteArray(Charsets.UTF_8)
        return byteArrayOf(((raw.size shr 8) and 0xFF).toByte(), (raw.size and 0xFF).toByte()) + raw
    }

    private fun writeRemainingLength(out: ByteArrayOutputStream, length: Int) {
        var x = length
        do {
            var encodedByte = x % 128
            x /= 128
            if (x > 0) encodedByte = encodedByte or 0x80
            out.write(encodedByte)
        } while (x > 0)
    }
}

/**
 * Hybrid PIN relay combining MQTT/WSS (`broker.emqx.io:8084`) with an HTTPS `ntfy.sh`
 * fallback and frame deduplication across heterogeneous mobile networks.
 */
class OnlinePinRelaySession(
    private val okHttpClient: OkHttpClient,
    private val topic: String,
    private val scope: CoroutineScope,
    private val onReady: () -> Unit,
    private val onEnvelopeJson: (String) -> Unit,
    private val onError: (String) -> Unit
) {
    private val closed = AtomicBoolean(false)
    private val readyFired = AtomicBoolean(false)
    private val ntfySlept = AtomicBoolean(false)
    private var mqttSocket: WebSocket? = null
    private var ntfySocket: WebSocket? = null
    @Volatile
    private var mqttReady: Boolean = false
    @Volatile
    private var ntfyReady: Boolean = false
    @Volatile
    private var mqttDead: Boolean = false
    @Volatile
    private var ntfyDead: Boolean = false
    @Volatile
    private var mqttPeerObserved: Boolean = false
    private var keepAliveJob: Job? = null
    private var socketSleepCheckJob: Job? = null
    private val ntfyTopic = topic.replace("/", "_")
    private val dedupeLock = Any()
    private val seenPayloads = LinkedHashSet<String>()

    fun connect() {
        connectMqtt()
        connectNtfyBackup()
    }

    private fun markReadyIfFirst() {
        if (!closed.get() && readyFired.compareAndSet(false, true)) {
            onReady()
        }
    }

    private fun scheduleNtfySleepIfEmqxHealthy() {
        if (socketSleepCheckJob?.isActive == true || ntfySlept.get()) return
        socketSleepCheckJob = scope.launch {
            delay(5_000L)
            // Once EMQX MQTT has proven two-way delivery in this session, put the redundant ntfy
            // listener WebSocket to sleep to halve background cellular/Wi-Fi modem wakeups.
            if (!closed.get() && mqttReady && !mqttDead && mqttPeerObserved && ntfySlept.compareAndSet(false, true)) {
                runCatching { ntfySocket?.close(1000, "Idle backup sleep") }
                ntfySocket = null
                ntfyReady = false
                Timber.d("Smart Party Socket Sleep: EMQX healthy, ntfy listener put to sleep")
            }
        }
    }

    private fun deliverIfNew(payload: String) {
        if (closed.get() || payload.isBlank()) return
        val fingerprint = "${payload.length}:${payload.hashCode()}:${payload.take(24)}"
        val isNew = synchronized(dedupeLock) {
            if (seenPayloads.contains(fingerprint)) {
                false
            } else {
                if (seenPayloads.size >= 240) {
                    seenPayloads.iterator().let { it.next(); it.remove() }
                }
                seenPayloads.add(fingerprint)
                true
            }
        }
        if (isNew) {
            onEnvelopeJson(payload)
        }
    }

    private fun maybeNotifyFailure(reason: String) {
        if (!closed.get() && mqttDead && ntfyDead) {
            onError(reason)
        }
    }

    private fun connectMqtt() {
        if (closed.get()) return
        mqttReady = false
        mqttDead = false
        val req = Request.Builder()
            .url(EMQX_WSS_URL)
            .header("Sec-WebSocket-Protocol", "mqtt")
            .build()

        mqttSocket = okHttpClient.newWebSocket(
            req,
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    if (closed.get()) {
                        webSocket.close(1000, null)
                        return
                    }
                    val cid = "songly_${UUID.randomUUID().toString().take(10)}"
                    webSocket.send(MqttWsCodec.encodeConnect(cid).toByteString())
                }

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    val packets = MqttWsCodec.decodePackets(bytes.toByteArray())
                    for (pkt in packets) {
                        when (pkt) {
                            is MqttWsCodec.Packet.ConnAck -> {
                                if (pkt.returnCode == 0) {
                                    webSocket.send(MqttWsCodec.encodeSubscribe(1, topic).toByteString())
                                } else {
                                    mqttDead = true
                                    maybeNotifyFailure("MQTT refused (${pkt.returnCode})")
                                }
                            }
                            is MqttWsCodec.Packet.SubAck -> {
                                mqttReady = true
                                startMqttKeepAlive(webSocket)
                                markReadyIfFirst()
                            }
                            is MqttWsCodec.Packet.Publish -> {
                                mqttPeerObserved = true
                                scheduleNtfySleepIfEmqxHealthy()
                                deliverIfNew(pkt.payloadUtf8)
                            }
                            MqttWsCodec.Packet.PingResp -> Unit
                        }
                    }
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    if (closed.get()) return
                    Timber.w(t, "EMQX MQTT relay unavailable, waking HTTPS/443 ntfy bridge")
                    mqttReady = false
                    mqttDead = true
                    if (ntfySlept.compareAndSet(true, false) || (ntfySocket == null && !ntfyDead)) {
                        connectNtfyBackup()
                    }
                    maybeNotifyFailure(t.message ?: "Relay unreachable")
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    keepAliveJob?.cancel()
                    mqttReady = false
                    mqttDead = true
                    if (!closed.get() && (ntfySlept.compareAndSet(true, false) || (ntfySocket == null && !ntfyDead))) {
                        connectNtfyBackup()
                    }
                    maybeNotifyFailure(reason.ifBlank { "Party connection closed" })
                }
            }
        )
    }

    private fun connectNtfyBackup() {
        if (closed.get()) return
        ntfyReady = false
        ntfyDead = false
        val req = Request.Builder()
            .url("https://ntfy.sh/$ntfyTopic/ws")
            .build()
        ntfySocket = okHttpClient.newWebSocket(
            req,
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    if (closed.get()) {
                        webSocket.close(1000, null)
                        return
                    }
                    ntfyReady = true
                    markReadyIfFirst()
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    val obj = runCatching { JSON.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return
                    if (obj["event"]?.jsonPrimitive?.contentOrNull == "message") {
                        val payload = obj["message"]?.jsonPrimitive?.contentOrNull ?: return
                        deliverIfNew(payload)
                    }
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    ntfyReady = false
                    ntfyDead = true
                    maybeNotifyFailure(t.message ?: "Relay unreachable")
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reasonText: String) {
                    ntfyReady = false
                    if (!ntfySlept.get()) {
                        ntfyDead = true
                        maybeNotifyFailure(reasonText.ifBlank { "Party connection closed" })
                    }
                }
            }
        )
    }

    fun send(payloadJson: String, mirrorReliable: Boolean = false) {
        if (closed.get() || !readyFired.get()) return
        if (mqttReady) {
            val frame = MqttWsCodec.encodePublish(topic, payloadJson).toByteString()
            mqttSocket?.send(frame)
        }
        // Mirror critical admission/control frames to HTTPS ntfy bridge (staying under ntfy 4KB limit)
        // or send via ntfy whenever MQTT isn't connected so carrier-firewalled phones still connect.
        if ((!mqttReady || mirrorReliable) && payloadJson.length <= MAX_NTFY_TEXT_BYTES) {
            scope.launch(Dispatchers.IO) {
                val req = Request.Builder()
                    .url("https://ntfy.sh/$ntfyTopic")
                    .post(payloadJson.toRequestBody("text/plain; charset=utf-8".toMediaType()))
                    .build()
                runCatching { okHttpClient.newCall(req).execute().close() }
            }
        }
    }

    fun close() {
        if (closed.compareAndSet(false, true)) {
            keepAliveJob?.cancel()
            keepAliveJob = null
            socketSleepCheckJob?.cancel()
            socketSleepCheckJob = null
            if (mqttReady) {
                runCatching { mqttSocket?.send(MqttWsCodec.encodeDisconnect().toByteString()) }
            }
            runCatching { mqttSocket?.close(1000, "Party ended") }
            runCatching { ntfySocket?.close(1000, "Party ended") }
            mqttSocket = null
            ntfySocket = null
            mqttReady = false
            ntfyReady = false
        }
    }

    private fun startMqttKeepAlive(ws: WebSocket) {
        keepAliveJob?.cancel()
        keepAliveJob = scope.launch {
            while (isActive && !closed.get() && mqttSocket === ws) {
                delay(20_000L)
                ws.send(MqttWsCodec.encodePingReq().toByteString())
            }
        }
    }

    companion object {
        private const val EMQX_WSS_URL = "wss://broker.emqx.io:8084/mqtt"
        private const val MAX_NTFY_TEXT_BYTES = 3_800
        private val JSON = Json { ignoreUnknownKeys = true }
    }
}
