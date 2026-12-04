package com.jarvis.assistant.llm

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** Google Gemini generateContent (SSE streaming, function declarations). */
class GeminiProvider(
    private val http: OkHttpClient,
    private val apiKey: () -> String?,
    private val model: () -> String,
) : LlmProvider {
    override val id = "gemini"
    override val displayName = "Gemini (Google)"
    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun complete(request: LlmRequest, onTextDelta: (String) -> Unit): LlmResponse {
        val key = apiKey() ?: throw LlmException("No Gemini API key configured")
        val body = buildJsonObject {
            putJsonObject("systemInstruction") { putJsonArray("parts") { addJsonObject { put("text", request.fullSystem) } } }
            put("contents", contents(request.history))
            putJsonObject("generationConfig") { put("maxOutputTokens", request.maxTokens) }
            if (request.tools.isNotEmpty()) putJsonArray("tools") {
                addJsonObject {
                    putJsonArray("functionDeclarations") {
                        request.tools.forEach { t ->
                            addJsonObject {
                                put("name", t.name); put("description", t.description)
                                put("parameters", SchemaJson.parameters(t, closed = false))
                            }
                        }
                    }
                }
            }
        }
        val req = Request.Builder()
            .url("https://generativelanguage.googleapis.com/v1beta/models/${model()}:streamGenerateContent?alt=sse")
            .header("x-goog-api-key", key)
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()

        val parts = mutableListOf<JsonElement>()   // raw parts (incl. thoughtSignature) for replay
        val text = StringBuilder()
        val calls = mutableListOf<ToolCall>()
        var finish: String? = null
        http.streamSse(req) { _, data ->
            val obj = runCatching { json.parseToJsonElement(data).jsonObject }.getOrNull() ?: return@streamSse
            val cand = obj["candidates"]?.jsonArray?.firstOrNull()?.jsonObject ?: return@streamSse
            cand["finishReason"]?.jsonPrimitive?.contentOrNull?.let { finish = it }
            cand["content"]?.jsonObject?.get("parts")?.jsonArray?.forEach { p ->
                val po = p.jsonObject
                parts += po
                if (po["thought"]?.jsonPrimitive?.contentOrNull == "true") return@forEach
                po["text"]?.jsonPrimitive?.contentOrNull?.let { text.append(it); onTextDelta(it) }
                po["functionCall"]?.jsonObject?.let { fc ->
                    val name = fc["name"]!!.jsonPrimitive.content
                    val id = fc["id"]?.jsonPrimitive?.contentOrNull ?: "gem_${name}_${calls.size}_${System.nanoTime()}"
                    calls += ToolCall(id, name, (fc["args"] ?: JsonObject(emptyMap())).toString())
                }
            }
        }
        val stop = when {
            calls.isNotEmpty() -> StopReason.TOOL_USE
            finish == "MAX_TOKENS" -> StopReason.MAX_TOKENS
            finish == "SAFETY" || finish == "PROHIBITED_CONTENT" -> StopReason.REFUSAL
            else -> StopReason.END
        }
        return LlmResponse(AssistantMessage(text.toString(), calls, ProviderRaw(id, JsonArray(parts))), stop)
    }

    private fun contents(history: List<ChatItem>): JsonArray = buildJsonArray {
        history.forEach { item ->
            when (item) {
                is UserMessage -> addJsonObject {
                    put("role", "user"); putJsonArray("parts") { addJsonObject { put("text", item.text) } }
                }
                is AssistantMessage -> addJsonObject {
                    put("role", "model")
                    val raw = item.raw
                    if (raw != null && raw.providerId == id) put("parts", raw.content)
                    else putJsonArray("parts") {
                        if (item.text.isNotBlank()) addJsonObject { put("text", item.text) }
                        item.toolCalls.forEach { c ->
                            addJsonObject {
                                putJsonObject("functionCall") {
                                    put("name", c.name)
                                    put("args", runCatching { Json.parseToJsonElement(c.argumentsJson) }.getOrElse { JsonObject(emptyMap()) })
                                }
                            }
                        }
                    }
                }
                is ToolResults -> addJsonObject {
                    put("role", "user")
                    putJsonArray("parts") {
                        item.results.forEach { r ->
                            addJsonObject {
                                putJsonObject("functionResponse") {
                                    put("name", r.toolName)
                                    putJsonObject("response") { put(if (r.isError) "error" else "result", r.content) }
                                }
                            }
                            r.image?.let { img ->
                                addJsonObject {
                                    putJsonObject("inlineData") {
                                        put("mimeType", "image/jpeg")
                                        put("data", android.util.Base64.encodeToString(img, android.util.Base64.NO_WRAP))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
