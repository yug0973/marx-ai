package com.jarvis.assistant.telecom

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.telecom.CallAudioState
import android.telephony.TelephonyManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.jarvis.assistant.AppContainer
import com.jarvis.assistant.JarvisApp
import com.jarvis.assistant.R
import com.jarvis.assistant.data.CallEventEntity
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import kotlin.coroutines.resume

/**
 * "Let Marx answer": one tap on the incoming-call notification and Marx picks up for the owner.
 *
 * What it honestly can do: Android gives apps no access to call audio, so Marx cannot hear the
 * caller or hold a conversation. It answers on speakerphone, says plainly that it is an AI
 * assistant and the owner can't talk, sends the caller a text inviting a reply, hangs up, and
 * tells the owner who called. Nothing is recorded. Emergency numbers are never touched.
 */
class CallAssistant(private val container: AppContainer) {
    private val ctx get() = container.app
    @Volatile private var busy = false

    /** Shows the call buttons while a call is ringing. */
    fun offer(number: String, who: String) {
        if (container.callController.isEmergency(number)) return
        ensureChannel()
        fun action(act: String, req: Int) = PendingIntent.getBroadcast(
            ctx, req, Intent(ctx, CallActionReceiver::class.java).setAction(act).putExtra(EXTRA_NUMBER, number).putExtra(EXTRA_WHO, who),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_jarvis)
            .setContentTitle("$who is calling")
            .setContentText("Marx can pick up, say you're busy and ask them to text you.")
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setOngoing(true)
            .setTimeoutAfter(90_000)
            .addAction(0, "Let Marx answer", action(ACTION_ANSWER, 1))
            .addAction(0, "Decline with text", action(ACTION_DECLINE, 2))
            .build()
        if (androidx.core.content.ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            Log.w(TAG, "notifications are off, so the call buttons can't show"); return
        }
        NotificationManagerCompat.from(ctx).notify(NOTIFICATION_ID, n)
    }

    fun dismissOffer() = NotificationManagerCompat.from(ctx).cancel(NOTIFICATION_ID)

    fun decline(number: String, who: String) {
        dismissOffer()
        val path = container.callController.rejectRinging()
        val texted = path != CallController.Path.NONE && container.calls.sendTextInvite(number, null)
        container.scope.launch {
            log(number, who, if (path == CallController.Path.NONE) "DECLINE failed" else if (texted) "DECLINED + texted" else "DECLINED")
        }
        report(if (path == CallController.Path.NONE) "Couldn't decline $who's call: Android didn't allow it." else if (texted) "Declined $who and sent them a text." else "Declined $who's call.")
    }

    /** Answers, speaks a disclosed greeting on speaker, texts the caller, hangs up. */
    suspend fun answerForOwner(number: String, who: String) {
        dismissOffer()
        if (busy) return
        val controller = container.callController
        if (controller.isEmergency(number) || controller.isAnyCallEmergency()) return
        busy = true
        try {
            if (controller.answer() == CallController.Path.NONE) {
                report("Couldn't answer $who: Android didn't allow it. Check the Phone permission in Settings → Permissions."); return
            }
            // Wait until the call is really connected.
            val connected = withTimeoutOrNull(6_000) {
                while (controller.callState() != TelephonyManager.CALL_STATE_OFFHOOK) delay(150)
                true
            } ?: false
            if (!connected) { report("Tried to answer $who but the call didn't connect."); return }
            delay(800) // the line needs a moment before the caller can hear anything
            val audio = ctx.getSystemService(AudioManager::class.java)
            setSpeaker(audio, true)
            val owner = container.settings.current.callerFacingName.ifBlank { container.settings.current.userName }.ifBlank { "the person you called" }
            val canText = number.isNotBlank()
            val greeting = buildString {
                append("Hello, this is Marx, an automated AI assistant answering for $owner. ")
                append("They can't come to the phone right now. ")
                if (canText) append("I'm sending you a text message now. Please reply to it and I'll pass your message on. ")
                else append("Please call back later or send them a message. ")
                append("Thank you, goodbye.")
            }
            val spoke = speak(greeting)
            val texted = canText && container.calls.sendTextInvite(number, null)
            delay(700)
            controller.hangUp()
            setSpeaker(audio, false)
            log(number, who, "ANSWERED_BY_MARX" + if (texted) " + texted" else "")
            report(buildString {
                append("Marx answered $who")
                append(if (spoke) ", told them you're busy" else " (the spoken greeting failed)")
                append(if (texted) " and sent them a text." else ".")
            })
        } catch (e: Exception) {
            Log.w(TAG, "assistant answer failed", e); report("Something went wrong answering $who: ${e.message}")
        } finally { busy = false }
    }

