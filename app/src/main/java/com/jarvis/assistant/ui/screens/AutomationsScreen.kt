package com.jarvis.assistant.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jarvis.assistant.data.RoutineEntity
import com.jarvis.assistant.ui.AutomationsViewModel
import com.jarvis.assistant.ui.components.EmptyNote
import com.jarvis.assistant.ui.components.GroupItem
import com.jarvis.assistant.ui.components.ListRow
import com.jarvis.assistant.ui.components.ScreenTitle
import com.jarvis.assistant.ui.components.SectionLabel
import com.jarvis.assistant.ui.components.SwitchRow
import com.jarvis.assistant.ui.theme.Palette
import java.text.DateFormat

@Composable
fun AutomationsScreen(vm: AutomationsViewModel) {
    val routines by vm.routines.collectAsStateWithLifecycle()
    val reminders by vm.reminders.collectAsStateWithLifecycle()
    val modes by vm.modes.collectAsStateWithLifecycle()
    var adding by remember { mutableStateOf(false) }
    val ctx = LocalContext.current
    val fmt = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }

    LazyColumn(Modifier.fillMaxSize().background(Palette.Background), contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 24.dp)) {
        item { ScreenTitle("Automations", "Routines run your instructions on a schedule. Anything that contacts people still asks first.") }

        item { SectionLabel("Modes") }
        val modeInfo = listOf(
            "meeting" to "Silence calls and notifications (DND priority)",
            "focus" to "Mute distractions",
            "sleep" to "Alarms only",
            "driving" to "Short spoken replies, calls announced",
        )
        itemsIndexed(modeInfo) { i, (m, d) ->
            GroupItem(i, modeInfo.size) {
                SwitchRow(m.replaceFirstChar { it.uppercase() }, d, m in modes) { on ->
                    val msg = vm.setMode(m, on)
                    if (!msg.contains("mode")) android.widget.Toast.makeText(ctx, msg, android.widget.Toast.LENGTH_LONG).show()
                }
            }
        }

        item {
            androidx.compose.foundation.layout.Row(
                Modifier.padding(start = 24.dp, end = 12.dp, top = 12.dp),
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            ) {
                Box(Modifier.weight(1f)) { SectionLabel("Routines", Modifier.padding(0.dp)) }
                IconButton(onClick = { adding = true }) { Icon(Icons.Outlined.Add, "Add routine", tint = Palette.Brass) }
            }
        }
        if (routines.isEmpty()) item { EmptyNote("Try: \"Every weekday at 8, give me my daily briefing.\"") }
        itemsIndexed(routines, key = { _, r -> r.id }) { i, r ->
            GroupItem(i, routines.size) { ListRow(
                r.name, "%02d:%02d · %s · %s".format(java.util.Locale.US, r.hour, r.minute, days(r.daysMask), r.instruction),
                trailing = {
                    IconButton(onClick = { vm.runNow(r) }) { Icon(Icons.Outlined.PlayArrow, "Run now", tint = Palette.Muted) }
                    IconButton(onClick = { vm.delete(r) }) { Icon(Icons.Outlined.DeleteOutline, "Delete", tint = Palette.Muted) }
                    Switch(r.enabled, { vm.toggle(r) }, colors = SwitchDefaults.colors(checkedTrackColor = Palette.Brass, checkedThumbColor = Palette.Background))
                },
            ) }
        }

        item { SectionLabel("Upcoming reminders") }
        if (reminders.isEmpty()) item { EmptyNote("No reminders. Say \"Remind me to submit my assignment tomorrow.\"") }
        itemsIndexed(reminders, key = { _, r -> r.id }) { i, r -> GroupItem(i, reminders.size) { ListRow(r.text, fmt.format(r.triggerAt)) } }
    }

    if (adding) {
        var name by remember { mutableStateOf("") }
        var instruction by remember { mutableStateOf("") }
        var time by remember { mutableStateOf("08:00") }
        var mask by remember { mutableStateOf(31) }
        val hm = parseHm(time)
        FormDialog("New routine", "Save", name.isNotBlank() && instruction.isNotBlank() && hm != null && mask != 0, { adding = false }, {
            vm.addRoutine(RoutineEntity(name = name.trim(), instruction = instruction.trim(), hour = hm!!.first, minute = hm.second, daysMask = mask)); adding = false
        }) {
            Field("Name", name, { name = it })
            Field("What should Marx do?", instruction, { instruction = it }, singleLine = false)
            Field("Time (HH:MM)", time, { time = it })
            DayPicker(mask) { mask = it }
            Text("Runs as if you'd said it. Messages or calls will wait for your tap.", color = Palette.Muted)
        }
    }
}

fun days(mask: Int): String = when (mask) {
    127 -> "Every day"; 31 -> "Weekdays"; 96 -> "Weekends"
    else -> listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun").filterIndexed { i, _ -> mask and (1 shl i) != 0 }.joinToString(" ")
}
