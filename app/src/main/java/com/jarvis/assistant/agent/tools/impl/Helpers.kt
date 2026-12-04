package com.jarvis.assistant.agent.tools.impl

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import com.jarvis.assistant.agent.tools.PreviewOutcome
import com.jarvis.assistant.agent.tools.ToolArgs
import com.jarvis.assistant.agent.tools.ToolContext
import com.jarvis.assistant.agent.tools.ToolResult
import com.jarvis.assistant.device.Resolution
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal fun Context.startNewTask(intent: Intent) = startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

internal fun Context.isLocked(): Boolean = getSystemService(KeyguardManager::class.java).isKeyguardLocked

internal fun maskNumber(n: String) = if (n.length <= 4) n else "•••" + n.takeLast(4)

internal fun jsonOf(vararg pairs: Pair<String, Any?>): JsonObject = buildJsonObject {
    pairs.forEach { (k, v) ->
        when (v) {
            null -> Unit
            is String -> put(k, v); is Number -> put(k, v); is Boolean -> put(k, v)
            is JsonObject -> put(k, v); is JsonArray -> put(k, v)
            is List<*> -> put(k, JsonArray(v.map { if (it is JsonObject) it else JsonPrimitive(it.toString()) }))
            else -> put(k, v.toString())
        }
    }
}

/**
 * Resolves the "contact" argument and puts `_name` / `_number` into the args for execution.
 * Ambiguity and not-found become NEEDS_INPUT results the LLM turns into a question.
 */
internal suspend fun resolveContactArg(args: ToolArgs, ctx: ToolContext, key: String = "contact"): Pair<ToolArgs, String>? {
    return when (val r = ctx.container.contacts.resolve(args.requireStr(key))) {
        is Resolution.Found -> args.with("_name", r.contact.name).with("_number", r.number) to r.contact.name
        else -> null
    }
}

internal suspend fun contactProblem(args: ToolArgs, ctx: ToolContext, key: String = "contact"): PreviewOutcome.Blocked? {
    val q = args.requireStr(key)
    return when (val r = ctx.container.contacts.resolve(q)) {
        is Resolution.Ambiguous -> PreviewOutcome.Blocked(
            ToolResult.needsInput(
                "Several contacts match \"$q\": ${r.candidates.joinToString { it.name }}. Ask the user which one, then call again with the full name.",
                jsonOf("candidates" to r.candidates.map { it.name }),
            )
        )
        Resolution.NotFound -> PreviewOutcome.Blocked(ToolResult.needsInput("No contact matches \"$q\". Ask the user for the exact name or number."))
        is Resolution.Found -> null
    }
}
