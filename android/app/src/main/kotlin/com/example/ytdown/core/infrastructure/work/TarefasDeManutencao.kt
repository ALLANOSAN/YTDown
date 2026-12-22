package com.example.ytdown.core.infrastructure.work

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.WorkerParameters
import com.example.ytdown.core.business.ArtworkEnricher
import com.example.ytdown.core.business.RecuperadorDeBiblioteca
import com.example.ytdown.core.business.RenomeadorDeArquivos
import com.example.ytdown.services.DatabaseService
import com.example.ytdown.ui.MaintenanceFeedback
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject

// Capas, Recuperar e Renomear rodavam no viewModelScope da tela e morriam
// quando o Android fechava o app em segundo plano. Como o Reparar Tags, agora
// sao trabalhos em primeiro plano na fila unica de [ManutencaoWorker].

/** "Capas": busca e embute a capa certa em toda a biblioteca. */
@HiltWorker
class CapasWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val enriquecedor: ArtworkEnricher,
    private val databaseService: DatabaseService,
) : ManutencaoWorker(context, params) {

    override val titulo = "Buscando capas"
    override val tituloDoFim = "Busca de capas concluída"
    override val nomeDaTarefa = "Busca de capas"
    override val notifId = 1004

    override suspend fun executar(progresso: (Float, String) -> Unit): String {
        val total = databaseService.getLibraryAudios().size
        val r = enriquecedor.enrichAll(progresso)
        pendentes = r.pendentes
        return MaintenanceFeedback.reparo(
            total, r.atualizados, r.pulados, r.falhas,
            semResposta = r.semResposta, pendentes = r.pendentes, semCapa = r.semCapa,
        )
    }
}

/** "Recuperar arquivos": m4a estragados e capas da chave "artista sem album". */
@HiltWorker
class RecuperacaoWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val recuperador: RecuperadorDeBiblioteca,
) : ManutencaoWorker(context, params) {

    override val titulo = "Recuperando arquivos"
    override val tituloDoFim = "Recuperação concluída"
    override val nomeDaTarefa = "Recuperação"
    override val notifId = 1006

    override suspend fun executar(progresso: (Float, String) -> Unit): String {
        val r = recuperador.recuperar(progresso)
        return MaintenanceFeedback.recuperacao(r.arquivosRecuperados, r.capasDescartadas, r.falhas)
    }
}

/** "Renomear arquivos": so quando o usuario pede — nunca automatico. */
@HiltWorker
class RenomeacaoWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val renomeador: RenomeadorDeArquivos,
) : ManutencaoWorker(context, params) {

    override val titulo = "Renomeando arquivos"
    override val tituloDoFim = "Renomeação concluída"
    override val nomeDaTarefa = "Renomeação"
    override val notifId = 1008

    override suspend fun executar(progresso: (Float, String) -> Unit): String =
        renomeador.renomear(progresso).mensagem()
}
