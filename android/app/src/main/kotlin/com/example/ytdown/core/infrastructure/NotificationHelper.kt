package com.example.ytdown.core.infrastructure

import android.app.*
import android.content.Context
import androidx.core.app.NotificationCompat
import com.example.ytdown.core.infrastructure.work.PainelDeMusicas
import java.util.regex.Pattern

/** Notificação de progresso do download, com caminhos do aparelho tirados do título. */
class NotificationHelper(private val context: Context) : PainelDeMusicas {
    private companion object {
        const val GRUPO = "ytdown_downloads"
    }

    private val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    private val channelId = "download_channel"
    private val maxTitleLength = 50
    private val sensitivePathPattern =
        Pattern.compile("/data/user/\\d+/[a-zA-Z0-9\\-\\.]+(/\\S*)?|/storage/emulated/\\d+(/\\S*)?")

    init {
        val channel = NotificationChannel(channelId, "Downloads", NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = "Notificações de download do YTDown"
            setShowBadge(true)
        }
        manager.createNotificationChannel(channel)
    }

    private fun sanitizeTitle(title: String): String {
        val clean = sensitivePathPattern.matcher(title).replaceAll(".../arquivo")
        return if (clean.length > maxTitleLength) "${clean.take(maxTitleLength - 3)}..." else clean
    }

    /**
     * Resumo do grupo: a notificacao "dona" do servico em primeiro plano, que o Android exige. Com
     * setGroupSummary ela nao aparece como linha propria, so agrupa as musicas abaixo do nome do app.
     */
    fun resumoDoGrupo(): Notification = NotificationCompat.Builder(context, channelId)
        .setContentTitle("Baixando músicas")
        .setSmallIcon(android.R.drawable.stat_sys_download)
        .setGroup(GRUPO)
        .setGroupSummary(true)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setSilent(true)
        .build()

    override fun progresso(id: String, titulo: String, progresso: Int) = mostrarMusica(id, titulo, progresso)

    override fun final(id: String, titulo: String, ok: Boolean) = mostrarMusica(id, titulo, null, terminou = true, ok = ok)

    override fun cancelar(id: String) = manager.cancel(idDaMusica(id))

    /** Uma notificacao por musica, como no SnapTube: barra de progresso e, no fim, concluido ou falhou. */
    private fun mostrarMusica(chave: String, titulo: String, progresso: Int?, terminou: Boolean = false, ok: Boolean = true) {
        val nome = sanitizeTitle(titulo)
        val builder = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(if (terminou) android.R.drawable.stat_sys_download_done else android.R.drawable.stat_sys_download)
            .setGroup(GRUPO)
            .setOnlyAlertOnce(true)
            .setSilent(true)
        if (terminou) {
            builder.setContentTitle(nome).setContentText(if (ok) "Download concluído" else "Download falhou").setAutoCancel(true)
        } else {
            builder.setContentTitle(nome)
                .setContentText(progresso?.let { "$it%" } ?: "Na fila")
                .setProgress(100, progresso ?: 0, progresso == null || progresso <= 0)
                .setOngoing(true)
        }
        manager.notify(idDaMusica(chave), builder.build())
    }

    private fun idDaMusica(chave: String) = "musica:$chave".hashCode()
}
