package com.example.ytdown.core.business

import com.example.ytdown.utils.LocalLogger
import javax.inject.Inject
import javax.inject.Singleton

/** Acesso ao nome dos arquivos da biblioteca — `content://` (SAF/MediaStore) ou caminho. */
interface ArquivosDeAudio {
    /** Nome com extensao, ou nulo se o arquivo nao e alcancavel. */
    fun nomeAtual(caminho: String): String?

    /** Nomes ja usados na pasta do arquivo (vazio se nao da para listar). */
    fun nomesNaPasta(caminho: String): Set<String>

    /** Novo caminho/URI depois de renomear, ou nulo se o provedor recusou. */
    fun renomear(caminho: String, novoNome: String): String?
}

data class RenomeacaoSummary(
    val renomeados: Int,
    val jaCertos: Int,
    val falhas: Int,
    val semArquivo: Int,
) {
    fun mensagem(): String =
        if (renomeados == 0 && falhas == 0 && semArquivo == 0) {
            "Nada a renomear: os $jaCertos arquivos já seguem \"Artista - Título\""
        } else {
            listOfNotNull(
                "$renomeados arquivo(s) renomeado(s)",
                "$jaCertos já estavam certos".takeIf { jaCertos > 0 },
                "$falhas falha(s)".takeIf { falhas > 0 },
                "$semArquivo sem arquivo".takeIf { semArquivo > 0 },
            ).joinToString(" · ")
        }
}

/**
 * Botao "Renomear arquivos": o nome no disco passa a seguir as tags ("Artista - Titulo.ext"). So roda
 * quando o usuario pede: mexer no nome da biblioteca sem aviso quebraria playlists de outros apps.
 */
@Singleton
class RenomeadorDeArquivos @Inject constructor(
    private val biblioteca: BibliotecaDeAudio,
    private val arquivos: ArquivosDeAudio,
) {
    suspend fun renomear(onProgress: (Float, String) -> Unit): RenomeacaoSummary {
        val itens = biblioteca.itens()
        var renomeados = 0
        var jaCertos = 0
        var falhas = 0
        var semArquivo = 0

        itens.forEachIndexed { i, item ->
            onProgress((i + 1) / itens.size.toFloat(), "Renomeando: ${item.title}")

            // exportedPath primeiro: e o arquivo que o usuario ouve; o outputPath exportado e so a pasta.
            val (alvo, atual) = listOfNotNull(item.exportedPath, item.outputPath)
                .filter { it.isNotBlank() }
                .firstNotNullOfOrNull { caminho -> arquivos.nomeAtual(caminho)?.let { caminho to it } }
                ?: run {
                    semArquivo++
                    return@forEachIndexed
                }
            val base = NomeDeArquivo.canonico(item.artist, item.title)
            val ext = atual.substringAfterLast('.', "")
            if (base.isEmpty() || NomeDeArquivo.livre(base, ext, emptySet()) == atual) {
                jaCertos++
                return@forEachIndexed
            }

            val novoNome = NomeDeArquivo.livre(base, ext, arquivos.nomesNaPasta(alvo) - atual)
            val novoCaminho = try {
                arquivos.renomear(alvo, novoNome)
            } catch (e: Exception) {
                LocalLogger.error("Falha ao renomear ${item.title}", e, "RenomeadorDeArquivos")
                null
            }
            if (novoCaminho == null) {
                falhas++
                return@forEachIndexed
            }

            biblioteca.atualizar(
                if (alvo == item.exportedPath) item.copy(exportedPath = novoCaminho) else item.copy(outputPath = novoCaminho),
            )
            renomeados++
        }
        return RenomeacaoSummary(renomeados, jaCertos, falhas, semArquivo)
    }
}
