package com.jarvis.assistant.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

enum class VoiceLanguage(val displayName: String, val sttTag: String, val ttsTag: String) {
    ENGLISH_INDIA("English (India)", "en-IN", "en-IN"),
    HINGLISH("Hinglish", "en-IN", "en-IN"),
    HINDI("हिन्दी (Hindi)", "hi-IN", "hi-IN"),
    ENGLISH_US("English (US)", "en-US", "en-US"),
}

enum class Personality(val displayName: String, val prompt: String) {
    BUTLER("Composed", "Calm, precise and quietly witty, like a capable butler. Address the user politely, never fawning."),
    FRIENDLY("Friendly", "Warm and casual, like a helpful friend. Light humour is fine."),
    MINIMAL("Minimal", "Extremely brief. Say only what is needed."),
}

@Serializable
data class JarvisSettings(
    val provider: String = "offline",           // claude | openai | gemini | groq | offline
    val claudeModel: String = "claude-opus-5-5",
    val claudeEffort: String = "low",            // low keeps voice latency down; raise for harder tasks
    val openAiModel: String = "gpt-5-mini",
    val geminiModel: String = "gemini-2.5-flash",
    /** Groq: GPT-OSS models get prompt caching, so the large tool list stays inside the free rate limit. */
    val groqModel: String = "openai/gpt-oss-120b",
    val offlineFallback: Boolean = true,
    val userName: String = "",
    val homeAddress: String = "",
    val language: VoiceLanguage = VoiceLanguage.ENGLISH_INDIA,
    val speechRate: Float = 1.0f,
    val pitch: Float = 1.0f,
    val ttsVoice: String = "",
    /** auto (= device) | device (on-device neural voice) | groq | openai | phone */
    val voiceEngine: String = "auto",
    /** Voice id within the AI voice provider ("troy", "onyx"...). Empty = its default male voice. */
    val aiVoice: String = "",
    val wakeWordEnabled: Boolean = false,
    val wakeSensitivity: Float = 0.6f,
    val followUpListening: Boolean = true,
    val onDeviceStt: Boolean = true,
    val speakTypedReplies: Boolean = false,
    val personality: Personality = Personality.BUTLER,
    val customPersonality: String = "",
    val storeHistory: Boolean = true,
    val announceCalls: Boolean = true,
    /** Used in the disclosure text JARVIS sends to callers. */
    val callerFacingName: String = "",
    val pauseWakeWordWhenScreenOff: Boolean = false,
)

class SettingsRepository(context: Context) {
    private val prefs = context.getSharedPreferences("jarvis_settings", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val _flow = MutableStateFlow(load())
    val flow: StateFlow<JarvisSettings> = _flow
    val current: JarvisSettings get() = _flow.value

    private fun load(): JarvisSettings =
        prefs.getString("settings", null)?.let { runCatching { json.decodeFromString(JarvisSettings.serializer(), it) }.getOrNull() }
            ?: JarvisSettings()

    fun update(block: (JarvisSettings) -> JarvisSettings) {
        val next = block(_flow.value)
        prefs.edit().putString("settings", json.encodeToString(JarvisSettings.serializer(), next)).apply()
        _flow.value = next
    }
}
