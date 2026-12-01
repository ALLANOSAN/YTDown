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
    fun mensagem(): String {
        if (renomeados == 0 && falhas == 0 && semArquivo == 0) {
            return "Nada a renomear: os $jaCertos arquivos já seguem \"Artista - Título\""
        }
        val partes = mutableListOf("$renomeados arquivo(s) renomeado(s)")
        if (jaCertos > 0) partes += "$jaCertos já estavam certos"
        if (falhas > 0) partes += "$falhas falha(s)"
        if (semArquivo > 0) partes += "$semArquivo sem arquivo"
        return partes.joinToString(" · ")
    }
}

/**
 * Botao "Renomear arquivos" — o nome no disco passa a seguir as tags ja
 * corrigidas ("Artista - Titulo.ext"). So roda quando o usuario pede: mexer
 * no nome de toda a biblioteca sem aviso quebraria playlists de outros apps.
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

            // exportedPath primeiro: e o arquivo que o usuario ouve; o
            // outputPath de download exportado e so a pasta de destino.
            val candidatos = listOfNotNull(item.exportedPath, item.outputPath).filter { it.isNotBlank() }
            val alvo = candidatos.firstOrNull { arquivos.nomeAtual(it) != null }
            if (alvo == null) {
                semArquivo++
                return@forEachIndexed
            }
            val atual = arquivos.nomeAtual(alvo)!!
            val base = NomeDeArquivo.canonico(item.artist, item.title)
            if (base.isEmpty()) {
                jaCertos++
                return@forEachIndexed
            }
            val ext = atual.substringAfterLast('.', "")
            if (NomeDeArquivo.livre(base, ext, emptySet()) == atual) {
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
                if (alvo == item.exportedPath) item.copy(exportedPath = novoCaminho)
                else item.copy(outputPath = novoCaminho)
            )
            renomeados++
        }
        return RenomeacaoSummary(renomeados, jaCertos, falhas, semArquivo)
    }
}
