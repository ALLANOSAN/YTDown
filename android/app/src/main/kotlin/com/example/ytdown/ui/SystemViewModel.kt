package com.example.ytdown.ui

import android.content.Context
import android.widget.Toast
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.*
import com.example.ytdown.DownloadMetadataManager
import com.example.ytdown.core.business.ExclusaoDeMusica
import com.example.ytdown.core.business.LibraryExporter
import com.example.ytdown.core.business.LibraryRenamer
import com.example.ytdown.core.business.LibraryRepository
import com.example.ytdown.core.business.YtDlpWrapper
import com.example.ytdown.core.domain.*
import com.example.ytdown.core.infrastructure.work.AcompanhamentoDaManutencao
import com.example.ytdown.core.infrastructure.work.BatchMetadataFixWorker
import com.example.ytdown.core.infrastructure.work.CapasWorker
import com.example.ytdown.core.infrastructure.work.ManutencaoWorker
import com.example.ytdown.core.infrastructure.work.RecuperacaoWorker
import com.example.ytdown.core.infrastructure.work.RenomeacaoWorker
import com.example.ytdown.core.infrastructure.work.RepairWorker
import com.example.ytdown.services.*
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import org.json.JSONObject
import javax.inject.Inject

data class SystemScreenState(
    val folders: List<String> = emptyList(),
    val isExporting: Boolean = false,
    val exportProgress: Float = 0f,
    val lastMessage: String? = null,
    val isRepairing: Boolean = false,
    val repairProgress: Float = 0f,
    val isUpdating: Boolean = false,
    val isCheckingUpdate: Boolean = false,
    val ytDlpVersion: String = "...",
    val latestVersion: String = "...",
)

