package com.example.ytdown.core.artwork

import android.content.Context
import com.example.ytdown.utils.MetadataUtils
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ArtworkCacheManager @Inject constructor(
    @param:ApplicationContext private val context: Context,
) {
    private val albumCacheDir = File(context.cacheDir, "artwork/albums").apply { if (!exists()) mkdirs() }
    private val artistCacheDir = File(context.cacheDir, "artwork/artists").apply { if (!exists()) mkdirs() }

    fun getCacheKey(artist: String, album: String): String = md5("$artist-$album")
    fun getArtistCacheKey(artist: String): String = md5(artist)

    /**
     * Sem album conhecido (vazio ou "YTDown") a chave e por faixa: md5("Petra-") era de toda faixa do
     * Petra sem album, e a primeira capa baixada ia para todas.
     */
    fun chaveDaCapa(artist: String, album: String, title: String): String =
        if (MetadataUtils.isUnknownMetadata(album)) md5("$artist-faixa:$title") else getCacheKey(artist, album)

    fun getCachedAlbumArt(cacheKey: String): File? = File(albumCacheDir, "$cacheKey.jpg").takeIf { it.exists() }

    fun getCachedArtistArt(cacheKey: String): File? = File(artistCacheDir, "$cacheKey.jpg").takeIf { it.exists() }

    suspend fun saveToAlbumCache(cacheKey: String, bytes: ByteArray): File = salvar(albumCacheDir, cacheKey, bytes)

    suspend fun saveToArtistCache(cacheKey: String, bytes: ByteArray): File = salvar(artistCacheDir, cacheKey, bytes)

    private suspend fun salvar(pasta: File, cacheKey: String, bytes: ByteArray): File =
        withContext(Dispatchers.IO) { File(pasta, "$cacheKey.jpg").apply { writeBytes(bytes) } }

    private fun md5(input: String): String =
        MessageDigest.getInstance("MD5").digest(input.toByteArray()).joinToString("") { "%02x".format(it) }
}
