package com.example.ytdown

import android.content.Context
import com.chaquo.python.Python
import com.chaquo.python.PyObject
import com.chaquo.python.android.AndroidPlatform
import com.example.ytdown.utils.LocalLogger

object PythonBridge {
    private var pythonInitialized = false
    private const val TAG = "CHAQUOPY_DEBUG"

    lateinit var applicationContext: Context
        private set

    /**
     * Interface que será passada para o Python para reporte de progresso.
     * O Chaquopy mapeia interfaces Kotlin para objetos chamáveis no Python.
     */
    interface PythonProgressCallback {
        fun onProgress(percent: Int)
    }

    fun initializePython(context: Context) {
        if (pythonInitialized) return

        applicationContext = context.applicationContext
        android.util.Log.d(TAG, "🚀 Inicializando Chaquopy em ${context.packageName}")

        try {
            if (!Python.isStarted()) {
                Python.start(AndroidPlatform(context))
                android.util.Log.d(TAG, "✅ Chaquopy iniciado com sucesso.")
            }
            pythonInitialized = true
        } catch (e: Exception) {
            LocalLogger.error("❌ Falha crítica ao iniciar Chaquopy: ${e.message}", e, TAG)
        }
    }

    private fun ytdownModule(): PyObject = Python.getInstance().getModule("ytdown")

}