package com.example.ytdown.core.audio

/** Preset de equalização (10 bandas). A igualdade ignora o nome e compara os ganhos por conteúdo. */
data class EqualizerPreset(
    val id: String,
    val name: String,
    val gains: FloatArray
) {
    override fun equals(other: Any?): Boolean =
        this === other || other is EqualizerPreset && id == other.id && gains.contentEquals(other.gains)

    override fun hashCode(): Int = 31 * id.hashCode() + gains.contentHashCode()
}
