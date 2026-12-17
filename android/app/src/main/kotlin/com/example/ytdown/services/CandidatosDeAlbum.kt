package com.example.ytdown.services

import com.example.ytdown.utils.MetadataUtils
import org.json.JSONArray
import org.json.JSONObject

/** Tipo do lancamento como o usuario entende, nao como o MusicBrainz grava. */
enum class TipoDeLancamento { ALBUM, EP, SINGLE, AO_VIVO, COLETANEA, OUTRO }

/**
 * Uma opcao de album para a correcao de uma faixa: um par (gravacao,
 * lancamento) do MusicBrainz, com o que a tela precisa mostrar e o que a
 * gravacao das tags precisa para buscar faixa e capa.
 */
data class CandidatoDeAlbum(
    val recordingId: String,
    val releaseId: String,
    val releaseGroupId: String?,
    val titulo: String,
    val artista: String,
    val artistaId: String?,
    val album: String,
    val ano: String?,
    val tipo: TipoDeLancamento,
    val sugerido: Boolean,
    /** Veio do Discogs: sem IDs do MusicBrainz, nao tem lookup de faixa. */
    val daDiscogs: Boolean = false,
)

/**
 * As opcoes de album de uma faixa, para o usuario escolher.
 *
 * O picker acerta quase sempre, mas quando erra (single do mesmo ano, disco
 * que o MusicBrainz cadastrou sem data) o usuario nao tinha como corrigir
 * sem digitar o nome do album — e sem trazer ano, faixa e capa junto.
 *
 * Mesmos filtros do [MusicBrainzService.pickOriginalRecording] (titulo e
 * artista), sem descartar coletanea nem ao vivo: aqui quem decide e o
 * usuario, e as vezes a faixa so existe ali. Reedicoes do mesmo disco
 * (mesmo release-group) aparecem uma vez, com a data mais antiga — "Crazy
 * World" tem 17 lancamentos e todos dizem a mesma coisa. O sugerido pelo
 * picker vem primeiro; o resto em ordem cronologica.
 */
internal fun MusicBrainzService.Companion.candidatosDeAlbum(
    recordings: JSONArray,
    artist: String,
    title: String,
): List<CandidatoDeAlbum> {
    val doArtista = (0 until recordings.length())
        .mapNotNull { recordings.optJSONObject(it) }
        .filter { artistaBate(it, artist) }
    val comTitulo = doArtista.filter {
        // Mesma regra do picker: apostrofo curvo e reto sao o mesmo titulo.
        MetadataUtils.chaveDeTitulo(it.optString("title")) == MetadataUtils.chaveDeTitulo(title)
    }.ifEmpty { doArtista.filter { tituloComSufixoDeVersao(it.optString("title"), title) } }

    val pares = comTitulo.flatMap { recording ->
        val releases = recording.optJSONArray("releases") ?: JSONArray()
        (0 until releases.length()).mapNotNull { releases.optJSONObject(it) }.map { recording to it }
    }

    val grupoSugerido = pickOriginalRecording(recordings, artist, title)?.release?.let(::chaveDoGrupo)

    val porGrupo = pares
        .groupBy { (_, release) -> chaveDoGrupo(release) }
        .values
        .map { doGrupo -> doGrupo.minBy { (_, release) -> dataOrdenavel(release) } }

    return porGrupo
        .sortedWith(
            compareByDescending<Pair<JSONObject, JSONObject>> { chaveDoGrupo(it.second) == grupoSugerido }
                .thenBy { dataOrdenavel(it.second) }
        )
        .map { (recording, release) ->
            val credito = creditoDoArtista(recording, artist)
            CandidatoDeAlbum(
                recordingId = recording.optString("id"),
                releaseId = release.optString("id"),
                releaseGroupId = release.optJSONObject("release-group")?.optString("id")?.ifBlank { null },
                titulo = recording.optString("title"),
                artista = credito?.optString("name")?.ifBlank { null } ?: artist,
                artistaId = credito?.optString("id")?.ifBlank { null },
                album = MusicBrainzService.tituloDoAlbum(release),
                ano = release.optString("date").takeIf { it.length >= 4 }?.substring(0, 4),
                tipo = tipoDoLancamento(release),
                sugerido = chaveDoGrupo(release) == grupoSugerido,
            )
        }
}

/** Release-group quando ha; sem ele, o proprio lancamento e o grupo. */
private fun chaveDoGrupo(release: JSONObject): String =
    release.optJSONObject("release-group")?.optString("id")?.ifBlank { null }
        ?: release.optString("id")

/** Data vazia vai para o fim, como no picker. */
private fun dataOrdenavel(release: JSONObject): String =
    release.optString("date").ifBlank { "9999" }

private fun tipoDoLancamento(release: JSONObject): TipoDeLancamento {
    val secundarios = MusicBrainzService.secondaryTypes(release)
    return when {
        "live" in secundarios -> TipoDeLancamento.AO_VIVO
        "compilation" in secundarios || MusicBrainzService.deVariosArtistas(release) ->
            TipoDeLancamento.COLETANEA
        else -> when (MusicBrainzService.primaryType(release)) {
            "album" -> TipoDeLancamento.ALBUM
            "ep" -> TipoDeLancamento.EP
            "single" -> TipoDeLancamento.SINGLE
            else -> TipoDeLancamento.OUTRO
        }
    }
}
