package com.songly.music.source.api

import com.songly.music.core.model.ArtistProfile
import com.songly.music.core.model.ArtistSearchMatch
import com.songly.music.core.model.AudioSourceType
import com.songly.music.core.model.HomeSection
import com.songly.music.core.model.StreamInfo
import com.songly.music.core.model.Track

data class SearchSuggestionsBundle(
    val queries: List<String> = emptyList(),
    val directTracks: List<Track> = emptyList()
)

data class SmartSearchOutput(
    val tracks: List<Track> = emptyList(),
    val artists: List<ArtistSearchMatch> = emptyList(),
    val didYouMeanQuery: String? = null
)

/**
 * Contract for any audio catalog & stream provider (Local, YouTube Music, JioSaavn, Monochrome, Addon, Cloud).
 */
interface MusicSource {
    val sourceType: AudioSourceType
    val displayName: String

    /** Search tracks matching [query]. */
    suspend fun searchTracks(query: String, limit: Int = 25): Result<List<Track>>

    /** Rich search returning tracks, matched artists, and optional spell correction hints. */
    suspend fun searchTracksSmart(query: String, limit: Int = 25): Result<SmartSearchOutput> =
        searchTracks(query, limit).map { SmartSearchOutput(tracks = it) }

    /** Fetch artist profile page (top songs, albums/singles, similar artists) by name or browseId. */
    suspend fun getArtistProfile(artistNameOrBrowseId: String): Result<ArtistProfile?> =
        Result.success(null)

    /** Expand an album, EP, or playlist browseId into playable tracks. */
    suspend fun getCollectionTracks(browseId: String, limit: Int = 40): Result<List<Track>> =
        Result.success(emptyList())

    /** Fetch home / discovery shelves for this source. */
    suspend fun getHomeSections(): Result<List<HomeSection>> = Result.success(emptyList())

    /** Fetch home / discovery shelves tailored to an explicit ISO country code (e.g. IN, US, GLOBAL). */
    suspend fun getHomeSections(regionCode: String?): Result<List<HomeSection>> = getHomeSections()

    /** Resolve a directly playable audio stream for [track]. */
    suspend fun resolveStream(track: Track): Result<StreamInfo>

    /** Called if a previously resolved stream returned HTTP 403/410 mid-playback. */
    suspend fun onStreamRefused(track: Track) {}

    /**
     * Cross-source matching hook: given track metadata from another provider, resolve the best
     * matching stream from this source if available.
     */
    suspend fun matchAndResolveStream(
        title: String,
        artist: String,
        durationMs: Long = 0L
    ): StreamInfo? = null

    /** Fast live autocomplete queries for Search-as-you-type. */
    suspend fun getSearchSuggestions(query: String): List<String> = emptyList()

    /** Rich live autocomplete returning query completions plus direct track matches. */
    suspend fun getSearchSuggestionBundle(query: String): SearchSuggestionsBundle =
        SearchSuggestionsBundle(queries = getSearchSuggestions(query))

    /** Fetch related / radio up-next tracks seeded by [track]. */
    suspend fun getRadioNext(track: Track, limit: Int = 20): Result<List<Track>> =
        Result.success(emptyList())
}

/**
 * Central registry decoupling playback and UI from concrete music source implementations.
 */
interface SourceRegistry {
    fun getSource(type: AudioSourceType): MusicSource?
    fun allSources(): List<MusicSource>
}
