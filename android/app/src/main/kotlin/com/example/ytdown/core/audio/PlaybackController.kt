package com.example.ytdown.core.audio

import android.content.ComponentName
import android.content.Context
import android.util.Log
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.example.ytdown.core.domain.DownloadItemEntity
import com.example.ytdown.core.infrastructure.MediaPlaybackService
import com.google.common.util.concurrent.MoreExecutors
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.apply
import kotlin.collections.map
import com.example.ytdown.utils.LocalLogger

/**
 * PlaybackUiState - ÚNICA fonte de verdade para o estado do player.
 */
data class PlaybackUiState(
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val currentTrack: DownloadItemEntity? = null,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val volume: Float = 1.0f,
    val repeatMode: Int = 0,
    val isShuffleEnabled: Boolean = false,
    val errorMessage: String? = null,
    val spectrumData: FloatArray = FloatArray(64)
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PlaybackUiState) return false
        return isPlaying == other.isPlaying && isBuffering == other.isBuffering &&
                currentTrack == other.currentTrack && positionMs == other.positionMs &&
                durationMs == other.durationMs && volume == other.volume &&
                repeatMode == other.repeatMode && isShuffleEnabled == other.isShuffleEnabled &&
                errorMessage == other.errorMessage && spectrumData.contentEquals(other.spectrumData)
    }

    override fun hashCode(): Int {
        var result = isPlaying.hashCode()
        result = 31 * result + isBuffering.hashCode()
        result = 31 * result + (currentTrack?.hashCode() ?: 0)
        result = 31 * result + positionMs.hashCode()
        result = 31 * result + durationMs.hashCode()
        result = 31 * result + volume.hashCode()
        result = 31 * result + repeatMode.hashCode()
        result = 31 * result + isShuffleEnabled.hashCode()
        result = 31 * result + (errorMessage?.hashCode() ?: 0)
        result = 31 * result + spectrumData.contentHashCode()
        return result
    }
}

/**
 * PlaybackController - SINGLE SOURCE OF TRUTH para todo o estado de reprodução.
 *
 * FLUXO CORRETO DO MEDIA3:
 * 1. MediaPlaybackService.onCreate() cria MediaSession com BassMediaSessionAdapter
 * 2. PlaybackController.connectMediaController() cria MediaController que se conecta ao serviço
 * 3. playPlaylist() alimenta o adapter e usa MediaController.play()
 * 4. Media3 inicia o serviço e mostra notificação AUTOMATICAMENTE
 * 5. BassMediaSessionAdapter.play() → actionDispatcher → BASS engine
 *
 * NÃO usar startService() ou startForegroundService() manualmente!
 */
