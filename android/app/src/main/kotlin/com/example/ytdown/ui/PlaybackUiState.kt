package com.example.ytdown.ui

import com.example.ytdown.core.artwork.ArtworkMode
import com.example.ytdown.core.domain.DownloadItemEntity

/** Estado visual do player: fonte única para tela cheia, MiniPlayer e notificação. */
data class PlaybackUiState(
    val currentTrack: DownloadItemEntity? = null,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val currentPositionMs: Long = 0,
    val durationMs: Long = 0,
    val isShuffleEnabled: Boolean = false,
    val repeatMode: Int = 0, // 0: off, 1: all, 2: one
    val spectrumData: FloatArray = FloatArray(64),
    val artworkMode: ArtworkMode = ArtworkMode.ALBUM,
) {
    // O equals gerado compara o FloatArray por referência; aqui compara o conteúdo
    private fun semEspectro() = listOf(
        currentTrack, isPlaying, isBuffering, currentPositionMs, durationMs, isShuffleEnabled, repeatMode, artworkMode,
    )

    override fun equals(other: Any?): Boolean = this === other ||
        (other is PlaybackUiState && semEspectro() == other.semEspectro() && spectrumData.contentEquals(other.spectrumData))

    override fun hashCode(): Int = 31 * semEspectro().hashCode() + spectrumData.contentHashCode()
}
