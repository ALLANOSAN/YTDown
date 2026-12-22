package com.example.ytdown.utils

import android.util.Log

object LocalLogger {
    private const val TAG = "YTDown"

    private val urlPattern = Regex("https?:\\/\\/[a-zA-Z0-9\\-\\.]+\\.[a-zA-Z]{2,3}(\\/\\S*)?")
    private val appPathPattern = Regex("\\/data\\/user\\/\\d+\\/[a-zA-Z0-9\\-\\.]+(\\/\\S*)?")
    private val externalPathPattern = Regex("\\/storage\\/emulated\\/\\d+(\\/\\S*)?")

    /** Tira URL (pode carregar api_key) e caminho do dispositivo antes de sair para o Crashlytics. */
    fun sanitize(message: String): String =
        message
            .replace(urlPattern, "[URL_REMOVIDA]")
            .replace(appPathPattern, "[PATH_SISTEMA_REMOVIDO]")
            .replace(externalPathPattern, "[PATH_SISTEMA_REMOVIDO]")

    fun initialize() {
        Log.i(TAG, "Logger inicializado.")
    }

    fun debug(message: String, error: Throwable? = null, tag: String = TAG) {
        Log.d(tag, message, error)
    }

    fun info(message: String, error: Throwable? = null, tag: String = TAG) {
        Log.i(tag, message, error)
    }

    fun warning(message: String, error: Throwable? = null, tag: String = TAG) {
        Log.w(tag, message, error)
    }

    /**
     * Erro que também vai para o Crashlytics. É `object` (sem injeção) para que qualquer
     * classe reporte: os antigos `Log.e` morriam no logcat e a falha nunca saía do aparelho.
     */
    fun error(message: String, error: Throwable? = null, tag: String = TAG) {
        val safe = sanitize(message)
        Log.e(tag, safe, error)
        try {
            val crashlytics = com.google.firebase.crashlytics.FirebaseCrashlytics.getInstance()
            crashlytics.setCustomKey("tag", tag)
            crashlytics.log("[$tag] $safe")
            error?.let { crashlytics.recordException(it) }
        } catch (e: Throwable) {
            // Firebase ausente (teste de unidade) ou não inicializado: o logcat já registrou.
            Log.w(TAG, "Crashlytics indisponivel: ${e.message}")
        }
    }
}
