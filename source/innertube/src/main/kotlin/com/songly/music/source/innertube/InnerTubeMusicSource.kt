package com.songly.music.source.innertube

import com.songly.music.core.database.UserPreferencesRepository
import com.songly.music.core.model.AudioQualityTier
import com.songly.music.core.model.AudioSourceType
import com.songly.music.core.model.HomeSection
import com.songly.music.core.model.StreamInfo
import com.songly.music.core.model.Track
import com.songly.music.source.api.MusicSource
import com.songly.music.source.api.SearchSuggestionsBundle
import com.songly.music.source.api.SmartSearchOutput
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import java.net.URLEncoder
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import timber.log.Timber

/**
 * YouTube Music [MusicSource] backed by InnerTube with VISIONOS / ANDROID_VR / IPADOS / IOS
 * cascade, automatic visitorData provisioning, ranged stream validation, and Piped mirror fallback.
 */
@Singleton
class InnerTubeMusicSource @Inject constructor(
    private val client: InnerTubeClient,
    private val prefs: UserPreferencesRepository,
    private val newPipeResolver: NewPipeStreamResolver
) : MusicSource {

    override val sourceType: AudioSourceType = AudioSourceType.YOUTUBE_MUSIC
    override val displayName: String = "Jupiter"

    override suspend fun getSearchSuggestions(query: String): List<String> =
        getSearchSuggestionBundle(query).queries

    override suspend fun getSearchSuggestionBundle(query: String): SearchSuggestionsBundle = coroutineScope {
        val trimmed = query.trim()
        if (trimmed.length < 2) return@coroutineScope SearchSuggestionsBundle()

        val musicSugDeferred = async {
            client.post(
                endpoint = "music/get_search_suggestions",
                profile = InnerTubeClientProfile.WEB_REMIX
            ) {
                put("input", trimmed)
            }.getOrNull()?.let(InnerTubeParsers::parseMusicSearchSuggestions)
        }

        val musicBundle = musicSugDeferred.await()
        val queries = musicBundle?.queries.orEmpty().ifEmpty {
            fetchGoogleSuggestFallback(trimmed)
        }
        SearchSuggestionsBundle(
            queries = queries,
            directTracks = musicBundle?.directTracks.orEmpty()
        )
    }

    private suspend fun fetchGoogleSuggestFallback(trimmed: String): List<String> {
        val encoded = URLEncoder.encode(trimmed, "UTF-8")
        val url = "https://suggestqueries.google.com/complete/search?client=firefox&ds=yt&q=$encoded"
        val arr = client.getJson(url).getOrNull() as? JsonArray ?: return emptyList()
        val suggestionsArr = arr.getOrNull(1) as? JsonArray ?: return emptyList()
        return suggestionsArr.mapNotNull { it.jsonPrimitive.contentOrNull?.trim() }
            .filter { it.isNotBlank() }
            .distinct()
            .take(8)
    }

    override suspend fun searchTracks(query: String, limit: Int): Result<List<Track>> =
        searchTracksSmart(query, limit).map { it.tracks }

    override suspend fun searchTracksSmart(query: String, limit: Int): Result<SmartSearchOutput> = coroutineScope {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return@coroutineScope Result.success(SmartSearchOutput())

        // Fetch unfiltered (Top Result card + DidYouMean + Videos/Lyrics) and filtered Songs concurrently.
        val generalDeferred = async {
            client.post(
                endpoint = "search",
                profile = InnerTubeClientProfile.WEB_REMIX
            ) {
                put("query", trimmed)
            }.map { root -> InnerTubeParsers.parseSearchResponse(root, limit) }
        }
        val songsDeferred = async {
            client.post(
                endpoint = "search",
                profile = InnerTubeClientProfile.WEB_REMIX
            ) {
                put("query", trimmed)
                put("params", "EgWKAQIIAWoKEAMQBBAJEAoQBQ%3D%3D")
            }.map { root -> InnerTubeParsers.parseSearchResponse(root, limit) }
        }

        val generalRes = generalDeferred.await()
        val songsRes = songsDeferred.await()
        val generalParsed = generalRes.getOrNull()
        val songsParsed = songsRes.getOrNull()

        val didYouMean = generalParsed?.didYouMeanQuery ?: songsParsed?.didYouMeanQuery

        val merged = buildList {
            generalParsed?.tracks?.firstOrNull()?.let(::add)
            songsParsed?.tracks?.let(::addAll)
            generalParsed?.tracks?.let(::addAll)
        }.distinctBy { it.id }.toMutableList()

        // Only run a slower repair roundtrip when initial searches actually returned sparse hits (< 4)
        if (merged.size < 4 && !didYouMean.equals(trimmed, ignoreCase = true)) {
            val repairQuery = didYouMean ?: getSearchSuggestions(trimmed).firstOrNull { !it.equals(trimmed, true) }
            if (!repairQuery.isNullOrBlank()) {
                val repaired = client.post(
                    endpoint = "search",
                    profile = InnerTubeClientProfile.WEB_REMIX
                ) {
                    put("query", repairQuery)
                }.getOrNull()?.let { root -> InnerTubeParsers.parseSearchResponse(root, limit) }
                repaired?.tracks?.let { extra ->
                    merged.addAll(0, extra.take(4))
                }
            }
        }

        val finalList = merged.distinctBy { it.id }.take(limit)
        if (finalList.isNotEmpty()) {
            Result.success(SmartSearchOutput(tracks = finalList, didYouMeanQuery = didYouMean))
        } else {
            songsRes.exceptionOrNull()?.let { Result.failure(it) }
                ?: generalRes.exceptionOrNull()?.let { Result.failure(it) }
                ?: Result.success(SmartSearchOutput())
        }
    }

    override suspend fun getHomeSections(): Result<List<HomeSection>> = coroutineScope {
        val regionCode = Locale.getDefault().country.ifBlank { "IN" }

        val chartsDeferred = async {
            val chartBrowse = client.post(
                endpoint = "browse",
                profile = InnerTubeClientProfile.WEB_REMIX
            ) {
                put("browseId", "FEmusic_charts")
                putJsonObject("formData") {
                    putJsonArray("selectedValues") { add(regionCode) }
                }
            }.getOrNull() ?: return@async emptyList()

            val refs = InnerTubeParsers.parseChartPlaylists(chartBrowse)
            val chosenRefs = buildList {
                refs.firstOrNull { it.title.contains("Daily Top", true) || it.title.contains("Top 100", true) }
                    ?.let(::add)
                refs.firstOrNull { it.title.contains("Trending", true) }
                    ?.let(::add)
                if (isEmpty()) addAll(refs.take(2))
            }.distinctBy { it.browseId }.take(2)

            chosenRefs.map { ref ->
                async {
                    client.post(
                        endpoint = "browse",
                        profile = InnerTubeClientProfile.WEB_REMIX
                    ) {
                        put("browseId", ref.browseId)
                    }.getOrNull()?.let { plRoot ->
                        val tracks = InnerTubeParsers.parseSearchTracks(plRoot, 50)
                        if (tracks.isEmpty()) null
                        else {
                            val isTrending = ref.title.contains("Trending", true)
                            val cleanTitle = when {
                                isTrending -> "Trending 20 ($regionCode)"
                                ref.title.contains("Daily", true) || ref.title.contains("Top 100", true) -> "Top 50 Charts ($regionCode)"
                                else -> ref.title
                            }
                            HomeSection(
                                id = "yt_chart_${ref.browseId}",
                                title = cleanTitle,
                                subtitle = if (isTrending) "Updated live • Trending 20" else "Updated live • Top 50",
                                tracks = if (isTrending) tracks.take(20) else tracks.take(50)
                            )
                        }
                    }
                }
            }.mapNotNull { it.await() }
        }

        val homeDeferred = async {
            client.post(
                endpoint = "browse",
                profile = InnerTubeClientProfile.WEB_REMIX
            ) {
                put("browseId", "FEmusic_home")
            }.map { root -> InnerTubeParsers.parseHomeSections(root) }
        }
        val exploreDeferred = async {
            client.post(
                endpoint = "browse",
                profile = InnerTubeClientProfile.WEB_REMIX
            ) {
                put("browseId", "FEmusic_explore")
            }.map { root -> InnerTubeParsers.parseHomeSections(root) }
        }

        val liveCharts = chartsDeferred.await()
        val homeRes = homeDeferred.await()
        val exploreRes = exploreDeferred.await()

        val combined = buildList {
            // Put real live Top 50 & Trending 20 charts first
            addAll(liveCharts.sortedByDescending { it.tracks.size })
            homeRes.getOrNull()?.let(::addAll)
            exploreRes.getOrNull()?.let(::addAll)
        }.distinctBy { it.title.trim().lowercase() }

        if (combined.isNotEmpty()) {
            Result.success(combined)
        } else {
            exploreRes.exceptionOrNull()?.let { Result.failure(it) }
                ?: homeRes.exceptionOrNull()?.let { Result.failure(it) }
                ?: Result.success(emptyList())
        }
    }

    override suspend fun onStreamRefused(track: Track) {
        client.clearVisitorData()
    }

    override suspend fun resolveStream(track: Track): Result<StreamInfo> {
        val videoId = track.sourceUri.removePrefix("songly://yt/")
            .ifBlank { track.id.removePrefix("yt_") }
        val tier = runCatching { prefs.settings.first().audioQuality }
            .getOrDefault(AudioQualityTier.HIGH)

        var lastFailure: Throwable? = null
        var previewFallback: StreamInfo? = null

        // 1) VISIONOS (direct full-file OPUS 160 / AAC when open) + fresh-visitorData retry only if auth/cap rejection
        val visionAttempt = tryResolveProfile(videoId, InnerTubeClientProfile.VISIONOS, tier)
        if (visionAttempt.stream != null) return Result.success(visionAttempt.stream)
        if (visionAttempt.partialPreview != null) previewFallback = visionAttempt.partialPreview
        if (visionAttempt.failure != null) lastFailure = visionAttempt.failure

        val errMsg = visionAttempt.failure?.message.orEmpty()
        val shouldRetryVisionOs = visionAttempt.partialPreview != null ||
            errMsg.contains("403") || errMsg.contains("400")
        if (shouldRetryVisionOs) {
            client.clearVisitorData()
            val visionRetry = tryResolveProfile(videoId, InnerTubeClientProfile.VISIONOS, tier)
            if (visionRetry.stream != null) return Result.success(visionRetry.stream)
            if (previewFallback == null && visionRetry.partialPreview != null) {
                previewFallback = visionRetry.partialPreview
            }
            if (visionRetry.failure != null) lastFailure = visionRetry.failure
        }

        // 2) TeamNewPipe Extractor (live player.js cipher + n-challenge deobfuscation)
        val newPipeCandidates = runCatching {
            withTimeoutOrNull(8_000L) {
                newPipeResolver.resolveAudioStreams(videoId, tier)
            }
        }.getOrNull().orEmpty()

        for ((candStream, candClen) in newPipeCandidates) {
            val startOk = client.validateStreamUrl(candStream.streamUrl, candStream.headers, contentLength = null)
            if (!startOk) continue
            val tailOk = if (candClen != null && candClen > 1_100_000L) {
                client.validateStreamUrl(candStream.streamUrl, candStream.headers, contentLength = candClen)
            } else {
                true
            }
            if (tailOk) {
                Timber.d("Resolved full-file YT $videoId via NewPipe (${candStream.qualityLabel})")
                return Result.success(candStream)
            } else if (previewFallback == null) {
                previewFallback = candStream
            }
        }

        // 3) Remaining InnerTube profiles (accepted only if full-file passes tail check)
        for (profile in listOf(
            InnerTubeClientProfile.ANDROID_VR_1_65,
            InnerTubeClientProfile.IPADOS,
            InnerTubeClientProfile.IOS
        )) {
            val attempt = tryResolveProfile(videoId, profile, tier)
            if (attempt.stream != null) return Result.success(attempt.stream)
            if (previewFallback == null && attempt.partialPreview != null) {
                previewFallback = attempt.partialPreview
            }
            if (attempt.failure != null) lastFailure = attempt.failure
        }

        // 4) Short-timeout Piped fallback if any public mirror responds cleanly
        withTimeoutOrNull(3_000L) {
            resolveViaPipedFallback(videoId, tier)
        }?.let { return Result.success(it) }

        return Result.failure(
            lastFailure ?: IllegalStateException(
                previewFallback?.let { "Only capped stream returned for $videoId" }
                    ?: "No playable Jupiter stream found for $videoId"
            )
        )
    }

    private data class ProfileAttempt(
        val stream: StreamInfo? = null,
        val partialPreview: StreamInfo? = null,
        val failure: Throwable? = null
    )

    private suspend fun tryResolveProfile(
        videoId: String,
        profile: InnerTubeClientProfile,
        tier: AudioQualityTier
    ): ProfileAttempt {
        val result = client.post(
            endpoint = "player",
            profile = profile,
            requireVisitorData = true
        ) {
            put("videoId", videoId)
            put("contentCheckOk", true)
            put("racyCheckOk", true)
        }
        val extracted = result.getOrNull()?.let { root ->
            InnerTubeParsers.extractBestAudioStreamWithLength(root, tier)
        } ?: return ProfileAttempt(failure = result.exceptionOrNull())

        val mediaHeaders = mapOf("User-Agent" to profile.userAgent)
        val codecTag = if (extracted.streamInfo.mimeType.contains("webm")) "OPUS" else "AAC"
        val enriched = extracted.streamInfo.copy(
            sourceName = "Jupiter",
            qualityLabel = "$codecTag ${extracted.streamInfo.bitrateKbps}",
            headers = mediaHeaders
        )

        val fullFileOk = client.validateStreamUrl(
            url = enriched.streamUrl,
            headers = mediaHeaders,
            contentLength = extracted.contentLength
        )
        return if (fullFileOk) {
            Timber.d("Resolved full-file YT $videoId via ${profile.name} (${enriched.qualityLabel})")
            ProfileAttempt(stream = enriched)
        } else {
            val startOk = client.validateStreamUrl(
                url = enriched.streamUrl,
                headers = mediaHeaders,
                contentLength = null
            )
            Timber.w("Rejected preview-capped stream for $videoId via ${profile.name}")
            ProfileAttempt(
                partialPreview = enriched.takeIf { startOk },
                failure = IllegalStateException("${profile.name} capped stream")
            )
        }
    }

    override suspend fun matchAndResolveStream(
        title: String,
        artist: String,
        durationMs: Long
    ): StreamInfo? {
        val query = listOf(title.trim(), artist.trim()).filter { it.isNotEmpty() }.joinToString(" ")
        if (query.isBlank()) return null

        val candidates = searchTracks(query, limit = 5).getOrNull().orEmpty()
        if (candidates.isEmpty()) return null

        val best = candidates.firstOrNull { cand ->
            durationMs <= 20_000L || cand.durationMs <= 0L ||
                abs(cand.durationMs - durationMs) <= 18_000L
        } ?: candidates.first()

        return resolveStream(best).getOrNull()
    }

    override suspend fun getRadioNext(track: Track, limit: Int): Result<List<Track>> {
        val videoId = track.sourceUri.removePrefix("songly://yt/")
            .ifBlank { track.id.removePrefix("yt_") }
        return client.post(
            endpoint = "next",
            profile = InnerTubeClientProfile.WEB_REMIX
        ) {
            put("videoId", videoId)
            put("playlistId", "RDAMVM$videoId")
            put("isAudioOnly", true)
        }.map { root ->
            InnerTubeParsers.parseRadioNextTracks(root, limit)
        }
    }

    private suspend fun resolveViaPipedFallback(
        videoId: String,
        tier: AudioQualityTier
    ): StreamInfo? {
        val mirrors = listOf(
            "https://pipedapi.kavin.rocks",
            "https://api.piped.private.coffee"
        )
        for (base in mirrors) {
            val root = client.getJson("$base/streams/$videoId").getOrNull() as? JsonObject
                ?: continue
            val streams = root["audioStreams"] as? JsonArray ?: continue
            val candidates = streams.mapNotNull { el ->
                val obj = el as? JsonObject ?: return@mapNotNull null
                val url = obj["url"]?.jsonPrimitive?.contentOrNull?.takeIf { it.startsWith("http") }
                    ?: return@mapNotNull null
                val mime = obj["mimeType"]?.jsonPrimitive?.contentOrNull ?: "audio/mp4"
                val bitrate = (obj["bitrate"]?.jsonPrimitive?.intOrNull ?: 128_000) / 1000
                Triple(url, mime, bitrate)
            }
            if (candidates.isEmpty()) continue
            val chosen = candidates.minByOrNull { (_, _, kbps) ->
                abs(kbps - tier.targetBitrateKbps)
            } ?: continue
            if (!client.validateStreamUrl(chosen.first, emptyMap(), contentLength = null)) {
                continue
            }

            val codecTag = if (chosen.second.contains("webm")) "OPUS" else "AAC"
            return StreamInfo(
                streamUrl = chosen.first,
                mimeType = chosen.second,
                bitrateKbps = chosen.third,
                sourceName = "Jupiter Mirror",
                qualityLabel = "$codecTag ${chosen.third}"
            )
        }
        return null
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class InnerTubeSourceModule {
    @Binds
    @IntoSet
    abstract fun bindInnerTubeSource(impl: InnerTubeMusicSource): MusicSource
}
