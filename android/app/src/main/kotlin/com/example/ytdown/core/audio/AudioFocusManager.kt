package com.example.ytdown.core.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Pede e devolve o foco de áudio. Sem isto o BASS tocava por cima do YouTube: com player próprio
 * sobre o SimpleBasePlayer o Media3 não gerencia foco. A decisão fica em [AudioFocusPolicy].
 */
@Singleton
class AudioFocusManager
@Inject
constructor(@param:ApplicationContext private val context: Context) {

    private companion object {
        const val TAG = "AudioFocusManager"
        const val DUCK_VOLUME = 0.2f
    }

    private val audioManager by lazy { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }

    private var focusRequest: AudioFocusRequest? = null
    private var hasFocus = false

    /** Preenchidos por quem usa, para o listener não depender do engine. */
    var onPause: (() -> Unit)? = null
    var onResume: (() -> Unit)? = null
    var onVolume: ((Float) -> Unit)? = null
    var isPlaying: (() -> Boolean)? = null

    private var wasPlayingBeforeLoss = false
    private var volumeBeforeDuck = 1.0f

    private val listener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        val acao = AudioFocusPolicy.onFocusChange(focusChange, wasPlayingBeforeLoss)
        Log.d(TAG, "foco mudou: $focusChange -> $acao (tocava antes: $wasPlayingBeforeLoss)")
        when (acao) {
            AudioFocusAction.PAUSE -> {
                wasPlayingBeforeLoss = isPlaying?.invoke() ?: false
                onPause?.invoke()
            }
            AudioFocusAction.DUCK -> {
                wasPlayingBeforeLoss = isPlaying?.invoke() ?: false
                onVolume?.invoke(DUCK_VOLUME)
            }
            AudioFocusAction.RESUME -> {
                onVolume?.invoke(volumeBeforeDuck)
                onResume?.invoke()
                wasPlayingBeforeLoss = false
            }
            AudioFocusAction.RESTORE_VOLUME -> onVolume?.invoke(volumeBeforeDuck)
            AudioFocusAction.NONE -> Unit
        }
    }

    /** Pede o foco. False = o sistema negou e não se deve tocar. */
    fun request(currentVolume: Float): Boolean {
        if (hasFocus) return true
        volumeBeforeDuck = currentVolume

        val atributos = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()
        val pedido = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(atributos)
            .setOnAudioFocusChangeListener(listener)
            .setWillPauseWhenDucked(false)
            .build()
        focusRequest = pedido
        val resultado = audioManager.requestAudioFocus(pedido)

        hasFocus = resultado == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        Log.d(TAG, if (hasFocus) "foco concedido" else "foco negado ($resultado)")
        return hasFocus
    }

    /** Devolve o foco. Chamar ao parar de vez, não ao pausar. */
    fun abandon() {
        if (!hasFocus) return
        focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        focusRequest = null
        hasFocus = false
        wasPlayingBeforeLoss = false
    }
}
