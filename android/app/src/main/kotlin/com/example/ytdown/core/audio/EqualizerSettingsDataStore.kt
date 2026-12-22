package com.example.ytdown.core.audio

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

val Context.equalizerSettingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "equalizer_settings")

/** Persiste as configurações do equalizador no Preference DataStore (ganhos das bandas como JSON). */
@Singleton
class EqualizerSettingsDataStore @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val gson: Gson
) {
    private val dataStore = context.equalizerSettingsDataStore

    private object PreferencesKeys {
        val IS_ENABLED = booleanPreferencesKey("is_equalizer_enabled")
        val BANDS_GAINS = stringPreferencesKey("equalizer_bands_gains")
        val PREAMP = floatPreferencesKey("equalizer_preamp")
        val CURRENT_PRESET_NAME = stringPreferencesKey("equalizer_current_preset_name")
    }

    suspend fun saveSettings(state: EqualizerUiState) {
        dataStore.edit { preferences ->
            preferences[PreferencesKeys.IS_ENABLED] = state.isEnabled
            preferences[PreferencesKeys.BANDS_GAINS] = gson.toJson(state.bandGains.toList())
            preferences[PreferencesKeys.PREAMP] = state.preamp
            preferences[PreferencesKeys.CURRENT_PRESET_NAME] = state.currentPresetId
        }
    }

    /** Estado salvo, ou o padrão quando não há nada gravado. */
    suspend fun loadSettings(): EqualizerUiState {
        val preferences = dataStore.data.first()
        val bandsList = preferences[PreferencesKeys.BANDS_GAINS]
            ?.let { gson.fromJson<List<Float>>(it, object : TypeToken<List<Float>>() {}.type) }
            ?: List(10) { 0f }
        return EqualizerUiState(
            preferences[PreferencesKeys.IS_ENABLED] ?: true,
            preferences[PreferencesKeys.PREAMP] ?: 0f,
            bandsList.toFloatArray(),
            preferences[PreferencesKeys.CURRENT_PRESET_NAME] ?: "flat"
        )
    }
}
