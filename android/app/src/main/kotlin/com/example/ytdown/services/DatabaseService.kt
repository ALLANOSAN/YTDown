package com.example.ytdown.services

import com.example.ytdown.core.domain.DownloadItemEntity
import com.example.ytdown.core.infrastructure.persistence.DownloadDao
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DatabaseService @Inject constructor(
    private val downloadDao: DownloadDao,
) {
    suspend fun updateDownload(item: DownloadItemEntity) = downloadDao.update(item)
    suspend fun getAllDownloads(): List<DownloadItemEntity> = downloadDao.getAllDownloadsSync()
    suspend fun getLibraryAudios(): List<DownloadItemEntity> =
        getAllDownloads().filter { it.type == 0 && it.status == "completed" }
}
