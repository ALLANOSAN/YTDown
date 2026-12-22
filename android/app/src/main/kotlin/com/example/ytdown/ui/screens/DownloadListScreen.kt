@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.example.ytdown.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.LoadState
import androidx.paging.compose.*
import com.example.ytdown.core.domain.DownloadItemEntity
import com.example.ytdown.ui.DownloadViewModel
import com.example.ytdown.ui.SystemViewModel
import com.example.ytdown.ui.PlaybackViewModel
import com.example.ytdown.ui.components.DownloadItemRow
import com.example.ytdown.ui.components.ShimmerItem
import com.example.ytdown.ui.theme.SurfaceDark
import com.example.ytdown.ui.theme.TextSecondary
import com.example.ytdown.ui.theme.YTDownPurple

@Composable
fun DownloadListScreen(
    viewModel: DownloadViewModel,
    playbackViewModel: PlaybackViewModel,
    onNavigateToBrowser: () -> Unit,
    onNavigateToPlayer: () -> Unit,
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current
    val downloads = viewModel.downloads
    val listState by viewModel.listState.collectAsStateWithLifecycle()
    val failedDownloads by viewModel.failedDownloads.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val systemViewModel: SystemViewModel = hiltViewModel()
    var editingDownload by remember { mutableStateOf<DownloadItemEntity?>(null) }

    // Toque leve (TextHandleMove) ou forte (LongPress).
    fun vibrar(forte: Boolean) =
        haptic.performHapticFeedback(if (forte) HapticFeedbackType.LongPress else HapticFeedbackType.TextHandleMove)
    fun comVibracao(forte: Boolean, acao: () -> Unit): () -> Unit = { vibrar(forte); acao() }

    Scaffold(
        // Aninhado: o de RootApp.kt ja consome os insets. Sem zerar, o padding entra duas vezes.
        contentWindowInsets = WindowInsets(0),
        modifier = modifier,
        topBar = {
            Column(modifier = Modifier.background(Color.Black)) {
                TopAppBar(
                    title = {
                        TextField(
                            value = listState.searchQuery,
                            onValueChange = viewModel::onSearchQueryChanged,
                            placeholder = { Text("Buscar nos downloads...", color = TextSecondary) },
                            modifier = Modifier.fillMaxWidth().padding(end = 16.dp),
                            textStyle = LocalTextStyle.current.copy(color = Color.White),
                            colors = TextFieldDefaults.colors(
                                focusedContainerColor = Color.Transparent,
                                unfocusedContainerColor = Color.Transparent,
                                focusedIndicatorColor = Color.Transparent,
                                unfocusedIndicatorColor = Color.Transparent,
                                cursorColor = Color.White,
                                focusedLabelColor = Color.White,
                                unfocusedLabelColor = Color.White
                            ),
                            leadingIcon = { Icon(Icons.Default.Search, null, tint = TextSecondary) }
                        )
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Black),
                    actions = {
                        if (!listState.isSelectionMode && failedDownloads.isNotEmpty()) {
                            BotaoDeAcao(
                                Icons.Default.Refresh, "Tentar novamente todos os downloads que falharam", YTDownPurple,
                                comVibracao(forte = false) { viewModel.retryAllFailed() }
                            )
                        }
                        if (listState.isSelectionMode) {
                            BotaoDeAcao(Icons.Default.Checklist, "Selecionar Tudo", Color.White, comVibracao(forte = true) { viewModel.selectAllDownloads() })
                            BotaoDeAcao(Icons.Default.Delete, "Excluir Selecionados", Color.Red, comVibracao(forte = true) { viewModel.deleteSelectedDownloads() })
                            BotaoDeAcao(Icons.Default.Close, "Sair da Seleção", Color.White, comVibracao(forte = false) { viewModel.clearSelectionMode() })
                        }
                    }
                )

                PrimaryTabRow(
                    selectedTabIndex = listState.selectedTab,
                    containerColor = Color.Black,
                    contentColor = YTDownPurple,
                    indicator = {
                        TabRowDefaults.PrimaryIndicator(
                            modifier = Modifier.tabIndicatorOffset(selectedTabIndex = listState.selectedTab),
                            color = YTDownPurple
                        )
                    }
                ) {
                    listOf("Todos", "Áudios", "Vídeos").forEachIndexed { index, title ->
                        val selecionada = listState.selectedTab == index
                        Tab(
                            selected = selecionada,
                            onClick = comVibracao(forte = false) { viewModel.onTabSelected(index) },
                            text = {
                                Text(
                                    text = title,
                                    color = if (selecionada) Color.White else TextSecondary,
                                    fontSize = 14.sp,
                                    fontWeight = if (selecionada) FontWeight.Bold else FontWeight.Normal
                                )
                            }
                        )
                    }
                }
            }
        },
        containerColor = Color.Black,
        floatingActionButton = {
            if (!listState.isSelectionMode) {
                FloatingActionButton(
                    onClick = onNavigateToBrowser,
                    containerColor = YTDownPurple,
                    contentColor = Color.White
                ) { Icon(Icons.Default.Language, contentDescription = "Abrir Navegador") }
            }
        }
    ) { padding ->
        Surface(modifier = Modifier.padding(padding).fillMaxSize(), color = Color.Black) {
            val pagingItems: LazyPagingItems<DownloadItemEntity> = downloads.collectAsLazyPagingItems()

            when {
                pagingItems.loadState.refresh is LoadState.Loading && pagingItems.itemCount == 0 -> {
                    Column(
                        modifier = Modifier.fillMaxSize().padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) { repeat(6) { ShimmerItem() } }
                }
                pagingItems.itemCount == 0 -> EmptyState(onNavigateToBrowser)
                else -> LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    items(count = pagingItems.itemCount, key = { index -> pagingItems.peek(index)?.id ?: index }) { index ->
                        val item = pagingItems[index] ?: return@items
                        DownloadItemRow(
                            item = item,
                            isSelected = listState.selectedIds.contains(item.id),
                            isSelectionMode = listState.isSelectionMode,
                            onLongClick = comVibracao(forte = true) { viewModel.toggleItemSelection(item.id) },
                            onClick = {
                                if (listState.isSelectionMode) {
                                    vibrar(forte = false)
                                    viewModel.toggleItemSelection(item.id)
                                } else if (item.status == "completed") {
                                    vibrar(forte = false)
                                    playbackViewModel.playTrack(item)
                                    onNavigateToPlayer()
                                }
                            },
                            onExport = comVibracao(forte = true) { viewModel.exportDownload(context, item.id) },
                            onEditMetadata = comVibracao(forte = false) { editingDownload = item },
                            onDelete = comVibracao(forte = true) { viewModel.deleteDownload(item.id) },
                            onRetry = comVibracao(forte = true) { viewModel.retryDownload(item) }
                        )
                    }

                    // Spinner da proxima pagina.
                    if (pagingItems.loadState.append is LoadState.Loading) {
                        item {
                            Box(modifier = Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator(modifier = Modifier.size(28.dp), color = YTDownPurple, strokeWidth = 2.dp)
                            }
                        }
                    }
                }
            }
        }

        editingDownload?.let { item ->
            EditDownloadMetadataDialog(
                item = item,
                onDismiss = { editingDownload = null },
                onSave = { newTitle, newArtist, newAlbum ->
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    viewModel.updateDownloadMetadata(item.id, newTitle, newArtist, newAlbum)
                    editingDownload = null
                }
            )
        }
    }
}

