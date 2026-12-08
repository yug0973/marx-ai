package com.jarvis.assistant.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jarvis.assistant.ui.ActivityViewModel
import com.jarvis.assistant.ui.components.EmptyNote
import com.jarvis.assistant.ui.components.GroupItem
import com.jarvis.assistant.ui.components.ListRow
import com.jarvis.assistant.ui.components.ScreenTitle
import com.jarvis.assistant.ui.components.StatusDot
import com.jarvis.assistant.ui.theme.Palette
import java.text.DateFormat

@Composable
fun ActivityScreen(vm: ActivityViewModel) {
    val items by vm.items.collectAsStateWithLifecycle()
    val fmt = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }
    LazyColumn(Modifier.fillMaxSize().background(Palette.Background), contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 24.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { ScreenTitle("Activity", "Every action Marx took, and whether it could confirm the result.") }
                IconButton(onClick = { vm.clear() }, modifier = Modifier.padding(end = 12.dp)) { Icon(Icons.Outlined.DeleteSweep, "Clear", tint = Palette.Muted) }
            }
        }
        item {
            Row(Modifier.padding(horizontal = 24.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                legend(Palette.Sage, "Verified"); legend(Palette.Brass, "Not confirmed"); legend(Palette.Clay, "Failed / refused")
            }
        }
        if (items.isEmpty()) item { EmptyNote("No actions yet.") }
        itemsIndexed(items, key = { _, a -> a.id }) { i, a ->
            val color = when (a.status) { "VERIFIED" -> Palette.Sage; "UNVERIFIED", "NEEDS_INPUT" -> Palette.Brass; else -> Palette.Clay }
            GroupItem(i, items.size) { ListRow(a.label, "${a.message}\n${fmt.format(a.timestamp)}", leading = { StatusDot(color) }) }
        }
    }
}

@Composable
private fun legend(c: androidx.compose.ui.graphics.Color, label: String) {
    StatusDot(c)
    androidx.compose.material3.Text(label, color = Palette.Muted, style = androidx.compose.material3.MaterialTheme.typography.bodyMedium,
        modifier = Modifier.padding(start = 6.dp, end = 16.dp))
}
