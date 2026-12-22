package com.example.ytdown.core.infrastructure.work

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.WorkerParameters
import com.example.ytdown.core.business.MetadataRepairer
import com.example.ytdown.services.DatabaseService
import com.example.ytdown.ui.MaintenanceFeedback
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject

/**
 * "Reparar Tags" em segundo plano. Rodava no viewModelScope da tela: sair do
 * app parava o reparo no meio. Notificacao, fila e erro: [ManutencaoWorker].
 */
@HiltWorker
class RepairWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val repairer: MetadataRepairer,
    private val databaseService: DatabaseService,
) : ManutencaoWorker(context, params) {

    override val titulo = "Reparando tags"
    override val tituloDoFim = "Reparo de tags concluído"
    override val nomeDaTarefa = "Reparo"
    override val notifId = 1002

    override suspend fun executar(progresso: (Float, String) -> Unit): String {
        val total = databaseService.getLibraryAudios().size
        val r = repairer.repairAll(progresso)
        pendentes = r.pendentes
        return MaintenanceFeedback.reparo(
            total, r.repaired, r.skipped, r.failed, r.semArquivo, r.semResposta,
            pendentes = r.pendentes, naoEncontradas = r.naoEncontradas,
            recusadasPeloMusicBrainz = r.recusadasPeloMusicBrainz,
        )
    }
}
