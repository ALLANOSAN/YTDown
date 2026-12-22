package com.example.ytdown.services

import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ArtworkManager @Inject constructor(
    private val cacheService: ArtworkCacheService
) {
    // ConcurrentHashMap: mutableMapOf() não é thread-safe com coroutines concorrentes
    private val artistCache = ConcurrentHashMap<String, String>()
    private val albumCache = ConcurrentHashMap<String, String>()

    suspend fun getArtistImage(artist: String): String? =
        buscar(artistCache, normalize(artist)) { cacheService.getArtistImage(artist) }

    suspend fun getAlbumCover(artist: String, album: String): String? =
        buscar(albumCache, "${normalize(artist)}|${normalize(album)}") { cacheService.getAlbumCover(artist, album) }

    /** Serviço primeiro; sem resposta, o que já foi achado para a chave; senão tenta o serviço de novo. */
    private suspend fun buscar(cache: MutableMap<String, String>, key: String, loader: suspend () -> String?): String? =
        loader() ?: cache[key] ?: loader()?.also { cache[key] = it }

    private fun normalize(value: String): String = value.trim().lowercase()
}
