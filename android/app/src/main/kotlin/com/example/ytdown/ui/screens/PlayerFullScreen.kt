package com.example.ytdown.ui.screens

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import coil.compose.AsyncImage
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ytdown.ui.PlaybackViewModel
import com.example.ytdown.ui.components.SpectrumVisualizer
import com.example.ytdown.ui.theme.YTDownPurple
import com.example.ytdown.core.artwork.ArtworkMode

@Composable
fun PlayerFullScreen(
    viewModel: PlaybackViewModel,
    onClose: () -> Unit,
    onNavigateToEqualizer: () -> Unit = {}
) {
    val uiState by viewModel.playbackUiState.collectAsStateWithLifecycle()
    val track = uiState.currentTrack
    val position = uiState.currentPositionMs
    val duration = uiState.durationMs

    // Atualiza os caminhos no ArtworkRotationController quando a faixa muda OU quando
    // eles chegam depois (ex: hydrateArtworkIfMissing).
    LaunchedEffect(track?.id, track?.albumArtPath, track?.artistArtPath) {
        viewModel.updateArtworkPaths(track?.albumArtPath, track?.artistArtPath)
    }

    var sliderPosition by remember(position) { mutableStateOf(position.toFloat()) }
    var isDragging by remember { mutableStateOf(false) }

    if (track == null) {
        Box(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background), contentAlignment = Alignment.Center) {
            Text("Nenhuma música carregada", color = Color.White)
        }
        return
    }

    // O controller so alterna para ARTIST se a foto do artista (Fanart.tv) existe.
    val currentArtwork = if (uiState.artworkMode == ArtworkMode.ARTIST && !track.artistArtPath.isNullOrBlank()) {
        track.artistArtPath
    } else {
        track.albumArtPath
    }

    Box(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Column(
            modifier = Modifier.fillMaxSize().navigationBarsPadding().padding(horizontal = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                IconButton(onClick = onClose) {
                    Icon(Icons.Default.ExpandMore, "Minimizar", tint = Color.White, modifier = Modifier.size(32.dp))
                }
                Text(
                    "TOCANDO AGORA",
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White,
                    letterSpacing = 2.sp,
                    fontWeight = FontWeight.Bold
                )
                IconButton(onClick = onNavigateToEqualizer) {
                    Icon(Icons.Default.Equalizer, "Equalizador", tint = Color.White)
                }
            }

            // weight(1f): a capa preenche o espaco que sobra sem empurrar os controles.
            Box(
                modifier = Modifier.weight(1f).fillMaxWidth().padding(vertical = 12.dp),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxHeight()
                        .aspectRatio(1f)
                        .clip(RoundedCornerShape(28.dp))
                        .background(Color.DarkGray)
                ) {
                    Crossfade(targetState = currentArtwork, label = "ArtworkTransition") { image ->
                        if (!image.isNullOrEmpty()) {
                            AsyncImage(
                                model = image,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Icon(
                                    Icons.Default.MusicNote,
                                    contentDescription = null,
                                    tint = Color.White.copy(alpha = 0.2f),
                                    modifier = Modifier.fillMaxSize(0.4f)
                                )
                            }
                        }
                    }
                }
            }

            Box(modifier = Modifier.fillMaxWidth().height(60.dp).padding(top = 8.dp), contentAlignment = Alignment.Center) {
                SpectrumVisualizer(
                    spectrumData = uiState.spectrumData,
                    isPlaying = uiState.isPlaying,
                    modifier = Modifier.fillMaxWidth().height(50.dp).alpha(0.8f),
                    barColor = YTDownPurple
                )
            }

            Column(modifier = Modifier.fillMaxWidth().padding(top = 12.dp), horizontalAlignment = Alignment.Start) {
                // Uma linha so: economiza espaco vertical em telas pequenas.
                Text(
                    text = track.title,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )
                Text(
                    text = track.artist ?: "Desconhecido",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp)
                )
            }

            Column(modifier = Modifier.fillMaxWidth().padding(top = 12.dp)) {
                Slider(
                    value = if (isDragging) sliderPosition else position.toFloat(),
                    onValueChange = {
                        isDragging = true
                        sliderPosition = it
                    },
                    onValueChangeFinished = {
                        isDragging = false
                        viewModel.seekTo(sliderPosition.toLong())
                    },
                    valueRange = 0f..duration.toFloat().coerceAtLeast(1f),
                    modifier = Modifier.fillMaxWidth(),
                    colors = SliderDefaults.colors(
                        thumbColor = Color.White,
                        activeTrackColor = YTDownPurple,
                        inactiveTrackColor = Color.White.copy(alpha = 0.2f)
                    )
                )
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(formatTime(if (isDragging) sliderPosition.toLong() else position), color = Color.Gray, fontSize = 12.sp)
                    Text(formatTime(duration), color = Color.Gray, fontSize = 12.sp)
                }
            }

            Column(
                modifier = Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 24.dp).zIndex(10f),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    BotaoDoPlayer(Icons.Default.SkipPrevious, "Anterior") { viewModel.playPrevious() }
                    BotaoDoPlayer(Icons.Default.FastRewind, "Retroceder 10s") { viewModel.rewind() }
                    FloatingActionButton(
                        onClick = { viewModel.togglePlayPause() },
                        modifier = Modifier.size(72.dp),
                        containerColor = MaterialTheme.colorScheme.primary
                    ) {
                        Icon(
                            imageVector = if (uiState.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = "Play/Pause",
                            tint = Color.White,
                            modifier = Modifier.size(36.dp)
                        )
                    }
                    BotaoDoPlayer(Icons.Default.FastForward, "Avançar 10s") { viewModel.forward() }
                    BotaoDoPlayer(Icons.Default.SkipNext, "Próxima") { viewModel.playNext() }
                }

                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val apagado = Color.White.copy(alpha = 0.5f)
                    BotaoDoPlayer(
                        Icons.Default.Shuffle, "Embaralhar",
                        tint = if (uiState.isShuffleEnabled) YTDownPurple else apagado, tamanho = 28.dp
                    ) { viewModel.toggleShuffle() }
                    // Repeat em 3 estados: OFF (0) -> ALL (1) -> ONE (2) -> OFF.
                    val repeatMode = uiState.repeatMode
                    BotaoDoPlayer(
                        if (repeatMode == 2) Icons.Default.RepeatOne else Icons.Default.Repeat,
                        when (repeatMode) {
                            2 -> "Repetir uma música"
                            1 -> "Repetir todas"
                            else -> "Repetir desligado"
                        },
                        tint = if (repeatMode == 0) apagado else YTDownPurple, tamanho = 28.dp
                    ) { viewModel.toggleRepeat() }
                }
            }
        }
    }
}

@Composable
private fun BotaoDoPlayer(
    icone: ImageVector,
    descricao: String,
    tint: Color = Color.White,
    tamanho: Dp = 34.dp,
    onClick: () -> Unit,
) {
    IconButton(onClick = onClick) {
        Icon(imageVector = icone, contentDescription = descricao, tint = tint, modifier = Modifier.size(tamanho))
    }
}

private fun formatTime(ms: Long): String {
    val totalSeconds = ms / 1000
    return "%02d:%02d".format(totalSeconds / 60, totalSeconds % 60)
}
