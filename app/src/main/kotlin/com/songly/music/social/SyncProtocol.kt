package com.songly.music.social

import com.songly.music.core.model.Track
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.math.abs
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class RoomMemberInfo(
    val senderId: String = "",
    val displayName: String = "",
    val handle: String = "",
    val isHost: Boolean = false
)

@Serializable
data class SyncEnvelope(
    val type: String,
    val senderId: String = "",
    val senderHandle: String = "",
    val targetSenderId: String = "",
    val name: String = "",
    val pin: String = "",
    val roomCode: String = "",
    val hostName: String = "",
    val members: List<String> = emptyList(),
    val memberInfos: List<RoomMemberInfo> = emptyList(),
    val queue: List<Track> = emptyList(),
    val activeTrack: Track? = null,
    val currentIndex: Int = 0,
    val positionMs: Long = 0L,
    val isPlaying: Boolean = false,
    val allowParticipantControl: Boolean = false,
    val allowGuestQueueSuggestions: Boolean = false,
    val lanPort: Int = 0,
    val lanHosts: List<String> = emptyList(),
    val queueRequesters: Map<String, String> = emptyMap(),
    val senderTasteJson: String = "",
    val memberTasteMap: Map<String, String> = emptyMap(),
    val serverNowMs: Long = 0L,
    val clientSentMs: Long = 0L,
    val executeAtServerMs: Long = 0L,
    val actionId: String = "",
    val ackActionId: String = "",
    val admittedIds: List<String> = emptyList(),
    val inviteToken: String = "",
    val emoji: String = "",
    val text: String = "",
    val accepted: Boolean = true,
    val error: String? = null
)

object SyncJson {
    private const val E2EE_PREFIX = "ENC1:"
    private const val GCM_TAG_BITS = 128
    private const val GCM_IV_BYTES = 12
    private val rng = SecureRandom()

    val codec: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun encode(envelope: SyncEnvelope): String = codec.encodeToString(SyncEnvelope.serializer(), envelope)

    fun decodeOrNull(raw: String): SyncEnvelope? =
        runCatching { codec.decodeFromString(SyncEnvelope.serializer(), raw) }.getOrNull()

    /**
     * Encrypts [envelope] with AES-256-GCM using a key derived from the shared Party PIN so public
     * MQTT/ntfy relays never observe usernames, track titles, queues, or chat messages in plaintext.
     */
    fun encodeSealed(envelope: SyncEnvelope, pin: String): String {
        val plainBytes = encode(envelope).toByteArray(Charsets.UTF_8)
        val iv = ByteArray(GCM_IV_BYTES).also { rng.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, deriveRoomKey(pin), GCMParameterSpec(GCM_TAG_BITS, iv))
        val cipherBytes = cipher.doFinal(plainBytes)
        val combined = ByteArray(iv.size + cipherBytes.size)
        System.arraycopy(iv, 0, combined, 0, iv.size)
        System.arraycopy(cipherBytes, 0, combined, iv.size, cipherBytes.size)
        return E2EE_PREFIX + Base64.getEncoder().encodeToString(combined)
    }

    /**
     * Decrypts an [ENC1:] packet using [pin]; rejects unsealed or tampered packets cleanly.
     */
    fun decodeSealedOrNull(raw: String, pin: String): SyncEnvelope? {
        if (!raw.startsWith(E2EE_PREFIX)) return null
        return runCatching {
            val combined = Base64.getDecoder().decode(raw.removePrefix(E2EE_PREFIX))
            if (combined.size <= GCM_IV_BYTES + 16) return@runCatching null
            val iv = combined.copyOfRange(0, GCM_IV_BYTES)
            val cipherBytes = combined.copyOfRange(GCM_IV_BYTES, combined.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, deriveRoomKey(pin), GCMParameterSpec(GCM_TAG_BITS, iv))
            val plainJson = String(cipher.doFinal(cipherBytes), Charsets.UTF_8)
            decodeOrNull(plainJson)
        }.getOrNull()
    }

    private fun deriveRoomKey(pin: String): SecretKeySpec {
        val normalized = pin.trim().uppercase()
        val keyBytes = MessageDigest.getInstance("SHA-256")
            .digest("songly:room-e2ee:v1:$normalized".toByteArray(Charsets.UTF_8))
        return SecretKeySpec(keyBytes, "AES")
    }

    /**
     * Slices [queue] around [currentIndex] to keep synced packets well below ntfy/MQTT payload limits
     * while preserving the currently playing track and upcoming items.
     */
    fun fitQueueWindow(
        queue: List<Track>,
        currentIndex: Int,
        maxTracks: Int = 6
    ): Pair<List<Track>, Int> {
        if (queue.isEmpty()) return emptyList<Track>() to 0
        val safeIdx = currentIndex.coerceIn(0, queue.lastIndex)
        val count = maxTracks.coerceAtLeast(1)
        if (queue.size <= count) {
            return queue to safeIdx
        }
        val start = (safeIdx - 1).coerceAtLeast(0).coerceAtMost(queue.size - count)
        val end = (start + count).coerceAtMost(queue.size)
        return queue.subList(start, end).toList() to (safeIdx - start).coerceIn(0, (end - start - 1).coerceAtLeast(0))
    }
}

