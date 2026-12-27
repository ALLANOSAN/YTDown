package com.example.ytdown.ui

import android.content.Context
import android.net.ConnectivityManager
import android.net.Uri
import android.widget.Toast
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.*
import com.example.ytdown.DownloadMetadataManager
import com.example.ytdown.core.backup.*
import com.example.ytdown.core.business.*
import com.example.ytdown.core.domain.*
import com.example.ytdown.core.infrastructure.work.*
import com.example.ytdown.services.*
import com.example.ytdown.utils.LocalLogger
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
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
    val diagnostico: DiagnosticoBusca = DiagnosticoBusca(),
    val ipv6: String = "...",
    val isCheckingDiagnostico: Boolean = false,
)

data class DiagnosticoBusca(
    val cliente: String? = null,
    val tentados: Int = 0,
    val recusas: Int = 0,
    val botCheck: Boolean = false,
    val botCheckMotivo: String? = null,
) {
    companion object {
        fun de(json: JSONObject): DiagnosticoBusca = DiagnosticoBusca(
            cliente = json.optString("cliente").let { if (it == "null") null else it },
            tentados = json.optJSONArray("tentados")?.length() ?: 0,
            recusas = json.optJSONArray("recusas")?.length() ?: 0,
            botCheck = json.optBoolean("bot_check"),
            botCheckMotivo = json.optString("bot_check_motivo").let { if (it == "null") null else it },
        )
    }
}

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
    private val backupManager: GerenciadorDeBackup,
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
        refreshDiagnostico()
        observarManutencao()
    }

    fun clearSafPickerRequest() { _safPickerRequest.value = null }

    fun addFolder(path: String) = lancar { folderService.addFolder(path) }
    fun removeFolder(path: String) = lancar { folderService.removeFolder(path) }

    fun superFixID3(song: DownloadItemEntity? = null) {
        val workRequest = OneTimeWorkRequestBuilder<BatchMetadataFixWorker>()
            .setInputData(song?.let { workDataOf("TARGET_ID" to it.id) } ?: Data.EMPTY)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        workManager.enqueueUniqueWork("batch_fix_metadata", ExistingWorkPolicy.REPLACE, workRequest)
    }

    fun updateAlbumBatch(artist: String? = null, oldAlbum: String, newAlbum: String, photo: String?) =
        lancar { libraryRenamer.updateAlbumInBatch(artist, oldAlbum, newAlbum, photo) }

    fun updateArtistBatch(oldName: String, newName: String, photo: String?) =
        lancar { libraryRenamer.updateArtistInBatch(oldName, newName, photo) }

    /** "Excluir" do menu de segurar a música: apaga do celular e da biblioteca. */
    fun excluirMusica(song: DownloadItemEntity) = lancar {
        val texto = if (exclusao.excluir(song) == ExclusaoDeMusica.Resultado.EXCLUIDA) {
            "\"${song.title}\" excluída"
        } else {
            "Não consegui apagar \"${song.title}\" do celular — continua na biblioteca"
        }
        Toast.makeText(context, texto, Toast.LENGTH_LONG).show()
    }

    fun updateTrackName(song: DownloadItemEntity, newName: String) = editarFaixa(song.copy(title = newName))
    fun updateTrackArtist(song: DownloadItemEntity, newArtist: String) = editarFaixa(song.copy(artist = newArtist))
    fun updateTrackAlbum(song: DownloadItemEntity, newAlbum: String) = editarFaixa(song.copy(album = newAlbum))

    /** Grava a faixa editada no banco e nas tags do arquivo. O arquivo é a fonte: só o banco
     * recebe o novo nome depois que as tags foram regravadas com sucesso.
     * Se falhar (.webm, .mkv que o Python não suporta), a biblioteca continua como estava —
     * o que o usuário vê é o que está no disco.
     */
    private fun editarFaixa(song: DownloadItemEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            val gravou = downloadMetadataManager.rewriteMetadata(
                path = FilePath(song.exportedPath?.takeIf { it.isNotBlank() } ?: song.outputPath),
                metadata = MediaMetadata(MediaTitle(song.title), song.artist?.let { ArtistName(it) }, song.album?.let { AlbumName(it) }),
                artworkUrl = song.albumArtPath?.takeIf { it.isNotBlank() } ?: song.artistArtPath,
            )
            if (!gravou.isSuccess()) {
                LocalLogger.warning("Tags não regravadas em ${song.title}", tag = TAG)
                return@launch
            }
            databaseService.updateDownload(song)
        }
    }

    fun performFullScan() = lancar {
        _isScanning.value = true
        scannerService.fullSync()
        _isScanning.value = false
    }

    /** O Python responde {success, current_version, latest_version, update_available} ou {success: false, error}. */
    fun refreshYtDlpVersion(forceNetwork: Boolean) = lancar {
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
                _state.update { it.copy(ytDlpVersion = current, latestVersion = latest, isCheckingUpdate = false, lastMessage = mensagem) }
            } else {
                _state.update { it.copy(isCheckingUpdate = false, lastMessage = "Erro: ${json.optString("error", "Erro desconhecido")}") }
            }
        } catch (e: Exception) {
            _state.update { it.copy(isCheckingUpdate = false, lastMessage = "Erro: ${e.message}") }
        }
    }

    /** Cliente/tentativas do último buscar_info e o IPv6 da rede ativa. */
    fun refreshDiagnostico() = lancar {
        _state.update { it.copy(isCheckingDiagnostico = true) }
        val busca = runCatching { ytDlp.diagnosticoBusca() }.getOrNull()
        _state.update {
            it.copy(
                isCheckingDiagnostico = false,
                diagnostico = busca?.let { json -> DiagnosticoBusca.de(json) } ?: it.diagnostico,
                ipv6 = ipv6DaRedeAtual(),
            )
        }
    }

    /** "sim (n)" com n endereços IPv6, "não" ou o motivo da falha. */
    private fun ipv6DaRedeAtual(): String {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return "indisponível"
        val props = manager.getLinkProperties(manager.activeNetwork) ?: return "sem rede"
        val v6 = props.linkAddresses.mapNotNull { it.address.hostAddress }.filter { it.contains(':') }
        return if (v6.isEmpty()) "não" else "sim (${v6.size})"
    }

    /** O Python responde {success, updated, current_version, message}. */
    fun updateYtDlp() = lancar {
        _state.update { it.copy(isUpdating = true) }
        try {
            val json = JSONObject(ytDlp.performUpdate(context.filesDir.absolutePath))
            val newVersion = json.optString("current_version", _state.value.ytDlpVersion)
            val mensagem = when {
                !json.optBoolean("success", false) -> "Erro: ${json.optString("message", "")}"
                json.optBoolean("updated", false) -> "yt-dlp atualizado para $newVersion!"
                else -> "yt-dlp já está atualizado"
            }
            _state.update { it.copy(isUpdating = false, ytDlpVersion = newVersion, lastMessage = mensagem) }
        } catch (e: Exception) {
            _state.update { it.copy(isUpdating = false, lastMessage = "Erro ao atualizar: ${e.message}") }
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
    private fun observarManutencao() = lancar {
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
                val anterior = AcompanhamentoDaManutencao.Tela(st.isRepairing, st.repairProgress, st.lastMessage)
                val tela = AcompanhamentoDaManutencao.tela(tarefas, anterior)
                st.copy(isRepairing = tela.rodando, repairProgress = tela.progresso, lastMessage = tela.mensagem)
            }
        }
    }

    fun exportAllToPublicFolders() = lancar {
        _state.update { it.copy(isExporting = true) }
        libraryExporter.exportAll { progress, message -> _state.update { it.copy(exportProgress = progress, lastMessage = message) } }
        _state.update { it.copy(isExporting = false, lastMessage = "Exportação concluída") }
    }

    /** Grava o backup JSON (banco inteiro) no arquivo escolhido pelo usuário via SAF. */
    fun exportBackup(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            _state.update { it.copy(lastMessage = "Preparando backup…") }
            try {
                val exportado = backupManager.exportarJson()
                val saida = context.contentResolver.openOutputStream(uri, "wt")
                    ?: throw IllegalStateException("Não foi possível abrir o arquivo escolhido para escrita")
                saida.use { stream -> stream.write(exportado.json.toByteArray(Charsets.UTF_8)) }
                _state.update { it.copy(lastMessage = MensagensDeBackup.exportacao(exportado.contagens)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                LocalLogger.error("Falha ao exportar backup", e, TAG_BACKUP)
                _state.update {
                    it.copy(lastMessage = "Falha ao exportar backup: ${e.message ?: "erro desconhecido"}")
                }
            }
        }
    }

    /** Lê o backup JSON escolhido via SAF e mescla no banco sem apagar o que já existe. */
    fun importBackup(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            _state.update { it.copy(lastMessage = "Importando backup…") }
            try {
                val texto = context.contentResolver.openInputStream(uri)
                    ?.bufferedReader(Charsets.UTF_8)
                    ?.use { it.readText() }
                    ?: throw IllegalStateException("Não foi possível abrir o arquivo escolhido para leitura")
                when (val resultado = backupManager.importarJson(texto)) {
                    is ResultadoDaImportacao.Importado ->
                        _state.update { it.copy(lastMessage = MensagensDeBackup.importacao(resultado.contagens)) }
                    is ResultadoDaImportacao.Invalido ->
                        _state.update { it.copy(lastMessage = resultado.mensagem) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                LocalLogger.error("Falha ao importar backup", e, TAG_BACKUP)
                _state.update {
                    it.copy(lastMessage = "Falha ao importar backup: ${e.message ?: "erro desconhecido"}")
                }
            }
        }
    }

    fun createPlaylist(name: String) = lancar { libraryRepository.createPlaylist(name) }
    fun deletePlaylist(id: String) = lancar { libraryRepository.deletePlaylist(id) }
    fun addTrackToPlaylist(playlistId: String, trackId: String) = lancar { libraryRepository.addTrackToPlaylist(playlistId, trackId) }
    fun removeTrackFromPlaylist(playlistId: String, trackId: String) =
        lancar { libraryRepository.removeTrackFromPlaylist(playlistId, trackId) }

    fun getPlaylistTracksFlow(playlistId: String) = libraryRepository.getPlaylistTracks(playlistId)

    /** Dispara no viewModelScope sem expor o Job: as funções públicas continuam devolvendo Unit. */
    private fun lancar(bloco: suspend CoroutineScope.() -> Unit) {
        viewModelScope.launch(block = bloco)
    }

    private companion object {
        const val TAG = "System"
        const val TAG_BACKUP = "Backup"
    }
}
