package com.songly.music.source.extra

import android.util.Base64
import com.songly.music.core.database.UserPreferencesRepository
import com.songly.music.core.model.AudioSourceType
import com.songly.music.core.model.HomeSection
import com.songly.music.core.model.StreamInfo
import com.songly.music.core.model.Track
import com.songly.music.source.api.MusicSource
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import timber.log.Timber

/**
 * JioSaavn [MusicSource] delivering high-bitrate AAC (up to 320 kbps) without account setup.
 */
@Singleton
class JioSaavnSource @Inject constructor(
    private val httpClient: OkHttpClient,
    private val json: Json,
    private val prefs: UserPreferencesRepository
) : MusicSource {

    override val sourceType: AudioSourceType = AudioSourceType.JIOSAAVN
    override val displayName: String = "Mars"

    private val streamByTrackId = ConcurrentHashMap<String, Pair<StreamInfo, Long>>()

    override suspend fun onStreamRefused(track: Track) {
        streamByTrackId.remove(track.id)
    }

    override suspend fun searchTracks(query: String, limit: Int): Result<List<Track>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val trimmed = query.trim()
                if (trimmed.isEmpty()) return@runCatching emptyList()
                val encoded = URLEncoder.encode(trimmed, "UTF-8")
                val url =
                    "$API_URL?__call=search.getResults&_format=json&_marker=0&api_version=4&ctx=android&p=1&n=$limit&q=$encoded"
                val req = Request.Builder()
                    .url(url)
                    .header("Accept", "application/json")
                    .header("User-Agent", BROWSER_UA)
                    .header("Cookie", "explicit_content=1")
                    .build()

                val body = httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) error("JioSaavn HTTP ${resp.code}")
                    resp.body?.string().orEmpty()
                }
                parseSearchResults(body).take(limit)
            }
        }

    override suspend fun getHomeSections(): Result<List<HomeSection>> =
        withContext(Dispatchers.IO) {
            runCatching {
                if (!prefs.settings.first().jioSaavnEnabled) return@runCatching emptyList()
                val launchUrl =
                    "$API_URL?__call=webapi.getLaunchData&_format=json&_marker=0&api_version=4&ctx=web6dot0"
                val launchBody = executeSaavnGet(launchUrl)
                val root = json.parseToJsonElement(launchBody).jsonObject

                val sections = mutableListOf<HomeSection>()
                val trendingTracks = parseTrackArray(root["new_trending"] as? JsonArray).take(18)
                if (trendingTracks.isNotEmpty()) {
                    sections += HomeSection(
                        id = "saavn_trending",
                        title = "New & Trending (320k)",
                        subtitle = "Fresh 320 kbps releases",
                        tracks = trendingTracks
                    )
                }

                val chartIds = (root["charts"] as? JsonArray)
                    ?.mapNotNull { it as? JsonObject }
                    ?.mapNotNull { chart ->
                        val id = chart["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                        val title = decodeEntities(chart["title"]?.jsonPrimitive?.contentOrNull.orEmpty())
                            .ifBlank { "Top Charts" }
                        id to title
                    }
                    ?.take(2)
                    .orEmpty()

                val chartSections = coroutineScope {
                    chartIds.map { (listId, listTitle) ->
                        async {
                            runCatching { fetchPlaylistTracks(listId).take(16) }
                                .getOrNull()
                                ?.takeIf { it.isNotEmpty() }
                                ?.let { tracks ->
                                    HomeSection(
                                        id = "saavn_chart_$listId",
                                        title = listTitle,
                                        subtitle = "Top played 320 kbps AAC",
                                        tracks = tracks
                                    )
                                }
                        }
                    }.mapNotNull { it.await() }
                }
                sections.addAll(chartSections)
                sections
            }
        }

    private fun executeSaavnGet(url: String): String {
        val req = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("User-Agent", BROWSER_UA)
            .header("Cookie", "explicit_content=1")
            .build()
        return httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("JioSaavn HTTP ${resp.code}")
            resp.body?.string().orEmpty()
        }
    }

    private fun fetchPlaylistTracks(listId: String): List<Track> {
        val encoded = URLEncoder.encode(listId, "UTF-8")
        val url =
            "$API_URL?__call=playlist.getDetails&_format=json&_marker=0&api_version=4&ctx=web6dot0&listid=$encoded"
        val body = executeSaavnGet(url)
        val root = runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull()
            ?: return emptyList()
        return parseTrackArray(root["list"] as? JsonArray)
    }

    override suspend fun resolveStream(track: Track): Result<StreamInfo> =
        withContext(Dispatchers.IO) {
            runCatching {
                val now = System.currentTimeMillis()
                streamByTrackId[track.id]?.let { (cached, expiresAt) ->
                    if (expiresAt > now) return@runCatching cached
                    streamByTrackId.remove(track.id)
                }
                val matched = matchAndResolveStream(track.title, track.artist, track.durationMs)
                    ?: error("No JioSaavn stream resolved for ${track.title}")
                cacheStream(track.id, matched, now)
                matched
            }
        }

    private fun cacheStream(trackId: String, stream: StreamInfo, now: Long = System.currentTimeMillis()) {
        if (streamByTrackId.size >= 160) {
            streamByTrackId.entries.removeIf { (_, entry) -> entry.second <= now }
            if (streamByTrackId.size >= 160) streamByTrackId.clear()
        }
        streamByTrackId[trackId] = stream to (now + STREAM_CACHE_TTL_MS)
    }

    override suspend fun matchAndResolveStream(
        title: String,
        artist: String,
        durationMs: Long
    ): StreamInfo? = withContext(Dispatchers.IO) {
        if (!prefs.settings.first().jioSaavnEnabled) return@withContext null
        val query = listOf(TrackMatcher.normalizeTitle(title), TrackMatcher.normalizeArtist(artist))
            .filter { it.isNotBlank() }
            .joinToString(" ")
        if (query.isBlank()) return@withContext null

        runCatching {
            val encoded = URLEncoder.encode(query, "UTF-8")
            val url =
                "$API_URL?__call=search.getResults&_format=json&_marker=0&api_version=4&ctx=android&p=1&n=6&q=$encoded"
            val req = Request.Builder()
                .url(url)
                .header("Accept", "application/json")
                .header("User-Agent", BROWSER_UA)
                .header("Cookie", "explicit_content=1")
                .build()
            val body = httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                resp.body?.string()
            } ?: return@runCatching null

            val root = json.parseToJsonElement(body).jsonObject
            val results = root["results"]?.jsonArray ?: return@runCatching null

            var bestScore = 0.0
            var bestEncryptedUrl: String? = null
            var bestHas320 = false

            for (el in results) {
                val song = el as? JsonObject ?: continue
                val candTitle = decodeEntities(song["title"]?.jsonPrimitive?.contentOrNull.orEmpty())
                val more = song["more_info"] as? JsonObject ?: continue
                val candArtist = extractArtistName(song, more)
                val candDurationMs =
                    (more["duration"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 0L) * 1000L
                val encrypted = more["encrypted_media_url"]?.jsonPrimitive?.contentOrNull
                    ?.takeIf { it.isNotBlank() } ?: continue

                val score = TrackMatcher.scoreCandidate(
                    targetTitle = title,
                    targetArtist = artist,
                    targetDurationMs = durationMs,
                    candidateTitle = candTitle,
                    candidateArtist = candArtist,
                    candidateDurationMs = candDurationMs
                ) ?: continue

                if (score > bestScore) {
                    bestScore = score
                    bestEncryptedUrl = encrypted
                    bestHas320 = more["320kbps"]?.jsonPrimitive?.contentOrNull
                        .equals("true", ignoreCase = true)
                }
            }

            val encrypted = bestEncryptedUrl ?: return@runCatching null
            val decrypted = decryptUrl(encrypted) ?: return@runCatching null
            val finalUrl = if (bestHas320) upgradeTo320IfReachable(decrypted) else decrypted
            val is320 = finalUrl.contains("_320.")

            StreamInfo(
                streamUrl = finalUrl,
                mimeType = "audio/mp4",
                bitrateKbps = if (is320) 320 else 160,
                sourceName = "Mars",
                qualityLabel = if (is320) "AAC 320" else "AAC 160"
            )
        }.onFailure {
            Timber.d(it, "JioSaavn match skipped for $title")
        }.getOrNull()
    }

    suspend fun testConnection(): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val url =
                "$API_URL?__call=search.getResults&_format=json&_marker=0&api_version=4&ctx=android&p=1&n=1&q=test"
            val req = Request.Builder()
                .url(url)
                .header("Accept", "application/json")
                .header("User-Agent", BROWSER_UA)
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("HTTP ${resp.code}")
                "Mars engine connected (up to 320 kbps AAC)"
            }
        }
    }

    internal fun parseSearchResults(rawJson: String): List<Track> {
        val root = runCatching { json.parseToJsonElement(rawJson) as? JsonObject }.getOrNull()
            ?: return emptyList()
        return parseTrackArray(root["results"] as? JsonArray)
    }

    private fun parseTrackArray(results: JsonArray?): List<Track> {
        if (results == null) return emptyList()
        return results.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val id = obj["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val title = decodeEntities(obj["title"]?.jsonPrimitive?.contentOrNull.orEmpty())
                .ifBlank { return@mapNotNull null }
            val more = obj["more_info"] as? JsonObject ?: return@mapNotNull null
            val encrypted = more["encrypted_media_url"]?.jsonPrimitive?.contentOrNull
                ?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val decrypted = decryptUrl(encrypted) ?: return@mapNotNull null
            val has320 = more["320kbps"]?.jsonPrimitive?.contentOrNull.equals("true", true)

            val trackId = "saavn_$id"
            cacheStream(
                trackId,
                StreamInfo(
                    streamUrl = if (has320) upgradeTo320PatternOnly(decrypted) else decrypted,
                    mimeType = "audio/mp4",
                    bitrateKbps = if (has320) 320 else 160,
                    sourceName = "Mars",
                    qualityLabel = if (has320) "AAC 320" else "AAC 160"
                )
            )

            val artwork = obj["image"]?.jsonPrimitive?.contentOrNull
                ?.replace("150x150", "500x500")
                ?.replace("50x50", "500x500")
            val durationMs =
                (more["duration"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 0L) * 1000L

            Track(
                id = trackId,
                title = title,
                artist = extractArtistName(obj, more),
                album = decodeEntities(more["album"]?.jsonPrimitive?.contentOrNull.orEmpty()),
                durationMs = durationMs,
                artworkUrl = artwork,
                sourceType = AudioSourceType.JIOSAAVN,
                sourceUri = "songly://saavn/$id",
                mimeType = "audio/mp4",
                bitrateKbps = if (has320) 320 else 160
            )
        }
    }

    internal fun decryptUrl(encryptedBase64: String): String? = runCatching {
        val cipher = Cipher.getInstance("DES/ECB/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(DES_KEY.toByteArray(), "DES"))
        val decoded = Base64.decode(encryptedBase64.trim(), Base64.DEFAULT)
        String(cipher.doFinal(decoded), Charsets.UTF_8).trim()
    }.getOrNull()?.takeIf { it.startsWith("http") }

    private fun upgradeTo320PatternOnly(url: String): String {
        val match = BITRATE_REGEX.find(url) ?: return url
        return url.replaceRange(match.range, "_320.${match.groupValues[2]}")
    }

    private fun upgradeTo320IfReachable(url: String): String {
        val candidate = upgradeTo320PatternOnly(url)
        if (candidate == url) return url
        val req = Request.Builder()
            .url(candidate)
            .header("User-Agent", BROWSER_UA)
            .header("Range", "bytes=0-1")
            .build()
        val ok = runCatching { httpClient.newCall(req).execute().use { it.isSuccessful } }
            .getOrDefault(false)
        return if (ok) candidate else url
    }

    private fun extractArtistName(song: JsonObject, more: JsonObject): String {
        val primary = (more["artistMap"] as? JsonObject)
            ?.get("primary_artists")
            ?.let { it as? JsonArray }
            ?.mapNotNull { (it as? JsonObject)?.get("name")?.jsonPrimitive?.contentOrNull }
            ?.joinToString(", ")
            ?.takeIf { it.isNotBlank() }
        val subtitle = song["subtitle"]?.jsonPrimitive?.contentOrNull
            ?.substringBefore(" - ")
            ?.takeIf { it.isNotBlank() }
        return decodeEntities(primary ?: subtitle ?: "Unknown Artist")
    }

    private fun decodeEntities(text: String): String =
        text.replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#039;", "'")
            .replace("&apos;", "'")

    companion object {
        private const val STREAM_CACHE_TTL_MS = 30L * 60_000L
        private const val API_URL = "https://www.jiosaavn.com/api.php"
        private const val DES_KEY = "38346591"
        private const val BROWSER_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36"
        private val BITRATE_REGEX = Regex("_(12|48|96|160|320)\\.(mp4|m4a|aac|mp3)(?=[?#]|$)", RegexOption.IGNORE_CASE)
    }
}
