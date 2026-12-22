package com.example.ytdown.providers

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.ytdown.core.business.DownloadRepository
import com.example.ytdown.core.business.DownloadScheduler
import com.example.ytdown.core.domain.*
import com.example.ytdown.services.ObservabilityService
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class DownloadDiagnosticsProvider @Inject constructor(
    private val repository: DownloadRepository,
    private val scheduler: DownloadScheduler,
    private val observabilityService: ObservabilityService,
) : ViewModel() {

    val failedDownloads: StateFlow<List<DownloadItemEntity>> = repository.stream()
        .map { list -> list.filter { it.status == "failed" } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** Totais do cabeçalho do diagnóstico. */
    val diagnosticsStats = repository.stream()
        .map { list ->
            mapOf(
                "total" to list.size,
                "completed" to list.count { it.status == "completed" },
                "failed" to list.count { it.status == "failed" },
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    /** Delega ao [DownloadScheduler.retry], o mesmo da lista de downloads; antes registra no Crashlytics. */
    fun retryDownload(item: DownloadItemEntity) {
        viewModelScope.launch {
            observabilityService.trackError(
                "DownloadDiagnostics",
                "retrying_failed_download: id=${item.id}, title=${item.title}, url=${item.url}, outputPath=${item.outputPath}, format=${item.format}, quality=${item.quality}, status=${item.status}",
            )
            scheduler.retry(item)
        }
    }

    /** Apaga do banco todos os downloads que falharam. */
    fun clearFailedLogs() {
        viewModelScope.launch {
            failedDownloads.value.forEach { item ->
                observabilityService.info(
                    "DownloadDiagnostics",
                    "clearing_failed_download_log: id=${item.id}, title=${item.title}, url=${item.url}, status=${item.status}, outputPath=${item.outputPath}",
                )
                repository.delete(item.id)
            }
        }
    }
}
