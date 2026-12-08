package com.kai.assistant.ui.voice

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kai.assistant.voice.turn.TurnState
import kotlin.math.sin

/**
 * Reactive Orb HUD driven by voice turn state + optional mic RMS level (0..1).
 */
@Composable
fun ReactiveOrb(
    turnState: TurnState,
    level: Float = 0f,
    liveEye: Boolean = false,
    size: Dp = 220.dp,
    modifier: Modifier = Modifier,
) {
    val transition = rememberInfiniteTransition(label = "reactive-orb")
    val pulse by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = orbPeriodMs(turnState), easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "pulse",
    )
    val breathe by transition.animateFloat(
        initialValue = 0.92f,
        targetValue = 1.08f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1600, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "breathe",
    )
    val levelScale by animateFloatAsState(
        targetValue = 1f + level.coerceIn(0f, 1f) * 0.35f,
        animationSpec = tween(90),
        label = "level",
    )

    val primary = when (turnState) {
        TurnState.LISTENING -> MaterialTheme.colorScheme.tertiary
        TurnState.THINKING -> MaterialTheme.colorScheme.secondary
        TurnState.SPEAKING -> MaterialTheme.colorScheme.primary
        TurnState.INTERRUPTING -> MaterialTheme.colorScheme.error
        TurnState.IDLE -> MaterialTheme.colorScheme.primary
    }
    val secondary = MaterialTheme.colorScheme.secondary
    val ringCount = when (turnState) {
        TurnState.SPEAKING, TurnState.LISTENING -> 4
        TurnState.INTERRUPTING -> 5
        else -> 3
    }

    Canvas(modifier = modifier.size(size)) {
        val center = Offset(this.size.width / 2f, this.size.height / 2f)
        val base = this.size.minDimension * 0.28f * breathe * levelScale

        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(primary.copy(alpha = 0.38f), Color.Transparent),
                center = center,
                radius = base * 2.6f,
            ),
            radius = base * 2.6f,
            center = center,
        )

        for (i in 0 until ringCount) {
            val t = ((pulse + i / ringCount.toFloat()) % 1f)
            val radius = base + t * base * 1.7f
            val alpha = (1f - t) * if (turnState == TurnState.IDLE) 0.28f else 0.55f
            drawCircle(
                color = secondary.copy(alpha = alpha),
                radius = radius,
                center = center,
                style = Stroke(width = (2.5f + if (liveEye) 1.5f else 0f).dp.toPx()),
            )
        }

        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(Color.White.copy(alpha = 0.95f), primary, secondary),
                center = center + Offset(0f, -base * 0.12f),
                radius = base,
            ),
            radius = base,
            center = center,
        )

        // Live Eye pupil accent
        if (liveEye) {
            val pupil = base * 0.22f
            val wobble = sin(pulse * Math.PI * 2).toFloat() * 3.dp.toPx()
            drawCircle(
                color = Color.White.copy(alpha = 0.9f),
                radius = pupil,
                center = center + Offset(wobble, -pupil * 0.2f),
            )
            drawCircle(
                color = primary.copy(alpha = 0.95f),
                radius = pupil * 0.45f,
                center = center + Offset(wobble * 0.6f, -pupil * 0.15f),
            )
        }
    }
}

private fun orbPeriodMs(state: TurnState): Int = when (state) {
    TurnState.LISTENING -> 1400
    TurnState.THINKING -> 900
    TurnState.SPEAKING -> 1100
    TurnState.INTERRUPTING -> 600
    TurnState.IDLE -> 2400
}

fun TurnState.toOrbLevel(rms: Double, maxRms: Double = 8_000.0): Float =
    (rms / maxRms).toFloat().coerceIn(0f, 1f)
