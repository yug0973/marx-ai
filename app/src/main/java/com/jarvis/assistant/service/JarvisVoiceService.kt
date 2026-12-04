package com.jarvis.assistant.service

import android.app.Notification
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.jarvis.assistant.JarvisApp
import com.jarvis.assistant.R
import com.jarvis.assistant.agent.AssistantPhase
import com.jarvis.assistant.automation.Notifier
import com.jarvis.assistant.data.SecureStore
import com.jarvis.assistant.telecom.CallStateMonitor
import com.jarvis.assistant.ui.MainActivity
import com.jarvis.assistant.voice.PorcupineWakeWord
import com.jarvis.assistant.voice.SherpaWakeWord
import kotlinx.coroutines.launch

/**
 * Foreground service (type=microphone) that keeps "Hey Marx" available with the app closed.
 *
 * Battery/lifecycle strategy:
 *  - Only the tiny Porcupine engine runs continuously; the speech recognizer and LLM only run after detection.
 *  - The persistent notification (required) doubles as the "Marx can hear you" indicator, alongside Android's own mic dot.
 *  - Must be started while Marx is visible (Android 14+ rule for microphone services); after a reboot the user taps a notification.
 *  - Optional: pause while the screen is off. The user is asked to exempt Marx from battery optimisation so the OS doesn't kill it.
 */
class JarvisVoiceService : LifecycleService() {
    private lateinit var callMonitor: CallStateMonitor
    private var started = false
    private val container get() = (application as JarvisApp).container

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (!container.settings.current.pauseWakeWordWhenScreenOff) return
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> container.voice.attachWakeWord(null)
                Intent.ACTION_SCREEN_ON -> startWakeWord()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        callMonitor = CallStateMonitor(this, container)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent?.action == ACTION_STOP) { stopSelf(); return START_NOT_STICKY }
        try {
            ServiceCompat.startForeground(
                this, Notifier.LISTEN_ID, notification(container.agent.phase.value),
                if (Build.VERSION.SDK_INT >= 30) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0,
            )
        } catch (e: Exception) {
            // ForegroundServiceStartNotAllowedException / missing mic permission.
            Log.w(TAG, "Cannot start microphone service now", e)
            container.notifier.postResumeWakeWord()
            stopSelf(); return START_NOT_STICKY
        }
        if (started) { startWakeWord(); return START_STICKY } // settings or key changed: re-evaluate the engine
        started = true
        startWakeWord()
        callMonitor.start()
        ContextCompat.registerReceiver(this, screenReceiver, IntentFilter().apply { addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_SCREEN_ON) }, ContextCompat.RECEIVER_NOT_EXPORTED)
        lifecycleScope.launch {
            container.agent.phase.collect { p ->
                val canNotify = Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(
                    this@JarvisVoiceService, android.Manifest.permission.POST_NOTIFICATIONS,
                ) == android.content.pm.PackageManager.PERMISSION_GRANTED
                if (canNotify) runCatching { NotificationManagerCompat.from(this@JarvisVoiceService).notify(Notifier.LISTEN_ID, notification(p)) }
            }
        }
        return START_STICKY
    }

    private fun startWakeWord() {
        if (!container.settings.current.wakeWordEnabled) { container.voice.attachWakeWord(null); return }
        val key = container.secrets.get(SecureStore.PICOVOICE)
        val onError: (String) -> Unit = { msg -> Log.w(TAG, "wake word: $msg"); container.voice.reportWakeWordProblem(msg) }
        // Picovoice when a key and a custom "Hey Marx" model are present; otherwise the built-in detector.
        val engine = if (!key.isNullOrBlank() && PorcupineWakeWord.hasCustomModel(this)) {
            PorcupineWakeWord(this, key, container.settings.current.wakeSensitivity, onDetected = { container.voice.onWakeWord() }, onError = onError)
        } else {
            SherpaWakeWord(this, container.settings.current.wakeSensitivity, onDetected = { container.voice.onWakeWord() }, onError = onError)
        }
        container.voice.attachWakeWord(engine)
    }

    private fun notification(phase: AssistantPhase): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val talk = PendingIntent.getActivity(this, 1, Intent(this, MainActivity::class.java).setAction(MainActivity.ACTION_LISTEN), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 2, Intent(this, JarvisVoiceService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        val text = when (phase) {
            is AssistantPhase.Listening -> "Listening…"
            is AssistantPhase.AwaitingConfirmation -> phase.prompt
            is AssistantPhase.Executing -> phase.action
            AssistantPhase.Thinking -> "Thinking…"
            is AssistantPhase.Speaking -> "Speaking"
            else -> when {
                !container.settings.current.wakeWordEnabled -> "Tap Talk to speak. Turn on \"Hey Marx\" in Settings."
                container.secrets.has(SecureStore.PICOVOICE) -> "Listening for \"Hey Marx\". Audio stays on this phone until you say it."
                                else -> "Listening for \"Hey Marx\" on this phone. Audio stays on this phone until you say it."
            }
        }
        return NotificationCompat.Builder(this, Notifier.CH_LISTEN)
            .setSmallIcon(R.drawable.ic_jarvis)
            .setContentTitle("Marx")
            .setContentText(text)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(open)
            .addAction(0, "Talk", talk)
            .addAction(0, "Turn off", stop)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    override fun onDestroy() {
        container.voice.attachWakeWord(null)
        callMonitor.stop()
        runCatching { unregisterReceiver(screenReceiver) }
        super.onDestroy()
    }

    companion object {
        private const val TAG = "JarvisVoiceService"
        const val ACTION_STOP = "com.jarvis.STOP"
        fun start(context: Context) = ContextCompat.startForegroundService(context, Intent(context, JarvisVoiceService::class.java))
        fun stop(context: Context) = context.startService(Intent(context, JarvisVoiceService::class.java).setAction(ACTION_STOP))
    }
}
