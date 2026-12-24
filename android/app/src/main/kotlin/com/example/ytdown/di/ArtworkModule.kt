package com.example.ytdown.di

import com.example.ytdown.core.business.*
import com.example.ytdown.services.DiscogsService
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/** Liga as fronteiras do enriquecimento de capas às implementações de produção. */
@Module
@InstallIn(SingletonComponent::class)
abstract class ArtworkModule {

    @Binds @Singleton
    abstract fun recordingLookup(impl: RecordingLookupMusicBrainz): RecordingLookup

    @Binds @Singleton
    abstract fun coverSource(impl: CoverSourcePadrao): CoverSource

    @Binds @Singleton
    abstract fun tagWriter(impl: TagWriterMutagen): TagWriter

    @Binds @Singleton
    abstract fun nomesDoArtista(impl: DiscogsService): NomesDoArtista

    @Binds @Singleton
    abstract fun memoriaDoReparo(impl: MemoriaDoReparoPrefs): MemoriaDoReparo

    @Binds
    abstract fun conectividade(impl: ConectividadeAndroid): Conectividade

    @Binds
    abstract fun apagadorDeArquivo(impl: ApagadorDeArquivoAndroid): ApagadorDeArquivo

    @Binds
    abstract fun registroDaBiblioteca(impl: RegistroDaBibliotecaRoom): RegistroDaBiblioteca

    @Binds @Singleton
    abstract fun bibliotecaDeAudio(impl: BibliotecaDeAudioRoom): BibliotecaDeAudio

    @Binds @Singleton
    abstract fun enriquecedorDeItem(impl: EnriquecedorViaImportProcessor): EnriquecedorDeItem

    @Binds @Singleton
    abstract fun leitorDeCabecalho(impl: LeitorDeCabecalhoAndroid): LeitorDeCabecalho

    @Binds @Singleton
    abstract fun tagRewriter(impl: TagRewriterDownloadManager): TagRewriter
}
