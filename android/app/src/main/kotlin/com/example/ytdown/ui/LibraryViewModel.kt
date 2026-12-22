package com.example.ytdown.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.ytdown.core.business.DownloadRepository
import com.example.ytdown.core.business.LibraryRepository
import com.example.ytdown.core.domain.DownloadItemEntity
import com.example.ytdown.services.FileSystemScannerService
import com.example.ytdown.services.MusicFolderService
import com.example.ytdown.utils.HapticManager
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import javax.inject.Inject

data class LibraryUIState(
    val songs: List<DownloadItemEntity> = emptyList(),
    val searchQuery: String = "",
    val isScanning: Boolean = false,
)

@HiltViewModel
class LibraryViewModel @Inject constructor(
    downloadRepository: DownloadRepository,
    private val libraryRepository: LibraryRepository,
    private val scannerService: FileSystemScannerService,
    private val folderService: MusicFolderService,
    private val hapticManager: HapticManager,
) : ViewModel() {

    private val _searchQuery = MutableStateFlow("")
    private val _isScanning = MutableStateFlow(false)

    val selectedFolders = folderService.folders
    val recentSearches: StateFlow<List<String>> = libraryRepository.getRecentSearches()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val recentlyAdded: StateFlow<List<DownloadItemEntity>> = libraryRepository.getRecentlyAdded()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** Músicas concluídas filtradas pela busca (título ou artista), mais o estado do scanner. */
    val uiState: StateFlow<LibraryUIState> = combine(downloadRepository.stream(), _searchQuery, _isScanning) { all, query, scanning ->
        LibraryUIState(
            songs = all.filter {
                it.status == "completed" &&
                    (it.title.contains(query, ignoreCase = true) || it.artist?.contains(query, ignoreCase = true) == true)
            },
            searchQuery = query,
            isScanning = scanning,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), LibraryUIState())

    init {
        performFullScan() // scan silencioso ao abrir a biblioteca
    }

    fun triggerHapticClick() = hapticManager.impactLight()
    fun triggerHapticHeavy() = hapticManager.impactHeavy()

    // URIs do SAF vão direto: o FileSystemScannerService as lê via DocumentFile
    fun addFolder(uriString: String) {
        folderService.addFolder(uriString)
        performFullScan()
    }

    fun removeFolder(path: String) {
        folderService.removeFolder(path)
        performFullScan()
    }

    fun onSearchQueryChanged(query: String) {
        _searchQuery.value = query
        if (query.length > 2 && query.isNotBlank()) viewModelScope.launch { libraryRepository.saveSearch(query) }
    }

    fun deleteSearch(query: String) {
        viewModelScope.launch { libraryRepository.deleteSearch(query) }
    }

    fun performFullScan() {
        viewModelScope.launch {
            _isScanning.value = true
            scannerService.fullSync()
            _isScanning.value = false
        }
    }
}
