package com.songly.music.core.network

/**
 * Lock-free cross-module runtime overrides populated by RemoteConfigManager
 * so stream resolvers can react to live endpoint changes without waiting for an APK update.
 */
object SonglyRuntimeConfigHolder {
    @Volatile
    var pipedMirrors: List<String> = emptyList()
}
