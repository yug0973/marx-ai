package com.jarvis.assistant.automation

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.jarvis.assistant.R
import com.jarvis.assistant.ui.MainActivity

class Notifier(private val context: Context) {
    init {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannels(
            listOf(
                NotificationChannel(CH_LISTEN, "Listening status", NotificationManager.IMPORTANCE_LOW).apply { description = "Shown while Marx can hear \"Hey Marx\"" },
                NotificationChannel(CH_REMINDERS, "Reminders", NotificationManager.IMPORTANCE_HIGH),
                NotificationChannel(CH_CONFIRM, "Confirmations", NotificationManager.IMPORTANCE_HIGH).apply { description = "Routines asking before they contact someone" },
                NotificationChannel(CH_ROUTINES, "Routine results", NotificationManager.IMPORTANCE_DEFAULT),
            )
        )
    }

    private fun allowed() = ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED ||
        android.os.Build.VERSION.SDK_INT < 33

    private fun openApp(): PendingIntent = PendingIntent.getActivity(
        context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE,
    )

    @Suppress("MissingPermission")
    fun postReminder(id: Long, text: String) {
        if (!allowed()) return
        NotificationManagerCompat.from(context).notify(
            (1000 + id).toInt(),
            NotificationCompat.Builder(context, CH_REMINDERS).setSmallIcon(R.drawable.ic_jarvis).setContentTitle("Reminder")
                .setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setCategory(NotificationCompat.CATEGORY_REMINDER).setContentIntent(openApp()).setAutoCancel(true).build(),
        )
    }

    @Suppress("MissingPermission")
    fun postConfirmationRequest(prompt: String) {
        if (!allowed()) return
        fun action(confirm: Boolean) = PendingIntent.getBroadcast(
            context, if (confirm) 1 else 2,
            Intent(context, ConfirmationReceiver::class.java).putExtra(ConfirmationReceiver.EXTRA_CONFIRM, confirm),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        NotificationManagerCompat.from(context).notify(
            CONFIRM_ID,
            NotificationCompat.Builder(context, CH_CONFIRM).setSmallIcon(R.drawable.ic_jarvis).setContentTitle("Marx needs your OK")
                .setContentText(prompt).setStyle(NotificationCompat.BigTextStyle().bigText(prompt))
                .addAction(0, "Confirm", action(true)).addAction(0, "Cancel", action(false))
                .setContentIntent(openApp()).setAutoCancel(true).build(),
        )
    }

    fun cancelConfirmation() = NotificationManagerCompat.from(context).cancel(CONFIRM_ID)

    @Suppress("MissingPermission")
    fun postRoutineResult(text: String) {
        if (!allowed()) return
        NotificationManagerCompat.from(context).notify(
            ROUTINE_ID,
            NotificationCompat.Builder(context, CH_ROUTINES).setSmallIcon(R.drawable.ic_jarvis).setContentTitle("Marx")
                .setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text)).setContentIntent(openApp()).setAutoCancel(true).build(),
        )
    }

    @Suppress("MissingPermission")
    fun postResumeWakeWord() {
        if (!allowed()) return
        NotificationManagerCompat.from(context).notify(
            RESUME_ID,
            NotificationCompat.Builder(context, CH_LISTEN).setSmallIcon(R.drawable.ic_jarvis).setContentTitle("Tap to turn on \"Hey Marx\"")
                .setContentText("Android requires the app to be opened once after a restart before it can use the microphone.")
                .setContentIntent(openApp()).setAutoCancel(true).build(),
        )
    }

    companion object {
        const val CH_LISTEN = "listening"; const val CH_REMINDERS = "reminders"; const val CH_CONFIRM = "confirm"; const val CH_ROUTINES = "routines"
        const val LISTEN_ID = 1; const val CONFIRM_ID = 2; const val ROUTINE_ID = 3; const val RESUME_ID = 4
    }
}
