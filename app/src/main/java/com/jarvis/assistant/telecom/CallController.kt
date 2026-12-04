package com.jarvis.assistant.telecom

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.telecom.Call
import android.telecom.TelecomManager
import android.telecom.VideoProfile
import android.telephony.TelephonyManager

/**
 * Answer / reject / end calls through the most reliable path available:
 *  1. If Marx is the default phone app, through its InCallService (fully supported API).
 *  2. Otherwise TelecomManager.acceptRingingCall / endCall with ANSWER_PHONE_CALLS.
 *     These are deprecated since Android 10 and some OEM builds ignore them, so callers
 *     must treat the return value as "requested", then verify via call state.
 * Emergency calls are never touched.
 */
class CallController(private val context: Context) {
    private val telecom = context.getSystemService(TelecomManager::class.java)
    private val telephony = context.getSystemService(TelephonyManager::class.java)

    enum class Path { IN_CALL_SERVICE, TELECOM_MANAGER, NONE }

    fun ringingCall(): Call? = JarvisInCallService.instance?.calls?.firstOrNull { it.stateCompat == Call.STATE_RINGING }
    fun activeCall(): Call? = JarvisInCallService.instance?.calls?.firstOrNull {
        it.stateCompat == Call.STATE_ACTIVE || it.stateCompat == Call.STATE_DIALING || it.stateCompat == Call.STATE_HOLDING
    }

    fun isEmergency(number: String?): Boolean =
        !number.isNullOrBlank() && runCatching { telephony.isEmergencyNumber(number) }.getOrDefault(false)

    fun isAnyCallEmergency(): Boolean =
        JarvisInCallService.instance?.calls?.any { isEmergency(it.details.handle?.schemeSpecificPart) } == true

    @Suppress("DEPRECATION")
    @SuppressLint("MissingPermission")
    fun answer(): Path {
        if (isAnyCallEmergency()) return Path.NONE
        ringingCall()?.let { it.answer(VideoProfile.STATE_AUDIO_ONLY); return Path.IN_CALL_SERVICE }
        return runCatching { telecom.acceptRingingCall(); Path.TELECOM_MANAGER }.getOrDefault(Path.NONE)
    }

    @Suppress("DEPRECATION")
    @SuppressLint("MissingPermission")
    fun rejectRinging(message: String? = null): Path {
        if (isAnyCallEmergency()) return Path.NONE
        ringingCall()?.let { it.reject(message != null, message); return Path.IN_CALL_SERVICE }
        return if (runCatching { telecom.endCall() }.getOrDefault(false)) Path.TELECOM_MANAGER else Path.NONE
    }

    @Suppress("DEPRECATION")
    @SuppressLint("MissingPermission")
    fun hangUp(): Path {
        if (isAnyCallEmergency()) return Path.NONE
        activeCall()?.let { it.disconnect(); return Path.IN_CALL_SERVICE }
        return if (runCatching { telecom.endCall() }.getOrDefault(false)) Path.TELECOM_MANAGER else Path.NONE
    }

    @SuppressLint("MissingPermission")
    fun placeCall(number: String) {
        telecom.placeCall(Uri.fromParts("tel", number, null), Bundle())
    }

    @Suppress("DEPRECATION")
    fun callState(): Int = runCatching { telephony.callState }.getOrDefault(TelephonyManager.CALL_STATE_IDLE)
}

/** Call.Details.getState() is API 31+; Call.getState() works on all versions but is deprecated from 31. */
@Suppress("DEPRECATION")
val Call.stateCompat: Int get() = if (android.os.Build.VERSION.SDK_INT >= 31) details.state else state
