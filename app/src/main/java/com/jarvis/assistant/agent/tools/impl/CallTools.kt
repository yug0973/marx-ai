package com.jarvis.assistant.agent.tools.impl

import android.provider.CallLog
import android.telephony.TelephonyManager
import com.jarvis.assistant.agent.tools.PreviewOutcome
import com.jarvis.assistant.agent.tools.Risk
import com.jarvis.assistant.agent.tools.SimpleTool
import com.jarvis.assistant.agent.tools.Tool
import com.jarvis.assistant.agent.tools.ToolResult
import com.jarvis.assistant.agent.tools.spec
import com.jarvis.assistant.data.CallAction
import com.jarvis.assistant.data.CallMatch
import com.jarvis.assistant.data.CallRuleEntity
import com.jarvis.assistant.permissions.Capability
import com.jarvis.assistant.telecom.CallController
import kotlinx.coroutines.delay

object CallTools {
    fun all(): List<Tool> = listOf(phoneCall, callAnswer, callReject, callEnd, callLog, callRuleAdd)

    private suspend fun waitForState(c: CallController, want: Int, ms: Long = 4000): Boolean {
        var waited = 0L
        while (waited < ms) { if (c.callState() == want) return true; delay(200); waited += 200 }
        return false
    }

    val phoneCall = SimpleTool(
        spec("phone_call", "Placing call", "Place a phone call to a contact or number. Confirmed with the user first.", Risk.SENSITIVE, Capability.PHONE_CALLS, Capability.CONTACTS) {
            text("contact", "Contact name, nickname (e.g. Dad) or phone number", maxLength = 100)
        },
        previewFn = { a, ctx ->
            contactProblem(a, ctx) ?: run {
                val (r, name) = resolveContactArg(a, ctx)!!
                PreviewOutcome.Ready("Call $name?", r)
            }
        },
    ) { a, ctx ->
        val c = ctx.container.callController
        if (c.isEmergency(a.requireStr("_number"))) return@SimpleTool ToolResult.denied("Marx doesn't place emergency calls. Ask the user to dial it directly.")
        c.placeCall(a.requireStr("_number"))
        if (waitForState(c, TelephonyManager.CALL_STATE_OFFHOOK)) ToolResult.verified("Calling ${a.requireStr("_name")}.")
        else ToolResult.unverified("Asked the phone to call ${a.requireStr("_name")}, but the call didn't start yet.")
    }

    val callAnswer = SimpleTool(
        spec("call_answer", "Answering call", "Answer the currently ringing call.", Risk.LOW, Capability.ANSWER_CALLS)
    ) { _, ctx ->
        val c = ctx.container.callController
        if (c.callState() != TelephonyManager.CALL_STATE_RINGING) return@SimpleTool ToolResult.failed("No call is ringing.")
        val path = c.answer()
        if (path == CallController.Path.NONE) return@SimpleTool ToolResult.failed("This phone didn't allow Marx to answer. Making Marx the default phone app fixes this on most devices.")
        if (waitForState(c, TelephonyManager.CALL_STATE_OFFHOOK)) ToolResult.verified("Call answered.")
        else ToolResult.unverified("Sent the answer request, but the call still seems to be ringing.")
    }

    val callReject = SimpleTool(
        spec("call_reject", "Declining call", "Decline the ringing call, optionally sending the caller a text.", Risk.LOW, Capability.ANSWER_CALLS) {
            text("message", "Optional text to send the caller (only works when Marx is the default phone app)", required = false, maxLength = 300)
        }
    ) { a, ctx ->
        val c = ctx.container.callController
        if (c.callState() != TelephonyManager.CALL_STATE_RINGING) return@SimpleTool ToolResult.failed("No call is ringing.")
        if (c.rejectRinging(a.str("message")) == CallController.Path.NONE) return@SimpleTool ToolResult.failed("This phone didn't allow Marx to decline the call.")
        if (waitForState(c, TelephonyManager.CALL_STATE_IDLE)) ToolResult.verified("Call declined.") else ToolResult.unverified("Sent the decline request; the call may still be ringing.")
    }

    val callEnd = SimpleTool(
        spec("call_end", "Ending call", "Hang up the current call.", Risk.LOW, Capability.ANSWER_CALLS)
    ) { _, ctx ->
        val c = ctx.container.callController
        if (c.callState() == TelephonyManager.CALL_STATE_IDLE) return@SimpleTool ToolResult.failed("There's no call in progress.")
        if (c.hangUp() == CallController.Path.NONE) return@SimpleTool ToolResult.failed("This phone didn't allow Marx to hang up.")
        if (waitForState(c, TelephonyManager.CALL_STATE_IDLE)) ToolResult.verified("Call ended.") else ToolResult.unverified("Sent the hang-up request.")
    }

