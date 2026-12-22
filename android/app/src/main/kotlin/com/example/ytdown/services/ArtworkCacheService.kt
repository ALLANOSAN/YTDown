package com.example.ytdown.services

import android.util.LruCache
import javax.inject.Inject
import javax.inject.Singleton

/** Cache LRU, por nome normalizado, das capas e fotos que o [LastfmService] acha. */
@Singleton
class ArtworkCacheService @Inject constructor(
    private val lastfmService: LastfmService
) {
    private val artistCache = LruCache<String, String>(256)
    private val albumCache = LruCache<String, String>(256)

    suspend fun getArtistImage(artist: String): String? {
        if (artist.isBlank()) return null
        val key = artist.trim().lowercase()
        return artistCache.get(key) ?: lastfmService.getArtistImage(artist)?.also { artistCache.put(key, it) }
    }

    suspend fun getAlbumCover(artist: String, album: String): String? {
        if (artist.isBlank() || album.isBlank()) return null
        val key = "${artist.trim().lowercase()}::${album.trim().lowercase()}"
        return albumCache.get(key) ?: lastfmService.getAlbumCover(artist, album)?.also { albumCache.put(key, it) }
    }
}
