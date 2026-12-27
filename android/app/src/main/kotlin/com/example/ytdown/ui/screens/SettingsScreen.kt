package com.example.ytdown.ui.screens

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Label
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ytdown.R
import com.example.ytdown.core.backup.BackupJson
import com.example.ytdown.services.StorageService
import com.example.ytdown.ui.SystemViewModel
import com.example.ytdown.ui.theme.*
import java.io.File

private val Verde = Color(0xFF388E3C)
private val Laranja = Color(0xFFF57C00)

@Composable
fun SettingsScreen(
    viewModel: SystemViewModel,
    onBack: () -> Unit,
    onNavigateToDiagnostics: () -> Unit,
    onNavigateToEqualizer: () -> Unit
) {
    val state by viewModel.state.collectAsState()
    val context = LocalContext.current

    var cookieStatus by remember { mutableStateOf<String?>(null) }
    val cookiesLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        cookieStatus = if (uri == null) "Importação cancelada." else importarCookies(context, uri)
    }

    // Backup JSON via SAF: o usuário escolhe onde salvar/abrir; a leitura/escrita fica no ViewModel.
    val exportBackupLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        uri?.let { viewModel.exportBackup(it) }
    }
    val importBackupLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { viewModel.importBackup(it) }
    }

    // Quando o StorageService nao consegue exportar via MediaStore, emite um SafPickerRequest
    // e este launcher abre o seletor de arquivo nativo do Android.
    val safPickerRequest: StorageService.Companion.SafPickerRequest? by viewModel.safPickerRequest.collectAsStateWithLifecycle()
    val safLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(safPickerRequest?.mimeType ?: "*/*")
    ) { uri ->
        uri?.let { StorageService.getInstance().completeSafExport(context, it) }
        viewModel.clearSafPickerRequest()
    }
    LaunchedEffect(safPickerRequest) {
        safPickerRequest?.let { safLauncher.launch(it.displayName) }
    }

    // A mensagem ficava numa Surface no fim da tela rolavel, longe do botao: quem apertava
    // "Reparar Tags" nao via nada acontecer. O Snackbar aparece por cima e some sozinho.
    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(state.lastMessage) {
        state.lastMessage?.let { snackbarHostState.showSnackbar(it) }
    }
    val temNovaVersao = state.lastMessage?.contains("Nova versão disponível", ignoreCase = true) == true

    TelaInterna(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            BarraDeVoltar(onBack) {
                Text(stringResource(R.string.settings_title), color = Color.White, style = MaterialTheme.typography.titleLarge)
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier.padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            BentoCard(
                modifier = Modifier.fillMaxWidth(),
                title = stringResource(R.string.settings_engine_title),
                subtitle = "yt-dlp v${state.ytDlpVersion}",
                icon = Icons.Default.SettingsInputComponent,
                color = YTDownPurple.copy(alpha = 0.1f)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (state.isUpdating) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = YTDownPurple)
                        Spacer(modifier = Modifier.width(8.dp))
                    }
                    Text(
                        if (state.isUpdating) "Atualizando para v${state.latestVersion}..." else "Versão PyPI: ${state.latestVersion}",
                        color = TextSecondary,
                        fontSize = 12.sp
                    )
                }
                Spacer(modifier = Modifier.height(12.dp))
                BotaoCheio(
                    texto = if (temNovaVersao) "Instalar Atualização" else "Verificar Atualização",
                    cor = if (temNovaVersao) Verde else YTDownPurple,
                    enabled = !state.isUpdating && !state.isCheckingUpdate,
                ) {
                    if (temNovaVersao) viewModel.updateYtDlp() else viewModel.refreshYtDlpVersion(forceNetwork = true)
                }
            }

            BentoCard(
                modifier = Modifier.fillMaxWidth(),
                title = "Diagnóstico de rede",
                subtitle = "Última busca, bot-check e IPv6",
                icon = Icons.Default.Wifi,
                color = Color(0xFF1976D2).copy(alpha = 0.1f)
            ) {
                Text("Cliente: ${state.diagnostico.cliente ?: "nenhum"}", color = Color.White, fontSize = 14.sp)
                Spacer(modifier = Modifier.height(4.dp))
                Text("Tentativas: ${state.diagnostico.tentados} · Recusas: ${state.diagnostico.recusas}", color = TextSecondary, fontSize = 12.sp)
                Spacer(modifier = Modifier.height(4.dp))
                val bot = if (state.diagnostico.botCheck) {
                    "sim${state.diagnostico.botCheckMotivo?.let { " — $it" } ?: ""}"
                } else {
                    "não"
                }
                Text("Bot-check: $bot", color = Color.White, fontSize = 14.sp)
                Spacer(modifier = Modifier.height(4.dp))
                Text("IPv6 na rede ativa: ${state.ipv6}", color = TextSecondary, fontSize = 12.sp)
                Spacer(modifier = Modifier.height(12.dp))
                BotaoCheio(
                    texto = if (state.isCheckingDiagnostico) "Atualizando..." else "Atualizar",
                    cor = YTDownPurple,
                    enabled = !state.isCheckingDiagnostico,
                ) { viewModel.refreshDiagnostico() }
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                BentoCard(
                    modifier = Modifier.weight(1f).height(200.dp),
                    title = stringResource(R.string.settings_repair_tags),
                    subtitle = "ID3 & Metadados",
                    icon = Icons.AutoMirrored.Filled.Label,
                    onClick = { if (!state.isRepairing) viewModel.repairAllMetadata() }
                ) {
                    if (state.isRepairing) BarraDeProgresso(state.repairProgress)
                }
                BentoCard(
                    modifier = Modifier.weight(1f).height(200.dp),
                    title = stringResource(R.string.settings_diagnostics),
                    subtitle = "Logs de Falhas",
                    icon = Icons.Default.BugReport,
                    onClick = onNavigateToDiagnostics,
                    color = Color(0xFFD32F2F).copy(alpha = 0.1f)
                )
            }

            CartaoDeDownloads()

            BentoCard(
                modifier = Modifier.fillMaxWidth(),
                title = stringResource(R.string.settings_export_library),
                subtitle = "Salvar na pasta pública",
                icon = Icons.Default.FolderOpen,
                color = Verde.copy(alpha = 0.1f)
            ) {
                Text("Copia os arquivos concluídos para as pastas de Música e Vídeo do celular.", color = TextSecondary, fontSize = 13.sp)
                if (state.isExporting) {
                    Spacer(modifier = Modifier.height(12.dp))
                    BarraDeProgresso(state.exportProgress)
                }
                Spacer(modifier = Modifier.height(12.dp))
                BotaoCheio(
                    texto = if (state.isExporting) "Exportando..." else stringResource(R.string.action_export),
                    cor = Verde,
                    enabled = !state.isExporting && !state.isRepairing,
                ) { viewModel.exportAllToPublicFolders() }
            }

            BentoCard(
                modifier = Modifier.fillMaxWidth(),
                title = "Backup dos dados",
                subtitle = "Favoritos, playlists, histórico e downloads",
                icon = Icons.Default.Backup,
                color = Color(0xFF1976D2).copy(alpha = 0.1f)
            ) {
                Text(
                    "Salva tudo num arquivo JSON para reinstalar ou trocar de celular sem perder seus dados.",
                    color = TextSecondary,
                    fontSize = 13.sp
                )
                Spacer(modifier = Modifier.height(12.dp))
                BotaoCheio("Exportar backup", Color(0xFF1976D2)) {
                    exportBackupLauncher.launch(BackupJson.nomeDeArquivo())
                }
                Spacer(modifier = Modifier.height(8.dp))
                BotaoCheio("Importar backup", YTDownPurple) {
                    importBackupLauncher.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
                }
            }

            BentoCard(
                modifier = Modifier.fillMaxWidth(),
                title = "Conta YouTube",
                subtitle = "Importar cookies.txt desbloqueia vídeos que o YouTube esconde de acesso anônimo",
                icon = Icons.Default.Cookie,
                color = Laranja.copy(alpha = 0.1f)
            ) {
                cookieStatus?.let {
                    Text(it, color = TextSecondary, fontSize = 13.sp)
                    Spacer(modifier = Modifier.height(12.dp))
                }
                BotaoCheio("Importar cookies.txt", Laranja) {
                    cookiesLauncher.launch(arrayOf("text/plain", "application/octet-stream"))
                }
            }

            CartaoDeTarefa(stringResource(R.string.settings_enrich_artwork), "Busca automática de fotos", Icons.Default.AutoFixHigh, state.isRepairing) {
                viewModel.enrichAllArtwork()
            }
            CartaoDeTarefa("Recuperar arquivos", "Conserta m4a ilegíveis e capas trocadas", Icons.Default.Build, state.isRepairing) {
                viewModel.recuperarArquivos()
            }
            CartaoDeTarefa("Renomear arquivos", "Nome do arquivo = \"Artista - Título\" das tags", Icons.Default.DriveFileRenameOutline, state.isRepairing) {
                viewModel.renomearArquivos()
            }

            state.lastMessage?.let {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = YTDownPurple.copy(alpha = 0.15f),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text(it, color = YTDownPurple, fontSize = 14.sp, modifier = Modifier.padding(16.dp))
                }
            }
            Spacer(modifier = Modifier.height(32.dp))
        }
    }
}

