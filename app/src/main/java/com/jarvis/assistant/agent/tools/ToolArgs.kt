package com.jarvis.assistant.agent.tools

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/** Arguments that have already passed [ToolValidator]. Getters are therefore safe. */
class ToolArgs(val raw: JsonObject) {
    fun str(name: String): String? = (raw[name] as? JsonPrimitive)?.contentOrNull
    fun requireStr(name: String): String = str(name) ?: error("missing $name")
    fun int(name: String): Long? = (raw[name] as? JsonPrimitive)?.longOrNull
    fun bool(name: String): Boolean? = (raw[name] as? JsonPrimitive)?.booleanOrNull
    fun list(name: String): List<String> =
        (raw[name] as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull } ?: emptyList()

    fun with(name: String, value: String): ToolArgs =
        ToolArgs(JsonObject(raw + (name to JsonPrimitive(value))))

    fun with(name: String, value: JsonElement): ToolArgs = ToolArgs(JsonObject(raw + (name to value)))

    override fun toString(): String = raw.toString()
}
