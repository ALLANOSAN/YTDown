package com.example.ytdown.core.infrastructure

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Diretórios usados pelo yt-dlp: as libs nativas (ffmpeg = libffmpeg_exe.so, instalado pelo Android
 * via jniLibs) e os arquivos internos da app (cookies.txt, runtime_packages).
 */
@Singleton
class BinaryOrchestrator
@Inject
constructor(@param:ApplicationContext private val context: Context) {

    fun getNativeLibDir(): String = context.applicationInfo.nativeLibraryDir

    fun getAppFilesDir(): String = context.filesDir.absolutePath
}
