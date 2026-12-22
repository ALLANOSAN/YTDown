package com.example.ytdown.core.audio

import android.util.Log
import javax.inject.Inject
import javax.inject.Singleton

/** Ponto único das ações de reprodução: UI, MediaSession, notificação e Bluetooth passam por aqui. */
@Singleton
class PlaybackActionDispatcherImpl @Inject constructor(
    private val controller: PlaybackController,
    private val engine: BassPlaybackEngine
) {

    companion object {
        private const val TAG = "PlaybackActionDispatcher"

        /** BASS_ATTRIB_VOL espera 0..1; fora disso o comportamento é indefinido. */
        fun coerceVolume(volume: Float): Float =
            if (volume.isNaN()) 0f else volume.coerceIn(0f, 1f)
    }

    /**
     * Volume vindo da sessão de mídia (Now Bar, Bluetooth, mute do sistema). Precisa passar pelo
     * engine: `updateVolume` só mexe no StateFlow e o BASS só o relê ao criar stream.
     */
    fun setVolume(volume: Float) = engine.setVolume(coerceVolume(volume))

    fun play() {
        if (engine.hasLoadedTrack() && controller.isPlaying) return
        resume()
    }

    /**
     * Retoma o canal carregado; se o resume falhar (canal stale após o Bluetooth cair na pausa longa)
     * recria o stream na posição salva. Sem canal nenhum, recria do zero.
     */
    fun resume() {
        val track = controller.currentTrack
        when {
            engine.hasLoadedTrack() -> if (!engine.resume()) track?.let { engine.play(it, controller.positionMs) }
            track != null -> engine.play(track)
            else -> Log.w(TAG, "resume() called but no track available")
        }
    }

    fun pause() = engine.pause()

    fun playPause() = if (controller.isPlaying) pause() else resume()

    fun next() = controller.playNext()

    fun previous() = controller.playPrevious()

    fun rewind() = engine.seekTo((controller.positionMs - 10000).coerceAtLeast(0))

    fun forward() = engine.seekTo((controller.positionMs + 10000).coerceAtMost(controller.durationMs))

    fun seekTo(positionMs: Long) = engine.seekTo(positionMs)

    fun toggleShuffle() = controller.updateShuffle(!controller.uiState.value.isShuffleEnabled)

    fun toggleRepeatMode() = controller.updateRepeatMode((controller.uiState.value.repeatMode + 1) % 3)
}
