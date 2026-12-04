package com.jarvis.assistant.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jarvis.assistant.data.CallAction
import com.jarvis.assistant.data.CallMatch
import com.jarvis.assistant.data.CallRuleEntity
import com.jarvis.assistant.ui.CallsViewModel
import com.jarvis.assistant.ui.components.EmptyNote
import com.jarvis.assistant.ui.components.Hairline
import com.jarvis.assistant.ui.components.ListRow
import com.jarvis.assistant.ui.components.ScreenTitle
import com.jarvis.assistant.ui.components.SectionLabel
import com.jarvis.assistant.ui.components.SwitchRow
import com.jarvis.assistant.ui.theme.Palette
import java.text.DateFormat

private fun CallAction.label() = when (this) {
    CallAction.ANNOUNCE -> "Announce"; CallAction.AUTO_ANSWER -> "Answer automatically"; CallAction.REJECT -> "Decline"
    CallAction.REJECT_WITH_MESSAGE -> "Decline and text a callback note"; CallAction.SILENCE -> "Silence ringer"; CallAction.ALLOW -> "Ring normally"
}
private fun CallMatch.label() = when (this) {
    CallMatch.EVERYONE -> "Everyone"; CallMatch.CONTACTS -> "Contacts"; CallMatch.STARRED -> "Starred / family"
    CallMatch.UNKNOWN -> "Unknown numbers"; CallMatch.SPECIFIC -> "Specific people"
}

@Composable
fun CallsScreen(vm: CallsViewModel) {
    val rules by vm.rules.collectAsStateWithLifecycle()
    val events by vm.events.collectAsStateWithLifecycle()
    val s by vm.settings.collectAsStateWithLifecycle()
    var adding by remember { mutableStateOf(false) }
    val fmt = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }

    LazyColumn(Modifier.fillMaxSize().background(Palette.Background)) {
        item { ScreenTitle("Calls", "Rules apply to incoming calls, first match wins. Emergency numbers are never touched.") }
        item { SwitchRow("Announce incoming calls", "Marx says who's calling and listens for \"answer\" or \"decline\"", s.announceCalls) { v -> vm.update { it.copy(announceCalls = v) } } }
        item {
            Text(
                "Marx can't hold a conversation inside a phone call: Android doesn't give apps access to call audio. Instead it can decline with a text that clearly says it's an AI assistant and invites a message.",
                style = MaterialTheme.typography.bodyMedium, color = Palette.Muted, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
            )
        }
        item { ListRow("Rules", null, trailing = { IconButton(onClick = { adding = true }) { Icon(Icons.Outlined.Add, "Add rule", tint = Palette.Brass) } }) }
        if (rules.isEmpty()) item { EmptyNote("No rules. Try \"Automatically answer calls from my family.\"") }
        items(rules, key = { it.id }) { r ->
            val window = if (r.startMinute == r.endMinute) "all day" else "%02d:%02d–%02d:%02d".format(java.util.Locale.US, r.startMinute / 60, r.startMinute % 60, r.endMinute / 60, r.endMinute % 60)
            ListRow(
                r.name, "${r.match.label()}${if (r.matchValue.isNotBlank()) " (${r.matchValue})" else ""} → ${r.action.label()} · $window",
                trailing = {
                    IconButton(onClick = { vm.delete(r) }) { Icon(Icons.Outlined.DeleteOutline, "Delete", tint = Palette.Muted) }
                    Switch(r.enabled, { vm.toggle(r) }, colors = SwitchDefaults.colors(checkedTrackColor = Palette.Brass, checkedThumbColor = Palette.Background))
                },
            )
            Hairline()
        }
        item { SectionLabel("Handled by Marx") }
        if (events.isEmpty()) item { EmptyNote("Nothing yet.") }
        items(events, key = { it.id }) { e -> ListRow(e.name ?: e.number.ifBlank { "Unknown" }, "${e.action}${e.ruleName?.let { " · $it" } ?: ""} · ${fmt.format(e.timestamp)}") }
    }

    if (adding) {
        var name by remember { mutableStateOf("") }
        var match by remember { mutableStateOf(CallMatch.STARRED) }
        var who by remember { mutableStateOf("") }
        var action by remember { mutableStateOf(CallAction.ANNOUNCE) }
        var start by remember { mutableStateOf("") }
        var end by remember { mutableStateOf("") }
        var message by remember { mutableStateOf("") }
        val sHm = if (start.isBlank()) 0 to 0 else parseHm(start)
        val eHm = if (end.isBlank()) sHm else parseHm(end)
        FormDialog("New call rule", "Save", name.isNotBlank() && sHm != null && eHm != null && (match != CallMatch.SPECIFIC || who.isNotBlank()), { adding = false }, {
            vm.add(CallRuleEntity(name = name.trim(), match = match, matchValue = who.trim(), startMinute = sHm!!.first * 60 + sHm.second,
                endMinute = eHm!!.first * 60 + eHm.second, action = action, message = message.trim()))
            adding = false
        }) {
            Field("Name", name, { name = it })
            Text("Who", color = Palette.Muted); ChipChoice(CallMatch.entries, match, { it.label() }) { match = it }
            if (match == CallMatch.SPECIFIC) Field("Names or numbers, comma-separated", who, { who = it })
            Text("Action", color = Palette.Muted); ChipChoice(CallAction.entries.filter { it != CallAction.ALLOW }, action, { it.label() }) { action = it }
            if (action == CallAction.REJECT_WITH_MESSAGE) Field("Message (optional)", message, { message = it }, singleLine = false)
            Field("From (HH:MM, optional)", start, { start = it }); Field("Until (HH:MM, optional)", end, { end = it })
        }
    }
}
