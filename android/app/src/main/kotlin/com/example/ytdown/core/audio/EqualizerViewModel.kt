package com.example.ytdown.core.audio

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.ytdown.core.infrastructure.MusicPlayerManager
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.inject.Inject

@HiltViewModel
class EqualizerViewModel @Inject constructor(
    private val playerManager: MusicPlayerManager,
    private val fxEngine: BassFXEngine,
    private val settingsDataStore: EqualizerSettingsDataStore
) : ViewModel() {

    private val _uiState = MutableStateFlow(EqualizerUiState())
    val uiState: StateFlow<EqualizerUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            _uiState.value = settingsDataStore.loadSettings()
            fxEngine.setupEqualizer()
            applyAllGains()
        }
        startSpectrumAnalyzer()
    }

    private fun startSpectrumAnalyzer() {
        viewModelScope.launch {
            val buffer = ByteBuffer.allocateDirect(1024 * 4).order(ByteOrder.nativeOrder())
            while (true) {
                val engine = playerManager.getAudioEngine()
                if (engine.getActiveChannel() != 0) {
                    engine.getFftData(buffer)
                    buffer.rewind()
                    val fftData = FloatArray(64) { (buffer.float * 10f).coerceIn(0f, 1f) }
                    _uiState.update { it.copy(spectrumData = fftData) }
                }
                delay(16) // ~60fps
            }
        }
    }

    fun setBandGain(index: Int, gain: Float) {
        if (index !in 0 until 10) return
        val newBands = _uiState.value.bandGains.copyOf().also { it[index] = gain }
        _uiState.update { it.copy(bandGains = newBands, currentPresetId = "custom") }
        if (_uiState.value.isEnabled) fxEngine.setBandGain(index, gain)
        saveSettings()
    }

    fun updatePreamp(gain: Float) {
        _uiState.update { it.copy(preamp = gain) }
        fxEngine.setPreamp(gain)
        saveSettings()
    }

    fun applyPreset(preset: EqualizerPreset) {
        _uiState.update { it.copy(bandGains = preset.gains.clone(), currentPresetId = preset.id) }
        applyAllGains()
        saveSettings()
    }

    private fun applyAllGains() {
        val state = _uiState.value
        state.bandGains.forEachIndexed { index, gain -> fxEngine.setBandGain(index, if (state.isEnabled) gain else 0f) }
    }

    private fun saveSettings() {
        viewModelScope.launch { settingsDataStore.saveSettings(_uiState.value) }
    }
}
