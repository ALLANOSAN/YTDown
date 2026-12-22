package com.example.ytdown.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.example.ytdown.core.domain.DownloadItemEntity
import com.example.ytdown.providers.DownloadDiagnosticsProvider
import com.example.ytdown.ui.theme.SurfaceDark
import com.example.ytdown.ui.theme.TextSecondary
import com.example.ytdown.ui.theme.YTDownPurple

@Composable
fun DownloadDiagnosticsScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val viewModel: DownloadDiagnosticsProvider = hiltViewModel()
    val failedDownloads by viewModel.failedDownloads.collectAsState()
    val diagnosticsStats by viewModel.diagnosticsStats.collectAsState()

    TelaInterna(topBar = { BarraDeVoltar(onBack) { Text("Diagnóstico de Downloads", color = Color.White) } }) { padding ->
        Column(modifier = modifier.fillMaxSize().padding(padding).padding(16.dp)) {
            Surface(modifier = Modifier.fillMaxWidth(), color = SurfaceDark, shape = RoundedCornerShape(16.dp)) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    listOf("Total" to "total", "Concluídos" to "completed", "Falhas" to "failed").forEach { (label, chave) ->
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(label, color = TextSecondary, fontSize = 12.sp)
                            Text((diagnosticsStats[chave] ?: 0).toString(), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = "Os registros de diagnóstico também são enviados para o Firebase Crashlytics.",
                color = TextSecondary,
                fontSize = 13.sp
            )
            Spacer(modifier = Modifier.height(16.dp))

            if (failedDownloads.isEmpty()) {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = null, tint = TextSecondary, modifier = Modifier.size(40.dp))
                    Spacer(modifier = Modifier.height(12.dp))
                    Text("Nenhuma falha recente encontrada.", color = TextSecondary, fontSize = 14.sp)
                }
            } else {
                BotaoRoxo("Limpar logs de falha") { viewModel.clearFailedLogs() }
                Spacer(modifier = Modifier.height(16.dp))
                LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxSize()) {
                    items(failedDownloads, key = { it.id }) { item ->
                        FailedDownloadCard(item = item, onRetry = { viewModel.retryDownload(item) })
                    }
                }
            }
        }
    }
}

@Composable
private fun BotaoRoxo(texto: String, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        colors = ButtonDefaults.buttonColors(containerColor = YTDownPurple)
    ) { Text(texto) }
}

@Composable
private fun FailedDownloadCard(item: DownloadItemEntity, onRetry: () -> Unit) {
    Surface(modifier = Modifier.fillMaxWidth(), color = SurfaceDark, shape = RoundedCornerShape(16.dp)) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Error, contentDescription = null, tint = Color.Red)
                Spacer(modifier = Modifier.width(12.dp))
                Column {
                    Text(item.title, color = Color.White, fontWeight = FontWeight.Bold)
                    Text(item.url, color = TextSecondary, fontSize = 12.sp, maxLines = 1)
                }
            }
            Spacer(modifier = Modifier.height(10.dp))
            Text("Caminho: ${item.outputPath}", color = TextSecondary, fontSize = 12.sp, maxLines = 1)
            Spacer(modifier = Modifier.height(12.dp))
            BotaoRoxo("Tentar novamente", onRetry)
        }
    }
}
