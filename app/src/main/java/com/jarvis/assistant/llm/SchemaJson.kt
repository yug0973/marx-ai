package com.jarvis.assistant.llm

import com.jarvis.assistant.agent.tools.ParamType
import com.jarvis.assistant.agent.tools.ToolSpec
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** Converts a [ToolSpec] into JSON Schema. [closed] adds additionalProperties:false (Gemini rejects that keyword). */
object SchemaJson {
    fun parameters(spec: ToolSpec, closed: Boolean = true): JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            spec.params.forEach { p ->
                putJsonObject(p.name) {
                    put("description", p.description)
                    when (val t = p.type) {
                        is ParamType.Text -> {
                            put("type", "string")
                            t.allowed?.let { vals -> putJsonArray("enum") { vals.forEach { add(it) } } }
                            if (t.allowed == null) put("maxLength", t.maxLength)
                        }
                        is ParamType.Integer -> {
                            put("type", "integer"); put("minimum", t.min); put("maximum", t.max)
                        }
                        ParamType.Bool -> put("type", "boolean")
                        is ParamType.TextList -> {
                            put("type", "array")
                            putJsonObject("items") { put("type", "string") }
                            put("maxItems", t.maxItems)
                        }
                    }
                }
            }
        }
        putJsonArray("required") { spec.params.filter { it.required }.forEach { add(it.name) } }
        if (closed) put("additionalProperties", false)
    }
}
