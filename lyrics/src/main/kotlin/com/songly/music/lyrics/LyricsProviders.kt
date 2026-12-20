package com.songly.music.lyrics

import android.util.Base64
import com.songly.music.core.model.AudioSourceType
import com.songly.music.core.model.LyricLine
import com.songly.music.core.model.LyricWord
import com.songly.music.core.model.LyricsDocument
import com.songly.music.core.model.Track
import com.songly.music.source.extra.TrackMatcher
import com.songly.music.source.innertube.InnerTubeClient
import com.songly.music.source.innertube.InnerTubeClientProfile
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import timber.log.Timber

interface LyricsProvider {
    val name: String
    val priority: Int
    suspend fun fetch(track: Track): LyricsDocument?
    suspend fun searchManual(title: String, artist: String, trackId: String): List<LyricsDocument> = emptyList()
}

private fun extractYtVideoId(track: Track): String? {
    if (track.sourceType != AudioSourceType.YOUTUBE_MUSIC) return null
    val raw = track.sourceUri.removePrefix("songly://yt/").ifBlank { track.id.removePrefix("yt_") }
    return raw.takeIf { it.isNotBlank() && !it.startsWith("songly://") && !it.startsWith("content://") }
}

private fun urlEncode(value: String): String = URLEncoder.encode(value, "UTF-8")

