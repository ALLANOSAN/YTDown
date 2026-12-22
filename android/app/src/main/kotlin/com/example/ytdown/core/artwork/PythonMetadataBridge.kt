package com.example.ytdown.core.artwork

import com.chaquo.python.Python
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class PythonMetadataBridge @Inject constructor() {

    private fun metadata() = Python.getInstance().getModule("metadata")

    private suspend fun chamar(funcao: String, vararg args: Any?): JSONObject =
        withContext(Dispatchers.IO) { JSONObject(metadata().callAttr(funcao, *args).toString()) }

    /** Metadados completos no arquivo (ArtworkEnricher, BatchMetadataFixWorker); [albumArt] pode ser local. */
    suspend fun writeFullMetadata(
        path: String,
        title: String,
        artist: String,
        album: String,
        year: String? = null,
        trackNumber: String? = null,
        discNumber: String? = null,
        albumArt: String? = null,
    ): Boolean =
        // A capa local vai como artwork_url: o Mutagen embute a imagem.
        chamar("rewrite_file_metadata", path, title, artist, album, albumArt, null, year, trackNumber, discNumber)
            .optBoolean("success", false)

    /**
     * Preenche o artista do album (aART/TPE2) quando vazio, sem reescrever mais nada: 275 faixas
     * tinham o campo vazio e o Reparar Tags nao as reescreve (o album ja esta certo). true se mudou.
     */
    suspend fun completarArtistaDoAlbum(audioPath: String, campos: CamposQueFaltam = CamposQueFaltam()): Boolean =
        chamar("completar_artista_do_album", audioPath, null, campos.ano, campos.faixa, campos.disco)
            .optBoolean("changed", false)

    /**
     * [completarArtistaDoAlbum] sobre o descritor de um arquivo SAF, sem copia (o descritor segue de
     * quem abriu). Null se o Python recusou (ex.: mp3) ou falhou: quem chama volta para a copia.
     */
    suspend fun completarArtistaDoAlbumFd(fd: Int, campos: CamposQueFaltam = CamposQueFaltam()): Boolean? {
        // O nome so diz o formato ao Python; quem chama ja confirmou que e m4a.
        val json = chamar("completar_artista_do_album_fd", fd, "faixa.m4a", campos.ano, campos.faixa, campos.disco)
        return if (json.optBoolean("success", false)) json.optBoolean("changed", false) else null
    }

    suspend fun embedAlbumArtwork(audioPath: String, coverPath: String): Boolean =
        chamar("embed_album_art", audioPath, coverPath).optBoolean("success", false)

    /** Extrai a capa embutida de um arquivo de áudio para o cache. */
    suspend fun extractEmbeddedArtwork(audioPath: String, outputPath: String): Boolean =
        chamar("extract_embedded_artwork", audioPath, outputPath).optBoolean("success", false)

    /** Artista e título pelo nome de arquivo, como fallback. */
    fun extractMetadataFromFilename(filename: String): Map<String, String> {
        val module = metadata()
        return try {
            val json = JSONObject(module.callAttr("extract_metadata_from_filename", filename).toString())
            mapOf("artist" to json.optString("artist", ""), "title" to json.optString("title", filename))
        } catch (e: Exception) {
            mapOf("artist" to "", "title" to filename)
        }
    }

    /** Metadados existentes do arquivo; com título, artista e álbum ele não precisa ser enriquecido. */
    fun readExistingMetadata(path: String): Map<String, String?> {
        val module = metadata()
        val campos = listOf("title", "artist", "album", "track_number", "disc_number", "year")
        return try {
            val json = JSONObject(module.callAttr("read_file_metadata", path).toString())
            campos.associateWith { key -> json.optString(key, "").takeUnless { it == "null" || it.isBlank() } } +
                ("has_artwork" to json.optBoolean("has_artwork", false).toString())
        } catch (e: Exception) {
            campos.associateWith { null }
        }
    }
}

/** Ano, faixa e disco a gravar SO se o arquivo nao tiver: o Reparar Tags pula faixa com album certo. */
data class CamposQueFaltam(
    val ano: String? = null,
    val faixa: String? = null,
    val disco: String? = null,
)
