package com.jarvis.assistant.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.jarvis.assistant.permissions.Capability
import com.jarvis.assistant.permissions.CapabilityChecker
import com.jarvis.assistant.permissions.CapabilityKind
import com.jarvis.assistant.ui.components.GroupItem
import com.jarvis.assistant.ui.components.ListRow
import com.jarvis.assistant.ui.components.ScreenTitle
import com.jarvis.assistant.ui.components.SectionLabel
import com.jarvis.assistant.ui.components.StatusDot
import com.jarvis.assistant.ui.theme.Palette

@Composable
fun PermissionsScreen(checker: CapabilityChecker) {
    val ctx = LocalContext.current
    var refresh by remember { mutableIntStateOf(0) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(Unit) { lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { refresh++ } }

    val runtime = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { refresh++ }
    val special = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { refresh++ }

    val groups = listOf(
        "Voice" to listOf(Capability.MICROPHONE, Capability.NOTIFICATIONS_POST, Capability.BATTERY_UNRESTRICTED),
        "People & messages" to listOf(Capability.CONTACTS, Capability.NOTIFICATION_ACCESS, Capability.SMS, Capability.ACCESSIBILITY),
        "Calls" to listOf(Capability.PHONE_CALLS, Capability.PHONE_STATE, Capability.ANSWER_CALLS, Capability.CALL_SCREENING_ROLE, Capability.DIALER_ROLE),
        "Phone control" to listOf(Capability.LOCATION, Capability.CALENDAR, Capability.BLUETOOTH, Capability.DND_ACCESS, Capability.WRITE_SETTINGS),
    )

    LazyColumn(Modifier.fillMaxSize().background(Palette.Background), contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 24.dp)) {
        item { ScreenTitle("Permissions", "Marx only uses what you grant here. Each one can be revoked in Android settings at any time.") }
        groups.forEach { (title, caps) ->
            item { SectionLabel(title) }
            itemsIndexed(caps, key = { _, c -> c.name + refresh }) { i, cap ->
                val granted = remember(refresh) { checker.has(cap) }
                GroupItem(i, caps.size) { ListRow(cap.title, cap.why, leading = { StatusDot(if (granted) Palette.Sage else Palette.Faint) }, trailing = {
                    if (!granted) TextButton(onClick = {
                        if (cap.kind == CapabilityKind.RUNTIME) runtime.launch(cap.runtimePermissions.toTypedArray())
                        else checker.grantIntent(cap)?.let { runCatching { special.launch(it) }.onFailure { _ -> ctx.startActivity(android.content.Intent(android.provider.Settings.ACTION_SETTINGS)) } }
                    }) { Text("Grant", color = Palette.Brass) } else Text("On", color = Palette.Muted)
                }) }
            }
        }
    }
}
