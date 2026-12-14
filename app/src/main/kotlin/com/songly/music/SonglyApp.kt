package com.songly.music

import android.app.Application
import com.songly.music.integrations.ScrobbleAndPresenceManager
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject
import timber.log.Timber

/** Application entry point configuring Timber debug logging and background scrobble hooks. */
@HiltAndroidApp
class SonglyApp : Application() {

    @Inject lateinit var scrobbleAndPresenceManager: ScrobbleAndPresenceManager

    override fun onCreate() {
        super.onCreate()
        if (BuildConfig.DEBUG) {
            Timber.plant(Timber.DebugTree())
        }
    }
}
