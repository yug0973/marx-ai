package com.jarvis.assistant.service

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.service.quicksettings.TileService
import com.jarvis.assistant.JarvisApp
import com.jarvis.assistant.ui.MainActivity

/** Quick Settings tile: one tap to talk. */
class JarvisTileService : TileService() {
    override fun onClick() {
        val i = Intent(this, MainActivity::class.java).setAction(MainActivity.ACTION_LISTEN).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34) startActivityAndCollapse(PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_IMMUTABLE))
        else @Suppress("DEPRECATION", "StartActivityAndCollapseDeprecated") startActivityAndCollapse(i)
    }
}

/**
 * Android 14+ doesn't allow a microphone foreground service to start from the background
 * (including at boot), so after a reboot we ask the user to tap once instead.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val c = (context.applicationContext as JarvisApp).container
        if (c.settings.current.wakeWordEnabled) c.notifier.postResumeWakeWord()
    }
}
