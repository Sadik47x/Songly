package com.songly.music.ui.viewmodel

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.songly.music.ai.LocalTasteEngine
import com.songly.music.ai.SmartDjMix
import com.songly.music.ai.SmartDjService
import com.songly.music.ai.TasteProfileSummary
import com.songly.music.core.database.SonglySettings
import com.songly.music.core.database.UserPreferencesRepository
import com.songly.music.core.database.dao.PlaylistDao
import com.songly.music.core.database.dao.StatsDao
import com.songly.music.core.database.dao.TrackDao
import com.songly.music.core.database.entity.ExclusionEntity
import com.songly.music.core.database.entity.PlaylistEntity
import com.songly.music.core.database.entity.PlaylistTrackCrossRef
import com.songly.music.core.database.entity.toDomain
import com.songly.music.core.database.entity.toEntity
import com.songly.music.core.model.AddonEndpoint
import com.songly.music.core.model.ArtistCollectionItem
import com.songly.music.core.model.ArtistProfile
import com.songly.music.core.model.ArtistSearchMatch
import com.songly.music.core.model.AudioQualityTier
import com.songly.music.core.model.AudioSourceType
import com.songly.music.core.model.ChartRegions
import com.songly.music.core.model.CrossmixMode
import com.songly.music.core.model.DownloadEntry
import com.songly.music.core.model.DspSettingsSnapshot
import com.songly.music.core.model.EqPreset
import com.songly.music.core.model.HomeSection
import com.songly.music.core.model.PlaybackUiState
import com.songly.music.core.model.Playlist
import com.songly.music.core.model.Track
import com.songly.music.lyrics.LyricsRepository
import com.songly.music.lyrics.LyricsState
import com.songly.music.playback.AutoCutMixConfig
import com.songly.music.playback.CrossmixTelemetry
import com.songly.music.playback.DownloadCoordinator
import com.songly.music.playback.DspController
import com.songly.music.integrations.AppUpdateUiState
import com.songly.music.integrations.AppUpdater
import com.songly.music.integrations.DeveloperTelemetry
import com.songly.music.integrations.RemoteConfigManager
import com.songly.music.integrations.ScrobbleAndPresenceManager
import com.songly.music.integrations.SonglyRemoteConfig
import com.songly.music.integrations.SpotifyImportProgress
import com.songly.music.integrations.SpotifyPlaylistImporter
import com.songly.music.playback.PlaybackCoordinator
import com.songly.music.playback.RadioTrackFilter
import com.songly.music.social.IncomingPartyInvite
import com.songly.music.social.SocialSyncCoordinator
import com.songly.music.social.SocialSyncUiState
import com.songly.music.source.api.SourceRegistry
import com.songly.music.source.extra.CustomAddonSource
import com.songly.music.source.extra.JioSaavnSource
import com.songly.music.source.extra.MonochromeSource
import com.songly.music.source.extra.NavidromeSource
import com.songly.music.source.extra.TrackMatcher
import com.songly.music.source.local.LocalMediaScanner
import com.songly.music.source.local.LocalMusicSource
import com.songly.music.ui.screens.ArtistUiState
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.net.URLDecoder
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@HiltViewModel
class PlaybackViewModel @Inject constructor(
    private val coordinator: PlaybackCoordinator,
    private val downloadCoordinator: DownloadCoordinator,
    private val lyricsRepository: LyricsRepository,
    private val dspController: DspController,
    private val prefs: UserPreferencesRepository,
    private val trackDao: TrackDao,
    private val playlistDao: PlaylistDao
) : ViewModel() {

    val uiState: StateFlow<PlaybackUiState> = coordinator.uiState
    val dspState: StateFlow<DspSettingsSnapshot> = dspController.state
    val bassLevelRms: StateFlow<Float> = dspController.bassLevelRms
    val autoCutMixConfig: StateFlow<AutoCutMixConfig> = coordinator.autoCutMixConfig
    val crossmixTelemetry: StateFlow<CrossmixTelemetry> = coordinator.crossmixTelemetry
    val downloads: StateFlow<Map<String, DownloadEntry>> = downloadCoordinator.downloadsByTrackId

    private val _lyricsState = MutableStateFlow(LyricsState())
    val lyricsState: StateFlow<LyricsState> = _lyricsState.asStateFlow()

    val playlists: StateFlow<List<Playlist>> = playlistDao.observePlaylists()
        .map { list -> list.map { it.toDomain() } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    init {
        viewModelScope.launch {
            uiState.map { it.currentTrack }
                .distinctUntilChanged { a, b -> a?.id == b?.id }
                .collect { track ->
                    if (track == null) {
                        _lyricsState.value = LyricsState()
                    } else {
                        loadLyricsForTrack(track, forceRefresh = false)
                    }
                }
        }
    }

    fun refreshLyrics() {
        val track = uiState.value.currentTrack ?: return
        viewModelScope.launch { loadLyricsForTrack(track, forceRefresh = true) }
    }

    fun loadAllLyricsSources() {
        val track = uiState.value.currentTrack ?: return
        val current = _lyricsState.value
        if (current.alternatives.size > 1) return
        viewModelScope.launch {
            val all = lyricsRepository.fetchAllSources(track)
            if (all.isNotEmpty()) {
                val merged = (listOfNotNull(current.document) + all)
                    .distinctBy { "${it.providerName}|${it.isSynced}|${it.lines.size}" }
                _lyricsState.value = _lyricsState.value.copy(alternatives = merged)
            }
        }
    }

    fun selectLyricsSource(doc: com.songly.music.core.model.LyricsDocument) {
        viewModelScope.launch {
            lyricsRepository.selectAlternative(doc)
            _lyricsState.value = _lyricsState.value.copy(
                document = doc,
                error = null
            )
        }
    }

    fun searchManualLyrics(title: String, artist: String) {
        val track = uiState.value.currentTrack ?: return
        viewModelScope.launch {
            _lyricsState.value = _lyricsState.value.copy(isSearchingManual = true)
            val hits = lyricsRepository.searchManual(track.id, title, artist)
            _lyricsState.value = _lyricsState.value.copy(
                isSearchingManual = false,
                manualSearchResults = hits
            )
        }
    }

    fun toggleLyricsRomanize() {
        val curr = _lyricsState.value
        val doc = curr.document ?: return
        val wantOn = !curr.showRomanized
        if (!wantOn) {
            _lyricsState.value = curr.copy(showRomanized = false)
            return
        }
        if (doc.lines.any { !it.romanized.isNullOrBlank() }) {
            _lyricsState.value = curr.copy(showRomanized = true)
            return
        }
        viewModelScope.launch {
            _lyricsState.value = curr.copy(isTranslating = true)
            val res = lyricsRepository.romanize(doc)
            _lyricsState.value = res.fold(
                onSuccess = { romDoc ->
                    _lyricsState.value.copy(document = romDoc, showRomanized = true, isTranslating = false)
                },
                onFailure = {
                    _lyricsState.value.copy(showRomanized = true, isTranslating = false)
                }
            )
        }
    }

    fun toggleLyricsLargeText() {
        _lyricsState.value = _lyricsState.value.copy(largeText = !_lyricsState.value.largeText)
    }

    fun translateLyrics() {
        val doc = _lyricsState.value.document ?: return
        viewModelScope.launch {
            _lyricsState.value = _lyricsState.value.copy(isTranslating = true)
            val lang = runCatching { prefs.settings.first().lyricsTranslationLanguage }
                .getOrDefault("en")
            val result = lyricsRepository.translate(doc, lang)
            _lyricsState.value = result.fold(
                onSuccess = { translated ->
                    _lyricsState.value.copy(document = translated, isTranslating = false)
                },
                onFailure = { err ->
                    _lyricsState.value.copy(isTranslating = false, error = err.message)
                }
            )
        }
    }

    fun adjustLyricsOffset(deltaMs: Long) {
        val track = uiState.value.currentTrack ?: return
        val next = (_lyricsState.value.offsetMs + deltaMs).coerceIn(-10_000L, 10_000L)
        _lyricsState.value = _lyricsState.value.copy(offsetMs = next)
        viewModelScope.launch { lyricsRepository.updateOffset(track.id, next) }
    }

    fun resetLyricsOffset() {
        val track = uiState.value.currentTrack ?: return
        _lyricsState.value = _lyricsState.value.copy(offsetMs = 0L)
        viewModelScope.launch { lyricsRepository.updateOffset(track.id, 0L) }
    }

    private suspend fun loadLyricsForTrack(track: Track, forceRefresh: Boolean) {
        _lyricsState.value = LyricsState(isLoading = true)
        var loaded = lyricsRepository.getLyrics(track, forceRefresh = forceRefresh)
        val settings = runCatching { prefs.settings.first() }.getOrNull()
        val doc = loaded.document
        if (settings?.lyricsAutoTranslate == true && doc != null && doc.lines.none { !it.translation.isNullOrBlank() }) {
            lyricsRepository.translate(doc, settings.lyricsTranslationLanguage)
                .onSuccess { translated -> loaded = loaded.copy(document = translated) }
        }
        _lyricsState.value = loaded
    }

    fun playQueue(tracks: List<Track>, startIndex: Int = 0) =
        coordinator.playQueue(tracks, startIndex)

    fun playAutoCutMix(
        tracks: List<Track>,
        sliceSeconds: Int = 45,
        startIndex: Int = 0,
        mixMode: CrossmixMode = CrossmixMode.DJ_PRO_MIX
    ) = coordinator.playAutoCutMix(tracks, sliceSeconds, startIndex, mixMode)

    fun playRadio(track: Track) = coordinator.playRadio(track)
    fun playSingle(track: Track) = coordinator.playSingle(track)
    fun playNext(track: Track) = coordinator.playNext(track)
    fun togglePlayPause() = coordinator.togglePlayPause()
    fun seekTo(positionMs: Long) = coordinator.seekTo(positionMs)
    fun skipNext() = coordinator.skipNext()
    fun skipPrevious() = coordinator.skipPrevious()
    fun selectQueueIndex(index: Int) = coordinator.selectQueueIndex(index)
    fun removeFromQueue(index: Int) = coordinator.removeFromQueue(index)
    fun moveQueueItem(fromIndex: Int, toIndex: Int) = coordinator.moveQueueItem(fromIndex, toIndex)
    fun setHighPrecisionTicker(enabled: Boolean) = coordinator.setHighPrecisionTicker(enabled)
    fun dismissMiniPlayer() = coordinator.dismissMiniPlayer()
    fun toggleShuffle() = coordinator.toggleShuffle()
    fun cycleRepeat() = coordinator.cycleRepeat()
    fun setSleepTimerMinutes(minutes: Int) = coordinator.setSleepTimerMinutes(minutes)
    fun setSleepAfterCurrentTrack(enabled: Boolean) = coordinator.setSleepAfterCurrentTrack(enabled)
    fun cancelSleepTimer() = coordinator.cancelSleepTimer()
    fun setPlayerGlowObserved(observed: Boolean) {
        dspController.setPlayerGlowObserved(observed)
    }
    fun setSlowedReverbEnabled(enabled: Boolean) = dspController.setSlowedReverbEnabled(enabled)
    fun setEightDEnabled(enabled: Boolean) = dspController.setEightDEnabled(enabled)
    fun setKaraokeModeEnabled(enabled: Boolean) = dspController.setKaraokeModeEnabled(enabled)
    fun setBeatGlowEnabled(enabled: Boolean) = dspController.setBeatGlowEnabled(enabled)

    fun downloadTrack(track: Track) = downloadCoordinator.enqueueDownload(track, isAutoDownload = false)
    fun removeDownload(trackId: String) = downloadCoordinator.removeDownload(trackId)

    fun toggleLikeCurrent() {
        val current = uiState.value.currentTrack ?: return
        coordinator.updateCurrentTrackLiked(!current.isLiked)
    }

    fun toggleLikeTrack(track: Track) {
        viewModelScope.launch {
            val updated = track.copy(isLiked = !track.isLiked)
            trackDao.upsert(updated.toEntity())
            if (uiState.value.currentTrack?.id == track.id) {
                coordinator.updateCurrentTrackLiked(updated.isLiked)
            }
        }
    }

    fun addTrackToPlaylist(playlistId: String, track: Track) {
        viewModelScope.launch {
            trackDao.upsert(track.toEntity())
            val nextPos = playlistDao.nextPosition(playlistId)
            playlistDao.addTrackToPlaylist(
                PlaylistTrackCrossRef(
                    playlistId = playlistId,
                    trackId = track.id,
                    position = nextPos
                )
            )
        }
    }
}

enum class HomeMood(val label: String, val query: String?) {
    FOR_YOU("For You", null),
    PARTY("Dance", "upbeat bollywood party dance hits"),
    ROMANCE("Romance", "old school hindi romantic love songs"),
    THROWBACK_90S("90s Retro", "90s bollywood throwback hits Kumar Sanu Alka Yagnik"),
    BRIDAL("Shaadi", "indian wedding sangeet bridal entry songs"),
    HINDI_HITS("Hindi Hits", "Arijit Singh Pritam trending hindi songs"),
    PUNJABI("Punjabi", "Diljit Dosanjh Karan Aujla punjabi hits"),
    CHILL_LOFI("Relax", "lofi chill aesthetic relax beats"),
    GLOBAL_POP("Global Pop", "The Weeknd Dua Lipa global pop hits"),
    INDIE("Indie", "Prateek Kuhad Anuv Jain indian indie")
}

data class HomeUiState(
    val isLoading: Boolean = true,
    val isChartsRefreshing: Boolean = false,
    val selectedCountryCode: String = ChartRegions.AUTO_CODE,
    val effectiveCountryCode: String = "IN",
    val selectedMood: HomeMood = HomeMood.FOR_YOU,
    val isMoodLoading: Boolean = false,
    val moodTracks: List<Track> = emptyList(),
    val heroTracks: List<Track> = emptyList(),
    val spotlightTrack: Track? = null,
    val quickPicks: List<Track> = emptyList(),
    val sections: List<HomeSection> = emptyList(),
    val recentTracks: List<Track> = emptyList(),
    val flowFeed: List<Track> = emptyList(),
    val error: String? = null
)

@HiltViewModel
class HomeViewModel @Inject constructor(
    private val sourceRegistry: SourceRegistry,
    private val statsDao: StatsDao,
    private val trackDao: TrackDao,
    private val prefs: UserPreferencesRepository,
    @ApplicationContext private val appContext: Context
) : ViewModel() {

    private val rotationPrefs = appContext.getSharedPreferences("songly_home_rotation", Context.MODE_PRIVATE)
    private val launchSeed = kotlin.random.Random.nextInt(1, 100_000)

    private val _homeSections = MutableStateFlow<List<HomeSection>>(emptyList())
    private val _selectedMood = MutableStateFlow(HomeMood.FOR_YOU)
    private val _isMoodLoading = MutableStateFlow(false)
    private val _moodTracks = MutableStateFlow<List<Track>>(emptyList())
    private val _isLoading = MutableStateFlow(true)
    private val _isChartsRefreshing = MutableStateFlow(false)
    private val _error = MutableStateFlow<String?>(null)
    private val moodCache = mutableMapOf<HomeMood, List<Track>>()
    @Volatile
    private var top50HeroCache: List<Track> = emptyList()
    @Volatile
    private var latestBaseSections: List<HomeSection> = emptyList()
    @Volatile
    private var latestCuratedSections: List<HomeSection> = emptyList()
    @Volatile
    private var latestLocalSections: List<HomeSection> = emptyList()
    @Volatile
    private var latestPersonalizedIsHistoryDriven: Boolean = false
    @Volatile
    private var currentCountryCode: String = "IN"
    private var refreshSeed = 0
    private var lastRefreshAtMs = 0L

    private val countryPrefFlow = prefs.settings
        .map { it.preferredChartCountry }
        .distinctUntilChanged()

    private val onRepeatFlow = statsDao.observeOnRepeatSince(
        sinceMs = System.currentTimeMillis() - 30L * 24L * 3600_000L,
        limit = 20
    )

    val uiState: StateFlow<HomeUiState> = combine(
        _isLoading,
        _homeSections,
        statsDao.observeRecentlyPlayed(12),
        trackDao.observeAllRecent(30),
        _error,
        _selectedMood,
        _isMoodLoading,
        _moodTracks,
        countryPrefFlow,
        _isChartsRefreshing,
        onRepeatFlow
    ) { values ->
        val loading = values[0] as Boolean
        @Suppress("UNCHECKED_CAST")
        val onlineSections = values[1] as List<HomeSection>
        @Suppress("UNCHECKED_CAST")
        val recent = (values[2] as List<com.songly.music.core.database.entity.TrackEntity>).map { it.toDomain() }
        @Suppress("UNCHECKED_CAST")
        val saved = (values[3] as List<com.songly.music.core.database.entity.TrackEntity>).map { it.toDomain() }
        val error = values[4] as String?
        val mood = values[5] as HomeMood
        val moodLoading = values[6] as Boolean
        @Suppress("UNCHECKED_CAST")
        val moodTracks = values[7] as List<Track>
        val savedCountry = values[8] as String
        val chartsRefreshing = values[9] as Boolean
        @Suppress("UNCHECKED_CAST")
        val onRepeatTracks = (values[10] as List<com.songly.music.core.database.entity.TrackEntity>)
            .map { RadioTrackFilter.cleanTrackMetadata(it.toDomain()) }
            .distinctBy { it.normalizedKey }
        val effectiveCountry = ChartRegions.resolveEffectiveCode(
            savedCountry,
            java.util.Locale.getDefault().country
        )

        val rawCleaned = onlineSections.map { sec ->
            sec.copy(tracks = sec.tracks.map(RadioTrackFilter::cleanTrackMetadata))
        }
        val cleanedSections = if (onRepeatTracks.size >= 3) {
            val onRepeatSection = HomeSection(
                id = "local_on_repeat",
                title = "On Repeat",
                subtitle = "Your top songs from the last 30 days",
                tracks = onRepeatTracks
            )
            val featuredIdx = rawCleaned.indexOfFirst { it.id == "curated_featured_for_you" }
            if (featuredIdx >= 0) {
                rawCleaned.toMutableList().apply { add(featuredIdx + 1, onRepeatSection) }
            } else {
                rawCleaned + onRepeatSection
            }
        } else {
            rawCleaned
        }
        val allTracks = (recent + cleanedSections.flatMap { it.tracks } + saved)
            .distinctBy { it.normalizedKey }

        val quickPicks = buildList {
            // Mix trending tracks first, then mixes and recent songs for fast diverse discovery.
            cleanedSections.forEach { sec ->
                addAll(sec.tracks.take(6))
            }
            addAll(recent.take(4))
        }.distinctBy { it.normalizedKey }.take(15)

        val trendingSection = cleanedSections.firstOrNull {
            it.title.contains("Trending", true)
        }
        val cachedHero50 = top50HeroCache.map(RadioTrackFilter::cleanTrackMetadata)

        val heroTracks = buildList {
            if (mood != HomeMood.FOR_YOU) {
                addAll(moodTracks.filter { !it.artworkUrl.isNullOrBlank() })
            }
            addAll(cachedHero50.filter { !it.artworkUrl.isNullOrBlank() })
            addAll(trendingSection?.tracks.orEmpty().filter { !it.artworkUrl.isNullOrBlank() })
            addAll(cleanedSections.flatMap { it.tracks }.filter { !it.artworkUrl.isNullOrBlank() })
            addAll(quickPicks.filter { !it.artworkUrl.isNullOrBlank() })
            addAll(allTracks.filter { !it.artworkUrl.isNullOrBlank() })
        }.distinctBy { it.normalizedKey }.take(10)

        val spotlight = heroTracks.firstOrNull() ?: allTracks.firstOrNull()

        HomeUiState(
            isLoading = loading,
            isChartsRefreshing = chartsRefreshing,
            selectedCountryCode = savedCountry,
            effectiveCountryCode = effectiveCountry,
            selectedMood = mood,
            isMoodLoading = moodLoading,
            moodTracks = moodTracks,
            heroTracks = heroTracks,
            spotlightTrack = spotlight,
            quickPicks = quickPicks,
            sections = cleanedSections,
            recentTracks = recent,
            flowFeed = allTracks,
            error = error
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HomeUiState())

    init {
        viewModelScope.launch {
            countryPrefFlow.collectLatest { savedCountry ->
                val effective = ChartRegions.resolveEffectiveCode(
                    savedCountry,
                    java.util.Locale.getDefault().country
                )
                val firstBoot = lastRefreshAtMs == 0L
                val changedCountry = !firstBoot && effective != currentCountryCode
                currentCountryCode = effective
                if (firstBoot) {
                    refresh()
                } else if (changedCountry) {
                    refreshChartsForRegion(effective)
                }
            }
        }
        // Refresh personalized "Featured For You" seamlessly once listening history evolves from empty -> populated
        viewModelScope.launch {
            statsDao.observeRecentlyPlayed(1)
                .map { it.firstOrNull()?.id }
                .distinctUntilChanged()
                .collectLatest { latestId ->
                    if (latestId != null && !latestPersonalizedIsHistoryDriven && lastRefreshAtMs > 0L) {
                        refreshPersonalizedForYouOnly()
                    }
                }
        }
    }

    fun selectChartCountry(code: String) {
        viewModelScope.launch {
            prefs.setPreferredChartCountry(code)
        }
    }

    fun refreshIfStale() {
        if (System.currentTimeMillis() - lastRefreshAtMs > 30 * 60_000L && !_isLoading.value) {
            refresh()
        }
    }

    private fun refreshChartsForRegion(effectiveCountry: String) {
        viewModelScope.launch {
            _isChartsRefreshing.value = true
            val baseSections = fetchRegionalChartAndDiscoverySections(effectiveCountry)
            if (baseSections.isNotEmpty()) {
                latestBaseSections = baseSections
                _homeSections.value = orderHomeSections(
                    base = latestBaseSections,
                    curated = latestCuratedSections,
                    local = latestLocalSections,
                    effectiveCountry = effectiveCountry
                )
            }
            _isChartsRefreshing.value = false
        }
    }

    private fun refreshPersonalizedForYouOnly() {
        viewModelScope.launch {
            val personalized = fetchPersonalizedForYouSection(currentCountryCode) ?: return@launch
            val updatedCurated = listOf(personalized) +
                latestCuratedSections.filterNot { it.id == "curated_featured_for_you" }
            latestCuratedSections = updatedCurated
            _homeSections.value = orderHomeSections(
                base = latestBaseSections,
                curated = latestCuratedSections,
                local = latestLocalSections,
                effectiveCountry = currentCountryCode
            )
        }
    }

    fun refresh() {
        refreshSeed += 1
        moodCache.clear()
        lastRefreshAtMs = System.currentTimeMillis()
        val cal = java.util.Calendar.getInstance()
        val activeSeed = refreshSeed +
            launchSeed +
            cal.get(java.util.Calendar.DAY_OF_YEAR) +
            (cal.get(java.util.Calendar.HOUR_OF_DAY) / 3)

        viewModelScope.launch {
            val savedCountry = runCatching { prefs.settings.first().preferredChartCountry }
                .getOrDefault(ChartRegions.AUTO_CODE)
            val effectiveCountry = ChartRegions.resolveEffectiveCode(
                savedCountry,
                java.util.Locale.getDefault().country
            )
            currentCountryCode = effectiveCountry
            _isLoading.value = true
            _error.value = null

            val curatedSpecs = HomeCatalogCurator.buildHomeCategories(cal, activeSeed)
                .filterNot { it.id == "curated_featured_for_you" }

            val forYouDeferred = async { fetchPersonalizedForYouSection(effectiveCountry) }
            val dailyMixesDeferred = async { fetchDailyMixSections(effectiveCountry, activeSeed) }
            val curatedDeferreds = curatedSpecs.map { spec ->
                async { fetchCuratedSection(spec, activeSeed) }
            }
            val localDeferred = async {
                sourceRegistry.getSource(AudioSourceType.LOCAL)?.getHomeSections()
            }
            val regionalDeferred = async {
                fetchRegionalChartAndDiscoverySections(effectiveCountry)
            }

            val baseSections = regionalDeferred.await()
            val localSections = localDeferred.await()?.getOrNull().orEmpty()
            latestBaseSections = baseSections
            latestLocalSections = localSections

            if (baseSections.isNotEmpty() || localSections.isNotEmpty()) {
                _homeSections.value = orderHomeSections(
                    base = baseSections,
                    curated = emptyList(),
                    local = localSections,
                    effectiveCountry = effectiveCountry
                )
                _isLoading.value = false
            }

            val forYouSection = forYouDeferred.await()
            val dailyMixes = dailyMixesDeferred.await()
            val curatedSections = buildList {
                forYouSection?.let(::add)
                addAll(dailyMixes)
                addAll(curatedDeferreds.mapNotNull { it.await() })
            }
            latestCuratedSections = curatedSections
            val combined = orderHomeSections(
                base = baseSections,
                curated = curatedSections,
                local = localSections,
                effectiveCountry = effectiveCountry
            )

            _homeSections.value = combined
            if (combined.isEmpty()) {
                _error.value = "Couldn't load music feeds right now"
            }
            _isLoading.value = false
        }
    }

    private suspend fun fetchRegionalChartAndDiscoverySections(effectiveCountry: String): List<HomeSection> {
        return kotlinx.coroutines.coroutineScope {
            val ytDeferred = async {
                sourceRegistry.getSource(AudioSourceType.YOUTUBE_MUSIC)
                    ?.getHomeSections(effectiveCountry)
                    ?.getOrNull()
                    .orEmpty()
            }
            val saavnDeferred = if (effectiveCountry == "IN") {
                async {
                    sourceRegistry.getSource(AudioSourceType.JIOSAAVN)
                        ?.getHomeSections()
                        ?.getOrNull()
                        .orEmpty()
                }
            } else null

            val ytSections = ytDeferred.await()
            val saavnSections = saavnDeferred?.await().orEmpty()

            if (effectiveCountry == "IN" && saavnSections.isNotEmpty()) {
                // Combine Apple Music India Top 50 with JioSaavn's clean mainstream India Superhits Trending 20
                val saavnTrending = buildIndianSuperhitTrending20(saavnSections)
                buildList {
                    addAll(ytSections.filter { it.id.startsWith("apple_top50_") })
                    saavnTrending?.let(::add)
                    addAll(ytSections.filterNot { it.id.startsWith("apple_top50_") })
                }
            } else if (effectiveCountry == "BD") {
                // Supplement BD chart shelves with genuine Bangladeshi & Bengali trending hits
                val bdHitsDeferred = sourceRegistry.getSource(AudioSourceType.YOUTUBE_MUSIC)
                    ?.searchTracks("bangla trending new songs 2025 2026 bengali hits", limit = 20)
                    ?.getOrNull()
                    .orEmpty()
                buildList {
                    addAll(ytSections)
                    if (bdHitsDeferred.isNotEmpty() && ytSections.none { it.title.contains("Trending", true) }) {
                        add(
                            HomeSection(
                                id = "bd_trending_20",
                                title = "Trending 20 (Bangladesh)",
                                subtitle = "Popular picks • 🇧🇩 Bangladesh",
                                tracks = bdHitsDeferred.take(20)
                            )
                        )
                    }
                }
            } else if (ytSections.isNotEmpty()) {
                ytSections
            } else {
                sourceRegistry.getSource(AudioSourceType.JIOSAAVN)?.getHomeSections()?.getOrNull().orEmpty()
            }
        }
    }

    private fun buildIndianSuperhitTrending20(saavnSections: List<HomeSection>): HomeSection? {
        val superhits = saavnSections.firstOrNull {
            it.title.contains("India Superhits", true)
        } ?: saavnSections.firstOrNull { it.id.startsWith("saavn_chart_") }
        ?: saavnSections.firstOrNull { it.id == "saavn_trending" }
        ?: return null
        return HomeSection(
            id = "chart_trending_in",
            title = "Trending 20 (India)",
            subtitle = "Fresh Superhits • \uD83C\uDDEE\uD83C\uDDF3 India",
            tracks = superhits.tracks.take(20)
        )
    }

    private fun orderHomeSections(
        base: List<HomeSection>,
        curated: List<HomeSection>,
        local: List<HomeSection>,
        effectiveCountry: String
    ): List<HomeSection> {
        val regionMeta = ChartRegions.find(effectiveCountry)
        val primaryTop50 = base.firstOrNull { it.id.startsWith("apple_top50_") }
            ?: base.firstOrNull { it.title.contains("Top 50", true) || it.title.contains("Daily Top", true) }
            ?: base.firstOrNull { it.title.contains("Trending", true) }

        top50HeroCache = primaryTop50?.tracks.orEmpty().take(10)

        val singleTrending = base.firstOrNull {
            it.id != primaryTop50?.id && it.title.contains("Trending", true)
        } ?: primaryTop50?.let { src ->
            if (src.tracks.size > 10) {
                HomeSection(
                    id = "chart_trending_fallback_$effectiveCountry",
                    title = "Trending 20 (${regionMeta.displayName})",
                    subtitle = "Top rising • ${regionMeta.flagEmoji} ${regionMeta.displayName}",
                    tracks = src.tracks.take(20)
                )
            } else null
        }

        val top50Tail = primaryTop50?.let { src ->
            if (src.tracks.size > 10) {
                HomeSection(
                    id = "yt_chart_tail_top50",
                    title = "Top 50 • #11–50",
                    subtitle = "${regionMeta.flagEmoji} ${regionMeta.displayName} Charts continued",
                    tracks = src.tracks.drop(10)
                )
            } else null
        }

        val curatedTitles = curated.map { it.title.trim().lowercase() }.toSet()
        val remainingBase = base.filterNot { sec ->
            sec.id == primaryTop50?.id ||
                sec.id == singleTrending?.id ||
                sec.title.contains("Trending", true) ||
                sec.title.contains("Top 50", true) ||
                sec.title.contains("Daily Top", true) ||
                sec.title.contains("Top 100", true) ||
                sec.title.trim().lowercase() in curatedTitles
        }
        return buildList {
            // Single Trending 20 beneath Top 50 Hero, then Top 11-50, then Personalized For You & remaining shelves
            singleTrending?.let(::add)
            top50Tail?.let(::add)
            addAll(curated)
            addAll(remainingBase)
            addAll(local)
        }.distinctBy { it.title.trim().lowercase() }
    }

    private suspend fun fetchPersonalizedForYouSection(effectiveCountry: String): HomeSection? {
        val excludedKeys = runCatching { statsDao.observeExcludedKeys().first().toSet() }.getOrDefault(emptySet())
        val topPlayed = runCatching {
            statsDao.observeTopPlayedTracks(60).first().map { it.toDomain() }
        }.getOrDefault(emptyList())
        val liked = runCatching {
            trackDao.observeLiked().first().take(60).map { it.toDomain() }
        }.getOrDefault(emptyList())
        val recent = runCatching {
            statsDao.observeRecentlyPlayed(60).first().map { it.toDomain() }
        }.getOrDefault(emptyList())
        val onRepeat30d = runCatching {
            statsDao.observeOnRepeatSince(System.currentTimeMillis() - 30L * 24L * 3600_000L, 40)
                .first()
                .map { it.toDomain() }
        }.getOrDefault(emptyList())
        val statTrackIds = runCatching {
            statsDao.observeAllStats().first().map { it.trackId }.toSet()
        }.getOrDefault(emptySet())

        val heardPool = (topPlayed + liked + recent + onRepeat30d)
            .map(RadioTrackFilter::cleanTrackMetadata)
        val alreadyHeardKeys = heardPool.map { it.normalizedKey }.toSet() + excludedKeys
        val alreadyHeardIds = heardPool.map { it.id }.toSet() + statTrackIds

        val previousRing = rotationPrefs.getString("featured_ring_csv", "")
            .orEmpty()
            .split('\n')
            .filter { it.isNotBlank() }
        val previousRingSet = previousRing.toSet()

        val seedRng = kotlin.random.Random(launchSeed + refreshSeed * 997)
        val rawSeeds = heardPool
            .filter { it.title.isNotBlank() && it.normalizedKey !in excludedKeys }
            .distinctBy { it.normalizedKey }

        fun isFreshUnheard(track: Track): Boolean {
            return track.normalizedKey !in alreadyHeardKeys && track.id !in alreadyHeardIds
        }

        if (rawSeeds.isNotEmpty()) {
            latestPersonalizedIsHistoryDriven = true
            val distinctArtistSeeds = rawSeeds
                .distinctBy { TrackMatcher.normalizeArtist(it.artist) }
                .ifEmpty { rawSeeds }
                .shuffled(seedRng)

            val seed1 = distinctArtistSeeds.firstOrNull() ?: rawSeeds.first()
            val seed2 = distinctArtistSeeds.getOrNull(1)
            val seedArtists = distinctArtistSeeds
                .map { TrackMatcher.normalizeArtist(it.artist) }
                .filter { it.isNotBlank() && !it.equals("unknown artist", true) }
                .distinct()
                .take(3)

            val yt = sourceRegistry.getSource(AudioSourceType.YOUTUBE_MUSIC)
            val saavn = sourceRegistry.getSource(AudioSourceType.JIOSAAVN)
            val recommendations = kotlinx.coroutines.coroutineScope {
                val radio1 = async { yt?.getRadioNext(seed1, limit = 24)?.getOrNull().orEmpty() }
                val radio2 = seed2?.let { s -> async { yt?.getRadioNext(s, limit = 20)?.getOrNull().orEmpty() } }
                val similarQuery1 = seedArtists.firstOrNull()?.let { artist ->
                    val suffixes = listOf("similar songs mix", "best new tracks", "related artists hits")
                    val suffix = suffixes[kotlin.math.abs(launchSeed + refreshSeed) % suffixes.size]
                    async { yt?.searchTracks("$artist $suffix", limit = 22)?.getOrNull().orEmpty() }
                }
                val similarQuery2 = seedArtists.getOrNull(1)?.let { artist ->
                    async { yt?.searchTracks("$artist hit songs mix", limit = 18)?.getOrNull().orEmpty() }
                }

                val ytCombined = buildList {
                    addAll(radio1.await())
                    radio2?.await()?.let(::addAll)
                    similarQuery1?.await()?.let(::addAll)
                    similarQuery2?.await()?.let(::addAll)
                }
                    .map(RadioTrackFilter::cleanTrackMetadata)
                    .filter(::isFreshUnheard)
                    .distinctBy { it.normalizedKey }

                val supplemented = if (ytCombined.size < 12 && seedArtists.isNotEmpty()) {
                    val saavnExtra = saavn?.searchTracks("${seedArtists.first()} similar hits", limit = 18)
                        ?.getOrNull()
                        .orEmpty()
                        .map(RadioTrackFilter::cleanTrackMetadata)
                        .filter(::isFreshUnheard)
                    (ytCombined + saavnExtra).distinctBy { it.normalizedKey }
                } else {
                    ytCombined
                }

                val unseenSinceLastClose = supplemented.filterNot { it.normalizedKey in previousRingSet }.shuffled(seedRng)
                val seenBeforeFallback = supplemented.filter { it.normalizedKey in previousRingSet }.shuffled(seedRng)
                (unseenSinceLastClose + seenBeforeFallback).take(18)
            }

            if (recommendations.isNotEmpty()) {
                val updatedRing = (previousRing + recommendations.map { it.normalizedKey })
                    .distinct()
                    .takeLast(54)
                rotationPrefs.edit().putString("featured_ring_csv", updatedRing.joinToString("\n")).apply()
                val artistLabel = seedArtists.take(2).joinToString(" & ").ifBlank { seed1.title }
                return HomeSection(
                    id = "curated_featured_for_you",
                    title = "Featured For You",
                    subtitle = "Brand new picks beyond $artistLabel (zero repeats)",
                    tracks = recommendations
                )
            }
        }

        latestPersonalizedIsHistoryDriven = false
        val regionalVariants = when (effectiveCountry) {
            "BD" -> listOf(
                "bangla latest new hit songs tahsan habib wahid",
                "bengali modern romantic hits minar artcell",
                "dhallywood trending bangla songs mix"
            )
            "US", "GB", "CA", "AU" -> listOf(
                "fresh global pop chill hits the weeknd billie eilish",
                "indie pop late night drive hits 2026",
                "top new english acoustic pop gems"
            )
            "JP" -> listOf("jpop fresh hits yoasobi kenshi yonezu", "city pop anime hits mix")
            "KR" -> listOf("kpop fresh hits newjeans iu", "korean rnb chill hits mix")
            else -> listOf(
                "fresh hindi romantic hits arijit pritam new",
                "new punjabi chill drive hits ap dhillon karan aujla",
                "fresh bollywood indie acoustic gems"
            )
        }
        val chosenIntroQuery = regionalVariants[kotlin.math.abs(launchSeed + refreshSeed) % regionalVariants.size]
        val ytRaw = sourceRegistry.getSource(AudioSourceType.YOUTUBE_MUSIC)
            ?.searchTracks(chosenIntroQuery, limit = 28)
            ?.getOrNull()
            .orEmpty()
        val saavnRaw = if (ytRaw.size < 10) {
            sourceRegistry.getSource(AudioSourceType.JIOSAAVN)
                ?.searchTracks(chosenIntroQuery, limit = 20)
                ?.getOrNull()
                .orEmpty()
        } else {
            emptyList()
        }
        val discoveryPool = (ytRaw + saavnRaw)
            .map(RadioTrackFilter::cleanTrackMetadata)
            .filter(::isFreshUnheard)
            .distinctBy { it.normalizedKey }

        val unseenDiscovery = discoveryPool.filterNot { it.normalizedKey in previousRingSet }.shuffled(seedRng)
        val fallbackDiscovery = discoveryPool.filter { it.normalizedKey in previousRingSet }.shuffled(seedRng)
        val finalDiscovery = (unseenDiscovery + fallbackDiscovery).take(18)

        if (finalDiscovery.isNotEmpty()) {
            val updatedRing = (previousRing + finalDiscovery.map { it.normalizedKey })
                .distinct()
                .takeLast(54)
            rotationPrefs.edit().putString("featured_ring_csv", updatedRing.joinToString("\n")).apply()
        }

        return if (finalDiscovery.isEmpty()) {
            null
        } else {
            HomeSection(
                id = "curated_featured_for_you",
                title = "Featured For You",
                subtitle = "Fresh unplayed discovery • Rotates every launch",
                tracks = finalDiscovery
            )
        }
    }

    private suspend fun fetchDailyMixSections(effectiveCountry: String, seed: Int): List<HomeSection> {
        val topPlayed = runCatching {
            statsDao.observeTopPlayedTracks(25).first().map { it.toDomain() }
        }.getOrDefault(emptyList())
        val liked = runCatching {
            trackDao.observeLiked().first().take(20).map { it.toDomain() }
        }.getOrDefault(emptyList())
        val recent = runCatching {
            statsDao.observeRecentlyPlayed(20).first().map { it.toDomain() }
        }.getOrDefault(emptyList())

        val combinedSeeds = (topPlayed + liked + recent)
            .map(RadioTrackFilter::cleanTrackMetadata)
            .filter { it.title.isNotBlank() && it.artist.isNotBlank() && !it.artist.equals("Unknown Artist", true) }
            .distinctBy { it.normalizedKey }

        val artistClusters = combinedSeeds
            .groupBy { TrackMatcher.normalizeArtist(it.artist) }
            .entries
            .sortedByDescending { it.value.size }
            .take(6)

        val fallbackQueries = when (effectiveCountry) {
            "BD" -> listOf(
                Triple("Daily Mix 1", "Bangla Acoustic & Modern Mix", "bangla modern acoustic tahsan minar mix"),
                Triple("Daily Mix 2", "Bollywood & Romantic Essentials", "arijit singh pritam romantic hindi hits"),
                Triple("Daily Mix 3", "Late Night Indie & Global Chill", "chill pop lofi night drive hits")
            )
            "US", "GB", "CA", "AU" -> listOf(
                Triple("Daily Mix 1", "Pop & R&B Rotation", "the weeknd sza dua lipa mix"),
                Triple("Daily Mix 2", "Indie & Late Night Drive", "indie pop arctic monkeys tame impala mix"),
                Triple("Daily Mix 3", "Feel-Good Workout & Hits", "upbeat pop hiphop workout hits")
            )
            else -> listOf(
                Triple("Daily Mix 1", "Hindi Romantic & Melodies", "arijit singh atif aslam pritam best mix"),
                Triple("Daily Mix 2", "Punjabi & Desi Vibe Mix", "diljit dosanjh ap dhillon karan aujla mix"),
                Triple("Daily Mix 3", "90s & Evergreen Bollywood", "kk sonu nigam shreya ghoshal classics mix")
            )
        }

        val yt = sourceRegistry.getSource(AudioSourceType.YOUTUBE_MUSIC) ?: return emptyList()
        val saavn = sourceRegistry.getSource(AudioSourceType.JIOSAAVN)
        val mixRng = kotlin.random.Random(seed * 31 + 7)
        val usedKeys = java.util.Collections.synchronizedSet(HashSet<String>())

        return kotlinx.coroutines.coroutineScope {
            (0 until 3).map { idx ->
                async {
                    val primaryCluster = artistClusters.getOrNull(idx)
                    val partnerCluster = artistClusters.getOrNull((idx + 3) % artistClusters.size.coerceAtLeast(1))
                    if (primaryCluster != null) {
                        val seedTrack = primaryCluster.value.first()
                        val displayArtist = seedTrack.artist.split(",").first().trim()
                        val partnerArtist = partnerCluster?.value?.firstOrNull()?.artist?.split(",")?.firstOrNull()?.trim()
                        val labelList = listOfNotNull(displayArtist, partnerArtist?.takeIf { !it.equals(displayArtist, true) })
                        val subtitle = "Made with ${labelList.joinToString(", ")} & more"

                        val radioTracks = yt.getRadioNext(seedTrack, limit = 14).getOrNull().orEmpty()
                        val searchQuery = "${labelList.joinToString(" ")} songs mix"
                        val searchedTracks = yt.searchTracks(searchQuery, limit = 14).getOrNull().orEmpty()
                        val pool = (primaryCluster.value.take(3) + radioTracks + searchedTracks)
                            .map(RadioTrackFilter::cleanTrackMetadata)
                            .distinctBy { it.normalizedKey }
                            .filter { usedKeys.add(it.normalizedKey) }
                            .shuffled(mixRng)
                            .take(15)

                        if (pool.size >= 4) {
                            HomeSection(
                                id = "daily_mix_${idx + 1}",
                                title = "Daily Mix ${idx + 1}",
                                subtitle = subtitle,
                                tracks = pool
                            )
                        } else null
                    } else {
                        val (title, sub, query) = fallbackQueries[idx]
                        val ytTracks = yt.searchTracks(query, limit = 18).getOrNull().orEmpty()
                        val saavnTracks = if (ytTracks.size < 6) {
                            saavn?.searchTracks(query, limit = 14)?.getOrNull().orEmpty()
                        } else {
                            emptyList()
                        }
                        val pool = (ytTracks + saavnTracks)
                            .map(RadioTrackFilter::cleanTrackMetadata)
                            .distinctBy { it.normalizedKey }
                            .filter { usedKeys.add(it.normalizedKey) }
                            .shuffled(mixRng)
                            .take(15)
                        if (pool.size >= 4) {
                            HomeSection(
                                id = "daily_mix_${idx + 1}",
                                title = title,
                                subtitle = sub,
                                tracks = pool
                            )
                        } else null
                    }
                }
            }.mapNotNull { it.await() }
        }
    }

    private suspend fun fetchCuratedSection(spec: CuratedCategorySpec, seed: Int): HomeSection? {
        val ytTracks = sourceRegistry.getSource(AudioSourceType.YOUTUBE_MUSIC)
            ?.searchTracks(spec.query, limit = 22)
            ?.getOrNull()
            .orEmpty()
        val rawTracks = if (ytTracks.size >= 4) {
            ytTracks
        } else {
            val saavn = sourceRegistry.getSource(AudioSourceType.JIOSAAVN)
                ?.searchTracks(spec.query, limit = 20)
                ?.getOrNull()
                .orEmpty()
            (ytTracks + saavn).distinctBy { it.normalizedKey }
        }
        val varied = if (rawTracks.size > 5) {
            val lead = rawTracks.first()
            val tail = rawTracks.drop(1).shuffled(kotlin.random.Random(seed + spec.id.hashCode()))
            (listOf(lead) + tail).take(15)
        } else {
            rawTracks
        }
        return if (varied.isEmpty()) {
            null
        } else {
            HomeSection(
                id = spec.id,
                title = spec.title,
                subtitle = spec.eyebrow,
                tracks = varied
            )
        }
    }

    fun selectMood(mood: HomeMood) {
        _selectedMood.value = mood
        if (mood == HomeMood.FOR_YOU) {
            _moodTracks.value = emptyList()
            _isMoodLoading.value = false
            return
        }
        moodCache[mood]?.let { cached ->
            _moodTracks.value = cached
            _isMoodLoading.value = false
            return
        }
        val query = mood.query ?: return
        viewModelScope.launch {
            _isMoodLoading.value = true
            val ytTracks = sourceRegistry.getSource(AudioSourceType.YOUTUBE_MUSIC)
                ?.searchTracks(query, limit = 18)
                ?.getOrNull()
                .orEmpty()
            val saavnTracks = if (ytTracks.size < 6) {
                sourceRegistry.getSource(AudioSourceType.JIOSAAVN)
                    ?.searchTracks(query, limit = 12)
                    ?.getOrNull()
                    .orEmpty()
            } else {
                emptyList()
            }
            val merged = (ytTracks + saavnTracks)
                .map(RadioTrackFilter::cleanTrackMetadata)
                .distinctBy { it.normalizedKey }

            if (merged.isNotEmpty()) {
                moodCache[mood] = merged
            }
            if (_selectedMood.value == mood) {
                _moodTracks.value = merged
                _isMoodLoading.value = false
            }
        }
    }

    suspend fun expandFlowRadio(seed: Track): List<Track> {
        val source = sourceRegistry.getSource(seed.sourceType)
            ?: sourceRegistry.getSource(AudioSourceType.YOUTUBE_MUSIC)
            ?: return emptyList()
        return source.getRadioNext(seed, limit = 15).getOrDefault(emptyList())
    }
}

enum class SearchFilter(val label: String) {
    ALL("All Planets"),
    YOUTUBE("Jupiter"),
    LOCAL("Earth"),
    JIOSAAVN("Mars"),
    CLOUD("Outer Rings")
}

data class SearchUiState(
    val query: String = "",
    val filter: SearchFilter = SearchFilter.ALL,
    val isSearching: Boolean = false,
    val suggestions: List<String> = emptyList(),
    val directSuggestionTracks: List<Track> = emptyList(),
    val didYouMeanQuery: String? = null,
    val recentQueries: List<String> = emptyList(),
    val artists: List<ArtistSearchMatch> = emptyList(),
    val results: List<Track> = emptyList(),
    val error: String? = null
)

@OptIn(FlowPreview::class)
@HiltViewModel
class SearchViewModel @Inject constructor(
    private val sourceRegistry: SourceRegistry
) : ViewModel() {

    private data class CachedSearchEntry(
        val tracks: List<Track>,
        val artists: List<ArtistSearchMatch>,
        val didYouMeanQuery: String?
    )

    private val _query = MutableStateFlow("")
    private val _filter = MutableStateFlow(SearchFilter.ALL)
    private val _isSearching = MutableStateFlow(false)
    private val _suggestions = MutableStateFlow<List<String>>(emptyList())
    private val _directTracks = MutableStateFlow<List<Track>>(emptyList())
    private val _didYouMean = MutableStateFlow<String?>(null)
    private val _recentQueries = MutableStateFlow<List<String>>(emptyList())
    private val _artists = MutableStateFlow<List<ArtistSearchMatch>>(emptyList())
    private val _results = MutableStateFlow<List<Track>>(emptyList())
    private val _error = MutableStateFlow<String?>(null)
    private val _manualTrigger = MutableSharedFlow<Pair<String, SearchFilter>>(extraBufferCapacity = 2)
    private val searchCache = LinkedHashMap<String, CachedSearchEntry>()

    private val liveSuggestionMeta = combine(_suggestions, _directTracks, _didYouMean, _recentQueries) { sugs, direct, dym, recent ->
        QuadSuggestionState(sugs, direct, dym, recent)
    }

    val uiState: StateFlow<SearchUiState> = combine(
        combine(_query, _filter, liveSuggestionMeta) { q, filter, meta -> Triple(q, filter, meta) },
        _isSearching,
        combine(_artists, _results) { artists, tracks -> artists to tracks },
        _error
    ) { (q, filter, meta), loading, (artists, tracks), err ->
        SearchUiState(
            query = q,
            filter = filter,
            isSearching = loading,
            suggestions = meta.suggestions,
            directSuggestionTracks = meta.directTracks,
            didYouMeanQuery = meta.didYouMean,
            recentQueries = meta.recentQueries,
            artists = artists,
            results = tracks,
            error = err
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SearchUiState())

    init {
        viewModelScope.launch {
            _query.debounce(80L)
                .map { it.trim() }
                .distinctUntilChanged()
                .collectLatest { q ->
                    if (q.length < 2) {
                        _suggestions.value = emptyList()
                        _directTracks.value = emptyList()
                    } else {
                        val bundle = kotlinx.coroutines.withTimeoutOrNull(1_800L) {
                            sourceRegistry.getSource(AudioSourceType.YOUTUBE_MUSIC)
                                ?.getSearchSuggestionBundle(q)
                        }
                        if (_query.value.trim() == q && bundle != null) {
                            _suggestions.value = bundle.queries
                            _directTracks.value = bundle.directTracks.map(RadioTrackFilter::cleanTrackMetadata)
                        }
                    }
                }
        }
        viewModelScope.launch {
            merge(
                combine(_query.debounce(135L), _filter) { q, f -> q.trim() to f },
                _manualTrigger
            )
                .distinctUntilChanged()
                .collectLatest { (q, f) -> executeSearch(q, f) }
        }
    }

    fun onQueryChanged(value: String) {
        _query.value = value
    }

    fun onSubmitQuery(value: String = _query.value) {
        val cleaned = value.trim()
        if (cleaned.isBlank()) return
        _query.value = cleaned
        recordHistory(cleaned)
        _manualTrigger.tryEmit(cleaned to _filter.value)
    }

    fun recordCurrentQuery() {
        val cleaned = _query.value.trim()
        if (cleaned.length >= 2) recordHistory(cleaned)
    }

    fun clearHistory() {
        _recentQueries.value = emptyList()
    }

    private fun recordHistory(query: String) {
        _recentQueries.value = (listOf(query) + _recentQueries.value.filterNot { it.equals(query, true) }).take(8)
    }

    fun onFilterSelected(filter: SearchFilter) {
        _filter.value = filter
    }

    private suspend fun executeSearch(query: String, filter: SearchFilter) {
        if (query.isBlank()) {
            _artists.value = emptyList()
            _results.value = emptyList()
            _suggestions.value = emptyList()
            _directTracks.value = emptyList()
            _didYouMean.value = null
            _error.value = null
            _isSearching.value = false
            return
        }
        val cacheKey = "${filter.name}|${query.trim().lowercase()}"
        synchronized(searchCache) { searchCache[cacheKey] }?.let { cached ->
            _artists.value = cached.artists
            _results.value = cached.tracks
            _didYouMean.value = cached.didYouMeanQuery
            _error.value = null
            _isSearching.value = false
            return
        }

        _isSearching.value = true
        _error.value = null
        _didYouMean.value = null

        val primaryTargets: List<AudioSourceType> = when (filter) {
            SearchFilter.ALL -> listOf(
                AudioSourceType.YOUTUBE_MUSIC,
                AudioSourceType.JIOSAAVN,
                AudioSourceType.LOCAL,
                AudioSourceType.NAVIDROME,
                AudioSourceType.PLUGIN
            )
            SearchFilter.YOUTUBE -> listOf(AudioSourceType.YOUTUBE_MUSIC)
            SearchFilter.JIOSAAVN -> listOf(AudioSourceType.JIOSAAVN)
            SearchFilter.LOCAL -> listOf(AudioSourceType.LOCAL)
            SearchFilter.CLOUD -> listOf(AudioSourceType.NAVIDROME, AudioSourceType.PLUGIN, AudioSourceType.MONOCHROME)
        }

        val combined = kotlinx.coroutines.coroutineScope {
            primaryTargets.map { type ->
                async {
                    val timeoutMs = when (type) {
                        AudioSourceType.LOCAL -> 1_500L
                        AudioSourceType.YOUTUBE_MUSIC -> 6_500L
                        AudioSourceType.JIOSAAVN -> 3_500L
                        else -> 2_500L
                    }
                    val reqLimit = if (type == AudioSourceType.YOUTUBE_MUSIC) 38 else 25
                    kotlinx.coroutines.withTimeoutOrNull(timeoutMs) {
                        sourceRegistry.getSource(type)?.searchTracksSmart(query, limit = reqLimit)
                    }
                }
            }.mapNotNull { it.await() }
        }

        val dym = combined.firstNotNullOfOrNull { it.getOrNull()?.didYouMeanQuery }
            ?.takeIf { !it.equals(query, ignoreCase = true) }
        _didYouMean.value = dym

        val matchedArtists = combined
            .flatMap { it.getOrNull()?.artists.orEmpty() }
            .distinctBy { it.browseId.ifBlank { it.name.lowercase() } }
            .take(6)
        _artists.value = matchedArtists

        // Collect candidates preserving native relevance index per source
        val directSeeds = if (filter == SearchFilter.ALL || filter == SearchFilter.YOUTUBE) {
            _directTracks.value
        } else {
            emptyList()
        }
        val indexedCandidates = mutableListOf<IndexedTrack>()
        directSeeds.forEachIndexed { idx, track ->
            indexedCandidates += IndexedTrack(RadioTrackFilter.cleanTrackMetadata(track), nativeIdx = idx)
        }
        combined.forEach { res ->
            res.getOrNull()?.tracks.orEmpty().forEachIndexed { idx, track ->
                indexedCandidates += IndexedTrack(RadioTrackFilter.cleanTrackMetadata(track), nativeIdx = idx)
            }
        }

        val deduped = indexedCandidates
            .groupBy { it.track.normalizedKey }
            .values
            .map { group ->
                // Prefer higher-priority source and best native index within identical song
                group.minBy { candidate ->
                    val tier = when (candidate.track.sourceType) {
                        AudioSourceType.LOCAL -> 0
                        AudioSourceType.YOUTUBE_MUSIC -> 1
                        AudioSourceType.NAVIDROME, AudioSourceType.PLUGIN, AudioSourceType.MONOCHROME -> 2
                        AudioSourceType.JIOSAAVN -> 3
                    }
                    tier * 100 + candidate.nativeIdx
                }
            }

        val ranked = rankSearchResults(query, deduped, hasMatchedArtist = matchedArtists.isNotEmpty())
        if (ranked.isNotEmpty()) {
            synchronized(searchCache) {
                if (searchCache.size >= 30) {
                    val oldestKey = searchCache.keys.firstOrNull()
                    if (oldestKey != null) searchCache.remove(oldestKey)
                }
                searchCache[cacheKey] = CachedSearchEntry(ranked, matchedArtists, dym)
            }
        }
        _results.value = ranked
        if (ranked.isEmpty()) {
            _error.value = combined.firstNotNullOfOrNull { it.exceptionOrNull()?.message }
        }
        _isSearching.value = false
    }

    private data class IndexedTrack(val track: Track, val nativeIdx: Int)

    private data class QuadSuggestionState(
        val suggestions: List<String>,
        val directTracks: List<Track>,
        val didYouMean: String?,
        val recentQueries: List<String>
    )

    private fun rankSearchResults(
        query: String,
        candidates: List<IndexedTrack>,
        hasMatchedArtist: Boolean = false
    ): List<Track> {
        val q = query.trim().lowercase()
        if (q.isEmpty() || candidates.isEmpty()) return candidates.map { it.track }
        val tokens = q.split(Regex("\\s+")).filter { it.length >= 2 }
        val isMoodOrGenreQuery = tokens.any { it in BROAD_DISCOVERY_TOKENS }
        val isLikelyLyricQuery = !isMoodOrGenreQuery && (tokens.size >= 3 || q.contains("lyrics"))

        return candidates.sortedByDescending { (track, nativeIdx) ->
            val title = track.title.lowercase()
            val artist = track.artist.lowercase()
            val haystack = "$title $artist"
            val hayWords = haystack.split(Regex("[^a-z0-9]+")).filter { it.length >= 2 }

            // Preserve native top rank (which already incorporates typo repair + playlist/chart expansion)
            var score = (70 - minOf(nativeIdx, 30) * 2)
            score += when (track.sourceType) {
                AudioSourceType.LOCAL -> 18
                AudioSourceType.YOUTUBE_MUSIC -> if (track.sourceUri.startsWith("songly://match/")) 8 else 20
                AudioSourceType.NAVIDROME, AudioSourceType.PLUGIN, AudioSourceType.MONOCHROME -> 10
                AudioSourceType.JIOSAAVN -> if (isMoodOrGenreQuery) 8 else -4
            }

            // Down-rank low-relevance variants (karaoke/slowed/reverb/cover/8d/status) unless explicitly asked
            VARIANT_PENALTY_MARKERS.forEach { marker ->
                val allowedForMood = isMoodOrGenreQuery && (marker == "lofi" || marker == "lo-fi" || marker == "unplugged")
                if (!allowedForMood && haystack.contains(marker) && !q.contains(marker)) {
                    score -= if (isLikelyLyricQuery) 48 else 40
                }
            }

            // Literal title matches shouldn't hijack mood/genre searches (e.g., "sad song" or "bhojpuri song")
            if (!isMoodOrGenreQuery) {
                if (title == q) score += 26
                else if (title.startsWith(q)) score += 16
                else if (title.contains(q)) score += 10
            } else {
                if (title == q) score -= 6
            }
            if (artist.contains(q)) score += if (hasMatchedArtist) 18 else 12

            if (!isMoodOrGenreQuery) {
                tokens.forEach { tok ->
                    val tokSkel = consonantSkeleton(tok)
                    val matched = when {
                        haystack.contains(tok) -> 8
                        tok.length >= 4 && hayWords.any { w ->
                            (tokSkel.length >= 3 && consonantSkeleton(w) == tokSkel) ||
                                isWithinEdits(tok, w, if (tok.length >= 5) 2 else 1)
                        } -> 6
                        else -> 0
                    }
                    score += matched
                }
                score += (bigramDice(q, title) * 10f).toInt()
            }
            score
        }.map { it.track }
    }

    private companion object {
        val BROAD_DISCOVERY_TOKENS = setOf(
            "song", "songs", "gana", "gane", "gaana", "music", "mix", "playlist",
            "hits", "hit", "top", "best", "new", "latest", "sad", "lofi", "romantic",
            "love", "party", "workout", "gym", "devotional", "bhajan", "bhojpuri",
            "punjabi", "hindi", "bengali", "bangla", "tamil", "telugu", "marathi",
            "haryanvi", "rap", "hiphop", "chill", "vibe", "mood", "broken", "heartbreak",
            "drive", "travel"
        )
        val VARIANT_PENALTY_MARKERS = listOf(
            "karaoke", "instrumental", "8d", "slowed", "reverb", "nightcore",
            "ringtone", "status", "speed up", "sped up", "cover", "unplugged",
            "lofi", "lo-fi", "mashup"
        )
    }

    private fun consonantSkeleton(word: String): String {
        if (word.length <= 2) return word
        val sb = StringBuilder(word.length)
        sb.append(word[0])
        for (i in 1 until word.length) {
            val c = word[i]
            if (c !in "aeiouy" && c != sb.last()) {
                sb.append(c)
            }
        }
        return sb.toString()
    }

    private fun bigramDice(a: String, b: String): Float {
        if (a.length < 2 || b.length < 2) return 0f
        val left = (0 until a.length - 1).map { a.substring(it, it + 2) }.toSet()
        val right = (0 until b.length - 1).map { b.substring(it, it + 2) }.toSet()
        val overlap = left.intersect(right).size
        return (2f * overlap) / (left.size + right.size).coerceAtLeast(1)
    }

    private fun isWithinEdits(a: String, b: String, maxEdits: Int): Boolean {
        if (kotlin.math.abs(a.length - b.length) > maxEdits) return false
        val n = a.length
        val m = b.length
        var prev = IntArray(m + 1) { it }
        var curr = IntArray(m + 1)
        for (i in 1..n) {
            curr[0] = i
            var rowMin = curr[0]
            for (j in 1..m) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                curr[j] = minOf(
                    prev[j] + 1,
                    curr[j - 1] + 1,
                    prev[j - 1] + cost
                )
                if (curr[j] < rowMin) rowMin = curr[j]
            }
            if (rowMin > maxEdits) return false
            val tmp = prev
            prev = curr
            curr = tmp
        }
        return prev[m] <= maxEdits
    }
}

enum class LibraryTab(val label: String) {
    OFFLINE("Offline"),
    LIKED("Liked"),
    PLAYLISTS("Playlists"),
    RECENT("History"),
    LOCAL("Earth")
}

data class LibraryUiState(
    val selectedTab: LibraryTab = LibraryTab.OFFLINE,
    val hasStoragePermission: Boolean = false,
    val isScanning: Boolean = false,
    val localTracks: List<Track> = emptyList(),
    val offlineTracks: List<Track> = emptyList(),
    val likedTracks: List<Track> = emptyList(),
    val recentTracks: List<Track> = emptyList(),
    val playlists: List<Playlist> = emptyList(),
    val downloadedMb: Float = 0f,
    val importProgress: SpotifyImportProgress = SpotifyImportProgress(),
    val importMessage: String? = null
)

@HiltViewModel
class LibraryViewModel @Inject constructor(
    private val scanner: LocalMediaScanner,
    private val localMusicSource: LocalMusicSource,
    private val downloadCoordinator: DownloadCoordinator,
    private val spotifyImporter: SpotifyPlaylistImporter,
    private val trackDao: TrackDao,
    private val playlistDao: PlaylistDao,
    private val statsDao: StatsDao
) : ViewModel() {

    private val _selectedTab = MutableStateFlow(LibraryTab.OFFLINE)
    private val _hasPermission = MutableStateFlow(scanner.hasReadAudioPermission())
    private val _isScanning = MutableStateFlow(false)
    private val _importMessage = MutableStateFlow<String?>(null)
    private val playlistTrackFlows = java.util.concurrent.ConcurrentHashMap<String, StateFlow<List<Track>>>()

    val uiState: StateFlow<LibraryUiState> = combine(
        _selectedTab,
        _hasPermission,
        _isScanning,
        trackDao.observeBySource(AudioSourceType.LOCAL.name),
        downloadCoordinator.completedTracks,
        trackDao.observeLiked(),
        statsDao.observeRecentlyPlayed(50),
        playlistDao.observePlaylists(),
        spotifyImporter.progress,
        _importMessage
    ) { values ->
        val tab = values[0] as LibraryTab
        val perm = values[1] as Boolean
        val scanning = values[2] as Boolean
        @Suppress("UNCHECKED_CAST")
        val local = (values[3] as List<com.songly.music.core.database.entity.TrackEntity>).map { it.toDomain() }
        @Suppress("UNCHECKED_CAST")
        val offline = values[4] as List<Track>
        @Suppress("UNCHECKED_CAST")
        val liked = (values[5] as List<com.songly.music.core.database.entity.TrackEntity>).map { it.toDomain() }
        @Suppress("UNCHECKED_CAST")
        val recent = (values[6] as List<com.songly.music.core.database.entity.TrackEntity>).map { it.toDomain() }
        @Suppress("UNCHECKED_CAST")
        val playlists = (values[7] as List<PlaylistEntity>).map { it.toDomain() }
        val importProgress = values[8] as SpotifyImportProgress
        val importMsg = values[9] as String?

        LibraryUiState(
            selectedTab = tab,
            hasStoragePermission = perm,
            isScanning = scanning,
            localTracks = local,
            offlineTracks = offline,
            likedTracks = liked,
            recentTracks = recent,
            playlists = playlists,
            downloadedMb = downloadCoordinator.getDownloadedBytesTotal() / (1024f * 1024f),
            importProgress = importProgress,
            importMessage = importMsg
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LibraryUiState())

    init {
        if (scanner.hasReadAudioPermission()) {
            scanDeviceMusic()
        }
    }

    fun onPermissionResult(granted: Boolean) {
        _hasPermission.value = granted || scanner.hasReadAudioPermission()
        if (_hasPermission.value) {
            scanDeviceMusic()
        }
    }

    fun selectTab(tab: LibraryTab) {
        _selectedTab.value = tab
    }

    fun scanDeviceMusic() {
        viewModelScope.launch {
            _hasPermission.value = scanner.hasReadAudioPermission()
            if (!_hasPermission.value) return@launch
            _isScanning.value = true
            val tracks = localMusicSource.refresh()
            if (tracks.isNotEmpty()) {
                trackDao.upsertAll(tracks.map { it.toEntity() })
            }
            _isScanning.value = false
        }
    }

    fun removeOfflineTrack(trackId: String) = downloadCoordinator.removeDownload(trackId)
    fun clearAllOffline() = downloadCoordinator.clearAllDownloads()

    fun createPlaylist(name: String, description: String = "") {
        val clean = name.trim()
        if (clean.isBlank()) return
        viewModelScope.launch {
            playlistDao.upsertPlaylist(
                PlaylistEntity(
                    id = "pl_${UUID.randomUUID()}",
                    name = clean,
                    description = description.trim(),
                    artworkUrl = null,
                    createdAtMs = System.currentTimeMillis(),
                    isAutoGenerated = false
                )
            )
        }
    }

    fun renamePlaylist(playlistId: String, newName: String) {
        val clean = newName.trim().ifBlank { return }
        viewModelScope.launch {
            playlistDao.renamePlaylist(playlistId, clean)
        }
    }

    fun deletePlaylist(playlistId: String) {
        viewModelScope.launch {
            playlistDao.deletePlaylist(playlistId)
        }
    }

    fun observePlaylistTracks(playlistId: String): StateFlow<List<Track>> =
        playlistTrackFlows.getOrPut(playlistId) {
            playlistDao.observePlaylistTracks(playlistId)
                .map { list -> list.map { it.toDomain() } }
                .distinctUntilChanged()
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(30_000), emptyList())
        }

    fun importSpotifyPlaylist(url: String, customName: String? = null) {
        viewModelScope.launch {
            _importMessage.value = null
            val res = spotifyImporter.importLink(url, customName)
            _importMessage.value = res.getOrElse { it.message ?: "Import failed" }
        }
    }

    fun clearImportMessage() {
        _importMessage.value = null
    }
}

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val prefs: UserPreferencesRepository,
    private val jioSaavnSource: JioSaavnSource,
    private val monochromeSource: MonochromeSource,
    private val navidromeSource: NavidromeSource,
    private val customAddonSource: CustomAddonSource,
    private val downloadCoordinator: DownloadCoordinator,
    private val scrobbleManager: ScrobbleAndPresenceManager,
    private val appUpdater: AppUpdater,
    private val remoteConfigManager: RemoteConfigManager,
    private val developerTelemetry: DeveloperTelemetry,
    private val json: Json
) : ViewModel() {

    val updateState: StateFlow<AppUpdateUiState> = appUpdater.state
    val remoteConfig: StateFlow<SonglyRemoteConfig> = remoteConfigManager.config

    init {
        developerTelemetry.recordLaunchPing()
        appUpdater.checkOnAppLaunch()
    }

    val settings: StateFlow<SonglySettings> = prefs.settings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SonglySettings())

    val shouldShowWelcome: StateFlow<Boolean> = prefs.settings
        .map { it.welcomeSeenVersion < com.songly.music.BuildConfig.VERSION_CODE }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    val shouldPromptNotification: StateFlow<Boolean> = prefs.settings
        .map { !it.notifPrompted }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

    private val _isSendingFeedback = MutableStateFlow(false)
    val isSendingFeedback: StateFlow<Boolean> = _isSendingFeedback.asStateFlow()

    val customAddons: StateFlow<List<AddonEndpoint>> = settings
        .map { s ->
            runCatching { json.decodeFromString<List<AddonEndpoint>>(s.customAddonsJson) }
                .getOrDefault(emptyList())
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun clearStatusMessage() {
        _statusMessage.value = null
    }

    fun setPureBlackAmoled(enabled: Boolean) {
        viewModelScope.launch { prefs.setPureBlackAmoled(enabled) }
    }

    fun setLiquidGlassEnabled(enabled: Boolean) {
        viewModelScope.launch { prefs.setLiquidGlassEnabled(enabled) }
    }

    fun setDynamicArtworkColors(enabled: Boolean) {
        viewModelScope.launch { prefs.setDynamicArtworkColors(enabled) }
    }

    fun setAudioQuality(tier: AudioQualityTier) {
        viewModelScope.launch { prefs.setAudioQuality(tier) }
    }

    fun setCrossmixMode(mode: CrossmixMode) {
        viewModelScope.launch { prefs.setCrossmixMode(mode) }
    }

    fun setCrossfadeSeconds(seconds: Float) {
        viewModelScope.launch { prefs.setCrossfadeSeconds(seconds) }
    }

    fun setPreferHighQualityExtraSources(enabled: Boolean) {
        viewModelScope.launch { prefs.setPreferHighQualityExtraSources(enabled) }
    }

    fun setJioSaavnEnabled(enabled: Boolean) {
        viewModelScope.launch { prefs.setJioSaavnEnabled(enabled) }
    }

    fun setMonochromeEnabled(enabled: Boolean) {
        viewModelScope.launch { prefs.setMonochromeEnabled(enabled) }
    }

    fun setAutoDownloadLiked(enabled: Boolean) {
        viewModelScope.launch { prefs.setAutoDownloadLiked(enabled) }
    }

    fun setAutoDownloadCap(cap: Int) {
        viewModelScope.launch { prefs.setAutoDownloadCap(cap) }
    }

    fun testBuiltInSources() {
        viewModelScope.launch {
            _statusMessage.value = "Testing extra sources…"
            val saavn = jioSaavnSource.testConnection()
            val mono = monochromeSource.testConnection()
            _statusMessage.value = buildString {
                append("Mars: ${saavn.getOrElse { it.message }}\n")
                append("Saturn: ${mono.getOrElse { it.message }}")
            }
        }
    }

    fun addCustomAddon(name: String, baseUrl: String) {
        val cleanName = name.trim().ifBlank { "Custom Server" }
        val cleanUrl = baseUrl.trim().trimEnd('/')
        if (!cleanUrl.startsWith("https://")) {
            val host = runCatching { java.net.URI(cleanUrl).host?.lowercase().orEmpty() }.getOrDefault("")
            val isLocal = cleanUrl.startsWith("http://") &&
                (host == "localhost" || host == "127.0.0.1" || host == "10.0.2.2" || host.endsWith(".local"))
            if (!isLocal) {
                _statusMessage.value = "Remote servers must use https:// (http:// only for localhost / .local)"
                return
            }
        }
        viewModelScope.launch {
            val probe = customAddonSource.testEndpoint(cleanUrl)
            val current = customAddons.value
            val updated = current + AddonEndpoint(
                id = UUID.randomUUID().toString().take(8),
                name = cleanName,
                baseUrl = cleanUrl,
                enabled = true
            )
            prefs.setCustomAddonsJson(json.encodeToString(updated))
            _statusMessage.value = probe.fold(
                onSuccess = { "$cleanName added ($it)" },
                onFailure = { "$cleanName saved (offline check: ${it.message})" }
            )
        }
    }

    fun markWelcomeSeen(versionCode: Int) {
        viewModelScope.launch { prefs.setWelcomeSeenVersion(versionCode) }
    }

    fun markNotifPrompted() {
        viewModelScope.launch { prefs.setNotifPrompted(true) }
    }

    fun removeCustomAddon(id: String) {
        viewModelScope.launch {
            val updated = customAddons.value.filterNot { it.id == id }
            prefs.setCustomAddonsJson(json.encodeToString(updated))
        }
    }

    fun saveAndTestNavidrome(url: String, user: String, password: String) {
        viewModelScope.launch {
            _statusMessage.value = "Connecting to Neptune Cloud…"
            prefs.setNavidromeConfig(url, user, password)
            val res = navidromeSource.testPing(url, user, password)
            _statusMessage.value = res.getOrElse { "Neptune error: ${it.message}" }
        }
    }

    fun clearAllDownloads() {
        downloadCoordinator.clearAllDownloads()
        _statusMessage.value = "All offline downloads cleared"
    }

    fun setLyricsTranslationLanguage(langCode: String) {
        viewModelScope.launch { prefs.setLyricsTranslationLanguage(langCode) }
    }

    fun setLyricsAutoTranslate(enabled: Boolean) {
        viewModelScope.launch { prefs.setLyricsAutoTranslate(enabled) }
    }

    fun setAiConfig(baseUrl: String, apiKey: String, model: String) {
        viewModelScope.launch {
            prefs.setAiConfig(baseUrl, apiKey, model)
            _statusMessage.value = if (apiKey.isBlank()) {
                "AI key cleared — free instant translation active"
            } else {
                "AI translation settings saved"
            }
        }
    }

    fun connectListenBrainz(token: String) {
        viewModelScope.launch {
            if (token.isBlank()) {
                prefs.setListenBrainzToken("")
                _statusMessage.value = "ListenBrainz disconnected"
                return@launch
            }
            _statusMessage.value = "Verifying ListenBrainz token…"
            val res = scrobbleManager.verifyListenBrainzToken(token)
            _statusMessage.value = res.getOrElse { "ListenBrainz error: ${it.message}" }
        }
    }

    fun loginLastFm(apiKey: String, apiSecret: String, username: String, password: String) {
        viewModelScope.launch {
            _statusMessage.value = "Signing into Last.fm…"
            val res = scrobbleManager.authenticateLastFmMobile(apiKey, apiSecret, username, password)
            _statusMessage.value = res.getOrElse { "Last.fm error: ${it.message}" }
        }
    }

    fun disconnectLastFm() {
        viewModelScope.launch {
            prefs.setLastFmCredentials("", "", "", "")
            _statusMessage.value = "Last.fm disconnected"
        }
    }

    fun saveDiscordPresence(
        token: String,
        enabled: Boolean
    ) {
        viewModelScope.launch {
            prefs.setDiscordConfig(token, enabled)
            _statusMessage.value = if (enabled && token.isNotBlank()) {
                "Discord Rich Presence enabled"
            } else {
                "Discord Rich Presence updated"
            }
        }
    }

    fun setTelemetryEnabled(enabled: Boolean) {
        viewModelScope.launch {
            prefs.setTelemetryEnabled(enabled)
            _statusMessage.value = if (enabled) "Anonymous stats enabled" else "Anonymous stats turned off"
        }
    }

    fun checkForUpdates(manual: Boolean = true) {
        appUpdater.checkForUpdates(manual = manual)
    }

    fun checkUpdatesOnLaunch() {
        appUpdater.checkOnAppLaunch()
    }

    fun installAvailableUpdate() {
        appUpdater.downloadAndInstallUpdate()
    }

    fun openUpdateReleasePage() {
        val url = appUpdater.state.value.updateInfo?.releaseUrl ?: return
        appUpdater.openDownloadPage(url)
    }

    fun dismissSoftUpdate() {
        appUpdater.dismissSoftUpdate()
    }

    fun clearUpdateStatusMessage() {
        appUpdater.clearStatusMessage()
    }

    fun sendFeedback(
        category: String,
        message: String,
        includeDiagnostics: Boolean,
        onSuccess: () -> Unit
    ) {
        if (_isSendingFeedback.value) return
        viewModelScope.launch {
            _isSendingFeedback.value = true
            val result = developerTelemetry.submitFeedbackToCloudflare(
                category = category,
                userMessage = message,
                includeDiagnostics = includeDiagnostics
            )
            _isSendingFeedback.value = false
            result.fold(
                onSuccess = { msg ->
                    _statusMessage.value = msg
                    onSuccess()
                },
                onFailure = { err ->
                    _statusMessage.value = "Couldn't send online (${err.message ?: "check internet"}). Try GitHub fallback."
                }
            )
        }
    }

    fun shareFeedbackFallback(message: String) {
        developerTelemetry.shareFeedback(message)
    }

    fun buildDiagnosticText(message: String): String =
        developerTelemetry.buildDiagnosticReport(message)
}

@HiltViewModel
class AudioLabViewModel @Inject constructor(
    private val dspController: DspController,
    private val prefs: UserPreferencesRepository
) : ViewModel() {

    init {
        dspController.isMeteringObserved = true
    }

    override fun onCleared() {
        dspController.isMeteringObserved = false
        super.onCleared()
    }

    val dspState: StateFlow<DspSettingsSnapshot> = dspController.state
    val audioLevelRms: StateFlow<Float> = dspController.audioLevelRms
    val crossmixTelemetry: StateFlow<CrossmixTelemetry> = dspController.crossmixTelemetry
    val settings: StateFlow<SonglySettings> = prefs.settings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SonglySettings())

    val shouldShowWelcome: StateFlow<Boolean> = prefs.settings
        .map { it.welcomeSeenVersion < com.songly.music.BuildConfig.VERSION_CODE }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    val shouldPromptNotification: StateFlow<Boolean> = prefs.settings
        .map { !it.notifPrompted }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    fun setEqEnabled(enabled: Boolean) = dspController.setEqEnabled(enabled)
    fun applyPreset(preset: EqPreset) = dspController.applyPreset(preset)
    fun setBandGain(index: Int, gainDb: Float) = dspController.setBandGain(index, gainDb)
    fun setPreampDb(db: Float) = dspController.setPreampDb(db)
    fun setBassBoost(strength: Float) = dspController.setBassBoostStrength(strength)
    fun setSpatialWidth(width: Float) = dspController.setSpatialWidth(width)
    fun setLoudnessNormalize(enabled: Boolean) = dspController.setLoudnessNormalize(enabled)
    fun setSkipSilence(enabled: Boolean) = dspController.setSkipSilence(enabled)
    fun setSlowedReverbEnabled(enabled: Boolean) = dspController.setSlowedReverbEnabled(enabled)
    fun setEightDEnabled(enabled: Boolean) = dspController.setEightDEnabled(enabled)
    fun setKaraokeModeEnabled(enabled: Boolean) = dspController.setKaraokeModeEnabled(enabled)
    fun setBeatGlowEnabled(enabled: Boolean) = dspController.setBeatGlowEnabled(enabled)
    fun resetDsp() = dspController.resetAll()

    fun setCrossmixMode(mode: CrossmixMode) {
        viewModelScope.launch { prefs.setCrossmixMode(mode) }
    }

    fun setCrossfadeSeconds(seconds: Float) {
        viewModelScope.launch { prefs.setCrossfadeSeconds(seconds) }
    }
}

