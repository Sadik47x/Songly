package com.songly.music.source.innertube

import com.songly.music.core.model.ArtistCollectionItem
import com.songly.music.core.model.ArtistProfile
import com.songly.music.core.model.ArtistSearchMatch
import com.songly.music.core.model.ArtworkUrlUpgrader
import com.songly.music.core.model.AudioQualityTier
import com.songly.music.core.model.AudioSourceType
import com.songly.music.core.model.HomeSection
import com.songly.music.core.model.StreamInfo
import com.songly.music.core.model.Track
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

data class ParsedSearchResult(
    val tracks: List<Track>,
    val artists: List<ArtistSearchMatch> = emptyList(),
    val playlistBrowseIds: List<String> = emptyList(),
    val continuationToken: String? = null,
    val didYouMeanQuery: String? = null
)

data class ParsedArtistPage(
    val profile: ArtistProfile,
    val topSongsBrowseId: String? = null,
    val topSongsParams: String? = null
)

data class ParsedSuggestions(
    val queries: List<String>,
    val directTracks: List<Track>
)

/**
 * Defensive JSON parsers translating YouTube Music InnerTube responses into domain [Track] models.
 */
object InnerTubeParsers {

    private const val DURATION_REGEX_DELIM = ":"

    fun parseDurationMs(text: String?): Long {
        if (text.isNullOrBlank()) return 0L
        val parts = text.trim().split(DURATION_REGEX_DELIM).mapNotNull { it.toLongOrNull() }
        return when (parts.size) {
            2 -> (parts[0] * 60L + parts[1]) * 1000L
            3 -> (parts[0] * 3600L + parts[1] * 60L + parts[2]) * 1000L
            else -> 0L
        }
    }

    fun parseSearchTracks(root: JsonElement, limit: Int): List<Track> =
        parseSearchResponse(root, limit).tracks

    fun parseSearchResponse(root: JsonElement, limit: Int): ParsedSearchResult {
        val topCards = mutableListOf<JsonObject>()
        collectObjectsByKey(root, "musicCardShelfRenderer", topCards)
        val topCardTracks = topCards.mapNotNull(::parseCardShelfTopTrack)
        val topArtists = topCards.mapNotNull(::parseCardShelfArtist)
        val cardPlaylistIds = topCards.mapNotNull(::parseCardShelfPlaylistBrowseId)

        val corrections = mutableListOf<JsonObject>()
        collectObjectsByKey(root, "didYouMeanRenderer", corrections)
        collectObjectsByKey(root, "showingResultsForRenderer", corrections)
        val correctedQuery = corrections.firstNotNullOfOrNull { obj ->
            obj["correctedQueryEndpoint"]?.jsonObjectOrNull()
                ?.get("searchEndpoint")?.jsonObjectOrNull()
                ?.get("query")?.jsonPrimitive?.contentOrNull
                ?.trim()?.takeIf { it.isNotBlank() }
                ?: obj["correctedQuery"]?.extractRunsText()?.trim()?.takeIf { it.isNotBlank() }
        }

        val collectors = mutableListOf<JsonObject>()
        collectObjectsByKey(root, "musicResponsiveListItemRenderer", collectors)
        val shelfTracks = collectors.mapNotNull(::parseResponsiveListItem)
        val shelfArtists = collectors.mapNotNull(::parseResponsiveListArtist)
        val shelfPlaylistIds = collectors.mapNotNull(::parseResponsiveListPlaylistBrowseId)

        val shelves = mutableListOf<JsonObject>()
        collectObjectsByKey(root, "musicShelfRenderer", shelves)
        val continuation = shelves.firstNotNullOfOrNull { shelf ->
            shelf["continuations"]?.jsonArrayOrNull()
                ?.firstOrNull()?.jsonObjectOrNull()
                ?.get("nextContinuationData")?.jsonObjectOrNull()
                ?.get("continuation")?.jsonPrimitive?.contentOrNull
                ?.takeIf { it.isNotBlank() }
        }

        val merged = (topCardTracks + shelfTracks)
            .distinctBy { it.id }
            .take(limit)
        val artists = (topArtists + shelfArtists)
            .distinctBy { it.browseId }
            .take(5)
        val playlists = (cardPlaylistIds + shelfPlaylistIds)
            .distinct()
            .take(4)

        return ParsedSearchResult(
            tracks = merged,
            artists = artists,
            playlistBrowseIds = playlists,
            continuationToken = continuation,
            didYouMeanQuery = correctedQuery
        )
    }

