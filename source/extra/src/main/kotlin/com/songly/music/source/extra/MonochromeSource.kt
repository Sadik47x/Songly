package com.songly.music.source.extra

import com.songly.music.core.database.UserPreferencesRepository
import com.songly.music.core.model.AudioSourceType
import com.songly.music.core.model.StreamInfo
import com.songly.music.core.model.Track
import com.songly.music.source.api.MusicSource
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import timber.log.Timber

/**
 * Monochrome FLAC lossless [MusicSource].
 */
@Singleton
class MonochromeSource @Inject constructor(
    private val httpClient: OkHttpClient,
    private val json: Json,
    private val prefs: UserPreferencesRepository
) : MusicSource {

    override val sourceType: AudioSourceType = AudioSourceType.MONOCHROME
    override val displayName: String = "Saturn"

    // Fail fast (3.5s) and cool down 2 minutes when tracks.monochrome.st is down so ExoPlayer never stalls 25s.
    private val fastClient: OkHttpClient = httpClient.newBuilder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(3500, TimeUnit.MILLISECONDS)
        .writeTimeout(3, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var circuitOpenUntilMs: Long = 0L

    private fun isCircuitOpen(): Boolean = System.currentTimeMillis() < circuitOpenUntilMs
    private fun tripCircuit() {
        circuitOpenUntilMs = System.currentTimeMillis() + 120_000L
    }

    override suspend fun searchTracks(query: String, limit: Int): Result<List<Track>> =
        withContext(Dispatchers.IO) {
            runCatching {
                if (isCircuitOpen()) error("Saturn temporarily unreachable")
                val trimmed = query.trim()
                if (trimmed.isEmpty()) return@runCatching emptyList()
                val encoded = URLEncoder.encode(trimmed, "UTF-8")
                val url = "$BASE_URL/search/tracks?q=$encoded&limit=$limit"
                val req = Request.Builder()
                    .url(url)
                    .header("Accept", "application/json")
                    .header("User-Agent", USER_AGENT)
                    .build()
                val body = try {
                    fastClient.newCall(req).execute().use { resp ->
                        if (resp.code >= 500) {
                            tripCircuit()
                            error("Monochrome HTTP ${resp.code}")
                        }
                        if (!resp.isSuccessful) error("Monochrome HTTP ${resp.code}")
                        resp.body?.string().orEmpty()
                    }
                } catch (io: java.io.IOException) {
                    tripCircuit()
                    throw io
                }
                val root = json.parseToJsonElement(body) as? JsonObject ?: return@runCatching emptyList()
                val tracks = root["tracks"] as? JsonArray ?: return@runCatching emptyList()
                tracks.mapNotNull { el ->
                    val obj = el as? JsonObject ?: return@mapNotNull null
                    if ((obj["playable"] as? JsonPrimitive)?.booleanOrNull == false) {
                        return@mapNotNull null
                    }
                    val id = (obj["trackId"] as? JsonPrimitive)?.contentOrNull
                        ?: (obj["id"] as? JsonPrimitive)?.contentOrNull
                        ?: return@mapNotNull null
                    val title = (obj["title"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                        .ifBlank { return@mapNotNull null }
                    val artist = (obj["artistNames"] as? JsonArray)?.firstOrNull()
                        ?.let { (it as? JsonPrimitive)?.contentOrNull }
                        ?: (obj["artist"] as? JsonPrimitive)?.contentOrNull
                        ?: (obj["artists"] as? JsonArray)?.firstOrNull()?.let {
                            (it as? JsonObject)?.get("name")?.jsonPrimitive?.contentOrNull
                                ?: (it as? JsonPrimitive)?.contentOrNull
                        }
                        ?: "Unknown Artist"
                    val durationSec = (obj["duration"] as? JsonPrimitive)?.longOrNull ?: 0L
                    val cover = (obj["cover"] as? JsonPrimitive)?.contentOrNull
                        ?: (obj["artwork"] as? JsonPrimitive)?.contentOrNull

                    Track(
                        id = "mono_$id",
                        title = title,
                        artist = artist,
                        durationMs = if (durationSec > 1000L) durationSec else durationSec * 1000L,
                        artworkUrl = cover,
                        sourceType = AudioSourceType.MONOCHROME,
                        sourceUri = "songly://mono/$id",
                        mimeType = "audio/flac",
                        bitrateKbps = 1411
                    )
                }.take(limit)
            }
        }

    override suspend fun resolveStream(track: Track): Result<StreamInfo> =
        withContext(Dispatchers.IO) {
            runCatching {
                val trackId = track.sourceUri.removePrefix("songly://mono/")
                    .ifBlank { track.id.removePrefix("mono_") }
                val streamUrl = "$BASE_URL/track/$trackId"
                if (!probeStream(streamUrl)) {
                    error("Monochrome stream unreachable for $trackId")
                }
                StreamInfo(
                    streamUrl = streamUrl,
                    mimeType = "audio/flac",
                    bitrateKbps = 1411,
                    sourceName = "Saturn",
                    qualityLabel = "FLAC Lossless"
                )
            }
        }

    override suspend fun matchAndResolveStream(
        title: String,
        artist: String,
        durationMs: Long
    ): StreamInfo? = withContext(Dispatchers.IO) {
        if (!prefs.settings.first().monochromeEnabled) return@withContext null
        val query = listOf(TrackMatcher.normalizeTitle(title), TrackMatcher.normalizeArtist(artist))
            .filter { it.isNotBlank() }
            .joinToString(" ")
        if (query.isBlank()) return@withContext null

        runCatching {
            val candidates = searchTracks(query, limit = 5).getOrNull().orEmpty()
            val best = candidates
                .mapNotNull { cand ->
                    val score = TrackMatcher.scoreCandidate(
                        targetTitle = title,
                        targetArtist = artist,
                        targetDurationMs = durationMs,
                        candidateTitle = cand.title,
                        candidateArtist = cand.artist,
                        candidateDurationMs = cand.durationMs
                    ) ?: return@mapNotNull null
                    cand to score
                }
                .maxByOrNull { it.second }
                ?.first ?: return@runCatching null

            resolveStream(best).getOrNull()
        }.onFailure {
            Timber.d(it, "Monochrome match skipped for $title")
        }.getOrNull()
    }

    suspend fun testConnection(): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url("$BASE_URL/search/tracks?q=test&limit=1")
                .header("Accept", "application/json")
                .header("User-Agent", USER_AGENT)
                .build()
                fastClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) error("HTTP ${resp.code}")
                    "Saturn engine reachable (FLAC Lossless)"
                }
        }
    }

    private fun probeStream(streamUrl: String): Boolean = runCatching {
        if (isCircuitOpen()) return false
        val req = Request.Builder()
            .url(streamUrl)
            .header("User-Agent", USER_AGENT)
            .header("Range", "bytes=0-32")
            .build()
        fastClient.newCall(req).execute().use { resp ->
            if (resp.code >= 500) tripCircuit()
            resp.isSuccessful
        }
    }.onFailure {
        if (it is java.io.IOException) tripCircuit()
    }.getOrDefault(false)

    companion object {
        private const val BASE_URL = "https://tracks.monochrome.st"
        private const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36"
    }
}
