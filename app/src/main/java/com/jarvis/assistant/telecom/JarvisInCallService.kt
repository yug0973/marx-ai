package com.jarvis.assistant.telecom

import android.content.Intent
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.InCallService
import com.jarvis.assistant.JarvisApp
import com.jarvis.assistant.ui.InCallActivity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * Bound by Android only if the user makes JARVIS the default phone app. Provides the most
 * reliable call control (answer/reject/disconnect) and a minimal in-call screen.
 *
 * It does NOT give access to call audio: Android routes cellular voice through the modem
 * and only privileged system apps can capture it. See docs/CALLS.md.
 */
class JarvisInCallService : InCallService() {
    /** Snapshot of the live calls; [revision] changes on every state change so observers recompose. */
    data class CallsState(val revision: Long = 0, val calls: List<Call> = emptyList())

    private val _callsFlow = MutableStateFlow(CallsState())
    val callsFlow: StateFlow<CallsState> = _callsFlow

    // `calls` (InCallService.getCalls()) is the system's live list; publish a fresh snapshot of it.
    private fun publish(removed: Call? = null) {
        _callsFlow.value = CallsState(_callsFlow.value.revision + 1, calls.filter { it !== removed })
    }

    private val callback = object : Call.Callback() {
        override fun onStateChanged(call: Call, state: Int) = publish()
    }

    override fun onCreate() { super.onCreate(); instance = this }
    override fun onDestroy() { if (instance === this) instance = null; super.onDestroy() }

    override fun onCallAdded(call: Call) {
        call.registerCallback(callback)
        publish()
        startActivity(Intent(this, InCallActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        if (call.stateCompat == Call.STATE_RINGING) {
            val app = application as JarvisApp
            app.container.scope.launch { app.container.calls.onIncoming(call.details.handle?.schemeSpecificPart, "incall") }
        }
    }

    override fun onCallRemoved(call: Call) {
        call.unregisterCallback(callback)
        publish(removed = call)
    }

    fun setSpeaker(on: Boolean) = setAudioRoute(if (on) CallAudioState.ROUTE_SPEAKER else CallAudioState.ROUTE_EARPIECE)

    companion object {
        @Volatile var instance: JarvisInCallService? = null
            private set
    }
}