    fun parseArtistPage(
        root: JsonElement,
        browseId: String,
        fallbackName: String = ""
    ): ParsedArtistPage? {
        val headers = mutableListOf<JsonObject>()
        collectObjectsByKey(root, "musicImmersiveHeaderRenderer", headers)
        collectObjectsByKey(root, "musicVisualHeaderRenderer", headers)
        collectObjectsByKey(root, "musicResponsiveHeaderRenderer", headers)
        val header = headers.firstOrNull()

        val name = header?.get("title")?.extractRunsText()?.trim()?.takeIf { it.isNotBlank() }
            ?: fallbackName.ifBlank { return null }
        val subtitle = (header?.get("subscriptionButton")?.jsonObjectOrNull()
            ?.get("subscribeButtonRenderer")?.jsonObjectOrNull()
            ?.get("subscriberCountText")?.extractRunsText()
            ?: header?.get("description")?.extractRunsText()
            ?: "").trim()
        val artwork = header?.let { h ->
            extractLargestThumbnail(h["thumbnail"]?.jsonObjectOrNull()?.get("musicThumbnailRenderer"))
                ?: extractLargestThumbnailFromList(
                    h["thumbnail"]?.jsonObjectOrNull()?.get("thumbnails")?.jsonArrayOrNull()
                )
        }

        val shelves = mutableListOf<JsonObject>()
        collectObjectsByKey(root, "musicShelfRenderer", shelves)
        val topShelfTracks = shelves.flatMap { shelf ->
            shelf["contents"]?.jsonArrayOrNull().orEmpty().mapNotNull { el ->
                el.jsonObjectOrNull()?.get("musicResponsiveListItemRenderer")?.jsonObjectOrNull()
                    ?.let(::parseResponsiveListItem)
            }
        }.distinctBy { it.id }

        val topSongsEndpoint = shelves.firstNotNullOfOrNull { shelf ->
            val bottom = shelf["bottomEndpoint"]?.jsonObjectOrNull()
                ?.get("browseEndpoint")?.jsonObjectOrNull()
                ?: shelf["moreContentButton"]?.jsonObjectOrNull()
                    ?.get("buttonRenderer")?.jsonObjectOrNull()
                    ?.get("navigationEndpoint")?.jsonObjectOrNull()
                    ?.get("browseEndpoint")?.jsonObjectOrNull()
            val bId = bottom?.get("browseId")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: return@firstNotNullOfOrNull null
            bId to bottom["params"]?.jsonPrimitive?.contentOrNull
        }

        val carousels = mutableListOf<JsonObject>()
        collectObjectsByKey(root, "musicCarouselShelfRenderer", carousels)
        val albums = mutableListOf<ArtistCollectionItem>()
        val similarArtists = mutableListOf<ArtistCollectionItem>()

        for (shelf in carousels) {
            val sectionTitle = shelf["header"]?.jsonObjectOrNull()
                ?.get("musicCarouselShelfBasicHeaderRenderer")?.jsonObjectOrNull()
                ?.get("title")?.extractRunsText()?.lowercase().orEmpty()
            val items = shelf["contents"]?.jsonArrayOrNull().orEmpty()
            for (el in items) {
                val twoRow = el.jsonObjectOrNull()?.get("musicTwoRowItemRenderer")?.jsonObjectOrNull() ?: continue
                val navBrowse = twoRow["navigationEndpoint"]?.jsonObjectOrNull()
                    ?.get("browseEndpoint")?.jsonObjectOrNull()
                    ?.get("browseId")?.jsonPrimitive?.contentOrNull
                    ?.takeIf { it.isNotBlank() }
                    ?: continue
                val itemTitle = twoRow["title"]?.extractRunsText()?.trim()?.takeIf { it.isNotBlank() } ?: continue
                val itemSub = twoRow["subtitle"]?.extractRunsText()?.trim().orEmpty()
                val itemArt = extractLargestThumbnail(
                    twoRow["thumbnailRenderer"]?.jsonObjectOrNull()?.get("musicThumbnailRenderer")
                )
                val isArtistItem = navBrowse.startsWith("UC") ||
                    sectionTitle.contains("artist") ||
                    sectionTitle.contains("fans might also like")
                val coll = ArtistCollectionItem(
                    browseId = navBrowse,
                    title = itemTitle,
                    subtitle = itemSub,
                    artworkUrl = itemArt,
                    isArtist = isArtistItem
                )
                if (isArtistItem) {
                    similarArtists += coll
                } else {
                    albums += coll
                }
            }
        }

        return ParsedArtistPage(
            profile = ArtistProfile(
                browseId = browseId,
                name = name,
                subtitle = subtitle,
                artworkUrl = artwork,
                topSongs = topShelfTracks,
                albums = albums.distinctBy { it.browseId }.take(14),
                similarArtists = similarArtists.distinctBy { it.browseId }.take(12)
            ),
            topSongsBrowseId = topSongsEndpoint?.first,
            topSongsParams = topSongsEndpoint?.second
        )
    }

