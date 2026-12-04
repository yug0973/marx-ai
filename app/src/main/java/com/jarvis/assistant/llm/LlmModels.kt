package com.jarvis.assistant.llm

import com.jarvis.assistant.agent.tools.ToolSpec
import kotlinx.serialization.json.JsonElement

/** Provider-neutral conversation items. Each provider maps them to its own wire format. */
sealed interface ChatItem

data class UserMessage(val text: String) : ChatItem

data class AssistantMessage(
    val text: String,
    val toolCalls: List<ToolCall> = emptyList(),
    /**
     * The provider's own content as returned, replayed verbatim on the next request when the
     * same provider is used. Needed because Claude thinking blocks and Gemini thought
     * signatures must be passed back unchanged during tool-use loops.
     */
    val raw: ProviderRaw? = null,
) : ChatItem

data class ToolResults(val results: List<ToolResultItem>) : ChatItem

data class ToolCall(val id: String, val name: String, val argumentsJson: String)

data class ToolResultItem(
    val callId: String,
    val toolName: String,
    val content: String,
    val isError: Boolean,
    /** JPEG screenshot for vision-capable models. The orchestrator keeps only the newest one in history. */
    val image: ByteArray? = null,
) {
    override fun equals(other: Any?) = other is ToolResultItem && other.callId == callId && other.content == content && other.isError == isError
    override fun hashCode() = callId.hashCode()
}

data class ProviderRaw(val providerId: String, val content: JsonElement)

data class LlmRequest(
    /** Fixed instructions. Kept byte-identical between requests so provider prompt caches hit. */
    val system: String,
    val history: List<ChatItem>,
    val tools: List<ToolSpec>,
    val maxTokens: Int = 4096,
    /** Changing context (time, memories, modes). Providers place it where it doesn't break caching. */
    val context: String = "",
) {
    /** For providers that take one system prompt. */
    val fullSystem: String get() = if (context.isBlank()) system else system + "\n\n" + context
}

enum class StopReason { END, TOOL_USE, MAX_TOKENS, REFUSAL, ERROR }

data class LlmResponse(
    val message: AssistantMessage,
    val stopReason: StopReason,
    val errorMessage: String? = null,
)

interface LlmProvider {
    val id: String
    val displayName: String
    /** Whether screenshots can be sent to this provider's model. */
    val supportsVision: Boolean get() = true
    /** Streams text through [onTextDelta] as it arrives (for low-latency TTS) and returns the full turn. */
    suspend fun complete(request: LlmRequest, onTextDelta: (String) -> Unit): LlmResponse
}

class LlmException(
    message: String,
    val retryable: Boolean = false,
    val httpCode: Int? = null,
    /** Seconds the server asked us to wait (HTTP retry-after), if any. */
    val retryAfterSec: Double? = null,
    /** A clear reason to tell the user as-is, instead of retrying or falling back to offline mode. */
    val final: Boolean = false,
) : Exception(message)
