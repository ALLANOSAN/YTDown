package com.example.ytdown.core.artwork

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import coil.ImageLoader
import coil.decode.DataSource
import coil.decode.ImageSource
import coil.fetch.FetchResult
import coil.fetch.Fetcher
import coil.fetch.SourceResult
import coil.key.Keyer
import coil.request.Options
import com.example.ytdown.core.domain.DownloadItemEntity
import okio.Buffer
import okio.Path.Companion.toOkioPath
import java.io.File

/** Capa de uma faixa: a embutida no arquivo de audio; o cache so quando o arquivo nao tem. */
data class CapaDaFaixa(val audio: String?, val cache: String?, val album: String?)

/** Nulo quando nao ha de onde tirar capa (a tela mostra o icone). Video nao tem capa embutida. */
fun DownloadItemEntity.capa(): CapaDaFaixa? {
    // exportedPath primeiro: e o arquivo que o usuario ouve.
    val audio = listOfNotNull(exportedPath, outputPath).firstOrNull { it.isNotBlank() }.takeIf { type == 0 }
    val cache = albumArtPath?.takeIf { it.isNotBlank() }
    return if (audio == null && cache == null) null else CapaDaFaixa(audio, cache, album)
}

/** Bytes da capa embutida; nulo se nao houver ou o arquivo nao puder ser lido. */
fun lerCapaEmbutida(context: Context, audio: String): ByteArray? {
    val leitor = MediaMetadataRetriever()
    return runCatching {
        if (audio.startsWith("content://")) leitor.setDataSource(context, Uri.parse(audio))
        else leitor.setDataSource(audio)
        leitor.embeddedPicture
    }.getOrNull().also { runCatching { leitor.release() } }
}

class CapaDaFaixaFetcher(private val capa: CapaDaFaixa, private val options: Options) : Fetcher {
    override suspend fun fetch(): FetchResult? {
        capa.audio?.let { lerCapaEmbutida(options.context, it) }?.let { bytes ->
            return SourceResult(ImageSource(Buffer().write(bytes), options.context), null, DataSource.DISK)
        }
        val arquivo = capa.cache?.let(::File)?.takeIf { it.isFile } ?: return null
        return SourceResult(ImageSource(arquivo.toOkioPath()), null, DataSource.DISK)
    }

    class Factory : Fetcher.Factory<CapaDaFaixa> {
        override fun create(data: CapaDaFaixa, options: Options, imageLoader: ImageLoader): Fetcher =
            CapaDaFaixaFetcher(data, options)
    }
}

/** Chave do cache em memoria: muda quando o album ou a capa da faixa mudam. */
class CapaDaFaixaKeyer : Keyer<CapaDaFaixa> {
    override fun key(data: CapaDaFaixa, options: Options) = "capa:${data.audio}|${data.cache}|${data.album}"
}
