package com.songly.music.source.extra

import com.songly.music.source.api.MusicSource
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet

@Module
@InstallIn(SingletonComponent::class)
abstract class ExtraSourcesModule {

    @Binds
    @IntoSet
    abstract fun bindJioSaavnSource(impl: JioSaavnSource): MusicSource

    @Binds
    @IntoSet
    abstract fun bindMonochromeSource(impl: MonochromeSource): MusicSource

    @Binds
    @IntoSet
    abstract fun bindNavidromeSource(impl: NavidromeSource): MusicSource

    @Binds
    @IntoSet
    abstract fun bindCustomAddonSource(impl: CustomAddonSource): MusicSource
}