@Composable
private fun BotaoDeAcao(icone: ImageVector, descricao: String, cor: Color, onClick: () -> Unit) {
    IconButton(onClick = onClick) { Icon(icone, descricao, tint = cor) }
}

@Composable
fun EditDownloadMetadataDialog(
    item: DownloadItemEntity,
    onDismiss: () -> Unit,
    onSave: (newTitle: String, newArtist: String?, newAlbum: String?) -> Unit
) {
    var title by remember { mutableStateOf(item.title) }
    var artist by remember { mutableStateOf(item.artist ?: "") }
    var album by remember { mutableStateOf(item.album ?: "") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Editar metadados", color = Color.White) },
        text = {
            Column {
                CampoDeMetadado(title, { title = it }, "Título", Modifier.padding(bottom = 8.dp))
                CampoDeMetadado(artist, { artist = it }, "Artista", Modifier.padding(bottom = 8.dp))
                CampoDeMetadado(album, { album = it }, "Álbum")
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(title, artist.ifBlank { null }, album.ifBlank { null }) }) { Text("Salvar") }
        },
        dismissButton = { BotaoCancelar(onDismiss) }
    )
}

@Composable
private fun CampoDeMetadado(valor: String, onChange: (String) -> Unit, rotulo: String, modifier: Modifier = Modifier) {
    OutlinedTextField(
        value = valor,
        onValueChange = onChange,
        label = { Text(rotulo) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth().then(modifier),
        textStyle = LocalTextStyle.current.copy(color = Color.White),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = YTDownPurple,
            unfocusedBorderColor = SurfaceDark,
            focusedLabelColor = YTDownPurple,
            unfocusedLabelColor = TextSecondary
        )
    )
}

@Composable
private fun EmptyState(onNavigateToBrowser: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(Icons.Default.DownloadForOffline, null, modifier = Modifier.size(80.dp), tint = SurfaceDark)
        Spacer(modifier = Modifier.height(16.dp))
        Text("Nenhum download encontrado", color = TextSecondary, fontSize = 16.sp)
        Spacer(modifier = Modifier.height(24.dp))
        Button(
            onClick = onNavigateToBrowser,
            colors = ButtonDefaults.buttonColors(containerColor = YTDownPurple),
            shape = RoundedCornerShape(12.dp)
        ) { Text("Começar a baixar", fontWeight = FontWeight.Bold) }
    }
}
