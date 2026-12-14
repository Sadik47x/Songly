package com.songly.music.lyrics

import android.util.Base64
import com.songly.music.core.model.AudioSourceType
import com.songly.music.core.model.LyricsDocument
import com.songly.music.core.model.Track
import com.songly.music.source.extra.TrackMatcher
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
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import timber.log.Timber

interface LyricsProvider {
    val name: String
    val priority: Int
    suspend fun fetch(track: Track): LyricsDocument?
}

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
        val videoId = if (track.sourceType == AudioSourceType.YOUTUBE_MUSIC) {
            track.sourceUri.removePrefix("songly://yt/").ifBlank { track.id.removePrefix("yt_") }
        } else null

        if (!videoId.isNullOrBlank()) {
            query("https://unison.boidu.dev/lyrics?v=${enc(videoId)}", track.id)?.let { return@withContext it }
        }

        val cleanTitle = TrackMatcher.normalizeTitle(track.title)
        val cleanArtist = TrackMatcher.normalizeArtist(track.artist)
        if (cleanTitle.isBlank() || cleanArtist.isBlank()) return@withContext null

        val durSec = (track.durationMs / 1000L).takeIf { it > 0L }
        val url = buildString {
            append("https://unison.boidu.dev/lyrics?song=${enc(cleanTitle)}&artist=${enc(cleanArtist)}")
            if (track.album.isNotBlank()) append("&album=${enc(track.album)}")
            if (durSec != null) append("&duration=$durSec")
        }
        query(url, track.id)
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

    private fun enc(v: String) = URLEncoder.encode(v, "UTF-8")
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
        val artist = TrackMatcher.normalizeArtist(track.artist).ifBlank { track.artist.trim() }
        if (title.isBlank() || artist.isBlank()) return@withContext null

        val durSec = (track.durationMs / 1000L).takeIf { it > 0L }
        val url = buildString {
            append("https://lyrics-api.boidu.dev/getLyrics?s=${enc(title)}&a=${enc(artist)}")
            if (durSec != null) append("&d=$durSec")
            if (track.album.isNotBlank()) append("&al=${enc(track.album)}")
        }

        runCatching {
            val body = client.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                resp.body?.string()
            } ?: return@runCatching null

            val root = json.parseToJsonElement(body) as? JsonObject ?: return@runCatching null
            val ttml = root["ttml"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: return@runCatching null
            LyricsParsers.parseTtml(ttml, track.id, name)
        }.onFailure { Timber.d(it, "BetterLyrics fetch failed") }.getOrNull()
    }

    private fun enc(v: String) = URLEncoder.encode(v, "UTF-8")
}

@Singleton
class LrcLibLyricsProvider @Inject constructor(
    baseClient: OkHttpClient,
    private val json: Json
) : LyricsProvider {

    override val name: String = "LrcLib"
    override val priority: Int = 3

    private val client = baseClient.newBuilder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .build()

    override suspend fun fetch(track: Track): LyricsDocument? = withContext(Dispatchers.IO) {
        val cleanTitle = TrackMatcher.normalizeTitle(track.title).ifBlank { track.title.trim() }
        val cleanArtist = TrackMatcher.normalizeArtist(track.artist).ifBlank { track.artist.trim() }
        if (cleanTitle.isBlank()) return@withContext null

        val primaryArtist = cleanArtist.split(",", "&").firstOrNull()?.trim().orEmpty()
        val urls = buildList {
            if (primaryArtist.isNotBlank()) {
                add("https://lrclib.net/api/search?track_name=${enc(cleanTitle)}&artist_name=${enc(primaryArtist)}")
            }
            add("https://lrclib.net/api/search?q=${enc("$cleanArtist $cleanTitle".trim())}")
        }

        val targetSec = (track.durationMs / 1000.0).takeIf { it > 0.0 }
        for (url in urls) {
            val hit = searchAndPick(url, track.id, targetSec)
            if (hit != null) return@withContext hit
        }
        null
    }

    private fun searchAndPick(url: String, trackId: String, targetSec: Double?): LyricsDocument? = runCatching {
        val body = client.newCall(Request.Builder().url(url).build()).execute().use { resp ->
            if (!resp.isSuccessful) return@runCatching null
            resp.body?.string()
        } ?: return@runCatching null

        val arr = json.parseToJsonElement(body) as? JsonArray ?: return@runCatching null
        val candidates = arr.mapNotNull { it as? JsonObject }.filter { obj ->
            val dur = obj["duration"]?.jsonPrimitive?.doubleOrNull
            targetSec == null || dur == null || abs(dur - targetSec) <= 12.0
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

    private fun enc(v: String) = URLEncoder.encode(v, "UTF-8")
}

@Singleton
class SimpMusicLyricsProvider @Inject constructor(
    baseClient: OkHttpClient,
    private val json: Json
) : LyricsProvider {

    override val name: String = "SimpMusic"
    override val priority: Int = 4

    private val client = baseClient.newBuilder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .build()

    override suspend fun fetch(track: Track): LyricsDocument? = withContext(Dispatchers.IO) {
        if (track.sourceType != AudioSourceType.YOUTUBE_MUSIC) return@withContext null
        val videoId = track.sourceUri.removePrefix("songly://yt/").ifBlank { track.id.removePrefix("yt_") }
        if (videoId.isBlank()) return@withContext null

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
                    durSec <= 0 || d == null || abs(d - durSec) <= 12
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
class KuGouLyricsProvider @Inject constructor(
    baseClient: OkHttpClient,
    private val json: Json
) : LyricsProvider {

    override val name: String = "KuGou"
    override val priority: Int = 5

    private val client = baseClient.newBuilder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .build()

    override suspend fun fetch(track: Track): LyricsDocument? = withContext(Dispatchers.IO) {
        val title = TrackMatcher.normalizeTitle(track.title).ifBlank { track.title.trim() }
        val artist = TrackMatcher.normalizeArtist(track.artist).ifBlank { track.artist.trim() }
        if (title.isBlank()) return@withContext null

        val durMs = track.durationMs.takeIf { it > 0L } ?: 180_000L
        val keyword = URLEncoder.encode("$title - $artist".trim(), "UTF-8")

        runCatching {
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
            LyricsParsers.parseLrc(decoded, track.id, name)
        }.onFailure { Timber.d(it, "KuGou fetch failed") }.getOrNull()
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class LyricsModule {
    @Binds @IntoSet abstract fun bindUnison(impl: UnisonLyricsProvider): LyricsProvider
    @Binds @IntoSet abstract fun bindBetterLyrics(impl: BetterLyricsProvider): LyricsProvider
    @Binds @IntoSet abstract fun bindLrcLib(impl: LrcLibLyricsProvider): LyricsProvider
    @Binds @IntoSet abstract fun bindSimpMusic(impl: SimpMusicLyricsProvider): LyricsProvider
    @Binds @IntoSet abstract fun bindKuGou(impl: KuGouLyricsProvider): LyricsProvider
}
