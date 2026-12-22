package com.example.ytdown.core.audio

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.un4seen.bass.BASS
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.pow

/**
 * Pipeline DSP do BASS: equalizador paramétrico de 10 bandas.
 * Recarrega as preferências do DataStore a cada setupEqualizer(), então o EQ vale mesmo sem abrir a tela.
 */
@Singleton
class BassFXEngine @Inject constructor(
    private val playbackEngine: BassPlaybackEngine,
    @param:ApplicationContext private val context: Context
) {
    private val eqBands = IntArray(10)
    private val eqGains = FloatArray(10)
    private var currentPreamp = 1.0f
    private val frequencies = floatArrayOf(31.25f, 62.5f, 125f, 250f, 500f, 1000f, 2000f, 4000f, 8000f, 16000f)

    private val dataStore = context.equalizerSettingsDataStore
    private val scope = CoroutineScope(Dispatchers.IO)

    init {
        scope.launch { loadEQFromStorageAsync() }
    }

    /** Aplica o EQ ao canal ativo, recriando os FX de cada banda. */
    fun setupEqualizer() {
        val channel = playbackEngine.getActiveChannel()
        if (channel == 0) return

        // A pré-carga do init já deve ter terminado; recarrega em background por garantia
        scope.launch { loadEQFromStorageAsync() }

        BASS.BASS_ChannelSetAttribute(channel, BASS.BASS_ATTRIB_VOL, currentPreamp)
        for (i in 0 until 10) {
            if (eqBands[i] != 0) {
                BASS.BASS_ChannelRemoveFX(channel, eqBands[i])
                eqBands[i] = 0
            }
            eqBands[i] = BASS.BASS_ChannelSetFX(channel, BASS.BASS_FX_DX8_PARAMEQ, 0)
            if (eqBands[i] != 0) {
                val params = BASS.BASS_DX8_PARAMEQ()
                params.fCenter = frequencies[i]
                params.fBandwidth = 12f
                params.fGain = eqGains[i]
                BASS.BASS_FXSetParameters(eqBands[i], params)
            }
        }
    }

    private suspend fun loadEQFromStorageAsync() {
        try {
            val prefs = dataStore.data.first()
            if (prefs[booleanPreferencesKey("is_equalizer_enabled")] ?: true) {
                prefs[stringPreferencesKey("equalizer_bands_gains")]?.let { json ->
                    val bands: List<Float> = Gson().fromJson(json, object : TypeToken<List<Float>>() {}.type)
                    bands.take(10).forEachIndexed { i, gain -> eqGains[i] = gain }
                }
                currentPreamp = dbToLinear(prefs[floatPreferencesKey("equalizer_preamp")] ?: 0f)
            } else {
                eqGains.fill(0f)
                currentPreamp = 1.0f
            }
            applyLoadedGainsToBass()
        } catch (_: Exception) {
            // DataStore ainda indisponível: fica no padrão (tudo plano)
        }
    }

    private fun applyLoadedGainsToBass() {
        val channel = playbackEngine.getActiveChannel()
        if (channel == 0) return
        BASS.BASS_ChannelSetAttribute(channel, BASS.BASS_ATTRIB_VOL, currentPreamp)
        for (i in 0 until 10) applyGain(i)
    }

    private fun applyGain(band: Int) {
        val handle = eqBands[band]
        if (handle == 0) return
        val params = BASS.BASS_DX8_PARAMEQ()
        if (BASS.BASS_FXGetParameters(handle, params)) {
            params.fGain = eqGains[band]
            BASS.BASS_FXSetParameters(handle, params)
        }
    }

    /** Ganho de uma banda, limitado a -15..+15 dB. */
    fun setBandGain(bandIndex: Int, gain: Float) {
        if (bandIndex !in 0 until 10) return
        eqGains[bandIndex] = gain.coerceIn(-15f, 15f)
        applyGain(bandIndex)
    }

    fun setPreamp(gainDb: Float) {
        currentPreamp = dbToLinear(gainDb)
        val channel = playbackEngine.getActiveChannel()
        if (channel != 0) BASS.BASS_ChannelSetAttribute(channel, BASS.BASS_ATTRIB_VOL, currentPreamp)
    }

    private fun dbToLinear(db: Float): Float = 10.0.pow(db / 20.0).toFloat()
}
