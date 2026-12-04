package com.jarvis.assistant.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jarvis.assistant.agent.AssistantPhase
import com.jarvis.assistant.ui.HomeViewModel
import com.jarvis.assistant.ui.components.StatusDot
import com.jarvis.assistant.ui.components.VoiceOrb
import com.jarvis.assistant.ui.theme.Palette

@Composable
fun HomeScreen(vm: HomeViewModel, onPermissions: () -> Unit, onSettings: () -> Unit) {
    val phase by vm.phase.collectAsStateWithLifecycle()
    val level by vm.level.collectAsStateWithLifecycle()
    val reply by vm.lastReply.collectAsStateWithLifecycle()
    val heard by vm.lastHeard.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()

    Column(Modifier.fillMaxSize().background(Palette.Background)) {
        Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 8.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("J A R V I S", style = MaterialTheme.typography.labelSmall, color = Palette.Muted, modifier = Modifier.weight(1f))
            IconButton(onClick = onPermissions) { Icon(Icons.Outlined.Shield, "Permissions", tint = Palette.Muted) }
            IconButton(onClick = onSettings) { Icon(Icons.Outlined.Settings, "Settings", tint = Palette.Muted) }
        }

        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            VoiceOrb(
                phase, level,
                Modifier.fillMaxWidth(0.9f).aspectRatio(1f)
                    .clickable(remember { MutableInteractionSource() }, indication = null) { vm.talk() },
            )
        }

        Column(Modifier.fillMaxWidth().padding(horizontal = 32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatusDot(phaseColor(phase))
                AnimatedContent(phase.label.uppercase(), transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "phase") {
                    Text(it, style = MaterialTheme.typography.labelSmall, color = Palette.Muted)
                }
            }
            Spacer(Modifier.height(16.dp))
            val main = when (phase) {
                is AssistantPhase.Listening -> (phase as AssistantPhase.Listening).partial.ifBlank { "…" }
                is AssistantPhase.AwaitingConfirmation -> (phase as AssistantPhase.AwaitingConfirmation).prompt
                is AssistantPhase.Error -> (phase as AssistantPhase.Error).message
                else -> reply.ifBlank { if (heard.isBlank()) greeting(settings.userName, settings.wakeWordEnabled) else "" }
            }
            Text(
                main, style = MaterialTheme.typography.headlineSmall, color = Palette.Text, textAlign = TextAlign.Center,
                maxLines = 5, overflow = TextOverflow.Ellipsis, modifier = Modifier.heightIn(min = 64.dp),
            )
            if (heard.isNotBlank() && phase !is AssistantPhase.Listening) {
                Spacer(Modifier.height(8.dp))
                Text("“$heard”", style = MaterialTheme.typography.bodyMedium, color = Palette.Faint, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }

        AnimatedVisibility(phase is AssistantPhase.AwaitingConfirmation) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = { vm.confirm(false) }, modifier = Modifier.weight(1f).height(52.dp), shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, Palette.Line)) { Text("Cancel", color = Palette.Text) }
                Button(onClick = { vm.confirm(true) }, modifier = Modifier.weight(1f).height(52.dp), shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Palette.Brass, contentColor = Palette.Background)) { Text("Confirm") }
            }
        }

        Box(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 28.dp), contentAlignment = Alignment.Center) {
            val active = phase is AssistantPhase.Listening || phase is AssistantPhase.Speaking || phase == AssistantPhase.Thinking
            Box(
                Modifier.size(68.dp).border(1.dp, if (active) Palette.Brass else Palette.Line, CircleShape)
                    .background(if (phase is AssistantPhase.Listening) Palette.SurfaceHigh else Palette.Surface, CircleShape)
                    .clickable { if (phase is AssistantPhase.Speaking) vm.stop() else vm.talk() },
                contentAlignment = Alignment.Center,
            ) {
                Icon(if (phase is AssistantPhase.Speaking) Icons.Outlined.Stop else Icons.Outlined.Mic,
                    if (phase is AssistantPhase.Speaking) "Stop speaking" else "Talk to JARVIS", tint = if (active) Palette.Brass else Palette.Text)
            }
        }
        vm.missingKeyWarning?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = Palette.Clay,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp), textAlign = TextAlign.Center)
        }
        Text(
            vm.providerName + if (settings.wakeWordEnabled) "  ·  Hey Jarvis on" else "  ·  Tap to talk",
            style = MaterialTheme.typography.labelSmall, color = Palette.Faint,
            modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp), textAlign = TextAlign.Center,
        )
    }
}

private fun greeting(name: String, wake: Boolean): String {
    val h = java.time.LocalTime.now().hour
    val part = when (h) { in 5..11 -> "Good morning"; in 12..16 -> "Good afternoon"; else -> "Good evening" }
    val who = if (name.isBlank()) "" else ", $name"
    return "$part$who. " + if (wake) "Say \"Hey Jarvis\" or tap below." else "Tap to talk."
}

fun phaseColor(p: AssistantPhase) = when (p) {
    is AssistantPhase.Listening -> Palette.Text
    is AssistantPhase.Error -> Palette.Clay
    is AssistantPhase.Executing -> Palette.Steel
    is AssistantPhase.AwaitingConfirmation, AssistantPhase.Thinking, is AssistantPhase.Speaking -> Palette.Brass
    else -> Palette.Faint
}
