package com.songly.music.playback

import android.net.Uri
import com.songly.music.core.database.SonglySettings
import com.songly.music.core.database.UserPreferencesRepository
import com.songly.music.core.database.dao.DownloadDao
import com.songly.music.core.database.dao.TrackDao
import com.songly.music.core.database.entity.toDomain
import com.songly.music.core.model.AudioBadge
import com.songly.music.core.model.AudioSourceType
import com.songly.music.core.model.DownloadStatus
import com.songly.music.core.model.StreamInfo
import com.songly.music.core.model.Track
import com.songly.music.source.api.SourceRegistry
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber

/**
 * Resolves any [Track] through an offline-first, multi-source quality waterfall:
 * 1) Completed local offline download
 * 2) On-device MediaStore audio
 * 3) Preferred high-quality extra sources (Custom Addons -> Monochrome FLAC -> JioSaavn 320kbps)
 * 4) Track's own primary source (YouTube Music / Navidrome / JioSaavn / etc.)
 * 5) Cross-source rescue fallback if the primary source refuses/fails
 */
@Singleton
class UniversalPlaybackResolver @Inject constructor(
    private val sourceRegistry: SourceRegistry,
    private val downloadDao: DownloadDao,
    private val trackDao: TrackDao,
    private val prefs: UserPreferencesRepository
) {
    data class ResolvedStream(
        val streamInfo: StreamInfo,
        val badge: AudioBadge
    )

    private val urlCache = ConcurrentHashMap<String, Pair<ResolvedStream, Long>>()

    private val _badgesByTrackId = MutableStateFlow<Map<String, AudioBadge>>(emptyMap())
    val badgesByTrackId: StateFlow<Map<String, AudioBadge>> = _badgesByTrackId.asStateFlow()

    suspend fun resolve(track: Track, bypassCache: Boolean = false): Result<ResolvedStream> = runCatching {
        // 1. Offline downloaded file always wins
        val offline = downloadDao.getById(track.id)
        if (offline != null && offline.status == DownloadStatus.COMPLETED.name) {
            val file = offline.localFilePath?.let(::File)
            if (file != null && file.exists() && file.length() > 0L) {
                val quality = listOfNotNull(
                    offline.codec.takeIf { it.isNotBlank() },
                    offline.bitrateKbps.takeIf { it > 0 }?.let { "$it kbps" }
                ).joinToString(" ").ifBlank { "Downloaded" }
                val badge = AudioBadge(sourceName = "Offline", qualityLabel = quality, isOffline = true)
                recordBadge(track.id, badge)
                return@runCatching ResolvedStream(
                    streamInfo = StreamInfo(
                        streamUrl = Uri.fromFile(file).toString(),
                        mimeType = if (offline.codec.equals("FLAC", true)) "audio/flac" else "audio/mp4",
                        bitrateKbps = offline.bitrateKbps.coerceAtLeast(128),
                        sourceName = "Offline",
                        qualityLabel = quality
                    ),
                    badge = badge
                )
            }
        }

        // 2. Local device MediaStore audio
        if (track.sourceType == AudioSourceType.LOCAL) {
            val badge = AudioBadge(sourceName = AudioSourceType.LOCAL.planetName, qualityLabel = "Hi-Fi Local", isOffline = true)
            recordBadge(track.id, badge)
            return@runCatching ResolvedStream(
                streamInfo = StreamInfo(
                    streamUrl = track.sourceUri,
                    mimeType = track.mimeType ?: "audio/*",
                    bitrateKbps = track.bitrateKbps ?: 320,
                    sourceName = AudioSourceType.LOCAL.planetName,
                    qualityLabel = "Local"
                ),
                badge = badge
            )
        }

        val settings = runCatching { prefs.settings.first() }.getOrDefault(SonglySettings())
        val hydrated = hydrateMetadataIfMissing(track)
        val cacheKey = cacheKeyFor(hydrated.id, settings)

        // Check in-memory short TTL cache scoped to current quality & source toggles
        if (!bypassCache) {
            val now = System.currentTimeMillis()
            urlCache[cacheKey]?.let { (cached, expiresAt) ->
                if (expiresAt == 0L || expiresAt > now + 60_000L) {
                    recordBadge(hydrated.id, cached.badge)
                    return@runCatching cached
                } else {
                    urlCache.remove(cacheKey)
                }
            }
        }

        var chosenStream: StreamInfo? = null
        val isVirtualMatch = hydrated.sourceUri.startsWith("songly://match/")

        // 3. Virtual matched chart/search tracks resolve cleanly via live Jupiter & extra sources
        if (isVirtualMatch && hydrated.title.isNotBlank()) {
            if (settings.preferHighQualityExtraSources) {
                chosenStream = tryExtraSourcesMatch(hydrated)
            }
            if (chosenStream == null) {
                chosenStream = sourceRegistry.getSource(AudioSourceType.YOUTUBE_MUSIC)
                    ?.matchAndResolveStream(hydrated.title, hydrated.artist, hydrated.durationMs)
                    ?: tryExtraSourcesMatch(hydrated, exclude = AudioSourceType.YOUTUBE_MUSIC)
            }
        } else {
            // 3b. Optional HQ upgrade waterfall ONLY if user explicitly enabled Mars/Saturn override
            if (settings.preferHighQualityExtraSources &&
                hydrated.sourceType == AudioSourceType.YOUTUBE_MUSIC &&
                hydrated.title.isNotBlank()
            ) {
                chosenStream = tryExtraSourcesMatch(hydrated)
            }

            // 4. Primary source resolution (Jupiter resolves directly via ANDROID_VR OPUS 160k)
            if (chosenStream == null) {
                chosenStream = sourceRegistry.getSource(hydrated.sourceType)
                    ?.resolveStream(hydrated)
                    ?.onFailure { Timber.d(it, "Primary source ${hydrated.sourceType} failed for ${hydrated.id}") }
                    ?.getOrNull()
            }

            // 5. Cross-source rescue fallback (Jupiter is top fallback priority)
            if (chosenStream == null && hydrated.title.isNotBlank()) {
                chosenStream = if (hydrated.sourceType != AudioSourceType.YOUTUBE_MUSIC) {
                    sourceRegistry.getSource(AudioSourceType.YOUTUBE_MUSIC)
                        ?.matchAndResolveStream(hydrated.title, hydrated.artist, hydrated.durationMs)
                        ?: tryExtraSourcesMatch(hydrated, exclude = hydrated.sourceType)
                } else {
                    tryExtraSourcesMatch(hydrated, exclude = AudioSourceType.YOUTUBE_MUSIC)
                }
            }
        }

        val finalStream = chosenStream
            ?: error("All configured sources failed for \"${hydrated.title.ifBlank { hydrated.id }}\"")

        val badge = AudioBadge(
            sourceName = finalStream.sourceName.ifBlank { hydrated.sourceType.planetName },
            qualityLabel = finalStream.qualityLabel.ifBlank { "${finalStream.bitrateKbps} kbps" },
            isOffline = false
        )
        val resolved = ResolvedStream(streamInfo = finalStream, badge = badge)
        val ttl = if (finalStream.expiresAtEpochMs > 0L) {
            finalStream.expiresAtEpochMs
        } else {
            System.currentTimeMillis() + 3_600_000L
        }
        if (urlCache.size >= MAX_CACHE_ENTRIES) {
            val now = System.currentTimeMillis()
            urlCache.entries.removeIf { (_, pair) -> pair.second in 1L..now }
            if (urlCache.size >= MAX_CACHE_ENTRIES) {
                urlCache.clear()
            }
        }
        urlCache[cacheKey] = resolved to ttl
        recordBadge(hydrated.id, badge)
        resolved
    }

    fun invalidateCache(trackId: String) {
        urlCache.keys.removeAll { it == trackId || it.startsWith("$trackId|") }
    }

    private fun cacheKeyFor(trackId: String, settings: SonglySettings): String =
        "$trackId|${settings.audioQuality.name}|${settings.preferHighQualityExtraSources}|${settings.jioSaavnEnabled}|${settings.monochromeEnabled}"

    fun inferTrackFromUri(rawUri: String): Track = Companion.inferTrackFromUri(rawUri)

    companion object {
        private const val MAX_CACHE_ENTRIES = 160

        fun inferTrackFromUri(rawUri: String): Track {
            return when {
                rawUri.startsWith("songly://match/") -> {
                    val id = rawUri.removePrefix("songly://match/")
                    Track(id = "match_$id", title = "", artist = "", sourceType = AudioSourceType.YOUTUBE_MUSIC, sourceUri = rawUri)
                }
                rawUri.startsWith("songly://yt/") -> {
                    val id = rawUri.removePrefix("songly://yt/")
                    Track(id = "yt_$id", title = "", artist = "", sourceType = AudioSourceType.YOUTUBE_MUSIC, sourceUri = rawUri)
                }
                rawUri.startsWith("songly://saavn/") -> {
                    val id = rawUri.removePrefix("songly://saavn/")
                    Track(id = "saavn_$id", title = "", artist = "", sourceType = AudioSourceType.JIOSAAVN, sourceUri = rawUri)
                }
                rawUri.startsWith("songly://mono/") -> {
                    val id = rawUri.removePrefix("songly://mono/")
                    Track(id = "mono_$id", title = "", artist = "", sourceType = AudioSourceType.MONOCHROME, sourceUri = rawUri)
                }
                rawUri.startsWith("songly://navidrome/") -> {
                    val id = rawUri.removePrefix("songly://navidrome/")
                    Track(id = "navi_$id", title = "", artist = "", sourceType = AudioSourceType.NAVIDROME, sourceUri = rawUri)
                }
                rawUri.startsWith("songly://addon/") -> {
                    val rest = rawUri.removePrefix("songly://addon/")
                    Track(id = "ext_${rest.replace("/", "_")}", title = "", artist = "", sourceType = AudioSourceType.PLUGIN, sourceUri = rawUri)
                }
                else -> Track(id = rawUri, title = "", artist = "", sourceType = AudioSourceType.LOCAL, sourceUri = rawUri)
            }
        }
    }

    private suspend fun hydrateMetadataIfMissing(track: Track): Track {
        if (track.title.isNotBlank() && track.artist.isNotBlank()) return track
        val saved = trackDao.getById(track.id)?.toDomain() ?: return track
        return track.copy(
            title = track.title.ifBlank { saved.title },
            artist = track.artist.ifBlank { saved.artist },
            durationMs = if (track.durationMs > 0L) track.durationMs else saved.durationMs
        )
    }

    private suspend fun tryExtraSourcesMatch(
        track: Track,
        exclude: AudioSourceType? = null
    ): StreamInfo? {
        val priority = listOf(
            AudioSourceType.PLUGIN,
            AudioSourceType.MONOCHROME,
            AudioSourceType.JIOSAAVN
        ).filter { it != exclude }

        for (type in priority) {
            val match = runCatching {
                withTimeoutOrNull(5_000L) {
                    sourceRegistry.getSource(type)
                        ?.matchAndResolveStream(track.title, track.artist, track.durationMs)
                }
            }.getOrNull()
            if (match != null) return match
        }
        return null
    }

    private fun recordBadge(trackId: String, badge: AudioBadge) {
        _badgesByTrackId.update { it + (trackId to badge) }
    }
}