    private fun parseCardShelfArtist(obj: JsonObject): ArtistSearchMatch? {
        val browseId = obj["onTap"]?.jsonObjectOrNull()
            ?.get("browseEndpoint")?.jsonObjectOrNull()
            ?.get("browseId")?.jsonPrimitive?.contentOrNull
            ?.takeIf { it.startsWith("UC") }
            ?: return null
        val name = obj["title"]?.extractRunsText()?.trim()?.takeIf { it.isNotBlank() } ?: return null
        val subtitle = obj["subtitle"]?.extractRunsText()?.trim().orEmpty()
        val art = extractLargestThumbnail(
            obj["thumbnail"]?.jsonObjectOrNull()?.get("musicThumbnailRenderer")
        )
        return ArtistSearchMatch(browseId = browseId, name = name, subtitle = subtitle, artworkUrl = art)
    }

    private fun parseCardShelfPlaylistBrowseId(obj: JsonObject): String? {
        val bId = obj["onTap"]?.jsonObjectOrNull()
            ?.get("browseEndpoint")?.jsonObjectOrNull()
            ?.get("browseId")?.jsonPrimitive?.contentOrNull
            ?: return null
        return bId.takeIf { it.startsWith("VL") || it.startsWith("OLAK") || it.startsWith("RDCLAK") }
    }

    private fun parseResponsiveListArtist(obj: JsonObject): ArtistSearchMatch? {
        val browseId = obj["navigationEndpoint"]?.jsonObjectOrNull()
            ?.get("browseEndpoint")?.jsonObjectOrNull()
            ?.get("browseId")?.jsonPrimitive?.contentOrNull
            ?.takeIf { it.startsWith("UC") }
            ?: return null
        val flexColumns = obj["flexColumns"]?.jsonArrayOrNull().orEmpty()
        val name = flexColumns.getOrNull(0)?.jsonObjectOrNull()
            ?.get("musicResponsiveListItemFlexColumnRenderer")?.jsonObjectOrNull()
            ?.get("text")?.extractRunsText()?.trim()?.takeIf { it.isNotBlank() }
            ?: return null
        val sub = flexColumns.getOrNull(1)?.jsonObjectOrNull()
            ?.get("musicResponsiveListItemFlexColumnRenderer")?.jsonObjectOrNull()
            ?.get("text")?.extractRunsText()?.trim().orEmpty()
        val art = extractLargestThumbnail(
            obj["thumbnail"]?.jsonObjectOrNull()?.get("musicThumbnailRenderer")
        )
        return ArtistSearchMatch(browseId = browseId, name = name, subtitle = sub, artworkUrl = art)
    }

