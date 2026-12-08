package com.jarvis.assistant.telecom

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.jarvis.assistant.AppContainer
import com.jarvis.assistant.JarvisApp
import com.jarvis.assistant.R
import com.jarvis.assistant.data.CallEventEntity
import com.jarvis.assistant.data.NotificationEntity
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import java.util.concurrent.ConcurrentHashMap

/**
 * "Marx takes a message": one tap on the incoming-call notification.
 *
 * Android gives ordinary apps no way to put audio into a phone call (and the phone's echo
 * cancellation removes anything played on the loudspeaker), so the caller could never hear
 * Marx. Instead Marx declines the call and texts the caller, saying it is an AI assistant and
 * asking who they are and what it's about. When their reply arrives (seen through Notification
 * Access), Marx turns it into a short note and reads it to the owner. Emergency numbers are
 * never touched; nothing is recorded.
 */
class CallAssistant(private val container: AppContainer) {
    private val ctx get() = container.app

    /** Callers Marx has texted and is waiting to hear back from, by phone-number key. */
    private data class Waiting(val number: String, val who: String, val until: Long)
    private val waiting = ConcurrentHashMap<String, Waiting>()

    /** Shows the call buttons while a call is ringing. */
    fun offer(number: String, who: String) {
        if (container.callController.isEmergency(number)) return
        ensureChannel()
        fun action(act: String, req: Int) = PendingIntent.getBroadcast(
            ctx, req, Intent(ctx, CallActionReceiver::class.java).setAction(act).putExtra(EXTRA_NUMBER, number).putExtra(EXTRA_WHO, who),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val canText = number.isNotBlank()
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_jarvis)
            .setContentTitle("$who is calling")
            .setContentText(if (canText) "Marx can decline, text them to ask what it's about, and read you their reply." else "Hidden number: Marx can only decline this one.")
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setOngoing(true)
            .setTimeoutAfter(90_000)
            .apply { if (canText) addAction(0, "Marx takes a message", action(ACTION_MESSAGE, 1)) }
            .addAction(0, "Decline", action(ACTION_DECLINE, 2))
            .build()
        if (androidx.core.content.ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            Log.w(TAG, "notifications are off, so the call buttons can't show"); return
        }
        NotificationManagerCompat.from(ctx).notify(NOTIFICATION_ID, n)
    }

    fun dismissOffer() = NotificationManagerCompat.from(ctx).cancel(NOTIFICATION_ID)

    fun decline(number: String, who: String) {
        dismissOffer()
        val ok = container.callController.rejectRinging() != CallController.Path.NONE
        container.scope.launch { log(number, who, if (ok) "DECLINED" else "DECLINE failed") }
        if (!ok) report("Couldn't decline $who's call: Android didn't allow it.")
    }

    /** Declines the call and texts the caller asking who they are and what it's about. */
    fun takeMessage(number: String, who: String) {
        dismissOffer()
        val controller = container.callController
        if (number.isBlank() || controller.isEmergency(number) || controller.isAnyCallEmergency()) return
        if (controller.rejectRinging() == CallController.Path.NONE) {
            report("Couldn't decline $who's call: Android didn't allow it. Check the Phone permission in Settings → Permissions."); return
        }
        val owner = container.settings.current.callerFacingName.ifBlank { container.settings.current.userName }.ifBlank { "the person you called" }
        val text = "Hi, this is Marx, an AI assistant for $owner, who can't take your call right now. " +
            "Please reply with your name and what you're calling about, and I'll pass it on."
        if (!container.calls.sendTextInvite(number, text)) {
            report("Declined $who's call, but couldn't send them a text. Check the SMS permission in Settings → Permissions.")
            container.scope.launch { log(number, who, "DECLINED, text failed") }
            return
        }
        waiting[key(number)] = Waiting(number, who, System.currentTimeMillis() + WAIT_MS)
        container.scope.launch { log(number, who, "TEXTED, waiting for reply") }
        report("Declined $who and texted them asking what it's about. I'll read you their reply when it comes.")
    }

    /** Called for every captured notification: picks out a reply from someone Marx texted. */
    fun onMessageNotification(n: NotificationEntity) {
        if (waiting.isEmpty() || n.isGroup) return
        val now = System.currentTimeMillis()
        waiting.entries.removeIf { it.value.until < now }
        val from = listOfNotNull(n.sender, n.title, n.conversation).filter { it.isNotBlank() }
        val match = waiting.values.firstOrNull { w -> from.any { f -> f.equals(w.who, ignoreCase = true) || (key(f).length >= 7 && key(f) == key(w.number)) } }
            ?: return
        if (n.text.isBlank()) return
        waiting.remove(key(match.number))
        container.scope.launch {
            val note = summarize(match.who, match.number, n.text)
            log(match.number, match.who, "MESSAGE_TAKEN", note)
            report(note, title = "Message from ${match.who}")
            container.voice.announce("Message from ${match.who}. $note", listenAfter = false)
        }
    }

    /** Turns what the caller wrote into a short note, using the chosen AI (or their words if it's unavailable). */
    private suspend fun summarize(who: String, number: String, reply: String): String {
        val fallback = "They wrote: \"${reply.take(300)}\""
        val req = com.jarvis.assistant.llm.LlmRequest(
            system = "You write the short note a personal assistant leaves for its owner after taking a message from someone who called. " +
                "Use only what the caller wrote; never invent details. Say who it is (their name if they gave it), what it's about, " +
                "and any request, time or number they mentioned. One to three short sentences, plain spoken English, no lists, no preamble.",
            history = listOf(com.jarvis.assistant.llm.UserMessage(
                "Caller ID: $who${if (number != who) " ($number)" else ""}\nTheir text reply: $reply")),
            tools = emptyList(),
            maxTokens = 300,
        )
        return runCatching { withTimeout(20_000) { container.providers.active().complete(req) {} }.message.text.trim() }
            .getOrNull()?.takeIf { it.isNotBlank() } ?: fallback
    }

    private fun key(s: String) = s.filter { it.isDigit() }.takeLast(10)

    private fun report(text: String, title: String = "Marx") = container.notifier.postRoutineResult(text, title)

    private suspend fun log(number: String, who: String, action: String, note: String = "button") {
        container.db.callEvents().insert(CallEventEntity(number = number, name = who, action = action, ruleName = null, note = note))
    }

    private fun ensureChannel() {
        ctx.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Incoming calls", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "\"Marx takes a message\" buttons while your phone rings"
            },
        )
    }

    companion object {
        private const val TAG = "JarvisCallAssist"
        private const val CHANNEL = "incoming_calls"
        private const val NOTIFICATION_ID = 4242
        /** How long Marx watches for the caller's reply. */
        private const val WAIT_MS = 30 * 60_000L
        const val ACTION_MESSAGE = "com.jarvis.assistant.TAKE_MESSAGE"
        const val ACTION_DECLINE = "com.jarvis.assistant.DECLINE_CALL"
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
        when (intent.action) {
            CallAssistant.ACTION_MESSAGE -> c.callAssistant.takeMessage(number, who)
            CallAssistant.ACTION_DECLINE -> c.callAssistant.decline(number, who)
        }
    }
}
