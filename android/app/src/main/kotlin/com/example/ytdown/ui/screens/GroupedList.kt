package com.example.ytdown.ui.screens

import com.example.ytdown.core.artwork.capa
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ytdown.core.domain.DownloadItemEntity
import com.example.ytdown.ui.LibraryViewModel
import com.example.ytdown.ui.components.StaggeredVerticalEntrance
import com.example.ytdown.ui.theme.TextSecondary

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun GroupedList(
    groups: Map<String, List<DownloadItemEntity>>,
    icon: ImageVector,
    onNavigate: (String) -> Unit,
    libraryViewModel: LibraryViewModel,
    isArtistGroup: Boolean = false,
    onLongClick: ((String, String?) -> Unit)? = null
) {
    if (groups.isEmpty()) {
        EmptyLibraryMessage()
        return
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        val keys = groups.keys.toList()
        itemsIndexed(items = keys, key = { _, it -> it }) { index, key ->
            StaggeredVerticalEntrance(index = index) {
                val groupItems = groups[key] ?: emptyList()
                val fotoDoArtista = groupItems.firstNotNullOfOrNull { it.artistArtPath?.ifEmpty { null } }
                    .takeIf { isArtistGroup }
                val comCapa = groupItems.firstOrNull { !it.albumArtPath.isNullOrEmpty() } ?: groupItems.firstOrNull()
                val artwork: Any? = fotoDoArtista?.takeIf { java.io.File(it).isFile } ?: comCapa?.capa()
                // O dialogo de edicao recebe o caminho, como antes.
                val foto = fotoDoArtista ?: comCapa?.albumArtPath

                Row(
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).combinedClickable(
                            onClick = { libraryViewModel.triggerHapticClick(); onNavigate(key) },
                            onLongClick = { libraryViewModel.triggerHapticHeavy(); onLongClick?.invoke(key, foto) }
                        ),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Icone por baixo: aparece quando nem o arquivo nem o cache tem capa.
                    androidx.compose.foundation.layout.Box {
                        Surface(modifier = Modifier.size(60.dp), shape = RoundedCornerShape(8.dp), color = Color(0xFF1A1A1A)) {
                            Box(contentAlignment = Alignment.Center) { Icon(icon, null, tint = TextSecondary) }
                        }
                        if (artwork != null) Capa(artwork, 60.dp)
                    }
                    Spacer(modifier = Modifier.width(16.dp))
                    Column {
                        Text(key, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                        Text("${groupItems.size} músicas", color = TextSecondary, fontSize = 12.sp)
                    }
                }
            }
        }
    }
}
