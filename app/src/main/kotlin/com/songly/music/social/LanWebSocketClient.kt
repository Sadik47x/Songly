package com.songly.music.social

import android.content.Context
import android.net.wifi.WifiManager
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.security.SecureRandom
import java.util.Base64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Direct encrypted RFC-6455 LAN socket client connecting strictly to RFC-1918 private subnet IPs
 * (e.g., Android Hotspot / Same Wi-Fi), bypassing OkHttp's global internet cleartext restriction
 * while keeping every payload AES-256-GCM sealed with the room PIN.
 */
class LanWebSocketClient(
    private val hostIp: String,
    private val port: Int,
    private val pin: String,
    private val scope: CoroutineScope,
    private val onOpen: (LanWebSocketClient) -> Unit,
    private val onMessage: (String) -> Unit,
    private val onClosedOrFailed: (String) -> Unit
) {
    private val writeLock = Any()
    private val rng = SecureRandom()

    @Volatile private var socket: Socket? = null
    @Volatile private var output: OutputStream? = null
    @Volatile private var closed = false
    private var readJob: Job? = null

    fun connect() {
        if (!isPrivateLanIpv4(hostIp) || port !in 1..65_535) {
            onClosedOrFailed("Non-private IP rejected ($hostIp:$port)")
            return
        }
        readJob = scope.launch(Dispatchers.IO) {
            try {
                val sock = Socket()
                sock.tcpNoDelay = true
                sock.connect(InetSocketAddress(hostIp, port), 2_200)
                socket = sock
                val input = BufferedInputStream(sock.getInputStream())
                val out = sock.getOutputStream()
                output = out

                val keyBytes = ByteArray(16).also { rng.nextBytes(it) }
                val secKey = Base64.getEncoder().encodeToString(keyBytes)
                val req = buildString {
                    append("GET / HTTP/1.1\r\n")
                    append("Host: $hostIp:$port\r\n")
                    append("Upgrade: websocket\r\n")
                    append("Connection: Upgrade\r\n")
                    append("Sec-WebSocket-Key: $secKey\r\n")
                    append("Sec-WebSocket-Version: 13\r\n\r\n")
                }
                out.write(req.toByteArray(Charsets.ISO_8859_1))
                out.flush()

                val headerBytes = readHttpHeaderBlock(input) ?: error("No handshake response")
                val headerText = headerBytes.toString(Charsets.ISO_8859_1)
                if (!headerText.startsWith("HTTP/1.1 101")) {
                    error("Unexpected LAN handshake: ${headerText.lineSequence().firstOrNull()}")
                }

                onOpen(this@LanWebSocketClient)
                readFrameLoop(input)
            } catch (e: Exception) {
                if (!closed) {
                    onClosedOrFailed(e.message ?: "LAN socket closed")
                }
            } finally {
                close()
            }
        }
    }

    fun sendSealed(envelope: SyncEnvelope): Boolean {
        val text = SyncJson.encodeSealed(envelope, pin)
        return sendFrame(0x1, text.toByteArray(Charsets.UTF_8))
    }

    private fun sendFrame(opcode: Int, data: ByteArray): Boolean {
        if (closed) return false
        val out = output ?: return false
        return runCatching {
            synchronized(writeLock) {
                val mask = ByteArray(4).also { rng.nextBytes(it) }
                out.write(0x80 or opcode)
                val len = data.size
                when {
                    len <= 125 -> out.write(0x80 or len)
                    len <= 65_535 -> {
                        out.write(0x80 or 126)
                        out.write((len ushr 8) and 0xFF)
                        out.write(len and 0xFF)
                    }
                    else -> {
                        out.write(0x80 or 127)
                        val longLen = len.toLong()
                        for (shift in 56 downTo 0 step 8) {
                            out.write(((longLen ushr shift) and 0xFFL).toInt())
                        }
                    }
                }
                out.write(mask)
                val masked = ByteArray(len)
                for (i in 0 until len) {
                    masked[i] = (data[i].toInt() xor mask[i % 4].toInt()).toByte()
                }
                out.write(masked)
                out.flush()
            }
            true
        }.getOrElse {
            close()
            false
        }
    }

    private fun readFrameLoop(input: InputStream) {
        while (!closed && scope.isActive) {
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
            if (len < 0L || len > 1_048_576L) break

            val mask = if (masked) ByteArray(4) { readByte(input).toByte() } else null
            val payload = ByteArray(len.toInt())
            var off = 0
            while (off < payload.size) {
                val r = input.read(payload, off, payload.size - off)
                if (r < 0) throw EOFException("Unexpected LAN EOF")
                off += r
            }
            if (mask != null) {
                for (i in payload.indices) {
                    payload[i] = (payload[i].toInt() xor mask[i % 4].toInt()).toByte()
                }
            }

            when (opcode) {
                0x8 -> break
                0x9 -> sendFrame(0xA, payload)
                0x1 -> onMessage(String(payload, Charsets.UTF_8))
            }
        }
        if (!closed) {
            onClosedOrFailed("LAN peer disconnected")
        }
    }

    fun close() {
        if (closed) return
        closed = true
        runCatching { socket?.close() }
        socket = null
        output = null
        readJob?.cancel()
        readJob = null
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

    private fun readByte(input: InputStream): Int {
        val b = input.read()
        if (b < 0) throw EOFException("Socket closed")
        return b
    }

    companion object {
        fun isPrivateLanIpv4(ip: String): Boolean {
            val parts = ip.trim().split('.')
            if (parts.size != 4) return false
            val a = parts[0].toIntOrNull() ?: return false
            val b = parts[1].toIntOrNull() ?: return false
            val c = parts[2].toIntOrNull() ?: return false
            val d = parts[3].toIntOrNull() ?: return false
            if (c !in 0..255 || d !in 0..255) return false
            return a == 10 || (a == 192 && b == 168) || (a == 172 && b in 16..31)
        }

        @Suppress("DEPRECATION")
        fun localGatewayProbeIps(context: Context): List<String> = runCatching {
            val out = LinkedHashSet<String>()
            val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val gw = wifi?.dhcpInfo?.gateway ?: 0
            if (gw != 0) {
                val ip = "${gw and 0xFF}.${(gw shr 8) and 0xFF}.${(gw shr 16) and 0xFF}.${(gw shr 24) and 0xFF}"
                if (isPrivateLanIpv4(ip)) out.add(ip)
            }
            NetworkInterface.getNetworkInterfaces()?.toList()
                ?.filter { it.isUp && !it.isLoopback && !it.isVirtual }
                ?.flatMap { it.inetAddresses.toList() }
                ?.filterIsInstance<Inet4Address>()
                ?.filter { !it.isLoopbackAddress && it.isSiteLocalAddress }
                ?.forEach { addr ->
                    val prefix = addr.hostAddress?.substringBeforeLast('.') ?: return@forEach
                    val candidate = "$prefix.1"
                    if (isPrivateLanIpv4(candidate)) out.add(candidate)
                }
            out.toList()
        }.getOrDefault(emptyList())
    }
}
