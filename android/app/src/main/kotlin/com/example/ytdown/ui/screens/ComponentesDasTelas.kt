package com.example.ytdown.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.example.ytdown.ui.theme.SurfaceDark
import com.example.ytdown.ui.theme.TextSecondary
import com.example.ytdown.ui.theme.YTDownPurple

/**
 * Scaffold de fundo preto das telas internas. Aninhado: o de RootApp.kt ja consome os insets
 * das barras do sistema, sem zerar o padding entraria duas vezes (a altura da topBar segue vindo).
 */
@Composable
internal fun TelaInterna(
    topBar: @Composable () -> Unit = {},
    bottomBar: @Composable () -> Unit = {},
    snackbarHost: @Composable () -> Unit = {},
    content: @Composable (PaddingValues) -> Unit,
) {
    Scaffold(
        contentWindowInsets = WindowInsets(0),
        topBar = topBar,
        bottomBar = bottomBar,
        snackbarHost = snackbarHost,
        containerColor = Color.Black,
        content = content,
    )
}

/** TopAppBar preta com a seta de voltar. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BarraDeVoltar(
    onBack: () -> Unit,
    actions: @Composable RowScope.() -> Unit = {},
    title: @Composable () -> Unit,
) {
    TopAppBar(
        title = title,
        navigationIcon = {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, null, tint = Color.White) }
        },
        actions = actions,
        colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Black)
    )
}

/** Barrinha roxa de 4dp do progresso das tarefas longas. */
@Composable
internal fun BarraDeProgresso(progresso: Float) {
    LinearProgressIndicator(
        progress = { progresso },
        modifier = Modifier.fillMaxWidth().height(4.dp),
        color = YTDownPurple
    )
}

/** "Cancelar" cinza dos dialogos das telas. */
@Composable
internal fun BotaoCancelar(onClick: () -> Unit) {
    TextButton(onClick = onClick) { Text("Cancelar", color = TextSecondary) }
}

/** Capa quadrada recortada com cantos arredondados (listas de faixas e de grupos). */
@Composable
internal fun Capa(model: Any?, tamanho: Dp, canto: Dp = 8.dp) {
    AsyncImage(
        model = model,
        contentDescription = null,
        modifier = Modifier.size(tamanho).clip(RoundedCornerShape(canto)),
        contentScale = ContentScale.Crop
    )
}

/** Cores do TextField sem sublinhado, com cursor e rotulo brancos (buscas de Downloads e Inicio). */
@Composable
internal fun coresDeCampoSemBorda(fundo: Color) = TextFieldDefaults.colors(
    focusedContainerColor = fundo,
    unfocusedContainerColor = fundo,
    focusedIndicatorColor = Color.Transparent,
    unfocusedIndicatorColor = Color.Transparent,
    cursorColor = Color.White,
    focusedLabelColor = Color.White,
    unfocusedLabelColor = Color.White
)

/** Campo de uma linha com borda roxa no foco dos dialogos de editar metadados. */
@Composable
internal fun CampoDeMetadado(valor: String, onChange: (String) -> Unit, rotulo: String, modifier: Modifier = Modifier) {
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
