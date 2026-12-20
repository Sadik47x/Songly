package com.songly.music.source.innertube

import com.songly.music.core.database.UserPreferencesRepository
import com.songly.music.core.model.ArtworkUrlUpgrader
import com.songly.music.core.model.AudioQualityTier
import com.songly.music.core.model.AudioSourceType
import com.songly.music.core.model.ChartRegions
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
import kotlinx.serialization.json.jsonObject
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

        val words = trimmed.split(Regex("\\s+")).filter { it.isNotBlank() }
        val looksLikeLyricOrMultiWord = words.size >= 2

        // Fetch unfiltered (Top Result + DidYouMean), Songs-filtered official audio, iTunes official fuzzy/lyric index, and "<lyric> song" boost concurrently.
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
                put("params", SONGS_SEARCH_PARAMS)
            }.map { root -> InnerTubeParsers.parseSearchResponse(root, limit) }
        }
        val itunesDeferred = if (looksLikeLyricOrMultiWord) {
            async {
                withTimeoutOrNull(1_800L) { fetchItunesOfficialMatches(trimmed, limit = 5) }.orEmpty()
            }
        } else null
        val lyricSongDeferred = if (words.size >= 3 && !trimmed.contains("song", ignoreCase = true)) {
            async {
                withTimeoutOrNull(2_400L) {
                    client.post(
                        endpoint = "search",
                        profile = InnerTubeClientProfile.WEB_REMIX
                    ) {
                        put("query", "$trimmed song")
                        put("params", SONGS_SEARCH_PARAMS)
                    }.getOrNull()?.let { InnerTubeParsers.parseSearchResponse(it, 10) }
                }
            }
        } else null

        val generalRes = generalDeferred.await()
        val songsRes = songsDeferred.await()
        val generalParsed = generalRes.getOrNull()
        val songsParsed = songsRes.getOrNull()
        val itunesMatches = itunesDeferred?.await().orEmpty()
        val lyricParsed = lyricSongDeferred?.await()

        val didYouMean = generalParsed?.didYouMeanQuery ?: songsParsed?.didYouMeanQuery

        val merged = buildList {
            // 1. Official typo correction from YouTube / showingResultsFor -> always run in clean Songs mode
            if (!didYouMean.isNullOrBlank() && !didYouMean.equals(trimmed, ignoreCase = true)) {
                val repaired = withTimeoutOrNull(2_200L) {
                    client.post(
                        endpoint = "search",
                        profile = InnerTubeClientProfile.WEB_REMIX
                    ) {
                        put("query", didYouMean)
                        put("params", SONGS_SEARCH_PARAMS)
                    }.getOrNull()?.let { InnerTubeParsers.parseSearchResponse(it, limit) }
                }
                repaired?.tracks?.let(::addAll)
            }

            // 2. Clean official songs from lyric/typo index (e.g. "hum tere bin ab reh nahi sakte" -> "Tum Hi Ho - Arijit Singh")
            if (itunesMatches.isNotEmpty()) {
                val lead = itunesMatches.first()
                val alreadyTop = songsParsed?.tracks.orEmpty().take(3).any { cand ->
                    cand.title.contains(lead.title.substringBefore("(").trim(), ignoreCase = true)
                }
                if (!alreadyTop) {
                    val resolvedYt = withTimeoutOrNull(1_800L) {
                        client.post(
                            endpoint = "search",
                            profile = InnerTubeClientProfile.WEB_REMIX
                        ) {
                            put("query", "${lead.title} ${lead.artist}")
                            put("params", SONGS_SEARCH_PARAMS)
                        }.getOrNull()?.let { InnerTubeParsers.parseSearchResponse(it, 4) }
                    }
                    resolvedYt?.tracks?.let(::addAll)
                }
            }

            // 3. Multi-word lyric "+ song" Songs-filter matches (clean studio songs above cover/status videos)
            lyricParsed?.tracks?.let(::addAll)

            // 4. Native YouTube Music Songs & General Top Result
            generalParsed?.tracks?.firstOrNull()?.let(::add)
            songsParsed?.tracks?.let(::addAll)
            generalParsed?.tracks?.let(::addAll)

            // 5. Virtual match tracks from iTunes if YouTube had fewer clean matches
            if (itunesMatches.isNotEmpty()) {
                addAll(itunesMatches)
            }
        }.distinctBy { it.normalizedKey }.toMutableList()

        // 6. Last-resort rescue via LRCLib lyrics index or Search Suggestions if still sparse (< 4)
        if (merged.size < 4) {
            val lrcCandidate = if (words.size >= 2) {
                withTimeoutOrNull(1_500L) { fetchLrcLibTopMatch(trimmed) }
            } else null
            val repairQuery = lrcCandidate
                ?: didYouMean?.takeUnless { it.equals(trimmed, ignoreCase = true) }
                ?: getSearchSuggestions(trimmed).firstOrNull { !it.equals(trimmed, true) }

            if (!repairQuery.isNullOrBlank()) {
                val repaired = withTimeoutOrNull(2_000L) {
                    client.post(
                        endpoint = "search",
                        profile = InnerTubeClientProfile.WEB_REMIX
                    ) {
                        put("query", repairQuery)
                        put("params", SONGS_SEARCH_PARAMS)
                    }.getOrNull()?.let { InnerTubeParsers.parseSearchResponse(it, limit) }
                }
                repaired?.tracks?.let { extra ->
                    merged.addAll(0, extra.take(6))
                }
            }
        }

        val finalList = merged.distinctBy { it.normalizedKey }.take(limit)
        if (finalList.isNotEmpty()) {
            Result.success(
                SmartSearchOutput(
                    tracks = finalList,
                    didYouMeanQuery = didYouMean ?: itunesMatches.firstOrNull()?.title?.takeIf {
                        !trimmed.contains(it.substringBefore("(").trim(), ignoreCase = true)
                    }
                )
            )
        } else {
            songsRes.exceptionOrNull()?.let { Result.failure(it) }
                ?: generalRes.exceptionOrNull()?.let { Result.failure(it) }
                ?: Result.success(SmartSearchOutput())
        }
    }

    private suspend fun fetchItunesOfficialMatches(query: String, limit: Int): List<Track> {
        val enc = URLEncoder.encode(query, "UTF-8")
        val url = "https://itunes.apple.com/search?term=$enc&entity=song&limit=$limit"
        val root = client.getJson(url).getOrNull() as? JsonObject ?: return emptyList()
        val results = root["results"] as? JsonArray ?: return emptyList()
        return results.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val trackId = obj["trackId"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            val title = obj["trackName"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            val artist = obj["artistName"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            val album = obj["collectionName"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val art = obj["artworkUrl100"]?.jsonPrimitive?.contentOrNull
                ?.let { ArtworkUrlUpgrader.upgrade(it) }
            Track(
                id = "match_it_$trackId",
                title = title,
                artist = artist,
                album = album,
                durationMs = 0L,
                artworkUrl = art,
                sourceType = AudioSourceType.YOUTUBE_MUSIC,
                sourceUri = "songly://match/it_$trackId"
            )
        }.distinctBy { it.normalizedKey }
    }

    private suspend fun fetchLrcLibTopMatch(query: String): String? {
        val enc = URLEncoder.encode(query, "UTF-8")
        val arr = client.getJson("https://lrclib.net/api/search?q=$enc").getOrNull() as? JsonArray
            ?: return null
        val first = arr.firstOrNull() as? JsonObject ?: return null
        val track = first["trackName"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val artist = first["artistName"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        return listOf(track, artist).filter { it.isNotBlank() }.joinToString(" ").ifBlank { null }
    }

    override suspend fun getHomeSections(): Result<List<HomeSection>> =
        getHomeSections(regionCode = null)

    override suspend fun getHomeSections(regionCode: String?): Result<List<HomeSection>> = coroutineScope {
        val effectiveCode = ChartRegions.resolveEffectiveCode(
            savedCode = regionCode.orEmpty(),
            deviceCountry = Locale.getDefault().country
        )
        val regionMeta = ChartRegions.find(effectiveCode)
        val ytGl = if (effectiveCode == ChartRegions.GLOBAL_CODE) "US" else effectiveCode

        // 1) Real daily-updated Top 50 Streaming Songs (Apple Music RSS)
        val appleTop50Deferred = async {
            withTimeoutOrNull(4_500L) {
                fetchAppleTop50(effectiveCode, regionMeta.displayName)
            }.orEmpty()
        }

        // 2) Country-aware YouTube Music charts (used for Trending 20 outside IN and full BD fallback)
        val chartsDeferred = async {
            val chartBrowse = client.post(
                endpoint = "browse",
                profile = InnerTubeClientProfile.WEB_REMIX,
                glOverride = ytGl
            ) {
                put("browseId", "FEmusic_charts")
                putJsonObject("formData") {
                    putJsonArray("selectedValues") { add(ytGl) }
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
                        profile = InnerTubeClientProfile.WEB_REMIX,
                        glOverride = ytGl
                    ) {
                        put("browseId", ref.browseId)
                    }.getOrNull()?.let { plRoot ->
                        val tracks = InnerTubeParsers.parseSearchTracks(plRoot, 50)
                        if (tracks.isEmpty()) null
                        else {
                            val isTrending = ref.title.contains("Trending", true)
                            val cleanTitle = when {
                                isTrending -> "Trending 20 (${regionMeta.displayName})"
                                ref.title.contains("Daily", true) || ref.title.contains("Top 100", true) ->
                                    "Top 50 Charts (${regionMeta.displayName})"
                                else -> ref.title
                            }
                            HomeSection(
                                id = "yt_chart_${effectiveCode}_${ref.browseId}",
                                title = cleanTitle,
                                subtitle = if (isTrending) {
                                    "Updated live • ${regionMeta.flagEmoji} ${regionMeta.displayName}"
                                } else {
                                    "Updated live • ${regionMeta.displayName}"
                                },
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
                profile = InnerTubeClientProfile.WEB_REMIX,
                glOverride = ytGl
            ) {
                put("browseId", "FEmusic_home")
            }.map { root -> InnerTubeParsers.parseHomeSections(root) }
        }
        val exploreDeferred = async {
            client.post(
                endpoint = "browse",
                profile = InnerTubeClientProfile.WEB_REMIX,
                glOverride = ytGl
            ) {
                put("browseId", "FEmusic_explore")
            }.map { root -> InnerTubeParsers.parseHomeSections(root) }
        }

        val appleTop50 = appleTop50Deferred.await()
        val ytCharts = chartsDeferred.await()
        val homeRes = homeDeferred.await()
        val exploreRes = exploreDeferred.await()

        val combined = buildList {
            if (appleTop50.isNotEmpty()) {
                add(
                    HomeSection(
                        id = "apple_top50_$effectiveCode",
                        title = "Top 50 Charts (${regionMeta.displayName})",
                        subtitle = "Live streaming hits • ${regionMeta.flagEmoji} ${regionMeta.displayName}",
                        tracks = appleTop50.take(50)
                    )
                )
            }
            // In India, YT Video charts are skewed toward spam uploads; reserve IN Trending 20 for clean Audio Top Hits.
            val ytTrending = ytCharts.firstOrNull { it.title.contains("Trending", true) }
            if (effectiveCode != "IN" && ytTrending != null) {
                add(ytTrending)
            } else if (appleTop50.isEmpty()) {
                addAll(ytCharts.sortedByDescending { it.tracks.size })
            }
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

    private suspend fun fetchAppleTop50(countryCode: String, regionLabel: String): List<Track> {
        if (countryCode.equals("BD", ignoreCase = true)) {
            return emptyList()
        }
        if (countryCode.equals(ChartRegions.GLOBAL_CODE, ignoreCase = true)) {
            return coroutineScope {
                val markets = listOf("us", "gb", "in", "au")
                val lists = markets.map { m ->
                    async { fetchAppleCountryRss(m, 15, "$regionLabel Top 50") }
                }.map { it.await() }
                val interleaved = buildList {
                    val maxLen = lists.maxOfOrNull { it.size } ?: 0
                    for (idx in 0 until maxLen) {
                        lists.forEach { lst ->
                            lst.getOrNull(idx)?.let(::add)
                        }
                    }
                }
                interleaved.distinctBy { it.normalizedKey }.take(50)
            }
        }
        return fetchAppleCountryRss(countryCode.lowercase(), 50, "$regionLabel Top 50")
    }

    private suspend fun fetchAppleCountryRss(
        storefrontCode: String,
        limit: Int,
        albumTag: String
    ): List<Track> {
        val url = "https://rss.marketingtools.apple.com/api/v2/$storefrontCode/music/most-played/$limit/songs.json"
        val root = client.getJson(url).getOrNull() as? JsonObject ?: return emptyList()
        val feed = root["feed"] as? JsonObject ?: return emptyList()
        val results = feed["results"] as? JsonArray ?: return emptyList()

        return results.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val songId = obj["id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            val title = obj["name"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            val artist = obj["artistName"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            val art100 = obj["artworkUrl100"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val artHiRes = if (art100.contains("100x100")) {
                art100.replace("100x100", "600x600")
            } else {
                art100.ifBlank { null }
            }
            val matchId = "${storefrontCode}_$songId"
            Track(
                id = "match_$matchId",
                title = title,
                artist = artist,
                album = albumTag,
                durationMs = 0L,
                artworkUrl = artHiRes,
                sourceType = AudioSourceType.YOUTUBE_MUSIC,
                sourceUri = "songly://match/$matchId"
            )
        }.distinctBy { it.normalizedKey }.take(limit)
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
        var videoId = track.sourceUri.removePrefix("songly://yt/")
            .ifBlank { track.id.removePrefix("yt_") }
        if (track.sourceUri.startsWith("songly://match/") || !videoId.matches(YOUTUBE_VIDEO_ID_REGEX)) {
            val seedQuery = listOf(track.title.trim(), track.artist.trim())
                .filter { it.isNotEmpty() }
                .joinToString(" ")
            val matched = if (seedQuery.isNotBlank()) {
                searchTracks(seedQuery, limit = 3).getOrNull()?.firstOrNull()
            } else null
            videoId = matched?.sourceUri?.removePrefix("songly://yt/")
                ?.ifBlank { matched.id.removePrefix("yt_") }
                .orEmpty()
        }
        if (videoId.isBlank()) return Result.success(emptyList())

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

    private companion object {
        const val SONGS_SEARCH_PARAMS = "EgWKAQIIAWoKEAMQBBAJEAoQBQ%3D%3D"
        val YOUTUBE_VIDEO_ID_REGEX = Regex("^[a-zA-Z0-9_-]{11}$")
    }

    private suspend fun resolveViaPipedFallback(
        videoId: String,
        tier: AudioQualityTier
    ): StreamInfo? {
        val defaultMirrors = listOf(
            "https://pipedapi.kavin.rocks",
            "https://api.piped.private.coffee"
        )
        val mirrors = (com.songly.music.core.network.SonglyRuntimeConfigHolder.pipedMirrors + defaultMirrors)
            .map { it.trim().trimEnd('/') }
            .filter { it.startsWith("https://") }
            .distinct()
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
