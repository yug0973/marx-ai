package com.jarvis.assistant.agent.tools

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

/**
 * Validates LLM-produced arguments against a [ToolSpec]. Anything not explicitly
 * described is rejected: unknown keys, wrong types, out-of-range numbers, values
 * outside an enum, oversized strings. This is the hard boundary between model output
 * and code that touches the phone.
 */
object ToolValidator {

    sealed class Outcome {
        data class Valid(val args: ToolArgs) : Outcome()
        data class Invalid(val reason: String) : Outcome()
    }

    private val json = Json { ignoreUnknownKeys = false }

    fun validate(spec: ToolSpec, rawJson: String): Outcome {
        val obj = try {
            val el = json.parseToJsonElement(rawJson.ifBlank { "{}" })
            el as? JsonObject ?: return Outcome.Invalid("Arguments must be a JSON object")
        } catch (e: Exception) {
            return Outcome.Invalid("Arguments were not valid JSON")
        }
        return validate(spec, obj)
    }

    fun validate(spec: ToolSpec, obj: JsonObject): Outcome {
        val known = spec.params.associateBy { it.name }
        val unknown = obj.keys - known.keys
        if (unknown.isNotEmpty()) return Outcome.Invalid("Unknown argument(s): ${unknown.joinToString()}")

        val cleaned = LinkedHashMap<String, kotlinx.serialization.json.JsonElement>()
        for (p in spec.params) {
            val v = obj[p.name]
            if (v == null || v is JsonNull) {
                if (p.required) return Outcome.Invalid("Missing required argument '${p.name}'")
                continue
            }
            val err = check(p, v)
            if (err != null) return Outcome.Invalid(err)
            cleaned[p.name] = when {
                v is JsonPrimitive && v.isString -> JsonPrimitive(v.content.trim())
                p.type is ParamType.Integer -> JsonPrimitive(wholeNumber(v)!!)
                else -> v
            }
        }
        return Outcome.Valid(ToolArgs(JsonObject(cleaned)))
    }

    private fun wholeNumber(v: kotlinx.serialization.json.JsonElement): Long? {
        val p = (v as? JsonPrimitive)?.takeIf { !it.isString } ?: return null
        return p.longOrNull ?: p.doubleOrNull?.takeIf { it % 1.0 == 0.0 && kotlin.math.abs(it) < 1e15 }?.toLong()
    }

    private fun check(p: Param, v: kotlinx.serialization.json.JsonElement): String? = when (val t = p.type) {
        is ParamType.Text -> {
            if (v !is JsonPrimitive || !v.isString) "'${p.name}' must be a string"
            else if (v.content.length > t.maxLength) "'${p.name}' is longer than ${t.maxLength} characters"
            else if (p.required && v.content.isBlank()) "'${p.name}' must not be empty"
            else if (t.allowed != null && v.content !in t.allowed) "'${p.name}' must be one of ${t.allowed}"
            else if (v.content.any { it.code < 0x20 && it != '\n' }) "'${p.name}' contains control characters"
            else null
        }
        is ParamType.Integer -> {
            val n = wholeNumber(v)
            if (n == null) "'${p.name}' must be an integer"
            else if (n < t.min || n > t.max) "'${p.name}' must be between ${t.min} and ${t.max}"
            else null
        }
        ParamType.Bool -> if ((v as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull == null) "'${p.name}' must be true or false" else null
        is ParamType.TextList -> {
            if (v !is JsonArray) "'${p.name}' must be an array of strings"
            else if (v.size > t.maxItems) "'${p.name}' has more than ${t.maxItems} items"
            else if (v.any { it !is JsonPrimitive || !it.isString || it.content.length > t.maxLength }) "'${p.name}' items must be short strings"
            else null
        }
    }
}
