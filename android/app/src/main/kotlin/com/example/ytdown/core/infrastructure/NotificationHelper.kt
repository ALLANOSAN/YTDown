package com.example.ytdown.core.infrastructure

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import androidx.core.app.NotificationCompat
import java.util.regex.Pattern

/** Notificação de progresso do download, com caminhos do aparelho tirados do título. */
class NotificationHelper(private val context: Context) {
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

    fun buildProgressNotification(title: String, progress: Int): Notification {
        val safeTitle = sanitizeTitle(title)
        val done = progress >= 100
        return NotificationCompat.Builder(context, channelId)
            .setContentTitle(if (done) "✅ Download concluído!" else "⬇️ $progress% - $safeTitle")
            .setContentText(if (done) null else safeTitle)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setProgress(100, progress, progress <= 0)
            .setOngoing(!done)
            .setOnlyAlertOnce(true)
            .setAutoCancel(done)
            .build()
    }
}
