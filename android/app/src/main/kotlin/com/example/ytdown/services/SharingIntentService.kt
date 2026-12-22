package com.example.ytdown.services

import android.content.Intent
import com.example.ytdown.utils.YouTubeUtils
import javax.inject.Inject
import javax.inject.Singleton

/** Trata Intents de compartilhamento: extrai o link real do YouTube e tira os parâmetros de tracking. */
@Singleton
class SharingIntentService @Inject constructor() {

    private val tracking = Regex("([?&])(si|feature|app|embed)=[^&]*")

    fun handleIntent(intent: Intent): String? {
        if (intent.action != Intent.ACTION_SEND || intent.type != "text/plain") return null
        val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return null
        return cleanUrl(YouTubeUtils.extractUrl(sharedText) ?: sharedText)
    }

    fun cleanUrl(url: String): String {
        val cleaned = url.replace(tracking, "")
        // Removido tudo depois do domínio: sobra um '?' ou '&' no fim
        return if (cleaned.endsWith("?") || cleaned.endsWith("&")) cleaned.dropLast(1) else cleaned
    }
}
