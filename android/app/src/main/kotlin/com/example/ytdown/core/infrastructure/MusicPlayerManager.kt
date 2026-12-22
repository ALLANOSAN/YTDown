package com.example.ytdown.core.infrastructure

import android.content.Context
import com.example.ytdown.core.audio.BassPlaybackEngine
import com.example.ytdown.core.audio.PlaybackController
import com.example.ytdown.core.infrastructure.persistence.DownloadDao
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

private const val PREFS_NAME = "player_state"
private const val KEY_TRACK_ID = "last_track_id"
private const val KEY_POSITION_MS = "last_position_ms"
private const val KEY_PLAYLIST_IDS = "playlist_ids"
private const val KEY_PLAYLIST_INDEX = "playlist_index"
private const val KEY_REPEAT_MODE = "repeat_mode"
private const val KEY_SHUFFLE_ENABLED = "shuffle_enabled"

/**
 * Persiste a sessão do player (faixa, posição, playlist, repetir/aleatório) e a restaura na
 * abertura do app. O estado em si vem do [PlaybackController].
 */
@Singleton
class MusicPlayerManager
@Inject
constructor(
    private val player: BassPlaybackEngine,
    private val controller: PlaybackController,
    private val downloadDao: DownloadDao,
    // Sem uso: só o playPlaylist() daqui (que não tinha chamadores) o usava. Mantido pela assinatura do teste.
    @Suppress("unused") private val metadataService: MetadataService,
    @param:ApplicationContext private val context: Context
) {
    private val uiState = controller.uiState
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private val prefs by lazy { context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }
    private var positionSaveJob: Job? = null

    fun destroy() {
        positionSaveJob?.cancel()
        saveCurrentPositionNow()
        scope.cancel()
        player.stop()
    }

    init {
        scope.launch {
            uiState.collect { state ->
                if (state.isPlaying) startPositionSaveLoop() else stopPositionSaveLoop()
                prefs.edit()
                    .putInt(KEY_REPEAT_MODE, state.repeatMode)
                    .putBoolean(KEY_SHUFFLE_ENABLED, state.isShuffleEnabled)
                    .apply()
            }
        }

        // A UI toca por PlaybackViewModel -> PlaybackController; sem observar o contexto dele,
        // playlist_ids nunca era gravado e restorePlaybackState() retornava na primeira linha.
        scope.launch {
            controller.playlistContext.collect { ctx -> savePlaylistIds(ctx.trackIds, ctx.index) }
        }

        // Repetir/aleatório já, para sobreviverem ao cold start; playlist e posição depois das dependências.
        restorePlaybackModes()
        scope.launch {
            delay(500)
            if (uiState.value.currentTrack == null) restorePlaybackState()
        }
    }

    private fun startPositionSaveLoop() {
        positionSaveJob?.cancel()
        positionSaveJob = scope.launch {
            while (isActive) {
                saveCurrentPosition(sync = false)
                delay(5_000)
            }
        }
    }

    private fun stopPositionSaveLoop() {
        positionSaveJob?.cancel()
        saveCurrentPosition(sync = false)
    }

    /** Grava faixa e posição já (commit síncrono): chamado ao sair do app e ao destruir o serviço. */
    fun saveCurrentPositionNow() = saveCurrentPosition(sync = true)

    private fun saveCurrentPosition(sync: Boolean) {
        val trackId = uiState.value.currentTrack?.id ?: return
        val editor = prefs.edit().putString(KEY_TRACK_ID, trackId).putLong(KEY_POSITION_MS, uiState.value.positionMs)
        if (sync) editor.commit() else editor.apply()
    }

    private fun savePlaylistIds(ids: List<String>, index: Int) {
        // Lista vazia é o estado inicial do controller: gravar "" apagaria a sessão anterior.
        if (ids.isEmpty() || index < 0) return
        prefs.edit()
            .putString(KEY_PLAYLIST_IDS, ids.joinToString(","))
            .putInt(KEY_PLAYLIST_INDEX, index)
            .apply()
    }

    private fun restorePlaybackState() {
        val idsStr = prefs.getString(KEY_PLAYLIST_IDS, null) ?: return
        val savedIndex = prefs.getInt(KEY_PLAYLIST_INDEX, -1)
        if (idsStr.isBlank() || savedIndex < 0) return

        scope.launch {
            val ids = idsStr.split(",")
            val items = ids.mapNotNull { downloadDao.getById(it) }
            if (items.isEmpty()) return@launch
            // Faixa apagada encurta a lista e o índice salvo apontaria para outra música: volta pelo id.
            val idDaPosicao = prefs.getString(KEY_TRACK_ID, null)
            val indice = listOfNotNull(idDaPosicao, ids.getOrNull(savedIndex))
                .map { id -> items.indexOfFirst { it.id == id } }
                .firstOrNull { it >= 0 }
                ?: return@launch
            // A posição salva só vale para a faixa a que ela pertence.
            val savedPosition = if (items[indice].id == idDaPosicao) prefs.getLong(KEY_POSITION_MS, 0L) else 0L
            controller.restorePlaylist(items, indice, savedPosition)
        }
    }

    private fun restorePlaybackModes() {
        val savedRepeat = prefs.getInt(KEY_REPEAT_MODE, 0)
        val savedShuffle = prefs.getBoolean(KEY_SHUFFLE_ENABLED, false)
        if (uiState.value.repeatMode != savedRepeat) controller.updateRepeatMode(savedRepeat)
        if (uiState.value.isShuffleEnabled != savedShuffle) controller.updateShuffle(savedShuffle)
    }

    fun getAudioEngine(): BassPlaybackEngine = player

    fun pause() = player.pause()
}
