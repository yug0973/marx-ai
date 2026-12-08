package com.jarvis.assistant.service

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.jarvis.assistant.JarvisApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import com.jarvis.assistant.data.NotificationEntity
import java.util.concurrent.ConcurrentHashMap

/**
 * Captures notifications (with the user's Notification Access grant) so Marx can read,
 * summarise and prioritise them, and keeps each conversation's inline-reply action so
 * "reply to Priya …" can use WhatsApp's own supported reply mechanism.
 */
class JarvisNotificationListener : NotificationListenerService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onListenerConnected() { instance = this }
    override fun onListenerDisconnected() { if (instance === this) instance = null }
    override fun onDestroy() { scope.cancel(); if (instance === this) instance = null; super.onDestroy() }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName == packageName) return
        val n = sbn.notification
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        if (n.flags and Notification.FLAG_ONGOING_EVENT != 0 && n.category != Notification.CATEGORY_CALL) return
        val extras = n.extras
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val conversationTitle = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()
        val isGroup = extras.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION, conversationTitle != null)
        val last = lastMessage(extras)
        val text = last?.second ?: (extras.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: extras.getCharSequence(Notification.EXTRA_TEXT))?.toString().orEmpty()
        if (title.isBlank() && text.isBlank()) return

        val reply = n.actions?.firstOrNull { a -> a.remoteInputs?.any { it.allowFreeFormInput } == true }
        val conversation = conversationTitle ?: title
        if (reply != null) replyActions[conversationKey(sbn.packageName, conversation)] = reply

        val appLabel = runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(sbn.packageName, 0)).toString() }.getOrDefault(sbn.packageName)
        val entity = NotificationEntity(
            key = sbn.key,
            packageName = sbn.packageName,
            appLabel = appLabel,
            title = title,
            text = text.take(1000),
            conversation = conversation,
            sender = last?.first ?: title,
            isGroup = isGroup,
            postedAt = sbn.postTime,
            canReply = reply != null,
            priority = NotificationPriority.score(sbn.packageName, n, text),
        )
        scope.launch {
            val container = (application as JarvisApp).container
            container.callAssistant.onMessageNotification(entity) // a reply from a caller Marx texted?
            val db = container.db.notifications()
            db.upsert(entity)
            db.prune(System.currentTimeMillis() - 3 * 24 * 3600_000L)
        }
    }

    private fun lastMessage(extras: Bundle): Pair<String?, String>? {
        val msgs = if (Build.VERSION.SDK_INT >= 33) extras.getParcelableArray(Notification.EXTRA_MESSAGES, android.os.Parcelable::class.java)
        else @Suppress("DEPRECATION") extras.getParcelableArray(Notification.EXTRA_MESSAGES)
        val arr = msgs ?: return null
        if (Build.VERSION.SDK_INT >= 30) {
            val m = Notification.MessagingStyle.Message.getMessagesFromBundleArray(arr).lastOrNull() ?: return null
            return (m.senderPerson?.name?.toString()) to (m.text?.toString() ?: return null)
        }
        // API 29: the public parser does not exist yet; read the documented bundle keys directly.
        val b = arr.lastOrNull() as? Bundle ?: return null
        val text = b.getCharSequence("text")?.toString() ?: return null
        @Suppress("DEPRECATION")
        val sender = (b.getParcelable("sender_person") as? android.app.Person)?.name?.toString() ?: b.getCharSequence("sender")?.toString()
        return sender to text
    }

    /** Sends [text] through the app's own inline-reply action. Returns false if none is available. */
    fun reply(pkg: String, conversation: String, text: String): Boolean {
        val action = replyActions[conversationKey(pkg, conversation)]
            ?: replyActions.entries.firstOrNull { it.key.startsWith("$pkg|") && it.key.substringAfter('|').contains(conversation.lowercase()) }?.value
            ?: return false
        val inputs = action.remoteInputs ?: return false
        val intent = Intent()
        val results = Bundle().apply { inputs.forEach { putCharSequence(it.resultKey, text) } }
        RemoteInput.addResultsToIntent(inputs, intent, results)
        return try { action.actionIntent.send(this, 0, intent); true } catch (e: PendingIntent.CanceledException) { false }
    }

    fun replyableConversations(pkg: String): List<String> =
        replyActions.keys.filter { it.startsWith("$pkg|") }.map { it.substringAfter('|') }

    companion object {
        @Volatile var instance: JarvisNotificationListener? = null
            private set
        private val replyActions = ConcurrentHashMap<String, Notification.Action>()
        private fun conversationKey(pkg: String, conversation: String) = "$pkg|${conversation.lowercase()}"
    }
}

/** Simple, explainable importance score used to sort notifications for summaries. */
object NotificationPriority {
    private val messaging = setOf("com.whatsapp", "com.whatsapp.w4b", "com.google.android.apps.messaging", "org.telegram.messenger", "com.google.android.gm")
    private val urgentWords = Regex("(?i)\\b(urgent|asap|emergency|call me|otp|deadline|today|important|jaldi|turant)\\b")

    fun score(pkg: String, n: Notification, text: String): Int {
        var s = 0
        if (pkg in messaging) s += 30
        if (n.category == Notification.CATEGORY_CALL || n.category == Notification.CATEGORY_MISSED_CALL) s += 40
        if (n.category == Notification.CATEGORY_EVENT || n.category == Notification.CATEGORY_REMINDER) s += 25
        if (n.category == Notification.CATEGORY_PROMO || n.category == Notification.CATEGORY_RECOMMENDATION) s -= 30
        if (urgentWords.containsMatchIn(text)) s += 25
        return s
    }
}
