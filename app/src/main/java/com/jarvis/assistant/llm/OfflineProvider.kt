package com.jarvis.assistant.llm

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * No-network fallback and test double ("mock" provider). Maps a small set of common
 * English / Hindi / Hinglish commands to the same tool calls an LLM would make, so the
 * full pipeline (validation, policy, confirmation, verification) is exercised offline.
 */
class OfflineProvider : LlmProvider {
    override val id = "offline"
    override val displayName = "Offline (basic commands)"
    override val supportsVision = false

    // Tool results start with "VERIFIED: ", "FAILED: " etc. for the model; people only need the sentence.
    private val STATUS_PREFIX = Regex("^(VERIFIED|UNVERIFIED|NEEDS_INPUT|FAILED|DENIED): ")

    override suspend fun complete(request: LlmRequest, onTextDelta: (String) -> Unit): LlmResponse {
        val last = request.history.lastOrNull()
        if (last is ToolResults) {
            val text = last.results.joinToString(" ") { it.content.substringBefore(com.jarvis.assistant.agent.AgentOrchestrator.SCREEN_MARK).substringBefore(" [").replaceFirst(STATUS_PREFIX, "").take(220) }
            onTextDelta(text)
            return LlmResponse(AssistantMessage(text), StopReason.END)
        }
        val utterance = (last as? UserMessage)?.text ?: ""
        val call = OfflineIntentParser.parse(utterance)
        if (call == null) {
            val t = "I can only do basic commands offline: calls, messages, alarms, timers, apps, navigation and settings. Add an AI provider in Settings for everything else."
            onTextDelta(t)
            return LlmResponse(AssistantMessage(t), StopReason.END)
        }
        val tc = ToolCall("offline_${System.nanoTime()}", call.first, call.second.toString())
        return LlmResponse(AssistantMessage("", listOf(tc)), StopReason.TOOL_USE)
    }
}

object OfflineIntentParser {
    private fun obj(vararg pairs: Pair<String, Any>): JsonObject = buildJsonObject {
        pairs.forEach { (k, v) ->
            when (v) {
                is String -> put(k, v); is Long -> put(k, v); is Int -> put(k, v.toLong()); is Boolean -> put(k, v)
                else -> put(k, JsonPrimitive(v.toString()))
            }
        }
    }

    fun parse(input: String): Pair<String, JsonObject>? {
        val s = input.lowercase().trim().removePrefix("hey marx").removePrefix("marx").trim(' ', ',', '.')
        if (Regex("""^(answer|pick up|uthao|utha lo|accept)( it| the call| call)?$""").matches(s)) return "call_answer" to obj()
        if (Regex("""^(decline|reject|cut|kaat do|cut it|reject it|decline it)( the call| call)?$""").matches(s)) return "call_reject" to obj()
        if (Regex("""^(hang up|end( the)? call|call band karo|phone rakho)$""").matches(s)) return "call_end" to obj()
        Regex("""^(?:send )?(?:a )?(?:whatsapp )?message (?:to )?(.+?) (?:on whatsapp )?(?:saying|that|ki) (.+)$""").find(s)?.let {
            return "whatsapp_send" to obj("recipient" to it.groupValues[1].removeSuffix(" on whatsapp"), "message" to it.groupValues[2])
        }
        Regex("""^(.+?) ko (?:whatsapp )?message (?:karo|kar do|bhejo) (?:ki )?(.+)$""").find(s)?.let {
            return "whatsapp_send" to obj("recipient" to it.groupValues[1], "message" to it.groupValues[2])
        }
        if (Regex("""\b(call (him|her|them) back|call back|callback)\b""").containsMatchIn(s)) return "call_log" to obj("type" to "any", "limit" to 1)
        Regex("""^(?:call|phone|dial) (.+)$""").find(s)?.let { return "phone_call" to obj("contact" to it.groupValues[1]) }
        Regex("""^(.+?) ko (?:call|phone) (?:karo|kar do|lagao)$""").find(s)?.let { return "phone_call" to obj("contact" to it.groupValues[1]) }
        Regex("""(?:alarm).*?(\d{1,2})(?::(\d{2}))?\s*(am|pm|baje)?""").find(s)?.let {
            var h = it.groupValues[1].toInt(); val m = it.groupValues[2].ifEmpty { "0" }.toInt()
            if (it.groupValues[3] == "pm" && h < 12) h += 12
            if (it.groupValues[3] == "am" && h == 12) h = 0
            return "alarm_set" to obj("hour" to h, "minute" to m)
        }
        Regex("""timer (?:for )?(\d+) ?(second|sec|minute|min|hour)""").find(s)?.let {
            val n = it.groupValues[1].toLong()
            val secs = when { it.groupValues[2].startsWith("h") -> n * 3600; it.groupValues[2].startsWith("m") -> n * 60; else -> n }
            return "timer_set" to obj("seconds" to secs)
        }
        Regex("""^(?:turn|switch) (on|off) (?:the )?(bluetooth|wifi|wi-fi|flashlight|torch)$""").find(s)?.let {
            val on = it.groupValues[1] == "on"
            return when (val t = it.groupValues[2]) {
                "flashlight", "torch" -> "flashlight_set" to obj("on" to on)
                else -> "connectivity_toggle" to obj("target" to (if (t.startsWith("wi")) "wifi" else "bluetooth"), "state" to (if (on) "on" else "off"))
            }
        }
        if (s.contains("notification")) return "notifications_read" to obj("unread_only" to true)
        Regex("""^(?:navigate|directions|take me) (?:to )?(.+)$""").find(s)?.let { return "maps_navigate" to obj("destination" to it.groupValues[1]) }
        Regex("""^play (.+?)(?: on youtube)?$""").find(s)?.let { return "youtube_play" to obj("query" to it.groupValues[1]) }
        Regex("""^(?:open|launch|kholo) (.+)$""").find(s)?.let { return "app_open" to obj("name" to it.groupValues[1]) }
        Regex("""^remind me (?:to )?(.+?) in (\d+) (minute|min|hour)s?$""").find(s)?.let {
            val mins = it.groupValues[2].toLong() * if (it.groupValues[3].startsWith("h")) 60 else 1
            return "reminder_create" to obj("text" to it.groupValues[1], "in_minutes" to mins)
        }
        Regex("""volume (up|down|(\d{1,3}))""").find(s)?.let {
            return "volume_set" to if (it.groupValues[2].isNotEmpty()) obj("stream" to "media", "level" to it.groupValues[2].toInt().coerceIn(0, 100))
            else obj("stream" to "media", "direction" to it.groupValues[1])
        }
        return null
    }
}
