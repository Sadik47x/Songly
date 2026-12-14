package com.songly.music.playback

import com.songly.music.core.model.AudioSourceType
import com.songly.music.source.api.MusicSource
import com.songly.music.source.api.SourceRegistry
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Default Hilt-backed [SourceRegistry] mapping each [AudioSourceType] to its provider.
 */
@Singleton
class DefaultSourceRegistry @Inject constructor(
    sources: Set<@JvmSuppressWildcards MusicSource>
) : SourceRegistry {
    private val map: Map<AudioSourceType, MusicSource> = sources.associateBy { it.sourceType }

    override fun getSource(type: AudioSourceType): MusicSource? = map[type]

    override fun allSources(): List<MusicSource> = map.values.toList()
}

@Module
@InstallIn(SingletonComponent::class)
abstract class PlaybackBindingsModule {
    @Binds
    abstract fun bindSourceRegistry(impl: DefaultSourceRegistry): SourceRegistry
}
