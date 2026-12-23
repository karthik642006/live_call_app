package com.example.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp

/**
 * Ambient obsidian backdrop with soft radial cyan/indigo depth and subtle spatial rings.
 */
@Composable
fun HoloBackground(
    modifier: Modifier = Modifier,
    showRings: Boolean = true,
    content: @Composable BoxScope.() -> Unit
) {
    val bgDeep = MaterialTheme.colorScheme.background
    val cyan = MaterialTheme.colorScheme.primary
    val indigo = MaterialTheme.colorScheme.secondary

    val infiniteTransition = rememberInfiniteTransition(label = "holo_bg_pulse")
    val pulse by infiniteTransition.animateFloat(
        initialValue = 0.94f,
        targetValue = 1.06f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 5200, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "ring_scale"
    )

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(bgDeep)
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val center = Offset(size.width * 0.5f, size.height * 0.30f)
            val maxDim = size.maxDimension

            drawRect(
                brush = Brush.radialGradient(
                    colors = listOf(
                        cyan.copy(alpha = 0.14f),
                        indigo.copy(alpha = 0.06f),
                        bgDeep
                    ),
                    center = center,
                    radius = maxDim * 0.65f
                )
            )

            if (showRings) {
                val baseRadius = size.minDimension * 0.34f
                listOf(1.0f, 1.45f, 1.95f).forEachIndexed { idx, factor ->
                    drawCircle(
                        color = cyan.copy(alpha = (0.09f - idx * 0.024f).coerceAtLeast(0.02f)),
                        radius = baseRadius * factor * pulse,
                        center = center,
                        style = Stroke(width = 1.dp.toPx())
                    )
                }
            }
        }
        content()
    }
}
