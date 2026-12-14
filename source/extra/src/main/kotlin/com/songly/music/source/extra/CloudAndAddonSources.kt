package com.songly.music.source.extra

import com.songly.music.core.database.UserPreferencesRepository
import com.songly.music.core.model.AddonEndpoint
import com.songly.music.core.model.AudioSourceType
import com.songly.music.core.model.HomeSection
import com.songly.music.core.model.StreamInfo
import com.songly.music.core.model.Track
import com.songly.music.source.api.MusicSource
import java.net.URI
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import timber.log.Timber

/**
 * Self-hosted Navidrome / Subsonic [MusicSource] for private FLAC/MP3 libraries.
 */
@Singleton
class NavidromeSource @Inject constructor(
    private val httpClient: OkHttpClient,
    private val json: Json,
    private val prefs: UserPreferencesRepository
) : MusicSource {

    override val sourceType: AudioSourceType = AudioSourceType.NAVIDROME
    override val displayName: String = "Neptune"

    override suspend fun searchTracks(query: String, limit: Int): Result<List<Track>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val cfg = prefs.settings.first()
                if (cfg.navidromeUrl.isBlank() || cfg.navidromeUser.isBlank()) {
                    return@runCatching emptyList()
                }
                val auth = buildAuthQuery(cfg.navidromeUser, cfg.navidromePassword)
                val q = URLEncoder.encode(query.trim(), "UTF-8")
                val url = "${cfg.navidromeUrl}/rest/search3?$auth&query=$q&songCount=$limit&albumCount=0&artistCount=0"
                val body = httpClient.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                    if (!resp.isSuccessful) error("Navidrome HTTP ${resp.code}")
                    resp.body?.string().orEmpty()
                }
                val root = json.parseToJsonElement(body) as? JsonObject ?: return@runCatching emptyList()
                val subsonic = root["subsonic-response"] as? JsonObject ?: return@runCatching emptyList()
                val search3 = subsonic["searchResult3"] as? JsonObject ?: return@runCatching emptyList()
                val songs = search3["song"] as? JsonArray ?: return@runCatching emptyList()
                songs.mapNotNull { el ->
                    val obj = el as? JsonObject ?: return@mapNotNull null
                    val id = obj["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                    val title = obj["title"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                    val artist = obj["artist"]?.jsonPrimitive?.contentOrNull ?: "Unknown Artist"
                    val album = obj["album"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val durationSec = obj["duration"]?.jsonPrimitive?.longOrNull ?: 0L
                    val coverArt = obj["coverArt"]?.jsonPrimitive?.contentOrNull
                    val artworkUrl = coverArt?.let {
                        "${cfg.navidromeUrl}/rest/getCoverArt?$auth&id=$it&size=500"
                    }
                    Track(
                        id = "navi_$id",
                        title = title,
                        artist = artist,
                        album = album,
                        durationMs = durationSec * 1000L,
                        artworkUrl = artworkUrl,
                        sourceType = AudioSourceType.NAVIDROME,
                        sourceUri = "songly://navidrome/$id",
                        bitrateKbps = obj["bitRate"]?.jsonPrimitive?.intOrNull
                    )
                }.take(limit)
            }
        }

    override suspend fun getHomeSections(): Result<List<HomeSection>> = Result.success(emptyList())

    override suspend fun resolveStream(track: Track): Result<StreamInfo> =
        withContext(Dispatchers.IO) {
            runCatching {
                val cfg = prefs.settings.first()
                if (cfg.navidromeUrl.isBlank()) error("Navidrome server not configured")
                val id = track.sourceUri.removePrefix("songly://navidrome/")
                    .ifBlank { track.id.removePrefix("navi_") }
                val auth = buildAuthQuery(cfg.navidromeUser, cfg.navidromePassword)
                val streamUrl = "${cfg.navidromeUrl}/rest/stream?$auth&id=$id"
                StreamInfo(
                    streamUrl = streamUrl,
                    mimeType = track.mimeType ?: "audio/flac",
                    bitrateKbps = track.bitrateKbps ?: 1411,
                    sourceName = "Navidrome",
                    qualityLabel = "Cloud Hi-Fi"
                )
            }
        }

    suspend fun testPing(serverUrl: String, user: String, password: String): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val cleanUrl = validateServerUrl(serverUrl)
                val auth = buildAuthQuery(user.trim(), password)
                val body = httpClient.newCall(
                    Request.Builder().url("$cleanUrl/rest/ping?$auth").build()
                ).execute().use { resp ->
                    if (!resp.isSuccessful) error("HTTP ${resp.code}")
                    resp.body?.string().orEmpty()
                }
                if (!body.contains("\"status\":\"ok\"") && !body.contains("\"status\": \"ok\"")) {
                    error("Authentication failed on Navidrome server")
                }
                "Neptune Cloud connected!"
            }
        }

    private fun buildAuthQuery(user: String, password: String): String {
        val salt = UUID.randomUUID().toString().replace("-", "").take(10)
        val md5 = MessageDigest.getInstance("MD5")
            .digest((password + salt).toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        val encodedUser = URLEncoder.encode(user, "UTF-8")
        return "u=$encodedUser&t=$md5&s=$salt&v=1.16.1&c=songly&f=json"
    }
}