data class SmartDjUiState(
    val prompt: String = "",
    val isGenerating: Boolean = false,
    val generatedMix: SmartDjMix? = null,
    val error: String? = null
)

@HiltViewModel
class SmartDjViewModel @Inject constructor(
    private val smartDjService: SmartDjService,
    private val tasteEngine: LocalTasteEngine
) : ViewModel() {

    private val _djState = MutableStateFlow(SmartDjUiState())
    val djState: StateFlow<SmartDjUiState> = _djState.asStateFlow()

    val tasteSummary: StateFlow<TasteProfileSummary> = tasteEngine.tasteSummary
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), TasteProfileSummary())

    val exclusions: StateFlow<List<ExclusionEntity>> = tasteEngine.exclusions
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun onPromptChanged(value: String) {
        _djState.value = _djState.value.copy(prompt = value, error = null)
    }

    fun generateMix(customPrompt: String? = null) {
        val activePrompt = customPrompt?.trim() ?: _djState.value.prompt.trim()
        _djState.value = _djState.value.copy(prompt = activePrompt, isGenerating = true, error = null)
        viewModelScope.launch {
            val result = smartDjService.generateMix(activePrompt)
            _djState.value = result.fold(
                onSuccess = { mix ->
                    _djState.value.copy(
                        isGenerating = false,
                        generatedMix = mix,
                        error = if (mix.tracks.isEmpty()) "No playable tracks matched this mood" else null
                    )
                },
                onFailure = { err ->
                    _djState.value.copy(
                        isGenerating = false,
                        error = err.message ?: "Failed creating AI DJ mix"
                    )
                }
            )
        }
    }

    fun excludeTrack(track: Track) {
        viewModelScope.launch {
            tasteEngine.excludeTrack(track)
            val current = _djState.value.generatedMix ?: return@launch
            _djState.value = _djState.value.copy(
                generatedMix = current.copy(tracks = current.tracks.filterNot { it.id == track.id })
            )
        }
    }

    fun unexclude(normalizedKey: String) {
        viewModelScope.launch { tasteEngine.unexclude(normalizedKey) }
    }
}

