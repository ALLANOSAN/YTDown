package com.example.ytdown.ui.components

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.example.ytdown.core.domain.DownloadItemEntity
import com.example.ytdown.ui.theme.SurfaceDark
import com.example.ytdown.ui.theme.TextSecondary

/** Confirma antes de apagar: o arquivo sai do celular e nao volta. */
@Composable
fun ConfirmarExclusaoDialog(
    musica: DownloadItemEntity,
    onConfirmar: () -> Unit,
    onCancelar: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onCancelar,
        containerColor = SurfaceDark,
        title = { Text("Excluir música?", color = Color.White) },
        text = {
            val doAlbum = musica.album?.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
            Text(
                "\"${musica.title}\"$doAlbum será apagada do celular e da biblioteca. Não dá para desfazer.",
                color = TextSecondary,
            )
        },
        confirmButton = {
            Button(onClick = onConfirmar, colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFF6B6B))) {
                Text("Excluir")
            }
        },
        dismissButton = {
            TextButton(onClick = onCancelar) { Text("Cancelar", color = TextSecondary) }
        },
    )
}
