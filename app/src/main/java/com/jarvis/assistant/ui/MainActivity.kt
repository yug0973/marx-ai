package com.jarvis.assistant.ui

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Phone
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.jarvis.assistant.JarvisApp
import com.jarvis.assistant.service.JarvisVoiceService
import com.jarvis.assistant.ui.screens.ActivityScreen
import com.jarvis.assistant.ui.screens.AutomationsScreen
import com.jarvis.assistant.ui.screens.CallsScreen
import com.jarvis.assistant.ui.screens.ConversationScreen
import com.jarvis.assistant.ui.screens.DialerSheet
import com.jarvis.assistant.ui.screens.HomeScreen
import com.jarvis.assistant.ui.screens.PermissionsScreen
import com.jarvis.assistant.ui.screens.SettingsScreen
import com.jarvis.assistant.ui.theme.JarvisTheme
import com.jarvis.assistant.ui.theme.Palette

class MainActivity : ComponentActivity() {
    private val container get() = (application as JarvisApp).container
    private var dialNumber by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val factory = VmFactory(container)
        setContent {
            JarvisTheme {
                val essentials = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {}
                LaunchedEffect(Unit) {
                    val wanted = buildList {
                        add(Manifest.permission.RECORD_AUDIO)
                        if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
                    }.filter { checkSelfPermission(it) != android.content.pm.PackageManager.PERMISSION_GRANTED }
                    if (wanted.isNotEmpty()) essentials.launch(wanted.toTypedArray())
                }
                JarvisNav(factory)
                dialNumber?.let { DialerSheet(it, onCall = { n -> container.callController.placeCall(n); dialNumber = null }, onDismiss = { dialNumber = null }) }
            }
        }
        handle(intent)
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); handle(intent) }

    override fun onResume() {
        super.onResume()
        // The microphone service may only start while we're visible (Android 14+).
        if (container.settings.current.wakeWordEnabled) JarvisVoiceService.start(this)
    }

    private fun handle(intent: Intent?) {
        when (intent?.action) {
            ACTION_LISTEN, Intent.ACTION_ASSIST -> container.voice.startListening(fromWakeWord = true)
            Intent.ACTION_DIAL, Intent.ACTION_VIEW -> if (intent.data?.scheme == "tel" || intent.action == Intent.ACTION_DIAL) dialNumber = intent.data?.schemeSpecificPart.orEmpty()
        }
    }

    companion object { const val ACTION_LISTEN = "com.jarvis.LISTEN" }
}

private data class Tab(val route: String, val label: String, val icon: ImageVector)
private val tabs = listOf(
    Tab("home", "Marx", Icons.Outlined.AutoAwesome),
    Tab("chat", "Chat", Icons.Outlined.ChatBubbleOutline),
    Tab("automations", "Routines", Icons.Outlined.Schedule),
    Tab("calls", "Calls", Icons.Outlined.Phone),
    Tab("activity", "Activity", Icons.Outlined.History),
)

@Composable
private fun JarvisNav(factory: VmFactory) {
    val nav = rememberNavController()
    val entry by nav.currentBackStackEntryAsState()
    val route = entry?.destination?.route
    androidx.compose.material3.Scaffold(
        containerColor = Palette.Background,
        modifier = Modifier.systemBarsPadding(),
        bottomBar = {
            if (tabs.any { it.route == route }) NavigationBar(containerColor = Palette.Background, tonalElevation = androidx.compose.ui.unit.Dp(0f)) {
                tabs.forEach { t ->
                    NavigationBarItem(
                        selected = route == t.route,
                        onClick = { nav.navigate(t.route) { popUpTo(nav.graph.findStartDestination().id) { saveState = true }; launchSingleTop = true; restoreState = true } },
                        icon = { Icon(t.icon, t.label) },
                        label = { Text(t.label, style = MaterialTheme.typography.labelSmall) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = Palette.Brass, selectedTextColor = Palette.Brass, indicatorColor = Palette.Background,
                            unselectedIconColor = Palette.Faint, unselectedTextColor = Palette.Faint,
                        ),
                    )
                }
            }
        },
    ) { pad ->
        Box(Modifier.fillMaxSize().background(Palette.Background).padding(pad)) {
            NavHost(nav, startDestination = "home") {
                composable("home") { HomeScreen(viewModel(factory = factory), onPermissions = { nav.navigate("permissions") }, onSettings = { nav.navigate("settings") }) }
                composable("chat") { ConversationScreen(viewModel(factory = factory)) }
                composable("automations") { AutomationsScreen(viewModel(factory = factory)) }
                composable("calls") { CallsScreen(viewModel(factory = factory)) }
                composable("activity") { ActivityScreen(viewModel(factory = factory)) }
                composable("permissions") { PermissionsScreen(factory.container.capabilities) }
                composable("settings") { SettingsScreen(viewModel(factory = factory)) }
            }
        }
    }
}
