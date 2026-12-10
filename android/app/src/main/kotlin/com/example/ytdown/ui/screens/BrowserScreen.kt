package com.example.ytdown.ui.screens

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.activity.compose.BackHandler
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ytdown.core.domain.DownloadType
import com.example.ytdown.core.domain.VideoUrl
import com.example.ytdown.providers.EnderecoDoNavegador
import com.example.ytdown.providers.browserProvider
import com.example.ytdown.ui.DownloadViewModel
import com.example.ytdown.ui.theme.SurfaceDark
import com.example.ytdown.ui.theme.TextSecondary
import com.example.ytdown.ui.theme.YTDownPurple

@Composable
fun BrowserScreen(
        navegador: NavegadorRetido,
        viewModel: DownloadViewModel = hiltViewModel(),
        onUrlRequest: (VideoUrl) -> Unit
) {
    val browserState by browserProvider.state.collectAsStateWithLifecycle()
    val inputState by viewModel.inputState.collectAsStateWithLifecycle()
    val focusManager = LocalFocusManager.current
    val teclado = LocalSoftwareKeyboardController.current
    var canGoBack by remember { mutableStateOf(false) }
    var canGoForward by remember { mutableStateOf(false) }
    var editando by remember { mutableStateOf(false) }
    // O toque que da foco tambem posiciona o cursor depois do onFocusChanged;
    // a selecao de tudo vai no primeiro onValueChange apos ganhar o foco.
    var selecionarTudo by remember { mutableStateOf(false) }
    var campo by remember { mutableStateOf(TextFieldValue(browserState.currentUrl)) }

    // A pagina so reescreve o campo quando o usuario nao esta digitando: o
    // YouTube troca de endereco sozinho e apagava o que estava sendo digitado.
    LaunchedEffect(browserState.currentUrl, editando) {
        val texto = EnderecoDoNavegador.textoDoCampo(
                urlDaPagina = browserState.currentUrl,
                digitando = campo.text.takeIf { editando },
        )
        if (texto != campo.text) campo = TextFieldValue(texto)
    }

    DisposableEffect(navegador) {
        navegador.aoMudarHistorico = {
            canGoBack = navegador.webView.canGoBack()
            canGoForward = navegador.webView.canGoForward()
        }
        navegador.aoMudarHistorico()
        onDispose { navegador.guardar() }
    }

    fun carregar() {
        val url = EnderecoDoNavegador.paraCarregar(campo.text) ?: return
        browserProvider.setUrl(url)
        navegador.webView.loadUrl(url)
        // O foco vai para a pagina, como num navegador. So soltar o foco nao
        // basta: com teclado fisico a janela sai do modo de toque e o Android
        // devolve o foco ao primeiro campo — o de endereco (medido: 4 ms depois),
        // com o teclado aberto por cima das abas e os botoes sumidos.
        focusManager.clearFocus(force = true)
        navegador.webView.requestFocus()
        teclado?.hide()
    }

    BackHandler(enabled = editando) { focusManager.clearFocus() }
    BackHandler(enabled = !editando && canGoBack) { navegador.webView.goBack() }

    Scaffold(
            // Scaffold aninhado: o de RootApp.kt ja consome os insets das barras
            // do sistema. Sem zerar, o padding entra duas vezes.
            contentWindowInsets = WindowInsets(0),
            floatingActionButton = {
                if (browserState.isYoutube && !editando) {
                    var targetButtonScale = 1f
                    if (browserState.isLoading) {
                        targetButtonScale = 0.92f
                    }
                    val buttonScale by animateFloatAsState(targetButtonScale)
                    ExtendedFloatingActionButton(
                            onClick = {
                                if (!browserState.isLoading)
                                        onUrlRequest(VideoUrl(browserState.currentUrl))
                            },
                            modifier = Modifier.scale(buttonScale),
                            containerColor = YTDownPurple,
                            contentColor = Color.White
                    ) {
                        if (browserState.isLoading) {
                            CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    color = Color.White,
                                    strokeWidth = 2.dp
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Carregando", fontWeight = FontWeight.SemiBold)
                        } else {
                            Icon(
                                    Icons.AutoMirrored.Filled.ArrowForward,
                                    contentDescription = "Baixar"
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Baixar", fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            },
            containerColor = SurfaceDark
    ) { padding ->
        if (inputState.showDialog) {
            TagEditorDialog(
                    viewModel = viewModel,
                    onConfirm = { folder ->
                        viewModel.startDownloadFlow(folder)
                    }
            )
        }

        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            // Sem o titulo "Navegador" (a aba de baixo ja diz onde se esta) e com
            // margem so na barra: a pagina ocupa a largura toda.
            Card(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF121212))
            ) {
                Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                ) {
                    // Digitando, os botoes saem e o campo usa a barra toda: com
                    // eles, cabiam ~12 letras e o cursor nao chegava ao fim do link.
                    if (!editando) {
                        IconButton(
                                onClick = { navegador.webView.goBack() },
                                enabled = canGoBack,
                                modifier = Modifier.size(40.dp)
                        ) {
                            Icon(
                                    Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = "Voltar",
                                    tint = if (canGoBack) Color.White else Color.Gray
                            )
                        }
                        IconButton(
                                onClick = { navegador.webView.goForward() },
                                enabled = canGoForward,
                                modifier = Modifier.size(40.dp)
                        ) {
                            Icon(
                                    Icons.AutoMirrored.Filled.Redo,
                                    contentDescription = "Avançar",
                                    tint = if (canGoForward) Color.White else Color.Gray
                            )
                        }
                        IconButton(
                                onClick = { navegador.webView.reload() },
                                modifier = Modifier.size(40.dp)
                        ) {
                            Icon(
                                    Icons.Default.Refresh,
                                    contentDescription = "Recarregar",
                                    tint = Color.White
                            )
                        }
                    }

                    OutlinedTextField(
                            value = campo,
                            onValueChange = { tv ->
                                campo = if (selecionarTudo) {
                                    selecionarTudo = false
                                    tv.copy(selection = TextRange(0, tv.text.length))
                                } else {
                                    tv
                                }
                            },
                            modifier = Modifier
                                    .weight(1f)
                                    .onFocusChanged { state ->
                                        if (state.isFocused && !editando) selecionarTudo = true
                                        editando = state.isFocused
                                    },
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                            keyboardActions = KeyboardActions(onGo = { carregar() }),
                            placeholder = {
                                Text("Pesquisar ou digitar URL", color = TextSecondary)
                            },
                            singleLine = true,
                            textStyle = LocalTextStyle.current.copy(color = Color.White),
                            colors =
                                    OutlinedTextFieldDefaults.colors(
                                            unfocusedBorderColor = Color.Transparent,
                                            focusedBorderColor = YTDownPurple,
                                            focusedContainerColor = Color(0xFF1A1A1A),
                                            unfocusedContainerColor = Color(0xFF1A1A1A),
                                            focusedLabelColor = Color.White,
                                            unfocusedLabelColor = TextSecondary
                                    )
                    )

                    Spacer(modifier = Modifier.width(4.dp))

                    IconButton(
                            onClick = { carregar() },
                            modifier =
                                    Modifier.size(40.dp)
                                            .background(
                                                    YTDownPurple,
                                                    shape = RoundedCornerShape(12.dp)
                                            )
                    ) {
                        Icon(
                                Icons.AutoMirrored.Filled.ArrowForward,
                                contentDescription = "Ir",
                                tint = Color.White
                        )
                    }
                }
            }

            if (browserState.progress < 1.0) {
                LinearProgressIndicator(
                        progress = { browserState.progress.toFloat() },
                        modifier = Modifier.fillMaxWidth().height(3.dp),
                        color = YTDownPurple,
                        trackColor = Color(0xFF1A1A1A)
                )
            }

            // Largura toda: com 16 dp de cada lado a pagina tinha 343 px CSS, menos
            // que os 360 px da gaveta lateral do YouTube, que sobrava como uma
            // faixa cinza na esquerda.
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                AndroidView(
                        factory = { navegador.emprestar() },
                        modifier = Modifier.fillMaxSize()
                )
            }
        }
    }
}

@Composable
fun DownloadConfigDialog(
        state: com.example.ytdown.ui.DownloadInputState,
        onDismiss: () -> Unit,
        onStart: () -> Unit,
        onTypeSelected: (DownloadType) -> Unit
) {
    AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("Configurar Download", color = Color.White) },
            text = {
                Column {
                    Text(
                            "Deseja baixar como ${if (state.isPlaylist) "playlist" else "vídeo"}?",
                            color = Color.White
                    )
                }
            },
            confirmButton = { TextButton(onClick = onStart) { Text("Confirmar") } },
            dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } }
    )
}
