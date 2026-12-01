package com.example.ytdown.di

import com.example.ytdown.core.business.AplicadorDeCandidato
import com.example.ytdown.core.business.AplicadorViaImportProcessor
import com.example.ytdown.core.business.FonteDeCandidatos
import com.example.ytdown.core.business.FonteDeCandidatosMusicBrainz
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/** Liga as portas da correcao de uma faixa às implementações de produção. */
@Module
@InstallIn(SingletonComponent::class)
abstract class CorrecaoDeFaixaModule {

    @Binds
    @Singleton
    abstract fun fonteDeCandidatos(impl: FonteDeCandidatosMusicBrainz): FonteDeCandidatos

    @Binds
    @Singleton
    abstract fun aplicadorDeCandidato(impl: AplicadorViaImportProcessor): AplicadorDeCandidato
}
