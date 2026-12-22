package com.example.ytdown.core.infrastructure.work

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.ytdown.core.media.MediaImportProcessor
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject

/**
 * Álbum, ano, faixa e capa de uma música recém-baixada. Medido (playlist de 10): baixar ~4 s, buscar
 * 10-42 s — por isso sai do download e entra na fila única de manutenção, uma por vez (MusicBrainz).
 */
@HiltWorker
class EnriquecimentoWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val processador: MediaImportProcessor,
) : ManutencaoWorker(context, params) {

    override val titulo = "Buscando álbum e capa"
    override val tituloDoFim = "Metadados atualizados"
    override val nomeDaTarefa = "Busca de metadados"
    override val notifId = 1010

    override suspend fun executar(progresso: (Float, String) -> Unit): String {
        val pedido = PedidoDeEnriquecimento.ler(inputData) ?: return "Pedido de metadados inválido"
        progresso(0f, pedido.titulo)
        // O arquivo ja e o exportado (content://): o processador copia, grava e devolve.
        processador.process(
            pedido.arquivo,
            originalTitle = pedido.titulo,
            knownArtist = pedido.artista,
            knownAlbum = pedido.album,
            forceEnrichment = true,
            downloadId = pedido.downloadId,
        )
        progresso(1f, pedido.titulo)
        return pedido.titulo
    }

    companion object {
        fun enfileirar(workManager: WorkManager, pedido: PedidoDeEnriquecimento) = ManutencaoWorker.enfileirar(
            workManager,
            OneTimeWorkRequestBuilder<EnriquecimentoWorker>().setInputData(pedido.dados()),
            precisaDeRede = true,
        )
    }
}
