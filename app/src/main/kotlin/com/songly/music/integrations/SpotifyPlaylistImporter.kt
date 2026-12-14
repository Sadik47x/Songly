package com.songly.music.integrations

import com.songly.music.core.database.dao.PlaylistDao
import com.songly.music.core.database.dao.TrackDao
import com.songly.music.core.database.entity.PlaylistEntity
import com.songly.music.core.database.entity.PlaylistTrackCrossRef
import com.songly.music.core.database.entity.toEntity
import com.songly.music.core.model.AudioSourceType
import com.songly.music.core.model.Track
import com.songly.music.playback.RadioTrackFilter
import com.songly.music.source.api.SourceRegistry
import com.songly.music.source.extra.TrackMatcher
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.floor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import timber.log.Timber

data class SpotifySeedTrack(
    val title: String,
    val artist: String,
    val durationMs: Long
)

data class ParsedSpotifyCollection(
    val title: String,
    val artworkUrl: String?,
    val tracks: List<SpotifySeedTrack>
)

data class SpotifyImportProgress(
    val isImporting: Boolean = false,
    val statusText: String = "",
    val completedCount: Int = 0,
    val totalCount: Int = 0
)

object SpotifyEmbedParser {

    private val SPOTIFY_URL_REGEX =
        Regex("""spotify\.com/(?:intl-[a-z-]+/)?(?:embed/)?(playlist|album|track)/([A-Za-z0-9]+)""", RegexOption.IGNORE_CASE)
    private val NEXT_DATA_REGEX =
        Regex("""<script\s+id="__NEXT_DATA__"[^>]*>(.*?)</script>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val lenientJson = Json { ignoreUnknownKeys = true }

    fun extractTarget(rawInput: String): Pair<String, String>? {
        val trimmed = rawInput.trim()
        val match = SPOTIFY_URL_REGEX.find(trimmed)
        if (match != null) {
            return match.groupValues[1].lowercase() to match.groupValues[2]
        }
        val uriMatch = Regex("""spotify:(playlist|album|track):([A-Za-z0-9]+)""").find(trimmed)
        if (uriMatch != null) {
            return uriMatch.groupValues[1].lowercase() to uriMatch.groupValues[2]
        }
        if (trimmed.matches(Regex("^[A-Za-z0-9]{20,24}$"))) {
            return "playlist" to trimmed
        }
        return null
    }

    fun parseEmbedHtml(html: String): ParsedSpotifyCollection? = runCatching {
        val nextMatch = NEXT_DATA_REGEX.find(html) ?: return@runCatching null
        val root = lenientJson.parseToJsonElement(nextMatch.groupValues[1]) as? JsonObject
            ?: return@runCatching null
        val entity = root["props"]?.let { it as? JsonObject }
            ?.get("pageProps")?.let { it as? JsonObject }
            ?.get("state")?.let { it as? JsonObject }
            ?.get("data")?.let { it as? JsonObject }
            ?.get("entity")?.let { it as? JsonObject }
            ?: return@runCatching null

        val name = cleanText(entity["name"]?.jsonPrimitive?.contentOrNull.orEmpty())
            .ifBlank { cleanText(entity["title"]?.jsonPrimitive?.contentOrNull.orEmpty()) }
            .ifBlank { "Imported Spotify Mix" }

        val coverUrl = (entity["coverArt"] as? JsonObject)
            ?.get("sources")?.let { it as? JsonArray }
            ?.firstOrNull()?.let { it as? JsonObject }
            ?.get("url")?.jsonPrimitive?.contentOrNull

        val rawList = entity["trackList"] as? JsonArray
        val seeds = if (rawList != null) {
            rawList.mapNotNull { el ->
                val item = el as? JsonObject ?: return@mapNotNull null
                val title = cleanText(item["title"]?.jsonPrimitive?.contentOrNull.orEmpty())
                    .ifBlank { return@mapNotNull null }
                val artist = cleanText(item["subtitle"]?.jsonPrimitive?.contentOrNull.orEmpty())
                val dur = item["duration"]?.jsonPrimitive?.longOrNull ?: 0L
                SpotifySeedTrack(title = title, artist = artist, durationMs = dur)
            }
        } else {
            val singleTitle = cleanText(entity["title"]?.jsonPrimitive?.contentOrNull.orEmpty())
            if (singleTitle.isBlank()) emptyList() else {
                listOf(
                    SpotifySeedTrack(
                        title = singleTitle,
                        artist = cleanText(entity["subtitle"]?.jsonPrimitive?.contentOrNull.orEmpty()),
                        durationMs = entity["duration"]?.jsonPrimitive?.longOrNull ?: 0L
                    )
                )
            }
        }

        if (seeds.isEmpty()) null else ParsedSpotifyCollection(name, coverUrl, seeds)
    }.getOrNull()

    fun extractAccessTokenFromHtml(html: String): String? =
        Regex(""""accessToken"\s*:\s*"([^"]+)"""")
            .find(html)
            ?.groupValues
            ?.getOrNull(1)
            ?.takeIf { it.length > 20 }

    /**
     * Parses a page from Spotify's internal Pathfinder `fetchPlaylist` GraphQL response.
     * Returns pair of (totalCount, pageTracks).
     */
    fun parsePathfinderPlaylistPage(jsonText: String): Pair<Int, List<SpotifySeedTrack>>? = runCatching {
        val root = lenientJson.parseToJsonElement(jsonText) as? JsonObject ?: return@runCatching null
        val content = root["data"]?.let { it as? JsonObject }
            ?.get("playlistV2")?.let { it as? JsonObject }
            ?.get("content")?.let { it as? JsonObject }
            ?: return@runCatching null
        val total = content["totalCount"]?.jsonPrimitive?.intOrNull ?: 0
        val items = content["items"] as? JsonArray ?: return@runCatching (total to emptyList())
        val seeds = items.mapNotNull { elem ->
            val data = (elem as? JsonObject)
                ?.get("itemV2")?.let { it as? JsonObject }
                ?.get("data")?.let { it as? JsonObject }
                ?: return@mapNotNull null
            val title = cleanText(data["name"]?.jsonPrimitive?.contentOrNull.orEmpty())
                .ifBlank { return@mapNotNull null }
            val artists = (data["artists"] as? JsonObject)
                ?.get("items")?.let { it as? JsonArray }
                ?.mapNotNull { a ->
                    val name = ((a as? JsonObject)?.get("profile") as? JsonObject)
                        ?.get("name")?.jsonPrimitive?.contentOrNull
                    cleanText(name.orEmpty()).ifBlank { null }
                }?.joinToString(", ")
                .orEmpty()
            val durMs = ((data["trackDuration"] as? JsonObject) ?: (data["duration"] as? JsonObject))
                ?.get("totalMilliseconds")?.jsonPrimitive?.longOrNull
                ?: data["durationMs"]?.jsonPrimitive?.longOrNull
                ?: 0L
            SpotifySeedTrack(title = title, artist = artists, durationMs = durMs)
        }
        total to seeds
    }.getOrNull()

    /**
     * Parses a page from Spotify's Web REST `playlists/{id}/tracks` or `albums/{id}/tracks` endpoint.
     */
    fun parseRestPlaylistPage(jsonText: String): Pair<Int, List<SpotifySeedTrack>>? = runCatching {
        val root = lenientJson.parseToJsonElement(jsonText) as? JsonObject ?: return@runCatching null
        val total = root["total"]?.jsonPrimitive?.intOrNull ?: 0
        val items = root["items"] as? JsonArray ?: return@runCatching (total to emptyList())
        val seeds = items.mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            val trackObj = (obj["track"] as? JsonObject) ?: obj
            val title = cleanText(trackObj["name"]?.jsonPrimitive?.contentOrNull.orEmpty())
                .ifBlank { return@mapNotNull null }
            val artists = (trackObj["artists"] as? JsonArray)
                ?.mapNotNull { a ->
                    cleanText((a as? JsonObject)?.get("name")?.jsonPrimitive?.contentOrNull.orEmpty())
                        .ifBlank { null }
                }?.joinToString(", ")
                .orEmpty()
            val durMs = trackObj["duration_ms"]?.jsonPrimitive?.longOrNull ?: 0L
            SpotifySeedTrack(title = title, artist = artists, durationMs = durMs)
        }
        total to seeds
    }.getOrNull()

    internal fun generateTotp(secretBase32: String, serverTimeSec: Long): String {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
        val cleaned = secretBase32.uppercase().replace("=", "")
        val keyBytes = ArrayList<Byte>(cleaned.length * 5 / 8 + 1)
        var buffer = 0
        var bitsLeft = 0
        for (c in cleaned) {
            val v = alphabet.indexOf(c)
            if (v < 0) continue
            buffer = (buffer shl 5) or v
            bitsLeft += 5
            if (bitsLeft >= 8) {
                bitsLeft -= 8
                keyBytes.add(((buffer shr bitsLeft) and 0xFF).toByte())
            }
        }
        val step = floor(serverTimeSec / 30.0).toLong()
        val msg = ByteArray(8)
        var v = step
        for (i in 7 downTo 0) {
            msg[i] = (v and 0xFF).toByte()
            v = v shr 8
        }
        val mac = Mac.getInstance("HmacSHA1")
        mac.init(SecretKeySpec(keyBytes.toByteArray(), "HmacSHA1"))
        val hash = mac.doFinal(msg)
        val off = hash[hash.size - 1].toInt() and 0x0F
        val code = ((hash[off].toInt() and 0x7F) shl 24) or
            ((hash[off + 1].toInt() and 0xFF) shl 16) or
            ((hash[off + 2].toInt() and 0xFF) shl 8) or
            (hash[off + 3].toInt() and 0xFF)
        return (code % 1_000_000).toString().padStart(6, '0')
    }

    private fun cleanText(value: String): String =
        value.replace('\u00A0', ' ').trim()
}

/**
 * Zero-login Spotify Playlist / Album / Track link importer: extracts track metadata via public
 * Spotify endpoints and resolves playable tracks across Songly's engines (Mars -> Jupiter -> Earth).
 */
@Singleton
class SpotifyPlaylistImporter @Inject constructor(
    private val httpClient: OkHttpClient,
    private val sourceRegistry: SourceRegistry,
    private val trackDao: TrackDao,
    private val playlistDao: PlaylistDao
) {
    private val _progress = MutableStateFlow(SpotifyImportProgress())
    val progress: StateFlow<SpotifyImportProgress> = _progress.asStateFlow()

    suspend fun importLink(rawUrl: String, customName: String? = null): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val target = SpotifyEmbedParser.extractTarget(rawUrl)
                ?: error("Paste a valid open.spotify.com/playlist/... link")
            _progress.value = SpotifyImportProgress(
                isImporting = true,
                statusText = "Fetching Spotify tracklist…"
            )

            val embedUrl = "https://open.spotify.com/embed/${target.first}/${target.second}"
            val req = Request.Builder()
                .url(embedUrl)
                .header("User-Agent", WEB_UA)
                .build()
            val html = httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("Spotify fetch failed (HTTP ${resp.code})")
                resp.body?.string().orEmpty()
            }

            val embedCollection = SpotifyEmbedParser.parseEmbedHtml(html)
                ?: error("Could not read public playlist (make sure playlist is Public)")

            val allSeeds = when {
                target.first == "playlist" && embedCollection.tracks.size >= 100 -> {
                    _progress.value = SpotifyImportProgress(
                        isImporting = true,
                        statusText = "Loading full playlist (>100 tracks)…"
                    )
                    val embedToken = SpotifyEmbedParser.extractAccessTokenFromHtml(html)
                    fetchFullPlaylistTracks(target.second, embedCollection.tracks, embedToken)
                }
                target.first == "album" && embedCollection.tracks.size >= 100 -> {
                    val embedToken = SpotifyEmbedParser.extractAccessTokenFromHtml(html)
                    fetchFullAlbumTracks(target.second, embedCollection.tracks, embedToken)
                }
                else -> embedCollection.tracks
            }

            val playlistTitle = customName?.trim()?.takeIf { it.isNotBlank() } ?: embedCollection.title
            val collection = embedCollection.copy(title = playlistTitle, tracks = allSeeds)

            val seeds = collection.tracks
            val total = seeds.size
            val gate = Semaphore(5)
            val done = AtomicInteger(0)
            val lastEmitMs = AtomicLong(0L)

            _progress.value = SpotifyImportProgress(
                isImporting = true,
                statusText = "Matching tracks (0 / $total)…",
                completedCount = 0,
                totalCount = total
            )

            val resolvedTracks: List<Track> = coroutineScope {
                seeds.map { seed ->
                    async {
                        gate.withPermit {
                            val match = matchTrack(seed)
                            val count = done.incrementAndGet()
                            val now = System.nanoTime() / 1_000_000L
                            val prev = lastEmitMs.get()
                            if (count == total || (now - prev >= 280L && lastEmitMs.compareAndSet(prev, now))) {
                                _progress.value = SpotifyImportProgress(
                                    isImporting = true,
                                    statusText = "Matching tracks ($count / $total)…",
                                    completedCount = count,
                                    totalCount = total
                                )
                            }
                            match
                        }
                    }
                }.mapNotNull { it.await() }
            }.distinctBy { it.id }

            if (resolvedTracks.isEmpty()) {
                error("No tracks matched across Songly engines")
            }

            val playlistId = "sp_${target.second}_${UUID.randomUUID().toString().take(6)}"
            playlistDao.upsertPlaylist(
                PlaylistEntity(
                    id = playlistId,
                    name = collection.title,
                    description = "Imported ${resolvedTracks.size}/$total tracks from Spotify",
                    artworkUrl = resolvedTracks.firstOrNull { !it.artworkUrl.isNullOrBlank() }?.artworkUrl ?: collection.artworkUrl,
                    createdAtMs = System.currentTimeMillis(),
                    isAutoGenerated = false
                )
            )
            trackDao.upsertAll(resolvedTracks.map { it.toEntity() })
            resolvedTracks.forEachIndexed { idx, track ->
                playlistDao.addTrackToPlaylist(
                    PlaylistTrackCrossRef(
                        playlistId = playlistId,
                        trackId = track.id,
                        position = idx
                    )
                )
            }

            "Imported \"${collection.title}\" (${resolvedTracks.size} of $total songs)"
        }.also {
            _progress.value = SpotifyImportProgress(isImporting = false)
        }
    }

    private suspend fun matchTrack(seed: SpotifySeedTrack): Track? {
        val query = listOf(TrackMatcher.normalizeTitle(seed.title), TrackMatcher.normalizeArtist(seed.artist))
            .filter { it.isNotBlank() }
            .joinToString(" ")
            .ifBlank { "${seed.title} ${seed.artist}".trim() }

        for (sourceType in listOf(AudioSourceType.JIOSAAVN, AudioSourceType.YOUTUBE_MUSIC, AudioSourceType.LOCAL)) {
            val hits = runCatching {
                sourceRegistry.getSource(sourceType)?.searchTracks(query, 4)?.getOrNull().orEmpty()
            }.onFailure { Timber.d(it, "Match skip $sourceType for ${seed.title}") }
                .getOrDefault(emptyList())

            val best = hits.maxByOrNull { cand ->
                TrackMatcher.scoreCandidate(
                    targetTitle = seed.title,
                    targetArtist = seed.artist,
                    targetDurationMs = seed.durationMs,
                    candidateTitle = cand.title,
                    candidateArtist = cand.artist,
                    candidateDurationMs = cand.durationMs
                ) ?: 0.0
            } ?: hits.firstOrNull()
            if (best != null) return RadioTrackFilter.cleanTrackMetadata(best)
        }
        return null
    }

    private fun fetchFullPlaylistTracks(
        playlistId: String,
        fallbackTracks: List<SpotifySeedTrack>,
        initialToken: String?
    ): List<SpotifySeedTrack> {
        val token = initialToken ?: fetchAnonymousWebToken() ?: return fallbackTracks

        // Primary: Spotify Web Player Pathfinder GraphQL pagination (loads up to 1,000 tracks)
        val gqlTracks = paginatePathfinderPlaylist(playlistId, token)
        if (gqlTracks.size > fallbackTracks.size) {
            return gqlTracks
        }

        // Secondary: Public Spotify Web API pagination starting after the first 100 embed tracks
        val restTracks = paginateRestTracks(
            baseUrl = "https://api.spotify.com/v1/playlists/$playlistId/tracks",
            limit = 100,
            token = token
        )
        if (restTracks.size > fallbackTracks.size) {
            return restTracks
        }

        // If REST only succeeded for offset >= 100 or partial, keep embed tracks if larger
        return fallbackTracks
    }

    private fun fetchFullAlbumTracks(
        albumId: String,
        fallbackTracks: List<SpotifySeedTrack>,
        initialToken: String?
    ): List<SpotifySeedTrack> {
        val token = initialToken ?: fetchAnonymousWebToken() ?: return fallbackTracks
        val restTracks = paginateRestTracks(
            baseUrl = "https://api.spotify.com/v1/albums/$albumId/tracks",
            limit = 50,
            token = token
        )
        return if (restTracks.size > fallbackTracks.size) restTracks else fallbackTracks
    }

    private fun paginatePathfinderPlaylist(playlistId: String, token: String): List<SpotifySeedTrack> {
        val collected = mutableListOf<SpotifySeedTrack>()
        var offset = 0
        val pageSize = 100
        var knownTotal = Int.MAX_VALUE
        while (offset < knownTotal && offset < MAX_IMPORT_TRACKS) {
            val bodyJson = buildJsonObject {
                putJsonObject("variables") {
                    put("uri", "spotify:playlist:$playlistId")
                    put("offset", offset)
                    put("limit", pageSize)
                    put("enableWatchFeedEntrypoint", false)
                }
                put("operationName", "fetchPlaylist")
                putJsonObject("extensions") {
                    putJsonObject("persistedQuery") {
                        put("version", 1)
                        put("sha256Hash", FETCH_PLAYLIST_GQL_HASH)
                    }
                }
            }.toString()

            val req = Request.Builder()
                .url(PATHFINDER_GQL_URL)
                .header("Authorization", "Bearer $token")
                .header("User-Agent", WEB_UA)
                .header("app-platform", "WebPlayer")
                .header("Origin", "https://open.spotify.com")
                .header("Referer", "https://open.spotify.com/")
                .post(bodyJson.toRequestBody("application/json".toMediaType()))
                .build()

            val page = runCatching {
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val raw = resp.body?.string().orEmpty()
                    SpotifyEmbedParser.parsePathfinderPlaylistPage(raw)
                }
            }.getOrNull() ?: break

            val (total, items) = page
            if (total > 0) knownTotal = total
            if (items.isEmpty()) break
            collected.addAll(items)
            offset += pageSize
        }
        return collected
    }

    private fun paginateRestTracks(baseUrl: String, limit: Int, token: String): List<SpotifySeedTrack> {
        val collected = mutableListOf<SpotifySeedTrack>()
        var offset = 0
        var knownTotal = Int.MAX_VALUE
        while (offset < knownTotal && offset < MAX_IMPORT_TRACKS) {
            val req = Request.Builder()
                .url("$baseUrl?limit=$limit&offset=$offset&market=IN")
                .header("Authorization", "Bearer $token")
                .header("User-Agent", WEB_UA)
                .header("Origin", "https://open.spotify.com")
                .build()

            val page = runCatching {
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val raw = resp.body?.string().orEmpty()
                    SpotifyEmbedParser.parseRestPlaylistPage(raw)
                }
            }.getOrNull() ?: break

            val (total, items) = page
            if (total > 0) knownTotal = total
            if (items.isEmpty()) break
            collected.addAll(items)
            offset += limit
        }
        return collected
    }

    private fun fetchAnonymousWebToken(): String? {
        // 1) Try TOTP-signed web-player anonymous token using Spotify's server time
        val serverTimeSec = runCatching {
            val req = Request.Builder()
                .url("https://open.spotify.com/api/server-time")
                .header("User-Agent", WEB_UA)
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val obj = paginationJson.parseToJsonElement(resp.body?.string().orEmpty()) as? JsonObject
                obj?.get("serverTime")?.jsonPrimitive?.longOrNull
            }
        }.getOrNull() ?: (System.currentTimeMillis() / 1000L)

        val nuancePairs = mutableListOf(DEFAULT_TOTP_SECRET to DEFAULT_TOTP_VERSION)
        val totpToken = tryFetchTotpToken(nuancePairs[0].first, nuancePairs[0].second, serverTimeSec)
        if (totpToken != null) return totpToken

        // Refresh latest public nuance secret once if default rotated
        fetchRemoteNuance()?.let { (secret, ver) ->
            tryFetchTotpToken(secret, ver, serverTimeSec)?.let { return it }
        }

        // 2) Fallback: unauthenticated web-player token endpoint
        return runCatching {
            val req = Request.Builder()
                .url("https://open.spotify.com/get_access_token?reason=transport&productType=web-player")
                .header("User-Agent", WEB_UA)
                .header("Origin", "https://open.spotify.com")
                .header("Referer", "https://open.spotify.com/")
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val obj = paginationJson.parseToJsonElement(resp.body?.string().orEmpty()) as? JsonObject
                obj?.get("accessToken")?.jsonPrimitive?.contentOrNull?.takeIf { it.length > 20 }
            }
        }.getOrNull()
    }

    private fun tryFetchTotpToken(secret: String, version: Int, serverTimeSec: Long): String? = runCatching {
        val totp = SpotifyEmbedParser.generateTotp(secret, serverTimeSec)
        val url = "https://open.spotify.com/api/token?reason=transport&productType=web-player" +
            "&totp=$totp&totpServer=$totp&totpVer=$version"
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", WEB_UA)
            .header("Origin", "https://open.spotify.com")
            .header("Referer", "https://open.spotify.com/")
            .build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@use null
            val obj = paginationJson.parseToJsonElement(resp.body?.string().orEmpty()) as? JsonObject
            obj?.get("accessToken")?.jsonPrimitive?.contentOrNull?.takeIf { it.length > 20 }
        }
    }.getOrNull()

    private fun fetchRemoteNuance(): Pair<String, Int>? = runCatching {
        val req = Request.Builder()
            .url("https://api.github.com/gists/22ed9c6ba463899e933427f7de1f0eef")
            .header("User-Agent", WEB_UA)
            .build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@use null
            val root = paginationJson.parseToJsonElement(resp.body?.string().orEmpty()) as? JsonObject
            val files = root?.get("files") as? JsonObject ?: return@use null
            val firstContent = files.values.firstOrNull()?.let { it as? JsonObject }
                ?.get("content")?.jsonPrimitive?.contentOrNull ?: return@use null
            val arr = paginationJson.parseToJsonElement(firstContent) as? JsonArray ?: return@use null
            arr.mapNotNull { el ->
                val o = el as? JsonObject ?: return@mapNotNull null
                val s = o["s"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                val v = o["v"]?.jsonPrimitive?.intOrNull ?: return@mapNotNull null
                s to v
            }.maxByOrNull { it.second }
        }
    }.getOrNull()

    private companion object {
        const val WEB_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36"
        const val PATHFINDER_GQL_URL = "https://api-partner.spotify.com/pathfinder/v2/query"
        const val FETCH_PLAYLIST_GQL_HASH =
            "346811f856fb0b7e4f6c59f8ebea78dd081c6e2fb01b77c954b26259d5fc6763"
        const val DEFAULT_TOTP_SECRET =
            "GM3TMMJTGYZTQNZVGM4DINJZHA4TGOBYGMZTCMRTGEYDSMJRHE4TEOBUG4YTCMRUGQ4DQOJUGQYTAMRRGA2TCMJSHE3TCMBY"
        const val DEFAULT_TOTP_VERSION = 61
        const val MAX_IMPORT_TRACKS = 1_000
        val paginationJson = Json { ignoreUnknownKeys = true }
    }
}
