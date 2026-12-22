package com.example.ytdown.core.audio

import java.util.Objects

/** Estado da UI do equalizador. Arrays comparados por conteúdo. */
data class EqualizerUiState(
    val isEnabled: Boolean = true,
    val preamp: Float = 0f,
    val bandGains: FloatArray = FloatArray(10),
    val currentPresetId: String = "flat",
    val spectrumData: FloatArray = FloatArray(64)
) {
    override fun equals(other: Any?): Boolean = this === other ||
        other is EqualizerUiState && isEnabled == other.isEnabled && preamp == other.preamp &&
        bandGains.contentEquals(other.bandGains) && currentPresetId == other.currentPresetId &&
        spectrumData.contentEquals(other.spectrumData)

    override fun hashCode(): Int =
        Objects.hash(isEnabled, preamp, bandGains.contentHashCode(), currentPresetId, spectrumData.contentHashCode())
}
