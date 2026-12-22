package com.example.ytdown.core.infrastructure

import java.io.File

/** Caminhos de sistema para o Python (Chaquopy gerencia o runtime). */
class PythonEnvironment(
    private val appFilesDir: File,
    private val nativeLibDir: String
) {
    fun getAppFilesDir(): String = appFilesDir.absolutePath

    fun getNativeLibDir(): String = nativeLibDir
}
