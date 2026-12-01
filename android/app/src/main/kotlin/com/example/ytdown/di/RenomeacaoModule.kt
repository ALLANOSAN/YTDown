package com.example.ytdown.di

import com.example.ytdown.core.business.ArquivosDeAudio
import com.example.ytdown.core.infrastructure.ArquivosDeAudioAndroid
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/** Liga o botao "Renomear arquivos" ao acesso real a SAF, MediaStore e disco. */
@Module
@InstallIn(SingletonComponent::class)
abstract class RenomeacaoModule {

    @Binds
    abstract fun arquivosDeAudio(impl: ArquivosDeAudioAndroid): ArquivosDeAudio
}
