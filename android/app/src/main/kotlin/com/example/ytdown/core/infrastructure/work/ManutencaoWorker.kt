package com.example.ytdown.core.infrastructure.work

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequest
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.example.ytdown.utils.LocalLogger
import kotlinx.coroutines.CancellationException

/**
 * Tarefa de manutencao da biblioteca (Reparar Tags, Capas, Recuperar,
 * Renomear) em primeiro plano no WorkManager.
 *
 * No viewModelScope da tela elas morriam quando o Android fechava o app em
 * segundo plano. Aqui seguem com notificacao de progresso; a tela so
 * acompanha pela fila ([AcompanhamentoDaManutencao]).
 *
 * Todas mexem nos mesmos arquivos, entao dividem uma fila unica
 * ([FILA], APPEND_OR_REPLACE): nunca rodam juntas — renomear um arquivo
 * enquanto o reparo grava nele estragaria o arquivo — e a pedida durante
 * outra espera a vez.
 */
abstract class ManutencaoWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {

    /** "Reparando tags": vai no titulo da notificacao com o percentual. */
    protected abstract val titulo: String

    /** "Reparo de tags concluído": titulo da notificacao de resultado. */
    protected abstract val tituloDoFim: String

    /** "Reparo": usado em "Reparo falhou: ...". */
    protected abstract val nomeDaTarefa: String

    /** Id da notificacao de progresso; a de resultado usa o seguinte. */
    protected abstract val notifId: Int

    /** Faz a tarefa e devolve o texto do resultado. */
    protected abstract suspend fun executar(progresso: (Float, String) -> Unit): String

    /**
     * Faixas que ficaram para depois (sem internet ou MusicBrainz fora do ar).
     * Quem implementa preenche em [executar]; com pendentes a tarefa volta
     * sozinha mais tarde ([DecisaoDaManutencao]).
     */
    protected var pendentes = 0

    private val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    private var ultimaNotificacao = 0L

    final override suspend fun doWork(): Result {
        criarCanal()
        setForeground(foregroundInfo("Preparando…", 0))
        return try {
            val texto = executar { progresso, mensagem ->
                setProgressAsync(workDataOf(PROGRESSO to progresso, MENSAGEM to mensagem))
                // A cada faixa seria notificacao demais: o sistema limita e descarta.
                val agora = System.currentTimeMillis()
                if (agora - ultimaNotificacao > 1_000) {
                    ultimaNotificacao = agora
                    manager.notify(notifId, notificacao(mensagem, (progresso * 100).toInt()))
                }
            }
            if (DecisaoDaManutencao.aoTerminar(pendentes, runAttemptCount) == DecisaoDaManutencao.Fim.TENTAR_DE_NOVO) {
                // Volta sozinha: o pedido exige internet, entao o WorkManager so
                // retoma com rede; as faixas ja conferidas ficaram gravadas.
                val aviso = "$texto · continua sozinho quando a internet voltar"
                avisarFim(aviso, pausado = true)
                return Result.retry()
            }
            avisarFim(texto)
            Result.success(workDataOf(MENSAGEM to texto))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            LocalLogger.error("$nomeDaTarefa em segundo plano falhou", e, "ManutencaoWorker")
            val texto = com.example.ytdown.ui.MaintenanceFeedback.erro(nomeDaTarefa, e)
            avisarFim(texto)
            Result.failure(workDataOf(MENSAGEM to texto))
        }
    }

    private fun foregroundInfo(texto: String, progresso: Int): ForegroundInfo =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(notifId, notificacao(texto, progresso), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(notifId, notificacao(texto, progresso))
        }

    private fun notificacao(texto: String, progresso: Int) =
        NotificationCompat.Builder(applicationContext, CANAL)
            .setContentTitle("$titulo — $progresso%")
            .setContentText(texto)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setProgress(100, progresso, progresso <= 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()

    /** Resultado numa notificacao separada: a de progresso some com o servico. */
    private fun avisarFim(texto: String, pausado: Boolean = false) {
        manager.notify(
            notifId + 1,
            NotificationCompat.Builder(applicationContext, CANAL)
                .setContentTitle(if (pausado) "$nomeDaTarefa pausado" else tituloDoFim)
                .setContentText(texto)
                .setStyle(NotificationCompat.BigTextStyle().bigText(texto))
                .setSmallIcon(android.R.drawable.stat_notify_sync_noanim)
                .setAutoCancel(true)
                .build()
        )
    }

    private fun criarCanal() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        // Mesmo id do canal do reparo: quem ja ajustou a notificacao dele nao perde o ajuste.
        manager.createNotificationChannel(
            NotificationChannel(CANAL, "Manutenção da biblioteca", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Progresso de Reparar Tags, Capas, Recuperar e Renomear em segundo plano"
            }
        )
    }

    companion object {
        const val FILA = "manutencao_biblioteca"
        const val PROGRESSO = "progresso"
        const val MENSAGEM = "mensagem"
        private const val CANAL = "reparo_channel"

        /**
         * Poe a tarefa na fila unica: roda ja ou depois da que estiver rodando.
         * [precisaDeRede]: so roda com internet — se a rede cai no meio, o
         * WorkManager para a tarefa e a retoma quando voltar.
         */
        fun enfileirar(workManager: WorkManager, pedido: OneTimeWorkRequest.Builder, precisaDeRede: Boolean = false) {
            if (precisaDeRede) {
                pedido.setConstraints(
                    androidx.work.Constraints.Builder()
                        .setRequiredNetworkType(androidx.work.NetworkType.CONNECTED)
                        .build()
                )
                pedido.setBackoffCriteria(androidx.work.BackoffPolicy.EXPONENTIAL, 1, java.util.concurrent.TimeUnit.MINUTES)
            }
            workManager.enqueueUniqueWork(
                FILA,
                ExistingWorkPolicy.APPEND_OR_REPLACE,
                pedido.setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST).build(),
            )
        }
    }
}
