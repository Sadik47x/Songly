package com.songly.music.social

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import timber.log.Timber

/**
 * Zero-dependency embedded HTTP + RFC-6455 WebSocket host server enabling offline LAN Connect
 * and Listen Together rooms over local Wi-Fi without requiring a cloud relay.
 */
class LanRoomServer(
    val hostName: String,
    val roomCode: String,
    val pairingPin: String,
    private val hostHandle: String = "",
    private val hostSenderId: String = "",
    private val hostStateProvider: () -> SyncEnvelope,
    private val onRemoteHandoff: (SyncEnvelope) -> Unit,
    private val onChatOrReaction: (SyncEnvelope) -> Unit,
    private val onMembersChanged: (List<String>) -> Unit,
    private val onClientControl: (SyncEnvelope) -> Unit = {},
    private val onActiveLanPeersChanged: (Int) -> Unit = {}
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null
    private val peers = CopyOnWriteArrayList<ClientPeer>()

    var boundPort: Int = 0
        private set

    fun start(preferredPort: Int = 0): Int {
        if (serverSocket != null) return boundPort
        val socket = runCatching { ServerSocket(preferredPort) }
            .getOrElse { ServerSocket(0) }
        serverSocket = socket
        boundPort = socket.localPort

        acceptJob = scope.launch {
            while (isActive && !socket.isClosed) {
                val client = runCatching { socket.accept() }.getOrNull() ?: break
                launch { handleClientSocket(client) }
            }
        }
        return boundPort
    }

    fun broadcast(envelope: SyncEnvelope) {
        val sealedText by lazy { SyncJson.encodeSealed(envelope, pairingPin) }
        val plainText by lazy { SyncJson.encode(envelope) }
        val dead = mutableListOf<ClientPeer>()
        for (peer in peers) {
            if (peer.authenticated) {
                val frame = if (peer.prefersSealed) sealedText else plainText
                val ok = runCatching { peer.sendTextFrame(frame) }.isSuccess
                if (!ok) dead += peer
            }
        }
        if (dead.isNotEmpty()) {
            peers.removeAll(dead.toSet())
            notifyMemberList()
        }
    }

    fun memberNames(): List<String> =
        listOf("$hostName (Host)") + peers.filter { it.authenticated }.map { it.displayName }

    fun memberInfos(): List<RoomMemberInfo> =
        listOf(
            RoomMemberInfo(
                senderId = hostSenderId,
                displayName = hostName,
                handle = hostHandle,
                isHost = true
            )
        ) + peers.filter { it.authenticated }.map {
            RoomMemberInfo(
                senderId = it.senderId,
                displayName = it.displayName,
                handle = it.handle,
                isHost = false
            )
        }

    fun stop() {
        acceptJob?.cancel()
        acceptJob = null
        peers.forEach { runCatching { it.close() } }
        peers.clear()
        runCatching { serverSocket?.close() }
        serverSocket = null
        boundPort = 0
        scope.cancel()
    }

    private fun handleClientSocket(socket: Socket) {
        socket.use { sock ->
            sock.tcpNoDelay = true
            val input = BufferedInputStream(sock.getInputStream())
            val output = sock.getOutputStream()

            val headerBytes = readHttpHeaderBlock(input) ?: return
            val headerText = headerBytes.toString(Charsets.ISO_8859_1)
            val lines = headerText.split("\r\n")
            val requestLine = lines.firstOrNull().orEmpty()
            val headers = mutableMapOf<String, String>()
            for (i in 1 until lines.size) {
                val idx = lines[i].indexOf(':')
                if (idx > 0) {
                    headers[lines[i].substring(0, idx).trim().lowercase()] =
                        lines[i].substring(idx + 1).trim()
                }
            }

            if (requestLine.startsWith("GET /health")) {
                val body = """{"app":"SONGLY","host":"${escapeJson(hostName)}","room":"$roomCode"}"""
                writeHttpResponse(output, "200 OK", "application/json", body.toByteArray())
                return
            }

            if (requestLine.startsWith("POST /handoff")) {
                val pinHeader = headers["x-songly-pin"].orEmpty()
                if (pinHeader != pairingPin) {
                    writeHttpResponse(output, "403 Forbidden", "text/plain", "Invalid PIN".toByteArray())
                    return
                }
                val contentLength = headers["content-length"]?.toIntOrNull()?.coerceIn(0, 512_000) ?: 0
                val payload = ByteArray(contentLength)
                var read = 0
                while (read < contentLength) {
                    val r = input.read(payload, read, contentLength - read)
                    if (r < 0) break
                    read += r
                }
                val env = SyncJson.decodeOrNull(String(payload, 0, read, Charsets.UTF_8))
                if (env != null) {
                    onRemoteHandoff(env)
                    writeHttpResponse(output, "200 OK", "application/json", """{"ok":true}""".toByteArray())
                } else {
                    writeHttpResponse(output, "400 Bad Request", "text/plain", "Bad payload".toByteArray())
                }
                return
            }

            val wsKey = headers["sec-websocket-key"]
            if (wsKey == null || !headers["upgrade"].equals("websocket", ignoreCase = true)) {
                writeHttpResponse(output, "404 Not Found", "text/plain", "SONGLY Room Host".toByteArray())
                return
            }

            val acceptKey = computeWebSocketAccept(wsKey)
            val handshake = buildString {
                append("HTTP/1.1 101 Switching Protocols\r\n")
                append("Upgrade: websocket\r\n")
                append("Connection: Upgrade\r\n")
                append("Sec-WebSocket-Accept: $acceptKey\r\n\r\n")
            }
            output.write(handshake.toByteArray(Charsets.ISO_8859_1))
            output.flush()

            val peer = ClientPeer(sock, output)
            peers += peer
            try {
                readWebSocketLoop(input, peer)
            } catch (e: Exception) {
                Timber.d(e, "WebSocket peer disconnected: ${peer.displayName}")
            } finally {
                val wasAuth = peer.authenticated
                peers.remove(peer)
                runCatching { peer.close() }
                if (wasAuth) notifyMemberList()
            }
        }
    }

    private fun readWebSocketLoop(input: InputStream, peer: ClientPeer) {
        while (true) {
            val b1 = input.read()
            if (b1 < 0) break
            val b2 = input.read()
            if (b2 < 0) break

            val opcode = b1 and 0x0F
            val masked = (b2 and 0x80) != 0
            var len = (b2 and 0x7F).toLong()
            if (len == 126L) {
                len = ((readByte(input) shl 8) or readByte(input)).toLong()
            } else if (len == 127L) {
                var v = 0L
                repeat(8) { v = (v shl 8) or readByte(input).toLong() }
                len = v
            }
            if (len > 1_048_576L || len < 0L) break

            val mask = if (masked) ByteArray(4) { readByte(input).toByte() } else null
            val payload = ByteArray(len.toInt())
            var off = 0
            while (off < payload.size) {
                val r = input.read(payload, off, payload.size - off)
                if (r < 0) throw EOFException("Unexpected EOF")
                off += r
            }
            if (mask != null) {
                for (i in payload.indices) {
                    payload[i] = (payload[i].toInt() xor mask[i % 4].toInt()).toByte()
                }
            }

            when (opcode) {
                0x8 -> break // Close
                0x9 -> peer.sendControlFrame(0xA, payload) // Pong
                0x1 -> {
                    val msg = String(payload, Charsets.UTF_8)
                    handleIncomingMessage(peer, msg)
                }
            }
        }
    }

    private fun encodeForPeer(peer: ClientPeer, env: SyncEnvelope): String =
        if (peer.prefersSealed) SyncJson.encodeSealed(env, pairingPin) else SyncJson.encode(env)

    private fun handleIncomingMessage(peer: ClientPeer, raw: String) {
        val isSealedFrame = raw.startsWith("ENC1:")
        if (isSealedFrame) peer.prefersSealed = true
        val env = SyncJson.decodeSealedOrNull(raw, pairingPin)
            ?: SyncJson.decodeOrNull(raw)
            ?: return
        when (env.type) {
            "JOIN" -> {
                if (env.pin.trim() != pairingPin) {
                    peer.sendTextFrame(
                        encodeForPeer(
                            peer,
                            SyncEnvelope(
                                type = "WELCOME",
                                accepted = false,
                                error = "Invalid 6-digit pairing PIN"
                            )
                        )
                    )
                    peer.close()
                    return
                }
                peer.displayName = env.name.trim().ifBlank { "Guest" }
                peer.senderId = env.senderId.ifBlank { peer.displayName }
                peer.handle = env.senderHandle.trim()
                peer.authenticated = true

                val snapshot = hostStateProvider()
                peer.sendTextFrame(
                    encodeForPeer(
                        peer,
                        snapshot.copy(
                            type = "WELCOME",
                            roomCode = roomCode,
                            hostName = hostName,
                            members = memberNames(),
                            memberInfos = memberInfos(),
                            serverNowMs = System.currentTimeMillis(),
                            accepted = true
                        )
                    )
                )
                notifyMemberList()
            }
            "PING" -> {
                peer.sendTextFrame(
                    encodeForPeer(
                        peer,
                        SyncEnvelope(
                            type = "PONG",
                            clientSentMs = env.clientSentMs,
                            serverNowMs = System.currentTimeMillis()
                        )
                    )
                )
            }
            "CLIENT_CONTROL", "QUEUE_SUGGEST" -> {
                if (!peer.authenticated) return
                onClientControl(env)
            }
            "REACTION", "CHAT" -> {
                if (!peer.authenticated) return
                val stamped = env.copy(
                    hostName = peer.displayName,
                    senderHandle = env.senderHandle.ifBlank { peer.handle },
                    serverNowMs = System.currentTimeMillis()
                )
                onChatOrReaction(stamped)
                broadcast(stamped)
            }
            "LEAVE" -> {
                peer.authenticated = false
                peer.close()
            }
        }
    }

    private fun notifyMemberList() {
        val authCount = peers.count { it.authenticated }
        onActiveLanPeersChanged(authCount)
        val members = memberNames()
        onMembersChanged(members)
        broadcast(
            SyncEnvelope(
                type = "MEMBERS",
                members = members,
                memberInfos = memberInfos(),
                serverNowMs = System.currentTimeMillis()
            )
        )
    }

    private fun readHttpHeaderBlock(input: InputStream): ByteArray? {
        val baos = ByteArrayOutputStream(512)
        var state = 0
        while (baos.size() < 16_384) {
            val b = input.read()
            if (b < 0) return null
            baos.write(b)
            state = when (state) {
                0 -> if (b == '\r'.code) 1 else 0
                1 -> if (b == '\n'.code) 2 else if (b == '\r'.code) 1 else 0
                2 -> if (b == '\r'.code) 3 else 0
                3 -> if (b == '\n'.code) 4 else 0
                else -> 0
            }
            if (state == 4) return baos.toByteArray()
        }
        return null
    }

    private fun writeHttpResponse(out: OutputStream, status: String, contentType: String, body: ByteArray) {
        val header = "HTTP/1.1 $status\r\nContent-Type: $contentType\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n"
        out.write(header.toByteArray(Charsets.ISO_8859_1))
        out.write(body)
        out.flush()
    }

    private fun readByte(input: InputStream): Int {
        val b = input.read()
        if (b < 0) throw EOFException("Socket closed")
        return b
    }

    private class ClientPeer(
        private val socket: Socket,
        private val output: OutputStream
    ) {
        @Volatile var authenticated: Boolean = false
        @Volatile var prefersSealed: Boolean = false
        @Volatile var displayName: String = "Guest"
        @Volatile var senderId: String = ""
        @Volatile var handle: String = ""
        private val writeLock = Any()

        fun sendTextFrame(text: String) {
            sendFrame(0x1, text.toByteArray(Charsets.UTF_8))
        }

        fun sendControlFrame(opcode: Int, data: ByteArray) {
            sendFrame(opcode, data)
        }

        private fun sendFrame(opcode: Int, data: ByteArray) {
            synchronized(writeLock) {
                output.write(0x80 or opcode)
                val len = data.size
                when {
                    len <= 125 -> output.write(len)
                    len <= 65_535 -> {
                        output.write(126)
                        output.write((len ushr 8) and 0xFF)
                        output.write(len and 0xFF)
                    }
                    else -> {
                        output.write(127)
                        val longLen = len.toLong()
                        for (shift in 56 downTo 0 step 8) {
                            output.write(((longLen ushr shift) and 0xFFL).toInt())
                        }
                    }
                }
                output.write(data)
                output.flush()
            }
        }

        fun close() {
            runCatching { socket.close() }
        }
    }

    private fun escapeJson(value: String): String =
        value.replace("\\", "\\\\").replace("\"", "\\\"")

    companion object {
        private const val WS_MAGIC = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"

        fun computeWebSocketAccept(clientKey: String): String {
            val md = MessageDigest.getInstance("SHA-1")
            val digest = md.digest((clientKey.trim() + WS_MAGIC).toByteArray(Charsets.US_ASCII))
            // Use java.util.Base64 when running unit tests cleanly under JVM, fallback Android Base64 safely
            return java.util.Base64.getEncoder().encodeToString(digest)
        }

        fun findLanIpv4Address(): String? = findAllLanIpv4Addresses().firstOrNull()

        fun findAllLanIpv4Addresses(): List<String> = runCatching {
            NetworkInterface.getNetworkInterfaces()?.toList()
                ?.filter { it.isUp && !it.isLoopback && !it.isVirtual }
                ?.flatMap { iface ->
                    val name = iface.name.lowercase()
                    val priority = when {
                        name.startsWith("ap") || name.startsWith("swlan") -> 0
                        name.startsWith("wlan") -> 1
                        else -> 2
                    }
                    iface.inetAddresses.toList()
                        .filterIsInstance<Inet4Address>()
                        .filter { !it.isLoopbackAddress && it.isSiteLocalAddress }
                        .map { addr -> priority to addr.hostAddress }
                }
                ?.sortedWith(compareBy<Pair<Int, String?>> { it.first }.thenByDescending { it.second?.startsWith("192.168.") == true })
                ?.mapNotNull { it.second }
                ?.distinct()
                .orEmpty()
        }.getOrDefault(emptyList())
    }
}
