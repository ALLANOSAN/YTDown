package com.example.ytdown.core.audio

import android.content.ComponentName
import android.content.Context
import android.util.Log
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.example.ytdown.core.domain.DownloadItemEntity
import com.example.ytdown.core.infrastructure.MediaPlaybackService
import com.example.ytdown.utils.LocalLogger
import com.google.common.util.concurrent.MoreExecutors
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.Objects
import javax.inject.Inject
import javax.inject.Singleton

/** ÚNICA fonte de verdade para o estado do player. */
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
    // Array compara por conteúdo; o data class padrão compararia a referência.
    override fun equals(other: Any?): Boolean = this === other ||
        other is PlaybackUiState && isPlaying == other.isPlaying && isBuffering == other.isBuffering &&
        currentTrack == other.currentTrack && positionMs == other.positionMs &&
        durationMs == other.durationMs && volume == other.volume &&
        repeatMode == other.repeatMode && isShuffleEnabled == other.isShuffleEnabled &&
        errorMessage == other.errorMessage && spectrumData.contentEquals(other.spectrumData)

    override fun hashCode(): Int = 31 * Objects.hash(
        isPlaying, isBuffering, currentTrack, positionMs, durationMs,
        volume, repeatMode, isShuffleEnabled, errorMessage
    ) + spectrumData.contentHashCode()
}