/** Copia o cookies.txt escolhido para filesDir e devolve a mensagem de status. */
private fun importarCookies(context: android.content.Context, uri: android.net.Uri): String = try {
    val dest = File(context.filesDir, "cookies.txt")
    val input = context.contentResolver.openInputStream(uri)
        ?: throw IllegalStateException("Não foi possível ler o arquivo selecionado")
    input.use { inputStream -> dest.outputStream().use { out -> inputStream.copyTo(out) } }
    val size = dest.length()
    val isNetscape = String(dest.readBytes(), Charsets.UTF_8).startsWith("# Netscape HTTP Cookie File")
    if (size <= 0L || !isNetscape) {
        dest.delete()
        "Arquivo inválido! Precisa ser um cookies.txt exportado pela extensão 'Get cookies.txt LOCALLY' (formato Netscape)."
    } else {
        "Cookies importados ($size bytes)! Reinicie o download dos vídeos indisponíveis."
    }
} catch (e: Exception) {
    "Falha ao importar: ${e.message}"
}

/**
 * Quantas musicas baixam ao mesmo tempo e se cada uma usa 4 conexoes: as mesmas opcoes do SnapTube
 * (Wi-Fi e dados moveis de 1 a 10, padrao 2). Vale a partir do proximo download.
 */
