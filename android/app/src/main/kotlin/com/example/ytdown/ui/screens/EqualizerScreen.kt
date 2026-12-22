package com.example.ytdown.ui.screens

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ytdown.ui.theme.YTDownPurple
import com.example.ytdown.core.audio.EqualizerViewModel
import com.example.ytdown.core.audio.EqualizerPreset

private val frequencies = listOf("31", "62", "125", "250", "500", "1K", "2K", "4K", "8K", "16K")

private const val MIN_GAIN = -15f
private const val MAX_GAIN = 15f

private val presets = listOf(
    PresetData("flat", "Flat", FloatArray(10) { 0f }),
    PresetData("rock", "Rock", floatArrayOf(4f, 3f, 0f, -1f, -2f, 0f, 2f, 3f, 4f, 3f)),
    PresetData("pop", "Pop", floatArrayOf(-2f, -1f, 0f, 2f, 4f, 4f, 2f, 0f, -1f, -2f)),
    PresetData("jazz", "Jazz", floatArrayOf(3f, 2f, 0f, 2f, -2f, -2f, 0f, 2f, 3f, 4f)),
    PresetData("classical", "Classical", floatArrayOf(4f, 3f, 2f, 0f, -1f, -1f, 0f, 2f, 3f, 4f)),
    PresetData("bass_boost", "Bass Boost", floatArrayOf(8f, 6f, 4f, 2f, 0f, 0f, 0f, 0f, 0f, 0f)),
    PresetData("treble_boost", "Treble Boost", floatArrayOf(0f, 0f, 0f, 0f, 0f, 2f, 4f, 6f, 8f, 10f))
)

private data class PresetData(val id: String, val name: String, val gains: FloatArray)

/** Verde para reforco, vermelho/laranja para corte, roxo no plano. */
private fun corDoGanho(gain: Float): Color = when {
    gain > 6f -> Color(0xFF4CAF50)
    gain > 0f -> Color(0xFF8BC34A)
    gain < -6f -> Color(0xFFE53935)
    gain < 0f -> Color(0xFFFF7043)
    else -> YTDownPurple
}

@Composable
fun EqualizerScreen(viewModel: EqualizerViewModel, onBack: () -> Unit = {}) {
    val uiState by viewModel.uiState.collectAsState()

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(colors = listOf(Color(0xFF1A1A2E), Color(0xFF16213E), Color(0xFF0F3460))))
    ) {
        Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 8.dp, bottom = 24.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.Start,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBack) {
                    Icon(imageVector = Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Voltar", tint = Color.White)
                }
                Column(modifier = Modifier.padding(start = 8.dp)) {
                    Text(
                        text = "Equalizador",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(80.dp)
                    .padding(horizontal = 20.dp)
                    .background(color = Color.Black.copy(alpha = 0.2f), shape = RoundedCornerShape(16.dp))
            ) {
                RealtimeSpectrum(data = uiState.spectrumData, modifier = Modifier.fillMaxSize().padding(12.dp))
            }

            Spacer(modifier = Modifier.height(16.dp))

            LazyRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                contentPadding = PaddingValues(horizontal = 20.dp)
            ) {
                itemsIndexed(frequencies) { index, freq ->
                    ModernVerticalSlider(label = freq, gain = uiState.bandGains[index], onGainChange = { viewModel.setBandGain(index, it) })
                }
            }

            Spacer(modifier = Modifier.height(32.dp))
            ModernPreampCard(preamp = uiState.preamp, onPreampChange = { viewModel.updatePreamp(it) })
            ModernPresetsSection(
                currentPresetId = uiState.currentPresetId,
                onPresetSelected = { presetId, gains -> viewModel.applyPreset(EqualizerPreset(presetId, "", gains)) }
            )
            Spacer(modifier = Modifier.height(100.dp))
        }
    }
}

