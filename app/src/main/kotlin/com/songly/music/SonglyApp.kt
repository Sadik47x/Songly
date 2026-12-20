package com.songly.music

import android.app.Application
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.intercept.Interceptor
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.ErrorResult
import coil3.request.ImageResult
import coil3.request.crossfade
import com.songly.music.core.model.ArtworkUrlUpgrader
import com.songly.music.integrations.ScrobbleAndPresenceManager
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject
import okhttp3.OkHttpClient
import timber.log.Timber

/** Application entry point configuring Coil hi-res artwork pipeline, Timber logging, and scrobble hooks. */
@HiltAndroidApp
class SonglyApp : Application(), SingletonImageLoader.Factory {

    @Inject lateinit var scrobbleAndPresenceManager: ScrobbleAndPresenceManager
    @Inject lateinit var okHttpClient: OkHttpClient

    override fun onCreate() {
        super.onCreate()
        if (BuildConfig.DEBUG) {
            Timber.plant(Timber.DebugTree())
        }
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader {
        return ImageLoader.Builder(context)
            .crossfade(160)
            .components {
                add(ArtworkUpgradeInterceptor())
                add(OkHttpNetworkFetcherFactory(callFactory = { okHttpClient }))
            }
            .build()
    }
}

private class ArtworkUpgradeInterceptor : Interceptor {
    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val original = chain.request
        val rawUrl = original.data as? String ?: return chain.proceed()
        if (!rawUrl.startsWith("http://") && !rawUrl.startsWith("https://")) {
            return chain.proceed()
        }

        val candidates = ArtworkUrlUpgrader.candidateUrls(rawUrl)
        if (candidates.isEmpty()) return chain.proceed()

        var lastResult: ImageResult? = null
        for (candidate in candidates) {
            val nextReq = original.newBuilder()
                .data(candidate)
                .memoryCacheKey(candidate)
                .diskCacheKey(candidate)
                .build()
            val result = chain.withRequest(nextReq).proceed()
            if (result !is ErrorResult) {
                return result
            }
            lastResult = result
        }
        return lastResult ?: chain.proceed()
    }
}
