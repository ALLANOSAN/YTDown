package com.example.ytdown.core.business

import com.example.ytdown.DownloadMetadataManager
import com.example.ytdown.core.domain.DownloadItemEntity
import com.example.ytdown.core.infrastructure.persistence.DownloadDao
import com.example.ytdown.core.infrastructure.persistence.LibraryDao
import com.example.ytdown.core.infrastructure.persistence.entities.FavoriteEntity
import com.example.ytdown.core.infrastructure.persistence.entities.PlaylistEntity
import com.example.ytdown.core.infrastructure.persistence.entities.PlaylistTrackEntity
import com.example.ytdown.core.infrastructure.persistence.entities.SearchHistoryEntity
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class LibraryRepository @Inject constructor(
    private val libraryDao: LibraryDao,
    private val downloadDao: DownloadDao,
    private val metadataManager: DownloadMetadataManager,
) {
    // Favoritos
    fun getFavorites(): Flow<List<FavoriteEntity>> = libraryDao.getAllFavorites()

    suspend fun toggleFavorite(favorite: FavoriteEntity) {
        if (libraryDao.isFavorite(favorite.id)) {
            libraryDao.deleteFavorite(favorite)
        } else {
            libraryDao.insertFavorite(favorite)
        }
    }

    suspend fun isFavorite(id: String): Boolean = libraryDao.isFavorite(id)

    // Histórico
    fun getRecentSearches(): Flow<List<String>> = libraryDao.getRecentSearches()

    suspend fun saveSearch(query: String) {
        if (query.isNotBlank()) libraryDao.insertSearchQuery(SearchHistoryEntity(query = query.trim()))
    }

    suspend fun deleteSearch(query: String) = libraryDao.deleteSearchQuery(query)

    // Playlists
    fun getPlaylists() = libraryDao.getPlaylistsWithCount()

    suspend fun createPlaylist(name: String, description: String? = null) =
        libraryDao.insertPlaylist(PlaylistEntity(System.currentTimeMillis().toString(), name, description, null))

    suspend fun deletePlaylist(id: String) = libraryDao.deletePlaylist(id)

    suspend fun addTrackToPlaylist(playlistId: String, trackId: String) =
        libraryDao.addTrackToPlaylist(PlaylistTrackEntity(playlistId, trackId, 0))

    suspend fun removeTrackFromPlaylist(playlistId: String, trackId: String) =
        libraryDao.removeTrackFromPlaylist(playlistId, trackId)

    fun getPlaylistTracks(playlistId: String): Flow<List<DownloadItemEntity>> = libraryDao.getPlaylistTracks(playlistId)

    // Playlists inteligentes
    fun getRecentlyAdded(): Flow<List<DownloadItemEntity>> = downloadDao.getRecentlyAdded(limit = 50)
}
