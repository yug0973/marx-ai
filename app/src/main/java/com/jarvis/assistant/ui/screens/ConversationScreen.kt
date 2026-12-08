package com.jarvis.assistant.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.AddComment
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.outlined.Mic
import com.jarvis.assistant.ui.components.SuggestionChip
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jarvis.assistant.agent.AssistantPhase
import com.jarvis.assistant.ui.ConversationViewModel
import com.jarvis.assistant.ui.components.EmptyNote
import com.jarvis.assistant.ui.components.ScreenTitle
import com.jarvis.assistant.ui.theme.Palette
import java.text.DateFormat

@Composable
fun ConversationScreen(vm: ConversationViewModel) {
    val messages by vm.messages.collectAsStateWithLifecycle()
    val phase by vm.phase.collectAsStateWithLifecycle()
    var input by remember { mutableStateOf("") }
    val fmt = remember { DateFormat.getTimeInstance(DateFormat.SHORT) }
    val listState = rememberLazyListState()
    // reverseLayout: index 0 is the bottom. Jump there whenever a message arrives or the phase changes,
    // otherwise LazyColumn keeps the old item anchored and new replies land below the input.
    LaunchedEffect(messages.size, phase) { listState.animateScrollToItem(0) }

    Column(Modifier.fillMaxSize().background(Palette.Background).imePadding()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { ScreenTitle("Chat", "Talk or type. Voice and text share one conversation.") }
            IconButton(onClick = vm::newConversation, modifier = Modifier.padding(end = 12.dp)) { Icon(Icons.Outlined.AddComment, "New conversation", tint = Palette.Muted) }
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = listState, reverseLayout = true, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (phase != AssistantPhase.Idle && phase !is AssistantPhase.WakeWordListening) item {
                Text(phase.label, style = MaterialTheme.typography.labelSmall, color = Palette.Brass, modifier = Modifier.padding(horizontal = 24.dp, vertical = 6.dp))
            }
            items(messages, key = { it.id }) { m ->
                val mine = m.role == "user"
                Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp), horizontalAlignment = if (mine) Alignment.End else Alignment.Start) {
                    val shape = if (mine) RoundedCornerShape(18.dp, 18.dp, 4.dp, 18.dp) else RoundedCornerShape(18.dp, 18.dp, 18.dp, 4.dp)
                    Box(
                        Modifier.widthIn(max = 300.dp)
                            .background(if (mine) Palette.BrassDim.copy(alpha = 0.35f) else Palette.Surface, shape)
                            .border(0.5.dp, if (mine) Palette.BrassDim else Palette.Line, shape)
                            .padding(horizontal = 14.dp, vertical = 10.dp)
                    ) { Text(m.text, style = MaterialTheme.typography.bodyLarge, color = Palette.Text) }
                    Text(fmt.format(m.timestamp), style = MaterialTheme.typography.labelSmall, color = Palette.Faint, modifier = Modifier.padding(horizontal = 6.dp))
                }
            }
            if (messages.isEmpty()) item {
                Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp)) {
                    Text("Ask Marx anything, or try one of these:", style = MaterialTheme.typography.bodyMedium, color = Palette.Muted)
                    Spacer(Modifier.height(12.dp))
                    listOf("Send a WhatsApp message to…", "What did I miss today?", "Remind me at 6 pm to call home", "Open YouTube").forEach { s ->
                        SuggestionChip(s) { vm.send(s) }; Spacer(Modifier.height(8.dp))
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = input, onValueChange = { input = it }, modifier = Modifier.weight(1f),
                placeholder = { Text("Message Marx", color = Palette.Faint) }, shape = RoundedCornerShape(18.dp), maxLines = 4,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { if (input.isNotBlank()) { vm.send(input); input = "" } }),
                colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Palette.BrassDim, unfocusedBorderColor = Palette.Line, cursorColor = Palette.Brass),
            )
            if (input.isBlank()) {
                IconButton(onClick = vm::talk) { Icon(Icons.Outlined.Mic, "Talk", tint = Palette.Brass) }
            } else {
                IconButton(onClick = { vm.send(input); input = "" }) { Icon(Icons.AutoMirrored.Outlined.Send, "Send", tint = Palette.Brass) }
            }
        }
    }
}