    private fun parseResponsiveListPlaylistBrowseId(obj: JsonObject): String? {
        val bId = obj["navigationEndpoint"]?.jsonObjectOrNull()
            ?.get("browseEndpoint")?.jsonObjectOrNull()
            ?.get("browseId")?.jsonPrimitive?.contentOrNull
            ?: return null
        return bId.takeIf { it.startsWith("VL") || it.startsWith("OLAK") || it.startsWith("RDCLAK") }
    }

    fun parseMusicSearchSuggestions(root: JsonElement): ParsedSuggestions {
        val suggestionObjs = mutableListOf<JsonObject>()
        collectObjectsByKey(root, "searchSuggestionRenderer", suggestionObjs)
        val queries = suggestionObjs.mapNotNull { obj ->
            obj["suggestion"]?.extractRunsText()?.trim()?.takeIf { it.isNotBlank() }
        }.distinct().take(8)

        val itemObjs = mutableListOf<JsonObject>()
        collectObjectsByKey(root, "musicResponsiveListItemRenderer", itemObjs)
        val directTracks = itemObjs.mapNotNull(::parseResponsiveListItem)
            .distinctBy { it.id }
            .take(4)

        return ParsedSuggestions(queries = queries, directTracks = directTracks)
    }

    fun parseHomeSections(root: JsonElement): List<HomeSection> {
        val carousels = mutableListOf<JsonObject>()
        collectObjectsByKey(root, "musicCarouselShelfRenderer", carousels)

        val sections = mutableListOf<HomeSection>()
        carousels.forEachIndexed { idx, shelf ->
            val headerTitle = shelf["header"]
                ?.jsonObjectOrNull()
                ?.get("musicCarouselShelfBasicHeaderRenderer")
                ?.jsonObjectOrNull()
                ?.get("title")
                ?.extractRunsText()
                ?.takeIf { it.isNotBlank() }
                ?: return@forEachIndexed

            val contents = shelf["contents"]?.jsonArrayOrNull() ?: return@forEachIndexed
            val tracks = contents.mapNotNull { item ->
                val twoRow = item.jsonObjectOrNull()?.get("musicTwoRowItemRenderer")?.jsonObjectOrNull()
                val listRow = item.jsonObjectOrNull()?.get("musicResponsiveListItemRenderer")?.jsonObjectOrNull()
                when {
                    listRow != null -> parseResponsiveListItem(listRow)
                    twoRow != null -> parseTwoRowItem(twoRow)
                    else -> null
                }
            }.distinctBy { it.id }

            if (tracks.isNotEmpty()) {
                sections += HomeSection(
                    id = "yt_home_$idx",
                    title = headerTitle,
                    tracks = tracks
                )
            }
        }
        return sections
    }

    fun parseRadioNextTracks(root: JsonElement, limit: Int): List<Track> {
        val panels = mutableListOf<JsonObject>()
        collectObjectsByKey(root, "playlistPanelVideoRenderer", panels)
        return panels.mapNotNull(::parsePlaylistPanelItem)
            .distinctBy { it.id }
            .take(limit)
    }

    data class ChartPlaylistRef(val title: String, val browseId: String)

