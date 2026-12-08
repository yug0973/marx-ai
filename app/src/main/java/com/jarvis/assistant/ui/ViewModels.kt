package com.jarvis.assistant.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.jarvis.assistant.AppContainer
import com.jarvis.assistant.agent.AssistantPhase
import com.jarvis.assistant.automation.RoutineScheduler
import com.jarvis.assistant.data.CallRuleEntity
import com.jarvis.assistant.data.JarvisSettings
import com.jarvis.assistant.data.RoutineEntity
import com.jarvis.assistant.data.SecureStore
import com.jarvis.assistant.service.JarvisVoiceService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class HomeViewModel(private val c: AppContainer) : ViewModel() {
    val phase: StateFlow<AssistantPhase> = c.agent.phase
    val level = c.voice.level
    val settings = c.settings.flow
    private val _lastReply = MutableStateFlow("")
    val lastReply: StateFlow<String> = _lastReply
    private val _lastHeard = MutableStateFlow("")
    val lastHeard: StateFlow<String> = _lastHeard

    init {
        viewModelScope.launch {
            c.agent.transcript.collect { if (it.fromUser) { _lastHeard.value = it.text; _lastReply.value = "" } else _lastReply.value = it.text }
        }
    }

    val providerName: String get() = c.providers.active().displayName
    /** Set when the chosen AI provider has no key, so Marx is answering in basic offline mode. */
    val missingKeyWarning: String? get() {
        val p = c.settings.current.provider
        return if (p != "offline" && c.providers.active().id == "offline")
            "No ${p.replaceFirstChar { it.uppercase() }} API key saved, so Marx is in basic offline mode. Add the key in Settings." else null
    }

    fun talk() {
        when (phase.value) {
            is AssistantPhase.Listening -> c.voice.stopListening()
            is AssistantPhase.Speaking, AssistantPhase.Thinking -> { c.voice.cancelAll(); c.voice.startListening() }
            else -> c.voice.startListening()
        }
    }
    fun confirm(yes: Boolean) = c.agent.resolveConfirmation(yes)
    fun stop() = c.voice.cancelAll()
    /** Sends a ready-made request, as if typed. */
    fun ask(text: String) = c.voice.submitTyped(text)
    /** The newest message Marx took from a caller in the last day, if any. */
    val latestMessage = c.db.callEvents().observe()
        .map { list -> list.firstOrNull { it.action.startsWith("MESSAGE_TAKEN") && System.currentTimeMillis() - it.timestamp < 24 * 3600_000L } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
}

class ConversationViewModel(private val c: AppContainer) : ViewModel() {
    val messages = c.db.conversation().recent().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val phase = c.agent.phase
    fun send(text: String) = c.voice.submitTyped(text)
    fun talk() = c.voice.startListening()
    fun newConversation() { c.agent.resetConversation() }
    fun clear() = viewModelScope.launch { c.db.conversation().clear(); c.agent.resetConversation() }
}

class AutomationsViewModel(private val c: AppContainer) : ViewModel() {
    val routines = c.db.routines().observe().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val reminders = c.db.reminders().upcoming().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val modes = c.modes.active
    fun addRoutine(r: RoutineEntity) = viewModelScope.launch { val id = c.db.routines().insert(r); RoutineScheduler.schedule(c.app, r.copy(id = id)) }
    fun toggle(r: RoutineEntity) = viewModelScope.launch { val n = r.copy(enabled = !r.enabled); c.db.routines().update(n); RoutineScheduler.schedule(c.app, n) }
    fun delete(r: RoutineEntity) = viewModelScope.launch { c.db.routines().delete(r); RoutineScheduler.cancel(c.app, r.id) }
    fun runNow(r: RoutineEntity) = c.agent.submit(r.instruction, com.jarvis.assistant.agent.tools.Origin.TEXT)
    fun setMode(mode: String, on: Boolean): String = c.modes.set(mode, on, null).message
}

class CallsViewModel(private val c: AppContainer) : ViewModel() {
    val rules = c.db.callRules().observe().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val events = c.db.callEvents().observe().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val settings = c.settings.flow
    fun add(r: CallRuleEntity) = viewModelScope.launch { c.db.callRules().insert(r) }
    fun toggle(r: CallRuleEntity) = viewModelScope.launch { c.db.callRules().update(r.copy(enabled = !r.enabled)) }
    fun delete(r: CallRuleEntity) = viewModelScope.launch { c.db.callRules().delete(r) }
    fun update(block: (JarvisSettings) -> JarvisSettings) = c.settings.update(block)
}

class ActivityViewModel(private val c: AppContainer) : ViewModel() {
    val items = c.db.activity().recent().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    fun clear() = viewModelScope.launch { c.db.activity().clear() }
}

class SettingsViewModel(val c: AppContainer) : ViewModel() {
    val settings = c.settings.flow
    val memories = c.db.memory().observe().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    fun update(block: (JarvisSettings) -> JarvisSettings) = c.settings.update(block)
    fun hasSecret(name: String) = c.secrets.has(name)
    fun saveSecret(name: String, value: String) {
        c.secrets.put(name, value.trim())
        if (name == SecureStore.PICOVOICE && c.settings.current.wakeWordEnabled) JarvisVoiceService.start(c.app)
    }
    val wakeProblem get() = c.voice.wakeProblem
    fun wakeMode(): String = when {
        c.secrets.has(SecureStore.PICOVOICE) -> "Picovoice detector: accurate and light on battery."
        else -> "Built-in detector: listens on this phone for \"Hey / Hello / Hi / OK Marx\" in any app, even with the screen off. No key needed."
    }
    fun setWakeWord(on: Boolean) {
        update { it.copy(wakeWordEnabled = on) }
        if (on) JarvisVoiceService.start(c.app) else JarvisVoiceService.stop(c.app)
    }
    fun forget(key: String) = viewModelScope.launch { c.db.memory().delete(key) }
    fun clearAll() = viewModelScope.launch {
        c.db.conversation().clear(); c.db.activity().clear(); c.db.memory().clear(); c.db.notifications().clear(); c.agent.resetConversation()
    }
    fun voices() = c.voice.ttsVoices()
    fun ttsEngine() = c.voice.ttsEngine
    fun previewVoice(name: String) = c.voice.previewVoice(name, "Good evening. I'm Marx, at your service.")
    fun activeAiVoice() = c.voice.aiVoiceFor(c.settings.current)
    fun aiVoiceProviders() = c.voice.aiVoiceProviders()
    val aiVoiceStatus get() = c.voice.aiVoiceStatus
    fun previewAiVoice(provider: String, voiceId: String) =
        c.voice.previewAiVoice(provider, voiceId, "Good evening. I'm Marx. Everything on your phone is running smoothly.")
}

class VmFactory(val container: AppContainer) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T = when (modelClass) {
        HomeViewModel::class.java -> HomeViewModel(container)
        ConversationViewModel::class.java -> ConversationViewModel(container)
        AutomationsViewModel::class.java -> AutomationsViewModel(container)
        CallsViewModel::class.java -> CallsViewModel(container)
        ActivityViewModel::class.java -> ActivityViewModel(container)
        SettingsViewModel::class.java -> SettingsViewModel(container)
        else -> error("Unknown ViewModel $modelClass")
    } as T
}