object SyncPinHelper {
    fun onlineTopicForPin(pin: String): String {
        val normalized = pin.trim().uppercase()
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("songly:online-party:v1:$normalized".toByteArray(Charsets.UTF_8))
        val hex = digest.joinToString("") { "%02x".format(it) }.take(24)
        return "songly/party/v1/$hex"
    }
}

data class DriftDecision(
    val targetPositionMs: Long,
    val shouldSeek: Boolean,
    val driftMs: Long,
    val signedDriftMs: Long = 0L,
    val recommendedSpeed: Float = 1.0f
)

/**
 * Rolling min-RTT NTP clock offset estimator.
 * Selecting the minimum-RTT packet in a short window isolates symmetric propagation delay and
 * eliminates cellular/distance jitter across long-distance networks.
 */
class SyncClockTracker(private val maxSamples: Int = 6) {
    private data class Sample(val rttMs: Long, val offsetMs: Long, val recordedAtMs: Long)

    private val lock = Any()
    private val samples = ArrayDeque<Sample>()

    @Volatile
    var bestOffsetMs: Long = 0L
        private set

    @Volatile
    var bestRttMs: Long = 0L
        private set

    @Volatile
    var sampleCount: Int = 0
        private set

    fun recordSample(clientSentMs: Long, serverNowMs: Long, clientRecvMs: Long): Long {
        val rtt = (clientRecvMs - clientSentMs).coerceIn(0L, 5_000L)
        val midpoint = serverNowMs + rtt / 2L
        val sampleOffset = midpoint - clientRecvMs
        synchronized(lock) {
            while (samples.isNotEmpty() && (clientRecvMs - samples.first().recordedAtMs) > 45_000L) {
                samples.removeFirst()
            }
            if (samples.isNotEmpty() && rtt > 2_500L) {
                return bestOffsetMs
            }
            samples.addLast(Sample(rttMs = rtt, offsetMs = sampleOffset, recordedAtMs = clientRecvMs))
            while (samples.size > maxSamples) {
                samples.removeFirst()
            }
            val minSample = samples.minByOrNull { it.rttMs }
            if (minSample != null) {
                bestOffsetMs = minSample.offsetMs
                bestRttMs = minSample.rttMs
            }
            sampleCount = samples.size
            return bestOffsetMs
        }
    }

    fun reset() {
        synchronized(lock) {
            samples.clear()
            bestOffsetMs = 0L
            bestRttMs = 0L
            sampleCount = 0
        }
    }
}

/**
 * Clock-offset and distance-compensated drift calculator using deadband hysteresis so wireless
 * playback never stutters or toggles Sonic resampling speed on tiny AudioTrack jitter.
 */
object SyncDriftCalculator {

    const val DRIFT_TOLERANCE_MS = 550L
    const val MICRO_SYNC_DEADBAND_MS = 95L
    const val ELASTIC_ENGAGE_THRESHOLD_MS = 105L
    const val ELASTIC_RELEASE_THRESHOLD_MS = 45L

    fun evaluate(
        remotePositionMs: Long,
        remoteIsPlaying: Boolean,
        remoteServerTimestampMs: Long,
        estimatedServerOffsetMs: Long,
        localNowMs: Long,
        localPositionMs: Long,
        currentPlaybackSpeed: Float = 1.0f,
        audioOutputOffsetMs: Long = 0L
    ): DriftDecision {
        val elapsedSinceServerMs = if (remoteIsPlaying && remoteServerTimestampMs > 0L) {
            val serverNowEstimate = localNowMs + estimatedServerOffsetMs
            (serverNowEstimate - remoteServerTimestampMs).coerceIn(0L, 20_000L)
        } else {
            0L
        }
        val expectedPos = (remotePositionMs + elapsedSinceServerMs + audioOutputOffsetMs).coerceAtLeast(0L)
        val signedDrift = expectedPos - localPositionMs
        val absDrift = abs(signedDrift)
        val shouldSeek = absDrift > DRIFT_TOLERANCE_MS
        val alreadyElastic = abs(currentPlaybackSpeed - 1.0f) >= 0.005f
        val speed = when {
            !remoteIsPlaying || shouldSeek -> 1.0f
            alreadyElastic && absDrift <= ELASTIC_RELEASE_THRESHOLD_MS -> 1.0f
            !alreadyElastic && absDrift <= ELASTIC_ENGAGE_THRESHOLD_MS -> 1.0f
            signedDrift > 350L -> 1.035f
            signedDrift > 0L -> 1.018f
            signedDrift < -350L -> 0.965f
            else -> 0.982f
        }
        return DriftDecision(
            targetPositionMs = expectedPos,
            shouldSeek = shouldSeek,
            driftMs = absDrift,
            signedDriftMs = signedDrift,
            recommendedSpeed = speed
        )
    }
}
