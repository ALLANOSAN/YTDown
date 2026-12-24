package com.example.ytdown.services

import kotlinx.coroutines.*
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import javax.inject.Inject
import javax.inject.Singleton

/** Capas do Cover Art Archive (https://musicbrainz.org/doc/Cover_Art_Archive/API). */
@Singleton
class CoverArtArchiveService @Inject constructor() {

    companion object {
        private const val BASE_URL = "https://coverartarchive.org"
        private const val USER_AGENT = "YTDown/1.0.0 (allanosan@email.com)"

        // Delay obrigatório para respeitar rate limit do MusicBrainz
        private const val REQUEST_DELAY_MS = 1100L
        private const val TIMEOUT_MS = 15000
    }

    /** Baixa os bytes da melhor capa do release group (ou do release), ou null. */
    suspend fun downloadAlbumArt(releaseGroupMBID: String, releaseMBID: String? = null): ByteArray? = withContext(Dispatchers.IO) {
        try {
            val coverUrl = getBestCover(releaseGroupMBID, releaseMBID) ?: return@withContext null
            get(coverUrl) { if (it.responseCode == 200) it.inputStream.readBytes() else null }
        } catch (e: Exception) {
            null
        }
    }

    /** Tenta a capa frontal do release group, depois a do release, depois uma nova leitura das imagens do grupo. */
    private suspend fun getBestCover(releaseGroupMBID: String, releaseMBID: String?): String? {
        getFrontCover(releaseGroupMBID)?.let { return it }
        releaseMBID?.let { id -> getCoverByRelease(id)?.let { return it } }
        val imagens = imagensDoGrupo(releaseGroupMBID).orEmpty()
        val frente = imagens.find { it.optBoolean("front", false) }?.optJSONObject("thumbnails")
        val primeira = imagens.firstOrNull()
        return frente?.texto("500")
            ?: frente?.texto("250")
            ?: primeira?.optJSONObject("thumbnails")?.texto("500")
            ?: primeira?.optJSONObject("thumbnails")?.texto("250")
            ?: primeira?.texto("image")
    }

    /** Capa frontal do release group (500px, senão a original); sem 'front' explícito, a primeira imagem. */
    private suspend fun getFrontCover(releaseGroupMBID: String): String? {
        val imagens = imagensDoGrupo(releaseGroupMBID) ?: return null
        val image = imagens.find { it.optBoolean("front", false) } ?: imagens.firstOrNull() ?: return null
        return image.optJSONObject("thumbnails")?.texto("500") ?: image.texto("image")
    }

    /** As imagens do release group; null quando não respondeu 200 ou a resposta não leu. */
    private suspend fun imagensDoGrupo(releaseGroupMBID: String): List<JSONObject>? = try {
        delay(REQUEST_DELAY_MS)
        get("$BASE_URL/release-group/$releaseGroupMBID", json = true) { connection ->
            if (connection.responseCode != 200) return@get null
            val images = JSONObject(connection.inputStream.bufferedReader().readText()).optJSONArray("images")
                ?: return@get null
            (0 until images.length()).map { images.getJSONObject(it) }
        }
    } catch (e: Exception) {
        null
    }

    /**
     * URL da capa frontal de um release, lida do Location do 307. Sem desligar o redirecionamento o
     * HttpURLConnection seguia o 307 sozinho, chegava no 200 e o Location vinha null: nunca funcionou.
     */
    private suspend fun getCoverByRelease(releaseMBID: String): String? = try {
        delay(REQUEST_DELAY_MS)
        get("$BASE_URL/release/$releaseMBID/front", seguirRedirecionamento = false) { connection ->
            if (connection.responseCode in setOf(200, 302, 307)) connection.getHeaderField("Location") else null
        }
    } catch (e: Exception) {
        null
    }

    /**
     * optString devolve "" (nunca null) para chave ausente: com ele o `?:` nunca caia na miniatura de
     * 250 nem na imagem original, e um "" saia como "achei a capa" e pulava as outras estrategias.
     */
    private fun JSONObject.texto(chave: String): String? = optString(chave).takeIf { it.isNotBlank() }

    private fun <T> get(
        url: String,
        json: Boolean = false,
        seguirRedirecionamento: Boolean = true,
        ler: (HttpURLConnection) -> T,
    ): T {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            instanceFollowRedirects = seguirRedirecionamento
            setRequestProperty("User-Agent", USER_AGENT)
            if (json) setRequestProperty("Accept", "application/json")
            connectTimeout = TIMEOUT_MS
            readTimeout = TIMEOUT_MS
        }
        return try {
            ler(connection)
        } finally {
            connection.disconnect()
        }
    }
}
