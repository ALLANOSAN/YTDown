package com.example.ytdown.core.artwork

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ArtworkRotationController @Inject constructor() {

    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())

    private val _artworkMode = MutableStateFlow(ArtworkMode.ALBUM)
    val artworkMode: StateFlow<ArtworkMode> = _artworkMode.asStateFlow()

    // Caminhos das artes da faixa atual (setados pelo player).
    private val _albumArtPath = MutableStateFlow<String?>(null)
    private val _artistArtPath = MutableStateFlow<String?>(null)

    init {
        scope.launch {
            while (isActive) {
                delay(10_000)
                // Só vai para ARTIST se houver foto da banda; de ARTIST sempre volta para a capa.
                _artworkMode.value = when {
                    _artworkMode.value == ArtworkMode.ARTIST -> ArtworkMode.ALBUM
                    !_artistArtPath.value.isNullOrBlank() -> ArtworkMode.ARTIST
                    else -> ArtworkMode.ALBUM
                }
            }
        }
    }

    /** Chamado pelo player quando a faixa muda. */
    fun updateArtworkPaths(albumPath: String?, artistPath: String?) {
        _albumArtPath.value = albumPath
        _artistArtPath.value = artistPath
    }
}
