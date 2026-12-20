package com.songly.music.integrations

import android.content.Context
import com.songly.music.BuildConfig
import com.songly.music.core.network.SonglyRuntimeConfigHolder
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.CacheControl
import okhttp3.OkHttpClient
import okhttp3.Request
import timber.log.Timber

@Serializable
data class ForceUpdateOverrideConfig(
    val latestVersionCode: Int = 0,
    val latestVersionName: String = "",
    val minVersionCode: Int = 0,
    val force: Boolean = false,
    val apkUrl: String = "",
    val releaseUrl: String = "",
    val notes: String = ""
)

@Serializable
data class SonglyRemoteConfig(
    val configVersion: Int = 1,
    val updateManifestUrl: String = "",
    val feedbackUrl: String = "",
    val handleApiBaseUrl: String = "",
    val telemetryUrl: String = "",
    val syncRelayWssUrl: String = "",
    val pipedMirrors: List<String> = emptyList(),
    val bannerMessage: String = "",
    val forceUpdateOverride: ForceUpdateOverrideConfig? = null
)

/**
 * Fetches live operational settings from Applix Cloudflare `/api/config` in the background so
 * relay URLs, mirrors, announcement banners, and update feeds can be updated without an APK bump.
 */
@Singleton
class RemoteConfigManager @Inject constructor(
    @ApplicationContext context: Context,
    baseClient: OkHttpClient
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val prefs = context.getSharedPreferences("songly_remote_config", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val client = baseClient.newBuilder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(4, TimeUnit.SECONDS)
        .build()

    private val _config = MutableStateFlow(loadInitialConfig())
    val config: StateFlow<SonglyRemoteConfig> = _config.asStateFlow()

    @Volatile
    private var lastFetchAtMs: Long = 0L

    private fun loadInitialConfig(): SonglyRemoteConfig {
        val raw = prefs.getString("cached_json", null)
        val cached = raw?.let {
            runCatching { json.decodeFromString(SonglyRemoteConfig.serializer(), it) }.getOrNull()
        }
        val initialMirrors = cached?.pipedMirrors.orEmpty()
        if (initialMirrors.isNotEmpty()) {
            SonglyRuntimeConfigHolder.pipedMirrors = initialMirrors
        }
        return SonglyRemoteConfig(
            configVersion = cached?.configVersion ?: 1,
            updateManifestUrl = cached?.updateManifestUrl?.takeIf { it.isNotBlank() }
                ?: BuildConfig.UPDATE_MANIFEST_URL.trim(),
            feedbackUrl = cached?.feedbackUrl?.takeIf { it.isNotBlank() }
                ?: BuildConfig.CLOUD_FEEDBACK_URL.trim(),
            handleApiBaseUrl = cached?.handleApiBaseUrl?.takeIf { it.isNotBlank() }
                ?: BuildConfig.HANDLE_API_BASE_URL.trim(),
            telemetryUrl = cached?.telemetryUrl?.takeIf { it.isNotBlank() }
                ?: BuildConfig.TELEMETRY_ENDPOINT.trim(),
            syncRelayWssUrl = cached?.syncRelayWssUrl?.takeIf { it.isNotBlank() }
                ?: BuildConfig.SYNC_RELAY_WSS_URL.trim(),
            pipedMirrors = initialMirrors,
            bannerMessage = cached?.bannerMessage.orEmpty(),
            forceUpdateOverride = cached?.forceUpdateOverride
        )
    }

    fun refreshIfStale(force: Boolean = false) {
        val endpoint = BuildConfig.REMOTE_CONFIG_URL.trim()
        if (!endpoint.startsWith("https://")) return
        val now = System.currentTimeMillis()
        if (!force && lastFetchAtMs > 0L && (now - lastFetchAtMs) < 10 * 60_000L) return

        scope.launch {
            runCatching {
                val req = Request.Builder()
                    .url(endpoint)
                    .cacheControl(CacheControl.FORCE_NETWORK)
                    .header("Accept", "application/json")
                    .header("User-Agent", "Songly-Android/${BuildConfig.VERSION_NAME}")
                    .build()
                val raw = client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) error("Remote config HTTP ${resp.code}")
                    resp.body?.string().orEmpty()
                }
                val parsed = json.decodeFromString(SonglyRemoteConfig.serializer(), raw)
                val merged = SonglyRemoteConfig(
                    configVersion = parsed.configVersion,
                    updateManifestUrl = parsed.updateManifestUrl.ifBlank { BuildConfig.UPDATE_MANIFEST_URL.trim() },
                    feedbackUrl = parsed.feedbackUrl.ifBlank { BuildConfig.CLOUD_FEEDBACK_URL.trim() },
                    handleApiBaseUrl = parsed.handleApiBaseUrl.ifBlank { BuildConfig.HANDLE_API_BASE_URL.trim() },
                    telemetryUrl = parsed.telemetryUrl.ifBlank { BuildConfig.TELEMETRY_ENDPOINT.trim() },
                    syncRelayWssUrl = parsed.syncRelayWssUrl.ifBlank { BuildConfig.SYNC_RELAY_WSS_URL.trim() },
                    pipedMirrors = parsed.pipedMirrors,
                    bannerMessage = parsed.bannerMessage.trim(),
                    forceUpdateOverride = parsed.forceUpdateOverride
                )
                lastFetchAtMs = System.currentTimeMillis()
                prefs.edit().putString("cached_json", json.encodeToString(SonglyRemoteConfig.serializer(), merged)).apply()
                SonglyRuntimeConfigHolder.pipedMirrors = merged.pipedMirrors
                _config.value = merged
            }.onFailure {
                Timber.d(it, "Remote config background refresh skipped cleanly")
            }
        }
    }
}
