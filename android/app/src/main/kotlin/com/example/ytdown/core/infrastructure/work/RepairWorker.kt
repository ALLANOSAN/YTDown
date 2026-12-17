package com.example.ytdown.core.infrastructure.work

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.example.ytdown.core.business.MetadataRepairer
import com.example.ytdown.core.business.RepairSummary
import com.example.ytdown.services.DatabaseService
import com.example.ytdown.ui.MaintenanceFeedback
import com.example.ytdown.utils.LocalLogger
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException

/**
 * "Reparar Tags" como trabalho em primeiro plano do WorkManager.
 *
 * Rodava no viewModelScope da tela: sair do app parava o reparo no meio
 * (o Android mata o processo em segundo plano sem servico ativo). Aqui ele
 * tem notificacao de progresso e continua com a tela fechada; a tela so
 * observa o progresso e o resultado.
 */
@HiltWorker
class RepairWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val repairer: MetadataRepairer,
    private val databaseService: DatabaseService,
) : CoroutineWorker(context, params) {

    private val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    private var ultimaNotificacao = 0L

    override suspend fun doWork(): Result {
        criarCanal()
        setForeground(foregroundInfo("Preparando…", 0))
        return try {
            val total = databaseService.getLibraryAudios().size
            val r = repairer.repairAll { progresso, mensagem ->
                setProgressAsync(workDataOf(PROGRESSO to progresso, MENSAGEM to mensagem))
                // A cada faixa seria notificacao demais: o sistema limita e descarta.
                val agora = System.currentTimeMillis()
                if (agora - ultimaNotificacao > 1_000) {
                    ultimaNotificacao = agora
                    manager.notify(NOTIF_ID, notificacao(mensagem, (progresso * 100).toInt()))
                }
            }
            val texto = MaintenanceFeedback.reparo(
                total, r.repaired, r.skipped, r.failed, r.semArquivo, r.semResposta,
                pendentes = r.pendentes, naoEncontradas = r.naoEncontradas,
                recusadasPeloMusicBrainz = r.recusadasPeloMusicBrainz,
            )
            avisarFim(texto)
            Result.success(workDataOf(MENSAGEM to texto))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            LocalLogger.error("Reparo em segundo plano falhou", e, "RepairWorker")
            val texto = MaintenanceFeedback.erro("Reparo", e)
            avisarFim(texto)
            Result.failure(workDataOf(MENSAGEM to texto))
        }
    }

    private fun foregroundInfo(texto: String, progresso: Int): ForegroundInfo =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(NOTIF_ID, notificacao(texto, progresso), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(NOTIF_ID, notificacao(texto, progresso))
        }

    private fun notificacao(texto: String, progresso: Int) =
        NotificationCompat.Builder(applicationContext, CANAL)
            .setContentTitle("Reparando tags — $progresso%")
            .setContentText(texto)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setProgress(100, progresso, progresso <= 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()

    /** Resultado numa notificacao separada: a de progresso some com o servico. */
    private fun avisarFim(texto: String) {
        manager.notify(
            NOTIF_FIM_ID,
            NotificationCompat.Builder(applicationContext, CANAL)
                .setContentTitle("Reparo de tags concluído")
                .setContentText(texto)
                .setStyle(NotificationCompat.BigTextStyle().bigText(texto))
                .setSmallIcon(android.R.drawable.stat_notify_sync_noanim)
                .setAutoCancel(true)
                .build()
        )
    }

    private fun criarCanal() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        manager.createNotificationChannel(
            NotificationChannel(CANAL, "Reparo de tags", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Progresso do Reparar Tags em segundo plano"
            }
        )
    }

    companion object {
        const val NOME = "reparar_tags"
        const val PROGRESSO = "progresso"
        const val MENSAGEM = "mensagem"
        private const val CANAL = "reparo_channel"
        private const val NOTIF_ID = 1002
        private const val NOTIF_FIM_ID = 1003
    }
}
