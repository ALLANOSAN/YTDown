package com.example.ytdown.core.backup

import com.example.ytdown.core.domain.DownloadItemEntity
import com.example.ytdown.core.infrastructure.persistence.entities.FavoriteEntity
import com.example.ytdown.core.infrastructure.persistence.entities.PlaylistEntity
import com.example.ytdown.core.infrastructure.persistence.entities.PlaylistTrackEntity

/**
 * O que já existe no banco antes de importar. A mesclagem só insere o que falta:
 * ids/consultas presentes aqui são ignorados, nunca sobrescritos.
 */
data class EstadoAtualDoBanco(
    val idsDeDownloads: Set<String> = emptySet(),
    val idsDePlaylists: Set<String> = emptySet(),
    val idsDeFavoritos: Set<String> = emptySet(),
    val consultasDeHistorico: Set<String> = emptySet(),
    val chavesDeFaixas: Set<Pair<String, String>> = emptySet(),
)

/** Listas já filtradas, na ordem em que devem ser gravadas (foreign keys respeitadas). */
data class PlanoDeImportacao(
    val downloads: List<DownloadItemEntity> = emptyList(),
    val playlists: List<PlaylistEntity> = emptyList(),
    val faixasDePlaylist: List<PlaylistTrackEntity> = emptyList(),
    val favoritos: List<FavoriteEntity> = emptyList(),
    val historicoDeBusca: List<HistoricoDeBuscaBackup> = emptyList(),
    val faixasIgnoradas: Int = 0,
) {
    val estaVazio: Boolean
        get() = downloads.isEmpty() && playlists.isEmpty() && faixasDePlaylist.isEmpty() &&
            favoritos.isEmpty() && historicoDeBusca.isEmpty()
}

/**
 * Lógica pura da importação: decide o que entra no banco sem tocar em Room nem em disco.
 *
 * Regras:
 * - mescla só o que falta (id/consulta já existente ou repetida dentro do próprio backup é pulada);
 * - downloads "downloading" viram "pending" com progresso 0;
 * - faixa cujo download ou playlist não existe nem no banco nem no backup é pulada
 *   (sem isso a foreign key de `playlist_tracks` estouraria e derrubaria a importação inteira).
 */
object CalculadoraDeImportacao {
    fun calcular(backup: BackupDados, estado: EstadoAtualDoBanco): PlanoDeImportacao {
        val downloads = LinkedHashMap<String, DownloadItemEntity>()
        backup.downloads.forEach { item ->
            if (item.id !in estado.idsDeDownloads && item.id !in downloads) {
                downloads[item.id] = normalizarDownloadParaBackup(item)
            }
        }

        val playlists = LinkedHashMap<String, PlaylistEntity>()
        backup.playlists.forEach { playlist ->
            if (playlist.id !in estado.idsDePlaylists && playlist.id !in playlists) {
                playlists[playlist.id] = playlist
            }
        }

        val favoritos = LinkedHashMap<String, FavoriteEntity>()
        backup.favoritos.forEach { favorito ->
            if (favorito.id !in estado.idsDeFavoritos && favorito.id !in favoritos) {
                favoritos[favorito.id] = favorito
            }
        }

        val historico = LinkedHashMap<String, HistoricoDeBuscaBackup>()
        backup.historicoDeBusca.forEach { busca ->
            if (busca.query !in estado.consultasDeHistorico && busca.query !in historico) {
                historico[busca.query] = busca
            }
        }

        // Um download/playlist do backup é conhecido mesmo quando já existia no banco e foi
        // pulado da lista de inserção — senão a faixa dele viraria órfã por engano.
        val downloadsConhecidos = estado.idsDeDownloads + backup.downloads.map { it.id }
        val playlistsConhecidas = estado.idsDePlaylists + backup.playlists.map { it.id }
        val chavesConhecidas = estado.chavesDeFaixas.toHashSet()
        val faixas = ArrayList<PlaylistTrackEntity>()
        var ignoradas = 0

        backup.faixasDePlaylist.forEach { faixa ->
            val chave = faixa.playlistId to faixa.trackId
            when {
                faixa.playlistId !in playlistsConhecidas || faixa.trackId !in downloadsConhecidos -> ignoradas++
                chave in chavesConhecidas -> Unit // já existe no banco ou repetida no backup
                else -> {
                    chavesConhecidas += chave
                    faixas += faixa
                }
            }
        }

        return PlanoDeImportacao(
            downloads = downloads.values.toList(),
            playlists = playlists.values.toList(),
            faixasDePlaylist = faixas,
            favoritos = favoritos.values.toList(),
            historicoDeBusca = historico.values.toList(),
            faixasIgnoradas = ignoradas,
        )
    }
}
