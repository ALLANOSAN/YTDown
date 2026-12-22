package com.example.ytdown.services

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.Worker
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import java.io.File
import java.util.concurrent.TimeUnit

/** Apaga do cache de capas os arquivos com mais de 30 dias. */
@HiltWorker
class CacheGuardianWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted workerParams: WorkerParameters
) : Worker(context, workerParams) {

    override fun doWork(): Result {
        val limite = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(30)
        File(applicationContext.cacheDir, "artwork_cache").listFiles()
            ?.filter { it.lastModified() < limite }
            ?.forEach { it.delete() }
        return Result.success()
    }
}