@Composable
private fun CartaoDeDownloads() {
    val contexto = LocalContext.current.applicationContext
    val preferencias = remember { com.example.ytdown.core.infrastructure.work.PreferenciasDeDownload(contexto) }
    var wifi by remember { mutableIntStateOf(preferencias.simultaneos(emWifi = true)) }
    var dados by remember { mutableIntStateOf(preferencias.simultaneos(emWifi = false)) }
    var variasConexoes by remember { mutableStateOf(preferencias.variasConexoes) }
    BentoCard(Modifier.fillMaxWidth(), "Downloads", "Músicas ao mesmo tempo", Icons.Default.Download) {
        BarraDeQuantidade("No Wi-Fi", wifi) { wifi = it; preferencias.definirSimultaneos(emWifi = true, quantos = it) }
        BarraDeQuantidade("Nos dados móveis", dados) { dados = it; preferencias.definirSimultaneos(emWifi = false, quantos = it) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Várias conexões por música", color = Color.White, fontSize = 14.sp)
                Text("Baixa cada arquivo em 4 partes ao mesmo tempo", color = TextSecondary, fontSize = 12.sp)
            }
            Switch(
                checked = variasConexoes,
                onCheckedChange = { variasConexoes = it; preferencias.variasConexoes = it },
                colors = SwitchDefaults.colors(checkedTrackColor = YTDownPurple),
            )
        }
    }
}

@Composable
private fun BarraDeQuantidade(rotulo: String, valor: Int, aoMudar: (Int) -> Unit) {
    val maximo = com.example.ytdown.core.infrastructure.work.PreferenciasDeDownload.MAXIMO
    Text("$rotulo: $valor ${if (valor == 1) "música" else "músicas"}", color = Color.White, fontSize = 14.sp)
    Slider(
        value = valor.toFloat(),
        onValueChange = { aoMudar(it.toInt()) },
        valueRange = 1f..maximo.toFloat(),
        steps = maximo - 2,
        colors = SliderDefaults.colors(thumbColor = YTDownPurple, activeTrackColor = YTDownPurple),
    )
}

@Composable
private fun BotaoCheio(texto: String, cor: Color, enabled: Boolean = true, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth(),
        colors = ButtonDefaults.buttonColors(containerColor = cor)
    ) { Text(texto) }
}

/** Tarefa da biblioteca inteira em largura total: o toque e ignorado enquanto um reparo roda. */
@Composable
private fun CartaoDeTarefa(titulo: String, subtitulo: String, icone: ImageVector, ocupado: Boolean, acao: () -> Unit) =
    BentoCard(Modifier.fillMaxWidth(), titulo, subtitulo, icone, onClick = { if (!ocupado) acao() })

@Composable
private fun BentoCard(
    modifier: Modifier = Modifier,
    title: String,
    subtitle: String,
    icon: ImageVector,
    color: Color = SurfaceDark,
    onClick: (() -> Unit)? = null,
    // ColumnScope: o conteudo empilha direto na coluna do cartao.
    content: @Composable (ColumnScope.() -> Unit)? = null
) {
    Surface(modifier = modifier.clip(RoundedCornerShape(24.dp)), color = SurfaceDark, shape = RoundedCornerShape(24.dp)) {
        Box(
            modifier = Modifier
                .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
                .background(Brush.verticalGradient(colors = listOf(color, SurfaceDark)))
                .padding(20.dp)
        ) {
            Column {
                Icon(
                    icon,
                    null,
                    tint = if (color != SurfaceDark) color.copy(alpha = 1f) else YTDownPurple,
                    modifier = Modifier.size(28.dp)
                )
                Spacer(modifier = Modifier.height(16.dp))
                Text(title, color = Color.White, style = MaterialTheme.typography.titleLarge, fontSize = 18.sp)
                Text(subtitle, color = TextSecondary, style = MaterialTheme.typography.bodyLarge, fontSize = 13.sp)
                if (content != null) {
                    Spacer(modifier = Modifier.height(16.dp))
                    content()
                }
            }
        }
    }
}
