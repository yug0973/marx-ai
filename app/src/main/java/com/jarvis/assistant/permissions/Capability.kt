package com.jarvis.assistant.permissions

import android.Manifest
import android.app.NotificationManager
import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.jarvis.assistant.service.JarvisAccessibilityService
import com.jarvis.assistant.service.JarvisNotificationListener

enum class CapabilityKind { RUNTIME, SPECIAL, ROLE }

enum class Capability(
    val title: String,
    val why: String,
    val kind: CapabilityKind,
    val runtimePermissions: List<String> = emptyList(),
) {
    MICROPHONE("Microphone", "Hear \"Hey Jarvis\" and your commands.", CapabilityKind.RUNTIME, listOf(Manifest.permission.RECORD_AUDIO)),
    NOTIFICATIONS_POST("Show notifications", "Required for the listening indicator and reminders.", CapabilityKind.RUNTIME,
        if (Build.VERSION.SDK_INT >= 33) listOf(Manifest.permission.POST_NOTIFICATIONS) else emptyList()),
    CONTACTS("Contacts", "Find people by name: \"message Rahul\".", CapabilityKind.RUNTIME, listOf(Manifest.permission.READ_CONTACTS)),
    PHONE_CALLS("Make calls", "Place calls you ask for.", CapabilityKind.RUNTIME, listOf(Manifest.permission.CALL_PHONE)),
    PHONE_STATE("Phone state & call log", "Know who is calling and find missed calls.", CapabilityKind.RUNTIME,
        listOf(Manifest.permission.READ_PHONE_STATE, Manifest.permission.READ_CALL_LOG)),
    ANSWER_CALLS("Answer & end calls", "Answer or hang up when you say so, or by your call rules.", CapabilityKind.RUNTIME,
        listOf(Manifest.permission.ANSWER_PHONE_CALLS)),
    SMS("Send SMS", "Send texts you confirm and callback messages for declined calls.", CapabilityKind.RUNTIME, listOf(Manifest.permission.SEND_SMS)),
    LOCATION("Location", "Share your location and give weather.", CapabilityKind.RUNTIME,
        listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)),
    CALENDAR("Calendar", "Read today's events and add ones you confirm.", CapabilityKind.RUNTIME,
        listOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)),
    BLUETOOTH("Nearby devices", "Ask Android to turn Bluetooth on.", CapabilityKind.RUNTIME,
        if (Build.VERSION.SDK_INT >= 31) listOf(Manifest.permission.BLUETOOTH_CONNECT) else emptyList()),
    NOTIFICATION_ACCESS("Notification access", "Read and reply to messages from notifications.", CapabilityKind.SPECIAL),
    ACCESSIBILITY("Accessibility service", "Press buttons in other apps (e.g. WhatsApp Send) and read the screen.", CapabilityKind.SPECIAL),
    DND_ACCESS("Do Not Disturb access", "Meeting, driving and focus modes.", CapabilityKind.SPECIAL),
    WRITE_SETTINGS("Modify system settings", "Change screen brightness.", CapabilityKind.SPECIAL),
    BATTERY_UNRESTRICTED("Unrestricted battery", "Keep the wake word alive in the background.", CapabilityKind.SPECIAL),
    CALL_SCREENING_ROLE("Call screening", "Apply your call rules to incoming calls.", CapabilityKind.ROLE),
    DIALER_ROLE("Default phone app (optional)", "Most reliable answer/reject/hang-up. Replaces your dialer.", CapabilityKind.ROLE),
}

class CapabilityChecker(private val context: Context) {

    fun has(c: Capability): Boolean = when (c.kind) {
        CapabilityKind.RUNTIME -> c.runtimePermissions.all {
            ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
        }
        CapabilityKind.SPECIAL -> when (c) {
            Capability.NOTIFICATION_ACCESS -> enabledListener()
            Capability.ACCESSIBILITY -> accessibilityEnabled()
            Capability.DND_ACCESS -> context.getSystemService(NotificationManager::class.java).isNotificationPolicyAccessGranted
            Capability.WRITE_SETTINGS -> Settings.System.canWrite(context)
            Capability.BATTERY_UNRESTRICTED -> context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)
            else -> false
        }
        CapabilityKind.ROLE -> {
            val rm = context.getSystemService(RoleManager::class.java)
            when (c) {
                Capability.CALL_SCREENING_ROLE -> rm.isRoleHeld(RoleManager.ROLE_CALL_SCREENING)
                Capability.DIALER_ROLE -> rm.isRoleHeld(RoleManager.ROLE_DIALER)
                else -> false
            }
        }
    }

    private fun enabledListener(): Boolean {
        val flat = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners") ?: return false
        val me = ComponentName(context, JarvisNotificationListener::class.java)
        return flat.split(':').any { ComponentName.unflattenFromString(it) == me }
    }

    private fun accessibilityEnabled(): Boolean {
        val flat = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        val me = ComponentName(context, JarvisAccessibilityService::class.java)
        return flat.split(':').any { ComponentName.unflattenFromString(it) == me }
    }

    /** Intent that takes the user to the system screen where a SPECIAL/ROLE capability is granted. */
    fun grantIntent(c: Capability): Intent? = when (c) {
        Capability.NOTIFICATION_ACCESS -> Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
        Capability.ACCESSIBILITY -> Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
        Capability.DND_ACCESS -> Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
        Capability.WRITE_SETTINGS -> Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${context.packageName}"))
        Capability.BATTERY_UNRESTRICTED -> Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}"))
        Capability.CALL_SCREENING_ROLE -> context.getSystemService(RoleManager::class.java).createRequestRoleIntent(RoleManager.ROLE_CALL_SCREENING)
        Capability.DIALER_ROLE -> context.getSystemService(RoleManager::class.java).createRequestRoleIntent(RoleManager.ROLE_DIALER)
        else -> null
    }
}
