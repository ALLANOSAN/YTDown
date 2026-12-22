package com.example.ytdown.services

import com.example.ytdown.utils.LocalLogger
import com.example.ytdown.utils.MetadataUtils
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Capas de album/faixa e foto de artista. O nome ficou, mas o Last.fm saiu (passou a exigir
 * assinatura paga): consulta iTunes, Deezer e, por ultimo, TheAudioDB.
 */
@Singleton
class LastfmService @Inject constructor(
    private val observabilityService: ObservabilityService
) {
    private val client = OkHttpClient()
    private val cache = mutableMapOf<String, String?>()

    suspend fun getArtistImage(artist: String): String? {
        if (artist.isBlank()) return null
        return resolveCache("artist:$artist") {
            fetchItunesArtwork(artist, artist, entity = "musicArtist")
                ?: fetchDeezerArtistImage(artist)
                ?: fetchAudioDbArtistImage(artist)
        }
    }

    /** @param outrosNomes outros nomes da banda (ex.: o do titulo do video); valem so com o album batendo. */
    suspend fun getAlbumCover(artist: String, album: String, outrosNomes: Collection<String> = emptyList()): String? {
        if (artist.isBlank() || album.isBlank()) return null
        LocalLogger.debug("getAlbumCover called: artist=\"$artist\" album=\"$album\"", tag = TAG)
        return resolveCache("album:$artist:$album:${outrosNomes.joinToString("|")}") {
            fetchItunesArtwork("$artist $album", artist, entity = "album", album = album, outrosNomes = outrosNomes)
                ?: fetchJson("$DEEZER/album?q=${enc("$artist $album")}&limit=5")
                    ?.let { capaDoDeezer(it, artist, album, outrosNomes) }
                ?: fetchAudioDbAlbumCover(artist, album, outrosNomes)
        }
    }

    suspend fun getTrackCover(artist: String, title: String): String? {
        if (artist.isBlank() || title.isBlank()) return null
        return resolveCache("track:$artist:$title") {
            fetchItunesArtwork("$artist $title", artist, entity = "musicTrack")
                ?: fetchJson("$DEEZER/track?q=${enc("$artist $title")}&limit=5")?.let { capaDoDeezer(it, artist) }
        }
    }

    private suspend fun resolveCache(key: String, loader: suspend () -> String?): String? {
        if (cache.containsKey(key)) return cache[key]
        return loader().also { cache[key] = it }
    }

    companion object {
        private const val TAG = "LastfmService"
        private const val AUDIODB = "https://www.theaudiodb.com/api/v1/json/123"
        private const val DEEZER = "https://api.deezer.com/search"

        private fun enc(valor: String): String = URLEncoder.encode(valor, "UTF-8")

        /** Texto do campo, ou null se ausente ou `null` no JSON. */
        private fun JsonObject.texto(campo: String): String? = get(campo)?.takeIf { !it.isJsonNull }?.asString

        private fun JsonElement?.objetos(): List<JsonObject> =
            this?.takeIf { it.isJsonArray }?.asJsonArray?.map { it.asJsonObject }.orEmpty()

        /**
         * iTunes e Deezer fazem busca textual: "David Carvalho Desesperado" devolvia um disco de
         * "Adriano Carvalho". So vale resultado do artista buscado; sem nenhum, nao ha capa.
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
         * Resultado do artista buscado, ou de outro nome da mesma banda ([outrosNomes]) com o album
         * batendo: "Rez Band" no Deezer e "Resurrection Band" no Discogs sao a mesma banda.
         */
        private fun doArtista(
            artistaEncontrado: String?,
            albumEncontrado: String?,
            artista: String,
            album: String?,
            outrosNomes: Collection<String>,
        ): Boolean = mesmoArtista(artistaEncontrado, artista) ||
            (mesmoAlbum(albumEncontrado, album) && outrosNomes.any { mesmoArtista(artistaEncontrado, it) })

        /** Capa do TheAudioDB: so do artista (ou outro nome dele) e do album buscado (nome exato no plano gratuito). */
        internal fun capaDoAudioDb(
            json: JsonObject,
            artista: String,
            album: String,
            outrosNomes: Collection<String> = emptyList(),
        ): String? = json.get("album").objetos()
            .firstOrNull {
                val nome = it.texto("strArtist")
                mesmoAlbum(it.texto("strAlbum"), album) && (mesmoArtista(nome, artista) || outrosNomes.any { n -> mesmoArtista(nome, n) })
            }
            ?.texto("strAlbumThumb")?.takeIf { it.isNotBlank() }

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
            return results.map { it.asJsonObject }
                .filter { doArtista(it["artistName"]?.asString, it["collectionName"]?.asString, artista, album, outrosNomes) }
                .firstNotNullOfOrNull { it["artworkUrl100"]?.asString?.takeIf { url -> url.isNotBlank() } }
                // Upscale de 100x100 para 300x300 (qualidade melhor pro display)
                ?.replace("100x100bb", "300x300bb")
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
        LocalLogger.debug("fetchJson: $url", tag = TAG)
        return withContext(Dispatchers.IO) {
            try {
                client.newCall(Request.Builder().url(url).build()).execute().use {
                    if (!it.isSuccessful) {
                        LocalLogger.warning("fetchJson failed: HTTP ${it.code} for $url", tag = TAG)
                        return@withContext null
                    }
                    val body = it.body?.string() ?: return@withContext null
                    LocalLogger.debug("fetchJson success: ${body.take(200)}...", tag = TAG)
                    JsonParser.parseString(body).asJsonObject
                }
            } catch (ex: Exception) {
                observabilityService.trackError(TAG, "lastfm_fetch_failure: ${ex.message}")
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
        val json = fetchJson("https://itunes.apple.com/search?term=${enc(term)}&entity=$entity&limit=8") ?: return null
        return capaDoItunes(json, artist, album, outrosNomes)
    }

    private suspend fun fetchDeezerArtistImage(artist: String): String? {
        val json = fetchJson("$DEEZER/artist?q=${enc(artist)}&limit=5") ?: return null
        val data = json.getAsJsonArray("data") ?: return null
        return data.map { it.asJsonObject }
            .firstOrNull { mesmoArtista(it.get("name")?.asString, artist) }
            ?.get("picture_big")?.asString
    }

    /** TheAudioDB, ultima opcao: chave gratuita "123" (30 pedidos/min). Tenta o artista e depois os outros nomes dele. */
    private suspend fun fetchAudioDbAlbumCover(artist: String, album: String, outrosNomes: Collection<String>): String? {
        for (nome in (listOf(artist) + outrosNomes).distinct().take(3)) {
            val json = fetchJson("$AUDIODB/searchalbum.php?s=${enc(nome)}&a=${enc(album)}") ?: continue
            capaDoAudioDb(json, artist, album, outrosNomes)?.let { return it }
        }
        return null
    }

    private suspend fun fetchAudioDbArtistImage(artist: String): String? {
        val json = fetchJson("$AUDIODB/search.php?s=${enc(artist)}") ?: return null
        return json.get("artists").objetos()
            .firstOrNull { mesmoArtista(it.texto("strArtist"), artist) }
            ?.texto("strArtistThumb")?.takeIf { it.isNotBlank() }
    }
}
