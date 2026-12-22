package com.example.ytdown

import android.content.Context
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import com.example.ytdown.utils.LocalLogger

object PythonBridge {
    private var pythonInitialized = false
    private const val TAG = "CHAQUOPY_DEBUG"

    /** Passada ao Python para reportar progresso: o Chaquopy mapeia a interface para um chamável. */
    interface PythonProgressCallback {
        fun onProgress(percent: Int)
    }

    fun initializePython(context: Context) {
        if (pythonInitialized) return
        LocalLogger.debug("Inicializando Chaquopy em ${context.packageName}", tag = TAG)
        try {
            if (!Python.isStarted()) {
                Python.start(AndroidPlatform(context))
                LocalLogger.debug("Chaquopy iniciado com sucesso.", tag = TAG)
            }
            pythonInitialized = true
        } catch (e: Exception) {
            LocalLogger.error("Falha crítica ao iniciar Chaquopy: ${e.message}", e, TAG)
        }
    }
}
