package com.example.ytdown.ui.screens

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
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
