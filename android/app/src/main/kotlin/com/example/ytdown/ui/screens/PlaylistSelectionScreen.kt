package com.example.ytdown.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ytdown.ui.DownloadViewModel
import com.example.ytdown.ui.components.DownloadOptionsBottomSheet
import com.example.ytdown.ui.theme.*

@Composable
fun PlaylistSelectionScreen(
    viewModel: DownloadViewModel,
    onBack: () -> Unit,
    onFinish: () -> Unit
) {
    val state by viewModel.inputState.collectAsState()
    val selectedCount = state.fetchedItems.count { it.isSelected }
    var showOptionsSheet by remember { mutableStateOf(false) }

    // Opcoes (tags + formato) antes de iniciar o download.
    if (showOptionsSheet) {
        DownloadOptionsBottomSheet(
            viewModel = viewModel,
            onDismiss = { showOptionsSheet = false },
            onConfirm = {
                showOptionsSheet = false
                onFinish()
            }
        )
    }

    TelaInterna(
        topBar = {
            BarraDeVoltar(
                onBack = onBack,
                actions = { TextButton(onClick = { viewModel.onSelectAllItems() }) { Text("Tudo", color = YTDownPurple) } }
            ) {
                Column {
                    Text("Selecionar Músicas", color = Color.White, fontSize = 18.sp)
                    Text("$selectedCount selecionadas", color = TextSecondary, fontSize = 12.sp)
                }
            }
        },
        bottomBar = {
            if (selectedCount > 0) {
                Surface(modifier = Modifier.fillMaxWidth(), color = Color.Black, tonalElevation = 8.dp) {
                    Button(
                        onClick = { showOptionsSheet = true },
                        modifier = Modifier.fillMaxWidth().padding(16.dp).height(56.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = YTDownPurple),
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        Icon(Icons.Default.Download, null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Baixar $selectedCount itens", fontWeight = FontWeight.Bold)
                    }
                }
            }
        },
    ) { padding ->
        if (state.fetchedItems.isEmpty()) {
            Box(modifier = Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = "Nenhuma faixa encontrada para este link.",
                    color = TextSecondary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Medium
                )
            }
            return@TelaInterna
        }

        LazyColumn(
            modifier = Modifier.padding(padding).fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            items(state.fetchedItems) { item ->
                val selecionado = item.isSelected
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (selecionado) YTDownPurple.copy(alpha = 0.1f) else SurfaceDark)
                        .clickable { viewModel.onVideoSelected(item, !selecionado) }
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Capa(item.thumbnail, 60.dp)
                    Spacer(modifier = Modifier.width(12.dp))
                    Text(
                        item.title.value,
                        color = Color.White,
                        fontSize = 14.sp,
                        maxLines = 2,
                        fontWeight = if (selecionado) FontWeight.Bold else FontWeight.Normal,
                        modifier = Modifier.weight(1f)
                    )
                    Icon(
                        if (selecionado) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                        contentDescription = null,
                        tint = if (selecionado) YTDownPurple else TextSecondary
                    )
                }
            }
        }
    }
}
