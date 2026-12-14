package com.songly.music.ai

import com.songly.music.core.database.UserPreferencesRepository
import com.songly.music.core.database.dao.StatsDao
import com.songly.music.core.model.AudioSourceType
import com.songly.music.core.model.Track
import com.songly.music.playback.RadioTrackFilter
import com.songly.music.source.api.SourceRegistry
import com.songly.music.source.extra.TrackMatcher
import java.util.Calendar
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import timber.log.Timber

data class SmartDjMix(
    val title: String,
    val subtitle: String,
    val poweredByLabel: String,
    val tracks: List<Track>
)

@Serializable
private data class LlmMixPayload(
    val mixTitle: String = "",
    val vibeSummary: String = "",
    val tracks: List<LlmTrackSeed> = emptyList()
)

@Serializable
private data class LlmTrackSeed(
    val title: String,
    val artist: String = ""
)

/**
 * Generates contextual Mood / Weather / Activity mixes powered either by:
 * 1) Optional BYO-LLM OpenAI-compatible chat endpoint (`aiBaseUrl` + `aiApiKey`), OR
 * 2) Zero-key Local Taste + Mood Intent parser + multi-source JioSaavn/YouTube matcher.
 */
@Singleton
class SmartDjService @Inject constructor(
    private val prefs: UserPreferencesRepository,
    private val tasteEngine: LocalTasteEngine,
    private val sourceRegistry: SourceRegistry,
    private val statsDao: StatsDao,
    private val httpClient: OkHttpClient,
    private val json: Json
) {
    private val lenientJson = Json { ignoreUnknownKeys = true }

    suspend fun generateMix(prompt: String): Result<SmartDjMix> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanPrompt = prompt.trim().ifBlank { defaultMoodForCurrentTime() }
            val settings = prefs.settings.first()
            val taste = tasteEngine.getCurrentSummary()
            val excludedKeys = statsDao.observeExcludedKeys().first().toSet()

            if (settings.aiApiKey.isNotBlank()) {
                val llmMix = tryGenerateWithLlm(
                    prompt = cleanPrompt,
                    baseUrl = settings.aiBaseUrl,
                    apiKey = settings.aiApiKey,
                    model = settings.aiModel,
                    taste = taste,
                    excludedKeys = excludedKeys
                )
                if (llmMix != null && llmMix.tracks.size >= 4) {
                    return@runCatching llmMix
                }
            }

            buildZeroKeyMoodMix(
                prompt = cleanPrompt,
                taste = taste,
                excludedKeys = excludedKeys
            )
        }
    }

    internal suspend fun buildZeroKeyMoodMix(
        prompt: String,
        taste: TasteProfileSummary,
        excludedKeys: Set<String>
    ): SmartDjMix = coroutineScope {
        val intent = MoodIntentParser.parse(prompt, taste.topArtists.map { it.artist })
        val queries = intent.searchQueries

        val results = queries.map { q ->
            async {
                val saavn = sourceRegistry.getSource(AudioSourceType.JIOSAAVN)?.searchTracks(q, 10)?.getOrNull().orEmpty()
                val yt = sourceRegistry.getSource(AudioSourceType.YOUTUBE_MUSIC)?.searchTracks(q, 10)?.getOrNull().orEmpty()
                saavn + yt
            }
        }.flatMap { it.await() }

        val merged = results
            .map(RadioTrackFilter::cleanTrackMetadata)
            .filter { it.normalizedKey !in excludedKeys }
            .distinctBy { it.normalizedKey }
            .take(24)

        val anchorTrack = merged.firstOrNull()
        val radioEnriched = if (merged.size in 1..6 && anchorTrack != null) {
            val radio = sourceRegistry.getSource(AudioSourceType.YOUTUBE_MUSIC)
                ?.getRadioNext(anchorTrack, 20)
                ?.getOrNull()
                .orEmpty()
            (merged + RadioTrackFilter.filterCandidates(anchorTrack, radio, merged, excludedKeys))
                .distinctBy { it.normalizedKey }
                .take(24)
        } else {
            merged
        }

        SmartDjMix(
            title = intent.title,
            subtitle = intent.subtitle,
            poweredByLabel = if (taste.topArtists.isNotEmpty()) {
                "Mix Engine • By Sadik"
            } else {
                "Mix Studio • Mood Engine"
            },
            tracks = radioEnriched
        )
    }

    private suspend fun tryGenerateWithLlm(
        prompt: String,
        baseUrl: String,
        apiKey: String,
        model: String,
        taste: TasteProfileSummary,
        excludedKeys: Set<String>
    ): SmartDjMix? = runCatching {
        val tasteContext = if (taste.topArtists.isNotEmpty()) {
            "User's favorite artists: ${taste.topArtists.take(5).joinToString(", ") { it.artist }}. Listening persona: ${taste.personaTitle}."
        } else {
            "No prior history yet."
        }
        val sysMsg = """
            You are Songly Mix Studio. Return strict JSON ONLY matching:
            {"mixTitle":"short mix title","vibeSummary":"one short sentence","tracks":[{"title":"song","artist":"artist"}]}
            Include 12 real playable songs matching the mood, weather, or activity. Keep songs cohesive in genre and language with the request.
        """.trimIndent()
        val userMsg = "$tasteContext\nRequest: $prompt"

        val bodyJson = """
            {
              "model": ${jsonString(model)},
              "temperature": 0.7,
              "messages": [
                {"role": "system", "content": ${jsonString(sysMsg)}},
                {"role": "user", "content": ${jsonString(userMsg)}}
              ]
            }
        """.trimIndent()

        val endpoint = "${baseUrl.trimEnd('/')}/chat/completions"
        val req = Request.Builder()
            .url(endpoint)
            .header("Authorization", "Bearer $apiKey")
            .header("Content-Type", "application/json")
            .post(bodyJson.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        val rawResp = httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("LLM HTTP ${resp.code}")
            resp.body?.string().orEmpty()
        }

        val root = json.parseToJsonElement(rawResp).jsonObject
        val content = root["choices"]?.jsonArray
            ?.firstOrNull()?.jsonObject
            ?.get("message")?.jsonObject
            ?.get("content")?.jsonPrimitive?.contentOrNull
            ?: return@runCatching null

        val cleanedJson = stripCodeFence(content)
        val payload = lenientJson.decodeFromString<LlmMixPayload>(cleanedJson)
        if (payload.tracks.isEmpty()) return@runCatching null

        val resolved = coroutineScope {
            payload.tracks.take(14).map { seed ->
                async { resolveSeedToPlayableTrack(seed) }
            }.mapNotNull { it.await() }
        }
            .filter { it.normalizedKey !in excludedKeys }
            .distinctBy { it.normalizedKey }

        if (resolved.isEmpty()) return@runCatching null
        SmartDjMix(
            title = payload.mixTitle.ifBlank { "AI DJ • ${prompt.take(28)}" },
            subtitle = payload.vibeSummary.ifBlank { "Curated by $model" },
            poweredByLabel = "BYO AI ($model)",
            tracks = resolved
        )
    }.onFailure {
        Timber.w(it, "LLM DJ fallback to Local Taste DJ")
    }.getOrNull()

    private suspend fun resolveSeedToPlayableTrack(seed: LlmTrackSeed): Track? {
        val query = "${seed.title} ${seed.artist}".trim()
        if (query.isBlank()) return null

        for (srcType in listOf(AudioSourceType.JIOSAAVN, AudioSourceType.YOUTUBE_MUSIC)) {
            val hits = sourceRegistry.getSource(srcType)?.searchTracks(query, 4)?.getOrNull().orEmpty()
            val best = hits.maxByOrNull { cand ->
                TrackMatcher.scoreCandidate(seed.title, seed.artist, 0L, cand.title, cand.artist, cand.durationMs) ?: 0.0
            } ?: hits.firstOrNull()
            if (best != null) return RadioTrackFilter.cleanTrackMetadata(best)
        }
        return null
    }

    private fun stripCodeFence(raw: String): String {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("```")) return trimmed
        val firstNewline = trimmed.indexOf('\n')
        val lastFence = trimmed.lastIndexOf("```")
        if (firstNewline >= 0 && lastFence > firstNewline) {
            return trimmed.substring(firstNewline + 1, lastFence).trim()
        }
        return trimmed.removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
    }

    private fun jsonString(value: String): String =
        buildString {
            append('"')
            for (ch in value) {
                when (ch) {
                    '"' -> append("\\\"")
                    '\\' -> append("\\\\")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    else -> append(ch)
                }
            }
            append('"')
        }

    private fun defaultMoodForCurrentTime(): String =
        when (Calendar.getInstance().get(Calendar.HOUR_OF_DAY)) {
            in 5..11 -> "Fresh energetic morning commute mix"
            in 12..16 -> "Upbeat afternoon focus & hits"
            in 17..21 -> "Golden hour drive & chill hits"
            else -> "Late night moody drive & slow bass"
        }
}

