package com.example.ytdown.core.business

import com.example.ytdown.core.domain.DownloadItemEntity
import java.io.File

/**
 * Onde (e se) dá para reescrever as tags de um item. O guard anterior juntava SAF, arquivo
 * sumido e falha real em `failed++`, sem log: "0 de 626 · 626 falharam" não dizia a causa.
 */
sealed interface RepairTarget {

    /** Caminho de arquivo comum, regravável direto pelo Mutagen. */
    data class Arquivo(val path: String) : RepairTarget

    /** Só existe como `content://`: reescrita direta não se aplica. */
    data object Saf : RepairTarget

    /** Sem caminho utilizável, ou o arquivo não está mais lá. */
    data object SemArquivo : RepairTarget

    companion object {
        /**
         * Prefere `exportedPath` (o arquivo que o usuário ouve) e cai para `outputPath`; se o
         * exportado é `content://` mas o interno existe, repara pelo interno.
         * @param existe injetado para manter a regra testável sem tocar o disco.
         */
        fun resolver(outputPath: String, exportedPath: String?, existe: (String) -> Boolean): RepairTarget {
            val candidatos = listOf(exportedPath, outputPath).mapNotNull { it?.trim()?.takeIf(String::isNotEmpty) }
            if (candidatos.isEmpty()) return SemArquivo
            candidatos.firstOrNull { !it.startsWith("content://") && existe(it) }?.let { return Arquivo(it) }
            // SAF tem precedência na explicação: é limitação conhecida, não arquivo perdido.
            return if (candidatos.any { it.startsWith("content://") }) Saf else SemArquivo
        }

        /** [resolver] olhando o disco; isFile porque download exportado guarda a PASTA em outputPath. */
        fun noDisco(item: DownloadItemEntity): RepairTarget =
            resolver(item.outputPath, item.exportedPath) { it.startsWith("content://") || File(it).isFile }

        /** Caminho a enriquecer: o arquivo comum ou, em SAF, o `content://` exportado. Null sem arquivo. */
        fun caminhoParaEnriquecer(item: DownloadItemEntity): String? = when (val alvo = noDisco(item)) {
            is Arquivo -> alvo.path
            Saf -> item.exportedPath?.takeIf { it.startsWith("content://") } ?: item.outputPath
            SemArquivo -> null
        }
    }
}
