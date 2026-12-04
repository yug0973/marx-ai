package com.jarvis.assistant.telecom

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CallLog
import android.telephony.SmsManager
import androidx.core.content.ContextCompat
import com.jarvis.assistant.AppContainer
import com.jarvis.assistant.data.CallAction
import com.jarvis.assistant.data.CallEventEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Single place where incoming calls are handled, whichever signal arrives first
 * (CallScreeningService, InCallService, or the phone-state listener). De-duplicates by
 * number + time and applies the user's rules.
 */
class CallCoordinator(private val container: AppContainer, private val scope: CoroutineScope) {
    private var lastHandled: Pair<String, Long>? = null

    /** Returns the decision so CallScreeningService can respond synchronously-ish. */
    suspend fun onIncoming(rawNumber: String?, source: String): CallAction {
        val number = rawNumber.orEmpty()
        val now = System.currentTimeMillis()
        lastHandled?.let { (n, t) -> if (n == number && now - t < 30_000) return CallAction.ALLOW }
        lastHandled = number to now

        val controller = container.callController
        // Safety: never auto-handle emergency numbers or calls shortly after the user dialled an emergency number
        // (that could be the emergency service calling back).
        if (controller.isEmergency(number) || recentEmergencyOutgoing()) {
            log(number, null, "ALLOWED (emergency safeguard)", null); return CallAction.ALLOW
        }

        val contact = if (number.isNotBlank()) runCatching { container.contacts.findByNumber(number) }.getOrNull() else null
        val decision = CallRuleEngine.evaluate(container.db.callRules().enabled(), number, contact)
        val who = contact?.name ?: number.ifBlank { "Unknown caller" }
        val settings = container.settings.current

        when (decision.action) {
            CallAction.ALLOW, CallAction.ANNOUNCE -> {
                container.callAssistant.offer(number, who)
                if (settings.announceCalls || decision.action == CallAction.ANNOUNCE) container.voice.announce("$who is calling. Say answer or decline.", listenAfter = true)
            }
            CallAction.AUTO_ANSWER -> scope.launch {
                container.voice.announce("Answering $who.", listenAfter = false)
                delay((decision.rule?.autoAnswerDelaySec ?: 3) * 1000L)
                val path = controller.answer()
                log(number, contact?.name, if (path == CallController.Path.NONE) "AUTO_ANSWER failed" else "AUTO_ANSWERED via $path", decision.rule?.name)
            }
            CallAction.REJECT, CallAction.SILENCE -> Unit // screening service applies it
            CallAction.REJECT_WITH_MESSAGE -> sendTextInvite(number, decision.rule?.message)
        }
        if (decision.action != CallAction.AUTO_ANSWER) log(number, contact?.name, decision.action.name, decision.rule?.name, source)
        return decision.action
    }

    /**
     * Honest alternative to an AI conversation with the caller: a disclosed text message
     * inviting them to leave a message, which then arrives as a normal notification Marx can read.
     */
    /** Returns true if the text was handed to the SMS service. */
    fun sendTextInvite(number: String, custom: String?): Boolean {
        if (number.isBlank()) return false
        val ctx = container.app
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) return false
        val owner = container.settings.current.callerFacingName.ifBlank { "the person you called" }
        val text = custom?.takeIf { it.isNotBlank() }
            ?: "Hi, this is Marx, an automated AI assistant for $owner. They can't take your call right now. Reply to this message and I'll pass it on."
        return runCatching { ctx.getSystemService(SmsManager::class.java).sendTextMessage(number, null, text, null, null) }.isSuccess
    }

    private fun recentEmergencyOutgoing(): Boolean {
        val ctx: Context = container.app
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_CALL_LOG) != PackageManager.PERMISSION_GRANTED) return false
        val since = System.currentTimeMillis() - 30 * 60_000L
        return runCatching {
            ctx.contentResolver.query(
                CallLog.Calls.CONTENT_URI, arrayOf(CallLog.Calls.NUMBER),
                "${CallLog.Calls.TYPE} = ? AND ${CallLog.Calls.DATE} > ?", arrayOf(CallLog.Calls.OUTGOING_TYPE.toString(), since.toString()), null,
            )?.use { c -> generateSequence { if (c.moveToNext()) c.getString(0) else null }.any { container.callController.isEmergency(it) } } ?: false
        }.getOrDefault(false)
    }

    private suspend fun log(number: String, name: String?, action: String, rule: String?, note: String = "") {
        container.db.callEvents().insert(CallEventEntity(number = number, name = name, action = action, ruleName = rule, note = note))
    }
}
