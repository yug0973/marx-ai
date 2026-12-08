package com.jarvis.assistant.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import com.jarvis.assistant.data.CallEventEntity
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

/** Plain-language version of what happened to a call. */
private fun CallEventEntity.outcome(): String = when {
    action.startsWith("MESSAGE_TAKEN") -> "Marx took a message"
    action.startsWith("TEXTED") -> "Declined, Marx texted them asking what it's about"
    action.startsWith("DECLINED, text failed") -> "Declined, but the text couldn't be sent"
    action.startsWith("AUTO_ANSWER failed") -> "Tried to answer automatically, Android didn't allow it"
    action.startsWith("AUTO_ANSWERED") -> "Answered automatically"
    action.startsWith("DECLINED + texted") -> "Declined and sent a text"
    action.startsWith("DECLINED") -> "Declined"
    action.startsWith("DECLINE failed") -> "Tried to decline, Android didn't allow it"
    action.startsWith("ALLOWED (emergency") -> "Emergency safeguard: left untouched"
    action == "REJECT_WITH_MESSAGE" -> "Declined with a text (rule)"
    action == "REJECT" -> "Declined (rule)"
    action == "SILENCE" -> "Silenced (rule)"
    action == "ANNOUNCE" -> "Announced"
    action == "ALLOW" -> "Rang normally"
    else -> action.lowercase().replace('_', ' ').replaceFirstChar { it.uppercase() }
}

@Composable
private fun InfoCard(title: String, body: String) {
    Column(
        Modifier.padding(horizontal = 20.dp, vertical = 8.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp))
            .background(Palette.Surface).border(0.5.dp, Palette.Line, RoundedCornerShape(16.dp)).padding(16.dp),
    ) {
        Text(title, style = MaterialTheme.typography.titleSmall, color = Palette.Brass, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(6.dp))
        Text(body, style = MaterialTheme.typography.bodyMedium, color = Palette.Muted)
    }
}

@Composable
private fun MessageCard(e: CallEventEntity, time: String) {
    Column(
        Modifier.padding(horizontal = 20.dp, vertical = 6.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp))
            .background(Palette.SurfaceHigh).padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(e.name ?: e.number.ifBlank { "Unknown caller" }, style = MaterialTheme.typography.titleSmall, color = Palette.Text, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            Text(time, style = MaterialTheme.typography.labelSmall, color = Palette.Faint)
        }
        Spacer(Modifier.height(6.dp))
        Text(e.note, style = MaterialTheme.typography.bodyMedium, color = Palette.Text)
    }
}

@Composable
fun CallsScreen(vm: CallsViewModel) {
    val rules by vm.rules.collectAsStateWithLifecycle()
    val events by vm.events.collectAsStateWithLifecycle()
    val s by vm.settings.collectAsStateWithLifecycle()
    var adding by remember { mutableStateOf(false) }
    val fmt = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }

    LazyColumn(Modifier.fillMaxSize().background(Palette.Background)) {
        item { ScreenTitle("Calls", "What Marx does when your phone rings. Emergency numbers are never touched.") }
        item {
            InfoCard(
                "While your phone rings",
                "Pull down the notification and tap \"Marx takes a message\": Marx declines the call and texts the caller, " +
                    "saying it's an AI assistant and asking who they are and what it's about. When they reply, Marx reads you a short note. " +
                    "Android doesn't let apps speak inside a phone call, so the caller can't hear Marx; texting is the reliable way.",
            )
        }
        val messages = events.filter { it.action.startsWith("MESSAGE_TAKEN") }
        if (messages.isNotEmpty()) {
            item { SectionLabel("Messages") }
            items(messages.take(10), key = { "m" + it.id }) { e -> MessageCard(e, fmt.format(e.timestamp)) }
        }
        item { SectionLabel("Settings") }
        item { SwitchRow("Announce incoming calls", "Marx says who's calling and listens for \"answer\" or \"decline\"", s.announceCalls) { v -> vm.update { it.copy(announceCalls = v) } } }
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
        item { SectionLabel("Recent calls") }
        if (events.isEmpty()) item { EmptyNote("Nothing yet.") }
        items(events.take(30), key = { it.id }) { e ->
            ListRow(e.name ?: e.number.ifBlank { "Unknown" }, "${e.outcome()}${e.ruleName?.let { " · rule: $it" } ?: ""} · ${fmt.format(e.timestamp)}")
            Hairline()
        }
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
