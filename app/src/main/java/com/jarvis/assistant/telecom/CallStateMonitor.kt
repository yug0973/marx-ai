package com.jarvis.assistant.telecom

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.telephony.PhoneStateListener
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import com.jarvis.assistant.AppContainer
import kotlinx.coroutines.launch
import java.util.concurrent.Executors

/**
 * Detects ringing for every incoming call (including contacts) while the voice service runs.
 * Uses the legacy listener because, unlike TelephonyCallback, it still reports the incoming
 * number when READ_CALL_LOG is granted.
 */
@Suppress("DEPRECATION")
class CallStateMonitor(private val context: Context, private val container: AppContainer) {
    private var listener: PhoneStateListener? = null
    var isRinging = false
        private set

    fun start() {
        if (listener != null) return
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) return
        val tm = context.getSystemService(TelephonyManager::class.java)
        val l = object : PhoneStateListener(Executors.newSingleThreadExecutor()) {
            override fun onCallStateChanged(state: Int, phoneNumber: String?) {
                isRinging = state == TelephonyManager.CALL_STATE_RINGING
                if (isRinging && JarvisInCallService.instance == null) {
                    container.scope.launch { container.calls.onIncoming(phoneNumber, "phone_state") }
                }
                if (!isRinging) container.callAssistant.dismissOffer()
                container.voice.onCallStateChanged(state)
            }
        }
        listener = l
        tm.listen(l, PhoneStateListener.LISTEN_CALL_STATE)
    }

    fun stop() {
        listener?.let { context.getSystemService(TelephonyManager::class.java).listen(it, PhoneStateListener.LISTEN_NONE) }
        listener = null
    }
}
