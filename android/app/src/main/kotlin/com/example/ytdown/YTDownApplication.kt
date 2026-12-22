package com.example.ytdown

import android.app.Application
import androidx.hilt.work.HiltWorkerFactory
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.work.Configuration
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import coil.Coil
import coil.ImageLoader
import coil.disk.DiskCache
import coil.memory.MemoryCache
import com.example.ytdown.core.audio.BassCore
import com.example.ytdown.core.infrastructure.MusicPlayerManager
import com.example.ytdown.core.infrastructure.work.SyncWorker
import com.example.ytdown.services.CacheGuardianWorker
import com.example.ytdown.services.ObservabilityService
import dagger.hilt.android.HiltAndroidApp
import java.util.concurrent.TimeUnit
import javax.inject.Inject

@HiltAndroidApp
class YTDownApplication : Application(), Configuration.Provider {

    @Inject lateinit var playerManager: MusicPlayerManager
    @Inject lateinit var workerFactory: HiltWorkerFactory

    // Injetado para subir cedo o monitor de logcat que repassa os erros do Python.
    @Inject lateinit var observabilityService: ObservabilityService

    override fun onCreate() {
        super.onCreate()
        BassCore.initialize(this)

        val workManager = WorkManager.getInstance(this)
        val sync = PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        workManager.enqueueUniquePeriodicWork("FileSystemSync", ExistingPeriodicWorkPolicy.KEEP, sync)
        val cacheGuardian = PeriodicWorkRequestBuilder<CacheGuardianWorker>(7, TimeUnit.DAYS).build()
        workManager.enqueueUniquePeriodicWork("CacheGuardian", ExistingPeriodicWorkPolicy.KEEP, cacheGuardian)

        Coil.setImageLoader(
            ImageLoader.Builder(this)
                .memoryCache { MemoryCache.Builder(this).maxSizePercent(0.20).build() }
                .diskCache { DiskCache.Builder().directory(cacheDir.resolve("coil_image_cache")).maxSizeBytes(100L * 1024 * 1024).build() }
                .crossfade(true)
                .build()
        )

        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStop(owner: LifecycleOwner) { playerManager.saveCurrentPositionNow() }
            override fun onDestroy(owner: LifecycleOwner) { playerManager.pause() }
        })
    }

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().setWorkerFactory(workerFactory).build()
}