@Singleton
class PlaybackController @Inject constructor(
    private val engineProvider: javax.inject.Provider<BassPlaybackEngine>,
    private val bassAdapterProvider: dagger.Lazy<BassMediaSessionAdapter>,
    @param:ApplicationContext private val context: Context
) {

    companion object {
        private const val TAG = "PlaybackController"
    }

    private val _uiState = MutableStateFlow(PlaybackUiState())
    val uiState: StateFlow<PlaybackUiState> = _uiState.asStateFlow()

    private var playlist: List<DownloadItemEntity> = emptyList()
    private var currentIndex: Int = -1

    /**
     * Contexto da playlist corrente, para quem precisa persistir a sessao.
     * A UI toca por aqui (PlaybackViewModel -> PlaybackController), entao este e
     * o unico ponto por onde toda troca de faixa realmente passa.
     */
    data class PlaylistContext(val trackIds: List<String>, val index: Int)

    private val _playlistContext = MutableStateFlow(PlaylistContext(emptyList(), -1))
    val playlistContext: StateFlow<PlaylistContext> = _playlistContext.asStateFlow()

    private fun publishPlaylistContext() {
        _playlistContext.value = PlaylistContext(playlist.map { it.id }, currentIndex)
    }

    // MediaController - conecta ao MediaPlaybackService via Media3
    private var mediaController: MediaController? = null
    private var controllerConnected = false

    init {
        LocalLogger.debug("CONTROLLER CREATED - connecting MediaController", tag = TAG)
        connectMediaController()
    }

    /**
     * Conecta ao MediaPlaybackService via MediaController (modo correto do Media3).
     * Quando o MediaController se conecta, o Media3 inicia o serviço automaticamente.
     */
    private fun connectMediaController() {
        try {
            val sessionToken = SessionToken(
                context,
                ComponentName(context, MediaPlaybackService::class.java)
            )
            val controllerFuture = MediaController.Builder(context, sessionToken)
                .setListener(object : MediaController.Listener {
                    override fun onDisconnected(controller: MediaController) {
                        Log.w(TAG, "⚠️ MediaController desconectado do service")
                        this@PlaybackController.mediaController = null
                        controllerConnected = false
                    }
                })
                .buildAsync()
            controllerFuture.addListener({
                try {
                    val controller = controllerFuture.get()
                    mediaController = controller
                    controllerConnected = true
                    Log.d(TAG, "✅ MediaController conectado ao MediaPlaybackService")
                } catch (e: Exception) {
                    LocalLogger.error("❌ Falha ao obter MediaController: ${e.message}", tag = TAG)
                }
            }, MoreExecutors.directExecutor())
        } catch (e: Exception) {
            LocalLogger.error("❌ Erro ao conectar MediaController: ${e.message}", tag = TAG)
        }
    }

    fun updateState(transform: (PlaybackUiState) -> PlaybackUiState) {
        _uiState.update(transform)
    }

    // ========== Métodos de Atualização ==========

    fun updatePlaying(isPlaying: Boolean) = updateState { it.copy(isPlaying = isPlaying) }
    fun updateTrack(track: DownloadItemEntity?) = updateState { it.copy(currentTrack = track) }
    fun updatePosition(posMs: Long) = updateState { it.copy(positionMs = posMs) }
    fun updateDuration(durMs: Long) = updateState { it.copy(durationMs = durMs) }
    fun updateBuffering(isBuffering: Boolean) = updateState { it.copy(isBuffering = isBuffering) }
    fun updateVolume(volume: Float) = updateState { it.copy(volume = volume) }
    fun updateRepeatMode(mode: Int) = updateState { it.copy(repeatMode = mode) }
    fun updateShuffle(enabled: Boolean) = updateState { it.copy(isShuffleEnabled = enabled) }
    fun updateSpectrum(data: FloatArray) = updateState { it.copy(spectrumData = data) }
    fun setError(message: String?) = updateState { it.copy(errorMessage = message) }

    // ========== Playback Commands (via MediaController) ==========

    fun playTrack(track: DownloadItemEntity) {
        playPlaylist(listOf(track), 0)
    }

    fun playPlaylist(tracks: List<DownloadItemEntity>, startIndex: Int = 0) {
        if (tracks.isEmpty()) return

        this.playlist = tracks
        this.currentIndex = startIndex
        reiniciarAleatorio()
        publishPlaylistContext()

        val adapter = bassAdapterProvider.get()

        // 1. Alimentar Media3 com a playlist (para notificação, metadata, etc.)
        adapter.setPlaylistFromEntities(tracks)

        // 2. Carregar e tocar no BASS engine
        engineProvider.get().play(tracks[startIndex])
        Log.d(TAG, "▶️ playPlaylist: ${tracks[startIndex].title}")

        // 3. Notificar Media3 via MediaController (para que a notificação apareça)
        val controller = mediaController
        if (controller != null && controllerConnected) {
            val mediaItems = tracks.map { it.toMedia3Item() }
            controller.setMediaItems(mediaItems, startIndex, 0L)
            controller.prepare()
            controller.play()
        }
    }

    /**
     * Restaura uma playlist e posiciona a engine para tocar, mas NÃO inicia a reprodução.
     * Útil para restaurar o estado após o app ser reiniciado.
     */
    fun restorePlaylist(tracks: List<DownloadItemEntity>, startIndex: Int = 0, positionMs: Long = 0L) {
        if (tracks.isEmpty()) return

        this.playlist = tracks
        this.currentIndex = startIndex
        reiniciarAleatorio()
        publishPlaylistContext()

        val adapter = bassAdapterProvider.get()

        // 1. Alimentar Media3 com a playlist
        adapter.setPlaylistFromEntities(tracks)

        // 2. Preparar o BASS engine na música e posição, SEM autoplay
        engineProvider.get().prepare(tracks[startIndex], positionMs)
        Log.d(TAG, "⏸️ restorePlaylist: ${tracks[startIndex].title} at $positionMs ms")

        // 3. Notificar Media3 via MediaController SEM autoplay
        val controller = mediaController
        if (controller != null && controllerConnected) {
            val mediaItems = tracks.map { it.toMedia3Item() }
            controller.setMediaItems(mediaItems, startIndex, positionMs)
            controller.prepare()
            // NÃO chamamos controller.play() aqui para não dar autoplay
        }
    }

    // Aleatorio: o botao so mudava o icone, nada aqui olhava o estado. Agora a
    // proxima faixa e sorteada entre as que ainda nao tocaram nesta rodada, e
    // o "anterior" volta pelo historico do que realmente tocou.
    private val historico = ArrayDeque<Int>()
    private val tocadasNoAleatorio = mutableSetOf<Int>()
    private val sorteio = kotlin.random.Random.Default

    private fun reiniciarAleatorio() {
        historico.clear()
        tocadasNoAleatorio.clear()
        if (currentIndex >= 0) tocadasNoAleatorio.add(currentIndex)
    }

    /**
     * Indice da proxima faixa, ou null quando a lista acabou e nao e para
     * recomecar ([recomecar] = repetir tudo ou pulo manual).
     */
    internal fun proximoIndice(recomecar: Boolean): Int? {
        if (playlist.isEmpty()) return null
        if (_uiState.value.isShuffleEnabled && playlist.size > 1) {
            var restantes = playlist.indices.filter { it !in tocadasNoAleatorio && it != currentIndex }
            if (restantes.isEmpty()) {
                if (!recomecar) return null
                tocadasNoAleatorio.clear()
                restantes = playlist.indices.filter { it != currentIndex }
            }
            return restantes[sorteio.nextInt(restantes.size)]
        }
        val proximo = currentIndex + 1
        return when {
            proximo < playlist.size -> proximo
            recomecar -> 0
            else -> null
        }
    }

    private fun tocarIndice(indice: Int) {
        if (currentIndex >= 0 && currentIndex != indice) historico.addLast(currentIndex)
        while (historico.size > 200) historico.removeFirst()
        currentIndex = indice
        tocadasNoAleatorio.add(indice)
        publishPlaylistContext()
        engineProvider.get().play(playlist[indice])
    }

    fun playNext() {
        val indice = proximoIndice(recomecar = true) ?: return
        tocarIndice(indice)
        Log.d(TAG, "▶️ playNext: ${playlist[indice].title}")
    }

    fun playPrevious() {
        if (playlist.isEmpty()) return
        val anterior = if (_uiState.value.isShuffleEnabled && historico.isNotEmpty()) {
            historico.removeLast()
        } else if (currentIndex > 0) currentIndex - 1 else playlist.size - 1
        currentIndex = anterior
        publishPlaylistContext()
        val track = playlist[currentIndex]
        engineProvider.get().play(track)
        Log.d(TAG, "⏮️ playPrevious: ${track.title}")
    }

    fun togglePlayPause() {
        val controller = mediaController
        if (controller != null && controllerConnected) {
            if (_uiState.value.isPlaying) controller.pause() else controller.play()
        } else {
            val engine = engineProvider.get()
            if (_uiState.value.isPlaying) {
                engine.pause()
            } else {
                val track = currentTrack
                val savedPos = _uiState.value.positionMs
                if (engine.hasLoadedTrack()) {
                    if (!engine.resume()) {
                        // Resume falhou (canal stale) — fallback recria stream e retoma na posição
                        Log.d(TAG, "togglePlayPause(): resume failed, recreating stream")
                        track?.let { engine.play(it, savedPos) }
                    }
                } else if (track != null) {
                    // Canal perdido completamente — recriar do zero
                    Log.d(TAG, "togglePlayPause(): no active channel, creating fresh stream")
                    engine.play(track, savedPos)
                } else {
                    Log.w(TAG, "togglePlayPause(): no track available")
                }
            }
        }
    }

    fun seekTo(positionMs: Long) {
        val controller = mediaController
        if (controller != null && controllerConnected) {
            controller.seekTo(positionMs)
        } else {
            engineProvider.get().seekTo(positionMs)
        }
    }

    // ========== Conversão para MediaItem do Media3 ==========

    private fun DownloadItemEntity.toMedia3Item(): MediaItem {
        val metadataBuilder = MediaMetadata.Builder()
            .setTitle(title)
            .setArtist(artist)
            .setAlbumTitle(album)

        // Adicionar artwork se disponível (mesma lógica de BassMediaSessionAdapter.toMediaItem)
        albumArtPath?.let { path ->
            try {
                val uri = if (path.startsWith("http") || path.startsWith("content://")) {
                    android.net.Uri.parse(path)
                } else {
                    android.net.Uri.fromFile(java.io.File(path))
                }
                metadataBuilder.setArtworkUri(uri)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to set artwork URI in toMedia3Item: ${e.message}")
            }
        }

        return MediaItem.Builder()
            .setMediaId(id)
            .setUri(outputPath)
            .setMediaMetadata(metadataBuilder.build())
            .build()
    }

    /**
     * Chamado quando a música termina naturalmente (BASS_SYNC_END).
     * Decide o que tocar em seguida baseado no repeatMode, SEM passar pelo MediaController
     * (evita reentrância no adapter).
     */
    fun onTrackEnded() {
        if (playlist.isEmpty()) return
        val mode = uiState.value.repeatMode
        Log.d(TAG, "onTrackEnded() called, repeatMode=$mode, currentIndex=$currentIndex, playlist.size=${playlist.size}")
        when (mode) {
            2 -> {
                // Repeat ONE: toca a mesma de novo
                engineProvider.get().play(playlist[currentIndex])
            }
            else -> {
                // Repeat ALL (1) recomeca a lista; OFF (0) segue ate a ultima e
                // para. Antes o OFF parava no fim de CADA musica.
                val proximo = proximoIndice(recomecar = mode == 1)
                if (proximo != null) {
                    tocarIndice(proximo)
                } else {
                    Log.d(TAG, "Fim da lista — reprodução parada")
                    // So aqui o foco de audio e devolvido: entre faixas ele fica.
                    engineProvider.get().stop()
                }
            }
        }
    }

    // ========== Métodos de Acesso ==========

    val currentTrack: DownloadItemEntity?
        get() = _uiState.value.currentTrack

    val isPlaying: Boolean
        get() = _uiState.value.isPlaying

    val positionMs: Long
        get() = _uiState.value.positionMs

    val durationMs: Long
        get() = _uiState.value.durationMs
}
