package com.jarvis.assistant.agent.tools.impl

import android.app.AlarmManager
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.provider.AlarmClock
import android.provider.Settings
import com.jarvis.assistant.agent.tools.Risk
import com.jarvis.assistant.agent.tools.SimpleTool
import com.jarvis.assistant.agent.tools.Tool
import com.jarvis.assistant.agent.tools.ToolResult
import com.jarvis.assistant.agent.tools.spec
import com.jarvis.assistant.device.ContactResolver
import com.jarvis.assistant.permissions.Capability
import com.jarvis.assistant.service.JarvisAccessibilityService
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.ZoneId

object DeviceTools {
    fun all(): List<Tool> = listOf(alarmSet, timerSet, appOpen, youtubePlay, mapsNavigate, settingsOpen, connectivity, flashlight, volume, brightness, modeSet)

    private suspend fun foregroundIs(pkg: String, ms: Long = 3000): Boolean {
        val a = JarvisAccessibilityService.instance ?: return false
        return a.waitForPackage(pkg, ms)
    }

    val alarmSet = SimpleTool(
        spec("alarm_set", "Setting alarm", "Set an alarm in the Clock app.", Risk.LOW) {
            int("hour", "Hour, 0-23", 0, 23); int("minute", "Minute", 0, 59)
            text("label", "Optional label", required = false, maxLength = 60)
            list("days", "Optional repeat days: mon,tue,wed,thu,fri,sat,sun", required = false, maxItems = 7)
        }
    ) { a, ctx ->
        val h = a.int("hour")!!.toInt(); val m = a.int("minute")!!.toInt()
        val dayMap = mapOf("sun" to 1, "mon" to 2, "tue" to 3, "wed" to 4, "thu" to 5, "fri" to 6, "sat" to 7)
        val days = a.list("days").mapNotNull { dayMap[it.lowercase().take(3)] }
        val i = Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, h).putExtra(AlarmClock.EXTRA_MINUTES, m)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        a.str("label")?.let { i.putExtra(AlarmClock.EXTRA_MESSAGE, it) }
        if (days.isNotEmpty()) i.putIntegerArrayListExtra(AlarmClock.EXTRA_DAYS, ArrayList(days))
        runCatching { ctx.app.startNewTask(i) }.onFailure { return@SimpleTool ToolResult.failed("No clock app can set alarms.") }
        // Verify: Android exposes the next scheduled alarm clock.
        val label = "%02d:%02d".format(java.util.Locale.US, h, m)
        repeat(10) {
            delay(300)
            val next = ctx.app.getSystemService(AlarmManager::class.java).nextAlarmClock ?: return@repeat
            val t = Instant.ofEpochMilli(next.triggerTime).atZone(ZoneId.systemDefault())
            if (t.hour == h && t.minute == m) return@SimpleTool ToolResult.verified("Alarm set for $label.")
        }
        ToolResult.unverified("Asked the Clock app to set an alarm for $label. It isn't the next alarm, so I couldn't double-check it.")
    }

    val timerSet = SimpleTool(
        spec("timer_set", "Starting timer", "Start a countdown timer in the Clock app.", Risk.LOW) {
            int("seconds", "Duration in seconds", 1, 86_400)
            text("label", "Optional label", required = false, maxLength = 60)
        }
    ) { a, ctx ->
        val i = Intent(AlarmClock.ACTION_SET_TIMER).putExtra(AlarmClock.EXTRA_LENGTH, a.int("seconds")!!.toInt()).putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        a.str("label")?.let { i.putExtra(AlarmClock.EXTRA_MESSAGE, it) }
        runCatching { ctx.app.startNewTask(i) }.fold({ ToolResult.unverified("Started a timer in the Clock app (Android doesn't let apps read timers back).") }, { ToolResult.failed("No clock app supports timers.") })
    }

    val appOpen = SimpleTool(
        spec("app_open", "Opening app", "Open an installed app by name.", Risk.LOW) { text("name", "App name, e.g. YouTube, Spotify, Camera", maxLength = 60) }
    ) { a, ctx ->
        val pm = ctx.app.packageManager
        val launchables = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        val best = launchables.map { it to ContactResolver.score(a.requireStr("name"), it.loadLabel(pm).toString()) }
            .filter { it.second > 0.6 }.maxByOrNull { it.second }
            ?: return@SimpleTool ToolResult.failed("No installed app called \"${a.requireStr("name")}\".")
        val pkg = best.first.activityInfo.packageName
        val label = best.first.loadLabel(pm)
        ctx.app.startNewTask(pm.getLaunchIntentForPackage(pkg) ?: return@SimpleTool ToolResult.failed("$label can't be opened."))
        if (!foregroundIs(pkg)) return@SimpleTool ToolResult.unverified("Asked Android to open $label.")
        // Hand the model the app's first screen so it can carry on without an extra screen_read.
        ScreenTools.screenAfterOpening("Opened $label.") ?: ToolResult.verified("Opened $label.")
    }

    val youtubePlay = SimpleTool(
        spec(
            "youtube_play", "Opening YouTube",
            "Search YouTube for a video, song or playlist (or open a YouTube URL). For the user's favourite playlist, use the name or link they saved in memory.",
            Risk.LOW,
        ) { text("query", "Search terms or a youtube.com / youtu.be link", maxLength = 200) }
    ) { a, ctx ->
        val q = a.requireStr("query")
        val pkg = "com.google.android.youtube"
        val intent = if (q.startsWith("https://www.youtube.com/") || q.startsWith("https://youtu.be/") || q.startsWith("https://music.youtube.com/"))
            Intent(Intent.ACTION_VIEW, Uri.parse(q))
        else Intent(Intent.ACTION_SEARCH).setPackage(pkg).putExtra("query", q)
        runCatching { ctx.app.startNewTask(intent) }.onFailure {
            ctx.app.startNewTask(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=${Uri.encode(q)}")))
        }
        if (intent.action == Intent.ACTION_VIEW) ToolResult.unverified("Opened the YouTube link.")
        else ToolResult.unverified("Opened YouTube search results for \"$q\". The user picks what to play (YouTube has no public 'play' intent).")
    }

    val mapsNavigate = SimpleTool(
        spec("maps_navigate", "Starting navigation", "Start Google Maps turn-by-turn navigation. Use the saved home address for 'home'.", Risk.LOW) {
            text("destination", "Address or place name", maxLength = 200)
            choice("mode", "Travel mode", listOf("drive", "walk", "bike", "two_wheeler", "transit"), required = false)
        }
    ) { a, ctx ->
        var dest = a.requireStr("destination")
        if (dest.equals("home", true) || dest.equals("ghar", true)) {
            dest = ctx.container.settings.current.homeAddress.ifBlank { return@SimpleTool ToolResult.needsInput("No home address is saved. Ask for it and save it in Settings.") }
        }
        val mode = a.str("mode") ?: "drive"
        val uri = if (mode == "transit") Uri.parse("https://www.google.com/maps/dir/?api=1&destination=${Uri.encode(dest)}&travelmode=transit")
        else Uri.parse("google.navigation:q=${Uri.encode(dest)}&mode=${mapOf("drive" to "d", "walk" to "w", "bike" to "b", "two_wheeler" to "l")[mode]}")
        val i = Intent(Intent.ACTION_VIEW, uri).setPackage("com.google.android.apps.maps")
        runCatching { ctx.app.startNewTask(i) }.onFailure { return@SimpleTool ToolResult.failed("Google Maps isn't installed.") }
        if (foregroundIs("com.google.android.apps.maps")) ToolResult.verified("Navigation to $dest started in Google Maps.") else ToolResult.unverified("Asked Google Maps to navigate to $dest.")
    }

    private val settingsPages = mapOf(
        "main" to Settings.ACTION_SETTINGS, "wifi" to Settings.ACTION_WIFI_SETTINGS, "bluetooth" to Settings.ACTION_BLUETOOTH_SETTINGS,
        "display" to Settings.ACTION_DISPLAY_SETTINGS, "sound" to Settings.ACTION_SOUND_SETTINGS, "battery" to Intent.ACTION_POWER_USAGE_SUMMARY,
        "apps" to Settings.ACTION_APPLICATION_SETTINGS, "location" to Settings.ACTION_LOCATION_SOURCE_SETTINGS,
        "accessibility" to Settings.ACTION_ACCESSIBILITY_SETTINGS, "do_not_disturb" to Settings.ACTION_ZEN_MODE_PRIORITY_SETTINGS,
        "mobile_data" to Settings.ACTION_DATA_ROAMING_SETTINGS, "airplane" to Settings.ACTION_AIRPLANE_MODE_SETTINGS,
        "nfc" to Settings.ACTION_NFC_SETTINGS, "date_time" to Settings.ACTION_DATE_SETTINGS, "security" to Settings.ACTION_SECURITY_SETTINGS,
        "notifications" to (if (android.os.Build.VERSION.SDK_INT >= 33) Settings.ACTION_ALL_APPS_NOTIFICATION_SETTINGS else Settings.ACTION_SETTINGS), "hotspot" to "android.settings.TETHER_SETTINGS",
    )

    val settingsOpen = SimpleTool(
        spec("settings_open", "Opening settings", "Open a system Settings page.", Risk.LOW) { choice("page", "Which page", settingsPages.keys.toList()) }
    ) { a, ctx ->
        runCatching { ctx.app.startNewTask(Intent(settingsPages.getValue(a.requireStr("page")))) }
            .fold({ ToolResult.unverified("Opened ${a.requireStr("page").replace('_', ' ')} settings.") }, { ToolResult.failed("That settings page isn't available on this phone.") })
    }

    val connectivity = SimpleTool(
        spec(
            "connectivity_toggle", "Changing connectivity",
            "Turn Wi-Fi, Bluetooth, mobile data, NFC or airplane mode on/off. Android doesn't let normal apps flip these silently, so this shows the system's own panel or prompt for a one-tap confirmation.",
            Risk.LOW,
        ) {
            choice("target", "What to change", listOf("wifi", "bluetooth", "mobile_data", "nfc", "airplane", "internet"))
            choice("state", "on or off", listOf("on", "off"), required = false)
        }
    ) { a, ctx ->
        val target = a.requireStr("target"); val on = a.str("state") != "off"
        if (target == "bluetooth") {
            val adapter = ctx.app.getSystemService(android.bluetooth.BluetoothManager::class.java)?.adapter
                ?: return@SimpleTool ToolResult.failed("This phone has no Bluetooth.")
            if (adapter.isEnabled == on) return@SimpleTool ToolResult.verified("Bluetooth is already ${if (on) "on" else "off"}.")
            if (on && ctx.container.capabilities.has(Capability.BLUETOOTH)) {
                ctx.app.startNewTask(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
                return@SimpleTool ToolResult.unverified("Android is asking the user to allow turning Bluetooth on. One tap on Allow.")
            }
            ctx.app.startNewTask(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
            return@SimpleTool ToolResult.unverified("Opened Bluetooth settings; the user needs to flip the switch (Android blocks apps from turning Bluetooth ${if (on) "on" else "off"} directly).")
        }
        val action = when (target) {
            "wifi" -> Settings.Panel.ACTION_WIFI
            "nfc" -> Settings.Panel.ACTION_NFC
            "internet", "mobile_data" -> Settings.Panel.ACTION_INTERNET_CONNECTIVITY
            else -> Settings.ACTION_AIRPLANE_MODE_SETTINGS
        }
        ctx.app.startNewTask(Intent(action))
        ToolResult.unverified("Opened the ${target.replace('_', ' ')} panel; the user taps the switch to turn it ${if (on) "on" else "off"} (Android doesn't allow apps to change it directly).")
    }

    val flashlight = SimpleTool(
        spec("flashlight_set", "Switching flashlight", "Turn the flashlight on or off.", Risk.LOW) { bool("on", "true = on") }
    ) { a, ctx ->
        val cm = ctx.app.getSystemService(CameraManager::class.java)
        val id = cm.cameraIdList.firstOrNull { cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }
            ?: return@SimpleTool ToolResult.failed("This phone has no flashlight.")
        cm.setTorchMode(id, a.bool("on")!!)
        ToolResult.verified("Flashlight ${if (a.bool("on")!!) "on" else "off"}.")
    }

    val volume = SimpleTool(
        spec("volume_set", "Adjusting volume", "Set or nudge a volume level.", Risk.LOW) {
            choice("stream", "Which volume", listOf("media", "ring", "alarm", "notification", "call"))
            int("level", "Target level in percent", 0, 100, required = false)
            choice("direction", "Instead of level: up, down, mute", listOf("up", "down", "mute"), required = false)
        }
    ) { a, ctx ->
        val am = ctx.app.getSystemService(AudioManager::class.java)
        val stream = when (a.requireStr("stream")) {
            "ring" -> AudioManager.STREAM_RING; "alarm" -> AudioManager.STREAM_ALARM; "notification" -> AudioManager.STREAM_NOTIFICATION
            "call" -> AudioManager.STREAM_VOICE_CALL; else -> AudioManager.STREAM_MUSIC
        }
        val max = am.getStreamMaxVolume(stream); val cur = am.getStreamVolume(stream)
        val target = when {
            a.int("level") != null -> (a.int("level")!! * max / 100.0).toInt()
            a.str("direction") == "up" -> cur + (max / 7).coerceAtLeast(1)
            a.str("direction") == "down" -> cur - (max / 7).coerceAtLeast(1)
            a.str("direction") == "mute" -> 0
            else -> return@SimpleTool ToolResult.needsInput("Ask whether to set a level or turn it up/down.")
        }.coerceIn(0, max)
        try { am.setStreamVolume(stream, target, AudioManager.FLAG_SHOW_UI) } catch (e: SecurityException) {
            return@SimpleTool ToolResult.failed("Do Not Disturb is blocking ring/notification volume changes.")
        }
        val now = am.getStreamVolume(stream)
        if (now == target) ToolResult.verified("${a.requireStr("stream").replaceFirstChar { it.uppercase() }} volume at ${now * 100 / max}%.")
        else ToolResult.unverified("Requested ${target * 100 / max}% but the volume is ${now * 100 / max}%.")
    }

    val brightness = SimpleTool(
        spec("brightness_set", "Adjusting brightness", "Set screen brightness (turns off auto-brightness).", Risk.LOW, Capability.WRITE_SETTINGS) {
            int("level", "Brightness percent", 1, 100)
        }
    ) { a, ctx ->
        val cr = ctx.app.contentResolver
        val v = (a.int("level")!! * 255 / 100).toInt().coerceIn(1, 255)
        Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
        Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS, v)
        if (Settings.System.getInt(cr, Settings.System.SCREEN_BRIGHTNESS, -1) == v) ToolResult.verified("Brightness set to ${a.int("level")}%.")
        else ToolResult.unverified("Requested ${a.int("level")}% brightness.")
    }

    val modeSet = SimpleTool(
        spec(
            "mode_set", "Changing mode",
            "Turn an assistant mode on/off. meeting = silence calls/notifications except starred contacts; focus = silence distractions; sleep = alarms only; driving = hands-free, short spoken replies, incoming calls announced.",
            Risk.LOW,
        ) {
            choice("mode", "Mode", listOf("meeting", "focus", "sleep", "driving"))
            bool("enabled", "true to start, false to end")
            int("duration_minutes", "Optional auto-end after this many minutes", 5, 720, required = false)
        }
    ) { a, ctx -> ctx.container.modes.set(a.requireStr("mode"), a.bool("enabled")!!, a.int("duration_minutes")?.toInt()) }
}
