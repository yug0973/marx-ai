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
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.material.icons.outlined.Phone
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
import com.jarvis.assistant.ui.components.StatusPill
import com.jarvis.assistant.ui.components.SuggestionChip
import com.jarvis.assistant.ui.components.SurfaceCard
import com.jarvis.assistant.ui.components.VoiceOrb
import com.jarvis.assistant.ui.theme.Palette

private val suggestions = listOf("What did I miss?", "Read my messages", "What's on today?", "Set a reminder", "Battery and storage")

@Composable
fun HomeScreen(vm: HomeViewModel, onPermissions: () -> Unit, onSettings: () -> Unit) {
    val phase by vm.phase.collectAsStateWithLifecycle()
    val level by vm.level.collectAsStateWithLifecycle()
    val reply by vm.lastReply.collectAsStateWithLifecycle()
    val heard by vm.lastHeard.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val message by vm.latestMessage.collectAsStateWithLifecycle()
    val idle = phase == AssistantPhase.Idle || phase is AssistantPhase.WakeWordListening

    Column(Modifier.fillMaxSize().background(Palette.Background)) {
        // Header: wordmark, status, shortcuts.
        Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 8.dp, top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Marx", style = MaterialTheme.typography.titleLarge, color = Palette.Brass)
                Spacer(Modifier.height(6.dp))
                StatusPill(
                    if (settings.wakeWordEnabled) "Listening for \"Hey Marx\"" else "Tap to talk",
                    if (settings.wakeWordEnabled) Palette.Sage else Palette.Faint,
                )
            }
            IconButton(onClick = onPermissions) { Icon(Icons.Outlined.Shield, "Permissions", tint = Palette.Muted) }
            IconButton(onClick = onSettings) { Icon(Icons.Outlined.Settings, "Settings", tint = Palette.Muted) }
        }

        // The latest message Marx took from a caller.
        message?.let { m ->
            SurfaceCard(Modifier.padding(horizontal = 20.dp, vertical = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Outlined.Phone, null, tint = Palette.Brass, modifier = Modifier.size(16.dp))
                    Text("Message from ${m.name ?: m.number}", style = MaterialTheme.typography.titleSmall, color = Palette.Text, modifier = Modifier.weight(1f))
                    Text(java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(m.timestamp), style = MaterialTheme.typography.labelMedium, color = Palette.Faint)
                }
                Spacer(Modifier.height(6.dp))
                Text(m.note, style = MaterialTheme.typography.bodyMedium, color = Palette.Muted, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
        }

        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            VoiceOrb(
                phase, level,
                Modifier.fillMaxWidth(0.78f).aspectRatio(1f)
                    .clickable(remember { MutableInteractionSource() }, indication = null) { vm.talk() },
            )
        }

        Column(Modifier.fillMaxWidth().padding(horizontal = 28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            // The header pill already says Marx is listening, so the phase line only shows while busy.
            AnimatedVisibility(!idle) {
                Row(Modifier.padding(bottom = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StatusDot(phaseColor(phase))
                    AnimatedContent(phase.label, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "phase") {
                        Text(it, style = MaterialTheme.typography.labelMedium, color = Palette.Muted)
                    }
                }
            }
            val main = when (phase) {
                is AssistantPhase.Listening -> (phase as AssistantPhase.Listening).partial.ifBlank { "Listening…" }
                is AssistantPhase.AwaitingConfirmation -> (phase as AssistantPhase.AwaitingConfirmation).prompt
                is AssistantPhase.Error -> (phase as AssistantPhase.Error).message
                else -> reply.ifBlank { if (heard.isBlank()) greeting(settings.userName, settings.wakeWordEnabled) else "" }
            }
            val greetingOnly = idle && reply.isBlank() && heard.isBlank()
            Text(
                main, style = if (greetingOnly) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineSmall, color = Palette.Text, textAlign = TextAlign.Center,
                maxLines = 5, overflow = TextOverflow.Ellipsis, modifier = Modifier.heightIn(min = 60.dp),
            )
            if (heard.isNotBlank() && phase !is AssistantPhase.Listening) {
                Spacer(Modifier.height(6.dp))
                Text("You: “$heard”", style = MaterialTheme.typography.bodyMedium, color = Palette.Faint, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }

        AnimatedVisibility(phase is AssistantPhase.AwaitingConfirmation) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 28.dp, vertical = 18.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = { vm.confirm(false) }, modifier = Modifier.weight(1f).height(54.dp), shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.dp, Palette.Line)) { Text("Cancel", color = Palette.Text) }
                Button(onClick = { vm.confirm(true) }, modifier = Modifier.weight(1f).height(54.dp), shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Palette.Brass, contentColor = Palette.Background)) { Text("Confirm") }
            }
        }

        // One-tap requests while Marx is idle.
        AnimatedVisibility(idle) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) { suggestions.forEach { s -> SuggestionChip(s) { vm.ask(s) } } }
        }

        // Talk button: filled when ready, ringed while busy.
        Box(Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 18.dp), contentAlignment = Alignment.Center) {
            val active = phase is AssistantPhase.Listening || phase is AssistantPhase.Speaking || phase == AssistantPhase.Thinking
            Box(
                Modifier.size(76.dp)
                    .then(if (active) Modifier.border(2.dp, Palette.Brass, CircleShape) else Modifier)
                    .background(if (active) Palette.SurfaceHigh else Palette.Brass, CircleShape)
                    .clickable { if (phase is AssistantPhase.Speaking) vm.stop() else vm.talk() },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    if (phase is AssistantPhase.Speaking) Icons.Outlined.Stop else Icons.Outlined.Mic,
                    if (phase is AssistantPhase.Speaking) "Stop speaking" else "Talk to Marx",
                    tint = if (active) Palette.Brass else Palette.Background, modifier = Modifier.size(30.dp),
                )
            }
        }
        vm.missingKeyWarning?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = Palette.Clay,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp), textAlign = TextAlign.Center)
        }
        Text(
            "AI: " + vm.providerName,
            style = MaterialTheme.typography.labelMedium, color = Palette.Faint,
            modifier = Modifier.fillMaxWidth().padding(bottom = 14.dp), textAlign = TextAlign.Center,
        )
    }
}

private fun greeting(name: String, wake: Boolean): String {
    val h = java.time.LocalTime.now().hour
    val part = when (h) { in 5..11 -> "Good morning"; in 12..16 -> "Good afternoon"; else -> "Good evening" }
    val who = if (name.isBlank()) "" else ", $name"
    return "$part$who." + if (wake) "" else " Tap the mic to talk."
}

fun phaseColor(p: AssistantPhase) = when (p) {
    is AssistantPhase.Listening -> Palette.Text
    is AssistantPhase.Error -> Palette.Clay
    is AssistantPhase.Executing -> Palette.Steel
    is AssistantPhase.AwaitingConfirmation, AssistantPhase.Thinking, is AssistantPhase.Speaking -> Palette.Brass
    else -> Palette.Faint
}