@Composable
private fun ModernVerticalSlider(label: String, gain: Float, onGainChange: (Float) -> Unit) {
    val animatedGain by animateFloatAsState(
        targetValue = gain,
        animationSpec = spring(stiffness = Spring.StiffnessLow),
        label = "gain"
    )
    val gainColor = corDoGanho(gain)

    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.width(70.dp)) {
        Surface(color = gainColor.copy(alpha = 0.2f), shape = RoundedCornerShape(8.dp), modifier = Modifier.padding(bottom = 8.dp)) {
            Text(
                text = "${animatedGain.toInt()}dB",
                color = gainColor,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
            )
        }

        // Trilha, thumb e arraste no MESMO espaco de pixels (0..size.height), sem Slider rotacionado
        // nem numero magico para o padding do thumb do Material3: 15dB e o topo, -15dB a base.
        Box(
            modifier = Modifier
                .height(320.dp)
                .width(50.dp)
                .pointerInput(Unit) {
                    fun updateFromY(y: Float) {
                        val fraction = (1f - y / size.height).coerceIn(0f, 1f)
                        onGainChange((MIN_GAIN + fraction * (MAX_GAIN - MIN_GAIN)).coerceIn(MIN_GAIN, MAX_GAIN))
                    }
                    awaitEachGesture {
                        // awaitFirstDown + drag (sem touch slop): o fader responde ja no toque inicial.
                        val down = awaitFirstDown(requireUnconsumed = false)
                        updateFromY(down.position.y)
                        drag(down.id) { change ->
                            updateFromY(change.position.y)
                            change.consume()
                        }
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val trackWidth = 12f
                // Sulco do fader.
                drawRoundRect(
                    color = Color.Black.copy(alpha = 0.4f),
                    topLeft = Offset((size.width - trackWidth) / 2, 0f),
                    size = Size(trackWidth, size.height),
                    cornerRadius = CornerRadius(6f, 6f)
                )
                // Linha central de referencia.
                drawLine(
                    color = Color.White.copy(alpha = 0.1f),
                    start = Offset(0f, size.height / 2),
                    end = Offset(size.width, size.height / 2),
                    strokeWidth = 2f
                )
                // Marcas de escala.
                for (i in 0..10) {
                    val y = (size.height / 10) * i
                    val lineWidth = if (i == 5) 20f else 10f
                    drawLine(
                        color = Color.White.copy(alpha = if (i == 5) 0.5f else 0.2f),
                        start = Offset((size.width - lineWidth) / 2, y),
                        end = Offset((size.width + lineWidth) / 2, y),
                        strokeWidth = 2f
                    )
                }
                // Thumb: mesmo gain e mesmo size.height, entao sempre alcanca as duas pontas.
                val fraction = ((animatedGain - MIN_GAIN) / (MAX_GAIN - MIN_GAIN)).coerceIn(0f, 1f)
                val thumbY = (size.height * (1f - fraction)).coerceIn(0f, size.height)
                val thumbHalfWidth = 22f
                val thumbHeight = 8f
                drawRoundRect(
                    color = gainColor,
                    topLeft = Offset(size.width / 2 - thumbHalfWidth, thumbY - thumbHeight / 2),
                    size = Size(thumbHalfWidth * 2, thumbHeight),
                    cornerRadius = CornerRadius(4f, 4f)
                )
            }
        }

        Spacer(modifier = Modifier.height(12.dp))
        Text(text = label, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun ModernPreampCard(preamp: Float, onPreampChange: (Float) -> Unit) {
    val preampColor = corDoGanho(preamp)
    Card(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = Color.White.copy(alpha = 0.05f))
    ) {
        Column(modifier = Modifier.padding(20.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(text = "Preamp", style = MaterialTheme.typography.titleMedium, color = Color.White)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(text = "Ganho global", style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.5f))
                }
                Text(text = "${preamp.toInt()} dB", color = preampColor, fontWeight = FontWeight.Bold, fontSize = 18.sp)
            }

            Spacer(modifier = Modifier.height(16.dp))
            Slider(
                value = preamp,
                onValueChange = onPreampChange,
                valueRange = -15f..15f,
                colors = SliderDefaults.colors(
                    thumbColor = preampColor,
                    activeTrackColor = preampColor,
                    inactiveTrackColor = Color.White.copy(alpha = 0.2f)
                )
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                listOf("-15", "0", "+15").forEach { Text(it, color = Color.White.copy(alpha = 0.4f), fontSize = 10.sp) }
            }
        }
    }
}

@Composable
private fun ModernPresetsSection(currentPresetId: String, onPresetSelected: (String, FloatArray) -> Unit) {
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp)) {
        Text(text = "Presets", style = MaterialTheme.typography.titleMedium, color = Color.White, fontWeight = FontWeight.SemiBold)
        Spacer(modifier = Modifier.height(12.dp))
        // LazyRow: os presets rolam em vez de quebrar o layout.
        LazyRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(bottom = 8.dp)
        ) {
            items(presets) { preset ->
                PresetChip(
                    name = preset.name,
                    isSelected = currentPresetId == preset.id,
                    onClick = {
                        android.util.Log.d("EQ", "Preset clicado: ${preset.id}")
                        onPresetSelected(preset.id, preset.gains)
                    }
                )
            }
        }
    }
}

@Composable
private fun PresetChip(name: String, isSelected: Boolean = false, onClick: () -> Unit) {
    Surface(
        modifier = Modifier.padding(end = 4.dp).clickable(onClick = onClick),
        shape = RoundedCornerShape(20.dp),
        color = if (isSelected) YTDownPurple else Color.White.copy(alpha = 0.1f)
    ) {
        Text(
            text = name,
            color = if (isSelected) Color.White else Color.White.copy(alpha = 0.8f),
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
        )
    }
}

@Composable
private fun RealtimeSpectrum(data: FloatArray, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val barCount = data.size.coerceAtLeast(10)
        val totalGap = 4f
        val barWidth = (size.width - (barCount - 1) * totalGap) / barCount
        val maxHeight = size.height
        val gradient = Brush.verticalGradient(colors = listOf(YTDownPurple, Color(0xFF00D9FF), Color(0xFF4CAF50)))

        data.forEachIndexed { i, value ->
            val x = i * (barWidth + totalGap)
            val barHeight = (value * maxHeight).coerceIn(4f, maxHeight)
            drawRoundRect(
                brush = gradient,
                topLeft = Offset(x, maxHeight - barHeight),
                size = Size(barWidth, barHeight),
                cornerRadius = CornerRadius(barWidth / 2, barWidth / 2)
            )
            // Brilho no topo da barra.
            drawRoundRect(
                color = Color.White.copy(alpha = 0.3f),
                topLeft = Offset(x + 1, maxHeight - barHeight + 4),
                size = Size(barWidth - 2, 8f),
                cornerRadius = CornerRadius(4f, 4f)
            )
        }
    }
}