/**
 * Fonte única de verdade do estado de reprodução.
 *
 * Fluxo Media3: o MediaPlaybackService cria a MediaSession com o BassMediaSessionAdapter; aqui um
 * MediaController se conecta a ele e o Media3 inicia o serviço e a notificação sozinho.
 * NÃO usar startService()/startForegroundService() manualmente.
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
     * Contexto da playlist corrente, para quem persiste a sessão. A UI toca por aqui, então este é
     * o único ponto por onde toda troca de faixa realmente passa.
     */
    data class PlaylistContext(val trackIds: List<String>, val index: Int)

    private val _playlistContext = MutableStateFlow(PlaylistContext(emptyList(), -1))
    val playlistContext: StateFlow<PlaylistContext> = _playlistContext.asStateFlow()

    private fun publishPlaylistContext() {
        _playlistContext.value = PlaylistContext(playlist.map { it.id }, currentIndex)
    }

    private var mediaController: MediaController? = null
    private var controllerConnected = false

    /** O MediaController só serve depois de conectado ao serviço. */
    private val connectedController: MediaController?
        get() = mediaController?.takeIf { controllerConnected }

    init {
        connectMediaController()
    }

    private fun connectMediaController() {
        try {
            val sessionToken = SessionToken(context, ComponentName(context, MediaPlaybackService::class.java))
            val controllerFuture = MediaController.Builder(context, sessionToken)
                .setListener(object : MediaController.Listener {
                    override fun onDisconnected(controller: MediaController) {
                        Log.w(TAG, "MediaController desconectado do service")
                        this@PlaybackController.mediaController = null
                        controllerConnected = false
                    }
                })
                .buildAsync()
            controllerFuture.addListener({
                try {
                    mediaController = controllerFuture.get()
                    controllerConnected = true
                } catch (e: Exception) {
                    LocalLogger.error("Falha ao obter MediaController: ${e.message}", tag = TAG)
                }
            }, MoreExecutors.directExecutor())
        } catch (e: Exception) {
            LocalLogger.error("Erro ao conectar MediaController: ${e.message}", tag = TAG)
        }
    }

    fun updateState(transform: (PlaybackUiState) -> PlaybackUiState) = _uiState.update(transform)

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

    fun playTrack(track: DownloadItemEntity) = playPlaylist(listOf(track), 0)

    fun playPlaylist(tracks: List<DownloadItemEntity>, startIndex: Int = 0) {
        if (tracks.isEmpty()) return
        loadPlaylist(tracks, startIndex)
        engineProvider.get().play(tracks[startIndex])
        // Avisa o Media3 para a notificação aparecer
        connectedController?.run {
            setMediaItems(tracks.map { it.paraMediaItem() }, startIndex, 0L)
            prepare()
            play()
        }
    }

    /** Restaura a playlist e posiciona a engine, SEM autoplay (estado após reiniciar o app). */
    fun restorePlaylist(tracks: List<DownloadItemEntity>, startIndex: Int = 0, positionMs: Long = 0L) {
        if (tracks.isEmpty()) return
        loadPlaylist(tracks, startIndex)
        engineProvider.get().prepare(tracks[startIndex], positionMs)
        connectedController?.run {
            setMediaItems(tracks.map { it.paraMediaItem() }, startIndex, positionMs)
            prepare() // sem play(): não dar autoplay
        }
    }

    /** Troca a playlist aqui e no adapter do Media3 (notificação, metadados). */
    private fun loadPlaylist(tracks: List<DownloadItemEntity>, startIndex: Int) {
        playlist = tracks
        currentIndex = startIndex
        reiniciarAleatorio()
        publishPlaylistContext()
        bassAdapterProvider.get().setPlaylistFromEntities(tracks)
    }

    // Aleatório: a próxima faixa é sorteada entre as que ainda não tocaram nesta rodada, e o
    // "anterior" volta pelo histórico do que realmente tocou (antes o botão só mudava o ícone).
    private val historico = ArrayDeque<Int>()
    private val tocadasNoAleatorio = mutableSetOf<Int>()
    private val sorteio = kotlin.random.Random.Default

    private fun reiniciarAleatorio() {
        historico.clear()
        tocadasNoAleatorio.clear()
        if (currentIndex >= 0) tocadasNoAleatorio.add(currentIndex)
    }

    /** Índice da próxima faixa, ou null quando a lista acabou e não é para [recomecar] (repetir tudo ou pulo manual). */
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
        tocarIndice(proximoIndice(recomecar = true) ?: return)
    }

    fun playPrevious() {
        if (playlist.isEmpty()) return
        currentIndex = when {
            _uiState.value.isShuffleEnabled && historico.isNotEmpty() -> historico.removeLast()
            currentIndex > 0 -> currentIndex - 1
            else -> playlist.size - 1
        }
        publishPlaylistContext()
        engineProvider.get().play(playlist[currentIndex])
    }

    fun togglePlayPause() {
        val controller = connectedController
        if (controller != null) {
            if (_uiState.value.isPlaying) controller.pause() else controller.play()
            return
        }
        val engine = engineProvider.get()
        if (_uiState.value.isPlaying) return engine.pause()
        val track = currentTrack
        val savedPos = _uiState.value.positionMs
        when {
            // Resume falhou (canal stale): recria o stream e retoma na posição
            engine.hasLoadedTrack() -> if (!engine.resume()) track?.let { engine.play(it, savedPos) }
            // Canal perdido completamente: recria do zero
            track != null -> engine.play(track, savedPos)
            else -> Log.w(TAG, "togglePlayPause(): no track available")
        }
    }

    fun seekTo(positionMs: Long) {
        connectedController?.seekTo(positionMs) ?: engineProvider.get().seekTo(positionMs)
    }

    /**
     * Fim natural da música (BASS_SYNC_END). Decide a próxima pelo repeatMode SEM passar pelo
     * MediaController (evita reentrância no adapter).
     */
    fun onTrackEnded() {
        if (playlist.isEmpty()) return
        val mode = uiState.value.repeatMode
        // Repeat ONE (2) repete a mesma
        if (mode == 2) return engineProvider.get().play(playlist[currentIndex])
        // Repeat ALL (1) recomeça a lista; OFF (0) segue até a última e para (antes parava no fim de CADA música).
        val proximo = proximoIndice(recomecar = mode == 1)
        if (proximo != null) {
            tocarIndice(proximo)
        } else {
            // Só aqui o foco de áudio é devolvido: entre faixas ele fica.
            engineProvider.get().stop()
        }
    }

    val currentTrack: DownloadItemEntity? get() = _uiState.value.currentTrack
    val isPlaying: Boolean get() = _uiState.value.isPlaying
    val positionMs: Long get() = _uiState.value.positionMs
    val durationMs: Long get() = _uiState.value.durationMs
}