    fun parseChartPlaylists(root: JsonElement): List<ChartPlaylistRef> {
        val twoRows = mutableListOf<JsonObject>()
        collectObjectsByKey(root, "musicTwoRowItemRenderer", twoRows)
        return twoRows.mapNotNull { obj ->
            val browseId = obj["navigationEndpoint"]?.jsonObjectOrNull()
                ?.get("browseEndpoint")?.jsonObjectOrNull()
                ?.get("browseId")?.jsonPrimitive?.contentOrNull
                ?.takeIf { it.startsWith("VL") }
                ?: return@mapNotNull null
            val title = obj["title"]?.extractRunsText()?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            ChartPlaylistRef(title = title, browseId = browseId)
        }.distinctBy { it.browseId }
    }

    data class ExtractedFormat(
        val streamInfo: StreamInfo,
        val contentLength: Long?
    )

    fun extractBestAudioStreamWithLength(
        root: JsonElement,
        qualityTier: AudioQualityTier = AudioQualityTier.HIGH
    ): ExtractedFormat? {
        val streamingData = root.jsonObjectOrNull()?.get("streamingData")?.jsonObjectOrNull()
            ?: return null

        val expiresInSec = streamingData["expiresInSeconds"]
            ?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 21_600L

        val adaptiveFormats = streamingData["adaptiveFormats"]?.jsonArrayOrNull().orEmpty()
        val regularFormats = streamingData["formats"]?.jsonArrayOrNull().orEmpty()

        data class Candidate(val url: String, val mime: String, val kbps: Int, val clen: Long?)

        val audioCandidates = (adaptiveFormats + regularFormats)
            .mapNotNull { it.jsonObjectOrNull() }
            .mapNotNull { fmt ->
                val url = fmt["url"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                val mime = fmt["mimeType"]?.jsonPrimitive?.contentOrNull.orEmpty()
                if (!mime.startsWith("audio/") && adaptiveFormats.isNotEmpty()) {
                    return@mapNotNull null
                }
                val bitrate = fmt["bitrate"]?.jsonPrimitive?.intOrNull ?: 0
                val clen = fmt["contentLength"]?.jsonPrimitive?.contentOrNull?.toLongOrNull()
                Candidate(url, mime.substringBefore(";").ifBlank { "audio/mp4" }, bitrate / 1000, clen)
            }

        if (audioCandidates.isEmpty()) return null

        val target = qualityTier.targetBitrateKbps
        val chosen = audioCandidates.minByOrNull { cand ->
            val diff = cand.kbps - target
            if (diff <= 0) -diff else diff * 2
        } ?: audioCandidates.maxByOrNull { it.kbps } ?: return null

        return ExtractedFormat(
            streamInfo = StreamInfo(
                streamUrl = chosen.url,
                mimeType = chosen.mime,
                bitrateKbps = chosen.kbps.coerceAtLeast(64),
                expiresAtEpochMs = System.currentTimeMillis() + expiresInSec * 1000L
            ),
            contentLength = chosen.clen
        )
    }

    fun extractBestAudioStream(
        root: JsonElement,
        qualityTier: AudioQualityTier = AudioQualityTier.HIGH
    ): StreamInfo? = extractBestAudioStreamWithLength(root, qualityTier)?.streamInfo

    private fun parseCardShelfTopTrack(obj: JsonObject): Track? {
        val videoId = obj["onTap"]?.jsonObjectOrNull()
            ?.get("watchEndpoint")?.jsonObjectOrNull()
            ?.get("videoId")?.jsonPrimitive?.contentOrNull
            ?: return null

        val title = obj["title"]?.extractRunsText()?.trim()?.takeIf { it.isNotBlank() }
            ?: return null

        val subtitleSegments = obj["subtitle"]?.extractRunSegments().orEmpty()
            .filter {
                it != " • " &&
                    !it.equals("Song", true) &&
                    !it.equals("Video", true) &&
                    !it.equals("EP", true) &&
                    !it.equals("Single", true)
            }
        val artist = subtitleSegments.firstOrNull().orEmpty().ifBlank { "Unknown Artist" }
        val durationStr = subtitleSegments.lastOrNull { it.contains(":") }
        val album = subtitleSegments.getOrNull(1)?.takeUnless { it.contains(":") }.orEmpty()

        val artwork = extractLargestThumbnail(
            obj["thumbnail"]?.jsonObjectOrNull()?.get("musicThumbnailRenderer")
        ) ?: "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"

        return Track(
            id = "yt_$videoId",
            title = title,
            artist = artist,
            album = album,
            durationMs = parseDurationMs(durationStr),
            artworkUrl = artwork,
            sourceType = AudioSourceType.YOUTUBE_MUSIC,
            sourceUri = "songly://yt/$videoId"
        )
    }

    private fun parseResponsiveListItem(obj: JsonObject): Track? {
        val videoId = obj["playlistItemData"]?.jsonObjectOrNull()
            ?.get("videoId")?.jsonPrimitive?.contentOrNull
            ?: obj["overlay"]?.jsonObjectOrNull()
                ?.get("musicItemThumbnailOverlayRenderer")?.jsonObjectOrNull()
                ?.get("content")?.jsonObjectOrNull()
                ?.get("musicPlayButtonRenderer")?.jsonObjectOrNull()
                ?.get("playNavigationEndpoint")?.jsonObjectOrNull()
                ?.get("watchEndpoint")?.jsonObjectOrNull()
                ?.get("videoId")?.jsonPrimitive?.contentOrNull
            ?: return null

        val flexColumns = obj["flexColumns"]?.jsonArrayOrNull().orEmpty()
        val title = flexColumns.getOrNull(0)
            ?.jsonObjectOrNull()
            ?.get("musicResponsiveListItemFlexColumnRenderer")?.jsonObjectOrNull()
            ?.get("text")?.extractRunsText()
            ?.takeIf { it.isNotBlank() }
            ?: return null

        val subtitleRuns = flexColumns.getOrNull(1)
            ?.jsonObjectOrNull()
            ?.get("musicResponsiveListItemFlexColumnRenderer")?.jsonObjectOrNull()
            ?.get("text")?.extractRunSegments()
            .orEmpty()

        val filteredMeta = subtitleRuns.filter {
            it != " • " && !it.equals("Song", true) && !it.equals("Video", true)
        }
        val artist = filteredMeta.firstOrNull().orEmpty().ifBlank { "Unknown Artist" }
        val durationStr = filteredMeta.lastOrNull { it.contains(":") }
        val album = filteredMeta.getOrNull(1)?.takeUnless { it.contains(":") }.orEmpty()

        val artwork = extractLargestThumbnail(
            obj["thumbnail"]?.jsonObjectOrNull()?.get("musicThumbnailRenderer")
        ) ?: "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"

        return Track(
            id = "yt_$videoId",
            title = title,
            artist = artist,
            album = album,
            durationMs = parseDurationMs(durationStr),
            artworkUrl = artwork,
            sourceType = AudioSourceType.YOUTUBE_MUSIC,
            sourceUri = "songly://yt/$videoId"
        )
    }

    private fun parseTwoRowItem(obj: JsonObject): Track? {
        val videoId = obj["navigationEndpoint"]?.jsonObjectOrNull()
            ?.get("watchEndpoint")?.jsonObjectOrNull()
            ?.get("videoId")?.jsonPrimitive?.contentOrNull
            ?: obj["thumbnailOverlay"]?.jsonObjectOrNull()
                ?.get("musicItemThumbnailOverlayRenderer")?.jsonObjectOrNull()
                ?.get("content")?.jsonObjectOrNull()
                ?.get("musicPlayButtonRenderer")?.jsonObjectOrNull()
                ?.get("playNavigationEndpoint")?.jsonObjectOrNull()
                ?.get("watchEndpoint")?.jsonObjectOrNull()
                ?.get("videoId")?.jsonPrimitive?.contentOrNull
            ?: return null

        val title = obj["title"]?.extractRunsText()?.takeIf { it.isNotBlank() } ?: return null
        val subtitle = obj["subtitle"]?.extractRunsText().orEmpty()
        val artist = subtitle.substringBefore("•").trim().ifBlank { "Unknown Artist" }
        val artwork = extractLargestThumbnail(
            obj["thumbnailRenderer"]?.jsonObjectOrNull()?.get("musicThumbnailRenderer")
        ) ?: "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"

        return Track(
            id = "yt_$videoId",
            title = title,
            artist = artist,
            artworkUrl = artwork,
            sourceType = AudioSourceType.YOUTUBE_MUSIC,
            sourceUri = "songly://yt/$videoId"
        )
    }

    private fun parsePlaylistPanelItem(obj: JsonObject): Track? {
        val videoId = obj["videoId"]?.jsonPrimitive?.contentOrNull ?: return null
        val title = obj["title"]?.extractRunsText()?.takeIf { it.isNotBlank() } ?: return null
        val byline = obj["longBylineText"]?.extractRunSegments()
            ?: obj["shortBylineText"]?.extractRunSegments()
            ?: emptyList()
        val artist = byline.firstOrNull { it != " • " }.orEmpty().ifBlank { "Unknown Artist" }
        val durationStr = obj["lengthText"]?.extractRunsText()
        val artwork = extractLargestThumbnailFromList(
            obj["thumbnail"]?.jsonObjectOrNull()?.get("thumbnails")?.jsonArrayOrNull()
        ) ?: "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"

        return Track(
            id = "yt_$videoId",
            title = title,
            artist = artist,
            durationMs = parseDurationMs(durationStr),
            artworkUrl = artwork,
            sourceType = AudioSourceType.YOUTUBE_MUSIC,
            sourceUri = "songly://yt/$videoId"
        )
    }

    private fun extractLargestThumbnail(renderer: JsonElement?): String? {
        val list = renderer?.jsonObjectOrNull()
            ?.get("thumbnail")?.jsonObjectOrNull()
            ?.get("thumbnails")?.jsonArrayOrNull()
        return extractLargestThumbnailFromList(list)
    }

    private fun extractLargestThumbnailFromList(list: JsonArray?): String? {
        if (list == null) return null
        val rawUrl = list.mapNotNull { it.jsonObjectOrNull() }
            .maxByOrNull { it["width"]?.jsonPrimitive?.longOrNull ?: 0L }
            ?.get("url")?.jsonPrimitive?.contentOrNull
        return ArtworkUrlUpgrader.upgrade(rawUrl)
    }

    private fun collectObjectsByKey(
        element: JsonElement,
        targetKey: String,
        out: MutableList<JsonObject>
    ) {
        when (element) {
            is JsonObject -> {
                element[targetKey]?.jsonObjectOrNull()?.let { out += it }
                element.values.forEach { child ->
                    collectObjectsByKey(child, targetKey, out)
                }
            }
            is JsonArray -> {
                element.forEach { child ->
                    collectObjectsByKey(child, targetKey, out)
                }
            }
            else -> Unit
        }
    }

    private fun JsonElement.extractRunsText(): String =
        extractRunSegments().joinToString("")

    private fun JsonElement.extractRunSegments(): List<String> {
        val obj = jsonObjectOrNull() ?: return emptyList()
        val simple = obj["simpleText"]?.jsonPrimitive?.contentOrNull
        if (!simple.isNullOrBlank()) return listOf(simple)
        val runs = obj["runs"]?.jsonArrayOrNull() ?: return emptyList()
        return runs.mapNotNull { it.jsonObjectOrNull()?.get("text")?.jsonPrimitive?.contentOrNull }
    }

    private fun JsonElement.jsonObjectOrNull(): JsonObject? = this as? JsonObject
    private fun JsonElement.jsonArrayOrNull(): JsonArray? = this as? JsonArray
}
