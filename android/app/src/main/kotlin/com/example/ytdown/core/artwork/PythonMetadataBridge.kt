package com.example.ytdown.core.artwork

import com.chaquo.python.Python
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton
import org.json.JSONObject

@Singleton
class PythonMetadataBridge @Inject constructor() {

    /**
     * Centraliza a escrita de tags e arte de capa via pipeline Python/Mutagen.
     */
    suspend fun updateMusicMetadata(
        audioPath: String,
        title: String,
        artist: String,
        album: String,
        coverPath: String? = null,
        year: String? = null,
        trackNumber: String? = null,
        discNumber: String? = null
    ): Boolean = withContext(Dispatchers.IO) {
        val py = Python.getInstance()
        val module = py.getModule("metadata")

        // Chama a função rewrite_file_metadata com todos os campos
        val result = module.callAttr(
            "rewrite_file_metadata",
            audioPath, title, artist, album, coverPath, null, year, trackNumber, discNumber
        )

        val json = JSONObject(result.toString())
        json.optBoolean("success", false)
    }

    /**
     * Escreve metadados completos no arquivo, usado pelo ArtworkEnricher
     * e BatchMetadataFixWorker. Aceita artwork local em vez de URL.
     */
    suspend fun writeFullMetadata(
        path: String,
        title: String,
        artist: String,
        album: String,
        year: String? = null,
        trackNumber: String? = null,
        discNumber: String? = null,
        albumArt: String? = null
    ): Boolean = withContext(Dispatchers.IO) {
        val py = Python.getInstance()
        val module = py.getModule("metadata")

        // rewrite_file_metadata aceita artwork_url (String?). Se albumArt for local,
        // passamos como artwork_url. O Mutagen embeda a imagem.
        val result = module.callAttr(
            "rewrite_file_metadata",
            path, title, artist, album, albumArt, null, year, trackNumber, discNumber
        )

        val json = JSONObject(result.toString())
        json.optBoolean("success", false)
    }

    /**
     * Embed de capa de álbum específica usando o pipeline existente.
     */
    /**
     * Preenche o artista do album (aART/TPE2) com o artista da faixa quando
     * esta vazio, sem reescrever mais nada. 275 faixas do aparelho tinham o
     * campo vazio, gravado por um escritor antigo, e o Reparar Tags nao as
     * reescreve porque o album delas ja esta certo.
     *
     * @return true se o arquivo foi alterado
     */
    suspend fun completarArtistaDoAlbum(
        audioPath: String,
        campos: CamposQueFaltam = CamposQueFaltam(),
    ): Boolean = withContext(Dispatchers.IO) {
        val module = Python.getInstance().getModule("metadata")
        val json = JSONObject(
            module.callAttr(
                "completar_artista_do_album", audioPath, null,
                campos.ano, campos.faixa, campos.disco,
            ).toString()
        )
        json.optBoolean("changed", false)
    }

    /**
     * [completarArtistaDoAlbum] sobre o descritor de um arquivo SAF, sem copia.
     * O descritor continua de quem abriu. Devolve null se o Python recusou
     * (ex.: mp3) ou falhou — quem chama volta para o caminho com copia.
     */
    suspend fun completarArtistaDoAlbumFd(
        fd: Int,
        campos: CamposQueFaltam = CamposQueFaltam(),
    ): Boolean? = withContext(Dispatchers.IO) {
        val module = Python.getInstance().getModule("metadata")
        // O nome so diz o formato ao Python; quem chama ja confirmou que e m4a.
        val json = JSONObject(
            module.callAttr(
                "completar_artista_do_album_fd", fd, "faixa.m4a",
                campos.ano, campos.faixa, campos.disco,
            ).toString()
        )
        if (json.optBoolean("success", false)) json.optBoolean("changed", false) else null
    }

    suspend fun embedAlbumArtwork(audioPath: String, coverPath: String): Boolean = withContext(Dispatchers.IO) {
        val py = Python.getInstance()
        val module = py.getModule("metadata")
        val result = module.callAttr("embed_album_art", audioPath, coverPath)
        
        val json = JSONObject(result.toString())
        json.optBoolean("success", false)
    }

    /**
     * Extrai a capa embutida de um arquivo de áudio para o cache.
     */
    suspend fun extractEmbeddedArtwork(audioPath: String, outputPath: String): Boolean = withContext(Dispatchers.IO) {
        val py = Python.getInstance()
        val module = py.getModule("metadata")
        val result = module.callAttr("extract_embedded_artwork", audioPath, outputPath)
        
        val json = JSONObject(result.toString())
        json.optBoolean("success", false)
    }

    /**
     * Extração inteligente de metadata via nome de arquivo como fallback.
     */
    fun extractMetadataFromFilename(filename: String): Map<String, String> {
        val py = Python.getInstance()
        val module = py.getModule("metadata")
        return try {
            val result = module.callAttr("extract_metadata_from_filename", filename).toString()
            val json = JSONObject(result)
            mapOf(
                "artist" to json.optString("artist", ""),
                "title" to json.optString("title", filename)
            )
        } catch (e: Exception) {
            mapOf("artist" to "", "title" to filename)
        }
    }

    /**
     * Lê metadados existentes de um arquivo de áudio.
     * Se já tiver título, artista e álbum, o arquivo não precisa ser enriquecido.
     */
    fun readExistingMetadata(path: String): Map<String, String?> {
        val py = Python.getInstance()
        val module = py.getModule("metadata")
        return try {
            val result = module.callAttr("read_file_metadata", path).toString()
            val json = JSONObject(result)
            
            fun optStringSafe(key: String): String? {
                val value = json.optString(key, "")
                return if (value == "null" || value.isBlank()) null else value
            }

            mapOf(
                "title" to optStringSafe("title"),
                "artist" to optStringSafe("artist"),
                "album" to optStringSafe("album"),
                "track_number" to optStringSafe("track_number"),
                "disc_number" to optStringSafe("disc_number"),
                "year" to optStringSafe("year"),
                "has_artwork" to json.optBoolean("has_artwork", false).toString()
            )
        } catch (e: Exception) {
            mapOf(
                "title" to null, "artist" to null, "album" to null,
                "track_number" to null, "disc_number" to null, "year" to null
            )
        }
    }
}

/**
 * Ano, faixa e disco a gravar SO se o arquivo nao tiver. O Reparar Tags pula
 * faixa com album certo, e sem isto ela nunca ganhava ano nem numero.
 */
data class CamposQueFaltam(
    val ano: String? = null,
    val faixa: String? = null,
    val disco: String? = null,
)
