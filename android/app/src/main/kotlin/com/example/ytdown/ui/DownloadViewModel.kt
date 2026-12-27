package com.example.ytdown.ui

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.PagingData
import androidx.paging.cachedIn
import com.example.ytdown.DownloadMetadataManager
import com.example.ytdown.core.business.*
import com.example.ytdown.core.domain.*
import com.example.ytdown.services.*
import com.example.ytdown.utils.*
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONObject
import java.io.File
import javax.inject.Inject

/**
 * Título de cada item da fila. Numa playlist o campo vem com o nome do ÁLBUM: aplicado a todas
 * as faixas, dava o mesmo arquivo pra todas e uma sobrescrevia a outra. Só vale com um item.
 */
internal object DownloadTitlePolicy {
    private const val FALLBACK = "Sem título"

    fun resolveItemTitle(sharedTitle: String, itemTitle: String, isPlaylist: Boolean): String =
        (if (isPlaylist) itemTitle else sharedTitle.ifBlank { itemTitle }).ifBlank { FALLBACK }
}

data class DownloadInputState(
    val urlInput: String = "",
    val fetchedItems: List<VideoPreviewItem> = emptyList(),
    val isFetching: Boolean = false,
    val fetchError: String? = null,
    val showDialog: Boolean = false,
    val artistInput: String = "",
    val albumInput: String = "",
    val titleInput: String = "",
    val selectedDownloadType: DownloadType = DownloadType.AUDIO,
    val selectedFormat: String = "mp3",
    val selectedQuality: String = "192",
    val isPlaylist: Boolean = false,
    val audioFormats: List<String> = listOf("mp3", "m4a", "flac", "opus", "ogg"),
    val videoFormats: List<String> = listOf("mp4", "mkv"),
    val audioBitrates: List<String> = listOf("128", "192", "256", "320", "lossless"),
    val videoResolutions: List<String> = listOf("360p", "480p", "720p", "1080p", "best"),
)

data class DownloadListState(
    val searchQuery: String = "",
    val selectedTab: Int = 0,
    val isSelectionMode: Boolean = false,
    val selectedIds: Set<String> = emptySet(),
)

private const val TAG = "DownloadViewModel"

/** Aba da lista -> filtro de tipo do banco: 1 = só áudio (0), 2 = só vídeo (1), resto = todos. */
private fun tipoDaAba(tab: Int): Int? = when (tab) {
    1 -> 0
    2 -> 1
    else -> null
}

private val MIME_POR_EXTENSAO = mapOf(
    "mp3" to "audio/mpeg",
    "m4a" to "audio/mp4",
    "flac" to "audio/flac",
    "opus" to "audio/opus",
    "ogg" to "audio/ogg",
    "mp4" to "video/mp4",
    "mkv" to "video/x-matroska",
)

