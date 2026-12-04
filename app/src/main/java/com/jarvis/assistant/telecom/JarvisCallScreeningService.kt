package com.jarvis.assistant.telecom

import android.telecom.Call
import android.telecom.CallScreeningService
import com.jarvis.assistant.JarvisApp
import com.jarvis.assistant.data.CallAction
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Active when the user grants Marx the Call Screening role. Applies reject/silence rules
 * before the phone rings. Note: Android may not consult a non-dialer screening app for
 * numbers that are in contacts; the phone-state listener covers those for announce/answer.
 */
class JarvisCallScreeningService : CallScreeningService() {
    override fun onScreenCall(details: Call.Details) {
        val allow = CallResponse.Builder().build()
        if (details.callDirection != Call.Details.DIRECTION_INCOMING) { respondToCall(details, allow); return }
        val container = (application as JarvisApp).container
        val number = details.handle?.schemeSpecificPart
        // The system expects a quick answer; rules are local so this is fast. Time-box anyway.
        val action = runBlocking { withTimeoutOrNull(1500) { container.calls.onIncoming(number, "screening") } } ?: CallAction.ALLOW
        val response = when (action) {
            CallAction.REJECT, CallAction.REJECT_WITH_MESSAGE ->
                CallResponse.Builder().setDisallowCall(true).setRejectCall(true).setSkipNotification(false).setSkipCallLog(false).build()
            CallAction.SILENCE -> CallResponse.Builder().setSilenceCall(true).build()
            else -> allow
        }
        respondToCall(details, response)
    }
}
