package com.example.ytdown.core.infrastructure.persistence

import androidx.room.*
import com.example.ytdown.core.domain.DownloadItemEntity
import com.example.ytdown.core.infrastructure.persistence.entities.*
import kotlinx.coroutines.flow.Flow

@Dao
interface LibraryDao {

    // --- FAVORITES ---
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertFavorite(favorite: FavoriteEntity)

    @Delete
    suspend fun deleteFavorite(favorite: FavoriteEntity)

    @Query("SELECT * FROM favorites ORDER BY createdAt DESC")
    fun getAllFavorites(): Flow<List<FavoriteEntity>>

    @Query("SELECT * FROM favorites ORDER BY createdAt ASC")
    suspend fun getAllFavoritesSync(): List<FavoriteEntity>

    @Query("SELECT id FROM favorites")
    suspend fun getAllFavoriteIds(): List<String>

    /** Backup: insere só o que falta, sem sobrescrever favoritos já existentes. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertFavoritesIfAbsent(favorites: List<FavoriteEntity>): List<Long>

    @Query("SELECT EXISTS(SELECT 1 FROM favorites WHERE id = :id)")
    suspend fun isFavorite(id: String): Boolean

    // --- SEARCH HISTORY ---
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSearchQuery(query: SearchHistoryEntity)

    @Query("DELETE FROM search_history WHERE `query` = :query")
    suspend fun deleteSearchQuery(query: String)

    @Query("SELECT `query` FROM search_history ORDER BY createdAt DESC LIMIT 10")
    fun getRecentSearches(): Flow<List<String>>

    @Query("SELECT * FROM search_history ORDER BY createdAt ASC")
    suspend fun getAllSearchHistorySync(): List<SearchHistoryEntity>

    @Query("SELECT `query` FROM search_history")
    suspend fun getAllSearchQueries(): List<String>

    /**
     * Backup: id autoincremental é ignorado e o índice único de `query` garante que
     * buscas repetidas não virem duplicata. Devolve -1 para cada linha ignorada.
     */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertSearchHistoryIfAbsent(entries: List<SearchHistoryEntity>): List<Long>

    // --- PLAYLISTS ---
    // @Upsert: REPLACE apagava a playlist e o CASCADE levava as faixas junto.
    @Upsert
    suspend fun insertPlaylist(playlist: PlaylistEntity)

    @Query("DELETE FROM playlists WHERE id = :id")
    suspend fun deletePlaylist(id: String)

    @Query("SELECT p.*, (SELECT COUNT(*) FROM playlist_tracks WHERE playlistId = p.id) as trackCount FROM playlists p ORDER BY createdAt DESC")
    fun getPlaylistsWithCount(): Flow<List<PlaylistWithCount>>

    @Query("SELECT * FROM playlists ORDER BY createdAt ASC")
    suspend fun getAllPlaylistsSync(): List<PlaylistEntity>

    @Query("SELECT id FROM playlists")
    suspend fun getAllPlaylistIds(): List<String>

    /** Backup: insere só as playlists ausentes; as existentes não são tocadas. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertPlaylistsIfAbsent(playlists: List<PlaylistEntity>): List<Long>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addTrackToPlaylist(track: PlaylistTrackEntity)

    @Query("DELETE FROM playlist_tracks WHERE playlistId = :playlistId AND trackId = :trackId")
    suspend fun removeTrackFromPlaylist(playlistId: String, trackId: String)

    @Query("SELECT * FROM playlist_tracks ORDER BY playlistId ASC, position ASC")
    suspend fun getAllPlaylistTracksSync(): List<PlaylistTrackEntity>

    @Query("SELECT playlistId, trackId FROM playlist_tracks")
    suspend fun getAllPlaylistTrackKeys(): List<PlaylistTrackKey>

    /** Backup: ignora faixas já presentes (chave composta playlistId+trackId). */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertPlaylistTracksIfAbsent(tracks: List<PlaylistTrackEntity>): List<Long>

    @Query("""
        SELECT d.* FROM downloads d
        JOIN playlist_tracks pt ON d.id = pt.trackId
        WHERE pt.playlistId = :playlistId
        ORDER BY pt.position ASC
    """)
    fun getPlaylistTracks(playlistId: String): Flow<List<DownloadItemEntity>>
}

data class PlaylistWithCount(
    @Embedded val playlist: PlaylistEntity,
    val trackCount: Int
)

/** Par que identifica uma faixa dentro de uma playlist (chave primária composta). */
data class PlaylistTrackKey(
    val playlistId: String,
    val trackId: String
)
