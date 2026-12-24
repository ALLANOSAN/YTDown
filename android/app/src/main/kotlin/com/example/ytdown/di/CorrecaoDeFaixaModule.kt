package com.example.ytdown.di

import com.example.ytdown.core.business.*
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/** Liga as portas da correcao de uma faixa às implementações de produção. */
@Module
@InstallIn(SingletonComponent::class)
abstract class CorrecaoDeFaixaModule {

    @Binds @Singleton
    abstract fun fonteDeCandidatos(impl: FonteDeCandidatosMusicBrainz): FonteDeCandidatos

    @Binds @Singleton
    abstract fun aplicadorDeCandidato(impl: AplicadorViaImportProcessor): AplicadorDeCandidato
}
