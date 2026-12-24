package com.example.ytdown.di

import android.content.Context
import androidx.room.Room
import androidx.work.WorkManager
import com.example.ytdown.DownloadMetadataManager
import com.example.ytdown.MetadataTools
import com.example.ytdown.core.artwork.ArtworkRotationController
import com.example.ytdown.core.audio.*
import com.example.ytdown.core.business.*
import com.example.ytdown.core.infrastructure.*
import com.example.ytdown.core.infrastructure.persistence.*
import com.example.ytdown.services.*
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Provider
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): AppDatabase =
        Room.databaseBuilder(context, AppDatabase::class.java, "ytdown.db")
            // Sem fallbackToDestructiveMigration: ele apagava a biblioteca em silêncio a cada bump de
            // schema sem migração. O AppDatabaseMigrationsTest garante a cadeia.
            .addMigrations(*AppDatabase.ALL_MIGRATIONS)
            .build()

    @Provides @Singleton
    fun provideDownloadDao(db: AppDatabase): DownloadDao = db.downloadDao()

    @Provides @Singleton
    fun provideLibraryDao(db: AppDatabase): LibraryDao = db.libraryDao()

    @Provides @Singleton
    fun provideWorkManager(@ApplicationContext context: Context): WorkManager = WorkManager.getInstance(context)

    @Provides @Singleton
    fun provideStorageResolver(@ApplicationContext context: Context): StorageResolver = StorageResolver(context)

    @Provides @Singleton
    fun provideMediaScanner(@ApplicationContext context: Context): MediaScanner = MediaScanner(context)

    @Provides @Singleton
    fun provideMetadataTools(scanner: MediaScanner): MetadataTools = MetadataTools(scanner)

    @Provides @Singleton
    fun provideMediaInfoParser(): MediaInfoParser = MediaInfoParser()

    @Provides @Singleton
    fun provideStorageService(): StorageService = StorageService()

    @Provides @Singleton
    fun provideDownloadMetadataManager(
        tools: MetadataTools,
        parser: MediaInfoParser,
        ytDlp: YtDlpWrapper,
        storageService: StorageService,
        orchestrator: BinaryOrchestrator,
        @ApplicationContext context: Context,
    ): DownloadMetadataManager = DownloadMetadataManager(tools, parser, ytDlp, storageService, orchestrator, context)

    @Provides @Singleton
    fun providePythonEnvironment(@ApplicationContext context: Context): PythonEnvironment =
        PythonEnvironment(context.filesDir, context.applicationInfo.nativeLibraryDir)

    @Provides @Singleton
    fun provideYtDlpWrapper(
        env: PythonEnvironment,
        binaryOrchestrator: BinaryOrchestrator,
        observabilityService: ObservabilityService,
    ): YtDlpWrapper = YtDlpWrapper(env, binaryOrchestrator, observabilityService)

    @Provides @Singleton
    fun provideDownloadEngine(
        ytDlp: YtDlpWrapper,
        metadataManager: DownloadMetadataManager,
        observabilityService: ObservabilityService,
    ): DownloadEngine = DownloadEngine(ytDlp, metadataManager, observabilityService)

    @Provides @Singleton
    fun provideDownloadRepository(dao: DownloadDao, storage: StorageResolver): DownloadRepository =
        DownloadRepository(dao, storage)

    @Provides @Singleton
    fun provideBinaryOrchestrator(@ApplicationContext context: Context): BinaryOrchestrator =
        BinaryOrchestrator(context)

    @Provides @Singleton
    fun provideMusicBrainzService(): MusicBrainzService = MusicBrainzService()

    @Provides @Singleton
    fun provideCoverArtArchiveService(): CoverArtArchiveService = CoverArtArchiveService()

    @Provides @Singleton
    fun provideArtworkRotationController(): ArtworkRotationController = ArtworkRotationController()

    @Provides @Singleton
    fun providePlaybackController(
        engineProvider: Provider<BassPlaybackEngine>,
        bassAdapterProvider: dagger.Lazy<BassMediaSessionAdapter>,
        @ApplicationContext context: Context,
    ): PlaybackController = PlaybackController(engineProvider, bassAdapterProvider, context)

    @Provides @Singleton
    fun providePlaybackActionDispatcher(
        controller: PlaybackController,
        engine: BassPlaybackEngine,
    ): PlaybackActionDispatcherImpl = PlaybackActionDispatcherImpl(controller, engine)

    @Provides @Singleton
    fun provideGson(): Gson = GsonBuilder().serializeNulls().setPrettyPrinting().create()
}