    private fun setSpeaker(audio: AudioManager, on: Boolean) {
        JarvisInCallService.instance?.let {
            @Suppress("DEPRECATION") it.setAudioRoute(if (on) CallAudioState.ROUTE_SPEAKER else CallAudioState.ROUTE_EARPIECE); return
        }
        if (Build.VERSION.SDK_INT >= 31) {
            if (on) audio.availableCommunicationDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }?.let { audio.setCommunicationDevice(it) }
            else audio.clearCommunicationDevice()
        } else {
            @Suppress("DEPRECATION") run { audio.isSpeakerphoneOn = on }
        }
    }

    /** Speaks into the call through the speakerphone (the phone's microphone carries it to the caller). */
    private suspend fun speak(text: String): Boolean {
        val tts = suspendCancellableCoroutine<TextToSpeech?> { cont ->
            var engine: TextToSpeech? = null
            engine = TextToSpeech(ctx) { status -> if (cont.isActive) cont.resume(if (status == TextToSpeech.SUCCESS) engine else null) }
        } ?: return false
        return try {
            tts.language = Locale("en", "IN")
            tts.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            tts.setSpeechRate(0.95f)
            withTimeoutOrNull(30_000) {
                suspendCancellableCoroutine { cont ->
                    tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(id: String?) {}
                        override fun onDone(id: String?) { if (cont.isActive) cont.resume(true) }
                        @Deprecated("Deprecated in Java") override fun onError(id: String?) { if (cont.isActive) cont.resume(false) }
                        override fun onError(id: String?, code: Int) { if (cont.isActive) cont.resume(false) }
                    })
                    if (tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "greeting") != TextToSpeech.SUCCESS && cont.isActive) cont.resume(false)
                }
            } ?: false
        } finally { tts.shutdown() }
    }

    private fun report(text: String) {
        container.notifier.postRoutineResult(text)
    }

    private suspend fun log(number: String, who: String, action: String) {
        container.db.callEvents().insert(CallEventEntity(number = number, name = who, action = action, ruleName = null, note = "button"))
    }

    private fun ensureChannel() {
        ctx.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Incoming calls", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "\"Let Marx answer\" buttons while your phone rings"
            },
        )
    }

    companion object {
        private const val TAG = "JarvisCallAssist"
        private const val CHANNEL = "incoming_calls"
        private const val NOTIFICATION_ID = 4242
        const val ACTION_ANSWER = "com.jarvis.assistant.ANSWER_FOR_ME"
        const val ACTION_DECLINE = "com.jarvis.assistant.DECLINE_WITH_TEXT"
        const val EXTRA_NUMBER = "number"
        const val EXTRA_WHO = "who"
    }
}

/** Handles the buttons on the incoming-call notification. */
class CallActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val c = (context.applicationContext as JarvisApp).container
        val number = intent.getStringExtra(CallAssistant.EXTRA_NUMBER).orEmpty()
        val who = intent.getStringExtra(CallAssistant.EXTRA_WHO) ?: "Caller"
        // Runs in the app's own scope: the greeting takes longer than a broadcast may stay open,
        // and the listening service keeps the process alive meanwhile.
        c.scope.launch {
            when (intent.action) {
                CallAssistant.ACTION_ANSWER -> c.callAssistant.answerForOwner(number, who)
                CallAssistant.ACTION_DECLINE -> c.callAssistant.decline(number, who)
            }
        }
    }
}
