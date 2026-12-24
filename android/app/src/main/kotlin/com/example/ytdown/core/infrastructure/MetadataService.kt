package com.example.ytdown.core.infrastructure

import javax.inject.Inject
import javax.inject.Singleton

/**
 * Sem uso no app: a busca de capa/foto (iTunes, Deezer) que morava aqui não tinha chamadores.
 * A classe vazia fica só porque o `MusicPlayerManagerTest` a passa ao construtor do [MusicPlayerManager].
 */
@Singleton
class MetadataService @Inject constructor()
