package com.example.ytdown.di

import com.example.ytdown.core.business.ApagadorDeArquivo
import com.example.ytdown.core.business.ApagadorDeArquivoAndroid
import com.example.ytdown.core.business.BibliotecaDeAudio
import com.example.ytdown.core.business.BibliotecaDeAudioRoom
import com.example.ytdown.core.business.Conectividade
import com.example.ytdown.core.business.ConectividadeAndroid
import com.example.ytdown.core.business.CoverSource
import com.example.ytdown.core.business.CoverSourcePadrao
import com.example.ytdown.core.business.EnriquecedorDeItem
import com.example.ytdown.core.business.EnriquecedorViaImportProcessor
import com.example.ytdown.core.business.LeitorDeCabecalho
import com.example.ytdown.core.business.LeitorDeCabecalhoAndroid
import com.example.ytdown.core.business.MemoriaDoReparo
import com.example.ytdown.core.business.MemoriaDoReparoPrefs
import com.example.ytdown.core.business.NomesDoArtista
import com.example.ytdown.core.business.RecordingLookup
import com.example.ytdown.core.business.RecordingLookupMusicBrainz
import com.example.ytdown.core.business.RegistroDaBiblioteca
import com.example.ytdown.core.business.RegistroDaBibliotecaRoom
import com.example.ytdown.core.business.TagRewriter
import com.example.ytdown.core.business.TagRewriterDownloadManager
import com.example.ytdown.core.business.TagWriter
import com.example.ytdown.core.business.TagWriterMutagen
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
