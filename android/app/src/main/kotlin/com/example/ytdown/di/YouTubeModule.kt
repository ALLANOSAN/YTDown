package com.example.ytdown.di

import com.example.ytdown.core.youtube.FornecedorDePoToken
import com.example.ytdown.core.youtube.PoTokenPelaWebView
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/** Liga o PO token do download à WebView escondida com o BotGuard. */
@Module
@InstallIn(SingletonComponent::class)
abstract class YouTubeModule {

    @Binds
    abstract fun fornecedorDePoToken(impl: PoTokenPelaWebView): FornecedorDePoToken
}
