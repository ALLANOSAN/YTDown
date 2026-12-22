package com.example.ytdown.core.artwork

/** O que o pipeline precisa fazer com a capa de um arquivo. */
enum class AcaoDeCapa {
    /** Nada a fazer: o arquivo ja carrega a capa. */
    NADA,

    /** A capa esta no cache mas nao no arquivo — embutir sem tocar na rede. */
    EMBUTIR_DO_CACHE,

    /** Sem capa conhecida: rodar o pipeline completo. */
    ENRIQUECER,
}

object ArtworkPolicy {

    /**
     * A regra antiga pulava o enriquecimento com a capa no cache sem olhar o arquivo: o app
     * mostrava a capa, mas o arquivo ficava sem APIC. O cache ainda serve para corrigir sem rede.
     */
    fun decidir(tagsLimpas: Boolean, capaNoArquivo: Boolean, capaNoCache: Boolean): AcaoDeCapa = when {
        !tagsLimpas -> AcaoDeCapa.ENRIQUECER
        capaNoArquivo -> AcaoDeCapa.NADA
        capaNoCache -> AcaoDeCapa.EMBUTIR_DO_CACHE
        else -> AcaoDeCapa.ENRIQUECER
    }
}
