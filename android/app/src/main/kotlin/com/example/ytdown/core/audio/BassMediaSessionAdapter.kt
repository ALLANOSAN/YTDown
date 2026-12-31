package com.example.ytdown.core.audio

import android.content.Context
import android.net.Uri
import android.os.Looper
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.*
import androidx.media3.common.util.UnstableApi
import com.example.ytdown.core.artwork.ArtworkMode
import com.example.ytdown.core.artwork.ArtworkRotationController
import com.example.ytdown.core.artwork.capa
import com.example.ytdown.core.artwork.lerCapaEmbutida
import com.example.ytdown.core.domain.DownloadItemEntity
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.combine
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Conecta o BASS à interface Player do Media3 (MediaSession, notificação, Now Bar do Android 16).
 *
 * @OptIn e não @UnstableApi: o segundo marcaria a classe como instável e a exigência cascatearia
 * para todo consumidor (AppModule etc.). Mesmo padrão do MediaPlaybackService.
 */
@OptIn(UnstableApi::class)
@Singleton
class BassMediaSessionAdapter @Inject constructor(
    private val playbackController: PlaybackController,
    private val actionDispatcher: PlaybackActionDispatcherImpl,
    private val rotationController: ArtworkRotationController,
    @param:ApplicationContext private val context: Context
) : SimpleBasePlayer(Looper.getMainLooper()) {

    private var mediaItems = mutableListOf<MediaItem>()
    private var currentIndex = 0
    private var playWhenReady = false
    private var positionUpdateJob: Job? = null
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    // Guardas para não reconstruir o MediaItem nem chamar invalidateState 20x/s a cada emissão de espectro
    private var lastArtworkPath: String? = null
    private var lastIsPlaying = false
    private var lastTrackId: String? = null

    init {
        // Estado + rotação de artwork mantêm a tela de bloqueio / Now Bar atualizadas
        scope.launch {
            combine(playbackController.uiState, rotationController.artworkMode) { state, mode ->
                val artworkPath = when (mode) {
                    ArtworkMode.ARTIST -> state.currentTrack?.artistArtPath
                    ArtworkMode.ALBUM -> state.currentTrack?.albumArtPath
                }
                artworkPath to state
            }.collect { (artworkPath, state) ->
                val trackChanged = state.currentTrack?.id != lastTrackId
                val playingChanged = state.isPlaying != lastIsPlaying
                val artworkChanged = artworkPath != lastArtworkPath
                if (!trackChanged && !playingChanged && !artworkChanged) return@collect

                lastTrackId = state.currentTrack?.id
                lastIsPlaying = state.isPlaying
                playWhenReady = state.isPlaying
                state.currentTrack?.let { track ->
                    val idx = mediaItems.indexOfFirst { it.mediaId == track.id }
                    if (idx >= 0) currentIndex = idx
                }
                if (trackChanged || artworkChanged) {
                    lastArtworkPath = artworkPath
                    // Capa do album: a do proprio arquivo; o cache (artworkPath) e o plano B.
                    val audio = state.currentTrack
                        ?.takeIf { artworkPath == it.albumArtPath }
                        ?.capa()?.audio
                    val embutida = audio?.let { withContext(Dispatchers.IO) { lerCapaEmbutida(context, it) } }
                    updateCurrentArtwork(artworkPath, embutida)
                }
                invalidateState()
            }
        }
    }

    override fun getState(): State {
        val state = playbackController.uiState.value
        val duration = if (state.durationMs > 0) state.durationMs else C.TIME_UNSET
        val playbackState = when {
            state.isBuffering -> STATE_BUFFERING
            state.currentTrack != null -> STATE_READY
            else -> STATE_IDLE
        }
        return State.Builder()
            .setAvailableCommands(AVAILABLE_COMMANDS)
            .setPlaybackState(playbackState)
            .setPlayWhenReady(playWhenReady, PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setCurrentMediaItemIndex(currentIndex)
            .setContentPositionMs(state.positionMs)
            .setPlaylist(
                mediaItems.mapIndexed { i, item ->
                    MediaItemData.Builder(item.mediaId.ifEmpty { i.toString() })
                        .setMediaItem(item)
                        .setDurationUs(if (i == currentIndex && duration != C.TIME_UNSET) duration * 1000L else C.TIME_UNSET)
                        .setIsPlaceholder(false)
                        .build()
                }
            )
            .build()
    }

    private inline fun done(action: () -> Unit): ListenableFuture<*> {
        action()
        return Futures.immediateVoidFuture()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> = done {
        if (playWhenReady) actionDispatcher.play() else actionDispatcher.pause()
        this.playWhenReady = playWhenReady
        if (playWhenReady) startPositionPolling() else stopPositionPolling()
    }

    override fun handleSetMediaItems(
        mediaItems: List<MediaItem>,
        startIndex: Int,
        startPositionMs: Long
    ): ListenableFuture<*> = done {
        this.mediaItems.clear()
        this.mediaItems.addAll(mediaItems)
        currentIndex = startIndex.coerceIn(0, (mediaItems.size - 1).coerceAtLeast(0))
    }

    override fun handleAddMediaItems(index: Int, mediaItems: List<MediaItem>): ListenableFuture<*> = done {
        val insertAt = index.coerceIn(0, this.mediaItems.size)
        this.mediaItems.addAll(insertAt, mediaItems)
        if (insertAt <= currentIndex) currentIndex += mediaItems.size
    }

    override fun handleRemoveMediaItems(fromIndex: Int, toIndex: Int): ListenableFuture<*> = done {
        mediaItems.subList(fromIndex.coerceAtLeast(0), toIndex.coerceAtMost(mediaItems.size)).clear()
        when {
            mediaItems.isEmpty() -> currentIndex = 0
            currentIndex >= mediaItems.size -> currentIndex = mediaItems.size - 1
        }
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> = done {
        if (mediaItemIndex != currentIndex && mediaItemIndex in mediaItems.indices) {
            val oldIndex = currentIndex
            currentIndex = mediaItemIndex
            if (mediaItemIndex > oldIndex) actionDispatcher.next() else actionDispatcher.previous()
        } else {
            actionDispatcher.seekTo(positionMs.coerceAtLeast(0L))
        }
    }

    override fun handleSetRepeatMode(repeatMode: Int): ListenableFuture<*> = done { actionDispatcher.toggleRepeatMode() }

    override fun handleSetShuffleModeEnabled(shuffleModeEnabled: Boolean): ListenableFuture<*> =
        done { actionDispatcher.toggleShuffle() }

    override fun handleStop(): ListenableFuture<*> = done {
        actionDispatcher.pause()
        playWhenReady = false
        stopPositionPolling()
    }

    // NÃO cancelar o scope: o adapter é @Singleton e volta a ser usado quando o serviço é recriado;
    // com o scope cancelado o combine morre de vez e o player para de funcionar.
    override fun handleRelease(): ListenableFuture<*> = done {
        stopPositionPolling()
        playWhenReady = false
        currentIndex = 0
        mediaItems.clear()
        lastArtworkPath = null
    }

    // BASS não suporta mudar velocidade/tom via Media3
    override fun handleSetPlaybackParameters(playbackParameters: PlaybackParameters): ListenableFuture<*> = done {}

    /**
     * Sobrecarga com `volumeOperationType` (a de um argumento está deprecada). O tipo é ignorado: o
     * Media3 já resolve o float (mute = 0f, unmute = volume guardado) — verificado no bytecode do
     * SimpleBasePlayer 1.11.0. Vai pelo dispatcher porque `updateVolume` só mexe no StateFlow e o
     * BASS não o releria com música tocando.
     */
    override fun handleSetVolume(volume: Float, volumeOperationType: Int): ListenableFuture<*> =
        done { actionDispatcher.setVolume(volume) }

    private fun startPositionPolling() {
        stopPositionPolling()
        positionUpdateJob = scope.launch {
            while (isActive) {
                delay(500)
                invalidateState()
            }
        }
    }

    private fun stopPositionPolling() {
        positionUpdateJob?.cancel()
        positionUpdateJob = null
    }

    fun setPlaylistFromEntities(tracks: List<DownloadItemEntity>) {
        mediaItems.clear()
        mediaItems.addAll(tracks.map { it.paraMediaItem() })
        // A lista trocou: sem zerar, getState() montava currentMediaItemIndex >= playlist.size() e o
        // SimpleBasePlayer lançava IllegalArgumentException (crash ao tocar um grupo de 1 faixa).
        currentIndex = 0
        invalidateState()
    }

    /** Troca o artwork do MediaItem atual para a tela de bloqueio e a Now Bar seguirem a rotação álbum↔banda. */
    private fun updateCurrentArtwork(artworkPath: String?, embutida: ByteArray?) {
        if (currentIndex !in mediaItems.indices) return
        val currentItem = mediaItems[currentIndex]
        val newMetadata = currentItem.mediaMetadata.buildUpon()
        newMetadata.setArtworkData(null, null)
        if (embutida != null) {
            newMetadata.setArtworkData(embutida, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
            newMetadata.setArtworkUri(null)
        } else if (!artworkPath.isNullOrBlank()) {
            try {
                val isUri = artworkPath.startsWith("http") || artworkPath.startsWith("content://")
                newMetadata.setArtworkUri(if (isUri) Uri.parse(artworkPath) else Uri.fromFile(File(artworkPath)))
            } catch (e: Exception) {
                Log.w("BassAdapter", "Failed to update artwork URI: ${e.message}")
            }
        } else {
            newMetadata.setArtworkUri(null)
        }
        mediaItems[currentIndex] = currentItem.buildUpon().setMediaMetadata(newMetadata.build()).build()
    }

    companion object {
        private val AVAILABLE_COMMANDS: Player.Commands = Player.Commands.Builder()
            .addAll(
                Player.COMMAND_PLAY_PAUSE,
                Player.COMMAND_STOP,
                Player.COMMAND_SEEK_TO_DEFAULT_POSITION,
                Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
                Player.COMMAND_SEEK_TO_MEDIA_ITEM,
                Player.COMMAND_SEEK_TO_NEXT,
                Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                Player.COMMAND_SEEK_TO_PREVIOUS,
                Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
                Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
                Player.COMMAND_GET_TIMELINE,
                Player.COMMAND_GET_METADATA,
                Player.COMMAND_SET_MEDIA_ITEM,
                Player.COMMAND_CHANGE_MEDIA_ITEMS,
                Player.COMMAND_SET_REPEAT_MODE,
                Player.COMMAND_SET_SHUFFLE_MODE,
                Player.COMMAND_GET_AUDIO_ATTRIBUTES,
                Player.COMMAND_RELEASE,
            ).build()
    }
}
