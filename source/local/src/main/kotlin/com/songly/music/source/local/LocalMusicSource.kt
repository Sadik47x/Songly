package com.songly.music.source.local

import com.songly.music.core.model.AudioSourceType
import com.songly.music.core.model.HomeSection
import com.songly.music.core.model.StreamInfo
import com.songly.music.core.model.Track
import com.songly.music.source.api.MusicSource
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [MusicSource] backed by on-device audio files scanned through [LocalMediaScanner].
 */
@Singleton
class LocalMusicSource @Inject constructor(
    private val scanner: LocalMediaScanner
) : MusicSource {

    override val sourceType: AudioSourceType = AudioSourceType.LOCAL
    override val displayName: String = "Earth"

    @Volatile
    private var cachedTracks: List<Track> = emptyList()

    suspend fun refresh(): List<Track> {
        cachedTracks = scanner.scanAllTracks()
        return cachedTracks
    }

    override suspend fun searchTracks(query: String, limit: Int): Result<List<Track>> = runCatching {
        val pool = cachedTracks.ifEmpty { refresh() }
        val normalized = query.trim().lowercase()
        if (normalized.isEmpty()) return@runCatching pool.take(limit)
        pool.filter {
            it.title.lowercase().contains(normalized) ||
                it.artist.lowercase().contains(normalized) ||
                it.album.lowercase().contains(normalized)
        }.take(limit)
    }

    override suspend fun getHomeSections(): Result<List<HomeSection>> = runCatching {
        val pool = cachedTracks.ifEmpty { refresh() }
        if (pool.isEmpty()) return@runCatching emptyList()
        listOf(
            HomeSection(
                id = "local_device",
                title = "On Your Device",
                subtitle = "${pool.size} local tracks ready offline",
                tracks = pool.take(15)
            )
        )
    }

    override suspend fun resolveStream(track: Track): Result<StreamInfo> = runCatching {
        StreamInfo(
            streamUrl = track.sourceUri,
            mimeType = track.mimeType ?: "audio/*",
            bitrateKbps = track.bitrateKbps ?: 320
        )
    }

    override suspend fun getRadioNext(track: Track, limit: Int): Result<List<Track>> = runCatching {
        val pool = cachedTracks.ifEmpty { refresh() }
        pool.filter { it.id != track.id }
            .sortedByDescending { it.artist.equals(track.artist, ignoreCase = true) }
            .take(limit)
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class LocalSourceModule {
    @Binds
    @IntoSet
    abstract fun bindLocalMusicSource(impl: LocalMusicSource): MusicSource
}
