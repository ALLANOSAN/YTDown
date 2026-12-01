package com.example.ytdown.core.business

import com.example.ytdown.utils.MetadataUtils

/**
 * Quem e o artista de um video avulso do YouTube.
 *
 * O canal que subiu o video nao e o artista: `artist ?: uploader` gravou 38
 * faixas do Fruto Sagrado como "David Carvalho", dono do canal. E o artista
 * errado nao se corrige depois — a busca `artist:"David Carvalho"` no
 * MusicBrainz volta vazia e o fallback so por titulo exige o mesmo artista.
 *
 * Ordem: campo `artist` do YouTube Music > "Artista - Musica" no titulo >
 * canal. Se o canal e um dos lados do titulo ("Musica - Artista" de canal
 * oficial), o canal e quem manda.
 */
object ArtistaDoVideo {

    fun decidir(artistaDoYoutube: String?, canal: String?, titulo: String): String {
        val doYoutube = MetadataUtils.sanitizeArtist(artistaDoYoutube)
        if (doYoutube.isNotEmpty()) return doYoutube

        val doCanal = MetadataUtils.sanitizeArtist(canal)
        val lados = MetadataUtils.normalizeMetadataText(titulo).split(" - ", limit = 2)
        if (lados.size == 2 && doCanal.isNotEmpty() && lados.any { mesmoArtista(it, doCanal) }) {
            return doCanal
        }
        return MetadataUtils.guessArtistFromTitle(titulo) ?: doCanal
    }

    private fun mesmoArtista(a: String, b: String): Boolean = chave(a) == chave(b)

    private fun chave(nome: String): String =
        MetadataUtils.normalizeForMatch(nome.trim()).removePrefix("the ").trim()
}
