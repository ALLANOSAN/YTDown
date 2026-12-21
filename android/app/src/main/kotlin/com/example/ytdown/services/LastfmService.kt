package com.example.ytdown.services

import com.example.ytdown.BuildConfig
import com.example.ytdown.services.ObservabilityService
import com.google.gson.Gson
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import javax.inject.Inject
import javax.inject.Singleton
import com.example.ytdown.utils.LocalLogger
import com.example.ytdown.utils.MetadataUtils

@Singleton
class LastfmService @Inject constructor(
    private val observabilityService: ObservabilityService
) {
    private val client = OkHttpClient()
    private val gson = Gson()
    private val cache = mutableMapOf<String, String?>()
    private val apiKey = BuildConfig.LASTFM_API_KEY

    init {
        android.util.Log.d("LastfmService", "API key loaded: ${!apiKey.isBlank()}")
    }

    suspend fun clearCache() {
        cache.clear()
    }

    suspend fun getArtistImage(artist: String): String? {
        if (artist.isBlank() || apiKey.isBlank()) return null
        return resolveCache("artist:$artist") {
            fetchLastFmImage("artist.getinfo", mapOf("artist" to artist))
                ?: fetchItunesArtwork(artist, artist, entity = "musicArtist")
                ?: fetchDeezerArtistImage(artist)
        }
    }

    /** @param outrosNomes outros nomes da banda (ex.: o do titulo do video); valem so com o album batendo. */
    suspend fun getAlbumCover(artist: String, album: String, outrosNomes: Collection<String> = emptyList()): String? {
        if (artist.isBlank() || album.isBlank() || apiKey.isBlank()) {
            android.util.Log.w("LastfmService", "getAlbumCover skipped: artist=${!artist.isBlank()} album=${!album.isBlank()} apiKey=${!apiKey.isBlank()}")
            return null
        }
        android.util.Log.d("LastfmService", "getAlbumCover called: artist=\"$artist\" album=\"$album\"")
        return resolveCache("album:$artist:$album:${outrosNomes.joinToString("|")}") {
            fetchLastFmImage("album.getinfo", mapOf("artist" to artist, "album" to album))
                ?: fetchItunesArtwork("$artist $album", artist, entity = "album", album = album, outrosNomes = outrosNomes)
                ?: fetchDeezerAlbumCover(artist, album, outrosNomes)
        }
    }

    suspend fun getTrackCover(artist: String, title: String): String? {
        if (artist.isBlank() || title.isBlank() || apiKey.isBlank()) return null
        return resolveCache("track:$artist:$title") {
            fetchLastFmImage("track.getInfo", mapOf("artist" to artist, "track" to title))
                ?: fetchItunesArtwork("$artist $title", artist, entity = "musicTrack")
                ?: fetchDeezerTrackCover(artist, title)
        }
    }

    private suspend fun resolveCache(key: String, loader: suspend () -> String?): String? {
        if (cache.containsKey(key)) return cache[key]
        val value = loader()
        cache[key] = value
        return value
    }

    private suspend fun fetchLastFmImage(method: String, params: Map<String, String>): String? {
        val url = buildUrl(method, params)
        val json = fetchJson(url) ?: return null
        return extractBestImage(json)
    }

    private fun buildUrl(method: String, params: Map<String, String>): String {
        val query = params.entries.joinToString("&") { (k, v) -> "${k}=${java.net.URLEncoder.encode(v, "UTF-8")}" }
        return "https://ws.audioscrobbler.com/2.0/?method=$method&api_key=$apiKey&format=json&autocorrect=1&$query"
    }

    private fun extractBestImage(json: JsonObject?): String? {
        if (json == null) return null

        // Last.fm retorna imagens como array: [{"#text": "url", "size": "small"}, ..., {"#text": "url", "size": "mega"}]
        // ✅ FIX: o código anterior fazia deepSearch("image") e checava isJsonPrimitive,
        // mas o resultado é um JsonArray — nunca era primitivo → sempre retornava null.
        val imageArrays = json.deepSearchArrays("image")
        val sizePreference = listOf("mega", "extralarge", "large", "medium", "small", "")

        for (imageArray in imageArrays) {
            val bySize = mutableMapOf<String, String>()
            imageArray.forEach { element ->
                if (element.isJsonObject) {
                    val text = element.asJsonObject["#text"]?.asString
                    val size = element.asJsonObject["size"]?.asString ?: ""
                    if (!text.isNullOrBlank()) bySize[size] = text
                }
            }
            for (size in sizePreference) {
                val url = bySize[size]
                if (!url.isNullOrBlank()) return url
            }
        }
        return null
    }

    private fun JsonObject.deepSearchArrays(key: String): List<com.google.gson.JsonArray> {
        val results = mutableListOf<com.google.gson.JsonArray>()
        for ((name, value) in entrySet()) {
            if (name == key && value.isJsonArray) results.add(value.asJsonArray)
            when {
                value.isJsonObject -> results += value.asJsonObject.deepSearchArrays(key)
                value.isJsonArray -> value.asJsonArray.forEach { el ->
                    if (el.isJsonObject) results += el.asJsonObject.deepSearchArrays(key)
                }
            }
        }
        return results
    }

    companion object {
        private val apiKeyParam = Regex("api_key=[^&]*")

        /** A URL do Last.fm carrega a api_key no query string; logar a URL crua
         *  escrevia a chave em claro no logcat a cada busca de capa. */
        internal fun redactSecrets(url: String): String =
            url.replace(apiKeyParam, "api_key=REDACTED")

        /**
         * iTunes e Deezer fazem busca textual: "David Carvalho Desesperado"
         * devolvia em primeiro um disco de forro de "Adriano Carvalho". So vale
         * resultado do artista buscado; sem nenhum, nao ha capa.
         */
        private fun mesmoArtista(encontrado: String?, buscado: String): Boolean {
            fun chave(v: String) = MetadataUtils.normalizeForMatch(v.trim()).removePrefix("the ").trim()
            return encontrado != null && chave(encontrado) == chave(buscado)
        }

        /** Album so com letras e numeros: "Between Heaven 'N Hell" == "Between Heaven n Hell". */
        private fun mesmoAlbum(encontrado: String?, buscado: String?): Boolean {
            fun chave(v: String) = MetadataUtils.normalizeForMatch(v).filter { it.isLetterOrDigit() }
            return encontrado != null && buscado != null && chave(buscado).isNotEmpty() && chave(encontrado) == chave(buscado)
        }

        /**
         * Resultado do artista buscado — ou, na busca de album, de outro nome
         * da mesma banda ([outrosNomes], vindo do titulo do video) com o titulo
         * do album batendo. "Rez Band" no Deezer e "Resurrection Band" no
         * Discogs sao a mesma banda; sem o album batendo, um nome no titulo nao
         * basta para trazer capa de outro disco.
         */
        private fun doArtista(
            artistaEncontrado: String?,
            albumEncontrado: String?,
            artista: String,
            album: String?,
            outrosNomes: Collection<String>,
        ): Boolean = mesmoArtista(artistaEncontrado, artista) ||
            (mesmoAlbum(albumEncontrado, album) && outrosNomes.any { mesmoArtista(artistaEncontrado, it) })

        /** "Rez Band - The Main Event (HQ)" -> "Rez Band": o nome que o video da a banda. */
        fun artistaDoTitulo(titulo: String?): String? =
            titulo?.takeIf { " - " in it }?.substringBefore(" - ")?.trim()?.takeIf { it.isNotEmpty() }

        internal fun capaDoItunes(
            json: JsonObject,
            artista: String,
            album: String? = null,
            outrosNomes: Collection<String> = emptyList(),
        ): String? {
            val results = json.getAsJsonArray("results") ?: return null
            for (element in results) {
                val obj = element.asJsonObject
                if (!doArtista(obj["artistName"]?.asString, obj["collectionName"]?.asString, artista, album, outrosNomes)) continue
                val artworkUrl = obj["artworkUrl100"]?.asString
                // Upscale de 100x100 para 300x300 (qualidade melhor pro display)
                if (!artworkUrl.isNullOrBlank()) return artworkUrl.replace("100x100bb", "300x300bb")
            }
            return null
        }

        /** Busca de album traz `cover_big` na raiz; busca de faixa, dentro de `album`. */
        internal fun capaDoDeezer(
            json: JsonObject,
            artista: String,
            album: String? = null,
            outrosNomes: Collection<String> = emptyList(),
        ): String? {
            val data = json.getAsJsonArray("data") ?: return null
            return data.map { it.asJsonObject }
                .firstOrNull {
                    // Busca de album: o titulo e o do disco; busca de faixa: fica em album.title.
                    val disco = it.get("title")?.asString?.takeIf { _ -> it.has("cover_big") }
                        ?: it.getAsJsonObject("album")?.get("title")?.asString
                    doArtista(it.getAsJsonObject("artist")?.get("name")?.asString, disco, artista, album, outrosNomes)
                }
                ?.let { it.getAsJsonObject("album")?.get("cover_big")?.asString ?: it.get("cover_big")?.asString }
        }
    }

    private suspend fun fetchJson(url: String): JsonObject? {
        android.util.Log.d("LastfmService", "fetchJson: ${redactSecrets(url)}")
        return withContext(Dispatchers.IO) {
            try {
                val request = Request.Builder().url(url).build()
                val response = client.newCall(request).execute()
                response.use {
                    if (!it.isSuccessful) {
                        android.util.Log.w("LastfmService", "fetchJson failed: HTTP ${it.code} for ${redactSecrets(url)}")
                        return@withContext null
                    }
                    val body = it.body?.string() ?: return@withContext null
                    android.util.Log.d("LastfmService", "fetchJson success: ${body.take(200)}...")
                    JsonParser.parseString(body).asJsonObject
                }
            } catch (ex: Exception) {
                LocalLogger.error("fetchJson exception: ${ex.message}", tag = "LastfmService")
                observabilityService.trackError("LastfmService", "lastfm_fetch_failure: ${ex.message}")
                null
            }
        }
    }

    private suspend fun fetchItunesArtwork(
        term: String,
        artist: String,
        entity: String,
        album: String? = null,
        outrosNomes: Collection<String> = emptyList(),
    ): String? {
        val query = java.net.URLEncoder.encode(term, "UTF-8")
        val url = "https://itunes.apple.com/search?term=$query&entity=$entity&limit=8"
        val json = fetchJson(url) ?: return null
        return capaDoItunes(json, artist, album, outrosNomes)
    }

    private suspend fun fetchDeezerArtistImage(artist: String): String? {
        val query = java.net.URLEncoder.encode(artist, "UTF-8")
        val url = "https://api.deezer.com/search/artist?q=$query&limit=5"
        val json = fetchJson(url) ?: return null
        val data = json.getAsJsonArray("data") ?: return null
        return data.map { it.asJsonObject }
            .firstOrNull { mesmoArtista(it.get("name")?.asString, artist) }
            ?.get("picture_big")?.asString
    }

    private suspend fun fetchDeezerAlbumCover(artist: String, album: String, outrosNomes: Collection<String>): String? {
        val query = java.net.URLEncoder.encode("$artist $album", "UTF-8")
        val url = "https://api.deezer.com/search/album?q=$query&limit=5"
        val json = fetchJson(url) ?: return null
        return capaDoDeezer(json, artist, album, outrosNomes)
    }

    private suspend fun fetchDeezerTrackCover(artist: String, title: String): String? {
        val query = java.net.URLEncoder.encode("$artist $title", "UTF-8")
        val url = "https://api.deezer.com/search/track?q=$query&limit=5"
        val json = fetchJson(url) ?: return null
        return capaDoDeezer(json, artist)
    }
}
