package com.example.ytdown.ui.screens

import android.os.Environment
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import java.io.File
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.example.ytdown.ui.theme.TextSecondary
import coil.compose.AsyncImage
import com.example.ytdown.core.domain.DownloadType
import com.example.ytdown.core.domain.FilePath
import com.example.ytdown.ui.DownloadInputState
import com.example.ytdown.ui.DownloadViewModel

@Composable
fun TagEditorDialog(
    viewModel: DownloadViewModel,
    onConfirm: (FilePath) -> Unit
) {
    val state by viewModel.inputState.collectAsState()
    if (!state.showDialog) return

    val context = LocalContext.current
    val isAudio = state.selectedDownloadType == DownloadType.AUDIO
    val downloadDir = Environment.getExternalStoragePublicDirectory(
        if (isAudio) Environment.DIRECTORY_MUSIC else Environment.DIRECTORY_MOVIES
    )
        ?.let { File(it, "YTDown") }
        ?.also { if (!it.exists()) it.mkdirs() }
        ?.absolutePath
        ?: context.filesDir.absolutePath

    Dialog(onDismissRequest = { viewModel.onDismissDialog() }) {
        Card(modifier = Modifier.fillMaxWidth().fillMaxHeight(0.95f)) {
            Column(modifier = Modifier.padding(16.dp).verticalScroll(rememberScrollState())) {
                HeaderSection(state)
                CampoDeTag(state.titleInput, viewModel::onTitleInputChanged, "Título da música", Modifier.padding(bottom = 8.dp))
                CampoDeTag(state.artistInput, viewModel::onArtistInputChanged, "Artista", Modifier.padding(bottom = 8.dp))
                CampoDeTag(state.albumInput, viewModel::onAlbumInputChanged, "Álbum")

                Text("Tipo e Formato", modifier = Modifier.padding(top = 16.dp, bottom = 8.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(DownloadType.AUDIO to "Áudio", DownloadType.VIDEO to "Vídeo").forEach { (tipo, rotulo) ->
                        FilterChip(
                            selected = state.selectedDownloadType == tipo,
                            onClick = { viewModel.onDownloadTypeSelected(tipo) },
                            label = { Text(rotulo) }
                        )
                    }
                }
                LinhaDeChips(if (isAudio) state.audioFormats else state.videoFormats, state.selectedFormat, viewModel::onFormatSelected)
                LinhaDeChips(if (isAudio) state.audioBitrates else state.videoResolutions, state.selectedQuality, viewModel::onQualitySelected)

                PlaylistSection(viewModel, state)
                Text(
                    text = "Salvar em: $downloadDir",
                    color = TextSecondary,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(top = 12.dp)
                )
                Button(onClick = { onConfirm(FilePath(downloadDir)) }, modifier = Modifier.fillMaxWidth().padding(top = 16.dp)) {
                    Text("Iniciar Download")
                }
            }
        }
    }
}

@Composable
private fun HeaderSection(state: DownloadInputState) {
    val firstItem = state.fetchedItems.firstOrNull()
    Row(modifier = Modifier.padding(bottom = 16.dp)) {
        AsyncImage(model = firstItem?.thumbnail, contentDescription = null, modifier = Modifier.size(100.dp, 60.dp))
        Spacer(modifier = Modifier.width(12.dp))
        Column {
            Text(text = firstItem?.title?.value ?: "Detalhes do vídeo", style = MaterialTheme.typography.titleSmall, maxLines = 2)
            if (state.isPlaylist) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Playlist - ${state.fetchedItems.size} itens",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "Capa gerada automaticamente via LastFM",
                style = MaterialTheme.typography.bodySmall,
                color = TextSecondary
            )
        }
    }
}

@Composable
private fun CampoDeTag(valor: String, onChange: (String) -> Unit, rotulo: String, modifier: Modifier = Modifier) {
    OutlinedTextField(
        value = valor,
        onValueChange = onChange,
        label = { Text(rotulo) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth().then(modifier)
    )
}

@Composable
private fun LinhaDeChips(opcoes: List<String>, selecionada: String, onSelect: (String) -> Unit) {
    Row(
        modifier = Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        opcoes.forEach { opcao ->
            FilterChip(selected = selecionada == opcao, onClick = { onSelect(opcao) }, label = { Text(opcao.uppercase()) })
        }
    }
}

@Composable
private fun PlaylistSection(viewModel: DownloadViewModel, state: DownloadInputState) {
    if (!state.isPlaylist) return
    TextButton(onClick = viewModel::onSelectAllItems) { Text("Selecionar Tudo") }
    LazyColumn(modifier = Modifier.height(200.dp)) {
        items(state.fetchedItems) { item ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp)
                    .clickable { viewModel.onVideoSelected(item, !item.isSelected) },
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(item.title.value, modifier = Modifier.weight(1f), maxLines = 1)
                Checkbox(checked = item.isSelected, onCheckedChange = { viewModel.onVideoSelected(item, it) })
            }
        }
    }
}