@HiltViewModel
class DownloadViewModel @Inject constructor(
    private val metadataManager: DownloadMetadataManager,
    private val artworkManager: ArtworkManager,
    private val scheduler: DownloadScheduler,
    private val ytDlpWrapper: YtDlpWrapper,
    private val downloadFeedService: DownloadFeedService,
    private val libraryRepository: LibraryRepository,
    private val downloadRepository: DownloadRepository,
    private val observabilityService: ObservabilityService,
    private val storageService: StorageService,
) : ViewModel() {
    private val fetchQueue = TaskQueue(maxConcurrent = 1)

    private val _inputState = MutableStateFlow(DownloadInputState())
    val inputState = _inputState.asStateFlow()

    private val _listState = MutableStateFlow(DownloadListState())
    val listState = _listState.asStateFlow()

    /** Lista completa, para Biblioteca e detalhe de playlist agruparem; a DownloadListScreen usa [downloads]. */
    val allDownloads: StateFlow<List<DownloadItemEntity>> =
        downloadFeedService.stream().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** Paging3 filtrado por busca e aba; a ordem já vem do banco (createdAt DESC). */
    @OptIn(ExperimentalCoroutinesApi::class)
    val downloads: Flow<PagingData<DownloadItemEntity>> = _listState
        .map { it.searchQuery to it.selectedTab }
        .distinctUntilChanged()
        .flatMapLatest { (query, tab) -> downloadFeedService.streamPaged(query, tipoDaAba(tab)) }
        .cachedIn(viewModelScope)

    val recentSearches: StateFlow<List<String>> =
        libraryRepository.getRecentSearches().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** Downloads que falharam, para o botão "Tentar novamente" da lista. */
    val failedDownloads: StateFlow<List<DownloadItemEntity>> = allDownloads
        .map { list -> list.filter { it.status == "failed" } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun onUrlInputChanged(newUrl: String) =
        _inputState.update { it.copy(urlInput = CommonUtils.normalizeText(newUrl), fetchError = null) }

    fun onArtistInputChanged(newArtist: String) = _inputState.update { it.copy(artistInput = newArtist) }
    fun onAlbumInputChanged(newAlbum: String) = _inputState.update { it.copy(albumInput = newAlbum) }
    fun onTitleInputChanged(newTitle: String) = _inputState.update { it.copy(titleInput = newTitle) }
    fun onDownloadTypeSelected(type: DownloadType) = _inputState.update { it.copy(selectedDownloadType = type) }
    fun onFormatSelected(format: String) = _inputState.update { it.copy(selectedFormat = format) }
    fun onQualitySelected(quality: String) = _inputState.update { it.copy(selectedQuality = quality) }
    fun clearFetchError() = _inputState.update { it.copy(fetchError = null) }
    fun onDismissDialog() = _inputState.update { it.copy(showDialog = false) }

    fun onSearchQueryChanged(query: String) = _listState.update { it.copy(searchQuery = query) }
    fun onTabSelected(index: Int) = _listState.update { it.copy(selectedTab = index) }
    fun clearSelectionMode() = _listState.update { it.copy(selectedIds = emptySet(), isSelectionMode = false) }

    fun deleteRecentSearch(query: String) { viewModelScope.launch { libraryRepository.deleteSearch(query) } }

    /** Seleciona tudo o que a aba e a busca mostram; se já estava tudo selecionado, desmarca. */
    fun selectAllDownloads() {
        val atual = _listState.value
        val typeFilter = tipoDaAba(atual.selectedTab)
        val query = atual.searchQuery.lowercase()
        val filteredIds = allDownloads.value.filter { item ->
            (typeFilter == null || item.type == typeFilter) &&
                (query.isEmpty() || item.title.lowercase().contains(query) || item.artist?.lowercase()?.contains(query) == true)
        }.map { it.id }.toSet()

        _listState.update { state ->
            val novos = if (filteredIds.isNotEmpty() && state.selectedIds.containsAll(filteredIds)) emptySet() else filteredIds
            state.copy(selectedIds = novos, isSelectionMode = novos.isNotEmpty())
        }
    }

    fun toggleItemSelection(id: String) = _listState.update { state ->
        val selectedIds = if (id in state.selectedIds) state.selectedIds - id else state.selectedIds + id
        state.copy(selectedIds = selectedIds, isSelectionMode = selectedIds.isNotEmpty())
    }

    fun onSelectAllItems() = marcarItens { it.copy(isSelected = true) }

    fun onVideoSelected(item: VideoPreviewItem, selected: Boolean) =
        marcarItens { if (it.id == item.id) it.copy(isSelected = selected) else it }

    /** Marcar itens só vale numa playlist; com um vídeo só não há o que escolher. */
    private fun marcarItens(transformar: (VideoPreviewItem) -> VideoPreviewItem) = _inputState.update { state ->
        if (!state.isPlaylist) state else state.copy(fetchedItems = state.fetchedItems.map(transformar))
    }

    fun deleteSelectedDownloads() {
        val ids = _listState.value.selectedIds
        if (ids.isEmpty()) return
        viewModelScope.launch {
            ids.forEach { downloadRepository.delete(it) }
            clearSelectionMode()
        }
    }

    /** A linha some sozinha: o Flow do Room emite a lista sem ela. */
    fun deleteDownload(id: String) { viewModelScope.launch { downloadRepository.delete(id) } }

    /** Mesmo id; a lógica de refazer o pedido fica no [DownloadScheduler.retry]. */
    fun retryDownload(item: DownloadItemEntity) { viewModelScope.launch { scheduler.retry(item) } }

    fun retryAllFailed() { viewModelScope.launch { scheduler.retryAll(failedDownloads.value) } }

    fun exportDownload(context: Context, id: String) {
        viewModelScope.launch {
            val item = downloadRepository.find(id) ?: return@launch
            if (item.outputPath.isBlank()) return@launch
            val extensao = item.outputPath.substringAfterLast('.', "").lowercase()
            storageService.exportToPublicCollection(
                context = context,
                sourcePath = StoragePath(item.outputPath),
                displayName = item.title.ifBlank { File(item.outputPath).name },
                mediaType = StorageMediaType(if (item.type == 0) "audio" else "video"),
                mimeType = StorageMimeType(MIME_POR_EXTENSAO[extensao] ?: "application/octet-stream"),
                allowUserInteractionFallback = true,
            )
        }
    }

    fun updateDownloadMetadata(id: String, newTitle: String, newArtist: String?, newAlbum: String?) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val item = downloadRepository.find(id) ?: return@launch
                val atualizado = item.copy(title = newTitle, artist = newArtist, album = newAlbum)
                // O banco não é o arquivo: regrava as tags primeiro. Se falhar
                // (.webm, .mkv que o Python não suporta), o banco continua como
                // estava — o que o usuário vê é o que está no disco.
                val gravou = metadataManager.rewriteMetadata(
                    path = FilePath(atualizado.exportedPath?.takeIf { it.isNotBlank() } ?: atualizado.outputPath),
                    metadata = MediaMetadata(
                        MediaTitle(atualizado.title),
                        atualizado.artist?.let { ArtistName(it) },
                        atualizado.album?.let { AlbumName(it) },
                    ),
                    artworkUrl = atualizado.albumArtPath?.takeIf { it.isNotBlank() } ?: atualizado.artistArtPath,
                )
                if (!gravou.isSuccess()) {
                    LocalLogger.warning("Tags não regravadas em ${atualizado.title}", tag = TAG)
                    return@launch
                }
                downloadRepository.persist(atualizado)
            } catch (e: Exception) {
                observabilityService.trackError(TAG, "Error updating download metadata", e, mapOf("id" to id))
            }
        }
    }

    fun fetchVideoDetails(context: Context, url: VideoUrl) {
        LocalLogger.debug("fetchVideoDetails iniciado para: ${url.value}", tag = TAG)
        viewModelScope.launch(Dispatchers.IO) {
            libraryRepository.saveSearch(url.value)
            fetchQueue.add { performFetch(url) }.await()
            LocalLogger.debug("performFetch finalizado", tag = TAG)
        }
    }

    private suspend fun performFetch(url: VideoUrl) {
        _inputState.update { it.copy(isFetching = true, fetchError = null, showDialog = false) }
        runCatching { metadataManager.fetchVideoInfo(url) }
            .onSuccess { updateStateWithInfo(it) }
            .onFailure { error ->
                LocalLogger.error("fetchVideoInfo falhou: ${error.message}", tag = TAG)
                observabilityService.trackError(TAG, "fetchVideoDetails failure: ${error.message}", error)
                _inputState.update { it.copy(isFetching = false, fetchError = error.message, showDialog = false) }
            }
    }

    private fun updateStateWithInfo(infoJson: VideoInfoJson) {
        val parsedEntries = metadataManager.parseEntries(infoJson)
        if (parsedEntries.isEmpty()) {
            _inputState.update {
                it.copy(isFetching = false, fetchError = "Não foi possível processar as informações retornadas.", showDialog = false)
            }
            return
        }

        val isPlaylist = metadataManager.isPlaylist(infoJson) || parsedEntries.size > 1
        val data = JSONObject(infoJson.value).optJSONObject("data")
        fun campo(nome: String) = data?.optString(nome).takeIf { !it.isNullOrBlank() }
        val uploaderName = campo("uploader") ?: campo("channel")

        // Sentinela não é campo: o fetch.py mandava album "YTDown" sempre, e o org.json lê `null`
        // como o texto "null" — o AlbumDaPlaylist nunca era consultado e "null" virava artista.
        val artistField = data?.optString("artist").takeUnless { MetadataUtils.isUnknownMetadata(it) }
        val albumField = data?.optString("album").takeUnless { MetadataUtils.isUnknownMetadata(it) }
        val playlistTitle = campo("playlist_title") ?: campo("playlist") ?: campo("title")
        val titleForGuess = parsedEntries.first().title.value

        val artistInput = if (isPlaylist) {
            artistField ?: metadataManager.guessArtistFromTitle(playlistTitle ?: titleForGuess) ?: uploaderName ?: ""
        } else {
            // O canal não é o artista: "David Carvalho" gravado em 38 faixas do Fruto Sagrado
            ArtistaDoVideo.decidir(artistField, uploaderName, titleForGuess)
        }
        // Título de playlist só é álbum na playlist de álbum do YouTube Music:
        // "As melhores" (playlist de usuário) virou álbum de 19 faixas.
        val albumInput = albumField
            ?: if (isPlaylist) AlbumDaPlaylist.decidir(data?.optString("id"), _inputState.value.urlInput, playlistTitle) else null

        observabilityService.info(
            TAG,
            "updateStateWithInfo isPlaylist=$isPlaylist artistField=${artistField ?: "missing"} albumField=${albumField ?: "missing"} " +
                "uploaderName=${uploaderName ?: "missing"} playlistTitle=${playlistTitle ?: "missing"}",
        )

        _inputState.update { state ->
            state.copy(
                fetchedItems = parsedEntries,
                artistInput = artistInput,
                albumInput = albumInput ?: "",
                titleInput = if (isPlaylist) playlistTitle ?: "" else titleForGuess,
                isPlaylist = isPlaylist,
                isFetching = false,
                showDialog = true,
            )
        }
    }

    fun startDownloadFlow(folder: FilePath) {
        val currentState = _inputState.value
        val selectedItems = currentState.fetchedItems.filter { !currentState.isPlaylist || it.isSelected }
        LocalLogger.debug("Iniciar download: ${selectedItems.size} item(s) em ${folder.value}", tag = "DOWNLOAD_FLOW")
        if (selectedItems.isEmpty()) {
            LocalLogger.error("Abortando: nenhum item selecionado ou lista vazia!", tag = "DOWNLOAD_FLOW")
            return
        }

        viewModelScope.launch {
            try {
                val downloadOptions = with(currentState) { DownloadOptions(selectedDownloadType, selectedFormat, selectedQuality) }
                val artista = currentState.artistInput
                // Capa/foto corre AO LADO do probe e do enfileiramento (~1,5 s no aparelho, 24/12/2026):
                // o lote nunca espera por ela. Chegou a tempo, vai no item; senão é gravada depois.
                val capa = CapaEmParalelo(viewModelScope) {
                    if (artista.isBlank()) {
                        null
                    } else {
                        currentState.albumInput.takeIf { it.isNotBlank() }?.let { artworkManager.getAlbumCover(artista, it) }
                            ?: artworkManager.getArtistImage(artista)
                    }
                }

                // Probe de disponibilidade antes de baixar (em paralelo no Python, em IO): indisponíveis nem entram na fila
                val disponibilidade = withContext(Dispatchers.IO) { ytDlpWrapper.checkAvailability(selectedItems.map { it.url.value }) }

                // O título editado só vale com um item: numa playlist é o nome do álbum (ver DownloadTitlePolicy)
                val capaPronta = capa.jaPronta()
                val specs = selectedItems.map { item ->
                    val titulo = DownloadTitlePolicy.resolveItemTitle(currentState.titleInput, item.title.value, currentState.isPlaylist)
                    val meta = MediaMetadata(MediaTitle(titulo), ArtistName(artista), AlbumName(currentState.albumInput))
                    PlaylistItem(item.url.value, meta, downloadOptions, capaPronta, item.playlistIndex)
                }
                val (agendar, ignorados) = UnavailableSkipPolicy.partir(specs, disponibilidade.mapValues { it.value.available })
                if (ignorados.isNotEmpty()) {
                    val nomes = ignorados.joinToString { it.meta.title.value }
                    LocalLogger.debug("${ignorados.size} indisponível(is) ignorado(s): $nomes", tag = "DOWNLOAD_FLOW")
                }

                // Playlist com mais de 1 item vai encadeada (serial): não esgota a cota de expedited do Android
                val ids = if (agendar.size > 1) {
                    scheduler.schedulePlaylist(folder, agendar)
                } else {
                    agendar.map { scheduler.schedule(VideoUrl(it.url), folder, it.meta, it.options, it.artworkUrl) }
                }
                if (capaPronta == null) {
                    capa.gravarQuandoChegar(viewModelScope, ids) { pendentes, url -> downloadRepository.preencherCapaDosPendentes(pendentes, url) }
                }
                _inputState.update { it.copy(fetchedItems = emptyList(), urlInput = "", showDialog = false) }
            } catch (e: Exception) {
                LocalLogger.error("Falha crítica no fluxo de download: ${e.message}", e, "DOWNLOAD_FLOW")
                observabilityService.trackError(TAG, "startDownloadFlow failed", e)
            }
        }
    }
}
