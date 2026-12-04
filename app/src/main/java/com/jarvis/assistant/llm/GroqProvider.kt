package com.jarvis.assistant.llm

import android.util.Log
import kotlinx.coroutines.delay
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient

/**
 * Groq (OpenAI-compatible API, very fast inference).
 *
 * Built around Groq's free-tier limits (about 8K tokens per minute per model):
 *  - GPT-OSS models get automatic prompt caching and cached tokens don't count towards the limit,
 *    so the system prompt and tool list are sent as an unchanged prefix (see OpenAiProvider.messages).
 *  - Each model has its own limit: when the chosen model is rate-limited, the other GPT-OSS size
 *    takes the turn; when both are, JARVIS waits for the time Groq asks for and carries on.
 *  - Screenshots aren't sent: Groq's only vision model has no caching and one screenshot turn would
 *    use most of a minute's budget. The agent works from the screen's element list instead.
 */
class GroqProvider(
    http: OkHttpClient,
    apiKey: () -> String?,
    private val model: () -> String,
) : LlmProvider {
    override val id = "groq"
    override val displayName = "Groq"
    override val supportsVision = false

    private val api = OpenAiProvider(
        http, apiKey, model,
        id = "groq", displayName = "Groq", baseUrl = "https://api.groq.com/openai/v1", supportsVision = false,
        extraBody = { m -> if (m.startsWith("openai/gpt-oss")) put("reasoning_effort", "low") },
    )

    override suspend fun complete(request: LlmRequest, onTextDelta: (String) -> Unit): LlmResponse {
        val primary = model().ifBlank { DEFAULT_MODEL }
        val models = listOf(primary) + listOf(DEFAULT_MODEL, BACKUP_MODEL).filter { it != primary }
        var waited = 0.0
        while (true) {
            var shortestWait = Double.MAX_VALUE
            for (m in models) {
                try {
                    return api.complete(request, m, onTextDelta)
                } catch (e: LlmException) {
                    when {
                        e.httpCode == 401 -> throw LlmException("Groq rejected the API key. Check it in Settings.", final = true)
                        e.httpCode == 413 || e.message?.contains("too large", ignoreCase = true) == true ->
                            throw LlmException("That request is too big for Groq's free tier. Try a shorter request or another AI provider.", final = true)
                        e.httpCode == 429 -> {
                            Log.i(TAG, "rate limited on $m, retry-after=${e.retryAfterSec}")
                            shortestWait = minOf(shortestWait, e.retryAfterSec ?: 6.0)
                        }
                        else -> throw e
                    }
                }
            }
            // Every model is rate-limited: wait as Groq asks, within a bounded total.
            val wait = shortestWait.coerceIn(1.0, 20.0)
            if (waited + wait > MAX_TOTAL_WAIT_SEC) {
                throw LlmException("Groq's free limit is used up for now (about 8,000 tokens a minute). Try again in a minute.", final = true)
            }
            delay((wait * 1000).toLong())
            waited += wait
        }
    }

    companion object {
        private const val TAG = "JarvisGroq"
        const val DEFAULT_MODEL = "openai/gpt-oss-120b"
        const val BACKUP_MODEL = "openai/gpt-oss-20b"
        private const val MAX_TOTAL_WAIT_SEC = 75.0
    }
}
