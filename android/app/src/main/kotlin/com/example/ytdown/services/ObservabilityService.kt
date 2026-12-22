package com.example.ytdown.services

import com.example.ytdown.utils.LocalLogger
import com.google.firebase.crashlytics.FirebaseCrashlytics
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/** Observabilidade com sanitização de dados sensíveis (Crashlytics + logcat). */
@Singleton
class ObservabilityService @Inject constructor() {
    init {
        // O Python reporta erros imprimindo "[FIREBASE_REPORT] ..." no stdout.
        CoroutineScope(Dispatchers.IO).launch {
            try {
                Runtime.getRuntime().exec("logcat -s System.out").inputStream.bufferedReader().forEachLine { line ->
                    if (line.contains("[FIREBASE_REPORT]")) trackError("PythonBackend", line.substringAfter("[FIREBASE_REPORT] "))
                }
            } catch (e: Exception) {
                LocalLogger.error("Erro ao monitorar logcat", e, "Observability")
            }
        }
    }

    fun trackError(tag: String, message: String, throwable: Throwable? = null, metadata: Map<String, String>? = null) {
        // Metadados extras primeiro: o LocalLogger.error faz log + recordException.
        metadata?.forEach { (key, value) ->
            try {
                FirebaseCrashlytics.getInstance().setCustomKey(key, LocalLogger.sanitize(value))
            } catch (_: Throwable) {
                // Firebase indisponível; o log local abaixo continua valendo.
            }
        }
        LocalLogger.error(message, throwable, tag)
    }

    /** Só vai para o logcat local: não polui os relatórios do Crashlytics. */
    fun info(tag: String, message: String) {
        android.util.Log.i(tag, LocalLogger.sanitize(message))
    }
}
