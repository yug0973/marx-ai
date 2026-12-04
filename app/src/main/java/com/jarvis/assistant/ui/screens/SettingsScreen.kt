package com.jarvis.assistant.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import kotlinx.coroutines.delay
import com.jarvis.assistant.voice.VoiceOption
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jarvis.assistant.data.Personality
import com.jarvis.assistant.data.SecureStore
import com.jarvis.assistant.data.VoiceLanguage
import com.jarvis.assistant.ui.SettingsViewModel
import com.jarvis.assistant.ui.components.Hairline
import com.jarvis.assistant.ui.components.ListRow
import com.jarvis.assistant.ui.components.ScreenTitle
import com.jarvis.assistant.ui.components.SectionLabel
import com.jarvis.assistant.ui.components.SwitchRow
import com.jarvis.assistant.ui.theme.Palette

@Composable
fun SettingsScreen(vm: SettingsViewModel) {
    val s by vm.settings.collectAsStateWithLifecycle()
    val memories by vm.memories.collectAsStateWithLifecycle()
    var secretsVersion by remember { mutableIntStateOf(0) }
    var confirmClear by remember { mutableStateOf(false) }

    LazyColumn(Modifier.fillMaxSize().background(Palette.Background)) {
        item { ScreenTitle("Settings") }

        item { SectionLabel("AI provider") }
        item {
            Column(Modifier.padding(horizontal = 24.dp)) {
                ChipChoice(listOf("claude", "openai", "gemini", "groq", "offline"), s.provider, {
                    mapOf("claude" to "Claude", "openai" to "OpenAI", "gemini" to "Gemini", "groq" to "Groq", "offline" to "Offline")[it]!!
                }) { p -> vm.update { it.copy(provider = p) } }
            }
        }
        item {
            when (s.provider) {
                "claude" -> ProviderFields(vm, SecureStore.ANTHROPIC, "Anthropic API key", s.claudeModel, { m -> vm.update { it.copy(claudeModel = m) } }, secretsVersion) { secretsVersion++ }
                "openai" -> ProviderFields(vm, SecureStore.OPENAI, "OpenAI API key", s.openAiModel, { m -> vm.update { it.copy(openAiModel = m) } }, secretsVersion) { secretsVersion++ }
                "gemini" -> ProviderFields(vm, SecureStore.GEMINI, "Gemini API key", s.geminiModel, { m -> vm.update { it.copy(geminiModel = m) } }, secretsVersion) { secretsVersion++ }
                "groq" -> Column {
                    ProviderFields(vm, SecureStore.GROQ, "Groq API key", s.groqModel, { m -> vm.update { it.copy(groqModel = m) } }, secretsVersion) { secretsVersion++ }
                    Text(
                        "Very fast. The free tier allows about 8,000 tokens a minute, so long app tasks may pause briefly; JARVIS waits and carries on. " +
                            "Groq can't see screenshots here, so JARVIS works from the screen's text and buttons.",
                        color = Palette.Faint, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp),
                    )
                }
                else -> Text("Offline handles basic commands (calls, messages, alarms, apps, navigation) with no network and no AI.",
                    color = Palette.Muted, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
            }
        }
        if (s.provider == "claude") item {
            Column(Modifier.padding(horizontal = 24.dp, vertical = 8.dp)) {
                Text("Reasoning effort (lower = faster replies)", color = Palette.Muted, style = MaterialTheme.typography.bodyMedium)
                ChipChoice(listOf("low", "medium", "high"), s.claudeEffort, { it.replaceFirstChar { c -> c.uppercase() } }) { e -> vm.update { it.copy(claudeEffort = e) } }
            }
        }
        item { SwitchRow("Offline fallback", "Use basic offline commands when the AI service is unreachable", s.offlineFallback) { v -> vm.update { it.copy(offlineFallback = v) } } }

        item { SectionLabel("Wake word") }
        item {
            val problem by vm.wakeProblem.collectAsStateWithLifecycle()
            Column {
            SwitchRow("\"Hey Jarvis\"", "Listens on this phone in the background. A notification shows while the mic is on.", s.wakeWordEnabled) { vm.setWakeWord(it) }
            Text(problem ?: remember(secretsVersion, s.wakeWordEnabled) { vm.wakeMode() },
                color = if (problem != null) Palette.Clay else Palette.Faint, style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 24.dp))
            }
        }
        item { SecretField(vm, SecureStore.PICOVOICE, "Picovoice AccessKey (free at console.picovoice.ai)", secretsVersion) { secretsVersion++ } }
        item { LabeledSlider("Sensitivity", s.wakeSensitivity, 0.3f..0.9f) { v -> vm.update { it.copy(wakeSensitivity = v) } } }
        item { SwitchRow("Pause when screen is off", "Saves battery; \"Hey Jarvis\" works only with the screen on", s.pauseWakeWordWhenScreenOff) { v -> vm.update { it.copy(pauseWakeWordWhenScreenOff = v) } } }

        item { SectionLabel("Voice & language") }
        item {
            Column(Modifier.padding(horizontal = 24.dp)) {
                ChipChoice(VoiceLanguage.entries, s.language, { it.displayName }) { l -> vm.update { it.copy(language = l, ttsVoice = "") } }
            }
        }
        item {
            val status by vm.aiVoiceStatus.collectAsStateWithLifecycle()
            val providers = remember(secretsVersion) { vm.aiVoiceProviders() }
            val active = remember(secretsVersion, s.voiceEngine, s.language) { vm.activeAiVoice() }
            Column(Modifier.padding(horizontal = 24.dp, vertical = 8.dp)) {
                Text("Voice engine", color = Palette.Muted, style = MaterialTheme.typography.bodyMedium)
                ChipChoice(listOf("auto", "device", "groq", "openai", "phone"), s.voiceEngine, {
                    mapOf("auto" to "Auto", "device" to "On-device AI", "groq" to "Groq AI", "openai" to "OpenAI AI", "phone" to "Phone voice")[it]!!
                }) { e -> vm.update { it.copy(voiceEngine = e, aiVoice = "") } }
                val missingKey = providers.firstOrNull { it.first.id == s.voiceEngine && !it.second }
                Text(
                    when {
                        missingKey != null -> "Save a ${missingKey.first.displayName.substringBefore(' ')} API key above to use this voice. Using the phone voice for now."
                        active != null && !active.remote -> "Natural AI voice that runs on this phone: works offline, no account and no limits. " +
                            "English uses Alan (British male); Hindi text uses Rohan (Hindi male)."
                        active != null -> "Natural AI voice from ${active.displayName}. Needs internet; the phone voice takes over when offline or when the free limit runs out." +
                            if (!active.speaksHindi) " Hindi text is spoken by the phone voice." else ""
                        s.voiceEngine == "auto" && s.language == VoiceLanguage.HINDI -> "Hindi needs an OpenAI key for an AI voice. Using the phone voice."
                        s.voiceEngine == "auto" -> "Add a Groq or OpenAI key for a natural AI voice. Using the phone voice."
                        else -> "Built-in phone voice: works offline."
                    },
                    color = Palette.Faint, style = MaterialTheme.typography.bodySmall,
                )
                status?.let { Text(it, color = Palette.Clay, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp)) }
                if (active != null) {
                    val selected = s.aiVoice.takeIf { id -> active.voices.any { it.id == id } } ?: active.voices.first().id
                    active.voices.forEach { v ->
                        Row(
                            Modifier.fillMaxWidth().clickable { vm.update { it.copy(aiVoice = v.id) } }.padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = v.id == selected, onClick = { vm.update { it.copy(aiVoice = v.id) } },
                                colors = RadioButtonDefaults.colors(selectedColor = Palette.Brass, unselectedColor = Palette.Faint))
                            Text((if (v.male) "Male · " else "") + v.label, color = Palette.Text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                            IconButton(onClick = { vm.previewAiVoice(active.id, v.id) }) { Icon(Icons.Outlined.PlayArrow, "Preview ${v.label}", tint = Palette.Brass) }
                        }
                    }
                }
            }
        }
        item { LabeledSlider("Speech speed", s.speechRate, 0.6f..1.6f) { v -> vm.update { it.copy(speechRate = v) } } }
        item { LabeledSlider("Pitch", s.pitch, 0.7f..1.3f) { v -> vm.update { it.copy(pitch = v) } } }
        item {
            // The speech engine starts asynchronously, so retry briefly until its voices appear.
            val voices by produceState(emptyList<VoiceOption>(), s.language) {
                repeat(20) { value = vm.voices(); if (value.isNotEmpty()) return@produceState; delay(300) }
            }
            Column(Modifier.padding(horizontal = 24.dp, vertical = 8.dp)) {
                val backup = remember(secretsVersion, s.voiceEngine, s.language) { vm.activeAiVoice() != null }
                Text((if (backup) "Phone voice (backup)" else "Phone voice") + " · ${vm.ttsEngine()} speech engine", color = Palette.Muted, style = MaterialTheme.typography.bodyMedium)
                if (voices.isEmpty()) Text(
                    "No voices for this language yet. Install Google's \"Speech Recognition & Synthesis\" voice data in Android settings.",
                    color = Palette.Faint, style = MaterialTheme.typography.bodySmall,
                )
                val selected = s.ttsVoice.ifBlank { voices.firstOrNull { it.male }?.name.orEmpty() }
                voices.take(12).forEach { v ->
                    Row(
                        Modifier.fillMaxWidth().clickable { vm.update { it.copy(ttsVoice = v.name) } }.padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = v.name == selected, onClick = { vm.update { it.copy(ttsVoice = v.name) } },
                            colors = RadioButtonDefaults.colors(selectedColor = Palette.Brass, unselectedColor = Palette.Faint))
                        Text(v.label, color = Palette.Text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        IconButton(onClick = { vm.previewVoice(v.name) }) { Icon(Icons.Outlined.PlayArrow, "Preview ${v.label}", tint = Palette.Brass) }
                    }
                }
            }
        }
        item { SwitchRow("Keep listening for replies", "After a question or confirmation, listen without the wake word", s.followUpListening) { v -> vm.update { it.copy(followUpListening = v) } } }
        item { SwitchRow("On-device speech recognition", "Faster and private where your phone supports the language", s.onDeviceStt) { v -> vm.update { it.copy(onDeviceStt = v) } } }
        item { SwitchRow("Speak replies to typed messages", null, s.speakTypedReplies) { v -> vm.update { it.copy(speakTypedReplies = v) } } }

        item { SectionLabel("Personality & you") }
        item {
            Column(Modifier.padding(horizontal = 24.dp)) {
                ChipChoice(Personality.entries, s.personality, { it.displayName }) { p -> vm.update { it.copy(personality = p) } }
            }
        }
        item { TextSetting("Extra personality instructions", s.customPersonality) { v -> vm.update { it.copy(customPersonality = v) } } }
        item { TextSetting("Your name", s.userName) { v -> vm.update { it.copy(userName = v) } } }
        item { TextSetting("Name JARVIS uses with callers", s.callerFacingName) { v -> vm.update { it.copy(callerFacingName = v) } } }
        item { TextSetting("Home address (for \"navigate home\")", s.homeAddress) { v -> vm.update { it.copy(homeAddress = v) } } }

        item { SectionLabel("Memory") }
        if (memories.isEmpty()) item { Text("Nothing remembered. Say \"Remember that my favourite playlist is …\".", color = Palette.Faint, modifier = Modifier.padding(horizontal = 24.dp)) }
        items(memories, key = { it.key }) { m ->
            ListRow(m.key, m.value, trailing = { IconButton(onClick = { vm.forget(m.key) }) { Icon(Icons.Outlined.DeleteOutline, "Forget", tint = Palette.Muted) } })
            Hairline()
        }

        item { SectionLabel("Privacy") }
        item { SwitchRow("Keep action details", "Store tool arguments in the Activity log (outgoing messages are always hidden)", s.storeHistory) { v -> vm.update { it.copy(storeHistory = v) } } }
        item {
            ListRow("Delete all JARVIS data", "Conversation, activity, memory and captured notifications", onClick = { confirmClear = true })
        }
        item { Text("Sent to your chosen AI provider: what you say, the results of actions you ask for, and memories you approved. API keys are encrypted with the Android Keystore.",
            color = Palette.Faint, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(24.dp)) }
    }

    if (confirmClear) FormDialog("Delete all data?", "Delete", true, { confirmClear = false }, { vm.clearAll(); confirmClear = false }) {
        Text("This can't be undone. Settings and API keys are kept.", color = Palette.Muted)
    }
}

