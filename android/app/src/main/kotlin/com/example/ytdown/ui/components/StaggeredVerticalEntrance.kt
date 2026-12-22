package com.example.ytdown.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember

/** Entrada escalonada: cada item sobe 100 px e aparece 50 ms depois do anterior (máx. 300 ms). */
@Composable
fun StaggeredVerticalEntrance(index: Int, content: @Composable () -> Unit) {
    val state = remember { MutableTransitionState(false).apply { targetState = true } }
    val delay = (index * 50).coerceAtMost(300)
    AnimatedVisibility(
        visibleState = state,
        enter = slideInVertically(tween(500, delay), initialOffsetY = { 100 }) + fadeIn(tween(500, delay)),
    ) {
        content()
    }
}