@Serializable
private data class AddonSearchPayload(
    val tracks: List<AddonTrackPayload> = emptyList()
)

@Serializable
private data class AddonTrackPayload(
    val id: String = "",
    val title: String = "",
    val artist: String = "",
    val duration: Long? = null,
    val artworkURL: String? = null
)

@Serializable
private data class AddonStreamPayload(
    val url: String = "",
    val format: String = "",
    val quality: String = "",
    val streamQuality: String = "",
    val codec: String? = null
)

/**
 * Custom external extension server [MusicSource] (320 kbps / Lossless addon endpoints).
 */
@Singleton
class CustomAddonSource @Inject constructor(
    baseClient: OkHttpClient,
    private val json: Json,
    private val prefs: UserPreferencesRepository
) : MusicSource {

    override val sourceType: AudioSourceType = AudioSourceType.PLUGIN
    override val displayName: String = "Mercury"

    private val fastClient = baseClient.newBuilder()
        .connectTimeout(7, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .callTimeout(14, TimeUnit.SECONDS)
        .build()

    suspend fun getEndpoints(): List<AddonEndpoint> {
        val raw = prefs.settings.first().customAddonsJson
        return runCatching { json.decodeFromString<List<AddonEndpoint>>(raw) }
            .getOrDefault(emptyList())
    }

    override suspend fun searchTracks(query: String, limit: Int): Result<List<Track>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val endpoints = getEndpoints().filter { it.enabled }
                if (endpoints.isEmpty() || query.isBlank()) return@runCatching emptyList()
                val q = URLEncoder.encode(query.trim(), "UTF-8")
                val collected = mutableListOf<Track>()
                for (endpoint in endpoints) {
                    val base = endpoint.baseUrl.trimEnd('/')
                    val body = runCatching {
                        fastClient.newCall(Request.Builder().url("$base/search?q=$q").build())
                            .execute().use { resp ->
                                if (resp.isSuccessful) resp.body?.string() else null
                            }
                    }.getOrNull() ?: continue

                    val parsed = runCatching { json.decodeFromString<AddonSearchPayload>(body) }
                        .getOrNull()?.tracks.orEmpty()
                    parsed.forEach { item ->
                        if (item.id.isNotBlank() && item.title.isNotBlank()) {
                            collected += Track(
                                id = "ext_${endpoint.id}_${item.id}",
                                title = item.title,
                                artist = item.artist.ifBlank { "Unknown Artist" },
                                durationMs = (item.duration ?: 0L).let { if (it > 1000L) it else it * 1000L },
                                artworkUrl = item.artworkURL,
                                sourceType = AudioSourceType.PLUGIN,
                                sourceUri = "songly://addon/${endpoint.id}/${item.id}"
                            )
                        }
                    }
                }
                collected.distinctBy { it.id }.take(limit)
            }
        }

    override suspend fun resolveStream(track: Track): Result<StreamInfo> =
        withContext(Dispatchers.IO) {
            runCatching {
                if (track.sourceUri.startsWith("songly://addon/")) {
                    val parts = track.sourceUri.removePrefix("songly://addon/").split("/", limit = 2)
                    val epId = parts.getOrNull(0).orEmpty()
                    val itemId = parts.getOrNull(1).orEmpty()
                    val endpoints = getEndpoints().filter { it.enabled }
                    val targetEndpoint = endpoints.firstOrNull { it.id == epId } ?: endpoints.firstOrNull()
                    if (targetEndpoint != null && itemId.isNotBlank()) {
                        val base = targetEndpoint.baseUrl.trimEnd('/')
                        val idUrl = "$base/stream?id=${URLEncoder.encode(itemId, "UTF-8")}"
                        fetchAddonStream(idUrl, targetEndpoint)?.let { return@runCatching it }
                    }
                }
                matchAndResolveStream(track.title, track.artist, track.durationMs)
                    ?: error("Extension stream unavailable for ${track.title}")
            }
        }

    override suspend fun matchAndResolveStream(
        title: String,
        artist: String,
        durationMs: Long
    ): StreamInfo? = withContext(Dispatchers.IO) {
        if (title.isBlank() && artist.isBlank()) return@withContext null
        val endpoints = getEndpoints().filter { it.enabled }
        if (endpoints.isEmpty()) return@withContext null

        val encodedTitle = URLEncoder.encode(title.trim(), "UTF-8")
        val encodedArtist = URLEncoder.encode(artist.trim(), "UTF-8")
        val durSec = (durationMs / 1000L).coerceAtLeast(0L)

        for (endpoint in endpoints) {
            val base = endpoint.baseUrl.trimEnd('/')
            val url = "$base/stream?title=$encodedTitle&artist=$encodedArtist&duration=$durSec"
            fetchAddonStream(url, endpoint)?.let { return@withContext it }
        }
        null
    }

    private fun fetchAddonStream(url: String, endpoint: AddonEndpoint): StreamInfo? {
        val payload = runCatching {
            fastClient.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val text = resp.body?.string().orEmpty()
                json.decodeFromString<AddonStreamPayload>(text)
            }
        }.onFailure {
            Timber.d(it, "Addon ${endpoint.name} failed")
        }.getOrNull() ?: return null

        if (!payload.url.startsWith("https://")) {
            val allowLocal = runCatching {
                val host = URI(payload.url).host?.lowercase().orEmpty()
                payload.url.startsWith("http://") && (host == "localhost" || host == "127.0.0.1" || host.endsWith(".local"))
            }.getOrDefault(false)
            if (!allowLocal) return null
        }

        val isFlac = payload.format.contains("flac", true) ||
            payload.codec.orEmpty().contains("flac", true)
        val qLabel = payload.streamQuality.ifBlank {
            payload.quality.ifBlank { if (isFlac) "FLAC Lossless" else "320 kbps" }
        }
        return StreamInfo(
            streamUrl = payload.url,
            mimeType = if (isFlac) "audio/flac" else "audio/mp4",
            bitrateKbps = if (isFlac) 1411 else 320,
            sourceName = if (endpoint.name.isBlank()) "Mercury" else endpoint.name,
            qualityLabel = qLabel
        )
    }

    suspend fun testEndpoint(baseUrl: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val clean = validateServerUrl(baseUrl)
            fastClient.newCall(Request.Builder().url("$clean/search?q=test").build()).execute().use { resp ->
                if (!resp.isSuccessful) error("HTTP ${resp.code}")
                "Extension server reachable"
            }
        }
    }
}

internal fun validateServerUrl(rawUrl: String): String {
    val clean = rawUrl.trim().trimEnd('/')
    val uri = runCatching { URI(clean) }.getOrNull() ?: error("Invalid URL format")
    val scheme = uri.scheme?.lowercase().orEmpty()
    val host = uri.host?.lowercase().orEmpty()
    if (host.isBlank()) error("Invalid server host")
    when (scheme) {
        "https" -> return clean
        "http" -> {
            val isLocal = host == "localhost" || host == "127.0.0.1" || host == "10.0.2.2" || host.endsWith(".local")
            if (!isLocal) error("Use https:// for remote servers (http:// allowed only on localhost / .local)")
            return clean
        }
        else -> error("URL must start with https://")
    }
}
