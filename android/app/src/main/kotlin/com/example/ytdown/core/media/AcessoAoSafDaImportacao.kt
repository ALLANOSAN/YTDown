package com.example.ytdown.core.media

import android.content.Context
import android.net.Uri
import com.example.ytdown.core.artwork.CamposQueFaltam
import com.example.ytdown.core.artwork.PythonMetadataBridge
import com.example.ytdown.utils.LocalLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.net.URLDecoder

/** Tag de log do pipeline de importacao (mesma do MediaImportProcessor). */
internal const val TAG_IMPORTACAO = "ImportProcessor"

/**
 * Acesso aos arquivos `content://` (SAF) do pipeline de importacao: copia para o cache e
 * devolve ao documento original, e completa o artista do album pelo descritor ou pela copia.
 */
internal class AcessoAoSafDaImportacao(private val context: Context) {

    /**
     * Enriquece um arquivo acessivel so por `content://`: copia para o cache, roda o pipeline
     * na copia e devolve. Se a devolucao falhar, os metadados ainda ficam no banco.
     */
    suspend fun processarViaSaf(safUri: String, processar: suspend (String) -> Unit) =
        withContext(Dispatchers.IO) {
            val uri = Uri.parse(safUri)
            val entrada = try {
                context.contentResolver.openInputStream(uri)
            } catch (e: Exception) {
                LocalLogger.error("SAF ilegível: $safUri", e, TAG_IMPORTACAO)
                null
            } ?: return@withContext

            // Copia crua primeiro: o formato sai do CONTEUDO. O metadata.py escolhe o gravador pela
            // extensao, e tanto a URI (sem ponto) quanto o MediaStore (audio/mpeg para m4a estragado) mentem.
            val crua = File.createTempFile("enrich_", ".bin", context.cacheDir)
            var temp: File? = null
            try {
                entrada.use { input -> crua.outputStream().use { input.copyTo(it) } }
                val cabecalho = lerCabecalho(crua)
                val ext = CabecalhoDeAudio.extensao(cabecalho)
                    ?: extensaoDoAudio(context.contentResolver.getType(uri), safUri)
                if (ext == null) {
                    LocalLogger.warning("SAF com formato que o Mutagen nao grava: $safUri", tag = TAG_IMPORTACAO)
                    return@withContext
                }
                temp = File(context.cacheDir, crua.nameWithoutExtension + ".$ext")
                // m4a com ID3 colado na frente (bug antigo do chute ".mp3"): corta ate o `ftyp`.
                val inicio = CabecalhoDeAudio.inicioDoMp4(cabecalho)
                if (inicio != null) {
                    crua.inputStream().use { input ->
                        input.skipNBytesCompat(inicio.toLong())
                        temp.outputStream().use { input.copyTo(it) }
                    }
                    LocalLogger.warning(
                        "m4a estragado recuperado ($inicio bytes de ID3 removidos): $safUri",
                        tag = TAG_IMPORTACAO,
                    )
                } else {
                    crua.copyTo(temp, overwrite = true)
                }

                processar(temp.absolutePath)

                try {
                    if (!devolverAoSaf(temp, uri)) {
                        LocalLogger.warning("SAF sem stream de escrita: $safUri", tag = TAG_IMPORTACAO)
                    }
                } catch (e: Exception) {
                    LocalLogger.error(
                        "Metadados ficaram só no banco, SAF não aceitou escrita: $safUri",
                        e,
                        TAG_IMPORTACAO,
                    )
                }
            } finally {
                crua.delete()
                temp?.delete()
            }
        }

    /**
     * Preenche so o artista do album, sem MusicBrainz nem reescrever o resto.
     *
     * A biblioteca do aparelho e SAF: o `content://` vai para uma copia e so volta se o
     * arquivo mudou — sem isso o reparo regravaria a biblioteca inteira a cada rodada.
     */
    suspend fun completarArtistaDoAlbum(
        audioPath: String,
        campos: CamposQueFaltam,
        python: PythonMetadataBridge,
        tagsPeloDescritor: TagsPeloDescritor,
    ): Boolean = withContext(Dispatchers.IO) {
        if (!audioPath.startsWith("content://")) {
            return@withContext File(audioPath).isFile &&
                python.completarArtistaDoAlbum(audioPath, campos)
        }
        val uri = Uri.parse(audioPath)
        // m4a sadio vai pelo descritor: sem as duas copias de ~4 MB por faixa pulada pelo Reparar Tags.
        tagsPeloDescritor.completarArtistaDoAlbum(uri, campos)?.let { return@withContext it }
        val crua = File.createTempFile("albumartist_", ".bin", context.cacheDir)
        var temp: File? = null
        try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                crua.outputStream().use { input.copyTo(it) }
            } ?: return@withContext false
            val cabecalho = lerCabecalho(crua)
            // m4a com ID3 colado na frente fica para o reparo completo, que o recorta.
            if (CabecalhoDeAudio.inicioDoMp4(cabecalho) != null) return@withContext false
            val ext = CabecalhoDeAudio.extensao(cabecalho) ?: return@withContext false
            temp = File(context.cacheDir, crua.nameWithoutExtension + ".$ext")
            crua.copyTo(temp, overwrite = true)
            python.completarArtistaDoAlbum(temp.absolutePath, campos) && devolverAoSaf(temp, uri)
        } finally {
            crua.delete()
            temp?.delete()
        }
    }

    /** Regrava [uri] com o conteudo de [origem]; false se o SAF nao deu stream de escrita. */
    private fun devolverAoSaf(origem: File, uri: Uri): Boolean =
        // "wt" trunca: "w" deixava o fim do arquivo antigo colado no novo.
        context.contentResolver.openOutputStream(uri, "wt")?.use { output ->
            origem.inputStream().use { it.copyTo(output) }
            true
        } ?: false

    private fun lerCabecalho(arquivo: File): ByteArray =
        arquivo.inputStream().use { CabecalhoDeAudio.lerInicio(it) }

    /** skip() pode pular menos que o pedido; skipNBytes so existe no Android 13+. */
    private fun InputStream.skipNBytesCompat(n: Long) {
        var restante = n
        while (restante > 0) {
            val pulados = skip(restante)
            if (pulados > 0) {
                restante -= pulados
            } else {
                if (read() < 0) return
                restante--
            }
        }
    }

    companion object {
        /**
         * Extensao da copia temporaria de um `content://`: pelo tipo MIME; sem ele, pelo nome
         * do documento. So os formatos que o metadata.py grava — fora disso, nulo.
         */
        fun extensaoDoAudio(mimeType: String?, safUri: String): String? {
            when (mimeType?.lowercase()) {
                "audio/mpeg", "audio/mp3" -> return "mp3"
                "audio/mp4", "audio/m4a", "audio/x-m4a" -> return "m4a"
            }
            if (mimeType != null && mimeType != "application/octet-stream") return null
            val nome = URLDecoder.decode(safUri.substringAfterLast('/'), "UTF-8")
            return nome.substringAfterLast('.', "").lowercase().takeIf { it in setOf("mp3", "m4a", "mp4") }
        }
    }
}
