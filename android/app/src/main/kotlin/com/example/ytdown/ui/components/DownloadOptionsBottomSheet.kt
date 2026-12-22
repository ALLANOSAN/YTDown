package com.example.ytdown.ui.components

import android.os.Environment
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.VideoFile
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.example.ytdown.core.domain.DownloadType
import com.example.ytdown.core.domain.FilePath
import com.example.ytdown.ui.DownloadViewModel
import com.example.ytdown.ui.theme.SurfaceDark
import com.example.ytdown.ui.theme.TextSecondary
import com.example.ytdown.ui.theme.YTDownPurple
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadOptionsBottomSheet(
    viewModel: DownloadViewModel,
    onDismiss: () -> Unit,
    onConfirm: (() -> Unit)? = null,
) {
    val state by viewModel.inputState.collectAsStateWithLifecycle()
    val firstItem = state.fetchedItems.firstOrNull()
    val keyboardController = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val esconderTeclado = {
        keyboardController?.hide()
        focusManager.clearFocus()
    }

    ModalBottomSheet(
        onDismissRequest = {
            esconderTeclado()
            onDismiss()
        },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Color(0xFF121212),
        dragHandle = { BottomSheetDefaults.DragHandle(color = Color.DarkGray) },
        contentWindowInsets = { WindowInsets(0) },
    ) {
        if (firstItem == null) return@ModalBottomSheet
        val isAudio = state.selectedDownloadType == DownloadType.AUDIO
        val formatosDoTipo = if (isAudio) state.audioFormats else state.videoFormats
        val formatosDoOutroTipo = if (isAudio) state.videoFormats else state.audioFormats
        // imePadding sobe o conteúdo com o teclado; o scroll alcança o que ele cobrir
        Column(
            modifier = Modifier.padding(horizontal = 24.dp)
                .padding(bottom = 32.dp)
                .imePadding()
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AsyncImage(
                    model = firstItem.thumbnail,
                    contentDescription = null,
                    modifier = Modifier.size(80.dp).clip(RoundedCornerShape(12.dp)),
                    contentScale = ContentScale.Crop,
                )
                Spacer(modifier = Modifier.width(16.dp))
                Column {
                    Text(firstItem.title.value, color = Color.White, fontWeight = FontWeight.Bold, maxLines = 2)
                    Text("Configurar Download", color = TextSecondary, fontSize = 12.sp)
                }
            }

            Spacer(modifier = Modifier.height(24.dp))
            CampoDeMetadado(state.titleInput, viewModel::onTitleInputChanged, "Título da música")
            Spacer(modifier = Modifier.height(12.dp))
            CampoDeMetadado(state.artistInput, viewModel::onArtistInputChanged, "Artista")
            Spacer(modifier = Modifier.height(12.dp))
            CampoDeMetadado(
                state.albumInput,
                viewModel::onAlbumInputChanged,
                "Álbum",
                imeAction = ImeAction.Done,
                keyboardActions = KeyboardActions(onDone = { esconderTeclado() }),
            )
            Spacer(modifier = Modifier.height(24.dp))

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                // Ao trocar de tipo, volta ao formato padrão se o atual não servir para ele
                DownloadTypeCard("Áudio", Icons.Default.AudioFile, isAudio, Modifier.weight(1f)) {
                    viewModel.onDownloadTypeSelected(DownloadType.AUDIO)
                    if (state.selectedFormat !in state.audioFormats) viewModel.onFormatSelected("mp3")
                }
                DownloadTypeCard("Vídeo", Icons.Default.VideoFile, !isAudio, Modifier.weight(1f)) {
                    viewModel.onDownloadTypeSelected(DownloadType.VIDEO)
                    if (state.selectedFormat !in state.videoFormats) viewModel.onFormatSelected("mp4")
                }
            }

            if (state.selectedFormat in formatosDoOutroTipo) {
                Spacer(modifier = Modifier.height(8.dp))
                AvisoDeFormatoIncompativel(state.selectedFormat, if (isAudio) "Áudio" else "Vídeo")
            }

            Spacer(modifier = Modifier.height(24.dp))
            Text("Formato", color = Color.White, fontWeight = FontWeight.Bold)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                items(formatosDoTipo) { format ->
                    FilterChip(
                        selected = state.selectedFormat == format,
                        onClick = {
                            viewModel.onFormatSelected(format)
                            // lossless só para flac/wav — volta para 320 nos outros
                            if (format == "wav" || format == "flac") {
                                viewModel.onQualitySelected("lossless")
                            } else if (state.selectedQuality == "lossless") {
                                viewModel.onQualitySelected("320")
                            }
                        },
                        label = { Text(format.uppercase()) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = YTDownPurple,
                            labelColor = Color.White,
                            selectedLabelColor = Color.White,
                        ),
                    )
                }
            }

            Spacer(modifier = Modifier.height(24.dp))
            // Qualidade: bitrate para áudio, resolução para vídeo
            Text(if (isAudio) "Bitrate" else "Resolução", color = Color.White, fontWeight = FontWeight.Bold)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                items(if (isAudio) state.audioBitrates else state.videoResolutions) { quality ->
                    val isLossless = quality == "lossless"
                    FilterChip(
                        selected = state.selectedQuality == quality,
                        enabled = !(isLossless && state.selectedFormat != "flac" && state.selectedFormat != "wav"),
                        onClick = { viewModel.onQualitySelected(quality) },
                        label = { Text(if (isAudio && !isLossless) "${quality}kbps" else quality.uppercase()) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = YTDownPurple,
                            labelColor = Color.White,
                            selectedLabelColor = Color.White,
                            disabledLabelColor = Color.Gray,
                        ),
                    )
                }
            }

            Spacer(modifier = Modifier.height(24.dp))
            val context = LocalContext.current
            val pastaPublica = if (isAudio) Environment.DIRECTORY_MUSIC else Environment.DIRECTORY_MOVIES
            val downloadFolder = File(context.getExternalFilesDir(pastaPublica) ?: context.filesDir, "YTDown")
                .also { if (!it.exists()) it.mkdirs() }
                .absolutePath
            Text(
                text = "Salvar em: $downloadFolder",
                color = TextSecondary,
                fontSize = 12.sp,
                modifier = Modifier.padding(bottom = 12.dp),
            )

            Button(
                onClick = {
                    if (downloadFolder.isNotBlank()) viewModel.startDownloadFlow(FilePath(downloadFolder))
                    onDismiss()
                    onConfirm?.invoke()
                },
                enabled = state.selectedFormat in formatosDoTipo,
                modifier = Modifier.fillMaxWidth().height(56.dp),
                colors = ButtonDefaults.buttonColors(containerColor = YTDownPurple),
                shape = RoundedCornerShape(16.dp),
            ) { Text("Iniciar Download", fontWeight = FontWeight.Bold, fontSize = 16.sp) }
        }
    }
}