@Singleton
class UnisonLyricsProvider @Inject constructor(
    baseClient: OkHttpClient,
    private val json: Json
) : LyricsProvider {

    override val name: String = "Unison (Word Sync)"
    override val priority: Int = 1

    private val client = baseClient.newBuilder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .build()

    override suspend fun fetch(track: Track): LyricsDocument? = withContext(Dispatchers.IO) {
        val videoId = extractYtVideoId(track)
        if (!videoId.isNullOrBlank()) {
            query("https://unison.boidu.dev/lyrics?v=${urlEncode(videoId)}", track.id)?.let { return@withContext it }
        }

        val cleanTitle = TrackMatcher.normalizeTitle(track.title)
        val cleanArtist = TrackMatcher.primaryArtist(track.artist)
        if (cleanTitle.isBlank() || cleanArtist.isBlank()) return@withContext null

        val durSec = (track.durationMs / 1000L).takeIf { it > 0L }
        val url = buildString {
            append("https://unison.boidu.dev/lyrics?song=${urlEncode(cleanTitle)}&artist=${urlEncode(cleanArtist)}")
            if (track.album.isNotBlank()) append("&album=${urlEncode(track.album)}")
            if (durSec != null) append("&duration=$durSec")
        }
        query(url, track.id)
    }

    override suspend fun searchManual(title: String, artist: String, trackId: String): List<LyricsDocument> =
        withContext(Dispatchers.IO) {
            val t = title.trim()
            val a = artist.trim()
            if (t.isBlank() || a.isBlank()) return@withContext emptyList()
            val url = "https://unison.boidu.dev/lyrics?song=${urlEncode(t)}&artist=${urlEncode(a)}"
            listOfNotNull(query(url, trackId))
        }

    private fun query(url: String, trackId: String): LyricsDocument? = runCatching {
        val body = client.newCall(Request.Builder().url(url).build()).execute().use { resp ->
            if (!resp.isSuccessful) return@runCatching null
            resp.body?.string()
        } ?: return@runCatching null

        val root = json.parseToJsonElement(body) as? JsonObject ?: return@runCatching null
        if (root["success"]?.jsonPrimitive?.booleanOrNull != true) return@runCatching null
        val data = root["data"] as? JsonObject ?: return@runCatching null
        val lyrics = data["lyrics"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: return@runCatching null
        val format = data["format"]?.jsonPrimitive?.contentOrNull.orEmpty()

        when {
            format.equals("ttml", true) || lyrics.trimStart().startsWith("<tt") ->
                LyricsParsers.parseTtml(lyrics, trackId, name)
            else ->
                LyricsParsers.parseLrc(lyrics, trackId, name)
                    ?: LyricsParsers.parsePlain(lyrics, trackId, name)
        }
    }.onFailure { Timber.d(it, "Unison fetch failed") }.getOrNull()
}

@Singleton
class BetterLyricsProvider @Inject constructor(
    baseClient: OkHttpClient,
    private val json: Json
) : LyricsProvider {

    override val name: String = "BetterLyrics"
    override val priority: Int = 2

    private val client = baseClient.newBuilder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .build()

    override suspend fun fetch(track: Track): LyricsDocument? = withContext(Dispatchers.IO) {
        val title = TrackMatcher.normalizeTitle(track.title).ifBlank { track.title.trim() }
        val artist = TrackMatcher.primaryArtist(track.artist).ifBlank { track.artist.trim() }
        if (title.isBlank() || artist.isBlank()) return@withContext null

        val durSec = (track.durationMs / 1000L).takeIf { it > 0L }
        query(title, artist, track.album, durSec, track.id)
    }

    override suspend fun searchManual(title: String, artist: String, trackId: String): List<LyricsDocument> =
        withContext(Dispatchers.IO) {
            val t = title.trim()
            val a = artist.trim()
            if (t.isBlank() || a.isBlank()) return@withContext emptyList()
            listOfNotNull(query(t, a, "", null, trackId))
        }

    private fun query(
        title: String,
        artist: String,
        album: String,
        durSec: Long?,
        trackId: String
    ): LyricsDocument? {
        val url = buildString {
            append("https://lyrics-api.boidu.dev/getLyrics?s=${urlEncode(title)}&a=${urlEncode(artist)}")
            if (durSec != null) append("&d=$durSec")
            if (album.isNotBlank()) append("&al=${urlEncode(album)}")
        }
        return runCatching {
            val body = client.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                resp.body?.string()
            } ?: return@runCatching null

            val root = json.parseToJsonElement(body) as? JsonObject ?: return@runCatching null
            val ttml = root["ttml"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: return@runCatching null
            LyricsParsers.parseTtml(ttml, trackId, name)
        }.onFailure { Timber.d(it, "BetterLyrics fetch failed") }.getOrNull()
    }
}

@Singleton
class YouLyPlusLyricsProvider @Inject constructor(
    baseClient: OkHttpClient,
    private val json: Json
) : LyricsProvider {

    override val name: String = "YouLyPlus"
    override val priority: Int = 3

    private val client = baseClient.newBuilder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .build()

    private val mirrors = listOf(
        "https://lyricsplus.binimum.org/v2/lyrics/get",
        "https://lyricsplus-seven.vercel.app/v2/lyrics/get"
    )

    override suspend fun fetch(track: Track): LyricsDocument? = withContext(Dispatchers.IO) {
        val cleanTitle = TrackMatcher.normalizeTitle(track.title).ifBlank { track.title.trim() }
        val cleanArtist = TrackMatcher.primaryArtist(track.artist).ifBlank { track.artist.trim() }
        if (cleanTitle.isBlank() || cleanArtist.isBlank()) return@withContext null
        val durSec = (track.durationMs / 1000L).takeIf { it > 0L }
        queryMirrors(cleanTitle, cleanArtist, track.album, durSec, track.id)
    }

    override suspend fun searchManual(title: String, artist: String, trackId: String): List<LyricsDocument> =
        withContext(Dispatchers.IO) {
            val t = title.trim()
            val a = artist.trim()
            if (t.isBlank()) return@withContext emptyList()
            listOfNotNull(queryMirrors(t, a.ifBlank { t }, "", null, trackId))
        }

    private fun queryMirrors(
        title: String,
        artist: String,
        album: String,
        durSec: Long?,
        trackId: String
    ): LyricsDocument? {
        for (base in mirrors) {
            val url = buildString {
                append("$base?title=${urlEncode(title)}&artist=${urlEncode(artist)}")
                if (album.isNotBlank()) append("&album=${urlEncode(album)}")
                if (durSec != null) append("&duration=$durSec")
                append("&source=apple,lyricsplus,musixmatch,spotify,musixmatch-word")
            }
            val parsed = runCatching {
                val req = Request.Builder()
                    .url(url)
                    .header("Accept", "application/json")
                    .header("User-Agent", "Songly-Android/1.0.5")
                    .build()
                val body = client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@runCatching null
                    resp.body?.string()
                } ?: return@runCatching null

                parseYouLyJson(body, trackId)
            }.onFailure { Timber.d(it, "YouLyPlus mirror failed") }.getOrNull()
            if (parsed != null) return parsed
        }
        return null
    }

    private fun parseYouLyJson(rawJson: String, trackId: String): LyricsDocument? {
        val root = json.parseToJsonElement(rawJson) as? JsonObject ?: return null
        val lyricsArr = root["lyrics"] as? JsonArray ?: return null
        if (lyricsArr.isEmpty()) return null

        val typeStr = root["type"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val isPlainOnly = typeStr.equals("Plain", ignoreCase = true)

        val lines = mutableListOf<LyricLine>()
        var anySynced = false

        for (el in lyricsArr) {
            val obj = el as? JsonObject ?: continue
            val text = obj["text"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (text.isBlank()) continue
            val startMs = obj["time"]?.jsonPrimitive?.longOrNull ?: 0L
            val rom = obj["transliteration"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotBlank() }

            val syllabus = obj["syllabus"] as? JsonArray
            val words = if (!isPlainOnly && syllabus != null && syllabus.isNotEmpty()) {
                syllabus.mapNotNull { wEl ->
                    val wObj = wEl as? JsonObject ?: return@mapNotNull null
                    val wText = wObj["text"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                    val wTime = wObj["time"]?.jsonPrimitive?.longOrNull ?: return@mapNotNull null
                    val wDur = wObj["duration"]?.jsonPrimitive?.longOrNull ?: 350L
                    LyricWord(
                        text = wText,
                        startMs = wTime,
                        endMs = (wTime + wDur).coerceAtLeast(wTime)
                    )
                }
            } else {
                emptyList()
            }

            if (!isPlainOnly && (startMs > 0L || words.isNotEmpty())) {
                anySynced = true
            }

            lines += LyricLine(
                startMs = startMs.coerceAtLeast(0L),
                text = text,
                romanized = rom,
                words = words
            )
        }

        if (lines.isEmpty()) return null
        val hasWords = lines.any { it.words.isNotEmpty() }
        val label = when {
            hasWords -> "$name (Word Sync)"
            anySynced -> name
            else -> "$name (Plain)"
        }
        return LyricsDocument(
            trackId = trackId,
            providerName = label,
            isSynced = anySynced && !isPlainOnly,
            lines = if (anySynced && !isPlainOnly) lines.sortedBy { it.startMs } else lines
        )
    }
}

@Singleton
class LrcLibLyricsProvider @Inject constructor(
    baseClient: OkHttpClient,
    private val json: Json
) : LyricsProvider {

    override val name: String = "LrcLib"
    override val priority: Int = 4

    private val client = baseClient.newBuilder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .build()

    override suspend fun fetch(track: Track): LyricsDocument? = withContext(Dispatchers.IO) {
        val cleanTitle = TrackMatcher.normalizeTitle(track.title).ifBlank { track.title.trim() }
        val primaryArtist = TrackMatcher.primaryArtist(track.artist)
        val cleanArtist = TrackMatcher.normalizeArtist(track.artist)
        if (cleanTitle.isBlank()) return@withContext null

        val urls = buildList {
            if (primaryArtist.isNotBlank()) {
                add("https://lrclib.net/api/search?track_name=${urlEncode(cleanTitle)}&artist_name=${urlEncode(primaryArtist)}")
            }
            add("https://lrclib.net/api/search?q=${urlEncode("$primaryArtist $cleanTitle".trim())}")
            if (cleanArtist != primaryArtist && cleanArtist.isNotBlank()) {
                add("https://lrclib.net/api/search?q=${urlEncode("$cleanArtist $cleanTitle".trim())}")
            }
        }

        val targetSec = (track.durationMs / 1000.0).takeIf { it > 0.0 }
        // Pass 1: tight 15s duration gate
        for (url in urls) {
            val hit = searchAndPick(url, track.id, targetSec, maxDiffSec = 15.0)
            if (hit != null) return@withContext hit
        }
        // Pass 2: relaxed 45s duration gate for music videos / extended intros
        for (url in urls) {
            val hit = searchAndPick(url, track.id, targetSec, maxDiffSec = 45.0)
            if (hit != null) return@withContext hit
        }
        null
    }

    override suspend fun searchManual(title: String, artist: String, trackId: String): List<LyricsDocument> =
        withContext(Dispatchers.IO) {
            val t = title.trim()
            val a = artist.trim()
            if (t.isBlank()) return@withContext emptyList()
            val url = "https://lrclib.net/api/search?q=${urlEncode("$t $a".trim())}"
            runCatching {
                val body = client.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                    if (!resp.isSuccessful) return@runCatching emptyList()
                    resp.body?.string()
                } ?: return@runCatching emptyList()

                val arr = json.parseToJsonElement(body) as? JsonArray ?: return@runCatching emptyList()
                val out = mutableListOf<LyricsDocument>()
                for (item in arr.take(5)) {
                    val obj = item as? JsonObject ?: continue
                    val hitName = obj["trackName"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val hitArtist = obj["artistName"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val label = if (hitName.isNotBlank()) "$name ($hitName)" else name
                    val synced = obj["syncedLyrics"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                    val plain = obj["plainLyrics"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                    val doc = when {
                        synced != null -> LyricsParsers.parseLrc(synced, trackId, label)
                        plain != null -> LyricsParsers.parsePlain(
                            plain,
                            trackId,
                            if (hitArtist.isNotBlank()) "$name ($hitArtist · Plain)" else "$name (Plain)"
                        )
                        else -> null
                    }
                    if (doc != null) out += doc
                }
                out
            }.getOrDefault(emptyList())
        }

    private fun searchAndPick(
        url: String,
        trackId: String,
        targetSec: Double?,
        maxDiffSec: Double
    ): LyricsDocument? = runCatching {
        val body = client.newCall(Request.Builder().url(url).build()).execute().use { resp ->
            if (!resp.isSuccessful) return@runCatching null
            resp.body?.string()
        } ?: return@runCatching null

        val arr = json.parseToJsonElement(body) as? JsonArray ?: return@runCatching null
        val candidates = arr.mapNotNull { it as? JsonObject }.filter { obj ->
            val dur = obj["duration"]?.jsonPrimitive?.doubleOrNull
            targetSec == null || dur == null || abs(dur - targetSec) <= maxDiffSec
        }

        val syncedWinner = candidates.firstOrNull {
            !it["syncedLyrics"]?.jsonPrimitive?.contentOrNull.isNullOrBlank()
        }
        if (syncedWinner != null) {
            val lrc = syncedWinner["syncedLyrics"]!!.jsonPrimitive.content
            return@runCatching LyricsParsers.parseLrc(lrc, trackId, name)
        }

        val plainWinner = candidates.firstOrNull {
            !it["plainLyrics"]?.jsonPrimitive?.contentOrNull.isNullOrBlank()
        }
        plainWinner?.get("plainLyrics")?.jsonPrimitive?.contentOrNull?.let { plain ->
            LyricsParsers.parsePlain(plain, trackId, "$name (Plain)")
        }
    }.onFailure { Timber.d(it, "LrcLib fetch failed") }.getOrNull()
}

@Singleton
class YouTubeOfficialLyricsProvider @Inject constructor(
    private val innerTubeClient: InnerTubeClient
) : LyricsProvider {

    override val name: String = "YouTube Music"
    override val priority: Int = 4

    override suspend fun fetch(track: Track): LyricsDocument? = withContext(Dispatchers.IO) {
        val videoId = extractYtVideoId(track) ?: return@withContext null

        val nextRoot = innerTubeClient.post("next", profile = InnerTubeClientProfile.WEB_REMIX) {
            put("videoId", videoId)
        }.getOrNull() ?: return@withContext null

        val browseId = findLyricsBrowseId(nextRoot) ?: return@withContext null
        val browseRoot = innerTubeClient.post("browse", profile = InnerTubeClientProfile.WEB_REMIX) {
            put("browseId", browseId)
        }.getOrNull() ?: return@withContext null

        parseTimedLyrics(browseRoot, track.id) ?: parseDescriptionLyrics(browseRoot, track.id)
    }

    private fun findLyricsBrowseId(el: JsonElement): String? {
        when (el) {
            is JsonObject -> {
                val title = el["tabRenderer"]?.jsonObject?.get("title")?.jsonPrimitive?.contentOrNull
                val browseEndpoint = el["tabRenderer"]?.jsonObject
                    ?.get("endpoint")?.jsonObject
                    ?.get("browseEndpoint")?.jsonObject
                    ?.get("browseId")?.jsonPrimitive?.contentOrNull
                if (!browseEndpoint.isNullOrBlank() &&
                    (title.equals("Lyrics", ignoreCase = true) || browseEndpoint.startsWith("MPLYt"))
                ) {
                    return browseEndpoint
                }
                val directBrowse = el["browseEndpoint"]?.jsonObject
                    ?.get("browseId")?.jsonPrimitive?.contentOrNull
                if (!directBrowse.isNullOrBlank() && directBrowse.startsWith("MPLYt")) {
                    return directBrowse
                }
                for (child in el.values) {
                    findLyricsBrowseId(child)?.let { return it }
                }
            }
            is JsonArray -> {
                for (child in el) {
                    findLyricsBrowseId(child)?.let { return it }
                }
            }
            else -> Unit
        }
        return null
    }

    private fun parseTimedLyrics(el: JsonElement, trackId: String): LyricsDocument? {
        val timedArr = findArrayByKey(el, "timedLyricsData") ?: return null
        val lines = timedArr.mapNotNull { item ->
            val obj = item as? JsonObject ?: return@mapNotNull null
            val text = obj["lyricLine"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val startMs = obj["cueRange"]?.jsonObject
                ?.get("startTimeMilliseconds")?.jsonPrimitive?.longOrNull
                ?: return@mapNotNull null
            if (text.isBlank()) return@mapNotNull null
            LyricLine(startMs = startMs.coerceAtLeast(0L), text = text)
        }
        if (lines.size < 2) return null
        return LyricsDocument(
            trackId = trackId,
            providerName = "$name (Synced)",
            isSynced = true,
            lines = lines.sortedBy { it.startMs }
        )
    }

    private fun parseDescriptionLyrics(el: JsonElement, trackId: String): LyricsDocument? {
        val shelf = findObjectByKey(el, "musicDescriptionShelfRenderer") ?: return null
        val runs = shelf["description"]?.jsonObject?.get("runs") as? JsonArray ?: return null
        val text = runs.mapNotNull {
            (it as? JsonObject)?.get("text")?.jsonPrimitive?.contentOrNull
        }.joinToString("")
        if (text.isBlank()) return null
        return LyricsParsers.parsePlain(text, trackId, "$name (Official)")
    }

    private fun findArrayByKey(el: JsonElement, key: String): JsonArray? {
        when (el) {
            is JsonObject -> {
                (el[key] as? JsonArray)?.let { return it }
                for (v in el.values) findArrayByKey(v, key)?.let { return it }
            }
            is JsonArray -> {
                for (item in el) findArrayByKey(item, key)?.let { return it }
            }
            else -> Unit
        }
        return null
    }

    private fun findObjectByKey(el: JsonElement, key: String): JsonObject? {
        when (el) {
            is JsonObject -> {
                (el[key] as? JsonObject)?.let { return it }
                for (v in el.values) findObjectByKey(v, key)?.let { return it }
            }
            is JsonArray -> {
                for (item in el) findObjectByKey(item, key)?.let { return it }
            }
            else -> Unit
        }
        return null
    }
}

@Singleton
class PaxsenixLyricsProvider @Inject constructor(
    baseClient: OkHttpClient,
    private val json: Json
) : LyricsProvider {

    override val name: String = "Apple / Paxsenix"
    override val priority: Int = 5

    private val client = baseClient.newBuilder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .build()

    override suspend fun fetch(track: Track): LyricsDocument? = withContext(Dispatchers.IO) {
        val cleanTitle = TrackMatcher.normalizeTitle(track.title).ifBlank { track.title.trim() }
        val primaryArtist = TrackMatcher.primaryArtist(track.artist)
        if (cleanTitle.isBlank()) return@withContext null

        val hits = searchAppleIds("$cleanTitle $primaryArtist".trim())
        for (appleId in hits.take(2)) {
            fetchByAppleId(appleId, track.id, name)?.let { return@withContext it }
        }
        null
    }

    override suspend fun searchManual(title: String, artist: String, trackId: String): List<LyricsDocument> =
        withContext(Dispatchers.IO) {
            val q = "$title $artist".trim()
            if (q.isBlank()) return@withContext emptyList()
            val ids = searchAppleIds(q)
            ids.take(2).mapNotNull { appleId -> fetchByAppleId(appleId, trackId, name) }
        }

    private fun searchAppleIds(query: String): List<String> = runCatching {
        val url = "https://lyrics.paxsenix.org/apple-music/search?q=${urlEncode(query)}"
        val req = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("User-Agent", "Songly-Android/1.0.5")
            .build()
        val body = client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@runCatching emptyList()
            resp.body?.string()
        } ?: return@runCatching emptyList()

        val rootEl = json.parseToJsonElement(body)
        val arr = when (rootEl) {
            is JsonArray -> rootEl
            is JsonObject -> (rootEl["results"] as? JsonArray) ?: (rootEl["data"] as? JsonArray)
            else -> null
        } ?: return@runCatching emptyList()

        arr.mapNotNull { (it as? JsonObject)?.get("id")?.jsonPrimitive?.contentOrNull }
    }.getOrDefault(emptyList())

    private fun fetchByAppleId(appleId: String, trackId: String, label: String): LyricsDocument? = runCatching {
        val url = "https://lyrics.paxsenix.org/apple-music/lyrics?id=${urlEncode(appleId)}"
        val req = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("User-Agent", "Songly-Android/1.0.5")
            .build()
        val body = client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@runCatching null
            resp.body?.string()
        } ?: return@runCatching null

        val root = json.parseToJsonElement(body) as? JsonObject ?: return@runCatching null
        val ttml = (root["ttmlContent"] ?: root["ttml"])?.jsonPrimitive?.contentOrNull
            ?.takeIf { it.isNotBlank() }
        if (ttml != null) {
            LyricsParsers.parseTtml(ttml, trackId, "$label (Word Sync)")?.let { return@runCatching it }
        }
        val elrc = (root["elrc"] ?: root["lrc"])?.jsonPrimitive?.contentOrNull
            ?.takeIf { it.isNotBlank() }
        if (elrc != null) {
            LyricsParsers.parseLrc(elrc, trackId, label)?.let { return@runCatching it }
        }
        val contentArr = root["content"] as? JsonArray
        if (contentArr != null && contentArr.isNotEmpty()) {
            val lines = contentArr.mapNotNull { item ->
                val obj = item as? JsonObject ?: return@mapNotNull null
                val textArr = obj["text"] as? JsonArray
                val textStr = textArr?.mapNotNull {
                    (it as? JsonObject)?.get("text")?.jsonPrimitive?.contentOrNull
                }?.joinToString("") ?: obj["text"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val startMs = (obj["timestamp"] ?: obj["startMs"] ?: obj["time"])?.jsonPrimitive?.longOrNull ?: 0L
                val clean = textStr.trim()
                if (clean.isBlank()) null else LyricLine(startMs = startMs.coerceAtLeast(0L), text = clean)
            }
            if (lines.isNotEmpty()) {
                val synced = lines.any { it.startMs > 0L }
                return@runCatching LyricsDocument(
                    trackId = trackId,
                    providerName = if (synced) label else "$label (Plain)",
                    isSynced = synced,
                    lines = if (synced) lines.sortedBy { it.startMs } else lines
                )
            }
        }
        null
    }.onFailure { Timber.d(it, "Paxsenix lyrics fetch failed") }.getOrNull()
}

@Singleton
class SimpMusicLyricsProvider @Inject constructor(
    baseClient: OkHttpClient,
    private val json: Json
) : LyricsProvider {

    override val name: String = "SimpMusic"
    override val priority: Int = 6

    private val client = baseClient.newBuilder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .build()

    override suspend fun fetch(track: Track): LyricsDocument? = withContext(Dispatchers.IO) {
        val videoId = extractYtVideoId(track) ?: return@withContext null

        val bases = listOf(
            "https://api-lyrics.simpmusic.org/v1/",
            "https://vivi-yt-music-server.onrender.com/v1/"
        )
        val durSec = (track.durationMs / 1000).toInt()

        for (base in bases) {
            val doc = runCatching {
                val req = Request.Builder()
                    .url("$base$videoId")
                    .header("Accept", "application/json")
                    .header("User-Agent", "SimpMusicLyrics/1.0")
                    .build()
                val body = client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@runCatching null
                    resp.body?.string()
                } ?: return@runCatching null

                val root = json.parseToJsonElement(body) as? JsonObject ?: return@runCatching null
                if (root["success"]?.jsonPrimitive?.booleanOrNull != true) return@runCatching null
                val data = root["data"] as? JsonArray ?: return@runCatching null
                val matching = data.mapNotNull { it as? JsonObject }.filter { item ->
                    val d = item["duration"]?.jsonPrimitive?.intOrNull
                    durSec <= 0 || d == null || abs(d - durSec) <= 20
                }
                val best = matching.firstOrNull { !it["richSyncLyrics"]?.jsonPrimitive?.contentOrNull.isNullOrBlank() }
                    ?: matching.firstOrNull { !it["syncedLyrics"]?.jsonPrimitive?.contentOrNull.isNullOrBlank() }
                    ?: matching.firstOrNull { !it["plainLyrics"]?.jsonPrimitive?.contentOrNull.isNullOrBlank() }
                    ?: return@runCatching null

                val rich = best["richSyncLyrics"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                val synced = best["syncedLyrics"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                val plain = best["plainLyrics"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }

                when {
                    rich != null -> LyricsParsers.parseLrc(rich, track.id, "$name (Rich)")
                    synced != null -> LyricsParsers.parseLrc(synced, track.id, name)
                    plain != null -> LyricsParsers.parsePlain(plain, track.id, "$name (Plain)")
                    else -> null
                }
            }.getOrNull()
            if (doc != null) return@withContext doc
        }
        null
    }
}

@Singleton
class YouTubeCaptionLyricsProvider @Inject constructor(
    private val innerTubeClient: InnerTubeClient,
    baseClient: OkHttpClient,
    private val json: Json
) : LyricsProvider {

    override val name: String = "YouTube Captions"
    override val priority: Int = 7

    private val client = baseClient.newBuilder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .build()

    override suspend fun fetch(track: Track): LyricsDocument? = withContext(Dispatchers.IO) {
        val videoId = extractYtVideoId(track) ?: return@withContext null

        val playerRoot = innerTubeClient.post("player", profile = InnerTubeClientProfile.WEB_REMIX) {
            put("videoId", videoId)
        }.getOrNull() as? JsonObject ?: return@withContext null

        val captionTracks = playerRoot["captions"]?.jsonObject
            ?.get("playerCaptionsTracklistRenderer")?.jsonObject
            ?.get("captionTracks") as? JsonArray
            ?: return@withContext null

        val objects = captionTracks.mapNotNull { it as? JsonObject }
        val picked = objects.firstOrNull {
            it["kind"]?.jsonPrimitive?.contentOrNull != "asr" &&
                it["languageCode"]?.jsonPrimitive?.contentOrNull?.startsWith("en") == true
        }
            ?: objects.firstOrNull { it["kind"]?.jsonPrimitive?.contentOrNull != "asr" }
            ?: objects.firstOrNull()
            ?: return@withContext null

        val baseUrl = picked["baseUrl"]?.jsonPrimitive?.contentOrNull?.takeIf { it.startsWith("https://") }
            ?: return@withContext null

        runCatching {
            val json3Url = if (baseUrl.contains("fmt=")) baseUrl else "$baseUrl&fmt=json3"
            val body = client.newCall(Request.Builder().url(json3Url).build()).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                resp.body?.string()
            } ?: return@runCatching null

            val root = json.parseToJsonElement(body) as? JsonObject ?: return@runCatching null
            val events = root["events"] as? JsonArray ?: return@runCatching null
            val lines = events.mapNotNull { evEl ->
                val ev = evEl as? JsonObject ?: return@mapNotNull null
                val startMs = ev["tStartMs"]?.jsonPrimitive?.longOrNull ?: return@mapNotNull null
                val segs = ev["segs"] as? JsonArray ?: return@mapNotNull null
                val text = segs.mapNotNull { (it as? JsonObject)?.get("utf8")?.jsonPrimitive?.contentOrNull }
                    .joinToString("")
                    .replace("\n", " ")
                    .replace(Regex("\\s+"), " ")
                    .trim()
                if (text.isBlank() || text.equals("[Music]", ignoreCase = true) || text.equals("[Applause]", ignoreCase = true)) {
                    null
                } else {
                    LyricLine(startMs = startMs.coerceAtLeast(0L), text = text)
                }
            }
            if (lines.size < 4) return@runCatching null
            LyricsDocument(
                trackId = track.id,
                providerName = name,
                isSynced = true,
                lines = lines.sortedBy { it.startMs }
            )
        }.onFailure { Timber.d(it, "YT Captions parse failed") }.getOrNull()
    }
}

@Singleton
class KuGouLyricsProvider @Inject constructor(
    baseClient: OkHttpClient,
    private val json: Json
) : LyricsProvider {

    override val name: String = "KuGou"
    override val priority: Int = 8

    private val client = baseClient.newBuilder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .build()

    override suspend fun fetch(track: Track): LyricsDocument? = withContext(Dispatchers.IO) {
        val title = TrackMatcher.normalizeTitle(track.title).ifBlank { track.title.trim() }
        val artist = TrackMatcher.primaryArtist(track.artist).ifBlank { track.artist.trim() }
        if (title.isBlank()) return@withContext null

        val durMs = track.durationMs.takeIf { it > 0L } ?: 180_000L
        query("$title - $artist".trim(), durMs, track.id)
    }

    override suspend fun searchManual(title: String, artist: String, trackId: String): List<LyricsDocument> =
        withContext(Dispatchers.IO) {
            val q = "$title $artist".trim()
            if (q.isBlank()) return@withContext emptyList()
            listOfNotNull(query(q, 180_000L, trackId))
        }

    private fun query(rawKeyword: String, durMs: Long, trackId: String): LyricsDocument? {
        val keyword = urlEncode(rawKeyword)
        return runCatching {
            val searchUrl = "https://krcs.kugou.com/search?ver=1&man=yes&client=mobi&keyword=$keyword&duration=$durMs"
            val searchBody = client.newCall(Request.Builder().url(searchUrl).build()).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                resp.body?.string()
            } ?: return@runCatching null

            val root = json.parseToJsonElement(searchBody) as? JsonObject ?: return@runCatching null
            val candidates = root["candidates"] as? JsonArray ?: return@runCatching null
            val first = candidates.firstOrNull() as? JsonObject ?: return@runCatching null
            val id = first["id"]?.jsonPrimitive?.contentOrNull ?: return@runCatching null
            val accessKey = first["accesskey"]?.jsonPrimitive?.contentOrNull ?: return@runCatching null

            val dlUrl = "https://krcs.kugou.com/download?ver=1&client=pc&id=$id&accesskey=$accessKey&fmt=lrc&charset=utf8"
            val dlBody = client.newCall(Request.Builder().url(dlUrl).build()).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                resp.body?.string()
            } ?: return@runCatching null

            val dlRoot = json.parseToJsonElement(dlBody) as? JsonObject ?: return@runCatching null
            val contentB64 = dlRoot["content"]?.jsonPrimitive?.contentOrNull ?: return@runCatching null
            val decoded = String(Base64.decode(contentB64, Base64.DEFAULT), Charsets.UTF_8)
            LyricsParsers.parseLrc(decoded, trackId, name)
        }.onFailure { Timber.d(it, "KuGou fetch failed") }.getOrNull()
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class LyricsModule {
    @Binds @IntoSet abstract fun bindUnison(impl: UnisonLyricsProvider): LyricsProvider
    @Binds @IntoSet abstract fun bindBetterLyrics(impl: BetterLyricsProvider): LyricsProvider
    @Binds @IntoSet abstract fun bindYouLyPlus(impl: YouLyPlusLyricsProvider): LyricsProvider
    @Binds @IntoSet abstract fun bindLrcLib(impl: LrcLibLyricsProvider): LyricsProvider
    @Binds @IntoSet abstract fun bindYouTubeOfficial(impl: YouTubeOfficialLyricsProvider): LyricsProvider
    @Binds @IntoSet abstract fun bindPaxsenix(impl: PaxsenixLyricsProvider): LyricsProvider
    @Binds @IntoSet abstract fun bindSimpMusic(impl: SimpMusicLyricsProvider): LyricsProvider
    @Binds @IntoSet abstract fun bindYouTubeCaptions(impl: YouTubeCaptionLyricsProvider): LyricsProvider
    @Binds @IntoSet abstract fun bindKuGou(impl: KuGouLyricsProvider): LyricsProvider
}