@HiltViewModel
class SocialSyncViewModel @Inject constructor(
    private val coordinator: SocialSyncCoordinator
) : ViewModel() {

    val syncState: StateFlow<SocialSyncUiState> = coordinator.uiState
    val playbackState: StateFlow<PlaybackUiState> = coordinator.playbackState

    fun defaultDeviceName(): String = coordinator.defaultDeviceName()
    fun setSocialUiOpen(open: Boolean) = coordinator.setSocialUiOpen(open)
    fun setNotificationsEnabled(enabled: Boolean) = coordinator.setNotificationsEnabled(enabled)
    fun setRequireEntryApproval(require: Boolean) = coordinator.setRequireEntryApproval(require)
    fun setAllowParticipantControl(allow: Boolean) = coordinator.setAllowParticipantControl(allow)
    fun setAllowGuestQueueSuggestions(allow: Boolean) = coordinator.setAllowGuestQueueSuggestions(allow)
    suspend fun searchTracksForPartyQueue(query: String): List<Track> = coordinator.searchTracksForPartyQueue(query)
    fun suggestTrackToParty(track: Track) = coordinator.suggestTrackToParty(track)
    fun approveQueueSuggestion(id: String, playNext: Boolean) = coordinator.approveQueueSuggestion(id, playNext)
    fun declineQueueSuggestion(id: String) = coordinator.declineQueueSuggestion(id)
    fun approveJoinRequest(senderId: String) = coordinator.approveJoinRequest(senderId)
    fun declineJoinRequest(senderId: String) = coordinator.declineJoinRequest(senderId)
    fun toggleRoomPlayPause() = coordinator.toggleRoomPlayPause()
    fun skipRoomNext() = coordinator.skipRoomNext()
    fun skipRoomPrevious() = coordinator.skipRoomPrevious()
    fun seekRoomTo(positionMs: Long) = coordinator.seekRoomTo(positionMs)
    fun claimUsername(handle: String, displayName: String) = coordinator.claimUsername(handle, displayName)
    fun setRecoveryPin(pin: String) = coordinator.setRecoveryPin(pin)
    fun restoreUsernameWithPin(handle: String, pin: String) = coordinator.restoreUsernameWithPin(handle, pin)
    fun sendFriendRequest(handle: String) = coordinator.sendFriendRequest(handle)
    fun acceptFriendRequest(handle: String) = coordinator.acceptFriendRequest(handle)
    fun declineFriendRequest(handle: String) = coordinator.declineFriendRequest(handle)
    fun removeFriend(handle: String) = coordinator.removeFriend(handle)
    fun inviteFriendToParty(handle: String) = coordinator.inviteFriendToParty(handle)
    fun joinFromInvite(invite: IncomingPartyInvite) = coordinator.joinFromInvite(invite)
    fun dismissInvite(inviteId: String, hostHandle: String) = coordinator.dismissInvite(inviteId, hostHandle)
    fun refreshInboxNow() = coordinator.refreshInboxNow()
    fun clearStatus() = coordinator.clearStatusMessage()
    fun dismissTopBanner() = coordinator.dismissTopBanner()
    fun setPartyAudioOffsetMs(offsetMs: Int) = coordinator.setPartyAudioOffsetMs(offsetMs)
    fun startOnlineParty(pin: String, hostName: String) = coordinator.startOnlineParty(pin, hostName)
    fun joinOnlineParty(pin: String, guestName: String) = coordinator.joinOnlineParty(pin, guestName)
    fun sendReaction(emoji: String) = coordinator.sendReaction(emoji)
    fun sendChat(message: String) = coordinator.sendChat(message)
    fun leaveOrStop() = coordinator.leaveOrStop()
    fun dismissEndedPartyPrompt() = coordinator.dismissEndedPartyPrompt()
    fun startOwnPartyFromCurrent(): String = coordinator.startOwnPartyFromCurrent()
    fun openFriendBlend(handle: String) = coordinator.openFriendBlend(handle)
    fun dismissBlendSheet() = coordinator.dismissBlendSheet()
    fun playBlendTracks(tracks: List<Track>, startIndex: Int = 0) = coordinator.playBlendTracks(tracks, startIndex)
    fun playPartyRoomBlend() = coordinator.playPartyRoomBlend()
}