internal object MoodIntentParser {

    data class ParsedMoodIntent(
        val title: String,
        val subtitle: String,
        val searchQueries: List<String>
    )

    fun parse(prompt: String, topArtists: List<String>): ParsedMoodIntent {
        val lower = prompt.lowercase()
        val topArtist = topArtists.firstOrNull()
        val secondArtist = topArtists.getOrNull(1)

        val matchedTheme = when {
            lower.containsAny("rain", "barish", "baaris", "monsoon", "drizzle") ->
                Triple(
                    "Rainy Day Acoustic & Soul",
                    "Warm rain-soaked melodies tuned to your vibe",
                    listOf("monsoon hindi acoustic romantic songs", "rainy day indie lofi chill")
                )
            lower.containsAny("night", "midnight", "2am", "3am", "drive", "car", "highway") ->
                Triple(
                    "Midnight Highway Drive",
                    "Smooth synth, deep bass, and nocturnal grooves",
                    listOf("late night drive synthwave chill hindi english", "midnight car cruise songs")
                )
            lower.containsAny("gym", "workout", "run", "running", "beast", "pr", "cardio", "pump") ->
                Triple(
                    "Peak Workout Adrenaline",
                    "High-BPM bass drops to crush your sets",
                    listOf("high energy gym workout phonk punjabi beats", "workout motivation bass boost")
                )
            lower.containsAny("study", "code", "coding", "focus", "work", "deep") ->
                Triple(
                    "Deep Focus Flow",
                    "Distraction-free instrumental & lo-fi textures",
                    listOf("lofi study beats chillhop instrumental", "deep focus ambient music")
                )
            lower.containsAny("sad", "broken", "heart", "miss", "alone", "cry", "dard") ->
                Triple(
                    "Blue Hour Reflections",
                    "Emotional ballads & acoustic storytelling",
                    listOf("emotional hindi heart touching songs arijit", "sad acoustic chill songs")
                )
            lower.containsAny("party", "dance", "club", "dj", "weekend", "lit") ->
                Triple(
                    "Club & Party Anthems",
                    "Non-stop floor shakers & festival energy",
                    listOf("bollywood punjabi party dance hits", "club edm pop hits 2025")
                )
            lower.containsAny("punjabi", "desi", "diljit", "karan", "sidhu") ->
                Triple(
                    "Punjabi Heatwave",
                    "Heavy 808s and sharp Punjabi hooks",
                    listOf("punjabi trending hits diljit karan aujla", "punjabi bass songs")
                )
            lower.containsAny("90s", "retro", "old", "classic", "nostalg", "kishore", "rafi") ->
                Triple(
                    "Golden Retro Vault",
                    "Timeless classics remastered cleanly",
                    listOf("90s bollywood evergreen hits", "golden retro hindi romantic classics")
                )
            lower.containsAny("love", "romantic", "date", "pyaar", "ishq") ->
                Triple(
                    "Velvet Romance",
                    "Slow melodies & warm vocals",
                    listOf("romantic hindi love songs 2025", "soft acoustic love songs")
                )
            else ->
                Triple(
                    "Mix: ${prompt.trim().take(28).replaceFirstChar { it.uppercase() }}",
                    "Tailored to \"$prompt\"",
                    listOf(prompt.trim(), "${prompt.trim()} songs mix")
                )
        }

        val personalizedQueries = buildList {
            addAll(matchedTheme.third)
            if (topArtist != null) {
                add("$topArtist ${prompt.trim()}".take(60))
            }
            if (secondArtist != null && topArtists.size >= 2) {
                add("$secondArtist similar vibe songs")
            }
        }.distinct().take(3)

        return ParsedMoodIntent(
            title = matchedTheme.first,
            subtitle = if (topArtist != null) "${matchedTheme.second} • Blends $topArtist" else matchedTheme.second,
            searchQueries = personalizedQueries
        )
    }

    private fun String.containsAny(vararg keywords: String): Boolean =
        keywords.any { this.contains(it) }
}
