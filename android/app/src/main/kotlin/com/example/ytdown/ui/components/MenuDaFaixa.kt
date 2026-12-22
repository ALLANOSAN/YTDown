package com.example.ytdown.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import com.example.ytdown.ui.theme.SurfaceDark
import com.example.ytdown.ui.theme.YTDownPurple

/** Vermelho das acoes que apagam (Excluir, Remover da Playlist). */
val VermelhoDeApagar = Color(0xFFFF6B6B)

/** Uma linha dos menus de segurar a musica: icone, texto e acao. */
@Composable
fun ItemDoMenu(
    texto: String,
    icone: ImageVector,
    onClick: () -> Unit,
    corDoIcone: Color = YTDownPurple,
    corDoTexto: Color = Color.White,
) {
    ListItem(
        headlineContent = { Text(texto) },
        leadingContent = { Icon(icone, null, tint = corDoIcone) },
        modifier = Modifier.clickable(onClick = onClick),
        colors = ListItemDefaults.colors(containerColor = Color.Transparent, headlineColor = corDoTexto),
    )
}

/** Dialogo de editar um campo de texto (nome, artista, album da faixa). */
@Composable
fun EditarCampoDialog(
    titulo: String,
    rotulo: String,
    valorInicial: String,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
) {
    var valor by remember { mutableStateOf(valorInicial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SurfaceDark,
        title = { Text(titulo, color = Color.White) },
        text = {
            TextField(
                value = valor,
                onValueChange = { valor = it },
                label = { Text(rotulo) },
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = Color.Transparent,
                    unfocusedContainerColor = Color.Transparent,
                    focusedLabelColor = YTDownPurple,
                ),
            )
        },
        confirmButton = {
            Button(onClick = { onSave(valor) }, colors = ButtonDefaults.buttonColors(containerColor = YTDownPurple)) {
                Text("Salvar")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
}