    val callLog = SimpleTool(
        spec(
            "call_log", "Checking call history",
            "Recent calls from the phone's call log. Use for 'who called', 'missed calls', 'call back the last person'. To call someone back, pass their name or number to phone_call.",
            Risk.READ_ONLY, Capability.PHONE_STATE,
        ) {
            choice("type", "Which calls", listOf("any", "missed", "incoming", "outgoing"), required = false)
            int("limit", "How many (default 5)", 1, 30, required = false)
        }
    ) { a, ctx ->
        val typeFilter = when (a.str("type")) {
            "missed" -> CallLog.Calls.MISSED_TYPE; "incoming" -> CallLog.Calls.INCOMING_TYPE; "outgoing" -> CallLog.Calls.OUTGOING_TYPE; else -> null
        }
        val out = mutableListOf<kotlinx.serialization.json.JsonObject>()
        ctx.app.contentResolver.query(
            CallLog.Calls.CONTENT_URI,
            arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.CACHED_NAME, CallLog.Calls.TYPE, CallLog.Calls.DATE, CallLog.Calls.DURATION),
            typeFilter?.let { "${CallLog.Calls.TYPE} = ?" }, typeFilter?.let { arrayOf(it.toString()) },
            "${CallLog.Calls.DATE} DESC",
        )?.use { c ->
            while (c.moveToNext() && out.size < (a.int("limit") ?: 5L).toInt()) {
                val type = when (c.getInt(2)) {
                    CallLog.Calls.MISSED_TYPE -> "missed"; CallLog.Calls.INCOMING_TYPE -> "incoming"; CallLog.Calls.OUTGOING_TYPE -> "outgoing"
                    CallLog.Calls.REJECTED_TYPE -> "rejected"; else -> "other"
                }
                out += jsonOf(
                    "name" to (c.getString(1) ?: "Unknown"), "number" to c.getString(0), "type" to type,
                    "minutes_ago" to ((System.currentTimeMillis() - c.getLong(3)) / 60_000), "duration_sec" to c.getLong(4),
                )
            }
        }
        ToolResult.verified(if (out.isEmpty()) "No calls found." else "${out.size} call(s).", jsonOf("calls" to out))
    }

    val callRuleAdd = SimpleTool(
        spec(
            "call_rule_add", "Adding call rule",
            "Create an incoming-call rule, e.g. auto-answer starred contacts, decline unknown numbers at night with a message. Emergency calls are always exempt.",
            Risk.SENSITIVE,
        ) {
            text("name", "Short rule name", maxLength = 60)
            choice("match", "Who it applies to", CallMatch.entries.map { it.name.lowercase() })
            list("contacts", "For match=specific: contact names or numbers", required = false)
            choice("action", "What to do", CallAction.entries.map { it.name.lowercase() })
            text("start_time", "Optional start time HH:MM (24h)", required = false, maxLength = 5)
            text("end_time", "Optional end time HH:MM (24h)", required = false, maxLength = 5)
            text("message", "For reject_with_message: text sent to the caller (Marx adds a disclosure that it's an AI if missing)", required = false, maxLength = 300)
        },
        previewFn = { a, _ ->
            val window = if (a.str("start_time") != null) " between ${a.str("start_time")} and ${a.str("end_time") ?: a.str("start_time")}" else ""
            val who = if (a.requireStr("match") == "specific") a.list("contacts").joinToString() else a.requireStr("match") + " callers"
            PreviewOutcome.Ready("I'll add a rule: ${a.requireStr("action").replace('_', ' ')} for $who$window. Should I save it?")
        },
    ) { a, ctx ->
        fun mins(s: String?): Int? = s?.let { Regex("^(\\d{1,2}):(\\d{2})$").find(it) }?.let { m -> m.groupValues[1].toInt().coerceIn(0, 23) * 60 + m.groupValues[2].toInt().coerceIn(0, 59) }
        val start = mins(a.str("start_time")) ?: 0
        val end = mins(a.str("end_time")) ?: start
        var msg = a.str("message").orEmpty()
        if (msg.isNotBlank() && !msg.contains("AI", ignoreCase = true) && !msg.contains("assistant", true)) msg = "(Automated message from an AI assistant) $msg"
        val id = ctx.container.db.callRules().insert(
            CallRuleEntity(
                name = a.requireStr("name"), match = CallMatch.valueOf(a.requireStr("match").uppercase()),
                matchValue = a.list("contacts").joinToString(","), startMinute = start, endMinute = end,
                action = CallAction.valueOf(a.requireStr("action").uppercase()), message = msg,
            )
        )
        val hint = if (!ctx.container.capabilities.has(Capability.CALL_SCREENING_ROLE) && !ctx.container.capabilities.has(Capability.DIALER_ROLE))
            " Note: to apply decline/silence rules, the user must grant the Call screening role on the Permissions screen." else ""
        ToolResult.verified("Saved call rule #$id.$hint")
    }
}
