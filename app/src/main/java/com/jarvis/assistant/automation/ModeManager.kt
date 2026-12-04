package com.jarvis.assistant.automation

import android.app.NotificationManager
import android.content.Context
import android.media.AudioManager
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.jarvis.assistant.agent.tools.ToolResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.TimeUnit

/**
 * Meeting / focus / sleep use Android's Do Not Disturb (interruption filter) – the supported
 * way to silence notifications system-wide. Which contacts break through is governed by the
 * user's DND priority settings. Driving mode changes Marx's own behaviour.
 */
class ModeManager(private val context: Context) {
    private val prefs = context.getSharedPreferences("jarvis_modes", Context.MODE_PRIVATE)
    private val _active = MutableStateFlow(prefs.getStringSet("active", emptySet())!!.toSet())
    val active: StateFlow<Set<String>> = _active

    fun set(mode: String, enabled: Boolean, durationMinutes: Int?): ToolResult {
        val nm = context.getSystemService(NotificationManager::class.java)
        val usesDnd = mode != "driving"
        if (usesDnd && !nm.isNotificationPolicyAccessGranted) {
            return ToolResult.denied("Needs Do Not Disturb access. The user can grant it on the Permissions screen.")
        }
        val next = if (enabled) _active.value + mode else _active.value - mode
        if (usesDnd) {
            if (enabled && prefs.getInt("prev_filter", -1) == -1) prefs.edit().putInt("prev_filter", nm.currentInterruptionFilter).apply()
            val filter = when {
                next.contains("sleep") -> NotificationManager.INTERRUPTION_FILTER_ALARMS
                next.contains("meeting") || next.contains("focus") -> NotificationManager.INTERRUPTION_FILTER_PRIORITY
                else -> prefs.getInt("prev_filter", NotificationManager.INTERRUPTION_FILTER_ALL).also { prefs.edit().remove("prev_filter").apply() }
            }
            nm.setInterruptionFilter(filter)
            if (mode == "meeting" && enabled) runCatching { context.getSystemService(AudioManager::class.java).ringerMode = AudioManager.RINGER_MODE_VIBRATE }
        }
        _active.value = next
        prefs.edit().putStringSet("active", next).apply()

        val wm = WorkManager.getInstance(context)
        if (enabled && durationMinutes != null) {
            wm.enqueueUniqueWork("mode_end_$mode", ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<ModeEndWorker>().setInitialDelay(durationMinutes.toLong(), TimeUnit.MINUTES).setInputData(workDataOf("mode" to mode)).build())
        } else if (!enabled) wm.cancelUniqueWork("mode_end_$mode")

        if (usesDnd) {
            val expected = nm.currentInterruptionFilter
            val ok = if (enabled) expected != NotificationManager.INTERRUPTION_FILTER_ALL else true
            if (!ok) return ToolResult.unverified("Requested $mode mode but Do Not Disturb didn't change.")
        }
        val dur = if (enabled && durationMinutes != null) " for $durationMinutes minutes" else ""
        return ToolResult.verified("${mode.replaceFirstChar { it.uppercase() }} mode ${if (enabled) "on$dur" else "off"}.")
    }
}
