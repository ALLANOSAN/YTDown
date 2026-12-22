package com.example.ytdown.core.business

import com.example.ytdown.core.artwork.AcaoDeReparo
import com.example.ytdown.core.artwork.ReparoDeCapaPolicy as ReparoDeCapaPolicyDelegado
import com.example.ytdown.utils.MetadataUtils

object ReparoDeTagsPolicy {

    /**
     * Se o item precisa de enriquecimento. So as strings nao bastam: "Heavy Righteous Metal" e limpa e
     * e coletanea, o que so se descobre comparando com o album de origem do MusicBrainz.
     */
    fun decidir(
        title: String?,
        artist: String?,
        album: String?,
        temCapa: Boolean,
        albumDoMusicBrainz: String?,
    ): AcaoDeReparo =
        if (MetadataUtils.needsMetadataRepair(title, artist, album, temCapa)) {
            AcaoDeReparo.REESCREVER
        } else {
            ReparoDeCapaPolicyDelegado.decidir(album, albumDoMusicBrainz, temCapa)
        }
}
