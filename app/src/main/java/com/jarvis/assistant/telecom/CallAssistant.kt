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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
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
            .setContentText("Marx can pick up, ask who it is and why, and tell you after.")
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setOngoing(true)
            .setTimeoutAfter(90_000)
            .addAction(0, "Marx takes a message", action(ACTION_ANSWER, 1))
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

    /**
     * Takes a message: answers on speaker, says it is an AI and that the caller's words are
     * transcribed, asks who is calling and why, listens, hangs up, then turns what it heard into
     * a short note that it reads to the owner. If Android gives it no audio during the call (some
     * phones silence apps' microphones while a call is active), it texts the caller instead.
     */
    suspend fun answerForOwner(number: String, who: String) {
        dismissOffer()
        if (busy) return
        val controller = container.callController
        if (controller.isEmergency(number) || controller.isAnyCallEmergency()) return
        busy = true
        var tts: TextToSpeech? = null
        val audio = ctx.getSystemService(AudioManager::class.java)
        try {
            if (controller.answer() == CallController.Path.NONE) {
                report("Couldn't answer $who: Android didn't allow it. Check the Phone permission in Settings → Permissions."); return
            }
            val connected = withTimeoutOrNull(6_000) {
                while (controller.callState() != TelephonyManager.CALL_STATE_OFFHOOK) delay(150)
                true
            } ?: false
            if (!connected) { report("Tried to answer $who but the call didn't connect."); return }
            delay(800) // the line needs a moment before the caller can hear anything
            setSpeaker(audio, true)
            tts = openTts()
            val owner = ownerName()
            fun live() = controller.callState() == TelephonyManager.CALL_STATE_OFFHOOK

            say(tts, "Hello, this is Marx, an AI assistant answering for $owner, who can't come to the phone right now. " +
                "I'll write down what you say and pass it on. May I have your name and what you're calling about?")
            val heard = mutableListOf<String>()
            if (live()) listen()?.let { heard += it }
            if (heard.isEmpty() && live()) {
                say(tts, "Sorry, I didn't catch that. Please tell me your name and the reason for your call.")
                listen()?.let { heard += it }
            }
            if (heard.isNotEmpty() && live()) {
                say(tts, "Got it. Is there anything else you'd like me to tell $owner?")
                listen()?.takeUnless { NOTHING_MORE.containsMatchIn(it) }?.let { heard += it }
            }
            val texted = if (heard.isEmpty() && number.isNotBlank()) container.calls.sendTextInvite(number, null) else false
            if (live()) {
                say(tts, if (heard.isNotEmpty()) "Thank you, I'll pass this on to $owner. Goodbye."
                         else if (texted) "I'm sending you a text message so you can leave your message there. Goodbye."
                         else "Please call back later. Goodbye.")
                delay(400)
                controller.hangUp()
            }
            setSpeaker(audio, false)

            if (heard.isEmpty()) {
                log(number, who, "ANSWERED_BY_MARX, nothing heard" + if (texted) " + texted" else "", "")
                report("Marx answered $who but couldn't hear them" + (if (texted) ", so it sent them a text." else ".") +
                    " Some phones don't let apps use the microphone during a call.")
                return
            }
            val transcript = heard.joinToString(" / ")
            val note = summarize(who, number, transcript)
            log(number, who, "MESSAGE_TAKEN", note)
            report(note, title = "Message from $who")
            // Announcements are muted during calls: wait until the phone is idle again.
            withTimeoutOrNull(8_000) { while (controller.callState() != TelephonyManager.CALL_STATE_IDLE) delay(200) }
            delay(800)
            container.voice.announce("You have a message from $who. $note", listenAfter = false)
        } catch (e: Exception) {
            Log.w(TAG, "assistant answer failed", e); report("Something went wrong answering $who: ${e.message}")
            runCatching { setSpeaker(audio, false) }
        } finally {
            tts?.shutdown(); busy = false
        }
    }

    private fun ownerName() = container.settings.current.callerFacingName.ifBlank { container.settings.current.userName }.ifBlank { "the person you called" }

    /** One spoken answer from the caller, or null if nothing was heard. */
    private suspend fun listen(): String? = withContext(Dispatchers.Main) {
        val stt = com.jarvis.assistant.voice.SpeechToText(ctx)
        try {
            withTimeoutOrNull(25_000) {
                suspendCancellableCoroutine<String?> { cont ->
                    stt.start(container.settings.current.language, false, object : com.jarvis.assistant.voice.SpeechToText.Listener {
                        override fun onFinal(text: String) { Log.i(TAG, "caller said: $text"); if (cont.isActive) cont.resume(text.trim().ifBlank { null }) }
                        override fun onError(message: String, noSpeech: Boolean) { Log.i(TAG, "listen: $message"); if (cont.isActive) cont.resume(null) }
                    })
                }
            }
        } finally { stt.cancel() }
    }

    /** Turns what the caller said into a short note for the owner, using the chosen AI (or plain text if it's unavailable). */
    private suspend fun summarize(who: String, number: String, transcript: String): String {
        val fallback = "They said: \"$transcript\""
        val req = com.jarvis.assistant.llm.LlmRequest(
            system = "You write the short note a personal assistant leaves for its owner after taking a phone message. " +
                "Use only what the caller said; never invent details. Say who called (their name if they gave it), what it's about, " +
                "and any request, time or number they mentioned. One to three short sentences, plain spoken English, no lists, no preamble.",
            history = listOf(com.jarvis.assistant.llm.UserMessage(
                "Caller ID: ${who}${if (number.isNotBlank() && number != who) " ($number)" else ""}\nWhat the caller said (speech-to-text, may contain errors): $transcript")),
            tools = emptyList(),
            maxTokens = 300,
        )
        return runCatching { withTimeout(20_000) { container.providers.active().complete(req) {} }.message.text.trim() }
            .getOrNull()?.takeIf { it.isNotBlank() } ?: fallback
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

    private suspend fun openTts(): TextToSpeech? = suspendCancellableCoroutine { cont ->
        var engine: TextToSpeech? = null
        engine = TextToSpeech(ctx) { status ->
            val e = engine
            if (status == TextToSpeech.SUCCESS && e != null) {
                e.language = Locale("en", "IN")
                e.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                e.setSpeechRate(0.95f)
            }
            if (cont.isActive) cont.resume(if (status == TextToSpeech.SUCCESS) e else null)
        }
    }

    /** Speaks into the call through the speakerphone (the phone's microphone carries it to the caller). */
    private suspend fun say(tts: TextToSpeech?, text: String): Boolean {
        tts ?: return false
        return withTimeoutOrNull(30_000) {
            suspendCancellableCoroutine { cont ->
                tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(id: String?) {}
                    override fun onDone(id: String?) { if (cont.isActive) cont.resume(true) }
                    @Deprecated("Deprecated in Java") override fun onError(id: String?) { if (cont.isActive) cont.resume(false) }
                    override fun onError(id: String?, code: Int) { if (cont.isActive) cont.resume(false) }
                })
                if (tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "marx-call") != TextToSpeech.SUCCESS && cont.isActive) cont.resume(false)
            }
        } ?: false
    }

    private fun report(text: String, title: String = "Marx") {
        container.notifier.postRoutineResult(text, title)
    }

    private suspend fun log(number: String, who: String, action: String, note: String = "button") {
        container.db.callEvents().insert(CallEventEntity(number = number, name = who, action = action, ruleName = null, note = note))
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
        private val NOTHING_MORE = Regex("""^\W*(no|nope|nothing|that's all|thats all|that is all|no thanks|no thank you|bas|nahi|kuch nahi)\W*$""", RegexOption.IGNORE_CASE)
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
