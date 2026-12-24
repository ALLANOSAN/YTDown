package com.example.ytdown.core.infrastructure.work

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/**
 * Quantas musicas baixam ao mesmo tempo e se cada uma usa varias conexoes. Mesmas opcoes e padroes
 * do SnapTube, lidos no codigo dele em 24/12/2026: Wi-Fi e dados moveis separados, de 1 a 10,
 * padrao 2 (`wifi_download_thread`/`data_download_thread`); 4 conexoes por arquivo, ligado.
 */
class PreferenciasDeDownload @Inject constructor(@ApplicationContext context: Context) {
    private val prefs = context.getSharedPreferences("downloads", Context.MODE_PRIVATE)

    fun simultaneos(emWifi: Boolean): Int = prefs.getInt(chave(emWifi), PADRAO).coerceIn(MINIMO, MAXIMO)

    fun definirSimultaneos(emWifi: Boolean, quantos: Int) {
        prefs.edit().putInt(chave(emWifi), quantos.coerceIn(MINIMO, MAXIMO)).apply()
    }

    var variasConexoes: Boolean
        get() = prefs.getBoolean(VARIAS_CONEXOES, true)
        set(valor) = prefs.edit().putBoolean(VARIAS_CONEXOES, valor).apply()

    /** Conexoes por arquivo que o download_video recebe. */
    val conexoes: Int get() = if (variasConexoes) 4 else 1

    private fun chave(emWifi: Boolean) = if (emWifi) "simultaneos_wifi" else "simultaneos_dados"

    companion object {
        const val MINIMO = 1
        const val MAXIMO = 10
        private const val PADRAO = 2
        private const val VARIAS_CONEXOES = "varias_conexoes"
    }
}