@Composable
private fun ProviderFields(vm: SettingsViewModel, secret: String, keyLabel: String, model: String, onModel: (String) -> Unit, version: Int, onSaved: () -> Unit) {
    Column {
        SecretField(vm, secret, keyLabel, version, onSaved)
        TextSetting("Model", model, onModel)
    }
}

@Composable
private fun SecretField(vm: SettingsViewModel, name: String, label: String, version: Int, onSaved: () -> Unit) {
    var value by remember(version) { mutableStateOf("") }
    val saved = remember(version) { vm.hasSecret(name) }
    Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        val save = { if (value.isNotBlank()) { vm.saveSecret(name, value.trim()); onSaved() } }
        OutlinedTextField(value, { value = it }, label = { Text(if (saved) "$label · saved" else label) }, singleLine = true,
            visualTransformation = PasswordVisualTransformation(), modifier = Modifier.weight(1f),
            // The keyboard's Done key saves too: a pasted key was easy to lose by not tapping Save.
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Done),
            keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { save() }))
        TextButton(onClick = { save() }, enabled = value.isNotBlank()) { Text("Save", color = Palette.Brass) }
        if (saved) TextButton(onClick = { vm.saveSecret(name, ""); onSaved() }) { Text("Remove", color = Palette.Muted) }
    }
}

@Composable
private fun TextSetting(label: String, value: String, onCommit: (String) -> Unit) {
    var v by remember(value) { mutableStateOf(value) }
    Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(v, { v = it }, label = { Text(label) }, singleLine = true, modifier = Modifier.weight(1f))
        if (v != value) TextButton(onClick = { onCommit(v.trim()) }) { Text("Save", color = Palette.Brass) }
    }
}

@Composable
private fun LabeledSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit) {
    var v by remember(value) { mutableStateOf(value) }
    Column(Modifier.padding(horizontal = 24.dp, vertical = 4.dp)) {
        Text("$label  ${"%.2f".format(java.util.Locale.US, v)}", color = Palette.Muted, style = MaterialTheme.typography.bodyMedium)
        Slider(v, { v = it }, valueRange = range, onValueChangeFinished = { onChange(v) },
            colors = SliderDefaults.colors(thumbColor = Palette.Brass, activeTrackColor = Palette.Brass, inactiveTrackColor = Palette.Line))
    }
}
