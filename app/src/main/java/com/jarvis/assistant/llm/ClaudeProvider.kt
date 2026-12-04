package com.jarvis.assistant.llm

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Anthropic Messages API over raw HTTP + SSE (one networking layer shared by all three
 * providers, as the app spec asks). Uses adaptive thinking (the default on current models),
 * a configurable effort level, server-side refusal fallbacks, and replays thinking blocks
 * verbatim across tool-use turns.
 */
class ClaudeProvider(
    private val http: OkHttpClient,
    private val apiKey: () -> String?,
    private val model: () -> String,
    private val effort: () -> String,
) : LlmProvider {
    override val id = "claude"
    override val displayName = "Claude (Anthropic)"
    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun complete(request: LlmRequest, onTextDelta: (String) -> Unit): LlmResponse {
        val key = apiKey() ?: throw LlmException("No Anthropic API key configured")
        val body = buildJsonObject {
            put("model", model())
            put("max_tokens", request.maxTokens)
            put("stream", true)
            put("system", request.fullSystem)
            put("fallbacks", "default")
            putJsonObject("output_config") { put("effort", effort()) }
            put("messages", messages(request.history))
            if (request.tools.isNotEmpty()) putJsonArray("tools") {
                request.tools.forEach { t ->
                    addJsonObject {
                        put("name", t.name)
                        put("description", t.description)
                        put("input_schema", SchemaJson.parameters(t))
                        // Inputs stream as generated; ToolValidator re-checks every input before it runs.
                        put("eager_input_streaming", true)
                    }
                }
            }
        }
        val req = Request.Builder()
            .url("https://api.anthropic.com/v1/messages")
            .header("x-api-key", key)
            .header("anthropic-version", "2026-10-21")
            .header("anthropic-beta", "server-side-fallback-2026-07-01")
            .header("content-type", "application/json")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()

        // Rebuild every content block as it streams so the turn can be replayed exactly.
        val blocks = sortedMapOf<Int, BlockBuilder>()
        var stopReason: String? = null
        var streamError: String? = null

        http.streamSse(req) { _, data ->
            val ev = runCatching { json.parseToJsonElement(data).jsonObject }.getOrNull() ?: return@streamSse
            when (ev["type"]?.jsonPrimitive?.contentOrNull) {
                "content_block_start" -> {
                    val idx = ev["index"]!!.jsonPrimitive.intOrNull ?: 0
                    blocks[idx] = BlockBuilder(ev["content_block"]!!.jsonObject)
                }
                "content_block_delta" -> {
                    val idx = ev["index"]!!.jsonPrimitive.intOrNull ?: 0
                    val delta = ev["delta"]!!.jsonObject
                    val b = blocks[idx] ?: return@streamSse
                    when (delta["type"]?.jsonPrimitive?.contentOrNull) {
                        "text_delta" -> delta["text"]?.jsonPrimitive?.contentOrNull?.let { b.text.append(it); onTextDelta(it) }
                        "input_json_delta" -> delta["partial_json"]?.jsonPrimitive?.contentOrNull?.let { b.inputJson.append(it) }
                        "thinking_delta" -> delta["thinking"]?.jsonPrimitive?.contentOrNull?.let { b.thinking.append(it) }
                        "signature_delta" -> delta["signature"]?.jsonPrimitive?.contentOrNull?.let { b.signature.append(it) }
                    }
                }
                "message_delta" -> ev["delta"]?.jsonObject?.get("stop_reason")?.jsonPrimitive?.contentOrNull?.let { stopReason = it }
                "error" -> streamError = ev["error"]?.jsonObject?.get("message")?.jsonPrimitive?.contentOrNull ?: "stream error"
            }
        }
        if (streamError != null) throw LlmException(streamError!!, retryable = true)

        val content = JsonArray(blocks.values.map { it.build() })
        val text = blocks.values.filter { it.type == "text" }.joinToString("") { it.text }
        val calls = blocks.values.filter { it.type == "tool_use" }.map {
            ToolCall(it.start["id"]!!.jsonPrimitive.content, it.start["name"]!!.jsonPrimitive.content, it.inputJson.toString().ifBlank { "{}" })
        }
        val stop = when (stopReason) {
            "tool_use" -> StopReason.TOOL_USE
            "max_tokens" -> StopReason.MAX_TOKENS
            "refusal" -> StopReason.REFUSAL
            else -> StopReason.END
        }
        // A truncated turn may hold half-written tool input: never run it.
        val safeCalls = if (stop == StopReason.MAX_TOKENS || stop == StopReason.REFUSAL) emptyList() else calls
        return LlmResponse(AssistantMessage(text, safeCalls, ProviderRaw(id, content)), stop)
    }

    private class BlockBuilder(val start: JsonObject) {
        val type = start["type"]?.jsonPrimitive?.contentOrNull ?: "text"
        val text = StringBuilder()
        val inputJson = StringBuilder()
        val thinking = StringBuilder()
        val signature = StringBuilder()

        fun build(): JsonElement = when (type) {
            "text" -> buildJsonObject { put("type", "text"); put("text", text.toString()) }
            "tool_use" -> buildJsonObject {
                put("type", "tool_use")
                put("id", start["id"]!!)
                put("name", start["name"]!!)
                put("input", runCatching { Json.parseToJsonElement(inputJson.toString().ifBlank { "{}" }) }.getOrElse { JsonObject(emptyMap()) })
            }
            "thinking" -> buildJsonObject {
                put("type", "thinking")
                put("thinking", (start["thinking"]?.jsonPrimitive?.contentOrNull ?: "") + thinking)
                put("signature", (start["signature"]?.jsonPrimitive?.contentOrNull ?: "") + signature)
            }
            else -> start // redacted_thinking and unknown blocks are replayed exactly as received
        }
    }

    private fun messages(history: List<ChatItem>): JsonArray = buildJsonArray {
        history.forEach { item ->
            when (item) {
                is UserMessage -> addJsonObject { put("role", "user"); put("content", item.text) }
                is AssistantMessage -> addJsonObject {
                    put("role", "assistant")
                    val raw = item.raw
                    if (raw != null && raw.providerId == id) put("content", raw.content)
                    else putJsonArray("content") {
                        if (item.text.isNotBlank()) addJsonObject { put("type", "text"); put("text", item.text) }
                        item.toolCalls.forEach { c ->
                            addJsonObject {
                                put("type", "tool_use"); put("id", c.id); put("name", c.name)
                                put("input", runCatching { Json.parseToJsonElement(c.argumentsJson) }.getOrElse { JsonObject(emptyMap()) })
                            }
                        }
                    }
                }
                // All results for one assistant turn go back in a single user message.
                is ToolResults -> addJsonObject {
                    put("role", "user")
                    putJsonArray("content") {
                        item.results.forEach { r ->
                            addJsonObject {
                                put("type", "tool_result"); put("tool_use_id", r.callId)
                                val img = r.image
                                if (img == null) put("content", r.content)
                                else putJsonArray("content") {
                                    addJsonObject { put("type", "text"); put("text", r.content) }
                                    addJsonObject {
                                        put("type", "image")
                                        putJsonObject("source") {
                                            put("type", "base64"); put("media_type", "image/jpeg")
                                            put("data", android.util.Base64.encodeToString(img, android.util.Base64.NO_WRAP))
                                        }
                                    }
                                }
                                put("is_error", r.isError)
                            }
                        }
                    }
                }
            }
        }
    }
}

