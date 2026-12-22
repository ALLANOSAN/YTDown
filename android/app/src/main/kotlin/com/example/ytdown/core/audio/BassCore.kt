package com.example.ytdown.core.audio

import android.content.Context
import android.util.Log
import com.example.ytdown.utils.LocalLogger
import com.un4seen.bass.BASS

/** Gerência única do motor nativo BASS. */
object BassCore {
    private const val TAG = "BassCore"
    private var isInitialized = false
    private var lastContext: Context? = null
    private var lastFrequency: Int = 44100

    fun initialize(context: Context, frequency: Int = 44100) {
        if (isInitialized) return

        Log.i(TAG, "Iniciando BASS Core Engine...")
        lastContext = context
        lastFrequency = frequency

        // DEV_NONSTOP mantém o dispositivo ativo sem canais tocando (evita clicks ao iniciar); AAudio = menor latência.
        BASS.BASS_SetConfig(BASS.BASS_CONFIG_DEV_NONSTOP, 1)
        BASS.BASS_SetConfig(BASS.BASS_CONFIG_ANDROID_AAUDIO, 1)

        try {
            if (!BASS.BASS_Init(-1, frequency, BASS.BASS_DEVICE_OPENSLES)) {
                val error = BASS.BASS_ErrorGetCode()
                LocalLogger.error("Falha ao inicializar BASS: ${BassErrorMapper.getErrorMessage(error)}", tag = TAG)
                return
            }
        } catch (e: Exception) {
            LocalLogger.error("FAILED", e, "BASS_INIT")
            return
        }

        // Garante o mixer rodando após o Init: em alguns aparelhos/Bluetooth o Android suspende o
        // output na pausa longa, causando BASS_ERROR_START no ChannelPlay seguinte.
        BASS.BASS_Start()

        BASS.BASS_SetConfig(BASS.BASS_CONFIG_FLOATDSP, 1)
        // Buffer de atualização de 100ms (padrão ~10ms) para estabilidade do DSP pesado
        BASS.BASS_SetConfig(BASS.BASS_CONFIG_UPDATEPERIOD, 100)
        // Buffer de rede para streaming (5 s)
        BASS.BASS_SetConfig(BASS.BASS_CONFIG_NET_BUFFER, 5000)

        val info = BASS.BASS_INFO()
        if (BASS.BASS_GetInfo(info)) {
            Log.i(TAG, "BASS inicializado: flags=${info.flags}, latência=${info.latency}ms, freq=${info.freq}Hz")
        }
        isInitialized = true
    }

    /** Libera o motor. Chamar no onDestroy do Service principal para não vazar o dispositivo. */
    fun release() {
        if (!isInitialized) return
        Log.i(TAG, "Liberando BASS Core Engine...")
        BASS.BASS_Free()
        isInitialized = false
    }

    /** Reinicializa após erro de dispositivo (ex.: BT A2DP suspendeu o output na pausa longa). */
    fun reinitialize(): Boolean {
        Log.i(TAG, "Reinicializando BASS Core Engine após falha de dispositivo...")
        val ctx = lastContext ?: return false
        release()
        initialize(ctx, lastFrequency)
        return isReady()
    }

    /** Erros que indicam troca de saída de áudio (Bluetooth des/reconectou): exigem reinicializar. */
    fun isDeviceRelatedError(errorCode: Int): Boolean = errorCode in setOf(
        BASS.BASS_ERROR_DRIVER,
        BASS.BASS_ERROR_INIT,
        BASS.BASS_ERROR_HANDLE,
        BASS.BASS_ERROR_REINIT,
        BASS.BASS_ERROR_START
    )

    fun isReady(): Boolean = isInitialized
}