@Composable
private fun CampoDeMetadado(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    imeAction: ImeAction = ImeAction.Next,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label, color = TextSecondary) },
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = imeAction),
        keyboardActions = keyboardActions,
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = YTDownPurple,
            unfocusedBorderColor = Color.DarkGray,
            focusedTextColor = Color.White,
            unfocusedTextColor = Color.White,
        ),
    )
}

@Composable
private fun AvisoDeFormatoIncompativel(formato: String, tipo: String) {
    Surface(modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)), color = Color(0xFF3D2800)) {
        Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Warning, contentDescription = null, tint = Color(0xFFFFB74D), modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = "Formato \"${formato.uppercase()}\" incompatível com $tipo. Selecione um formato válido.",
                color = Color(0xFFFFB74D),
                fontSize = 12.sp,
            )
        }
    }
}

@Composable
private fun DownloadTypeCard(
    title: String,
    icon: ImageVector,
    isSelected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val corDoConteudo = if (isSelected) Color.White else TextSecondary
    Surface(
        modifier = modifier.clip(RoundedCornerShape(16.dp)).clickable { onClick() },
        color = if (isSelected) YTDownPurple else SurfaceDark,
        border = if (isSelected) null else BorderStroke(1.dp, Color.DarkGray),
    ) {
        Column(modifier = Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(icon, null, tint = corDoConteudo)
            Spacer(modifier = Modifier.height(8.dp))
            Text(title, color = corDoConteudo, fontWeight = FontWeight.Bold)
        }
    }
}
