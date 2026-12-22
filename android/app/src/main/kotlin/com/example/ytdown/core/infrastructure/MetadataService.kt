package com.example.ytdown.core.infrastructure

import android.util.LruCache
import com.google.gson.Gson
import com.google.gson.JsonObject
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class MetadataService @Inject constructor() {
    private val client = OkHttpClient()
    private val gson = Gson()
    private val artworkCache = LruCache<String, Map<String, String?>>(100)

    // Impede requisições duplicadas para a mesma chave
    private val inFlightRequests = ConcurrentHashMap<String, Deferred<Map<String, String?>>>()

    // Permite injetar um fake durante o desenvolvimento
    private var artistImageOverride: (suspend (String) -> String?)? = null

    fun setArtistImageOverride(override: (suspend (String) -> String?)?) {
        artistImageOverride = override
    }

    suspend fun getArtwork(artist: String, album: String?, title: String): Map<String, String?> = coroutineScope {
        val cacheKey = "art_${artist.trim()}_${album?.trim() ?: title.trim()}".lowercase()
        artworkCache.get(cacheKey)?.let { return@coroutineScope it }
        inFlightRequests.getOrPut(cacheKey) {
            async(Dispatchers.IO) {
                try {
                    performArtworkLookup(artist, album, title).also { artworkCache.put(cacheKey, it) }
                } finally {
                    inFlightRequests.remove(cacheKey)
                }
            }
        }.await()
    }

    private suspend fun performArtworkLookup(artist: String, album: String?, title: String): Map<String, String?> {
        artistImageOverride?.let { return mutableMapOf("artistArt" to it(artist)) }
        val result = mutableMapOf<String, String?>()
        fetchItunesArtwork(artist, album ?: title)?.let { result["albumArt"] = it }
        // Foto do artista vinha do Last.fm, que passou a exigir assinatura paga.
        result["artistArt"] = fetchDeezerArtistImage(artist)
        if (result["albumArt"] == null) result["albumArt"] = fetchDeezerArtwork(artist, title)
        return result
    }

    /** Corpo JSON de um GET, ou null em qualquer falha. */
    private fun getJson(url: String): JsonObject? =
        client.newCall(Request.Builder().url(url).build()).execute().body?.string()
            ?.let { gson.fromJson(it, JsonObject::class.java) }

    private fun encode(text: String): String = URLEncoder.encode(text, "UTF-8")

    private fun fetchItunesArtwork(artist: String, term: String): String? = try {
        val results = getJson("https://itunes.apple.com/search?term=${encode("$artist $term")}&media=music&limit=1")
            ?.getAsJsonArray("results")
        if (results != null && results.size() > 0) {
            results[0].asJsonObject.get("artworkUrl100").asString.replace(Regex("\\d+x\\d+bb"), "1000x1000bb")
        } else {
            null
        }
    } catch (e: Exception) {
        null
    }

    /** Foto do artista no Deezer; só o resultado com o mesmo nome (busca textual traz parecidos). */
    private fun fetchDeezerArtistImage(artist: String): String? = try {
        getJson("https://api.deezer.com/search/artist?q=${encode(artist)}&limit=5")
            ?.getAsJsonArray("data")
            ?.map { it.asJsonObject }
            ?.firstOrNull { it.get("name")?.asString.equals(artist.trim(), ignoreCase = true) }
            ?.get("picture_xl")?.asString
    } catch (e: Exception) {
        null
    }

    private fun fetchDeezerArtwork(artist: String, title: String): String? = try {
        val data = getJson("https://api.deezer.com/search?q=${encode("$artist $title")}&limit=1")?.getAsJsonArray("data")
        if (data != null && data.size() > 0) {
            val alb = data[0].asJsonObject.getAsJsonObject("album")
            alb.get("cover_xl")?.asString ?: alb.get("cover_big")?.asString
        } else {
            null
        }
    } catch (e: Exception) {
        null
    }
}
