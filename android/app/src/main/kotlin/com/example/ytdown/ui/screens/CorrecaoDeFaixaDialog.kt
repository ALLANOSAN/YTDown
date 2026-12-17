package com.example.ytdown.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ytdown.services.CandidatoDeAlbum
import com.example.ytdown.services.TipoDeLancamento
import com.example.ytdown.ui.CorrecaoDeFaixaEstado
import com.example.ytdown.ui.CorrecaoDeFaixaViewModel
import com.example.ytdown.ui.theme.SurfaceDark
import com.example.ytdown.ui.theme.TextSecondary
import com.example.ytdown.ui.theme.YTDownPurple

/**
 * Lista as opcoes de album do MusicBrainz para uma faixa; tocar numa grava
 * titulo, artista, album, ano, faixa e capa daquele lancamento.
 */
@Composable
fun CorrecaoDeFaixaDialog(viewModel: CorrecaoDeFaixaViewModel) {
    val estado by viewModel.estado.collectAsStateWithLifecycle()
    if (estado == CorrecaoDeFaixaEstado.Fechado) return

    AlertDialog(
        onDismissRequest = { viewModel.fechar() },
        containerColor = SurfaceDark,
        title = { Text("Escolher álbum", color = Color.White, fontSize = 16.sp) },
        text = {
            when (val e = estado) {
                is CorrecaoDeFaixaEstado.Buscando -> Carregando("Buscando no MusicBrainz e no Discogs…")
                is CorrecaoDeFaixaEstado.Gravando -> Carregando("Gravando ${e.candidato.album}…")
                is CorrecaoDeFaixaEstado.SemOpcoes -> Text(
                    "Nem o MusicBrainz nem o Discogs têm essa faixa desse artista. Use \"Editar Álbum\" para digitar.",
                    color = TextSecondary,
                )
                is CorrecaoDeFaixaEstado.Concluido -> Text(e.mensagem, color = Color.White)
                is CorrecaoDeFaixaEstado.Erro -> Text(e.mensagem, color = Color(0xFFFF6B6B))
                is CorrecaoDeFaixaEstado.Opcoes -> LazyColumn(modifier = Modifier.heightIn(max = 420.dp)) {
                    items(e.candidatos, key = { it.releaseId }) { candidato ->
                        LinhaDeCandidato(candidato) { viewModel.escolher(candidato) }
                        HorizontalDivider(color = Color.White.copy(alpha = 0.08f))
                    }
                }
                CorrecaoDeFaixaEstado.Fechado -> Unit
            }
        },
        confirmButton = {
            TextButton(onClick = { viewModel.fechar() }) {
                Text(if (estado is CorrecaoDeFaixaEstado.Opcoes) "Cancelar" else "Fechar", color = YTDownPurple)
            }
        },
    )
}

@Composable
private fun Carregando(texto: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        CircularProgressIndicator(color = YTDownPurple)
        Text(texto, color = TextSecondary)
    }
}

@Composable
private fun LinhaDeCandidato(candidato: CandidatoDeAlbum, onClick: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp),
    ) {
        Text(
            candidato.album,
            color = Color.White,
            fontWeight = if (candidato.sugerido) FontWeight.Bold else FontWeight.Normal,
            fontSize = 14.sp,
            maxLines = 2,
        )
        Box(modifier = Modifier.padding(top = 2.dp)) {
            val partes = listOfNotNull(
                candidato.ano,
                rotulo(candidato.tipo),
                "Discogs".takeIf { candidato.daDiscogs },
                "sugerido".takeIf { candidato.sugerido },
            )
            Text(
                partes.joinToString(" · "),
                color = if (candidato.sugerido) YTDownPurple else TextSecondary,
                fontSize = 12.sp,
            )
        }
    }
}

private fun rotulo(tipo: TipoDeLancamento): String = when (tipo) {
    TipoDeLancamento.ALBUM -> "Álbum"
    TipoDeLancamento.EP -> "EP"
    TipoDeLancamento.SINGLE -> "Single"
    TipoDeLancamento.AO_VIVO -> "Ao vivo"
    TipoDeLancamento.COLETANEA -> "Coletânea"
    TipoDeLancamento.OUTRO -> "Outro"
}