@HiltViewModel
class ArtistViewModel @Inject constructor(
    private val sourceRegistry: SourceRegistry,
    savedStateHandle: SavedStateHandle
) : ViewModel() {

    private val _uiState = MutableStateFlow(ArtistUiState())
    val uiState: StateFlow<ArtistUiState> = _uiState.asStateFlow()

    init {
        val rawQuery = savedStateHandle.get<String>("query").orEmpty()
        val rawBrowseId = savedStateHandle.get<String>("browseId").orEmpty()
        val decodedQuery = runCatching { URLDecoder.decode(rawQuery, "UTF-8") }
            .getOrDefault(rawQuery)
            .trim()
            .takeIf { it != "_" }
            .orEmpty()
        val decodedBrowseId = runCatching { URLDecoder.decode(rawBrowseId, "UTF-8") }
            .getOrDefault(rawBrowseId)
            .trim()
            .takeIf { it.isNotBlank() && it != "_" }
        if (decodedQuery.isNotBlank() || decodedBrowseId != null) {
            loadArtist(query = decodedQuery, browseId = decodedBrowseId)
        }
    }

    fun loadArtist(query: String, browseId: String? = null) {
        val cleanName = query.trim().ifBlank { browseId.orEmpty() }
        val target = browseId?.takeIf { it.isNotBlank() } ?: cleanName
        if (target.isBlank()) {
            _uiState.value = ArtistUiState(isLoading = false, artistQuery = cleanName, error = "Artist not found")
            return
        }
        viewModelScope.launch {
            _uiState.value = ArtistUiState(isLoading = true, artistQuery = cleanName)
            val yt = sourceRegistry.getSource(AudioSourceType.YOUTUBE_MUSIC)
            val saavn = sourceRegistry.getSource(AudioSourceType.JIOSAAVN)
            val fetched = kotlinx.coroutines.coroutineScope {
                val ytDeferred = async { yt?.getArtistProfile(target)?.getOrNull() }
                val backupSongsDeferred = async {
                    if (cleanName.isNotBlank()) yt?.searchTracks("$cleanName songs", limit = 25)?.getOrNull().orEmpty()
                    else emptyList()
                }
                val saavnDeferred = async {
                    if (cleanName.isNotBlank()) saavn?.searchTracks(cleanName, limit = 15)?.getOrNull().orEmpty()
                    else emptyList()
                }
                val profile = ytDeferred.await()
                val extraSongs = (backupSongsDeferred.await() + saavnDeferred.await())
                    .map(RadioTrackFilter::cleanTrackMetadata)
                profile to extraSongs
            }
            val (profile, extraSongs) = fetched
            if (profile != null) {
                val mergedSongs = (profile.topSongs + extraSongs.filter {
                    it.artist.contains(profile.name, ignoreCase = true)
                }).map(RadioTrackFilter::cleanTrackMetadata).distinctBy { it.normalizedKey }
                _uiState.value = ArtistUiState(
                    isLoading = false,
                    artistQuery = cleanName.ifBlank { profile.name },
                    profile = profile.copy(topSongs = mergedSongs.ifEmpty { profile.topSongs })
                )
            } else if (extraSongs.isNotEmpty()) {
                _uiState.value = ArtistUiState(
                    isLoading = false,
                    artistQuery = cleanName,
                    profile = ArtistProfile(
                        browseId = target,
                        name = cleanName,
                        subtitle = "${extraSongs.size} songs",
                        artworkUrl = extraSongs.firstOrNull()?.artworkUrl,
                        topSongs = extraSongs
                    )
                )
            } else {
                _uiState.value = ArtistUiState(
                    isLoading = false,
                    artistQuery = cleanName,
                    error = "Couldn't load artist profile right now"
                )
            }
        }
    }

    fun openCollection(item: ArtistCollectionItem) {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(
                selectedAlbum = item,
                isAlbumLoading = true,
                albumTracks = emptyList()
            )
            val yt = sourceRegistry.getSource(AudioSourceType.YOUTUBE_MUSIC)
            val tracks = yt?.getCollectionTracks(item.browseId, limit = 40)
                ?.getOrNull()
                .orEmpty()
                .map(RadioTrackFilter::cleanTrackMetadata)
                .distinctBy { it.normalizedKey }
            val fallback = if (tracks.isEmpty()) {
                yt?.searchTracks("${item.title} ${_uiState.value.profile?.name.orEmpty()}", limit = 15)
                    ?.getOrNull()
                    .orEmpty()
                    .map(RadioTrackFilter::cleanTrackMetadata)
            } else {
                tracks
            }
            _uiState.value = _uiState.value.copy(
                isAlbumLoading = false,
                albumTracks = fallback
            )
        }
    }

    fun dismissCollection() {
        _uiState.value = _uiState.value.copy(
            selectedAlbum = null,
            isAlbumLoading = false,
            albumTracks = emptyList()
        )
    }
}
