package com.jarvis.assistant.llm

import com.jarvis.assistant.data.SecureStore
import com.jarvis.assistant.data.SettingsRepository
import okhttp3.OkHttpClient

/** Picks the configured provider; falls back to the offline parser when its key is missing. */
class ProviderRegistry(http: OkHttpClient, private val settings: SettingsRepository, private val secrets: SecureStore) {
    val offline = OfflineProvider()
    val claude = ClaudeProvider(http, { secrets.get(SecureStore.ANTHROPIC) }, { settings.current.claudeModel }, { settings.current.claudeEffort })
    val openAi = OpenAiProvider(http, { secrets.get(SecureStore.OPENAI) }, { settings.current.openAiModel })
    val gemini = GeminiProvider(http, { secrets.get(SecureStore.GEMINI) }, { settings.current.geminiModel })
    val groq = GroqProvider(http, { secrets.get(SecureStore.GROQ) }, { settings.current.groqModel })

    fun active(): LlmProvider = when (settings.current.provider) {
        "claude" -> if (secrets.has(SecureStore.ANTHROPIC)) claude else offline
        "openai" -> if (secrets.has(SecureStore.OPENAI)) openAi else offline
        "gemini" -> if (secrets.has(SecureStore.GEMINI)) gemini else offline
        "groq" -> if (secrets.has(SecureStore.GROQ)) groq else offline
        else -> offline
    }
}
