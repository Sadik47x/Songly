package com.songly.music.playback

import com.songly.music.core.database.UserPreferencesRepository
import com.songly.music.core.model.CrossmixMode
import com.songly.music.core.model.DspSettingsSnapshot
import com.songly.music.core.model.EqPreset
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

data class CrossmixTelemetry(
    val isCrossfading: Boolean = false,
    val crossfadeProgress: Float = 0f,
    val isStandbyArmed: Boolean = false,
    val activeDeckLabel: String = "Deck A",
    val activeMode: CrossmixMode = CrossmixMode.SMOOTH_BLEND,
    val activeBpm: Int = 0,
    val standbyBpm: Int = 0,
    val transitionNote: String = ""
)

/**
 * Central lock-free bridge between Compose Audio Lab UI and dual-deck [SonglyDspAudioProcessor]s.
 */
@Singleton
class DspController @Inject constructor(
    private val prefs: UserPreferencesRepository
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _state = MutableStateFlow(DspSettingsSnapshot())
    val state: StateFlow<DspSettingsSnapshot> = _state.asStateFlow()

    private val _audioLevelRms = MutableStateFlow(0f)
    val audioLevelRms: StateFlow<Float> = _audioLevelRms.asStateFlow()

    private val _bassLevelRms = MutableStateFlow(0f)
    val bassLevelRms: StateFlow<Float> = _bassLevelRms.asStateFlow()

    private val _crossmixTelemetry = MutableStateFlow(CrossmixTelemetry())
    val crossmixTelemetry: StateFlow<CrossmixTelemetry> = _crossmixTelemetry.asStateFlow()

    private val _autoCutMixConfig = MutableStateFlow(AutoCutMixConfig())
    val autoCutMixConfig: StateFlow<AutoCutMixConfig> = _autoCutMixConfig.asStateFlow()

    @Volatile
    var isMeteringObserved: Boolean = false

    @Volatile
    var isPlayerGlowObserved: Boolean = false
        private set

    private val _playerGlowObserved = MutableStateFlow(false)
    val playerGlowObserved: StateFlow<Boolean> = _playerGlowObserved.asStateFlow()

    fun setPlayerGlowObserved(observed: Boolean) {
        if (isPlayerGlowObserved != observed || _playerGlowObserved.value != observed) {
            isPlayerGlowObserved = observed
            _playerGlowObserved.value = observed
        }
    }

    private var persistJob: Job? = null

    init {
        scope.launch {
            runCatching { prefs.dspSettings.first() }.onSuccess { saved ->
                _state.value = saved
            }
        }
    }

    fun setEqEnabled(enabled: Boolean) {
        updateState(_state.value.copy(eqEnabled = enabled))
    }

    fun applyPreset(preset: EqPreset) {
        val gains = preset.bandGainsDb
        val nextEnabled = if (preset == EqPreset.FLAT) _state.value.eqEnabled else true
        updateState(
            _state.value.copy(
                eqEnabled = nextEnabled,
                presetName = preset.name,
                bandGainsDb = gains
            )
        )
    }

    fun setBandGain(bandIndex: Int, gainDb: Float) {
        if (bandIndex !in 0..9) return
        val updated = _state.value.bandGainsDb.toMutableList()
        while (updated.size < 10) updated.add(0f)
        updated[bandIndex] = gainDb.coerceIn(-12f, 12f)
        updateState(
            _state.value.copy(
                eqEnabled = true,
                presetName = EqPreset.CUSTOM.name,
                bandGainsDb = updated
            )
        )
    }

    fun setPreampDb(preampDb: Float) {
        updateState(_state.value.copy(preampDb = preampDb.coerceIn(-6f, 6f)))
    }

    fun setBassBoostStrength(strength: Float) {
        updateState(_state.value.copy(bassBoostStrength = strength.coerceIn(0f, 1f)))
    }

    fun setSpatialWidth(width: Float) {
        updateState(_state.value.copy(spatialWidth = width.coerceIn(0.5f, 1.6f)))
    }

    fun setLoudnessNormalize(enabled: Boolean) {
        updateState(_state.value.copy(loudnessNormalize = enabled))
    }

    fun setSkipSilence(enabled: Boolean) {
        updateState(_state.value.copy(skipSilence = enabled))
    }

    fun setSlowedReverbEnabled(enabled: Boolean) {
        updateState(_state.value.copy(slowedReverbEnabled = enabled))
    }

    fun setEightDEnabled(enabled: Boolean) {
        updateState(_state.value.copy(eightDEnabled = enabled))
    }

    fun setKaraokeModeEnabled(enabled: Boolean) {
        updateState(_state.value.copy(karaokeModeEnabled = enabled))
    }

    fun setBeatGlowEnabled(enabled: Boolean) {
        updateState(_state.value.copy(beatGlowEnabled = enabled))
    }

    fun resetAll() {
        updateState(DspSettingsSnapshot())
    }

    internal fun publishAudioLevel(rms: Float) {
        val clamped = rms.coerceIn(0f, 1f)
        val prev = _audioLevelRms.value
        val smoothed = if (clamped >= prev) clamped else prev * 0.82f + clamped * 0.18f
        _audioLevelRms.value = smoothed
    }

    internal fun publishBassLevel(rms: Float) {
        val clamped = rms.coerceIn(0f, 1f)
        val prev = _bassLevelRms.value
        val smoothed = if (clamped >= prev) prev * 0.35f + clamped * 0.65f else prev * 0.80f + clamped * 0.20f
        _bassLevelRms.value = smoothed
    }

    internal fun publishCrossmixTelemetry(telemetry: CrossmixTelemetry) {
        _crossmixTelemetry.value = telemetry
    }

    fun setAutoCutMixConfig(config: AutoCutMixConfig) {
        _autoCutMixConfig.value = config
    }

    fun isBpmTrackingNeeded(): Boolean =
        _autoCutMixConfig.value.enabled || _crossmixTelemetry.value.isStandbyArmed

    private fun updateState(next: DspSettingsSnapshot) {
        _state.value = next
        persistJob?.cancel()
        persistJob = scope.launch {
            delay(180L)
            runCatching { prefs.saveDspSettings(next) }
        }
    }
}
