package com.songly.music.core.database

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.songly.music.core.database.dao.DownloadDao
import com.songly.music.core.database.dao.LyricsDao
import com.songly.music.core.database.dao.PlaylistDao
import com.songly.music.core.database.dao.StatsDao
import com.songly.music.core.database.dao.TrackDao
import com.songly.music.core.database.entity.DownloadEntity
import com.songly.music.core.database.entity.ExclusionEntity
import com.songly.music.core.database.entity.LyricsCacheEntity
import com.songly.music.core.database.entity.PlayEventEntity
import com.songly.music.core.database.entity.PlaylistEntity
import com.songly.music.core.database.entity.PlaylistTrackCrossRef
import com.songly.music.core.database.entity.TrackEntity
import com.songly.music.core.database.entity.TrackStatsEntity
import com.songly.music.core.model.AudioQualityTier
import com.songly.music.core.model.CrossmixMode
import com.songly.music.core.model.DspSettingsSnapshot
import com.songly.music.core.model.EqPreset
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

@Database(
    entities = [
        TrackEntity::class,
        PlaylistEntity::class,
        PlaylistTrackCrossRef::class,
        PlayEventEntity::class,
        TrackStatsEntity::class,
        ExclusionEntity::class,
        DownloadEntity::class,
        LyricsCacheEntity::class
    ],
    version = 3,
    exportSchema = true
)
abstract class SonglyDatabase : RoomDatabase() {
    abstract fun trackDao(): TrackDao
    abstract fun playlistDao(): PlaylistDao
    abstract fun statsDao(): StatsDao
    abstract fun downloadDao(): DownloadDao
    abstract fun lyricsDao(): LyricsDao

