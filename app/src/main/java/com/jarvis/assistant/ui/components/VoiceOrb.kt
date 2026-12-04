package com.jarvis.assistant.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import com.jarvis.assistant.agent.AssistantPhase
import com.jarvis.assistant.ui.theme.Palette
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * The central voice visual: a thin ring whose edge becomes a live waveform.
 *  idle – slow breathing, dim · listening – ring follows mic level · thinking – a travelling arc ·
 *  executing – stepped ticks · awaiting confirmation – steady warm pulse · speaking – layered ripples.
 */
@Composable
fun VoiceOrb(phase: AssistantPhase, micLevel: Float, modifier: Modifier = Modifier) {
    val t = rememberInfiniteTransition(label = "orb")
    val time by t.animateFloat(0f, (2 * PI).toFloat(), infiniteRepeatable(tween(6000, easing = LinearEasing)), label = "time")
    val spin by t.animateFloat(0f, 360f, infiniteRepeatable(tween(1600, easing = LinearEasing)), label = "spin")
    val breathe by t.animateFloat(0f, 1f, infiniteRepeatable(tween(2600), androidx.compose.animation.core.RepeatMode.Reverse), label = "breathe")

    val energy by animateFloatAsState(
        when (phase) {
            is AssistantPhase.Listening -> 0.25f + micLevel * 0.75f
            is AssistantPhase.Speaking -> 0.55f
            AssistantPhase.Thinking, is AssistantPhase.Executing -> 0.2f
            is AssistantPhase.AwaitingConfirmation -> 0.3f
            else -> 0.06f
        }, spring(stiffness = 220f), label = "energy",
    )
    val tint by animateColorAsState(
        when (phase) {
            is AssistantPhase.Error -> Palette.Clay
            is AssistantPhase.Listening -> Palette.Text
            is AssistantPhase.Executing -> Palette.Steel
            AssistantPhase.Idle, AssistantPhase.WakeWordListening -> Palette.BrassDim
            else -> Palette.Brass
        }, tween(500), label = "tint",
    )

    Canvas(modifier) {
        val c = center
        val r = size.minDimension * 0.32f

        // Soft light behind the ring.
        drawCircle(
            Brush.radialGradient(listOf(tint.copy(alpha = 0.10f + energy * 0.12f), Color.Transparent), c, r * 1.9f),
            radius = r * 1.9f, center = c,
        )

        when (phase) {
            AssistantPhase.Thinking -> rotate(spin, c) {
                drawCircle(Palette.Line, r, c, style = Stroke(1.2f))
                drawArc(tint, -90f, 70f, false, Offset(c.x - r, c.y - r), androidx.compose.ui.geometry.Size(r * 2, r * 2), style = Stroke(3f, cap = StrokeCap.Round))
            }
            is AssistantPhase.Executing -> {
                drawCircle(Palette.Line, r, c, style = Stroke(1.2f))
                val ticks = 48
                val lit = ((spin / 360f) * ticks).toInt()
                for (i in 0 until ticks) {
                    val a = (i / ticks.toFloat()) * 2 * PI - PI / 2
                    val on = (i - lit + ticks) % ticks < 10
                    val inner = r - 8f; val outer = r + if (on) 10f else 4f
                    drawLine(if (on) tint else Palette.Faint, Offset(c.x + cos(a).toFloat() * inner, c.y + sin(a).toFloat() * inner),
                        Offset(c.x + cos(a).toFloat() * outer, c.y + sin(a).toFloat() * outer), strokeWidth = 2.2f, cap = StrokeCap.Round)
                }
            }
            else -> {
                val layers = if (phase is AssistantPhase.Speaking) 3 else 1
                for (layer in 0 until layers) {
                    val path = Path()
                    val pts = 160
                    val amp = r * 0.16f * energy * (1f - layer * 0.28f)
                    val pulse = if (phase is AssistantPhase.AwaitingConfirmation || phase is AssistantPhase.Idle || phase is AssistantPhase.WakeWordListening) breathe * r * 0.03f else 0f
                    for (i in 0..pts) {
                        val a = i / pts.toFloat() * 2 * PI
                        val wave = sin(a * 3 + time * (1 + layer)) * 0.5 + sin(a * 5 - time * 2) * 0.3 + sin(a * 9 + time * 3 + layer) * 0.2
                        val rr = r + pulse + (wave * amp).toFloat() + layer * 6f
                        val x = c.x + cos(a).toFloat() * rr; val y = c.y + sin(a).toFloat() * rr
                        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                    }
                    path.close()
                    drawPath(path, tint.copy(alpha = 1f - layer * 0.35f), style = Stroke(width = if (layer == 0) 2.6f else 1.4f))
                }
            }
        }
        // Core dot.
        drawCircle(tint.copy(alpha = 0.85f), radius = 3.5f + energy * 4f, center = c)
    }
}