@HiltViewModel
class SystemViewModel @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val libraryRepository: LibraryRepository,
    private val folderService: MusicFolderService,
    private val scannerService: FileSystemScannerService,
    private val databaseService: DatabaseService,
    private val downloadMetadataManager: DownloadMetadataManager,
    private val workManager: WorkManager,
    private val libraryExporter: LibraryExporter,
    private val libraryRenamer: LibraryRenamer,
    private val ytDlp: YtDlpWrapper,
    private val exclusao: ExclusaoDeMusica,
) : ViewModel() {

    private val _state = MutableStateFlow(SystemScreenState())
    val state = _state.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    val isScanning = _isScanning.asStateFlow()

    // Evento SAF exposto para a UI registrar ActivityResultContracts.CreateDocument
    private val _safPickerRequest = MutableStateFlow<StorageService.Companion.SafPickerRequest?>(null)
    val safPickerRequest: StateFlow<StorageService.Companion.SafPickerRequest?> = _safPickerRequest.asStateFlow()

    val playlists = libraryRepository.getPlaylists()

    init {
        viewModelScope.launch { folderService.folders.collect { folders -> _state.update { it.copy(folders = folders.toList()) } } }
        viewModelScope.launch { StorageService.safPickerRequests.collect { _safPickerRequest.value = it } }
        refreshYtDlpVersion(forceNetwork = false)
        observarManutencao()
    }

    fun clearSafPickerRequest() { _safPickerRequest.value = null }

    fun addFolder(path: String) { viewModelScope.launch { folderService.addFolder(path) } }
    fun removeFolder(path: String) { viewModelScope.launch { folderService.removeFolder(path) } }

    fun superFixID3(song: DownloadItemEntity? = null) {
        val workRequest = OneTimeWorkRequestBuilder<BatchMetadataFixWorker>()
            .setInputData(song?.let { workDataOf("TARGET_ID" to it.id) } ?: Data.EMPTY)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        workManager.enqueueUniqueWork("batch_fix_metadata", ExistingWorkPolicy.REPLACE, workRequest)
    }

    fun updateAlbumBatch(artist: String? = null, oldAlbum: String, newAlbum: String, photo: String?) {
        viewModelScope.launch { libraryRenamer.updateAlbumInBatch(artist, oldAlbum, newAlbum, photo) }
    }

    fun updateArtistBatch(oldName: String, newName: String, photo: String?) {
        viewModelScope.launch { libraryRenamer.updateArtistInBatch(oldName, newName, photo) }
    }

    /** "Excluir" do menu de segurar a música: apaga do celular e da biblioteca. */
    fun excluirMusica(song: DownloadItemEntity) {
        viewModelScope.launch {
            val texto = if (exclusao.excluir(song) == ExclusaoDeMusica.Resultado.EXCLUIDA) {
                "\"${song.title}\" excluída"
            } else {
                "Não consegui apagar \"${song.title}\" do celular — continua na biblioteca"
            }
            Toast.makeText(context, texto, Toast.LENGTH_LONG).show()
        }
    }

    fun updateTrackName(song: DownloadItemEntity, newName: String) = editarFaixa(song.copy(title = newName))
    fun updateTrackArtist(song: DownloadItemEntity, newArtist: String) = editarFaixa(song.copy(artist = newArtist))
    fun updateTrackAlbum(song: DownloadItemEntity, newAlbum: String) = editarFaixa(song.copy(album = newAlbum))

    /** Grava a faixa editada no banco e nas tags do arquivo. */
    private fun editarFaixa(song: DownloadItemEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            databaseService.updateDownload(song)
            downloadMetadataManager.rewriteMetadata(
                path = FilePath(song.exportedPath?.takeIf { it.isNotBlank() } ?: song.outputPath),
                metadata = MediaMetadata(MediaTitle(song.title), ArtistName(song.artist.orEmpty()), AlbumName(song.album.orEmpty())),
                artworkUrl = song.albumArtPath?.takeIf { it.isNotBlank() } ?: song.artistArtPath,
            )
        }
    }

    fun performFullScan() {
        viewModelScope.launch {
            _isScanning.value = true
            scannerService.fullSync()
            _isScanning.value = false
        }
    }

    /** O Python responde {success, current_version, latest_version, update_available} ou {success: false, error}. */
    fun refreshYtDlpVersion(forceNetwork: Boolean) {
        viewModelScope.launch {
            _state.update { it.copy(isCheckingUpdate = true) }
            try {
                val json = JSONObject(ytDlp.checkUpdate(appFilesDir = context.filesDir.absolutePath, forceRemote = forceNetwork))
                if (json.optBoolean("success", false)) {
                    val current = json.optString("current_version", "?")
                    val latest = json.optString("latest_version", "?")
                    val mensagem = if (json.optBoolean("update_available", false)) {
                        "Nova versão disponível: $latest"
                    } else {
                        "yt-dlp está atualizado ($current)"
                    }
                    _state.update {
                        it.copy(ytDlpVersion = current, latestVersion = latest, isCheckingUpdate = false, lastMessage = mensagem)
                    }
                } else {
                    val erro = json.optString("error", "Erro desconhecido")
                    _state.update { it.copy(isCheckingUpdate = false, lastMessage = "Erro: $erro") }
                }
            } catch (e: Exception) {
                _state.update { it.copy(isCheckingUpdate = false, lastMessage = "Erro ao verificar: ${e.message}") }
            }
        }
    }

    /** O Python responde {success, updated, current_version, message}. */
    fun updateYtDlp() {
        viewModelScope.launch {
            _state.update { it.copy(isUpdating = true) }
            try {
                val json = JSONObject(ytDlp.performUpdate(context.filesDir.absolutePath))
                val success = json.optBoolean("success", false)
                val updated = json.optBoolean("updated", false)
                val newVersion = json.optString("current_version", _state.value.ytDlpVersion)
                val mensagem = when {
                    success && updated -> "yt-dlp atualizado para $newVersion!"
                    success -> "yt-dlp já está atualizado"
                    else -> "Erro: ${json.optString("message", "")}"
                }
                _state.update { it.copy(isUpdating = false, ytDlpVersion = newVersion, lastMessage = mensagem) }
            } catch (e: Exception) {
                _state.update { it.copy(isUpdating = false, lastMessage = "Erro ao atualizar: ${e.message}") }
            }
        }
    }

    // Reparar, Capas, Recuperar e Renomear só enfileiram no ManutencaoWorker (primeiro plano): no
    // viewModelScope morriam com o app em segundo plano. Fila única: nunca dois nos mesmos arquivos.
    fun repairAllMetadata() = iniciarManutencao<RepairWorker>("Iniciando reparo…")

    fun enrichAllArtwork() = iniciarManutencao<CapasWorker>("Iniciando busca de capas…")

    /** Conserta m4a estragados e capas da chave "artista sem álbum". */
    fun recuperarArquivos() = iniciarManutencao<RecuperacaoWorker>("Iniciando recuperação…")

    /** "Renomear arquivos": só quando o usuário pede, nunca automático. */
    fun renomearArquivos() = iniciarManutencao<RenomeacaoWorker>("Iniciando renomeação…", precisaDeRede = false)

    private inline fun <reified W : ManutencaoWorker> iniciarManutencao(mensagem: String, precisaDeRede: Boolean = true) {
        _state.update { it.copy(isRepairing = true, repairProgress = 0f, lastMessage = mensagem) }
        ManutencaoWorker.enfileirar(workManager, OneTimeWorkRequestBuilder<W>(), precisaDeRede)
    }

    /** Reflete na tela a fila de manutenção, inclusive uma tarefa que seguiu rodando com o app fechado. */
    private fun observarManutencao() {
        viewModelScope.launch {
            workManager.getWorkInfosForUniqueWorkFlow(ManutencaoWorker.FILA).collect { infos ->
                val tarefas = infos.map { info ->
                    val rodando = info.state == WorkInfo.State.RUNNING
                    AcompanhamentoDaManutencao.Tarefa(
                        estado = info.state,
                        progresso = info.progress.takeIf { rodando && it.keyValueMap.containsKey(ManutencaoWorker.PROGRESSO) }
                            ?.getFloat(ManutencaoWorker.PROGRESSO, 0f),
                        mensagem = (if (rodando) info.progress else info.outputData).getString(ManutencaoWorker.MENSAGEM),
                    )
                }
                _state.update { st ->
                    val tela = AcompanhamentoDaManutencao.tela(
                        tarefas,
                        AcompanhamentoDaManutencao.Tela(st.isRepairing, st.repairProgress, st.lastMessage),
                    )
                    st.copy(isRepairing = tela.rodando, repairProgress = tela.progresso, lastMessage = tela.mensagem)
                }
            }
        }
    }

    fun exportAllToPublicFolders() {
        viewModelScope.launch {
            _state.update { it.copy(isExporting = true) }
            libraryExporter.exportAll { progress, message -> _state.update { it.copy(exportProgress = progress, lastMessage = message) } }
            _state.update { it.copy(isExporting = false, lastMessage = "Exportação concluída") }
        }
    }

    fun createPlaylist(name: String) { viewModelScope.launch { libraryRepository.createPlaylist(name) } }
    fun deletePlaylist(id: String) { viewModelScope.launch { libraryRepository.deletePlaylist(id) } }

    fun addTrackToPlaylist(playlistId: String, trackId: String) {
        viewModelScope.launch { libraryRepository.addTrackToPlaylist(playlistId, trackId) }
    }

    fun removeTrackFromPlaylist(playlistId: String, trackId: String) {
        viewModelScope.launch { libraryRepository.removeTrackFromPlaylist(playlistId, trackId) }
    }

    fun getPlaylistTracksFlow(playlistId: String) = libraryRepository.getPlaylistTracks(playlistId)
}