    companion object {
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `downloads` (
                        `trackId` TEXT NOT NULL,
                        `status` TEXT NOT NULL,
                        `progressPercent` INTEGER NOT NULL,
                        `localFilePath` TEXT,
                        `bytesDownloaded` INTEGER NOT NULL,
                        `totalBytes` INTEGER NOT NULL,
                        `codec` TEXT NOT NULL,
                        `bitrateKbps` INTEGER NOT NULL,
                        `isAutoDownload` INTEGER NOT NULL,
                        `errorMessage` TEXT,
                        `updatedAtMs` INTEGER NOT NULL,
                        PRIMARY KEY(`trackId`)
                    )
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `lyrics_cache` (
                        `trackId` TEXT NOT NULL,
                        `providerName` TEXT NOT NULL,
                        `isSynced` INTEGER NOT NULL,
                        `rawPayloadJson` TEXT NOT NULL,
                        `offsetMs` INTEGER NOT NULL,
                        `updatedAtMs` INTEGER NOT NULL,
                        PRIMARY KEY(`trackId`)
                    )
                    """.trimIndent()
                )
            }
        }
    }
}

private val Context.userSettingsStore: DataStore<Preferences> by preferencesDataStore(
    name = "songly_preferences"
)

data class SonglySettings(
    val pureBlackAmoled: Boolean = false,
    val liquidGlassEnabled: Boolean = true,
    val dynamicArtworkColors: Boolean = true,
    val audioQuality: AudioQualityTier = AudioQualityTier.HIGH,
    val crossmixMode: CrossmixMode = CrossmixMode.SMOOTH_BLEND,
    val crossfadeSeconds: Float = 4f,
    val preferHighQualityExtraSources: Boolean = false,
    val jioSaavnEnabled: Boolean = true,
    val monochromeEnabled: Boolean = true,
    val customAddonsJson: String = "[]",
    val navidromeUrl: String = "",
    val navidromeUser: String = "",
    val navidromePassword: String = "",
    val autoDownloadLiked: Boolean = false,
    val autoDownloadCap: Int = 25,
    val lyricsTranslationLanguage: String = "en",
    val lyricsAutoTranslate: Boolean = false,
    val aiBaseUrl: String = "https://openrouter.ai/api/v1",
    val aiApiKey: String = "",
    val aiModel: String = "openai/gpt-4o-mini",
    val listenBrainzToken: String = "",
    val lastFmSessionKey: String = "",
    val lastFmUsername: String = "",
    val lastFmApiKey: String = "",
    val lastFmApiSecret: String = "",
    val discordToken: String = "",
    val discordPresenceEnabled: Boolean = false,
    val discordAppId: String = "",
    val discordLogoUrl: String = "",
    val discordFxStyle: String = "WAVE",
    val telemetryEnabled: Boolean = true,
    val preferredChartCountry: String = "AUTO",
    val partyAudioOffsetMs: Int = 0,
    val welcomeSeenVersion: Int = 0,
    val notifPrompted: Boolean = false
)

@Singleton
class UserPreferencesRepository @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private object Keys {
        val PURE_BLACK = booleanPreferencesKey("pure_black_amoled")
        val LIQUID_GLASS = booleanPreferencesKey("liquid_glass_enabled")
        val DYNAMIC_ARTWORK = booleanPreferencesKey("dynamic_artwork_colors")
        val AUDIO_QUALITY = stringPreferencesKey("audio_quality")
        val CROSSMIX_MODE = stringPreferencesKey("crossmix_mode")
        val CROSSFADE_SECONDS = floatPreferencesKey("crossfade_seconds")
        val PREFER_HQ_EXTRA = booleanPreferencesKey("prefer_hq_extra_sources")
        val JIOSAAVN_ENABLED = booleanPreferencesKey("jiosaavn_enabled")
        val MONOCHROME_ENABLED = booleanPreferencesKey("monochrome_enabled")
        val CUSTOM_ADDONS_JSON = stringPreferencesKey("custom_addons_json")
        val NAVIDROME_URL = stringPreferencesKey("navidrome_url")
        val NAVIDROME_USER = stringPreferencesKey("navidrome_user")
        val NAVIDROME_PASSWORD = stringPreferencesKey("navidrome_password")
        val AUTO_DOWNLOAD_LIKED = booleanPreferencesKey("auto_download_liked")
        val AUTO_DOWNLOAD_CAP = intPreferencesKey("auto_download_cap")
        val LYRICS_LANG = stringPreferencesKey("lyrics_translation_lang")
        val LYRICS_AUTO_TRANSLATE = booleanPreferencesKey("lyrics_auto_translate")
        val AI_BASE_URL = stringPreferencesKey("ai_base_url")
        val AI_API_KEY = stringPreferencesKey("ai_api_key")
        val AI_MODEL = stringPreferencesKey("ai_model")
        val DSP_EQ_ENABLED = booleanPreferencesKey("dsp_eq_enabled")
        val DSP_PRESET = stringPreferencesKey("dsp_preset")
        val DSP_BANDS_CSV = stringPreferencesKey("dsp_bands_csv")
        val DSP_PREAMP_DB = floatPreferencesKey("dsp_preamp_db")
        val DSP_BASS_BOOST = floatPreferencesKey("dsp_bass_boost")
        val DSP_SPATIAL_WIDTH = floatPreferencesKey("dsp_spatial_width")
        val DSP_LOUDNESS = booleanPreferencesKey("dsp_loudness")
        val DSP_SKIP_SILENCE = booleanPreferencesKey("dsp_skip_silence")
        val DSP_SLOWED_REVERB = booleanPreferencesKey("dsp_slowed_reverb")
        val DSP_EIGHT_D = booleanPreferencesKey("dsp_eight_d")
        val DSP_KARAOKE_MODE = booleanPreferencesKey("dsp_karaoke_mode")
        val DSP_BEAT_GLOW = booleanPreferencesKey("dsp_beat_glow")
        val LISTENBRAINZ_TOKEN = stringPreferencesKey("listenbrainz_token")
        val LASTFM_SESSION = stringPreferencesKey("lastfm_session_key")
        val LASTFM_USER = stringPreferencesKey("lastfm_username")
        val LASTFM_KEY = stringPreferencesKey("lastfm_api_key")
        val LASTFM_SECRET = stringPreferencesKey("lastfm_api_secret")
        val DISCORD_TOKEN = stringPreferencesKey("discord_token")
        val DISCORD_ENABLED = booleanPreferencesKey("discord_presence_enabled")
        val DISCORD_APP_ID = stringPreferencesKey("discord_app_id")
        val DISCORD_LOGO_URL = stringPreferencesKey("discord_logo_url")
        val DISCORD_FX_STYLE = stringPreferencesKey("discord_fx_style")
        val TELEMETRY_ENABLED = booleanPreferencesKey("telemetry_enabled")
        val CHART_COUNTRY = stringPreferencesKey("preferred_chart_country")
        val PARTY_OFFSET_MS = intPreferencesKey("party_audio_offset_ms")
        val WELCOME_SEEN_VERSION = intPreferencesKey("welcome_seen_version")
        val NOTIF_PROMPTED = booleanPreferencesKey("notif_prompted")
    }

    val dspSettings: Flow<DspSettingsSnapshot> = context.userSettingsStore.data.map { prefs ->
        val rawCsv = prefs[Keys.DSP_BANDS_CSV].orEmpty()
        val parsedBands = rawCsv.split(",")
            .mapNotNull { it.trim().toFloatOrNull() }
            .let { list ->
                if (list.size == 10) list.map { it.coerceIn(-12f, 12f) } else List(10) { 0f }
            }
        DspSettingsSnapshot(
            eqEnabled = prefs[Keys.DSP_EQ_ENABLED] ?: false,
            presetName = prefs[Keys.DSP_PRESET] ?: EqPreset.FLAT.name,
            bandGainsDb = parsedBands,
            preampDb = (prefs[Keys.DSP_PREAMP_DB] ?: 0f).coerceIn(-6f, 6f),
            bassBoostStrength = (prefs[Keys.DSP_BASS_BOOST] ?: 0f).coerceIn(0f, 1f),
            spatialWidth = (prefs[Keys.DSP_SPATIAL_WIDTH] ?: 1.0f).coerceIn(0.5f, 1.6f),
            loudnessNormalize = prefs[Keys.DSP_LOUDNESS] ?: false,
            skipSilence = prefs[Keys.DSP_SKIP_SILENCE] ?: false,
            slowedReverbEnabled = prefs[Keys.DSP_SLOWED_REVERB] ?: false,
            eightDEnabled = prefs[Keys.DSP_EIGHT_D] ?: false,
            karaokeModeEnabled = prefs[Keys.DSP_KARAOKE_MODE] ?: false,
            beatGlowEnabled = prefs[Keys.DSP_BEAT_GLOW] ?: true
        )
    }

    val settings: Flow<SonglySettings> = context.userSettingsStore.data.map { prefs ->
        SonglySettings(
            pureBlackAmoled = prefs[Keys.PURE_BLACK] ?: false,
            liquidGlassEnabled = prefs[Keys.LIQUID_GLASS] ?: true,
            dynamicArtworkColors = prefs[Keys.DYNAMIC_ARTWORK] ?: true,
            audioQuality = prefs[Keys.AUDIO_QUALITY]?.let {
                runCatching { AudioQualityTier.valueOf(it) }.getOrNull()
            } ?: AudioQualityTier.HIGH,
            crossmixMode = prefs[Keys.CROSSMIX_MODE]?.let {
                runCatching { CrossmixMode.valueOf(it) }.getOrNull()
            } ?: CrossmixMode.SMOOTH_BLEND,
            crossfadeSeconds = prefs[Keys.CROSSFADE_SECONDS] ?: 4f,
            preferHighQualityExtraSources = prefs[Keys.PREFER_HQ_EXTRA] ?: false,
            jioSaavnEnabled = prefs[Keys.JIOSAAVN_ENABLED] ?: true,
            monochromeEnabled = prefs[Keys.MONOCHROME_ENABLED] ?: true,
            customAddonsJson = prefs[Keys.CUSTOM_ADDONS_JSON] ?: "[]",
            navidromeUrl = prefs[Keys.NAVIDROME_URL] ?: "",
            navidromeUser = prefs[Keys.NAVIDROME_USER] ?: "",
            navidromePassword = SecretCipher.decrypt(prefs[Keys.NAVIDROME_PASSWORD] ?: ""),
            autoDownloadLiked = prefs[Keys.AUTO_DOWNLOAD_LIKED] ?: false,
            autoDownloadCap = prefs[Keys.AUTO_DOWNLOAD_CAP] ?: 25,
            lyricsTranslationLanguage = prefs[Keys.LYRICS_LANG] ?: "en",
            lyricsAutoTranslate = prefs[Keys.LYRICS_AUTO_TRANSLATE] ?: false,
            aiBaseUrl = prefs[Keys.AI_BASE_URL] ?: "https://openrouter.ai/api/v1",
            aiApiKey = SecretCipher.decrypt(prefs[Keys.AI_API_KEY] ?: ""),
            aiModel = prefs[Keys.AI_MODEL] ?: "openai/gpt-4o-mini",
            listenBrainzToken = SecretCipher.decrypt(prefs[Keys.LISTENBRAINZ_TOKEN] ?: ""),
            lastFmSessionKey = SecretCipher.decrypt(prefs[Keys.LASTFM_SESSION] ?: ""),
            lastFmUsername = prefs[Keys.LASTFM_USER] ?: "",
            lastFmApiKey = prefs[Keys.LASTFM_KEY] ?: "",
            lastFmApiSecret = SecretCipher.decrypt(prefs[Keys.LASTFM_SECRET] ?: ""),
            discordToken = SecretCipher.decrypt(prefs[Keys.DISCORD_TOKEN] ?: ""),
            discordPresenceEnabled = prefs[Keys.DISCORD_ENABLED] ?: false,
            discordAppId = prefs[Keys.DISCORD_APP_ID] ?: "",
            discordLogoUrl = prefs[Keys.DISCORD_LOGO_URL] ?: "",
            discordFxStyle = prefs[Keys.DISCORD_FX_STYLE] ?: "WAVE",
            telemetryEnabled = prefs[Keys.TELEMETRY_ENABLED] ?: true,
            preferredChartCountry = prefs[Keys.CHART_COUNTRY] ?: "AUTO",
            partyAudioOffsetMs = (prefs[Keys.PARTY_OFFSET_MS] ?: 0).coerceIn(-250, 250),
            welcomeSeenVersion = prefs[Keys.WELCOME_SEEN_VERSION] ?: 0,
            notifPrompted = prefs[Keys.NOTIF_PROMPTED] ?: false
        )
    }

    suspend fun setPureBlackAmoled(enabled: Boolean) {
        context.userSettingsStore.edit { it[Keys.PURE_BLACK] = enabled }
    }

    suspend fun setLiquidGlassEnabled(enabled: Boolean) {
        context.userSettingsStore.edit { it[Keys.LIQUID_GLASS] = enabled }
    }

    suspend fun setDynamicArtworkColors(enabled: Boolean) {
        context.userSettingsStore.edit { it[Keys.DYNAMIC_ARTWORK] = enabled }
    }

    suspend fun setAudioQuality(tier: AudioQualityTier) {
        context.userSettingsStore.edit { it[Keys.AUDIO_QUALITY] = tier.name }
    }

    suspend fun setCrossmixMode(mode: CrossmixMode) {
        context.userSettingsStore.edit { it[Keys.CROSSMIX_MODE] = mode.name }
    }

    suspend fun setCrossfadeSeconds(seconds: Float) {
        context.userSettingsStore.edit { it[Keys.CROSSFADE_SECONDS] = seconds.coerceIn(0f, 12f) }
    }

    suspend fun setPreferHighQualityExtraSources(enabled: Boolean) {
        context.userSettingsStore.edit { it[Keys.PREFER_HQ_EXTRA] = enabled }
    }

    suspend fun setJioSaavnEnabled(enabled: Boolean) {
        context.userSettingsStore.edit { it[Keys.JIOSAAVN_ENABLED] = enabled }
    }

    suspend fun setMonochromeEnabled(enabled: Boolean) {
        context.userSettingsStore.edit { it[Keys.MONOCHROME_ENABLED] = enabled }
    }

    suspend fun setCustomAddonsJson(json: String) {
        context.userSettingsStore.edit { it[Keys.CUSTOM_ADDONS_JSON] = json }
    }

    suspend fun setNavidromeConfig(url: String, user: String, password: String) {
        context.userSettingsStore.edit {
            it[Keys.NAVIDROME_URL] = url.trim().trimEnd('/')
            it[Keys.NAVIDROME_USER] = user.trim()
            it[Keys.NAVIDROME_PASSWORD] = SecretCipher.encrypt(password)
        }
    }

    suspend fun setAutoDownloadLiked(enabled: Boolean) {
        context.userSettingsStore.edit { it[Keys.AUTO_DOWNLOAD_LIKED] = enabled }
    }

    suspend fun setAutoDownloadCap(cap: Int) {
        context.userSettingsStore.edit { it[Keys.AUTO_DOWNLOAD_CAP] = cap }
    }

    suspend fun setLyricsTranslationLanguage(langCode: String) {
        context.userSettingsStore.edit { it[Keys.LYRICS_LANG] = langCode }
    }

    suspend fun setLyricsAutoTranslate(enabled: Boolean) {
        context.userSettingsStore.edit { it[Keys.LYRICS_AUTO_TRANSLATE] = enabled }
    }

    suspend fun setAiConfig(baseUrl: String, apiKey: String, model: String) {
        context.userSettingsStore.edit {
            it[Keys.AI_BASE_URL] = baseUrl.trim().trimEnd('/')
            it[Keys.AI_API_KEY] = SecretCipher.encrypt(apiKey.trim())
            it[Keys.AI_MODEL] = model.trim()
        }
    }

    suspend fun saveDspSettings(snapshot: DspSettingsSnapshot) {
        context.userSettingsStore.edit {
            it[Keys.DSP_EQ_ENABLED] = snapshot.eqEnabled
            it[Keys.DSP_PRESET] = snapshot.presetName
            it[Keys.DSP_BANDS_CSV] = snapshot.bandGainsDb.take(10).joinToString(",") { g -> "%.2f".format(java.util.Locale.US, g) }
            it[Keys.DSP_PREAMP_DB] = snapshot.preampDb.coerceIn(-6f, 6f)
            it[Keys.DSP_BASS_BOOST] = snapshot.bassBoostStrength.coerceIn(0f, 1f)
            it[Keys.DSP_SPATIAL_WIDTH] = snapshot.spatialWidth.coerceIn(0.5f, 1.6f)
            it[Keys.DSP_LOUDNESS] = snapshot.loudnessNormalize
            it[Keys.DSP_SKIP_SILENCE] = snapshot.skipSilence
            it[Keys.DSP_SLOWED_REVERB] = snapshot.slowedReverbEnabled
            it[Keys.DSP_EIGHT_D] = snapshot.eightDEnabled
            it[Keys.DSP_KARAOKE_MODE] = snapshot.karaokeModeEnabled
            it[Keys.DSP_BEAT_GLOW] = snapshot.beatGlowEnabled
        }
    }

    suspend fun setListenBrainzToken(token: String) {
        context.userSettingsStore.edit { it[Keys.LISTENBRAINZ_TOKEN] = SecretCipher.encrypt(token.trim()) }
    }

    suspend fun setLastFmCredentials(
        apiKey: String,
        apiSecret: String,
        sessionKey: String,
        username: String
    ) {
        context.userSettingsStore.edit {
            it[Keys.LASTFM_KEY] = apiKey.trim()
            it[Keys.LASTFM_SECRET] = SecretCipher.encrypt(apiSecret.trim())
            it[Keys.LASTFM_SESSION] = SecretCipher.encrypt(sessionKey.trim())
            it[Keys.LASTFM_USER] = username.trim()
        }
    }

    suspend fun setDiscordConfig(
        token: String,
        enabled: Boolean,
        appId: String = "",
        logoUrl: String = "",
        fxStyle: String = "WAVE"
    ) {
        context.userSettingsStore.edit {
            it[Keys.DISCORD_TOKEN] = SecretCipher.encrypt(token.trim())
            it[Keys.DISCORD_ENABLED] = enabled
            it[Keys.DISCORD_APP_ID] = appId.trim()
            it[Keys.DISCORD_LOGO_URL] = logoUrl.trim()
            it[Keys.DISCORD_FX_STYLE] = fxStyle.trim().ifBlank { "WAVE" }
        }
    }

    suspend fun setTelemetryEnabled(enabled: Boolean) {
        context.userSettingsStore.edit { it[Keys.TELEMETRY_ENABLED] = enabled }
    }

    suspend fun setPreferredChartCountry(countryCode: String) {
        val cleaned = countryCode.trim().uppercase().ifBlank { "AUTO" }
        context.userSettingsStore.edit { it[Keys.CHART_COUNTRY] = cleaned }
    }

    suspend fun setPartyAudioOffsetMs(offsetMs: Int) {
        context.userSettingsStore.edit { it[Keys.PARTY_OFFSET_MS] = offsetMs.coerceIn(-250, 250) }
    }

    suspend fun setWelcomeSeenVersion(versionCode: Int) {
        context.userSettingsStore.edit { it[Keys.WELCOME_SEEN_VERSION] = versionCode }
    }

    suspend fun setNotifPrompted(prompted: Boolean) {
        context.userSettingsStore.edit { it[Keys.NOTIF_PROMPTED] = prompted }
    }
}

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {

    @Provides
    @Singleton
    fun provideSonglyDatabase(@ApplicationContext context: Context): SonglyDatabase =
        Room.databaseBuilder(context, SonglyDatabase::class.java, "songly.db")
            .addMigrations(SonglyDatabase.MIGRATION_1_2, SonglyDatabase.MIGRATION_2_3)
            .build()

    @Provides
    fun provideTrackDao(db: SonglyDatabase): TrackDao = db.trackDao()

    @Provides
    fun providePlaylistDao(db: SonglyDatabase): PlaylistDao = db.playlistDao()

    @Provides
    fun provideStatsDao(db: SonglyDatabase): StatsDao = db.statsDao()

    @Provides
    fun provideDownloadDao(db: SonglyDatabase): DownloadDao = db.downloadDao()

    @Provides
    fun provideLyricsDao(db: SonglyDatabase): LyricsDao = db.lyricsDao()
}
