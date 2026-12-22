package com.example.ytdown.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

@Composable
fun SpectrumVisualizer(
    spectrumData: FloatArray,
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
    barColor: Color = Color.White,
) {
    Canvas(modifier = modifier.fillMaxWidth().height(100.dp)) {
        val barCount = spectrumData.size.coerceAtMost(64)
        val barWidth = size.width / barCount
        for (i in 0 until barCount) {
            val barHeight = (if (isPlaying) spectrumData[i] else 0f).coerceIn(2f, size.height)
            drawRect(barColor, Offset(i * barWidth, size.height - barHeight), Size(barWidth - 2f, barHeight))
        }
    }
}
