package com.example.ytdown.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.ytdown.core.business.AplicadorDeCandidato
import com.example.ytdown.core.business.FonteDeCandidatos
import com.example.ytdown.core.domain.DownloadItemEntity
import com.example.ytdown.services.CandidatoDeAlbum
import com.example.ytdown.utils.LocalLogger
import com.example.ytdown.utils.MetadataUtils
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

sealed interface CorrecaoDeFaixaEstado {
    data object Fechado : CorrecaoDeFaixaEstado
    data class Buscando(val item: DownloadItemEntity) : CorrecaoDeFaixaEstado
    data class Opcoes(val item: DownloadItemEntity, val candidatos: List<CandidatoDeAlbum>) : CorrecaoDeFaixaEstado
    data class SemOpcoes(val item: DownloadItemEntity) : CorrecaoDeFaixaEstado
    data class Gravando(val item: DownloadItemEntity, val candidato: CandidatoDeAlbum) : CorrecaoDeFaixaEstado
    data class Concluido(val mensagem: String) : CorrecaoDeFaixaEstado
    data class Erro(val mensagem: String) : CorrecaoDeFaixaEstado
}

/**
 * Corrige uma faixa escolhendo o álbum entre as opções do MusicBrainz. O antigo "Correção
 * Inteligente" só rodava o picker de novo: errava igual, e sobrava digitar o álbum sem ano, faixa e capa.
 */
@HiltViewModel
class CorrecaoDeFaixaViewModel @Inject constructor(
    private val fonte: FonteDeCandidatos,
    private val aplicador: AplicadorDeCandidato,
) : ViewModel() {
    private val _estado = MutableStateFlow<CorrecaoDeFaixaEstado>(CorrecaoDeFaixaEstado.Fechado)
    val estado: StateFlow<CorrecaoDeFaixaEstado> = _estado

    fun abrir(item: DownloadItemEntity) {
        _estado.value = CorrecaoDeFaixaEstado.Buscando(item)
        // Mesma limpeza do download: sem o prefixo "Artista - " e a marcação do YouTube a frase Lucene casa
        val artista = MetadataUtils.sanitizeArtist(item.artist)
        val titulo = MetadataUtils.stripArtistPrefix(
            MetadataUtils.tituloParaBusca(MetadataUtils.cleanFilenameTitle(item.title)),
            artista,
        )
        viewModelScope.launch {
            _estado.value = try {
                when (val candidatos = fonte.candidatos(titulo, artista)) {
                    null -> CorrecaoDeFaixaEstado.Erro("O MusicBrainz não respondeu — tente de novo em alguns minutos")
                    emptyList<CandidatoDeAlbum>() -> CorrecaoDeFaixaEstado.SemOpcoes(item)
                    else -> CorrecaoDeFaixaEstado.Opcoes(item, candidatos)
                }
            } catch (e: Exception) {
                LocalLogger.error("Busca de opcoes de album falhou: ${item.title}", e, "CorrecaoDeFaixa")
                CorrecaoDeFaixaEstado.Erro("Falha ao buscar opções: ${e.message ?: e::class.java.simpleName}")
            }
        }
    }

    fun escolher(candidato: CandidatoDeAlbum) {
        val item = (_estado.value as? CorrecaoDeFaixaEstado.Opcoes)?.item ?: return
        _estado.value = CorrecaoDeFaixaEstado.Gravando(item, candidato)
        viewModelScope.launch {
            _estado.value = try {
                val gravacao = fonte.gravacao(candidato)
                if (aplicador.aplicar(item, gravacao)) {
                    val ano = candidato.ano?.let { " ($it)" }.orEmpty()
                    CorrecaoDeFaixaEstado.Concluido("Gravado: ${candidato.album}$ano")
                } else {
                    CorrecaoDeFaixaEstado.Erro("Arquivo da faixa não encontrado")
                }
            } catch (e: Exception) {
                LocalLogger.error("Correcao de faixa falhou: ${item.title}", e, "CorrecaoDeFaixa")
                CorrecaoDeFaixaEstado.Erro("Falha ao gravar: ${e.message ?: e::class.java.simpleName}")
            }
        }
    }

    fun fechar() { _estado.value = CorrecaoDeFaixaEstado.Fechado }
}
